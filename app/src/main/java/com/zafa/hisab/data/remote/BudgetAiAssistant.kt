package com.zafa.hisab.data.remote

import com.zafa.hisab.core.DeterministicBudgetAnalysis
import com.zafa.hisab.core.ExceedRiskLevel
import com.zafa.hisab.core.MoneyMath
import com.zafa.hisab.i18n.AppLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private const val BUDGET_AI_TIMEOUT_MS = 45_000L

data class BudgetAiAdvice(
    val headline: String,
    val patternSummary: String,
    val exceedRiskSummary: String,
    val dailyAllowanceNote: String,
    val categoryRecommendations: List<String>,
    val highSpendAlerts: List<String>,
    val confidenceExplanation: String,
    val modelUsed: String,
)

sealed interface BudgetAiUiState {
    data object Idle : BudgetAiUiState
    data object Loading : BudgetAiUiState
    data class Streaming(val partialChars: Int) : BudgetAiUiState
    data class Success(val advice: BudgetAiAdvice, val generatedAtMillis: Long) : BudgetAiUiState
    data class Error(val message: String) : BudgetAiUiState
}

object BudgetAiAssistant {

    private val adviceSchemaJson: JSONObject = JSONObject().apply {
        put("type", "object")
        put(
            "properties",
            JSONObject().apply {
                put("headline", JSONObject().put("type", "string").put("description", "One concise headline summarizing overall budget health."))
                put("patternSummary", JSONObject().put("type", "string").put("description", "2-3 sentence explanation of current spending patterns using only supplied figures."))
                put("exceedRiskSummary", JSONObject().put("type", "string").put("description", "Clear statement of whether budgets are likely to be exceeded and why."))
                put("dailyAllowanceNote", JSONObject().put("type", "string").put("description", "Brief explanation of basic vs adjusted daily allowance."))
                put("categoryRecommendations", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")))
                put("highSpendAlerts", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")))
                put("confidenceExplanation", JSONObject().put("type", "string"))
            },
        )
        put(
            "required",
            JSONArray(
                listOf(
                    "headline",
                    "patternSummary",
                    "exceedRiskSummary",
                    "dailyAllowanceNote",
                    "categoryRecommendations",
                    "highSpendAlerts",
                    "confidenceExplanation",
                ),
            ),
        )
    }

    private const val SHARED_SYSTEM_INSTRUCTION =
        "You are a concise personal budget analyst inside Hisab-হিসাব. " +
            "All monetary numbers, totals, remaining days, and risk scores have already been computed deterministically. " +
            "NEVER invent amounts, percentages, or categories not present in the prompt. " +
            "Respond strictly in the user's requested language (standard English or natural Bangladeshi Bengali)."

    fun buildGroundedPrompt(
        analysis: DeterministicBudgetAnalysis,
        currencyCode: String,
        language: AppLanguage,
        useBanglaDigits: Boolean,
    ): String {
        val isBn = language == AppLanguage.BN
        val targetLang = if (isBn) "Bangladeshi Bengali (বাংলাদেশি স্বাভাবিক বাংলা)" else "English"
        fun fmt(minor: Long): String = MoneyMath.formatMoney(minor, currencyCode, useBanglaDigits)

        val sb = StringBuilder()
        sb.appendLine("Respond ONLY in JSON matching the schema. Output language: $targetLang.")
        sb.appendLine("Deterministic facts (do NOT alter or recompute numbers):")
        sb.appendLine("- Confidence: ${analysis.confidence.name} (activeHistoryDays=${analysis.activeHistoryDays}, expenseTransactions=${analysis.totalExpenseCount}, sufficientHistory=${analysis.hasSufficientHistory})")
        sb.appendLine("- Total Budget Limit: ${fmt(analysis.totalBudgetLimitMinor)}")
        sb.appendLine("- Total Spent: ${fmt(analysis.totalBudgetSpentMinor)}")
        sb.appendLine("- Remaining Budget: ${fmt(analysis.totalRemainingMinor)}")
        sb.appendLine("- Basic Daily Safe-to-Spend: ${fmt(analysis.overallBasicDailyMinor)}")
        sb.appendLine("- Upcoming Committed Bills in Window: ${fmt(analysis.upcomingCommittedMinor)}")
        sb.appendLine("- Adjusted Daily Safe-to-Spend (after bills): ${fmt(analysis.overallAdjustedDailyMinor)}")
        sb.appendLine("- Highest Exceed Risk: ${analysis.highestExceedRisk.name} (budgetsAtRisk=${analysis.budgetsAtRiskCount})")

        if (analysis.primaryMetrics.isNotEmpty()) {
            sb.appendLine("- Active Budgets:")
            for (m in analysis.primaryMetrics.take(8)) {
                sb.appendLine(
                    "  * ${m.budget.name} [${m.budget.period}]: limit=${fmt(m.budget.limitMinor)}, spent=${fmt(m.spentMinor)}, " +
                        "remaining=${fmt(m.remainingMinor)}, daysLeft=${m.remainingDays}, " +
                        "basicDaily=${fmt(m.basicDailySafeMinor)}, adjustedDaily=${fmt(m.adjustedDailySafeMinor)}, " +
                        "status=${m.trackStatus.name}, risk=${m.exceedRisk.name}",
                )
            }
        }
        if (analysis.topSpendingCategories.isNotEmpty()) {
            sb.appendLine("- Current Month Top Categories:")
            for ((en, bn, amt) in analysis.topSpendingCategories) {
                val catName = if (isBn) bn else en
                sb.appendLine("  * $catName: ${fmt(amt)}")
            }
        }
        if (analysis.topCategoryAnomalies.isNotEmpty()) {
            sb.appendLine("- Unusually High Spending vs Prior Baseline:")
            for (a in analysis.topCategoryAnomalies) {
                val catName = if (isBn) a.categoryNameBn else a.categoryNameEn
                sb.appendLine("  * $catName: current=${fmt(a.currentMonthMinor)} vs 3-mo avg=${fmt(a.threeMonthAvgMinor)} (+${a.spikePercent}%)")
            }
        }
        if (!analysis.hasSufficientHistory) {
            sb.appendLine("NOTE: History is currently limited (${analysis.activeHistoryDays} days, ${analysis.totalExpenseCount} expenses). Explicitly mention this in confidenceExplanation.")
        }
        return sb.toString()
    }

    suspend fun analyze(
        analysis: DeterministicBudgetAnalysis,
        currencyCode: String,
        language: AppLanguage,
        useBanglaDigits: Boolean,
        onStreamProgress: (Int) -> Unit = {},
    ): BudgetAiAdvice {
        val prompt = buildGroundedPrompt(analysis, currencyCode, language, useBanglaDigits)
        val payload = JSONObject()
            .put("mode", "budget")
            .put("prompt", prompt)
            .put("systemInstruction", SHARED_SYSTEM_INSTRUCTION)
            .put("responseSchema", adviceSchemaJson)

        val response = try {
            withTimeout(BUDGET_AI_TIMEOUT_MS) {
                SupabaseClient.invokeEdgeFunction("hisab-ai", payload)
            }
        } catch (e: TimeoutCancellationException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        }

        val jsonString = response.optString("text")
        val modelUsed = response.optString("model").ifBlank { "gemini-2.5-flash" }
        onStreamProgress(jsonString.length)

        if (jsonString.isBlank()) {
            throw IllegalStateException("AI returned an empty response.")
        }

        return parseAdviceJson(jsonString, analysis.highestExceedRisk, modelUsed)
    }

    internal fun parseAdviceJson(
        jsonString: String,
        fallbackRisk: ExceedRiskLevel,
        modelUsed: String,
    ): BudgetAiAdvice {
        val cleaned = jsonString.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val json = try {
            JSONObject(cleaned)
        } catch (e: org.json.JSONException) {
            throw IllegalStateException("Budget AI returned an unreadable response. Please try again.", e)
        }
        val recsArray = json.optJSONArray("categoryRecommendations")
        val recs = buildList {
            if (recsArray != null) {
                for (i in 0 until recsArray.length()) {
                    val v = recsArray.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }
        val alertsArray = json.optJSONArray("highSpendAlerts")
        val alerts = buildList {
            if (alertsArray != null) {
                for (i in 0 until alertsArray.length()) {
                    val v = alertsArray.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }
        return BudgetAiAdvice(
            headline = json.optString("headline").ifBlank { "Budget status: ${fallbackRisk.name.lowercase()}" },
            patternSummary = json.optString("patternSummary"),
            exceedRiskSummary = json.optString("exceedRiskSummary"),
            dailyAllowanceNote = json.optString("dailyAllowanceNote"),
            categoryRecommendations = recs.take(3),
            highSpendAlerts = alerts.take(3),
            confidenceExplanation = json.optString("confidenceExplanation"),
            modelUsed = modelUsed,
        )
    }
}
