package com.zafa.hisab.data.remote

import android.content.Context
import androidx.annotation.Keep
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

@Keep
data class FriendReminderDoc(
    val id: String = "",
    val fromUid: String = "",
    val fromName: String = "",
    val toUid: String = "",
    val contextType: String = "DEBT", // DEBT, SHARED_GROUP
    val refEntityId: String = "",
    val presetId: String = "",
    val title: String = "",
    val messageText: String = "",
    val deepLinkRoute: String = "SPLITTER_GROUPS",
    val status: String = "SENT", // SENT, READ, DISMISSED
    val createdAtMillis: Long = 0L,
)

enum class FriendReminderError {
    NONE,
    NOT_SIGNED_IN,
    SELF_TARGET,
    NO_TARGET_UID,
    BLOCKED,
    MUTED,
    COOLDOWN_ACTIVE,
    DAILY_LIMIT_REACHED,
    EMPTY_MESSAGE,
}

object FriendReminderRules {
    const val COOLDOWN_MILLIS = 24L * 3_600_000L // 1 reminder per friend/item per 24h
    const val MAX_DAILY_REMINDERS = 5

    fun parseCooldowns(json: String?): Map<String, Long> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val map = LinkedHashMap<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optLong(k, 0L)
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun serializeCooldowns(map: Map<String, Long>): String {
        val obj = JSONObject()
        map.entries.take(80).forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    fun validateSend(
        senderUid: String?,
        targetUid: String?,
        messageText: String,
        blockedEitherWay: Boolean,
        isMutedByMe: Boolean,
        cooldownKey: String,
        cooldowns: Map<String, Long>,
        dayKey: String,
        savedDayKey: String,
        savedDailyCount: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ): FriendReminderError {
        if (senderUid.isNullOrBlank()) return FriendReminderError.NOT_SIGNED_IN
        if (targetUid.isNullOrBlank()) return FriendReminderError.NO_TARGET_UID
        if (senderUid == targetUid) return FriendReminderError.SELF_TARGET
        if (blockedEitherWay) return FriendReminderError.BLOCKED
        if (isMutedByMe) return FriendReminderError.MUTED
        if (messageText.isBlank()) return FriendReminderError.EMPTY_MESSAGE
        val countToday = if (savedDayKey == dayKey) savedDailyCount else 0
        if (countToday >= MAX_DAILY_REMINDERS) return FriendReminderError.DAILY_LIMIT_REACHED
        val lastSent = cooldowns[cooldownKey] ?: 0L
        if (lastSent > 0L && nowMillis - lastSent < COOLDOWN_MILLIS) return FriendReminderError.COOLDOWN_ACTIVE
        return FriendReminderError.NONE
    }

    fun hashToken(token: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(token.toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString("") { "%02x".format(it) }
    }
}

/**
 * Handles muted senders sync and explicit friend-to-friend money reminders stored in
 * Supabase Postgres (`friend_reminders` and `muted_senders`), polled cleanly by WorkManager
 * and app foreground sync.
 */
class FriendReminderRepository(context: Context? = null) {
    init {
        if (context != null) {
            SupabaseClient.init(context)
        }
    }

    private fun currentUid(): String? = SupabaseClient.currentUser?.uid
    private fun enc(v: String): String = SupabaseClient.enc(v)

    suspend fun setSenderMutedOnCloud(myUid: String, senderUid: String, muted: Boolean): Result<Unit> = runCatching {
        if (myUid.isBlank() || senderUid.isBlank()) return@runCatching
        if (muted) {
            SupabaseClient.restUpsert(
                "muted_senders",
                JSONObject()
                    .put("user_id", myUid)
                    .put("sender_uid", senderUid),
                onConflict = "user_id,sender_uid",
            )
        } else {
            SupabaseClient.restDelete(
                "muted_senders",
                "user_id=eq.${enc(myUid)}&sender_uid=eq.${enc(senderUid)}",
            )
        }
    }

    suspend fun sendFriendReminder(
        fromName: String,
        toUid: String,
        contextType: String,
        refEntityId: String,
        presetId: String,
        title: String,
        messageText: String,
        deepLinkRoute: String,
    ): Result<String> {
        val uid = currentUid() ?: return Result.failure(IllegalStateException("Sign in required to send a friend reminder."))
        return try {
            val reminderId = "frem_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            SupabaseClient.restInsert(
                "friend_reminders",
                JSONObject()
                    .put("id", reminderId)
                    .put("from_uid", uid)
                    .put("from_name", fromName.trim().ifBlank { "Hisab Friend" }.take(80))
                    .put("to_uid", toUid)
                    .put("context_type", contextType.take(24))
                    .put("ref_entity_id", refEntityId.take(128))
                    .put("preset_id", presetId.take(32))
                    .put("title", title.trim().take(100))
                    .put("message_text", messageText.trim().take(320))
                    .put("deep_link_route", deepLinkRoute.take(40))
                    .put("status", "SENT")
                    .put("created_at_millis", System.currentTimeMillis()),
            )
            Result.success(reminderId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchIncomingReminders(myUid: String): Result<List<FriendReminderDoc>> {
        return try {
            val arr = SupabaseClient.restGetArray(
                "friend_reminders",
                "to_uid=eq.${enc(myUid)}&order=created_at_millis.desc&limit=30",
            )
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        FriendReminderDoc(
                            id = obj.optString("id"),
                            fromUid = obj.optString("from_uid"),
                            fromName = obj.optString("from_name"),
                            toUid = obj.optString("to_uid"),
                            contextType = obj.optString("context_type", "DEBT"),
                            refEntityId = obj.optString("ref_entity_id"),
                            presetId = obj.optString("preset_id"),
                            title = obj.optString("title"),
                            messageText = obj.optString("message_text"),
                            deepLinkRoute = obj.optString("deep_link_route", "SPLITTER_GROUPS"),
                            status = obj.optString("status", "SENT"),
                            createdAtMillis = obj.optLong("created_at_millis", 0L),
                        ),
                    )
                }
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markReminderStatus(reminderId: String, status: String): Result<Unit> = runCatching {
        require(status in setOf("READ", "DISMISSED")) { "Invalid status" }
        SupabaseClient.restPatch(
            "friend_reminders",
            "id=eq.${enc(reminderId)}",
            JSONObject().put("status", status),
        )
    }
}
