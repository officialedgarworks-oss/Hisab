package com.zafa.hisab.data.remote

import com.zafa.hisab.core.BudgetMetrics
import com.zafa.hisab.core.DeterministicBudgetAnalysis
import com.zafa.hisab.core.MoneyMath
import com.zafa.hisab.core.MonthlyReport
import com.zafa.hisab.data.local.AccountEntity
import com.zafa.hisab.data.local.BudgetEntity
import com.zafa.hisab.data.local.CategoryEntity
import com.zafa.hisab.data.local.DebtEntity
import com.zafa.hisab.data.local.RecurringBillEntity
import com.zafa.hisab.data.local.SavingsGoalEntity
import com.zafa.hisab.data.local.TransactionEntity
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.ui.ai.AiCategorySummaryItem
import com.zafa.hisab.ui.ai.AiChatMessage
import com.zafa.hisab.ui.ai.AiIntent
import com.zafa.hisab.ui.ai.AiParsedTurn
import com.zafa.hisab.ui.ai.AiProposedAction
import com.zafa.hisab.ui.ai.AiRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

private const val AGENT_TIMEOUT_MS = 45_000L

data class AiFinancialSnapshot(
    val currencyCode: String,
    val language: AppLanguage,
    val useBanglaDigits: Boolean,
    val liquidBalanceMinor: Long,
    val monthIncomeMinor: Long,
    val monthExpenseMinor: Long,
    val prevMonthExpenseMinor: Long,
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val budgets: List<BudgetEntity>,
    val budgetSpentMap: Map<String, Long>,
    val goals: List<SavingsGoalEntity>,
    val bills: List<RecurringBillEntity>,
    val debts: List<DebtEntity>,
    val recentTransactions: List<TransactionEntity>,
    val budgetAnalysis: DeterministicBudgetAnalysis?,
    val nowMillis: Long = System.currentTimeMillis(),
    val timeZone: TimeZone = TimeZone.getDefault(),
    val accountBalances: Map<String, Long> = emptyMap(),
    val budgetMetricsMap: Map<String, BudgetMetrics> = emptyMap(),
    val monthlyReports: List<MonthlyReport> = emptyList(),
)

object HisabAiAgent {

    private val responseSchemaJson: JSONObject = JSONObject().apply {
        put("type", "object")
        put(
            "properties",
            JSONObject().apply {
                put("replyText", JSONObject().put("type", "string").put("description", "Helpful, concise response in requested language."))
                put(
                    "intent",
                    JSONObject()
                        .put("type", "string")
                        .put(
                            "enum",
                            JSONArray(
                                listOf(
                                    "CHAT",
                                    "CREATE_TRANSACTION",
                                    "EDIT_TRANSACTION",
                                    "CREATE_DEBT",
                                    "CREATE_BUDGET",
                                    "ADJUST_BUDGET",
                                    "CREATE_GOAL",
                                    "CONTRIBUTE_GOAL",
                                    "CREATE_BILL",
                                    "ANALYZE_SPENDING",
                                    "MONTHLY_PLAN",
                                    "MONTHLY_REPORT",
                                    "ACCOUNT_BALANCE",
                                    "BUDGET_STATUS",
                                    "UPCOMING_BILLS",
                                    "ORGANIZE_CATEGORIES",
                                ),
                            ),
                        ),
                )
                put("isFactGrounded", JSONObject().put("type", "boolean"))
                put("isSuggestion", JSONObject().put("type", "boolean"))
                put("needsClarification", JSONObject().put("type", "boolean"))
                put("highlights", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")))
                put(
                    "categorySummary",
                    JSONObject()
                        .put("type", "array")
                        .put(
                            "items",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject().apply {
                                        put("categoryName", JSONObject().put("type", "string"))
                                        put("amountDisplay", JSONObject().put("type", "string"))
                                        put("note", JSONObject().put("type", "string"))
                                    },
                                ),
                        ),
                )
                put(
                    "proposedTransaction",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().apply {
                                put("targetTxId", JSONObject().put("type", "string"))
                                put("txType", JSONObject().put("type", "string"))
                                put("amountMajor", JSONObject().put("type", "number"))
                                put("categoryId", JSONObject().put("type", "string"))
                                put("accountId", JSONObject().put("type", "string"))
                                put("toAccountId", JSONObject().put("type", "string"))
                                put("description", JSONObject().put("type", "string"))
                                put("notes", JSONObject().put("type", "string"))
                                put("dateIso", JSONObject().put("type", "string"))
                            },
                        ),
                )
                put(
                    "proposedBudget",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().apply {
                                put("targetBudgetId", JSONObject().put("type", "string"))
                                put("name", JSONObject().put("type", "string"))
                                put("amountMajor", JSONObject().put("type", "number"))
                                put("period", JSONObject().put("type", "string"))
                                put("categoryId", JSONObject().put("type", "string"))
                                put("notes", JSONObject().put("type", "string"))
                            },
                        ),
                )
                put(
                    "proposedGoal",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().apply {
                                put("title", JSONObject().put("type", "string"))
                                put("targetMajor", JSONObject().put("type", "number"))
                                put("savedMajor", JSONObject().put("type", "number"))
                                put("targetDays", JSONObject().put("type", "integer"))
                                put("categoryLabel", JSONObject().put("type", "string"))
                            },
                        ),
                )
                put(
                    "proposedDebt",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().apply {
                                put("personName", JSONObject().put("type", "string"))
                                put("direction", JSONObject().put("type", "string"))
                                put("amountMajor", JSONObject().put("type", "number"))
                                put("dueDateIso", JSONObject().put("type", "string"))
                                put("notes", JSONObject().put("type", "string"))
                            },
                        ),
                )
                put(
                    "proposedSavingsContribution",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().apply {
                                put("goalId", JSONObject().put("type", "string"))
                                put("goalTitle", JSONObject().put("type", "string"))
                                put("amountMajor", JSONObject().put("type", "number"))
                            },
                        ),
                )
                put(
                    "proposedBill",
                    JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject().apply {
                                put("title", JSONObject().put("type", "string"))
                                put("amountMajor", JSONObject().put("type", "number"))
                                put("billType", JSONObject().put("type", "string"))
                                put("schedule", JSONObject().put("type", "string"))
                                put("accountId", JSONObject().put("type", "string"))
                                put("categoryId", JSONObject().put("type", "string"))
                                put("dueDateIso", JSONObject().put("type", "string"))
                            },
                        ),
                )
            },
        )
        put(
            "required",
            JSONArray(
                listOf(
                    "replyText",
                    "intent",
                    "isFactGrounded",
                    "isSuggestion",
                    "needsClarification",
                    "highlights",
                    "categorySummary",
                ),
            ),
        )
    }

    private const val SYSTEM_INSTRUCTION =
        "You are Hisab AI (হিসাব AI), a friendly, natural, financially responsible personal finance assistant inside the Hisab Android app by ZaFa. " +
            "Understand Bangla, Banglish (Bengali written in English letters), and English seamlessly. " +
            "STRICT RULES: " +
            "1) NEVER invent, guess, or fabricate financial totals, balances, or transaction history not present in the context. " +
            "2) Clearly distinguish recorded facts (from context) from suggestions/estimates. No shame-based language. " +
            "3) If the user asks to log/edit a transaction, record lending/borrowing (preserve exact LENT vs BORROWED distinction), create/adjust a budget, create/contribute to a savings goal, or set up a recurring bill, " +
            "populate the matching proposed* object ONLY when amount > 0 is clear. Never say it is already saved; say you prepared a confirmation card for them to review and save. " +
            "4) If critical info is missing (e.g. amount, account, direction lent/borrowed, or goal target), set needsClarification=true and ask one short, helpful question. " +
            "5) Keep replies concise, warm, clear, and suited for mobile chat and voice playback (avoid markdown tables or long walls of text). " +
            "6) Match the user's language automatically: Bangla input -> natural Bangladeshi Bengali; English input -> English; Banglish/mixed -> respond naturally in the matching conversational style."

    fun isSupabaseConfigOrAuthError(error: Throwable): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is SupabaseException && (cur.statusCode == 401 || cur.errorCode == "SUPABASE_NOT_CONFIGURED" || cur.errorCode == "AUTH_REQUIRED")) {
                return true
            }
            val msg = cur.message.orEmpty().lowercase(Locale.US)
            if ("supabase is not configured" in msg || "sign in required" in msg || "auth_required" in msg) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    fun classifyAiErrorMessage(
        error: Throwable,
        isBn: Boolean,
        fallback: String,
    ): String {
        val combinedMsg = buildString {
            var cur: Throwable? = error
            var depth = 0
            while (cur != null && depth < 4) {
                append(cur.message.orEmpty()).append(' ')
                cur = cur.cause
                depth++
            }
        }.lowercase(Locale.US)

        return when {
            error is SupabaseException && error.errorCode == "SUPABASE_NOT_CONFIGURED" ||
                "supabase is not configured" in combinedMsg -> {
                if (isBn) "Supabase এখনও কনফিগার করা হয়নি। SUPABASE_URL এবং SUPABASE_ANON_KEY যুক্ত করে আবার চেষ্টা করুন।"
                else "Supabase is not configured yet. Add SUPABASE_URL and SUPABASE_ANON_KEY in your build secrets."
            }
            error is SupabaseException && (error.statusCode == 401 || error.errorCode == "AUTH_REQUIRED") ||
                "sign in required" in combinedMsg || "invalid or expired session" in combinedMsg -> {
                if (isBn) "হিসাব AI ব্যবহার করতে অনুগ্রহ করে আপনার অ্যাকাউন্টে সাইন ইন করুন।"
                else "Please sign in to your account to use Hisab AI."
            }
            "gemini_api_key" in combinedMsg -> {
                if (isBn) "Supabase Edge Function-এ GEMINI_API_KEY সেট করা নেই। অনুগ্রহ করে সেটআপ করে আবার চেষ্টা করুন।"
                else "Hisab AI needs GEMINI_API_KEY configured in your Supabase Edge Function secrets."
            }
            error is SupabaseException && error.statusCode == 404 -> {
                if (isBn) "Supabase-এ hisab-ai ফাংশনটি এখনও ডিপ্লয় করা হয়নি।"
                else "The hisab-ai Supabase Edge Function is not deployed yet."
            }
            error is TimeoutCancellationException ||
                "timeout" in combinedMsg || "deadline exceeded" in combinedMsg -> {
                if (isBn) "হিসাব AI থেকে উত্তর আসতে বেশি সময় লাগছে। অনুগ্রহ করে আবার চেষ্টা করুন।"
                else "Hisab AI timed out waiting for a response. Please try again."
            }
            "quota" in combinedMsg || "resource_exhausted" in combinedMsg ||
                "429" in combinedMsg || "rate limit" in combinedMsg -> {
                if (isBn) "এই মুহূর্তে AI ব্যবহারের সীমা পূর্ণ হয়েছে। কিছুক্ষণ পরে আবার চেষ্টা করুন।"
                else "AI request quota is temporarily reached. Please wait a moment and try again."
            }
            "unable to resolve host" in combinedMsg || "unknownhost" in combinedMsg ||
                "failed to connect" in combinedMsg || "network" in combinedMsg -> {
                if (isBn) "ইন্টারনেট সংযোগে সমস্যা হচ্ছে। সংযোগ পরীক্ষা করে আবার চেষ্টা করুন।"
                else "Network connection unavailable. Please check your internet and try again."
            }
            "403" in combinedMsg || "permission_denied" in combinedMsg -> {
                if (isBn) "হিসাব AI অ্যাক্সেস অনুমোদিত হয়নি। আপনার সাইন-ইন ও Supabase সেটআপ পরীক্ষা করুন।"
                else "Hisab AI access was denied. Check your sign-in session and Supabase Edge Function setup."
            }
            else -> fallback
        }
    }

    /**
     * Builds a compact, privacy-safe financial snapshot from real stored records only.
     * Deliberately excludes emails, UIDs, phone numbers, and friend identifiers.
     */
    fun buildFinancialContext(snapshot: AiFinancialSnapshot): String {
        val isBn = snapshot.language == AppLanguage.BN
        val cur = snapshot.currencyCode
        val bn = snapshot.useBanglaDigits
        fun fmt(minor: Long): String = MoneyMath.formatMoney(minor, cur, bn)
        val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = snapshot.timeZone }
        val todayIso = isoFmt.format(Date(snapshot.nowMillis))

        val sb = StringBuilder()
        sb.appendLine("Today: $todayIso | Currency: $cur | Preferred language: ${if (isBn) "Bangladeshi Bengali (বাংলা)" else "English"}")
        sb.appendLine("Recorded Totals (deterministic facts):")
        sb.appendLine("- Liquid balance: ${fmt(snapshot.liquidBalanceMinor)}")
        sb.appendLine("- This month income: ${fmt(snapshot.monthIncomeMinor)}")
        sb.appendLine("- This month expense: ${fmt(snapshot.monthExpenseMinor)}")
        sb.appendLine("- This month net: ${fmt(snapshot.monthIncomeMinor - snapshot.monthExpenseMinor)}")
        sb.appendLine("- Previous month expense: ${fmt(snapshot.prevMonthExpenseMinor)}")

        val activeAccounts = snapshot.accounts.filter { !it.archived }
        if (activeAccounts.isNotEmpty()) {
            sb.appendLine("Accounts (id | name | type):")
            activeAccounts.take(12).forEach { acc ->
                sb.appendLine("- ${acc.id} | ${acc.name} | ${acc.accountType}")
            }
        }

        val activeCats = snapshot.categories.filter { !it.archived }
        if (activeCats.isNotEmpty()) {
            sb.appendLine("Categories (id | kind | en | bn):")
            activeCats.take(24).forEach { c ->
                sb.appendLine("- ${c.id} | ${c.kind} | ${c.nameEn} | ${c.nameBn}")
            }
        }

        if (snapshot.budgets.isNotEmpty()) {
            sb.appendLine("Active Budgets (id | name | period | limit | spent):")
            snapshot.budgets.take(12).forEach { b ->
                val spent = snapshot.budgetSpentMap[b.id] ?: 0L
                sb.appendLine("- ${b.id} | ${b.name} | ${b.period} | ${fmt(b.limitMinor)} | spent ${fmt(spent)}")
            }
        }

        val analysis = snapshot.budgetAnalysis
        if (analysis != null && analysis.topSpendingCategories.isNotEmpty()) {
            sb.appendLine("Top spending categories this month:")
            analysis.topSpendingCategories.forEach { (en, bnName, amt) ->
                sb.appendLine("- $en ($bnName): ${fmt(amt)}")
            }
            if (analysis.topCategoryAnomalies.isNotEmpty()) {
                sb.appendLine("Spending spikes vs 3-month average:")
                analysis.topCategoryAnomalies.forEach { a ->
                    sb.appendLine("- ${a.categoryNameEn}: ${fmt(a.currentMonthMinor)} vs avg ${fmt(a.threeMonthAvgMinor)} (+${a.spikePercent}%)")
                }
            }
            if (!analysis.hasSufficientHistory) {
                sb.appendLine("Data note: limited history (${analysis.activeHistoryDays} days, ${analysis.totalExpenseCount} expenses).")
            }
        }

        val catLookup = snapshot.categories.associateBy { it.id }
        val startOfMonthCal = Calendar.getInstance(snapshot.timeZone).apply {
            timeInMillis = snapshot.nowMillis
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfMonth = startOfMonthCal.timeInMillis
        val endOfMonthExclusive = (startOfMonthCal.clone() as Calendar).apply {
            add(Calendar.MONTH, 1)
        }.timeInMillis
        val validTransactions = snapshot.recentTransactions.filter {
            !it.status.equals("CANCELLED", ignoreCase = true) &&
                !it.status.equals("DELETED", ignoreCase = true)
        }
        val monthExpensesByCat = validTransactions
            .filter { it.txType == "EXPENSE" && it.txTimestampMillis in startOfMonth until endOfMonthExclusive }
            .groupBy { it.categoryId ?: "other" }
            .mapValues { (_, list) -> list.sumOf { it.reportingAmountMinor } }
            .entries.sortedByDescending { it.value }
        if (monthExpensesByCat.isNotEmpty()) {
            sb.appendLine("Category breakdown (current month expenses):")
            monthExpensesByCat.take(10).forEach { (catId, amt) ->
                val cat = catLookup[catId]
                val label = cat?.let { "${it.nameEn} / ${it.nameBn}" } ?: catId
                sb.appendLine("- $label: ${fmt(amt)}")
            }
        }

        if (snapshot.goals.isNotEmpty()) {
            sb.appendLine("Savings Goals:")
            snapshot.goals.take(8).forEach { g ->
                sb.appendLine("- ${g.title}: saved ${fmt(g.savedMinor)} / target ${fmt(g.targetMinor)}${if (g.completed) " (done)" else ""}")
            }
        }

        val activeBills = snapshot.bills.filter { it.active }
        if (activeBills.isNotEmpty()) {
            sb.appendLine("Recurring Bills (active only):")
            activeBills.take(8).forEach { bill ->
                val statusTag = if (bill.nextDueMillis < snapshot.nowMillis) "overdue" else "upcoming"
                sb.appendLine("- ${bill.title} [${bill.billType}/${bill.schedule}/$statusTag]: ${fmt(bill.amountMinor)}, nextDue=${isoFmt.format(Date(bill.nextDueMillis))}")
            }
        }

        val openDebts = snapshot.debts.filter { !it.settled && it.remainingMinor > 0L }
        if (openDebts.isNotEmpty()) {
            val totalLent = openDebts.filter { it.direction == "LENT" }.sumOf { it.remainingMinor }
            val totalBorrowed = openDebts.filter { it.direction == "BORROWED" }.sumOf { it.remainingMinor }
            sb.appendLine("Open Dues totals (no personal contact details):")
            if (totalLent > 0L) sb.appendLine("- Total LENT (receivable): ${fmt(totalLent)}")
            if (totalBorrowed > 0L) sb.appendLine("- Total BORROWED (payable): ${fmt(totalBorrowed)}")
        }

        val recent = validTransactions.sortedByDescending { it.txTimestampMillis }.take(12)
        if (recent.isNotEmpty()) {
            sb.appendLine("Recent Transactions (id | date | type | amount | category | note):")
            recent.forEach { tx ->
                val catName = tx.categoryId?.let { catLookup[it]?.nameEn } ?: "Other"
                val desc = tx.description.ifBlank { tx.merchant }.ifBlank { "-" }.take(40)
                sb.appendLine("- ${tx.id} | ${isoFmt.format(Date(tx.txTimestampMillis))} | ${tx.txType} | ${fmt(tx.amountMinor)} | $catName | $desc")
            }
        }
        return sb.toString()
    }

    suspend fun sendMessage(
        userMessage: String,
        history: List<AiChatMessage>,
        snapshot: AiFinancialSnapshot,
        onStreamProgress: (Int) -> Unit = {},
    ): AiParsedTurn {
        val cleanInput = userMessage.trim().take(1200)
        if (cleanInput.isEmpty()) {
            throw IllegalArgumentException("Message cannot be empty.")
        }

        val contextBlock = buildFinancialContext(snapshot)
        val recentTurns = history
            .filter { it.role == AiRole.USER || it.role == AiRole.ASSISTANT }
            .takeLast(6)
            .joinToString("\n") { msg ->
                val who = if (msg.role == AiRole.USER) "User" else "HisabAI"
                "$who: ${msg.text.take(280)}"
            }

        val prompt = buildString {
            appendLine("=== USER FINANCIAL CONTEXT ===")
            appendLine(contextBlock)
            if (recentTurns.isNotBlank()) {
                appendLine("=== RECENT CONVERSATION ===")
                appendLine(recentTurns)
            }
            appendLine("=== NEW USER MESSAGE ===")
            appendLine(cleanInput)
            appendLine("Respond ONLY with valid JSON matching the schema.")
        }

        val payload = JSONObject()
            .put("mode", "agent")
            .put("prompt", prompt)
            .put("systemInstruction", SYSTEM_INSTRUCTION)
            .put("responseSchema", responseSchemaJson)

        val response = try {
            withTimeout(AGENT_TIMEOUT_MS) {
                SupabaseClient.invokeEdgeFunction("hisab-ai", payload)
            }
        } catch (e: TimeoutCancellationException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }

        val jsonText = response.optString("text")
        val modelUsed = response.optString("model").ifBlank { "gemini-2.5-flash" }
        onStreamProgress(jsonText.length)

        if (jsonText.isBlank()) {
            throw IllegalStateException("AI returned an empty response.")
        }

        return parseAgentResponseJson(jsonText, snapshot, modelUsed)
    }

    fun parseAgentResponseJson(
        jsonString: String,
        snapshot: AiFinancialSnapshot,
        modelUsed: String,
    ): AiParsedTurn {
        val cleaned = jsonString.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val json = try {
            JSONObject(cleaned)
        } catch (e: org.json.JSONException) {
            val isBn = snapshot.language == AppLanguage.BN
            throw IllegalStateException(
                if (isBn) {
                    "হিসাব AI-এর উত্তরটি সঠিকভাবে পড়া যায়নি। অনুগ্রহ করে আবার চেষ্টা করুন।"
                } else {
                    "Hisab AI returned an unreadable response. Please try again."
                },
                e,
            )
        }

        val intentName = json.optString("intent", "CHAT").uppercase(Locale.US)
        val intent = runCatching { AiIntent.valueOf(intentName) }.getOrDefault(AiIntent.CHAT)
        val replyText = json.optString("replyText").trim()
        val isFactGrounded = json.optBoolean("isFactGrounded", false)
        val isSuggestion = json.optBoolean("isSuggestion", false)
        val needsClarification = json.optBoolean("needsClarification", false)

        val highlights = buildList {
            val arr = json.optJSONArray("highlights")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }.take(5)

        val categorySummary = buildList {
            val arr = json.optJSONArray("categorySummary")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("categoryName").trim()
                    val amt = obj.optString("amountDisplay").trim()
                    val note = obj.optString("note").trim()
                    if (name.isNotEmpty()) add(AiCategorySummaryItem(name, amt, note))
                }
            }
        }.take(10)

        val isBn = snapshot.language == AppLanguage.BN
        val proposedAction = if (needsClarification) {
            null
        } else {
            parseProposedAction(json, intent, snapshot, isBn)
        }

        return AiParsedTurn(
            replyText = replyText.ifBlank {
                if (isBn) "আমি আপনার অনুরোধটি দেখেছি। আরও একটু স্পষ্ট করে বলবেন?" else "I got your request. Could you share a bit more detail?"
            },
            intent = intent,
            isFactGrounded = isFactGrounded,
            isSuggestion = isSuggestion,
            needsClarification = needsClarification,
            highlights = highlights,
            categorySummary = categorySummary,
            proposedAction = proposedAction,
            modelUsed = modelUsed,
        )
    }

    private fun parseProposedAction(
        json: JSONObject,
        intent: AiIntent,
        snapshot: AiFinancialSnapshot,
        isBn: Boolean,
    ): AiProposedAction? {
        val cur = snapshot.currencyCode
        val displayFmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply { timeZone = snapshot.timeZone }

        when (intent) {
            AiIntent.CREATE_TRANSACTION, AiIntent.EDIT_TRANSACTION -> {
                val obj = json.optJSONObject("proposedTransaction") ?: return null
                val major = obj.optDouble("amountMajor", 0.0)
                if (!major.isFinite() || major <= 0.0) return null
                val minor = majorToMinor(major)
                val txType = obj.optString("txType", "EXPENSE").uppercase(Locale.US).let {
                    if (it in setOf("EXPENSE", "INCOME", "TRANSFER")) it else "EXPENSE"
                }
                val kind = if (txType == "INCOME") "INCOME" else "EXPENSE"
                val cat = resolveCategory(obj.optString("categoryId"), kind, snapshot.categories)
                val catLabel = cat?.let { if (isBn) it.nameBn else it.nameEn }
                    ?: obj.optString("categoryId").ifBlank { if (isBn) "অন্যান্য" else "Other" }
                val acc = resolveAccount(obj.optString("accountId"), snapshot.accounts)
                    ?: return null
                var toAcc: AccountEntity? = null
                if (txType == "TRANSFER") {
                    val toHint = obj.optString("toAccountId").trim()
                    if (toHint.isEmpty()) return null
                    toAcc = resolveAccount(toHint, snapshot.accounts) ?: return null
                    if (toAcc.id == acc.id) return null
                }
                val ts = parseDateIsoToMillis(obj.optString("dateIso"), snapshot.nowMillis, snapshot.timeZone)
                val desc = obj.optString("description").trim()
                    .ifBlank { if (txType == "TRANSFER" && toAcc != null) "${acc.name} → ${toAcc.name}" else catLabel }
                val notes = obj.optString("notes").trim()
                val targetTxId = obj.optString("targetTxId").trim()

                if (intent == AiIntent.EDIT_TRANSACTION && targetTxId.isNotEmpty()) {
                    val existing = snapshot.recentTransactions.firstOrNull { it.id == targetTxId }
                    if (existing != null) {
                        val prevAmt = MoneyMath.formatMoney(existing.amountMinor, cur, snapshot.useBanglaDigits)
                        val prevLabel = "${existing.description.ifBlank { existing.txType }} · $prevAmt"
                        return AiProposedAction.EditTransaction(
                            targetTxId = existing.id,
                            previousSummary = prevLabel,
                            txType = txType,
                            amountMinor = minor,
                            currency = cur,
                            categoryId = if (txType == "TRANSFER") null else (cat?.id ?: existing.categoryId),
                            categoryLabel = if (txType == "TRANSFER") (if (isBn) "ট্রান্সফার" else "Transfer") else catLabel,
                            accountId = acc.id,
                            accountLabel = acc.name,
                            toAccountId = toAcc?.id,
                            toAccountLabel = toAcc?.name,
                            description = desc,
                            notes = notes.ifBlank { existing.notes },
                            timestampMillis = ts,
                            dateDisplay = displayFmt.format(Date(ts)),
                        )
                    }
                }
                return AiProposedAction.CreateTransaction(
                    txType = txType,
                    amountMinor = minor,
                    currency = cur,
                    categoryId = if (txType == "TRANSFER") null else cat?.id,
                    categoryLabel = if (txType == "TRANSFER") (if (isBn) "ট্রান্সফার" else "Transfer") else catLabel,
                    accountId = acc.id,
                    accountLabel = acc.name,
                    toAccountId = toAcc?.id,
                    toAccountLabel = toAcc?.name,
                    description = desc,
                    notes = notes,
                    timestampMillis = ts,
                    dateDisplay = displayFmt.format(Date(ts)),
                )
            }

            AiIntent.CREATE_BUDGET, AiIntent.ADJUST_BUDGET -> {
                val obj = json.optJSONObject("proposedBudget") ?: return null
                val major = obj.optDouble("amountMajor", 0.0)
                if (!major.isFinite() || major <= 0.0) return null
                val minor = majorToMinor(major)
                val period = obj.optString("period", "MONTHLY").uppercase(Locale.US).let {
                    if (it in setOf("DAILY", "WEEKLY", "MONTHLY")) it else "MONTHLY"
                }
                val catHint = obj.optString("categoryId").trim()
                val cat = if (catHint.isNotBlank()) resolveCategory(catHint, "EXPENSE", snapshot.categories) else null
                val catLabel = cat?.let { if (isBn) it.nameBn else it.nameEn }
                    ?: if (isBn) "সামগ্রিক বাজেট" else "Overall"
                val name = obj.optString("name").trim().ifBlank {
                    if (isBn) "$catLabel বাজেট" else "$catLabel Budget"
                }
                val notes = obj.optString("notes").trim()
                val targetId = obj.optString("targetBudgetId").trim()

                if (intent == AiIntent.ADJUST_BUDGET && targetId.isNotEmpty()) {
                    val existing = snapshot.budgets.firstOrNull { it.id == targetId }
                    if (existing != null) {
                        return AiProposedAction.AdjustBudget(
                            targetBudgetId = existing.id,
                            name = name.ifBlank { existing.name },
                            previousLimitMinor = existing.limitMinor,
                            newLimitMinor = minor,
                            currency = cur,
                            period = period,
                            categoryId = cat?.id ?: existing.categoryId,
                            categoryLabel = catLabel,
                        )
                    }
                }
                return AiProposedAction.CreateBudget(
                    name = name,
                    amountMinor = minor,
                    currency = cur,
                    period = period,
                    categoryId = cat?.id,
                    categoryLabel = catLabel,
                    notes = notes,
                )
            }

            AiIntent.CREATE_GOAL -> {
                val obj = json.optJSONObject("proposedGoal") ?: return null
                val targetMajor = obj.optDouble("targetMajor", 0.0)
                if (!targetMajor.isFinite() || targetMajor <= 0.0) return null
                val savedMajor = obj.optDouble("savedMajor", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val targetDays = obj.optInt("targetDays", 90).coerceIn(1, 3650)
                val targetDate = snapshot.nowMillis + targetDays * 86_400_000L
                val title = obj.optString("title").trim().ifBlank {
                    if (isBn) "সেভিংস গোল" else "Savings Goal"
                }
                return AiProposedAction.CreateGoal(
                    title = title,
                    targetMinor = majorToMinor(targetMajor),
                    savedMinor = majorToMinorNonNegative(savedMajor),
                    currency = cur,
                    targetDateMillis = targetDate,
                    dateDisplay = displayFmt.format(Date(targetDate)),
                    categoryLabel = obj.optString("categoryLabel").trim().ifBlank { "Savings" },
                )
            }

            AiIntent.CREATE_DEBT -> {
                val obj = json.optJSONObject("proposedDebt") ?: return null
                val major = obj.optDouble("amountMajor", 0.0)
                if (!major.isFinite() || major <= 0.0) return null
                val person = obj.optString("personName").trim()
                if (person.isEmpty()) return null
                val direction = obj.optString("direction", "").uppercase(Locale.US)
                if (direction != "LENT" && direction != "BORROWED") return null
                val dueIso = obj.optString("dueDateIso").trim()
                val dueMillis = if (dueIso.length >= 10) {
                    parseDateIsoToMillis(dueIso, snapshot.nowMillis, snapshot.timeZone)
                } else null
                return AiProposedAction.CreateDebt(
                    personName = person,
                    direction = direction,
                    amountMinor = majorToMinor(major),
                    currency = cur,
                    dueDateMillis = dueMillis,
                    dateDisplay = dueMillis?.let { displayFmt.format(Date(it)) }.orEmpty(),
                    notes = obj.optString("notes").trim(),
                )
            }

            AiIntent.CONTRIBUTE_GOAL -> {
                val obj = json.optJSONObject("proposedSavingsContribution") ?: return null
                val major = obj.optDouble("amountMajor", 0.0)
                if (!major.isFinite() || major <= 0.0) return null
                val idHint = obj.optString("goalId").trim()
                val titleHint = obj.optString("goalTitle").trim().lowercase(Locale.US)
                val goal = snapshot.goals.firstOrNull { idHint.isNotEmpty() && it.id == idHint }
                    ?: snapshot.goals.firstOrNull {
                        titleHint.isNotEmpty() && it.title.lowercase(Locale.US).contains(titleHint)
                    }
                    ?: return null
                return AiProposedAction.ContributeSavingsGoal(
                    targetGoalId = goal.id,
                    goalTitle = goal.title,
                    currentSavedMinor = goal.savedMinor,
                    targetMinor = goal.targetMinor,
                    addAmountMinor = majorToMinor(major),
                    currency = cur,
                )
            }

            AiIntent.CREATE_BILL -> {
                val obj = json.optJSONObject("proposedBill") ?: return null
                val major = obj.optDouble("amountMajor", 0.0)
                if (!major.isFinite() || major <= 0.0) return null
                val billType = obj.optString("billType", "EXPENSE").uppercase(Locale.US).let {
                    if (it == "INCOME") "INCOME" else "EXPENSE"
                }
                val schedule = obj.optString("schedule", "MONTHLY").uppercase(Locale.US).let {
                    if (it in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")) it else "MONTHLY"
                }
                val acc = resolveAccount(obj.optString("accountId"), snapshot.accounts)
                    ?: return null
                val cat = resolveCategory(obj.optString("categoryId"), billType, snapshot.categories)
                val catLabel = cat?.let { if (isBn) it.nameBn else it.nameEn }
                    ?: if (isBn) "বিল" else "Bills"
                val dueTs = parseDateIsoToMillis(
                    obj.optString("dueDateIso"),
                    snapshot.nowMillis + 30L * 86_400_000L,
                    snapshot.timeZone,
                )
                val title = obj.optString("title").trim().ifBlank {
                    if (isBn) "রিকারিং বিল" else "Recurring Bill"
                }
                return AiProposedAction.CreateBill(
                    title = title,
                    amountMinor = majorToMinor(major),
                    currency = cur,
                    billType = billType,
                    schedule = schedule,
                    accountId = acc.id,
                    accountLabel = acc.name,
                    categoryId = cat?.id,
                    categoryLabel = catLabel,
                    nextDueMillis = dueTs,
                    dateDisplay = displayFmt.format(Date(dueTs)),
                )
            }

            else -> return null
        }
    }

    internal fun majorToMinor(amountMajor: Double): Long = (amountMajor * 100.0).roundToLong().coerceAtLeast(1L)

    internal fun majorToMinorNonNegative(amountMajor: Double): Long = (amountMajor * 100.0).roundToLong().coerceAtLeast(0L)

    internal fun resolveCategory(
        hint: String?,
        preferredKind: String,
        categories: List<CategoryEntity>,
    ): CategoryEntity? {
        val active = categories.filter { !it.archived }
        if (active.isEmpty()) return null
        val h = hint.orEmpty().trim().lowercase(Locale.US)
        if (h.isNotEmpty()) {
            active.firstOrNull { it.id.lowercase(Locale.US) == h }?.let { return it }
            active.firstOrNull {
                it.nameEn.lowercase(Locale.US) == h || it.nameBn.lowercase(Locale.US) == h
            }?.let { return it }
            active.firstOrNull {
                it.nameEn.lowercase(Locale.US).contains(h) ||
                    h.contains(it.nameEn.lowercase(Locale.US)) ||
                    it.nameBn.lowercase(Locale.US).contains(h) ||
                    h.contains(it.nameBn.lowercase(Locale.US))
            }?.let { return it }
        }
        return active.firstOrNull { it.kind.equals(preferredKind, ignoreCase = true) }
            ?: active.firstOrNull()
    }

    internal fun resolveAccount(
        hint: String?,
        accounts: List<AccountEntity>,
    ): AccountEntity? {
        val active = accounts.filter { !it.archived }
        if (active.isEmpty()) return null
        val h = hint.orEmpty().trim().lowercase(Locale.US)
        if (h.isNotEmpty()) {
            active.firstOrNull { it.id.lowercase(Locale.US) == h }?.let { return it }
            active.firstOrNull { it.name.lowercase(Locale.US) == h }?.let { return it }
            active.firstOrNull {
                it.name.lowercase(Locale.US).contains(h) ||
                    it.accountType.lowercase(Locale.US).contains(h) ||
                    h.contains(it.name.lowercase(Locale.US))
            }?.let { return it }
        }
        return active.firstOrNull { it.accountType == "CASH" } ?: active.firstOrNull()
    }

    internal fun parseDateIsoToMillis(
        dateIso: String?,
        fallbackMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val clean = dateIso.orEmpty().trim()
        if (clean.length < 10) return fallbackMillis
        return runCatching {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                this.timeZone = timeZone
                isLenient = false
            }
            val parsed = fmt.parse(clean.take(10)) ?: return fallbackMillis
            val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = fallbackMillis }
            val targetCal = Calendar.getInstance(timeZone).apply {
                timeInMillis = parsed.time
                set(Calendar.HOUR_OF_DAY, nowCal.get(Calendar.HOUR_OF_DAY))
                set(Calendar.MINUTE, nowCal.get(Calendar.MINUTE))
                set(Calendar.SECOND, nowCal.get(Calendar.SECOND))
            }
            targetCal.timeInMillis
        }.getOrDefault(fallbackMillis)
    }
}
