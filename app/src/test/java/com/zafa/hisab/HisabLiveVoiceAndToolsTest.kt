package com.zafa.hisab

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.zafa.hisab.core.MoneyMath
import com.zafa.hisab.core.MonthlyReportEngine
import com.zafa.hisab.data.local.AccountEntity
import com.zafa.hisab.data.local.BudgetEntity
import com.zafa.hisab.data.local.CategoryEntity
import com.zafa.hisab.data.local.DebtEntity
import com.zafa.hisab.data.local.RecurringBillEntity
import com.zafa.hisab.data.local.SavingsGoalEntity
import com.zafa.hisab.data.local.TransactionEntity
import com.zafa.hisab.data.remote.AiFinancialSnapshot
import com.zafa.hisab.data.remote.HisabAiAgent
import com.zafa.hisab.data.remote.SupabaseException
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.i18n.aiAgentStringsFor
import com.zafa.hisab.ui.ai.AiActionStatus
import com.zafa.hisab.ui.ai.AiChatMessage
import com.zafa.hisab.ui.ai.AiIntent
import com.zafa.hisab.ui.ai.AiPendingActionCard
import com.zafa.hisab.ui.ai.AiProposedAction
import com.zafa.hisab.ui.ai.AiRole
import com.zafa.hisab.ui.ai.DetectedLanguage
import com.zafa.hisab.ui.ai.HisabFinancialToolEngine
import com.zafa.hisab.ui.ai.HisabLanguageHelper
import com.zafa.hisab.ui.ai.LiveToolOutcome
import com.zafa.hisab.ui.ai.live.GeminiLiveClient
import com.zafa.hisab.ui.ai.live.GeminiLiveProtocol
import com.zafa.hisab.ui.ai.live.GeminiServerEvent
import com.zafa.hisab.ui.ai.live.LiveFunctionCall
import com.zafa.hisab.ui.ai.live.LiveSpeaker
import com.zafa.hisab.ui.ai.live.LiveTranscriptSegment
import com.zafa.hisab.ui.ai.live.LiveVoiceSnapshot
import com.zafa.hisab.ui.ai.live.LiveVoiceState
import com.zafa.hisab.ui.screens.HisabLiveVoiceScreen
import com.zafa.hisab.ui.theme.HisabTheme
import com.zafa.hisab.ui.theme.ThemeMode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HisabLiveVoiceAndToolsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val dhakaTz = TimeZone.getTimeZone("Asia/Dhaka")

    private fun utcMillis(year: Int, month1Based: Int, day: Int, hour: Int = 12): Long {
        val cal = Calendar.getInstance(dhakaTz).apply {
            clear()
            set(year, month1Based - 1, day, hour, 0, 0)
        }
        return cal.timeInMillis
    }

    private fun sampleSnapshot(nowMillis: Long = utcMillis(2027, 1, 2)): AiFinancialSnapshot {
        val accounts = listOf(
            AccountEntity(id = "acc_cash", name = "Cash Wallet", accountType = "CASH", currency = "BDT"),
            AccountEntity(id = "acc_bkash", name = "bKash", accountType = "BKASH", currency = "BDT"),
        )
        val categories = listOf(
            CategoryEntity(id = "cat_food", nameEn = "Food & Dining", nameBn = "খাবার", kind = "EXPENSE", iconKey = "restaurant", colorHex = 0xFF2D5A45),
            CategoryEntity(id = "cat_salary", nameEn = "Salary", nameBn = "বেতন", kind = "INCOME", iconKey = "payments", colorHex = 0xFF277B5A),
        )
        val decTx = TransactionEntity(
            id = "tx_dec_30",
            txType = "EXPENSE",
            amountMinor = 45000L,
            reportingAmountMinor = 45000L,
            categoryId = "cat_food",
            accountId = "acc_cash",
            description = "Year-end dinner",
            txTimestampMillis = utcMillis(2026, 12, 30, 21),
        )
        val janTx = TransactionEntity(
            id = "tx_jan_1",
            txType = "EXPENSE",
            amountMinor = 12000L,
            reportingAmountMinor = 12000L,
            categoryId = "cat_food",
            accountId = "acc_bkash",
            description = "New Year lunch",
            txTimestampMillis = utcMillis(2027, 1, 1, 13),
        )
        val txs = listOf(decTx, janTx)
        val reports = MonthlyReportEngine.computeAllMonthlyReports(
            transactions = txs,
            budgets = emptyList(),
            categories = categories,
            nowMillis = nowMillis,
            timeZone = dhakaTz,
        )
        return AiFinancialSnapshot(
            currencyCode = "BDT",
            language = AppLanguage.EN,
            useBanglaDigits = false,
            liquidBalanceMinor = 550000L,
            monthIncomeMinor = 2500000L,
            monthExpenseMinor = 12000L,
            prevMonthExpenseMinor = 45000L,
            accounts = accounts,
            categories = categories,
            budgets = listOf(
                BudgetEntity(id = "bud_food", name = "Food Budget", categoryId = "cat_food", period = "MONTHLY", limitMinor = 500000L),
            ),
            budgetSpentMap = mapOf("bud_food" to 12000L),
            goals = listOf(
                SavingsGoalEntity(id = "goal_laptop", title = "New Laptop", targetMinor = 6000000L, savedMinor = 1500000L),
            ),
            bills = listOf(
                RecurringBillEntity(
                    id = "bill_wifi",
                    title = "Home WiFi",
                    amountMinor = 100000L,
                    currency = "BDT",
                    accountId = "acc_bkash",
                    categoryId = "cat_food",
                    schedule = "MONTHLY",
                    billType = "EXPENSE",
                    nextDueMillis = nowMillis + 5L * 86_400_000L,
                    active = true,
                ),
            ),
            debts = listOf(
                DebtEntity(id = "d_lent", personName = "Karim", direction = "LENT", originalMinor = 200000L, remainingMinor = 200000L),
                DebtEntity(id = "d_borrowed", personName = "Rahim", direction = "BORROWED", originalMinor = 100000L, remainingMinor = 100000L),
            ),
            recentTransactions = txs,
            budgetAnalysis = null,
            nowMillis = nowMillis,
            timeZone = dhakaTz,
            accountBalances = mapOf("acc_cash" to 350000L, "acc_bkash" to 200000L),
            monthlyReports = reports,
        )
    }

    // ---- GeminiLiveProtocol tests ----

    @Test
    fun protocol_buildSetupMessage_normalizesModelAndConfiguresAudioAndTools() {
        val raw = GeminiLiveProtocol.buildSetupMessage(
            model = "gemini-live-1",
            systemInstruction = "Test instruction",
            voiceName = "Aoede",
            toolDeclarations = HisabFinancialToolEngine.toolDeclarationsJson(),
        )
        val root = JSONObject(raw)
        val setup = root.getJSONObject("setup")
        assertEquals("models/gemini-live-1", setup.getString("model"))
        val modalities = setup.getJSONObject("generationConfig").getJSONArray("responseModalities")
        assertEquals("AUDIO", modalities.getString(0))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        val funcs = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        assertTrue(funcs.length() >= 13)
    }

    @Test
    fun protocol_buildOutboundMessages_matchGeminiLiveSchema() {
        val audio = JSONObject(GeminiLiveProtocol.buildRealtimeAudioMessage("AAAA"))
        assertEquals("audio/pcm;rate=16000", audio.getJSONObject("realtimeInput").getJSONObject("audio").getString("mimeType"))
        assertEquals("AAAA", audio.getJSONObject("realtimeInput").getJSONObject("audio").getString("data"))

        val end = JSONObject(GeminiLiveProtocol.buildAudioStreamEndMessage())
        assertTrue(end.getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))

        val text = JSONObject(GeminiLiveProtocol.buildClientTextMessage("Hello"))
        assertTrue(text.getJSONObject("clientContent").getBoolean("turnComplete"))
        assertEquals("Hello", text.getJSONObject("clientContent").getJSONArray("turns").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))

        val toolResp = JSONObject(GeminiLiveProtocol.buildToolResponseMessage("c1", "get_financial_summary", JSONObject().put("ok", true)))
        val fr = toolResp.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("c1", fr.getString("id"))
        assertEquals("get_financial_summary", fr.getString("name"))
        assertTrue(fr.getJSONObject("response").getBoolean("ok"))
    }

    @Test
    fun protocol_parseServerMessages_handlesAllCoreEvents() {
        assertEquals(listOf(GeminiServerEvent.SetupComplete), GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}"""))

        val interrupted = GeminiLiveProtocol.parseServerMessage("""{"serverContent":{"interrupted":true,"turnComplete":true}}""")
        assertTrue(interrupted.any { it is GeminiServerEvent.Interrupted })
        assertTrue(interrupted.any { it is GeminiServerEvent.TurnComplete })

        val transcripts = GeminiLiveProtocol.parseServerMessage(
            """{"serverContent":{"inputTranscription":{"text":"আজকে ২০০ টাকা খরচ"},"outputTranscription":{"text":"ঠিক আছে, যোগ করছি।"}}}""",
        )
        assertEquals("আজকে ২০০ টাকা খরচ", (transcripts[0] as GeminiServerEvent.InputTranscript).text)
        assertEquals("ঠিক আছে, যোগ করছি।", (transcripts[1] as GeminiServerEvent.OutputTranscript).text)

        val audioEvents = GeminiLiveProtocol.parseServerMessage(
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQID"}}],"generationComplete":true}}}""",
            base64Decoder = { byteArrayOf(1, 2, 3) },
        )
        val chunk = audioEvents.filterIsInstance<GeminiServerEvent.AudioChunk>().first()
        assertEquals(3, chunk.pcm24k.size)

        val toolEvents = GeminiLiveProtocol.parseServerMessage(
            """{"toolCall":{"functionCalls":[{"id":"id_1","name":"get_debt_summary","args":{}}]}}""",
        )
        val call = (toolEvents.first() as GeminiServerEvent.ToolCall).calls.first()
        assertEquals("id_1", call.id)
        assertEquals("get_debt_summary", call.name)

        val goAway = GeminiLiveProtocol.parseServerMessage("""{"goAway":{"timeLeft":"30s"}}""")
        assertEquals("30s", (goAway.first() as GeminiServerEvent.GoAway).timeLeftRaw)

        val err = GeminiLiveProtocol.parseServerMessage("""{"error":{"code":429,"message":"quota exceeded"}}""")
        assertEquals(429, (err.first() as GeminiServerEvent.Error).code)

        val malformed = GeminiLiveProtocol.parseServerMessage("{not-json")
        assertTrue(malformed.first() is GeminiServerEvent.Error)

        val empty = GeminiLiveProtocol.parseServerMessage("   ")
        assertTrue(empty.first() is GeminiServerEvent.Unknown)
    }

    @Test
    fun protocol_systemInstructionAndRms_enforceSafetyAndBounds() {
        val sys = GeminiLiveProtocol.buildLiveSystemInstruction("Liquid balance: 5500 BDT", "auto")
        assertTrue(sys.contains("NEVER calculate or guess financial totals"))
        assertTrue(sys.contains("LENT"))
        assertTrue(sys.contains("BORROWED"))
        assertFalse(sys.contains("AIza"))
        assertFalse(sys.contains("GEMINI_API_KEY"))

        val silence = ByteArray(64)
        assertEquals(0f, GeminiLiveProtocol.computePcm16RmsNormalized(silence, silence.size), 0.001f)

        val loud = ByteArray(64)
        for (i in 0 until 64 step 2) {
            loud[i] = 0xFF.toByte()
            loud[i + 1] = 0x7F.toByte()
        }
        assertEquals(1f, GeminiLiveProtocol.computePcm16RmsNormalized(loud, loud.size), 0.001f)
    }

    // ---- HisabLanguageHelper tests ----

    @Test
    fun languageHelper_detectsBanglaBanglishEnglishAndParsesDates() {
        assertEquals(DetectedLanguage.BN, HisabLanguageHelper.detectLanguage("আজকে ২০০ টাকা খাবার খরচ করেছি"))
        assertEquals(DetectedLanguage.EN, HisabLanguageHelper.detectLanguage("How much did I spend this month?"))
        assertEquals(DetectedLanguage.BANGLISH, HisabLanguageHelper.detectLanguage("ajke 200 taka khabar khoroch korlam"))
        assertEquals(DetectedLanguage.MIXED, HisabLanguageHelper.detectLanguage("আজকে bKash থেকে 500 টাকা পাঠিয়েছি"))

        val now = utcMillis(2027, 1, 2)
        val yest = HisabLanguageHelper.parseRelativeOrIsoDate("গতকাল", now, dhakaTz)
        assertEquals(1, ((now - yest) / 86_400_000L).toInt())

        assertEquals(2026 to 12, HisabLanguageHelper.parseMonthSpec("last month", now, dhakaTz))
        assertEquals(2026 to 12, HisabLanguageHelper.parseMonthSpec("ডিসেম্বর", now, dhakaTz))
        assertEquals(2026 to 12, HisabLanguageHelper.parseMonthSpec("2026-12", now, dhakaTz))
        assertEquals(2027 to 1, HisabLanguageHelper.parseMonthSpec("এই মাস", now, dhakaTz))
    }

    // ---- HisabFinancialToolEngine tests ----

    @Test
    fun toolEngine_readTools_returnDeterministicRealDataWithoutFabrication() {
        val snap = sampleSnapshot()

        val summary = (HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("1", "get_financial_summary", JSONObject()),
            snap,
        ) as LiveToolOutcome.ReadResult).json
        assertEquals(MoneyMath.formatMoney(550000L, "BDT", false), summary.getString("liquidBalance"))
        assertEquals(MoneyMath.formatMoney(12000L, "BDT", false), summary.getString("monthExpense"))

        val existingAcc = (HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("2", "get_account_balance", JSONObject().put("accountName", "bKash")),
            snap,
        ) as LiveToolOutcome.ReadResult).json
        assertTrue(existingAcc.optBoolean("found", false))
        assertEquals(200000L, existingAcc.getLong("balanceMinor"))

        val missingAcc = (HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("3", "get_account_balance", JSONObject().put("accountName", "RocketNonExistent")),
            snap,
        ) as LiveToolOutcome.ReadResult).json
        assertFalse(missingAcc.optBoolean("found", true))

        val debts = (HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("4", "get_debt_summary", JSONObject()),
            snap,
        ) as LiveToolOutcome.ReadResult).json
        assertEquals(MoneyMath.formatMoney(200000L, "BDT", false), debts.getString("totalLentReceivable"))
        assertEquals(MoneyMath.formatMoney(100000L, "BDT", false), debts.getString("totalBorrowedPayable"))
        assertFalse(debts.toString().contains("Karim"))
        assertFalse(debts.toString().contains("Rahim"))

        val decReport = (HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("5", "get_monthly_report", JSONObject().put("month", "2026-12")),
            snap,
        ) as LiveToolOutcome.ReadResult).json
        assertEquals("2026-12", decReport.getString("monthKey"))
        assertEquals(MoneyMath.formatMoney(45000L, "BDT", false), decReport.getString("expense"))

        val janReport = (HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("6", "get_monthly_report", JSONObject().put("month", "2027-01")),
            snap,
        ) as LiveToolOutcome.ReadResult).json
        assertEquals("2027-01", janReport.getString("monthKey"))
        assertEquals(MoneyMath.formatMoney(12000L, "BDT", false), janReport.getString("expense"))
    }

    @Test
    fun toolEngine_writeProposals_requireConfirmationAndGenerateUniqueIdempotencyKeys() {
        val snap = sampleSnapshot()

        val tx1 = HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall(
                "t1",
                "propose_transaction",
                JSONObject()
                    .put("txType", "EXPENSE")
                    .put("amount", 200)
                    .put("category", "Food")
                    .put("account", "Cash")
                    .put("description", "Lunch"),
            ),
            snap,
        ) as LiveToolOutcome.ProposedAction
        val tx2 = HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall(
                "t2",
                "propose_transaction",
                JSONObject()
                    .put("txType", "EXPENSE")
                    .put("amount", 200)
                    .put("category", "Food")
                    .put("account", "Cash")
                    .put("description", "Lunch"),
            ),
            snap,
        ) as LiveToolOutcome.ProposedAction
        assertTrue(tx1.card.idempotencyKey.isNotBlank())
        assertNotEquals(tx1.card.idempotencyKey, tx2.card.idempotencyKey)
        assertEquals(AiActionStatus.PENDING, tx1.card.status)

        val badTx = HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall("t3", "propose_transaction", JSONObject().put("txType", "EXPENSE").put("amount", 0)),
            snap,
        )
        assertTrue(badTx is LiveToolOutcome.ReadResult)

        val debt = HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall(
                "d1",
                "propose_debt",
                JSONObject()
                    .put("personName", "Rafi")
                    .put("direction", "LENT")
                    .put("amount", 500),
            ),
            snap,
        ) as LiveToolOutcome.ProposedAction
        val debtAct = debt.card.action as AiProposedAction.CreateDebt
        assertEquals("LENT", debtAct.direction)
        assertEquals(50000L, debtAct.amountMinor)

        val deposit = HisabFinancialToolEngine.executeToolCall(
            LiveFunctionCall(
                "s1",
                "propose_savings_action",
                JSONObject()
                    .put("actionType", "CONTRIBUTE")
                    .put("goalTitle", "Laptop")
                    .put("amount", 1000),
            ),
            snap,
        ) as LiveToolOutcome.ProposedAction
        val depAct = deposit.card.action as AiProposedAction.ContributeSavingsGoal
        assertEquals("goal_laptop", depAct.targetGoalId)
        assertEquals(100000L, depAct.addAmountMinor)
    }

    // ---- Text Chat Fallback Parsing for Debt & Savings Deposit ----

    @Test
    fun hisabAiAgent_parsesProposedDebtAndSavingsContribution() {
        val snap = sampleSnapshot()

        val debtJson = JSONObject()
            .put("replyText", "Prepared due card.")
            .put("intent", "CREATE_DEBT")
            .put("isFactGrounded", false)
            .put("isSuggestion", false)
            .put("needsClarification", false)
            .put("highlights", JSONArray())
            .put("categorySummary", JSONArray())
            .put(
                "proposedDebt",
                JSONObject()
                    .put("personName", "Tariq")
                    .put("direction", "BORROWED")
                    .put("amountMajor", 750.0)
                    .put("notes", "Bus fare"),
            )
            .toString()
        val parsedDebt = HisabAiAgent.parseAgentResponseJson(debtJson, snap, "gemini-test")
        assertEquals(AiIntent.CREATE_DEBT, parsedDebt.intent)
        val debtAction = parsedDebt.proposedAction as AiProposedAction.CreateDebt
        assertEquals("BORROWED", debtAction.direction)
        assertEquals("Tariq", debtAction.personName)
        assertEquals(75000L, debtAction.amountMinor)

        // Missing direction must not produce a debt action
        val badDebtJson = JSONObject()
            .put("replyText", "Need direction.")
            .put("intent", "CREATE_DEBT")
            .put("isFactGrounded", false)
            .put("isSuggestion", false)
            .put("needsClarification", false)
            .put("highlights", JSONArray())
            .put("categorySummary", JSONArray())
            .put("proposedDebt", JSONObject().put("personName", "Tariq").put("amountMajor", 750.0))
            .toString()
        assertNull(HisabAiAgent.parseAgentResponseJson(badDebtJson, snap, "gemini-test").proposedAction)

        val contribJson = JSONObject()
            .put("replyText", "Prepared deposit card.")
            .put("intent", "CONTRIBUTE_GOAL")
            .put("isFactGrounded", false)
            .put("isSuggestion", false)
            .put("needsClarification", false)
            .put("highlights", JSONArray())
            .put("categorySummary", JSONArray())
            .put(
                "proposedSavingsContribution",
                JSONObject().put("goalId", "goal_laptop").put("goalTitle", "New Laptop").put("amountMajor", 2000.0),
            )
            .toString()
        val parsedContrib = HisabAiAgent.parseAgentResponseJson(contribJson, snap, "gemini-test")
        val contribAct = parsedContrib.proposedAction as AiProposedAction.ContributeSavingsGoal
        assertEquals("goal_laptop", contribAct.targetGoalId)
        assertEquals(200000L, contribAct.addAmountMinor)
    }

    // ---- Error Classification Tests ----

    @Test
    fun classifyLiveError_mapsAuthNotDeployedQuotaKeyAndNetworkErrors() {
        val (authMsg, authFallback) = GeminiLiveClient.classifyLiveError(
            SupabaseException(401, "Sign in required", "AUTH_REQUIRED"),
            isBn = false,
        )
        assertTrue(authMsg.contains("sign in", ignoreCase = true))
        assertFalse(authFallback)

        val (fnMsg, fnFallback) = GeminiLiveClient.classifyLiveError(
            SupabaseException(404, "Function not found", "NOT_FOUND"),
            isBn = false,
        )
        assertTrue(fnMsg.contains("hisab-ai-live-token", ignoreCase = true))
        assertTrue(fnFallback)

        val (quotaMsg, quotaFallback) = GeminiLiveClient.classifyLiveError(
            SupabaseException(429, "Daily limit reached", "RATE_LIMITED"),
            isBn = false,
        )
        assertTrue(quotaMsg.isNotBlank())
        assertTrue(quotaFallback)

        val (keyMsg, keyFallback) = GeminiLiveClient.classifyLiveError(
            IllegalStateException("GEMINI_API_KEY missing on server"),
            isBn = true,
        )
        assertTrue(keyMsg.contains("GEMINI_API_KEY"))
        assertTrue(keyFallback)

        val (netMsg, netFallback) = GeminiLiveClient.classifyLiveError(
            IOException("Unable to resolve host"),
            isBn = false,
        )
        assertTrue(netMsg.contains("internet", ignoreCase = true) || netMsg.contains("connection", ignoreCase = true))
        assertTrue(netFallback)
    }

    // ---- Robolectric Compose UI Tests ----

    @Test
    fun liveVoiceScreen_rendersListeningErrorFallbackAndFloatingConfirmationCard() {
        val strings = aiAgentStringsFor(AppLanguage.EN)
        var switchedToText = false
        var editedAction: AiProposedAction? = null

        val pendingMsg = AiChatMessage(
            id = "lv_msg_1",
            role = AiRole.ASSISTANT,
            text = "Ready to record debt",
            fromVoice = true,
            pendingAction = AiPendingActionCard(
                action = AiProposedAction.CreateDebt(
                    personName = "Rafi",
                    direction = "LENT",
                    amountMinor = 50000L,
                    currency = "BDT",
                    dueDateMillis = null,
                    dateDisplay = "",
                ),
                idempotencyKey = "idem_1",
            ),
        )

        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.DARK) {
                HisabLiveVoiceScreen(
                    liveState = LiveVoiceSnapshot(
                        state = LiveVoiceState.ERROR,
                        errorMessage = "Daily live voice limit reached.",
                        remainingQuotaToday = 0,
                        maxQuotaToday = 30,
                        transcript = listOf(
                            LiveTranscriptSegment("s1", LiveSpeaker.USER, "Rafi ke 500 taka dhar dilam"),
                        ),
                    ),
                    pendingCards = listOf(pendingMsg),
                    hasMicPermission = true,
                    language = AppLanguage.EN,
                    useBanglaDigits = false,
                    strings = strings,
                    onRequestMicPermission = {},
                    onStartOrReconnect = {},
                    onToggleMicMute = {},
                    onToggleSpeakerMute = {},
                    onInterrupt = {},
                    onEndSession = {},
                    onSwitchToTextChat = { switchedToText = true },
                    onConfirmAction = {},
                    onEditAction = { _, updated -> editedAction = updated },
                    onCancelAction = {},
                    onUndoAction = {},
                    onOpenManual = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("hisab_live_voice_screen").assertIsDisplayed()
        composeRule.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(hasTestTag("live_error_banner"))
        composeRule.onNodeWithTag("live_error_banner").assertIsDisplayed()
        composeRule.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(hasTestTag("live_fallback_text_btn"))
        composeRule.onNodeWithTag("live_fallback_text_btn").performClick()
        assertTrue(switchedToText)

        composeRule.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(hasTestTag("ai_action_card_lv_msg_1"))
        composeRule.onNodeWithTag("ai_action_card_lv_msg_1").assertIsDisplayed()
        composeRule.onNodeWithText("Rafi").assertIsDisplayed()
        composeRule.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(hasTestTag("ai_edit_btn_lv_msg_1"))
        composeRule.onNodeWithTag("ai_edit_btn_lv_msg_1").performClick()
        composeRule.onNodeWithTag("ai_edit_save_btn").performClick()
        assertNotNull(editedAction)
        assertEquals(50000L, (editedAction as AiProposedAction.CreateDebt).amountMinor)
    }

    @Test
    fun liveVoiceScreen_showsMicPermissionCtaWhenDenied() {
        val strings = aiAgentStringsFor(AppLanguage.BN)
        var requested = false
        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.LIGHT) {
                HisabLiveVoiceScreen(
                    liveState = LiveVoiceSnapshot(state = LiveVoiceState.IDLE),
                    pendingCards = emptyList(),
                    hasMicPermission = false,
                    language = AppLanguage.BN,
                    useBanglaDigits = true,
                    strings = strings,
                    onRequestMicPermission = { requested = true },
                    onStartOrReconnect = {},
                    onToggleMicMute = {},
                    onToggleSpeakerMute = {},
                    onInterrupt = {},
                    onEndSession = {},
                    onSwitchToTextChat = {},
                    onConfirmAction = {},
                    onEditAction = { _, _ -> },
                    onCancelAction = {},
                    onUndoAction = {},
                    onOpenManual = {},
                    onBack = {},
                )
            }
        }
        composeRule.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(hasTestTag("live_grant_mic_btn"))
        composeRule.onNodeWithTag("live_grant_mic_btn").assertIsDisplayed().performClick()
        assertTrue(requested)
    }
}
