package com.zafa.hisab.data.remote

import android.content.Context
import androidx.annotation.Keep
import com.zafa.hisab.core.HisabIdGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class MonitoringScope(val key: String) {
    SHARED_GROUPS("SHARED_GROUPS"),
    SHARED_BUDGETS("SHARED_BUDGETS"),
    SHARED_SUMMARIES("SHARED_SUMMARIES");

    companion object {
        val allKeys: Set<String> = entries.map { it.key }.toSet()
        fun fromKey(raw: String): MonitoringScope? = entries.firstOrNull { it.key == raw }
    }
}

@Keep
data class PublicProfileDoc(
    val uid: String = "",
    val hisabId: String = "",
    val displayName: String = "",
    val photoDataUri: String = "",
    val monitoringEnabled: Boolean = false,
    val updatedAtMillis: Long = 0L,
)

@Keep
data class FriendRequestDoc(
    val id: String = "",
    val fromUid: String = "",
    val fromHisabId: String = "",
    val fromName: String = "",
    val toUid: String = "",
    val toHisabId: String = "",
    val toName: String = "",
    val status: String = "PENDING", // PENDING, ACCEPTED, REJECTED, CANCELLED
    val participants: List<String> = emptyList(),
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

@Keep
data class FriendshipDoc(
    val id: String = "",
    val users: List<String> = emptyList(),
    val uid1: String = "",
    val uid1Name: String = "",
    val uid1HisabId: String = "",
    val uid1PhotoDataUri: String = "",
    val uid2: String = "",
    val uid2Name: String = "",
    val uid2HisabId: String = "",
    val uid2PhotoDataUri: String = "",
    val createdAtMillis: Long = 0L,
) {
    fun peerUid(myUid: String): String = if (uid1 == myUid) uid2 else uid1
    fun peerName(myUid: String): String = if (uid1 == myUid) uid2Name else uid1Name
    fun peerHisabId(myUid: String): String = if (uid1 == myUid) uid2HisabId else uid1HisabId
    fun peerPhotoDataUri(myUid: String): String = if (uid1 == myUid) uid2PhotoDataUri else uid1PhotoDataUri
}

@Keep
data class BlockDoc(
    val id: String = "",
    val blockerUid: String = "",
    val blockedUid: String = "",
    val createdAtMillis: Long = 0L,
)

@Keep
data class MonitoringRequestDoc(
    val id: String = "",
    val viewerUid: String = "",
    val viewerName: String = "",
    val viewerHisabId: String = "",
    val ownerUid: String = "",
    val ownerName: String = "",
    val ownerHisabId: String = "",
    val requestedScopes: List<String> = emptyList(),
    val status: String = "PENDING", // PENDING, APPROVED, REJECTED, REVOKED
    val participants: List<String> = emptyList(),
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

@Keep
data class MonitoringGrantDoc(
    val id: String = "",
    val ownerUid: String = "",
    val ownerName: String = "",
    val ownerHisabId: String = "",
    val viewerUid: String = "",
    val viewerName: String = "",
    val viewerHisabId: String = "",
    val scopes: List<String> = emptyList(),
    val active: Boolean = true,
    val updatedAtMillis: Long = 0L,
)

@Keep
data class MonitoringLogDoc(
    val id: String = "",
    val ownerUid: String = "",
    val viewerUid: String = "",
    val viewerName: String = "",
    val actorUid: String = "",
    val action: String = "", // REQUESTED, GRANTED, UPDATED, REVOKED, VIEWED, MONITORING_DISABLED
    val scopes: List<String> = emptyList(),
    val note: String = "",
    val createdAtMillis: Long = 0L,
)

data class SharedScopeSnapshot(
    val ownerUid: String = "",
    val ownerName: String = "",
    val scopes: List<String> = emptyList(),
    val groupsSummary: String? = null,
    val budgetsSummary: String? = null,
    val periodSummary: String? = null,
)

data class SocialUiSnapshot(
    val myHisabId: String = "",
    val friends: List<FriendshipDoc> = emptyList(),
    val incomingFriendRequests: List<FriendRequestDoc> = emptyList(),
    val outgoingFriendRequests: List<FriendRequestDoc> = emptyList(),
    val blockedUsers: List<BlockDoc> = emptyList(),
    val incomingMonitoringRequests: List<MonitoringRequestDoc> = emptyList(),
    val outgoingMonitoringRequests: List<MonitoringRequestDoc> = emptyList(),
    val myGrantsToViewers: List<MonitoringGrantDoc> = emptyList(),
    val grantsICanView: List<MonitoringGrantDoc> = emptyList(),
    val auditLogs: List<MonitoringLogDoc> = emptyList(),
    val isLoading: Boolean = false,
)

enum class SocialValidationError {
    NONE,
    SELF_ACTION,
    BLOCKED,
    ALREADY_FRIENDS,
    PENDING_OUTGOING,
    PENDING_INCOMING,
    RATE_LIMITED,
    MONITORING_DISABLED,
    NOT_FRIENDS,
    NO_SCOPES_SELECTED,
}

object SocialDomainRules {
    fun canonicalPairId(uidA: String, uidB: String): String =
        if (uidA <= uidB) "${uidA}_$uidB" else "${uidB}_$uidA"

    fun requestDocId(fromUid: String, toUid: String): String = "${fromUid}_$toUid"
    fun blockDocId(blockerUid: String, blockedUid: String): String = "${blockerUid}_$blockedUid"
    fun grantDocId(ownerUid: String, viewerUid: String): String = "${ownerUid}_$viewerUid"

    fun sanitizeScopes(scopes: Collection<String>): List<String> =
        scopes.map { it.trim().uppercase() }
            .filter { it in MonitoringScope.allKeys }
            .distinct()

    fun validateFriendRequest(
        myUid: String,
        targetUid: String,
        friendUids: Set<String>,
        blockedEitherWay: Boolean,
        pendingOutgoingUids: Set<String> = emptySet(),
        pendingIncomingUids: Set<String> = emptySet(),
    ): SocialValidationError = when {
        myUid.isBlank() || targetUid.isBlank() || myUid == targetUid -> SocialValidationError.SELF_ACTION
        blockedEitherWay -> SocialValidationError.BLOCKED
        targetUid in friendUids -> SocialValidationError.ALREADY_FRIENDS
        targetUid in pendingOutgoingUids -> SocialValidationError.PENDING_OUTGOING
        targetUid in pendingIncomingUids -> SocialValidationError.PENDING_INCOMING
        else -> SocialValidationError.NONE
    }

    fun validateMonitoringRequest(
        myUid: String,
        targetProfile: PublicProfileDoc,
        friendUids: Set<String>,
        blockedEitherWay: Boolean,
        requestedScopes: Collection<String>,
    ): SocialValidationError {
        val cleanScopes = sanitizeScopes(requestedScopes)
        return when {
            myUid.isBlank() || targetProfile.uid == myUid -> SocialValidationError.SELF_ACTION
            blockedEitherWay -> SocialValidationError.BLOCKED
            targetProfile.uid !in friendUids -> SocialValidationError.NOT_FRIENDS
            !targetProfile.monitoringEnabled -> SocialValidationError.MONITORING_DISABLED
            cleanScopes.isEmpty() -> SocialValidationError.NO_SCOPES_SELECTED
            else -> SocialValidationError.NONE
        }
    }
}

interface SocialRemoteApi {
    val currentUser: HisabUser?
    suspend fun restGetArray(table: String, query: String): JSONArray
    suspend fun restUpsert(table: String, body: JSONObject, onConflict: String? = null)
    suspend fun restInsert(table: String, body: JSONObject)
    suspend fun restPatch(table: String, query: String, body: JSONObject)
    suspend fun restDelete(table: String, query: String)
}

private object SupabaseSocialRemoteApi : SocialRemoteApi {
    override val currentUser: HisabUser?
        get() = SupabaseClient.currentUser

    override suspend fun restGetArray(table: String, query: String): JSONArray =
        SupabaseClient.restGetArray(table, query)

    override suspend fun restUpsert(table: String, body: JSONObject, onConflict: String?) {
        SupabaseClient.restUpsert(table, body, onConflict)
    }

    override suspend fun restInsert(table: String, body: JSONObject) {
        SupabaseClient.restInsert(table, body)
    }

    override suspend fun restPatch(table: String, query: String, body: JSONObject) {
        SupabaseClient.restPatch(table, query, body)
    }

    override suspend fun restDelete(table: String, query: String) {
        SupabaseClient.restDelete(table, query)
    }
}

class SocialRepository @JvmOverloads constructor(
    context: Context? = null,
    private val remoteApi: SocialRemoteApi = SupabaseSocialRemoteApi,
    private val idGenerator: () -> String = { HisabIdGenerator.generate() },
) {
    private val hisabIdMutex = Mutex()

    init {
        if (context != null) {
            SupabaseClient.init(context)
        }
    }

    private fun requireUid(): String =
        remoteApi.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Sign in required for social features.")

    private inline fun <T> runCatchingSafe(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun enc(v: String): String = SupabaseClient.enc(v)

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    private fun parsePublicProfile(obj: JSONObject): PublicProfileDoc = PublicProfileDoc(
        uid = obj.optString("uid"),
        hisabId = obj.optString("hisab_id"),
        displayName = obj.optString("display_name"),
        photoDataUri = obj.optString("photo_data_uri"),
        monitoringEnabled = obj.optBoolean("monitoring_enabled", false),
        updatedAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("updated_at")),
    )

    private fun parseFriendRequest(obj: JSONObject): FriendRequestDoc = FriendRequestDoc(
        id = obj.optString("id"),
        fromUid = obj.optString("from_uid"),
        fromHisabId = obj.optString("from_hisab_id"),
        fromName = obj.optString("from_name"),
        toUid = obj.optString("to_uid"),
        toHisabId = obj.optString("to_hisab_id"),
        toName = obj.optString("to_name"),
        status = obj.optString("status", "PENDING"),
        participants = stringList(obj.optJSONArray("participants")),
        createdAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("created_at")),
        updatedAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("updated_at")),
    )

    private fun parseFriendship(obj: JSONObject): FriendshipDoc = FriendshipDoc(
        id = obj.optString("id"),
        users = stringList(obj.optJSONArray("users")),
        uid1 = obj.optString("uid1"),
        uid1Name = obj.optString("uid1_name"),
        uid1HisabId = obj.optString("uid1_hisab_id"),
        uid1PhotoDataUri = obj.optString("uid1_photo_data_uri"),
        uid2 = obj.optString("uid2"),
        uid2Name = obj.optString("uid2_name"),
        uid2HisabId = obj.optString("uid2_hisab_id"),
        uid2PhotoDataUri = obj.optString("uid2_photo_data_uri"),
        createdAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("created_at")),
    )

    private fun parseBlock(obj: JSONObject): BlockDoc = BlockDoc(
        id = obj.optString("id"),
        blockerUid = obj.optString("blocker_uid"),
        blockedUid = obj.optString("blocked_uid"),
        createdAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("created_at")),
    )

    private fun parseMonitoringRequest(obj: JSONObject): MonitoringRequestDoc = MonitoringRequestDoc(
        id = obj.optString("id"),
        viewerUid = obj.optString("viewer_uid"),
        viewerName = obj.optString("viewer_name"),
        viewerHisabId = obj.optString("viewer_hisab_id"),
        ownerUid = obj.optString("owner_uid"),
        ownerName = obj.optString("owner_name"),
        ownerHisabId = obj.optString("owner_hisab_id"),
        requestedScopes = stringList(obj.optJSONArray("requested_scopes")),
        status = obj.optString("status", "PENDING"),
        participants = stringList(obj.optJSONArray("participants")),
        createdAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("created_at")),
        updatedAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("updated_at")),
    )

    private fun parseMonitoringGrant(obj: JSONObject): MonitoringGrantDoc = MonitoringGrantDoc(
        id = obj.optString("id"),
        ownerUid = obj.optString("owner_uid"),
        ownerName = obj.optString("owner_name"),
        ownerHisabId = obj.optString("owner_hisab_id"),
        viewerUid = obj.optString("viewer_uid"),
        viewerName = obj.optString("viewer_name"),
        viewerHisabId = obj.optString("viewer_hisab_id"),
        scopes = stringList(obj.optJSONArray("scopes")),
        active = obj.optBoolean("active", true),
        updatedAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("updated_at")),
    )

    private fun parseMonitoringLog(obj: JSONObject): MonitoringLogDoc = MonitoringLogDoc(
        id = obj.optString("id"),
        ownerUid = obj.optString("owner_uid"),
        viewerUid = obj.optString("viewer_uid"),
        viewerName = obj.optString("viewer_name"),
        actorUid = obj.optString("actor_uid"),
        action = obj.optString("action"),
        scopes = stringList(obj.optJSONArray("scopes")),
        note = obj.optString("note"),
        createdAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("created_at")),
    )

    suspend fun ensureHisabIdAndProfile(
        displayName: String,
        photoDataUri: String,
        monitoringEnabled: Boolean,
        localCachedId: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            hisabIdMutex.withLock {
                val uid = requireUid()
                val cleanName = displayName.trim().ifBlank {
                    remoteApi.currentUser?.displayName?.takeIf { it.isNotBlank() } ?: "Hisab User"
                }.take(100)

                // 1. Check saved public_profiles row for this authenticated UID.
                val profileArr = remoteApi.restGetArray("public_profiles", "uid=eq.${enc(uid)}&limit=1")
                val profileRow = if (profileArr.length() > 0) profileArr.optJSONObject(0) else null
                val rawProfileId = profileRow?.optString("hisab_id").orEmpty()
                if (HisabIdGenerator.isValidFormat(rawProfileId)) {
                    var resolvedId = HisabIdGenerator.normalize(rawProfileId)
                    // Ensure hisab_ids has the row if missing, NEVER swallowing non-conflict DB errors.
                    val existingClaim = remoteApi.restGetArray("hisab_ids", "hisab_id=eq.${enc(resolvedId)}&limit=1")
                    if (existingClaim.length() == 0) {
                        when (tryClaimHisabId(candidate = resolvedId, uid = uid)) {
                            ClaimOutcome.CLAIMED -> Unit
                            ClaimOutcome.CONFLICT -> {
                                val owned = findExistingHisabIdForUid(uid)
                                    ?: error("Hisab ID $resolvedId is unavailable for this account.")
                                resolvedId = owned
                            }
                        }
                    } else {
                        val claimUid = existingClaim.getJSONObject(0).optString("uid")
                        if (claimUid.isNotBlank() && claimUid != uid) {
                            resolvedId = findExistingHisabIdForUid(uid)
                                ?: error("Hisab ID $resolvedId belongs to another account.")
                        }
                    }
                    val needsProfileSync = profileRow == null ||
                        profileRow.optString("hisab_id") != resolvedId ||
                        profileRow.optString("display_name") != cleanName ||
                        profileRow.optString("photo_data_uri") != photoDataUri ||
                        profileRow.optBoolean("monitoring_enabled", false) != monitoringEnabled
                    if (needsProfileSync) {
                        upsertPublicProfile(uid, resolvedId, cleanName, photoDataUri, monitoringEnabled)
                    }
                    return@withLock resolvedId
                }

                // 2. Check if UID already claimed a row in hisab_ids (recovers partial earlier setup).
                val ownedId = findExistingHisabIdForUid(uid)
                if (ownedId != null) {
                    upsertPublicProfile(uid, ownedId, cleanName, photoDataUri, monitoringEnabled)
                    return@withLock ownedId
                }

                // 3. Reclaim localCachedId only if unowned or already owned by this exact UID.
                if (HisabIdGenerator.isValidFormat(localCachedId)) {
                    val cachedNormalized = HisabIdGenerator.normalize(localCachedId)
                    val idArr = remoteApi.restGetArray("hisab_ids", "hisab_id=eq.${enc(cachedNormalized)}&limit=1")
                    val cachedOwner = if (idArr.length() > 0) idArr.getJSONObject(0).optString("uid") else ""
                    if (cachedOwner == uid) {
                        upsertPublicProfile(uid, cachedNormalized, cleanName, photoDataUri, monitoringEnabled)
                        return@withLock cachedNormalized
                    } else if (idArr.length() == 0) {
                        val claimed = tryClaimHisabId(candidate = cachedNormalized, uid = uid)
                        if (claimed == ClaimOutcome.CLAIMED) {
                            upsertPublicProfile(uid, cachedNormalized, cleanName, photoDataUri, monitoringEnabled)
                            return@withLock cachedNormalized
                        }
                        val concurrentOwned = findExistingHisabIdForUid(uid)
                        if (concurrentOwned != null) {
                            upsertPublicProfile(uid, concurrentOwned, cleanName, photoDataUri, monitoringEnabled)
                            return@withLock concurrentOwned
                        }
                    }
                }

                // 4. Generate a fresh unique Hisab ID and persist permanently in hisab_ids + public_profiles.
                repeat(MAX_ID_GENERATION_ATTEMPTS) {
                    val candidate = HisabIdGenerator.normalize(idGenerator())
                    if (HisabIdGenerator.isValidFormat(candidate)) {
                        val check = remoteApi.restGetArray("hisab_ids", "hisab_id=eq.${enc(candidate)}&limit=1")
                        if (check.length() == 0) {
                            when (tryClaimHisabId(candidate = candidate, uid = uid)) {
                                ClaimOutcome.CLAIMED -> {
                                    upsertPublicProfile(uid, candidate, cleanName, photoDataUri, monitoringEnabled)
                                    return@withLock candidate
                                }
                                ClaimOutcome.CONFLICT -> {
                                    // Check if another concurrent session already saved an ID for this UID.
                                    val concurrentOwned = findExistingHisabIdForUid(uid)
                                    if (concurrentOwned != null) {
                                        upsertPublicProfile(uid, concurrentOwned, cleanName, photoDataUri, monitoringEnabled)
                                        return@withLock concurrentOwned
                                    }
                                }
                            }
                        }
                    }
                }
                error("Unable to allocate unique Hisab ID. Please retry.")
            }
        }
    }

    private enum class ClaimOutcome { CLAIMED, CONFLICT }

    private suspend fun tryClaimHisabId(candidate: String, uid: String): ClaimOutcome {
        return try {
            remoteApi.restInsert(
                "hisab_ids",
                JSONObject().put("hisab_id", candidate).put("uid", uid),
            )
            ClaimOutcome.CLAIMED
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (isConflictError(t)) ClaimOutcome.CONFLICT else throw t
        }
    }

    private fun isConflictError(t: Throwable): Boolean {
        val msg = (t.message ?: "").lowercase()
        return msg.contains("23505") ||
            msg.contains("duplicate") ||
            msg.contains("already exists") ||
            msg.contains("unique") ||
            msg.contains("409") ||
            msg.contains("conflict")
    }

    private suspend fun findExistingHisabIdForUid(uid: String): String? {
        val arr = remoteApi.restGetArray("hisab_ids", "uid=eq.${enc(uid)}&limit=1")
        if (arr.length() == 0) return null
        val raw = arr.getJSONObject(0).optString("hisab_id")
        return raw.takeIf { HisabIdGenerator.isValidFormat(it) }?.let { HisabIdGenerator.normalize(it) }
    }

    private suspend fun upsertPublicProfile(
        uid: String,
        hisabId: String,
        cleanName: String,
        photoDataUri: String,
        monitoringEnabled: Boolean,
    ) {
        remoteApi.restUpsert(
            "public_profiles",
            JSONObject()
                .put("uid", uid)
                .put("hisab_id", hisabId)
                .put("display_name", cleanName)
                .put("photo_data_uri", photoDataUri)
                .put("monitoring_enabled", monitoringEnabled),
            onConflict = "uid",
        )
    }

    suspend fun lookupUserByHisabId(rawId: String): Result<PublicProfileDoc?> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            val clean = HisabIdGenerator.normalize(rawId)
            if (!HisabIdGenerator.isValidFormat(clean)) return@runCatchingSafe null
            val idArr = remoteApi.restGetArray("hisab_ids", "hisab_id=eq.${enc(clean)}&limit=1")
            if (idArr.length() > 0) {
                val targetUid = idArr.getJSONObject(0).optString("uid")
                if (targetUid.isBlank() || targetUid == uid) return@runCatchingSafe null
                if (isBlockedEitherWay(uid, targetUid)) return@runCatchingSafe null
                val pubArr = remoteApi.restGetArray("public_profiles", "uid=eq.${enc(targetUid)}&limit=1")
                return@runCatchingSafe if (pubArr.length() == 0) null else parsePublicProfile(pubArr.getJSONObject(0))
            }
            // Fallback lookup by public_profiles.hisab_id if hisab_ids entry was not yet synced.
            val pubArr = remoteApi.restGetArray("public_profiles", "hisab_id=eq.${enc(clean)}&limit=1")
            if (pubArr.length() == 0) return@runCatchingSafe null
            val profile = parsePublicProfile(pubArr.getJSONObject(0))
            if (profile.uid.isBlank() || profile.uid == uid) return@runCatchingSafe null
            if (isBlockedEitherWay(uid, profile.uid)) return@runCatchingSafe null
            profile
        }
    }

    private val recentFriendRequestTimestamps = mutableListOf<Long>()

    private fun checkAndRecordRequestRateLimit(nowMillis: Long = System.currentTimeMillis()): Boolean =
        synchronized(recentFriendRequestTimestamps) {
            val windowStart = nowMillis - REQUEST_RATE_WINDOW_MS
            recentFriendRequestTimestamps.removeAll { it < windowStart }
            if (recentFriendRequestTimestamps.size >= MAX_REQUESTS_PER_WINDOW) return false
            recentFriendRequestTimestamps.add(nowMillis)
            true
        }

    suspend fun sendFriendRequest(myProfile: PublicProfileDoc, target: PublicProfileDoc): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatchingSafe {
                val uid = requireUid()
                if (!checkAndRecordRequestRateLimit()) {
                    throw IllegalStateException(SocialValidationError.RATE_LIMITED.name)
                }
                val friends = fetchMyFriends(uid).map { it.peerUid(uid) }.toSet()
                val blocked = isBlockedEitherWay(uid, target.uid)
                val outId = SocialDomainRules.requestDocId(uid, target.uid)
                val inId = SocialDomainRules.requestDocId(target.uid, uid)
                val outArr = remoteApi.restGetArray("friend_requests", "id=eq.${enc(outId)}&limit=1")
                val inArr = remoteApi.restGetArray("friend_requests", "id=eq.${enc(inId)}&limit=1")
                val outStatus = if (outArr.length() > 0) outArr.getJSONObject(0).optString("status") else ""
                val inStatus = if (inArr.length() > 0) inArr.getJSONObject(0).optString("status") else ""
                val pendingOutgoing = if (outStatus == "PENDING") setOf(target.uid) else emptySet()
                val pendingIncoming = if (inStatus == "PENDING") setOf(target.uid) else emptySet()
                val validation = SocialDomainRules.validateFriendRequest(
                    myUid = uid,
                    targetUid = target.uid,
                    friendUids = friends,
                    blockedEitherWay = blocked,
                    pendingOutgoingUids = pendingOutgoing,
                    pendingIncomingUids = pendingIncoming,
                )
                require(validation == SocialValidationError.NONE) { validation.name }

                val resolvedMyHisabId = myProfile.hisabId.ifBlank { findExistingHisabIdForUid(uid).orEmpty() }
                if (outArr.length() > 0 && outStatus != "PENDING") {
                    remoteApi.restDelete("friend_requests", "id=eq.${enc(outId)}&from_uid=eq.${enc(uid)}")
                }
                try {
                    remoteApi.restInsert(
                        "friend_requests",
                        JSONObject()
                            .put("id", outId)
                            .put("from_uid", uid)
                            .put("from_hisab_id", resolvedMyHisabId.take(12))
                            .put("from_name", myProfile.displayName.take(100))
                            .put("to_uid", target.uid)
                            .put("to_hisab_id", target.hisabId.take(12))
                            .put("to_name", target.displayName.take(100))
                            .put("status", "PENDING")
                            .put("participants", JSONArray(listOf(uid, target.uid))),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    if (isConflictError(t)) {
                        val reverseArr = remoteApi.restGetArray("friend_requests", "id=eq.${enc(inId)}&limit=1")
                        val reversePending = reverseArr.length() > 0 && reverseArr.getJSONObject(0).optString("status") == "PENDING"
                        throw IllegalStateException(
                            if (reversePending) SocialValidationError.PENDING_INCOMING.name
                            else SocialValidationError.PENDING_OUTGOING.name,
                        )
                    }
                    throw t
                }
            }
        }

    suspend fun respondFriendRequest(req: FriendRequestDoc, accept: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatchingSafe {
                val uid = requireUid()
                require(req.toUid == uid) { "Only recipient can respond." }
                require(req.fromUid.isNotBlank() && req.fromUid != uid) { "Invalid friend request sender." }
                require(req.status == "PENDING") { "Friend request is no longer pending." }
                if (!accept) {
                    remoteApi.restPatch(
                        "friend_requests",
                        "id=eq.${enc(req.id)}&to_uid=eq.${enc(uid)}&status=eq.PENDING",
                        JSONObject().put("status", "REJECTED"),
                    )
                    return@runCatchingSafe
                }
                val myArr = remoteApi.restGetArray("public_profiles", "uid=eq.${enc(uid)}&limit=1")
                val fromArr = remoteApi.restGetArray("public_profiles", "uid=eq.${enc(req.fromUid)}&limit=1")
                val myPub = if (myArr.length() > 0) parsePublicProfile(myArr.getJSONObject(0)) else null
                val fromPub = if (fromArr.length() > 0) parsePublicProfile(fromArr.getJSONObject(0)) else null
                val (u1, u2) = if (req.fromUid.lowercase() <= uid.lowercase()) {
                    req.fromUid to uid
                } else {
                    uid to req.fromUid
                }
                val edgeId = SocialDomainRules.canonicalPairId(req.fromUid, uid)
                val u1Pub = if (u1 == uid) myPub else fromPub
                val u2Pub = if (u2 == uid) myPub else fromPub

                remoteApi.restPatch(
                    "friend_requests",
                    "id=eq.${enc(req.id)}&to_uid=eq.${enc(uid)}&status=eq.PENDING",
                    JSONObject().put("status", "ACCEPTED"),
                )
                remoteApi.restUpsert(
                    "friendships",
                    JSONObject()
                        .put("id", edgeId)
                        .put("users", JSONArray(listOf(u1, u2)))
                        .put("uid1", u1)
                        .put("uid1_name", u1Pub?.displayName ?: if (u1 == req.fromUid) req.fromName else req.toName)
                        .put("uid1_hisab_id", u1Pub?.hisabId ?: if (u1 == req.fromUid) req.fromHisabId else req.toHisabId)
                        .put("uid1_photo_data_uri", u1Pub?.photoDataUri ?: "")
                        .put("uid2", u2)
                        .put("uid2_name", u2Pub?.displayName ?: if (u2 == req.fromUid) req.fromName else req.toName)
                        .put("uid2_hisab_id", u2Pub?.hisabId ?: if (u2 == req.fromUid) req.fromHisabId else req.toHisabId)
                        .put("uid2_photo_data_uri", u2Pub?.photoDataUri ?: ""),
                    onConflict = "id",
                )
            }
        }

    suspend fun cancelFriendRequest(reqId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            remoteApi.restDelete("friend_requests", "id=eq.${enc(reqId)}&from_uid=eq.${enc(uid)}")
        }
    }

    suspend fun unfriend(friendUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            val edgeId = SocialDomainRules.canonicalPairId(uid, friendUid)
            val grant1 = SocialDomainRules.grantDocId(uid, friendUid)
            val grant2 = SocialDomainRules.grantDocId(friendUid, uid)
            remoteApi.restDelete("friendships", "id=eq.${enc(edgeId)}")
            remoteApi.restDelete("monitoring_grants", "id=eq.${enc(grant1)}")
            remoteApi.restDelete("monitoring_grants", "id=eq.${enc(grant2)}")
        }
    }

    suspend fun blockUser(targetUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            require(uid != targetUid) { "Cannot block yourself." }
            val blockId = SocialDomainRules.blockDocId(uid, targetUid)
            val edgeId = SocialDomainRules.canonicalPairId(uid, targetUid)
            val reqOut = SocialDomainRules.requestDocId(uid, targetUid)
            val reqIn = SocialDomainRules.requestDocId(targetUid, uid)
            val g1 = SocialDomainRules.grantDocId(uid, targetUid)
            val g2 = SocialDomainRules.grantDocId(targetUid, uid)
            remoteApi.restUpsert(
                "blocks",
                JSONObject()
                    .put("id", blockId)
                    .put("blocker_uid", uid)
                    .put("blocked_uid", targetUid),
                onConflict = "id",
            )
            remoteApi.restDelete("friendships", "id=eq.${enc(edgeId)}")
            remoteApi.restDelete("friend_requests", "id=eq.${enc(reqOut)}")
            remoteApi.restDelete("friend_requests", "id=eq.${enc(reqIn)}")
            remoteApi.restDelete("monitoring_grants", "id=eq.${enc(g1)}")
            remoteApi.restDelete("monitoring_grants", "id=eq.${enc(g2)}")
        }
    }

    suspend fun unblockUser(targetUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            remoteApi.restDelete("blocks", "id=eq.${enc(SocialDomainRules.blockDocId(uid, targetUid))}")
        }
    }

    suspend fun sendMonitoringRequest(
        myProfile: PublicProfileDoc,
        target: PublicProfileDoc,
        scopes: List<String>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            val cleanScopes = SocialDomainRules.sanitizeScopes(scopes)
            val friendUids = fetchMyFriends(uid).map { it.peerUid(uid) }.toSet()
            val blocked = isBlockedEitherWay(uid, target.uid)
            val validation = SocialDomainRules.validateMonitoringRequest(uid, target, friendUids, blocked, cleanScopes)
            require(validation == SocialValidationError.NONE) { "Monitoring request blocked: $validation" }

            val reqId = SocialDomainRules.requestDocId(uid, target.uid)
            val existingArr = remoteApi.restGetArray("monitoring_requests", "id=eq.${enc(reqId)}&limit=1")
            if (existingArr.length() > 0 && existingArr.getJSONObject(0).optString("status") != "PENDING") {
                remoteApi.restDelete("monitoring_requests", "id=eq.${enc(reqId)}")
            }
            remoteApi.restInsert(
                "monitoring_requests",
                JSONObject()
                    .put("id", reqId)
                    .put("viewer_uid", uid)
                    .put("viewer_name", myProfile.displayName.take(100))
                    .put("viewer_hisab_id", myProfile.hisabId.take(12))
                    .put("owner_uid", target.uid)
                    .put("owner_name", target.displayName.take(100))
                    .put("owner_hisab_id", target.hisabId.take(12))
                    .put("requested_scopes", JSONArray(cleanScopes))
                    .put("status", "PENDING")
                    .put("participants", JSONArray(listOf(uid, target.uid))),
            )
            appendAuditLog(
                ownerUid = target.uid,
                viewerUid = uid,
                viewerName = myProfile.displayName,
                actorUid = uid,
                action = "REQUESTED",
                scopes = cleanScopes,
                note = "Requested read-only monitoring access",
            )
        }
    }

    suspend fun approveMonitoringRequest(
        req: MonitoringRequestDoc,
        approvedScopes: List<String>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            require(req.ownerUid == uid) { "Only owner can approve monitoring request." }
            val cleanScopes = SocialDomainRules.sanitizeScopes(approvedScopes)
            require(cleanScopes.isNotEmpty()) { "Select at least one permission scope." }
            val grantId = SocialDomainRules.grantDocId(uid, req.viewerUid)
            remoteApi.restPatch("monitoring_requests", "id=eq.${enc(req.id)}", JSONObject().put("status", "APPROVED"))
            remoteApi.restUpsert(
                "monitoring_grants",
                JSONObject()
                    .put("id", grantId)
                    .put("owner_uid", uid)
                    .put("owner_name", req.ownerName)
                    .put("owner_hisab_id", req.ownerHisabId)
                    .put("viewer_uid", req.viewerUid)
                    .put("viewer_name", req.viewerName)
                    .put("viewer_hisab_id", req.viewerHisabId)
                    .put("scopes", JSONArray(cleanScopes))
                    .put("active", true),
                onConflict = "id",
            )
            appendAuditLog(
                ownerUid = uid,
                viewerUid = req.viewerUid,
                viewerName = req.viewerName,
                actorUid = uid,
                action = "GRANTED",
                scopes = cleanScopes,
                note = "Approved read-only access",
            )
        }
    }

    suspend fun rejectMonitoringRequest(req: MonitoringRequestDoc): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            require(req.ownerUid == uid) { "Only owner can reject monitoring request." }
            remoteApi.restPatch("monitoring_requests", "id=eq.${enc(req.id)}", JSONObject().put("status", "REJECTED"))
        }
    }

    suspend fun updateGrantScopes(grant: MonitoringGrantDoc, newScopes: List<String>): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatchingSafe {
                val uid = requireUid()
                require(grant.ownerUid == uid) { "Only owner can modify grant scopes." }
                val clean = SocialDomainRules.sanitizeScopes(newScopes)
                if (clean.isEmpty()) {
                    revokeGrant(grant).getOrThrow()
                    return@runCatchingSafe
                }
                remoteApi.restPatch(
                    "monitoring_grants",
                    "id=eq.${enc(grant.id)}",
                    JSONObject().put("scopes", JSONArray(clean)).put("active", true),
                )
                appendAuditLog(
                    ownerUid = uid,
                    viewerUid = grant.viewerUid,
                    viewerName = grant.viewerName,
                    actorUid = uid,
                    action = "UPDATED",
                    scopes = clean,
                    note = "Updated shared scopes",
                )
            }
        }

    suspend fun revokeGrant(grant: MonitoringGrantDoc): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            require(grant.ownerUid == uid) { "Only owner can revoke access." }
            remoteApi.restDelete("monitoring_grants", "id=eq.${enc(grant.id)}")
            appendAuditLog(
                ownerUid = uid,
                viewerUid = grant.viewerUid,
                viewerName = grant.viewerName,
                actorUid = uid,
                action = "REVOKED",
                scopes = grant.scopes,
                note = "Owner revoked read-only access",
            )
        }
    }

    suspend fun disableMonitoringAndRevokeAll(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            remoteApi.restPatch(
                "public_profiles",
                "uid=eq.${enc(uid)}",
                JSONObject().put("monitoring_enabled", false),
            )
            val grants = remoteApi.restGetArray("monitoring_grants", "owner_uid=eq.${enc(uid)}")
            if (grants.length() > 0) {
                remoteApi.restDelete("monitoring_grants", "owner_uid=eq.${enc(uid)}")
                appendAuditLog(
                    ownerUid = uid,
                    viewerUid = uid,
                    viewerName = "All Viewers",
                    actorUid = uid,
                    action = "MONITORING_DISABLED",
                    scopes = emptyList(),
                    note = "Monitoring disabled by owner; all active grants revoked",
                )
            }
        }
    }

    suspend fun publishScopedSharedSummary(
        groupsSummary: String,
        budgetsSummary: String,
        periodSummary: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            val entries = listOf(
                MonitoringScope.SHARED_GROUPS.key to groupsSummary.take(1200),
                MonitoringScope.SHARED_BUDGETS.key to budgetsSummary.take(1200),
                MonitoringScope.SHARED_SUMMARIES.key to periodSummary.take(1200),
            )
            entries.forEach { (scopeKey, summary) ->
                remoteApi.restUpsert(
                    "shared_views",
                    JSONObject()
                        .put("owner_uid", uid)
                        .put("scope_key", scopeKey)
                        .put("summary", summary),
                    onConflict = "owner_uid,scope_key",
                )
            }
        }
    }

    suspend fun fetchPermittedSharedView(grant: MonitoringGrantDoc): Result<SharedScopeSnapshot> =
        withContext(Dispatchers.IO) {
            runCatchingSafe {
                val uid = requireUid()
                require(grant.viewerUid == uid && grant.active) { "Access not permitted." }
                val allowed = SocialDomainRules.sanitizeScopes(grant.scopes)
                val arr = remoteApi.restGetArray("shared_views", "owner_uid=eq.${enc(grant.ownerUid)}")
                var groups: String? = null
                var budgets: String? = null
                var period: String? = null
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("scope_key")
                    if (key !in allowed) continue
                    val text = obj.optString("summary")
                    when (key) {
                        MonitoringScope.SHARED_GROUPS.key -> groups = text
                        MonitoringScope.SHARED_BUDGETS.key -> budgets = text
                        MonitoringScope.SHARED_SUMMARIES.key -> period = text
                    }
                }
                appendAuditLog(
                    ownerUid = grant.ownerUid,
                    viewerUid = uid,
                    viewerName = grant.viewerName,
                    actorUid = uid,
                    action = "VIEWED",
                    scopes = grant.scopes,
                    note = "Viewed permitted shared scopes",
                )
                SharedScopeSnapshot(
                    ownerUid = grant.ownerUid,
                    ownerName = grant.ownerName,
                    scopes = grant.scopes,
                    groupsSummary = groups,
                    budgetsSummary = budgets,
                    periodSummary = period,
                )
            }
        }

    suspend fun loadSocialState(cachedHisabId: String = ""): Result<SocialUiSnapshot> = withContext(Dispatchers.IO) {
        runCatchingSafe {
            val uid = requireUid()
            val pubArr = remoteApi.restGetArray("public_profiles", "uid=eq.${enc(uid)}&limit=1")
            val profileHisabId = if (pubArr.length() > 0) pubArr.getJSONObject(0).optString("hisab_id") else ""
            val hisabId = profileHisabId.ifBlank { findExistingHisabIdForUid(uid).orEmpty() }.ifBlank { cachedHisabId }
            val friends = fetchMyFriends(uid)

            val reqArr = remoteApi.restGetArray("friend_requests", "or=(from_uid.eq.${enc(uid)},to_uid.eq.${enc(uid)})")
            val allReqs = buildList { for (i in 0 until reqArr.length()) reqArr.optJSONObject(i)?.let { add(parseFriendRequest(it)) } }

            val blockArr = remoteApi.restGetArray("blocks", "blocker_uid=eq.${enc(uid)}")
            val blocks = buildList { for (i in 0 until blockArr.length()) blockArr.optJSONObject(i)?.let { add(parseBlock(it)) } }

            val monArr = remoteApi.restGetArray("monitoring_requests", "or=(viewer_uid.eq.${enc(uid)},owner_uid.eq.${enc(uid)})")
            val monReqs = buildList { for (i in 0 until monArr.length()) monArr.optJSONObject(i)?.let { add(parseMonitoringRequest(it)) } }

            val myGrantArr = remoteApi.restGetArray("monitoring_grants", "owner_uid=eq.${enc(uid)}&active=eq.true")
            val myGrants = buildList { for (i in 0 until myGrantArr.length()) myGrantArr.optJSONObject(i)?.let { add(parseMonitoringGrant(it)) } }

            val viewGrantArr = remoteApi.restGetArray("monitoring_grants", "viewer_uid=eq.${enc(uid)}&active=eq.true")
            val grantsICanView = buildList { for (i in 0 until viewGrantArr.length()) viewGrantArr.optJSONObject(i)?.let { add(parseMonitoringGrant(it)) } }

            val logArr = remoteApi.restGetArray("monitoring_logs", "owner_uid=eq.${enc(uid)}&order=created_at.desc&limit=30")
            val ownerLogs = buildList { for (i in 0 until logArr.length()) logArr.optJSONObject(i)?.let { add(parseMonitoringLog(it)) } }

            SocialUiSnapshot(
                myHisabId = hisabId,
                friends = friends,
                incomingFriendRequests = allReqs.filter { it.toUid == uid && it.status == "PENDING" },
                outgoingFriendRequests = allReqs.filter { it.fromUid == uid && it.status == "PENDING" },
                blockedUsers = blocks,
                incomingMonitoringRequests = monReqs.filter { it.ownerUid == uid && it.status == "PENDING" },
                outgoingMonitoringRequests = monReqs.filter { it.viewerUid == uid && it.status == "PENDING" },
                myGrantsToViewers = myGrants,
                grantsICanView = grantsICanView,
                auditLogs = ownerLogs,
                isLoading = false,
            )
        }
    }

    private suspend fun fetchMyFriends(uid: String): List<FriendshipDoc> {
        val arr = remoteApi.restGetArray("friendships", "or=(uid1.eq.${enc(uid)},uid2.eq.${enc(uid)})")
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(parseFriendship(it)) }
            }
        }
    }

    private suspend fun isBlockedEitherWay(uidA: String, uidB: String): Boolean {
        val b1 = SocialDomainRules.blockDocId(uidA, uidB)
        val b2 = SocialDomainRules.blockDocId(uidB, uidA)
        val arr = remoteApi.restGetArray("blocks", "or=(id.eq.${enc(b1)},id.eq.${enc(b2)})&limit=1")
        return arr.length() > 0
    }

    private suspend fun appendAuditLog(
        ownerUid: String,
        viewerUid: String,
        viewerName: String,
        actorUid: String,
        action: String,
        scopes: List<String>,
        note: String,
    ) {
        val id = "log_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        remoteApi.restInsert(
            "monitoring_logs",
            JSONObject()
                .put("id", id)
                .put("owner_uid", ownerUid)
                .put("viewer_uid", viewerUid)
                .put("viewer_name", viewerName.take(100))
                .put("actor_uid", actorUid)
                .put("action", action)
                .put("scopes", JSONArray(scopes))
                .put("note", note.take(300)),
        )
    }

    private companion object {
        const val REQUEST_RATE_WINDOW_MS = 10 * 60 * 1000L
        const val MAX_REQUESTS_PER_WINDOW = 10
        const val MAX_ID_GENERATION_ATTEMPTS = 8
    }
}
