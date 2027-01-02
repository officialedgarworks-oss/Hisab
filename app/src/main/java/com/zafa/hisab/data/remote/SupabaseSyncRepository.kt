package com.zafa.hisab.data.remote

import android.content.Context
import android.util.Log
import com.zafa.hisab.data.local.AccountEntity
import com.zafa.hisab.data.local.BudgetEntity
import com.zafa.hisab.data.local.JournalEntryEntity
import com.zafa.hisab.data.local.TransactionEntity
import com.zafa.hisab.data.local.UserPreferences
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

data class CloudTransactionDoc(
    val id: String = "",
    val userId: String = "",
    val txType: String = "EXPENSE",
    val amountMinor: Long = 0L,
    val originalCurrency: String = "BDT",
    val reportingAmountMinor: Long = 0L,
    val reportingCurrency: String = "BDT",
    val exchangeRate: String = "1.00",
    val categoryId: String? = null,
    val accountId: String = "",
    val toAccountId: String? = null,
    val txTimestampMillis: Long = 0L,
    val description: String = "",
    val merchant: String = "",
    val notes: String = "",
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

class SupabaseSyncRepository(context: Context? = null) {
    init {
        if (context != null) {
            SupabaseClient.init(context)
        }
    }

    private fun requireUserId(): String =
        SupabaseClient.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Sign in required before accessing cloud sync.")

    private fun safeDocId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)

    data class RemoteAppearanceSnapshot(
        val appliedThemeId: String? = null,
        val unlockedThemeIds: Set<String> = emptySet(),
        val selectedFontId: String? = null,
        val unlockedFontIds: Set<String> = emptySet(),
        val experienceProfile: String? = null,
        val experienceProfileUpdatedAt: Long = 0L,
    )

    suspend fun syncProfile(prefs: UserPreferences, displayName: String?): Result<Unit> = runSafe("syncProfile") {
        val uid = requireUserId()
        val payload = JSONObject().apply {
            put("user_id", uid)
            put("display_name", displayName?.take(100) ?: JSONObject.NULL)
            put("language_code", prefs.language.code)
            put("default_currency", prefs.defaultCurrency.take(5))
            put("theme_mode", prefs.themeMode.key)
            put("applied_theme_id", prefs.appliedThemeId.key)
            put("selected_font_id", prefs.selectedFontId.key)
            put("unlocked_theme_ids", JSONArray(prefs.unlockedThemeIds.sorted().take(20)))
            put("unlocked_font_ids", JSONArray(prefs.unlockedFontIds.sorted().take(20)))
            put("experience_profile", prefs.experienceProfile.key)
            put("experience_profile_updated_at", prefs.experienceProfileUpdatedAt.coerceAtLeast(0L))
        }
        SupabaseClient.restUpsert("profiles", payload, onConflict = "user_id")
    }

    suspend fun fetchAppearancePreferences(): Result<RemoteAppearanceSnapshot> = runSafe("fetchAppearancePreferences") {
        val uid = requireUserId()
        val arr = SupabaseClient.restGetArray("profiles", "user_id=eq.${SupabaseClient.enc(uid)}&limit=1")
        if (arr.length() == 0) return@runSafe RemoteAppearanceSnapshot()
        val obj = arr.getJSONObject(0)
        RemoteAppearanceSnapshot(
            appliedThemeId = obj.optString("applied_theme_id").takeIf { it.isNotBlank() },
            unlockedThemeIds = jsonArrayToStringSet(obj.optJSONArray("unlocked_theme_ids")),
            selectedFontId = obj.optString("selected_font_id").takeIf { it.isNotBlank() },
            unlockedFontIds = jsonArrayToStringSet(obj.optJSONArray("unlocked_font_ids")),
            experienceProfile = obj.optString("experience_profile").takeIf { it.isNotBlank() },
            experienceProfileUpdatedAt = obj.optLong("experience_profile_updated_at", 0L),
        )
    }

    suspend fun pushAccount(account: AccountEntity): Result<Unit> = runSafe("pushAccount") {
        val uid = requireUserId()
        val payload = JSONObject().apply {
            put("user_id", uid)
            put("id", safeDocId(account.id))
            put("name", account.name.take(80))
            put("account_type", account.accountType)
            put("currency", account.currency.take(5))
            put("opening_balance_minor", account.openingBalanceMinor)
            put("credit_limit_minor", account.creditLimitMinor.coerceAtLeast(0L))
            put("archived", account.archived)
        }
        SupabaseClient.restUpsert("accounts", payload, onConflict = "user_id,id")
    }

    suspend fun pushTransaction(tx: TransactionEntity): Result<Unit> = runSafe("pushTransaction") {
        val uid = requireUserId()
        val payload = JSONObject().apply {
            put("user_id", uid)
            put("id", safeDocId(tx.id))
            put("tx_type", tx.txType)
            put("amount_minor", tx.amountMinor.coerceAtLeast(0L))
            put("original_currency", tx.originalCurrency.take(5))
            put("reporting_amount_minor", tx.reportingAmountMinor.coerceAtLeast(0L))
            put("reporting_currency", tx.reportingCurrency.take(5))
            put("exchange_rate", tx.exchangeRate.take(24).ifBlank { "1.00" })
            put("category_id", tx.categoryId?.take(128) ?: JSONObject.NULL)
            put("account_id", tx.accountId.take(128))
            put("to_account_id", tx.toAccountId?.take(128) ?: JSONObject.NULL)
            put("tx_timestamp_millis", tx.txTimestampMillis.coerceAtLeast(1L))
            put("description", tx.description.take(240))
            put("merchant", tx.merchant.take(120))
            put("notes", tx.notes.take(1000))
        }
        SupabaseClient.restUpsert("transactions", payload, onConflict = "user_id,id")
    }

    suspend fun deleteTransaction(txId: String): Result<Unit> = runSafe("deleteTransaction") {
        val uid = requireUserId()
        val id = safeDocId(txId)
        SupabaseClient.restDelete(
            "transactions",
            "user_id=eq.${SupabaseClient.enc(uid)}&id=eq.${SupabaseClient.enc(id)}",
        )
    }

    suspend fun pushBudget(budget: BudgetEntity): Result<Unit> = runSafe("pushBudget") {
        val uid = requireUserId()
        val payload = JSONObject().apply {
            put("user_id", uid)
            put("id", safeDocId(budget.id))
            put("name", budget.name.take(80))
            put("category_id", budget.categoryId?.take(128) ?: JSONObject.NULL)
            put("period", budget.period)
            put("limit_minor", budget.limitMinor.coerceAtLeast(0L))
            put("assigned_minor", budget.assignedMinor.coerceAtLeast(0L))
            put("group_type", budget.groupType)
            put("rollover", budget.rollover)
            put("start_date_millis", budget.startDateMillis ?: JSONObject.NULL)
            put("end_date_millis", budget.endDateMillis ?: JSONObject.NULL)
            put("notes", budget.notes.take(500))
        }
        SupabaseClient.restUpsert("budgets", payload, onConflict = "user_id,id")
    }

    suspend fun pushJournal(entry: JournalEntryEntity): Result<Unit> = runSafe("pushJournal") {
        val uid = requireUserId()
        val payload = JSONObject().apply {
            put("user_id", uid)
            put("id", safeDocId(entry.id))
            put("title", entry.title.take(160).ifBlank { "Note" })
            put("content", entry.content.take(4000))
            put("mood", entry.mood.take(32))
            put("entry_date_millis", entry.entryDateMillis.coerceAtLeast(1L))
        }
        SupabaseClient.restUpsert("journal_entries", payload, onConflict = "user_id,id")
    }

    suspend fun fetchTransactions(): Result<List<TransactionEntity>> = runSafe("fetchTransactions") {
        val uid = requireUserId()
        val arr = SupabaseClient.restGetArray(
            "transactions",
            "user_id=eq.${SupabaseClient.enc(uid)}&order=tx_timestamp_millis.desc",
        )
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ts = obj.optLong("tx_timestamp_millis", 0L)
                    .takeIf { it > 0L } ?: System.currentTimeMillis()
                add(
                    TransactionEntity(
                        id = obj.optString("id"),
                        txType = obj.optString("tx_type", "EXPENSE"),
                        amountMinor = obj.optLong("amount_minor", 0L),
                        originalCurrency = obj.optString("original_currency", "BDT"),
                        reportingAmountMinor = obj.optLong("reporting_amount_minor", 0L),
                        reportingCurrency = obj.optString("reporting_currency", "BDT"),
                        exchangeRate = obj.optString("exchange_rate", "1.00"),
                        categoryId = obj.optString("category_id").takeIf { it.isNotBlank() && it != "null" },
                        accountId = obj.optString("account_id"),
                        toAccountId = obj.optString("to_account_id").takeIf { it.isNotBlank() && it != "null" },
                        txTimestampMillis = ts,
                        description = obj.optString("description"),
                        merchant = obj.optString("merchant"),
                        notes = obj.optString("notes"),
                        syncState = "SYNCED",
                        createdAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("created_at")).takeIf { it > 0L } ?: ts,
                        updatedAtMillis = SupabaseTimestamp.parseIsoMillis(obj.optString("updated_at")).takeIf { it > 0L } ?: ts,
                    ),
                )
            }
        }
    }

    suspend fun deleteUserCloudRoot(): Result<Unit> = runSafe("deleteUserCloudRoot") {
        val uid = requireUserId()
        val filter = "user_id=eq.${SupabaseClient.enc(uid)}"
        SupabaseClient.restDelete("transactions", filter)
        SupabaseClient.restDelete("budgets", filter)
        SupabaseClient.restDelete("accounts", filter)
        SupabaseClient.restDelete("journal_entries", filter)
        SupabaseClient.restDelete("profiles", filter)
    }

    private suspend fun <T> runSafe(op: String, block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("SupabaseSync", "$op failed: ${e.message}")
        Result.failure(e)
    }

    private fun jsonArrayToStringSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        return buildSet {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }
}
