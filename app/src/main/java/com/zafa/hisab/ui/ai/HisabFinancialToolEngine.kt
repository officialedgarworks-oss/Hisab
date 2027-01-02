package com.zafa.hisab.ui.ai

import com.zafa.hisab.core.BudgetAnalyticsEngine
import com.zafa.hisab.core.FinancialInsightsEngine
import com.zafa.hisab.core.FinancialPeriodEngine
import com.zafa.hisab.core.MoneyMath
import com.zafa.hisab.core.MonthlyReportEngine
import com.zafa.hisab.core.TxSnapshot
import com.zafa.hisab.data.remote.AiFinancialSnapshot
import com.zafa.hisab.data.remote.HisabAiAgent
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.ui.ai.live.LiveFunctionCall
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

enum class DetectedLanguage {
    BN,
    EN,
    BANGLISH,
    MIXED,
}

/**
 * Pure-Kotlin language & date understanding helpers for Bangla, Banglish, and English.
 */
object HisabLanguageHelper {
    private val banglishKeywords = setOf(
        "taka", "tk", "khoroch", "kharcha", "aay", "ay", "dhar", "diyechi", "diyechhi",
        "niyechi", "niyechhi", "bondhu", "khabar", "bazar", "vara", "bhara", "bill",
        "mas", "mase", "mash", "aaj", "aj", "gotokal", "kal", "agamikal", "baki",
        "koto", "amar", "ami", "bkash", "nagad", "rocket", "hisab", "budget",
        "savings", "joma", "rekhechi", "peyechi", "report", "dekhao", "kobe",
        "reminder", "mone", "koriye", "dio", "korchi", "korechi", "gelo", "ei",
    )

    private val banglaMonths = mapOf(
        "জানুয়ারি" to 1, "জানুয়ারি" to 1, "january" to 1, "jan" to 1,
        "ফেব্রুয়ারি" to 2, "ফেব্রুয়ারি" to 2, "february" to 2, "feb" to 2,
        "মার্চ" to 3, "march" to 3, "mar" to 3,
        "এপ্রিল" to 4, "april" to 4, "apr" to 4,
        "মে" to 5, "may" to 5,
        "জুন" to 6, "june" to 6, "jun" to 6,
        "জুলাই" to 7, "july" to 7, "jul" to 7,
        "আগস্ট" to 8, "august" to 8, "aug" to 8,
        "সেপ্টেম্বর" to 9, "september" to 9, "sep" to 9, "sept" to 9,
        "অক্টোবর" to 10, "october" to 10, "oct" to 10,
        "নভেম্বর" to 11, "november" to 11, "nov" to 11,
        "ডিসেম্বর" to 12, "december" to 12, "dec" to 12,
    )

    fun detectLanguage(input: String): DetectedLanguage {
        val clean = input.trim()
        if (clean.isEmpty()) return DetectedLanguage.EN
        val hasBanglaScript = clean.any { it in '\u0980'..'\u09FF' }
        val hasLatinLetters = clean.any { it in 'a'..'z' || it in 'A'..'Z' }
        if (hasBanglaScript && hasLatinLetters) {
            return DetectedLanguage.MIXED
        }
        if (hasBanglaScript) {
            return DetectedLanguage.BN
        }
        val tokens = clean.lowercase(Locale.US)
            .split(Regex("[^a-z]+"))
            .filter { it.isNotEmpty() }
        val banglishHits = tokens.count { it in banglishKeywords }
        return if (banglishHits >= 2 || (tokens.size <= 3 && banglishHits >= 1)) {
            DetectedLanguage.BANGLISH
        } else {
            DetectedLanguage.EN
        }
    }

    /**
     * Resolves relative Bangla/Banglish/English dates (`today`, `আজ`, `yesterday`, `গতকাল`,
     * `tomorrow`, `আগামীকাল`, or `YYYY-MM-DD`) accurately in the user's [timeZone].
     */
    fun parseRelativeOrIsoDate(
        raw: String?,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val clean = MoneyMath.normalizeDigits(raw.orEmpty().trim()).lowercase(Locale.US)
        if (clean.isEmpty()) return nowMillis
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        return when {
            clean in setOf("today", "আজ", "আজকে", "aaj", "aj", "ajke") -> nowMillis
            clean in setOf("yesterday", "গতকাল", "gotokal", "kal_ago") -> {
                cal.add(Calendar.DAY_OF_YEAR, -1)
                cal.timeInMillis
            }
            clean in setOf("tomorrow", "আগামীকাল", "agamikal") -> {
                cal.add(Calendar.DAY_OF_YEAR, 1)
                cal.timeInMillis
            }
            Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(clean) -> {
                HisabAiAgent.parseDateIsoToMillis(clean.take(10), nowMillis, timeZone)
            }
            else -> nowMillis
        }
    }

    /**
     * Resolves a month query like `"2026-12"`, `"December"`, `"ডিসেম্বর"`, `"last month"`, `"গত মাস"`
     * to a `(year, monthIndex1Based)` pair.
     */
    fun parseMonthSpec(
        raw: String?,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Pair<Int, Int>? {
        val clean = MoneyMath.normalizeDigits(raw.orEmpty().trim()).lowercase(Locale.US)
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val nowYear = nowCal.get(Calendar.YEAR)
        val nowMonth = nowCal.get(Calendar.MONTH) + 1

        if (clean.isEmpty() || "this month" in clean || "এই মাস" in clean || "ei mas" in clean || "ei mash" in clean) {
            return nowYear to nowMonth
        }
        if ("last month" in clean || "previous month" in clean || "গত মাস" in clean || "goto mas" in clean || "gelo mas" in clean) {
            nowCal.add(Calendar.MONTH, -1)
            return nowCal.get(Calendar.YEAR) to (nowCal.get(Calendar.MONTH) + 1)
        }
        Regex("^(\\d{4})-(\\d{1,2})$").find(clean)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            if (mo in 1..12 && y in 2000..2100) return y to mo
        }
        val explicitYear = Regex("\\b(20\\d{2})\\b").find(clean)?.groupValues?.get(1)?.toIntOrNull()
        for ((token, mo) in banglaMonths) {
            if (clean.contains(token)) {
                val y = explicitYear ?: if (mo > nowMonth) nowYear - 1 else nowYear
                return y to mo
            }
        }
        return null
    }
}

sealed interface LiveToolOutcome {
    data class ReadResult(val json: JSONObject) : LiveToolOutcome
    data class ProposedAction(
        val responseJson: JSONObject,
        val card: AiPendingActionCard,
        val assistantSummary: String,
    ) : LiveToolOutcome
}

/**
 * Controlled, deterministic financial tool engine for Hisab AI Live Voice & Text Chat.
 *
 * Security & Integrity Guarantees:
 * - Zero AI-generated SQL or direct DB access.
 * - All read totals reuse existing deterministic engines (`MonthlyReportEngine`,
 *   `BudgetAnalyticsEngine`, `FinancialInsightsEngine`, `MoneyMath`, `accountBalances`).
 * - All write tools ONLY stage a confirmation-gated [AiPendingActionCard] with an idempotency key;
 *   nothing is ever written to Room or Supabase until the user explicitly taps Confirm & Save.
 */
object HisabFinancialToolEngine {

    fun generateIdempotencyKey(prefix: String, signature: String): String {
        val cleanSig = signature.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "_").take(24)
        val suffix = UUID.randomUUID().toString().replace("-", "").take(10)
        return "${prefix}_${cleanSig}_$suffix"
    }

    fun toolDeclarationsJson(): JSONArray {
        val arr = JSONArray()

        // --- Deterministic Read Tools ---
        arr.put(
            fnDecl(
                name = "get_financial_summary",
                description = "Returns verified liquid balance, this month income, expense, net flow, previous month expense, and open debt totals.",
                properties = JSONObject(),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_account_balance",
                description = "Returns the real recorded balance for a specific account (e.g., bKash, Nagad, Cash, Bank) or all accounts. Never guess balances.",
                properties = JSONObject().put(
                    "accountName",
                    prop("string", "Optional account name or type such as bKash, Nagad, Cash, Bank."),
                ),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_budget_status",
                description = "Returns verified budget limit, spent, remaining, utilization percent, daily safe-to-spend, and track status.",
                properties = JSONObject().put(
                    "budgetQuery",
                    prop("string", "Optional budget name or category like Food or Transport."),
                ),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_debt_summary",
                description = "Returns verified total LENT (receivable) and BORROWED (payable) amounts and open item counts.",
                properties = JSONObject(),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_savings_progress",
                description = "Returns verified savings goals progress, saved amount, target amount, and percentage.",
                properties = JSONObject().put(
                    "goalQuery",
                    prop("string", "Optional savings goal title."),
                ),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_upcoming_bills",
                description = "Returns active upcoming and overdue recurring bills and payment reminders.",
                properties = JSONObject().put(
                    "daysAhead",
                    prop("integer", "Number of days ahead to check (default 30)."),
                ),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_monthly_report",
                description = "Returns verified monthly financial report (income, expense, net, top category, comparison) for a specific month like '2026-12', 'December', 'last month', or 'গত মাস'.",
                properties = JSONObject().put(
                    "month",
                    prop("string", "Month name, YYYY-MM, 'this month', or 'last month'."),
                ),
            ),
        )
        arr.put(
            fnDecl(
                name = "get_smart_insights",
                description = "Returns deterministic spending insights, category spikes, and budget warnings grounded strictly in recorded data.",
                properties = JSONObject(),
            ),
        )

        // --- Confirmation-Gated Write Proposal Tools ---
        arr.put(
            fnDecl(
                name = "propose_transaction",
                description = "Prepares a confirmation card for a new EXPENSE, INCOME, or TRANSFER. Does NOT save automatically; user must tap Confirm.",
                properties = JSONObject()
                    .put("txType", prop("string", "EXPENSE, INCOME, or TRANSFER"))
                    .put("amount", prop("number", "Positive amount in major currency units (e.g. 200 for 200 taka)."))
                    .put("category", prop("string", "Category name or ID (e.g. Food, Transport, Salary)."))
                    .put("account", prop("string", "Account name or type (e.g. Cash, bKash, Nagad)."))
                    .put("toAccount", prop("string", "Destination account for TRANSFER only."))
                    .put("description", prop("string", "Short description of the transaction."))
                    .put("date", prop("string", "ISO YYYY-MM-DD or relative date like today/yesterday/গতকাল."))
                    .put("notes", prop("string", "Optional short note.")),
                required = listOf("txType", "amount"),
            ),
        )
        arr.put(
            fnDecl(
                name = "propose_debt",
                description = "Prepares a confirmation card for lending or borrowing money. Preserves exact distinction between LENT (ধার দিয়েছি) and BORROWED (ধার নিয়েছি). Does NOT save automatically.",
                properties = JSONObject()
                    .put("direction", prop("string", "LENT if user gave money to someone, BORROWED if user received money as a loan."))
                    .put("amount", prop("number", "Positive amount in major currency units."))
                    .put("personName", prop("string", "Person's name or label (e.g. Friend, Rahim)."))
                    .put("dueDate", prop("string", "Optional ISO YYYY-MM-DD or relative due date."))
                    .put("notes", prop("string", "Optional short note.")),
                required = listOf("direction", "amount", "personName"),
            ),
        )
        arr.put(
            fnDecl(
                name = "propose_savings_action",
                description = "Prepares a confirmation card to contribute money to an existing savings goal or create a new goal. Does NOT save automatically.",
                properties = JSONObject()
                    .put("actionType", prop("string", "CONTRIBUTE or CREATE_GOAL"))
                    .put("goalTitle", prop("string", "Existing or new savings goal title."))
                    .put("amount", prop("number", "Contribution amount (for CONTRIBUTE) or target amount (for CREATE_GOAL)."))
                    .put("savedSoFar", prop("number", "Initial saved amount for CREATE_GOAL only."))
                    .put("targetDays", prop("integer", "Target days from today for CREATE_GOAL only.")),
                required = listOf("actionType", "amount"),
            ),
        )
        arr.put(
            fnDecl(
                name = "propose_budget",
                description = "Prepares a confirmation card to create or update a budget. Never modifies budgets without user confirmation.",
                properties = JSONObject()
                    .put("name", prop("string", "Budget name (e.g. Food Budget)."))
                    .put("amount", prop("number", "Positive budget limit in major currency units."))
                    .put("period", prop("string", "DAILY, WEEKLY, or MONTHLY."))
                    .put("category", prop("string", "Optional category name or ID; omit for overall budget.")),
                required = listOf("amount"),
            ),
        )
        arr.put(
            fnDecl(
                name = "propose_bill_reminder",
                description = "Prepares a confirmation card for a recurring bill and payment reminder using Hisab's reminder system. Does NOT save automatically.",
                properties = JSONObject()
                    .put("title", prop("string", "Bill name (e.g. Electricity Bill, Internet Bill)."))
                    .put("amount", prop("number", "Positive bill amount in major currency units."))
                    .put("dueDate", prop("string", "ISO YYYY-MM-DD or relative date like tomorrow/আগামীকাল."))
                    .put("schedule", prop("string", "DAILY, WEEKLY, MONTHLY, or YEARLY."))
                    .put("account", prop("string", "Optional account name or ID.")),
                required = listOf("title", "amount"),
            ),
        )
        return arr
    }

    private fun fnDecl(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String> = emptyList(),
    ): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put(
            "parameters",
            JSONObject()
                .put("type", "OBJECT")
                .put("properties", properties)
                .apply {
                    if (required.isNotEmpty()) put("required", JSONArray(required))
                },
        )

    private fun prop(type: String, description: String): JSONObject =
        JSONObject()
            .put("type", type.uppercase(Locale.US))
            .put("description", description)

    fun executeToolCall(
        call: LiveFunctionCall,
        snapshot: AiFinancialSnapshot,
    ): LiveToolOutcome {
        return when (call.name) {
            "get_financial_summary" -> LiveToolOutcome.ReadResult(buildFinancialSummary(snapshot))
            "get_account_balance" -> LiveToolOutcome.ReadResult(
                buildAccountBalance(snapshot, call.args.optString("accountName")),
            )
            "get_budget_status" -> LiveToolOutcome.ReadResult(
                buildBudgetStatus(snapshot, call.args.optString("budgetQuery")),
            )
            "get_debt_summary" -> LiveToolOutcome.ReadResult(buildDebtSummary(snapshot))
            "get_savings_progress" -> LiveToolOutcome.ReadResult(
                buildSavingsProgress(snapshot, call.args.optString("goalQuery")),
            )
            "get_upcoming_bills" -> LiveToolOutcome.ReadResult(
                buildUpcomingBills(snapshot, call.args.optInt("daysAhead", 30)),
            )
            "get_monthly_report" -> LiveToolOutcome.ReadResult(
                buildMonthlyReport(snapshot, call.args.optString("month")),
            )
            "get_smart_insights" -> LiveToolOutcome.ReadResult(buildSmartInsights(snapshot))
            "propose_transaction" -> proposeTransaction(call.args, snapshot)
            "propose_debt" -> proposeDebt(call.args, snapshot)
            "propose_savings_action" -> proposeSavingsAction(call.args, snapshot)
            "propose_budget" -> proposeBudget(call.args, snapshot)
            "propose_bill_reminder" -> proposeBillReminder(call.args, snapshot)
            else -> LiveToolOutcome.ReadResult(JSONObject().put("error", "Unknown tool: ${call.name}"))
        }
    }

    private fun fmt(minor: Long, snapshot: AiFinancialSnapshot): String =
        MoneyMath.formatMoney(minor, snapshot.currencyCode, snapshot.useBanglaDigits)

    fun buildFinancialSummary(snapshot: AiFinancialSnapshot): JSONObject {
        val openDebts = snapshot.debts.filter { !it.settled && it.remainingMinor > 0L }
        val lent = openDebts.filter { it.direction == "LENT" }.sumOf { it.remainingMinor }
        val borrowed = openDebts.filter { it.direction == "BORROWED" }.sumOf { it.remainingMinor }
        return JSONObject()
            .put("currency", snapshot.currencyCode)
            .put("liquidBalance", fmt(snapshot.liquidBalanceMinor, snapshot))
            .put("monthIncome", fmt(snapshot.monthIncomeMinor, snapshot))
            .put("monthExpense", fmt(snapshot.monthExpenseMinor, snapshot))
            .put("monthNet", fmt(snapshot.monthIncomeMinor - snapshot.monthExpenseMinor, snapshot))
            .put("previousMonthExpense", fmt(snapshot.prevMonthExpenseMinor, snapshot))
            .put("totalLentReceivable", fmt(lent, snapshot))
            .put("totalBorrowedPayable", fmt(borrowed, snapshot))
            .put("factGrounded", true)
    }

    fun buildAccountBalance(snapshot: AiFinancialSnapshot, query: String): JSONObject {
        val active = snapshot.accounts.filter { !it.archived }
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            val list = JSONArray()
            active.forEach { acc ->
                val bal = snapshot.accountBalances[acc.id]
                list.put(
                    JSONObject()
                        .put("name", acc.name)
                        .put("type", acc.accountType)
                        .put("balanceAvailable", bal != null)
                        .put("balance", if (bal != null) fmt(bal, snapshot) else "unavailable"),
                )
            }
            return JSONObject().put("accounts", list).put("factGrounded", true)
        }
        val match = active.firstOrNull {
            it.id.equals(q, ignoreCase = true) ||
                it.name.lowercase(Locale.US).contains(q) ||
                it.accountType.lowercase(Locale.US).contains(q) ||
                q.contains(it.name.lowercase(Locale.US))
        }
        if (match == null) {
            return JSONObject()
                .put("found", false)
                .put("message", "No matching account found for '$query'. Never fabricate a balance.")
                .put("availableAccounts", JSONArray(active.map { it.name }))
        }
        val bal = snapshot.accountBalances[match.id]
            ?: return JSONObject()
                .put("found", true)
                .put("accountName", match.name)
                .put("balanceAvailable", false)
                .put("message", "Exact balance snapshot is currently unavailable; do not guess.")
        return JSONObject()
            .put("found", true)
            .put("accountName", match.name)
            .put("accountType", match.accountType)
            .put("balanceAvailable", true)
            .put("balance", fmt(bal, snapshot))
            .put("balanceMinor", bal)
            .put("factGrounded", true)
    }

    fun buildBudgetStatus(snapshot: AiFinancialSnapshot, query: String): JSONObject {
        val q = query.trim().lowercase(Locale.US)
        val catLookup = snapshot.categories.associateBy { it.id }
        val matched = snapshot.budgets.filter { b ->
            if (q.isEmpty()) return@filter true
            val cat = b.categoryId?.let { catLookup[it] }
            b.name.lowercase(Locale.US).contains(q) ||
                (cat?.nameEn?.lowercase(Locale.US)?.contains(q) == true) ||
                (cat?.nameBn?.lowercase(Locale.US)?.contains(q) == true)
        }
        if (matched.isEmpty()) {
            return JSONObject()
                .put("found", false)
                .put("message", if (snapshot.budgets.isEmpty()) "No budgets created yet." else "No budget matched '$query'.")
        }
        val arr = JSONArray()
        matched.forEach { b ->
            val metric = snapshot.budgetMetricsMap[b.id]
            val spent = metric?.spentMinor ?: snapshot.budgetSpentMap[b.id] ?: 0L
            val remaining = b.limitMinor - spent
            val utilPct = if (b.limitMinor > 0L) ((spent * 100L) / b.limitMinor).toInt() else 0
            val obj = JSONObject()
                .put("name", b.name)
                .put("period", b.period)
                .put("limit", fmt(b.limitMinor, snapshot))
                .put("spent", fmt(spent, snapshot))
                .put("remaining", fmt(remaining, snapshot))
                .put("utilizationPercent", utilPct)
            if (metric != null) {
                obj.put("daysRemaining", metric.remainingDays)
                    .put("basicDailySafeToSpend", fmt(metric.basicDailySafeMinor, snapshot))
                    .put("adjustedDailySafeToSpend", fmt(metric.adjustedDailySafeMinor, snapshot))
                    .put("status", metric.trackStatus.name)
                    .put("exceedRisk", metric.exceedRisk.name)
            }
            arr.put(obj)
        }
        return JSONObject().put("found", true).put("budgets", arr).put("factGrounded", true)
    }

    fun buildDebtSummary(snapshot: AiFinancialSnapshot): JSONObject {
        val open = snapshot.debts.filter { !it.settled && it.remainingMinor > 0L }
        val lentItems = open.filter { it.direction == "LENT" }
        val borrowedItems = open.filter { it.direction == "BORROWED" }
        val overdue = open.count { it.dueDateMillis != null && it.dueDateMillis < snapshot.nowMillis }
        return JSONObject()
            .put("totalLentReceivable", fmt(lentItems.sumOf { it.remainingMinor }, snapshot))
            .put("lentCount", lentItems.size)
            .put("totalBorrowedPayable", fmt(borrowedItems.sumOf { it.remainingMinor }, snapshot))
            .put("borrowedCount", borrowedItems.size)
            .put("overdueCount", overdue)
            .put("privacyNote", "Person names are omitted from remote summary unless checked directly in the app.")
            .put("factGrounded", true)
    }

    fun buildSavingsProgress(snapshot: AiFinancialSnapshot, query: String): JSONObject {
        val q = query.trim().lowercase(Locale.US)
        val matched = snapshot.goals.filter {
            q.isEmpty() || it.title.lowercase(Locale.US).contains(q)
        }
        if (matched.isEmpty()) {
            return JSONObject().put("found", false).put("message", "No matching savings goals found.")
        }
        val arr = JSONArray()
        matched.forEach { g ->
            val pct = if (g.targetMinor > 0L) ((g.savedMinor * 100L) / g.targetMinor).toInt().coerceIn(0, 100) else 0
            arr.put(
                JSONObject()
                    .put("title", g.title)
                    .put("saved", fmt(g.savedMinor, snapshot))
                    .put("target", fmt(g.targetMinor, snapshot))
                    .put("remaining", fmt((g.targetMinor - g.savedMinor).coerceAtLeast(0L), snapshot))
                    .put("progressPercent", pct)
                    .put("completed", g.completed),
            )
        }
        return JSONObject().put("found", true).put("goals", arr).put("factGrounded", true)
    }

    fun buildUpcomingBills(snapshot: AiFinancialSnapshot, daysAhead: Int): JSONObject {
        val boundedDays = daysAhead.coerceIn(1, 365)
        val horizon = snapshot.nowMillis + boundedDays * 86_400_000L
        val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = snapshot.timeZone }
        val active = snapshot.bills
            .filter { it.active && it.nextDueMillis <= horizon }
            .sortedBy { it.nextDueMillis }
        val arr = JSONArray()
        active.forEach { b ->
            arr.put(
                JSONObject()
                    .put("title", b.title)
                    .put("amount", fmt(b.amountMinor, snapshot))
                    .put("type", b.billType)
                    .put("schedule", b.schedule)
                    .put("dueDate", isoFmt.format(Date(b.nextDueMillis)))
                    .put("overdue", b.nextDueMillis < snapshot.nowMillis),
            )
        }
        return JSONObject()
            .put("count", active.size)
            .put("bills", arr)
            .put("factGrounded", true)
    }

    fun buildMonthlyReport(snapshot: AiFinancialSnapshot, monthSpec: String): JSONObject {
        val isBn = snapshot.language == AppLanguage.BN
        val parsed = HisabLanguageHelper.parseMonthSpec(monthSpec, snapshot.nowMillis, snapshot.timeZone)
            ?: return JSONObject()
                .put("found", false)
                .put("message", "Could not identify the requested month from '$monthSpec'. Ask the user which month they want.")
        val (year, monthIdx) = parsed
        val monthKey = "%04d-%02d".format(Locale.US, year, monthIdx)
        val cached = snapshot.monthlyReports.firstOrNull { it.monthKey == monthKey }
        val report = cached ?: run {
            val window = FinancialPeriodEngine.calendarMonthWindow(
                year = year,
                monthIndex1Based = monthIdx,
                nowMillis = snapshot.nowMillis,
                timeZone = snapshot.timeZone,
            )
            val windowTxs = snapshot.recentTransactions.filter {
                !it.status.equals("CANCELLED", ignoreCase = true) &&
                    !it.status.equals("DELETED", ignoreCase = true) &&
                    it.txTimestampMillis in window.startMillis until window.endExclusiveMillis
            }
            MonthlyReportEngine.buildMonthlyReport(
                window = window,
                windowTransactions = windowTxs,
                allBudgets = snapshot.budgets,
                catsById = snapshot.categories.associateBy { it.id },
                nowMillis = snapshot.nowMillis,
                timeZone = snapshot.timeZone,
            )
        }

        if (report.transactionCount == 0 && report.incomeMinor == 0L && report.totalExpenseMinor == 0L) {
            return JSONObject()
                .put("found", false)
                .put("monthKey", monthKey)
                .put("monthLabel", FinancialPeriodEngine.formatMonthLabel(year, monthIdx, isBn))
                .put("message", "No recorded transactions found for this month.")
                .put("factGrounded", true)
        }

        val topCats = JSONArray()
        report.categoryBreakdown.take(5).forEach { slice ->
            topCats.put(
                JSONObject()
                    .put("category", slice.localizedName(isBn))
                    .put("amount", fmt(slice.amountMinor, snapshot))
                    .put("sharePercent", slice.sharePermille / 10.0),
            )
        }
        return JSONObject()
            .put("found", true)
            .put("monthKey", monthKey)
            .put("monthLabel", FinancialPeriodEngine.formatMonthLabel(year, monthIdx, isBn))
            .put("income", fmt(report.incomeMinor, snapshot))
            .put("expense", fmt(report.totalExpenseMinor, snapshot))
            .put("netFlow", fmt(report.netFlowMinor, snapshot))
            .put("savings", fmt(report.savingsMinor, snapshot))
            .put("transactionCount", report.transactionCount)
            .put("topCategory", report.highestCategory?.localizedName(isBn) ?: "None")
            .put("topCategories", topCats)
            .put("factGrounded", true)
    }

    fun buildSmartInsights(snapshot: AiFinancialSnapshot): JSONObject {
        val isBn = snapshot.language == AppLanguage.BN
        val catLookup = snapshot.categories.associateBy { it.id }
        val curWin = FinancialPeriodEngine.currentCalendarMonthWindow(snapshot.nowMillis, null, snapshot.timeZone)
        val curTxSnapshots = snapshot.recentTransactions
            .filter {
                !it.status.equals("CANCELLED", ignoreCase = true) &&
                    !it.status.equals("DELETED", ignoreCase = true) &&
                    it.txTimestampMillis in curWin.startMillis until curWin.endExclusiveMillis
            }
            .map { tx ->
                val cat = tx.categoryId?.let { catLookup[it] }
                TxSnapshot(
                    id = tx.id,
                    txType = tx.txType,
                    reportingAmountMinor = tx.reportingAmountMinor,
                    categoryNameEn = cat?.nameEn ?: "Other",
                    categoryNameBn = cat?.nameBn ?: "অন্যান্য",
                    timestampMillis = tx.txTimestampMillis,
                )
            }
        val budgetUtils = snapshot.budgets.map { b ->
            Triple(b.name, snapshot.budgetSpentMap[b.id] ?: 0L, b.limitMinor)
        }
        val insights = FinancialInsightsEngine.generate(
            currentMonthTxs = curTxSnapshots,
            previousMonthExpenseMinor = snapshot.prevMonthExpenseMinor,
            currencyCode = snapshot.currencyCode,
            useBanglaDigits = snapshot.useBanglaDigits,
            budgetUtilizations = budgetUtils,
            annualRecurringMinor = snapshot.bills.filter { it.active && it.billType == "EXPENSE" }
                .sumOf { b ->
                    when (b.schedule.uppercase(Locale.US)) {
                        "DAILY" -> b.amountMinor * 365L
                        "WEEKLY" -> b.amountMinor * 52L
                        "MONTHLY" -> b.amountMinor * 12L
                        else -> b.amountMinor
                    }
                },
        )
        val arr = JSONArray()
        insights.take(5).forEach { ins ->
            arr.put(
                JSONObject()
                    .put("title", if (isBn) ins.titleBn else ins.titleEn)
                    .put("detail", if (isBn) ins.detailBn else ins.detailEn)
                    .put("isWarning", ins.isWarning)
                    .put("kind", "observed_fact"),
            )
        }
        snapshot.budgetAnalysis?.topCategoryAnomalies?.take(3)?.forEach { a ->
            arr.put(
                JSONObject()
                    .put(
                        "title",
                        if (isBn) "${a.categoryNameBn} খরচ ৩ মাসের গড়ের চেয়ে ${MoneyMath.toBanglaDigits(a.spikePercent.toString())}% বেশি"
                        else "${a.categoryNameEn} is ${a.spikePercent}% above 3-month average",
                    )
                    .put("current", fmt(a.currentMonthMinor, snapshot))
                    .put("average", fmt(a.threeMonthAvgMinor, snapshot))
                    .put("kind", "observed_fact"),
            )
        }
        return JSONObject()
            .put("insights", arr)
            .put("factGrounded", true)
            .put("hasData", arr.length() > 0)
    }

    private fun proposeTransaction(args: JSONObject, snapshot: AiFinancialSnapshot): LiveToolOutcome {
        val isBn = snapshot.language == AppLanguage.BN
        val amountMajor = args.optDouble("amount", 0.0)
        if (!amountMajor.isFinite() || amountMajor <= 0.0) {
            return LiveToolOutcome.ReadResult(
                JSONObject().put("status", "needs_clarification").put("message", "Amount must be greater than zero. Ask user for the amount."),
            )
        }
        val txType = args.optString("txType", "EXPENSE").uppercase(Locale.US).let {
            if (it in setOf("EXPENSE", "INCOME", "TRANSFER")) it else "EXPENSE"
        }
        val acc = HisabAiAgent.resolveAccount(args.optString("account"), snapshot.accounts)
            ?: return LiveToolOutcome.ReadResult(
                JSONObject().put("status", "needs_clarification").put("message", "No active account found."),
            )
        val toAcc = if (txType == "TRANSFER") {
            val dest = HisabAiAgent.resolveAccount(args.optString("toAccount"), snapshot.accounts)
            if (dest == null || dest.id == acc.id) {
                return LiveToolOutcome.ReadResult(
                    JSONObject().put("status", "needs_clarification").put("message", "Ask user which distinct destination account to transfer to."),
                )
            }
            dest
        } else null
        val kind = if (txType == "INCOME") "INCOME" else "EXPENSE"
        val cat = if (txType == "TRANSFER") null else HisabAiAgent.resolveCategory(args.optString("category"), kind, snapshot.categories)
        val catLabel = if (txType == "TRANSFER") {
            if (isBn) "ট্রান্সফার" else "Transfer"
        } else {
            cat?.let { if (isBn) it.nameBn else it.nameEn }
                ?: args.optString("category").ifBlank { if (isBn) "অন্যান্য" else "Other" }
        }
        val ts = HisabLanguageHelper.parseRelativeOrIsoDate(args.optString("date"), snapshot.nowMillis, snapshot.timeZone)
        val displayFmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply { timeZone = snapshot.timeZone }
        val desc = args.optString("description").trim().ifBlank { catLabel }
        val minor = HisabAiAgent.majorToMinor(amountMajor)
        val action = AiProposedAction.CreateTransaction(
            txType = txType,
            amountMinor = minor,
            currency = snapshot.currencyCode,
            categoryId = cat?.id,
            categoryLabel = catLabel,
            accountId = acc.id,
            accountLabel = acc.name,
            toAccountId = toAcc?.id,
            toAccountLabel = toAcc?.name,
            description = desc,
            notes = args.optString("notes").trim(),
            timestampMillis = ts,
            dateDisplay = displayFmt.format(Date(ts)),
        )
        val card = AiPendingActionCard(
            action = action,
            idempotencyKey = generateIdempotencyKey("tx", "${txType}_${minor}_${acc.id}_${ts / 60_000L}"),
        )
        val summary = if (isBn) {
            "${fmt(minor, snapshot)} $catLabel (${acc.name}) — নিশ্চিতকরণ কার্ড প্রস্তুত।"
        } else {
            "${fmt(minor, snapshot)} $txType for $catLabel (${acc.name}) — confirmation card ready."
        }
        return LiveToolOutcome.ProposedAction(
            responseJson = JSONObject()
                .put("status", "awaiting_user_confirmation")
                .put("saved", false)
                .put("message", "Confirmation card created on screen. Ask the user to tap Confirm & Save."),
            card = card,
            assistantSummary = summary,
        )
    }

    private fun proposeDebt(args: JSONObject, snapshot: AiFinancialSnapshot): LiveToolOutcome {
        val isBn = snapshot.language == AppLanguage.BN
        val amountMajor = args.optDouble("amount", 0.0)
        val direction = args.optString("direction").uppercase(Locale.US)
        val person = args.optString("personName").trim()
        if (!amountMajor.isFinite() || amountMajor <= 0.0 || direction !in setOf("LENT", "BORROWED") || person.isEmpty()) {
            return LiveToolOutcome.ReadResult(
                JSONObject()
                    .put("status", "needs_clarification")
                    .put("message", "Ask clearly for amount, person name, and whether the user LENT or BORROWED the money."),
            )
        }
        val minor = HisabAiAgent.majorToMinor(amountMajor)
        val dueRaw = args.optString("dueDate").trim()
        val dueTs = if (dueRaw.isNotEmpty()) {
            HisabLanguageHelper.parseRelativeOrIsoDate(dueRaw, snapshot.nowMillis, snapshot.timeZone)
        } else null
        val displayFmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply { timeZone = snapshot.timeZone }
        val dateDisplay = dueTs?.let { displayFmt.format(Date(it)) } ?: if (isBn) "তারিখ নেই" else "No due date"
        val action = AiProposedAction.CreateDebt(
            personName = person.take(60),
            direction = direction,
            amountMinor = minor,
            currency = snapshot.currencyCode,
            dueDateMillis = dueTs,
            dateDisplay = dateDisplay,
            notes = args.optString("notes").trim().take(180),
        )
        val card = AiPendingActionCard(
            action = action,
            idempotencyKey = generateIdempotencyKey("debt", "${direction}_${minor}_$person"),
        )
        val summary = if (isBn) {
            val dirBn = if (direction == "LENT") "ধার দিয়েছেন" else "ধার নিয়েছেন"
            "$person — ${fmt(minor, snapshot)} ($dirBn) নিশ্চিতকরণ কার্ড প্রস্তুত।"
        } else {
            "$direction ${fmt(minor, snapshot)} ($person) — confirmation card ready."
        }
        return LiveToolOutcome.ProposedAction(
            responseJson = JSONObject()
                .put("status", "awaiting_user_confirmation")
                .put("saved", false)
                .put("direction", direction)
                .put("message", "Debt confirmation card shown. Ask the user to confirm before saving."),
            card = card,
            assistantSummary = summary,
        )
    }

    private fun proposeSavingsAction(args: JSONObject, snapshot: AiFinancialSnapshot): LiveToolOutcome {
        val isBn = snapshot.language == AppLanguage.BN
        val amountMajor = args.optDouble("amount", 0.0)
        if (!amountMajor.isFinite() || amountMajor <= 0.0) {
            return LiveToolOutcome.ReadResult(
                JSONObject().put("status", "needs_clarification").put("message", "Ask user for a positive savings amount."),
            )
        }
        val minor = HisabAiAgent.majorToMinor(amountMajor)
        val actionType = args.optString("actionType", "CONTRIBUTE").uppercase(Locale.US)
        val titleHint = args.optString("goalTitle").trim()

        if (actionType == "CONTRIBUTE" && snapshot.goals.isNotEmpty()) {
            val goal = if (titleHint.isNotEmpty()) {
                snapshot.goals.firstOrNull { it.title.lowercase(Locale.US).contains(titleHint.lowercase(Locale.US)) }
            } else {
                snapshot.goals.firstOrNull { !it.completed } ?: snapshot.goals.firstOrNull()
            }
            if (goal != null) {
                val action = AiProposedAction.ContributeSavingsGoal(
                    targetGoalId = goal.id,
                    goalTitle = goal.title,
                    currentSavedMinor = goal.savedMinor,
                    targetMinor = goal.targetMinor,
                    addAmountMinor = minor,
                    currency = goal.currency,
                )
                val card = AiPendingActionCard(
                    action = action,
                    idempotencyKey = generateIdempotencyKey("sav_add", "${goal.id}_$minor"),
                )
                val summary = if (isBn) {
                    "${goal.title}-এ ${fmt(minor, snapshot)} যোগ করার কার্ড প্রস্তুত।"
                } else {
                    "Ready to confirm adding ${fmt(minor, snapshot)} to ${goal.title}."
                }
                return LiveToolOutcome.ProposedAction(
                    responseJson = JSONObject()
                        .put("status", "awaiting_user_confirmation")
                        .put("saved", false)
                        .put("message", "Savings contribution card shown. Ask user to confirm."),
                    card = card,
                    assistantSummary = summary,
                )
            }
        }

        val targetDays = args.optInt("targetDays", 90).coerceIn(1, 3650)
        val targetDate = snapshot.nowMillis + targetDays * 86_400_000L
        val savedMajor = args.optDouble("savedSoFar", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val displayFmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply { timeZone = snapshot.timeZone }
        val action = AiProposedAction.CreateGoal(
            title = titleHint.ifBlank { if (isBn) "সেভিংস গোল" else "Savings Goal" },
            targetMinor = minor,
            savedMinor = HisabAiAgent.majorToMinorNonNegative(savedMajor),
            currency = snapshot.currencyCode,
            targetDateMillis = targetDate,
            dateDisplay = displayFmt.format(Date(targetDate)),
        )
        val card = AiPendingActionCard(
            action = action,
            idempotencyKey = generateIdempotencyKey("goal", "${action.title}_$minor"),
        )
        val summary = if (isBn) {
            "${action.title} (${fmt(minor, snapshot)}) — নিশ্চিতকরণ কার্ড প্রস্তুত।"
        } else {
            "Savings goal ${action.title} (${fmt(minor, snapshot)}) — confirmation card ready."
        }
        return LiveToolOutcome.ProposedAction(
            responseJson = JSONObject()
                .put("status", "awaiting_user_confirmation")
                .put("saved", false)
                .put("message", "Savings goal card shown. Ask user to confirm."),
            card = card,
            assistantSummary = summary,
        )
    }

    private fun proposeBudget(args: JSONObject, snapshot: AiFinancialSnapshot): LiveToolOutcome {
        val isBn = snapshot.language == AppLanguage.BN
        val amountMajor = args.optDouble("amount", 0.0)
        if (!amountMajor.isFinite() || amountMajor <= 0.0) {
            return LiveToolOutcome.ReadResult(
                JSONObject().put("status", "needs_clarification").put("message", "Ask user for a positive budget amount."),
            )
        }
        val minor = HisabAiAgent.majorToMinor(amountMajor)
        val period = args.optString("period", "MONTHLY").uppercase(Locale.US).let {
            if (it in setOf("DAILY", "WEEKLY", "MONTHLY")) it else "MONTHLY"
        }
        val catHint = args.optString("category").trim()
        val cat = if (catHint.isNotEmpty()) HisabAiAgent.resolveCategory(catHint, "EXPENSE", snapshot.categories) else null
        val catLabel = cat?.let { if (isBn) it.nameBn else it.nameEn }
            ?: if (isBn) "সামগ্রিক বাজেট" else "Overall"
        val name = args.optString("name").trim().ifBlank {
            if (isBn) "$catLabel বাজেট" else "$catLabel Budget"
        }
        val existing = snapshot.budgets.firstOrNull {
            (cat != null && it.categoryId == cat.id) || it.name.equals(name, ignoreCase = true)
        }
        val action: AiProposedAction = if (existing != null) {
            AiProposedAction.AdjustBudget(
                targetBudgetId = existing.id,
                name = existing.name,
                previousLimitMinor = existing.limitMinor,
                newLimitMinor = minor,
                currency = snapshot.currencyCode,
                period = period,
                categoryId = existing.categoryId,
                categoryLabel = catLabel,
            )
        } else {
            AiProposedAction.CreateBudget(
                name = name,
                amountMinor = minor,
                currency = snapshot.currencyCode,
                period = period,
                categoryId = cat?.id,
                categoryLabel = catLabel,
            )
        }
        val card = AiPendingActionCard(
            action = action,
            idempotencyKey = generateIdempotencyKey("bud", "${name}_${minor}_$period"),
        )
        val summary = if (isBn) {
            "$name (${fmt(minor, snapshot)}) — নিশ্চিতকরণ কার্ড প্রস্তুত।"
        } else {
            "$name (${fmt(minor, snapshot)}) — confirmation card ready."
        }
        return LiveToolOutcome.ProposedAction(
            responseJson = JSONObject()
                .put("status", "awaiting_user_confirmation")
                .put("saved", false)
                .put("message", "Budget confirmation card shown. Do not say it is saved yet."),
            card = card,
            assistantSummary = summary,
        )
    }

    private fun proposeBillReminder(args: JSONObject, snapshot: AiFinancialSnapshot): LiveToolOutcome {
        val isBn = snapshot.language == AppLanguage.BN
        val title = args.optString("title").trim()
        val amountMajor = args.optDouble("amount", 0.0)
        if (title.isEmpty() || !amountMajor.isFinite() || amountMajor <= 0.0) {
            return LiveToolOutcome.ReadResult(
                JSONObject().put("status", "needs_clarification").put("message", "Ask user for the bill name and amount."),
            )
        }
        val minor = HisabAiAgent.majorToMinor(amountMajor)
        val acc = HisabAiAgent.resolveAccount(args.optString("account"), snapshot.accounts)
            ?: return LiveToolOutcome.ReadResult(
                JSONObject().put("status", "needs_clarification").put("message", "No active account found."),
            )
        val schedule = args.optString("schedule", "MONTHLY").uppercase(Locale.US).let {
            if (it in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")) it else "MONTHLY"
        }
        val dueRaw = args.optString("dueDate").trim()
        val dueTs = if (dueRaw.isNotEmpty()) {
            HisabLanguageHelper.parseRelativeOrIsoDate(dueRaw, snapshot.nowMillis, snapshot.timeZone)
        } else {
            snapshot.nowMillis + 86_400_000L
        }
        val displayFmt = SimpleDateFormat("dd MMM yyyy", Locale.US).apply { timeZone = snapshot.timeZone }
        val action = AiProposedAction.CreateBill(
            title = title.take(80),
            amountMinor = minor,
            currency = snapshot.currencyCode,
            billType = "EXPENSE",
            schedule = schedule,
            accountId = acc.id,
            accountLabel = acc.name,
            categoryId = null,
            categoryLabel = if (isBn) "বিল" else "Bills",
            nextDueMillis = dueTs,
            dateDisplay = displayFmt.format(Date(dueTs)),
        )
        val card = AiPendingActionCard(
            action = action,
            idempotencyKey = generateIdempotencyKey("bill", "${title}_${minor}_$dueTs"),
        )
        val summary = if (isBn) {
            "$title (${fmt(minor, snapshot)}, ${action.dateDisplay}) — রিমাইন্ডার কার্ড প্রস্তুত।"
        } else {
            "Reminder for $title (${fmt(minor, snapshot)}, ${action.dateDisplay}) — confirmation card ready."
        }
        return LiveToolOutcome.ProposedAction(
            responseJson = JSONObject()
                .put("status", "awaiting_user_confirmation")
                .put("saved", false)
                .put("message", "Bill reminder confirmation card shown. Ask user to tap Confirm & Save."),
            card = card,
            assistantSummary = summary,
        )
    }
}
