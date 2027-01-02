package com.zafa.hisab

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.zafa.hisab.core.HisabIdGenerator
import com.zafa.hisab.data.local.AccountEntity
import com.zafa.hisab.data.local.UserPreferences
import com.zafa.hisab.data.remote.HisabUser
import com.zafa.hisab.data.remote.SocialRemoteApi
import com.zafa.hisab.data.remote.SocialRepository
import com.zafa.hisab.data.remote.SocialUiSnapshot
import com.zafa.hisab.i18n.AppLanguage
import com.zafa.hisab.i18n.stringsFor
import com.zafa.hisab.ui.HisabUiState
import com.zafa.hisab.ui.screens.HomeDashboardScreen
import com.zafa.hisab.ui.screens.LedgerScreen
import com.zafa.hisab.ui.screens.MoreHubScreen
import com.zafa.hisab.ui.screens.SettingsScreen
import com.zafa.hisab.ui.theme.HisabTheme
import com.zafa.hisab.ui.theme.ThemeMode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class HisabIdAndPerformanceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeSocialRemoteApi(
        override var currentUser: HisabUser? = HisabUser(
            uid = "uid-alice-1",
            email = "alice@example.com",
            displayName = "Alice Rahman",
            photoUrl = null,
        ),
    ) : SocialRemoteApi {
        val publicProfiles = linkedMapOf<String, JSONObject>()
        val hisabIds = linkedMapOf<String, JSONObject>()
        val insertedHisabIds = mutableListOf<String>()
        val upsertedTables = mutableListOf<String>()
        var failNextWith: Throwable? = null

        override suspend fun restGetArray(table: String, query: String): JSONArray {
            failNextWith?.let { throw it }
            return when (table) {
                "public_profiles" -> {
                    val uidEq = extractParam(query, "uid=eq.")
                    val hidEq = extractParam(query, "hisab_id=eq.")
                    val out = JSONArray()
                    publicProfiles.values.forEach { obj ->
                        val matches = (uidEq == null || obj.optString("uid") == uidEq) &&
                            (hidEq == null || obj.optString("hisab_id") == hidEq)
                        if (matches) out.put(JSONObject(obj.toString()))
                    }
                    out
                }
                "hisab_ids" -> {
                    val uidEq = extractParam(query, "uid=eq.")
                    val hidEq = extractParam(query, "hisab_id=eq.")
                    val out = JSONArray()
                    hisabIds.values.forEach { obj ->
                        val matches = (uidEq == null || obj.optString("uid") == uidEq) &&
                            (hidEq == null || obj.optString("hisab_id") == hidEq)
                        if (matches) out.put(JSONObject(obj.toString()))
                    }
                    out
                }
                else -> JSONArray()
            }
        }

        override suspend fun restInsert(table: String, body: JSONObject) {
            failNextWith?.let { throw it }
            if (table == "hisab_ids") {
                val id = body.getString("hisab_id")
                val uid = body.getString("uid")
                if (hisabIds.containsKey(id)) {
                    throw IllegalStateException("Supabase POST /hisab_ids failed (409): duplicate key value violates unique constraint")
                }
                val row = JSONObject()
                    .put("hisab_id", id)
                    .put("uid", uid)
                hisabIds[id] = row
                insertedHisabIds += id
            }
        }

        override suspend fun restUpsert(table: String, body: JSONObject, onConflict: String?) {
            failNextWith?.let { throw it }
            upsertedTables += table
            if (table == "hisab_ids") {
                throw SecurityException("RLS violation: UPDATE forbidden on hisab_ids")
            }
            if (table == "public_profiles") {
                val uid = body.getString("uid")
                val row = JSONObject(body.toString())
                publicProfiles[uid] = row
            }
        }

        override suspend fun restPatch(table: String, query: String, body: JSONObject) = Unit
        override suspend fun restDelete(table: String, query: String) = Unit

        private fun extractParam(query: String, prefix: String): String? {
            val idx = query.indexOf(prefix)
            if (idx < 0) return null
            val rest = query.substring(idx + prefix.length)
            val amp = rest.indexOf('&')
            return if (amp >= 0) rest.substring(0, amp) else rest
        }
    }

    @Test
    fun existingProfileHisabIdIsReturnedImmediatelyWithoutRegenerationOrHisabIdsUpsert() = runBlocking {
        val api = FakeSocialRemoteApi()
        api.publicProfiles["uid-alice-1"] = JSONObject()
            .put("uid", "uid-alice-1")
            .put("hisab_id", "HSB7K92MP")
            .put("display_name", "Alice Rahman")
            .put("photo_data_uri", "")
            .put("monitoring_enabled", false)
        api.hisabIds["HSB7K92MP"] = JSONObject()
            .put("hisab_id", "HSB7K92MP")
            .put("uid", "uid-alice-1")

        val genCalls = AtomicInteger(0)
        val repo = SocialRepository(
            context = null,
            remoteApi = api,
            idGenerator = {
                genCalls.incrementAndGet()
                "NEWID1234"
            },
        )

        val result = repo.ensureHisabIdAndProfile("Alice Rahman", "", false)
        assertTrue(result.isSuccess)
        assertEquals("HSB7K92MP", result.getOrNull())
        assertEquals(0, genCalls.get())
        assertTrue(api.insertedHisabIds.isEmpty())
        assertFalse("hisab_ids" in api.upsertedTables)
    }

    @Test
    fun missingHisabIdIsAutoGeneratedOnceSavedPermanentlyAndStableAcrossOpens() = runBlocking {
        val api = FakeSocialRemoteApi()
        val seq = ArrayDeque(listOf("HSB84KM2P", "HSB99ZZ88"))
        val repo = SocialRepository(
            context = null,
            remoteApi = api,
            idGenerator = { seq.removeFirst() },
        )

        val first = repo.ensureHisabIdAndProfile("Alice Rahman", "", false)
        assertTrue(first.isSuccess)
        val claimedId = first.getOrThrow()
        assertEquals("HSB84KM2P", claimedId)
        assertTrue(HisabIdGenerator.isStrictGeneratedId(claimedId))
        assertEquals(listOf("HSB84KM2P"), api.insertedHisabIds)
        assertEquals("HSB84KM2P", api.publicProfiles["uid-alice-1"]?.optString("hisab_id"))

        // Second open reuses saved ID and never generates a new one.
        val second = repo.ensureHisabIdAndProfile("Alice Rahman", "", false, localCachedId = claimedId)
        assertTrue(second.isSuccess)
        assertEquals("HSB84KM2P", second.getOrNull())
        assertEquals(1, api.insertedHisabIds.size)
        assertFalse("hisab_ids" in api.upsertedTables)
    }

    @Test
    fun partialClaimInHisabIdsRecoversWithoutCreatingDuplicateId() = runBlocking {
        val api = FakeSocialRemoteApi()
        api.hisabIds["RECOVER29"] = JSONObject()
            .put("hisab_id", "RECOVER29")
            .put("uid", "uid-alice-1")

        val genCalls = AtomicInteger(0)
        val repo = SocialRepository(
            context = null,
            remoteApi = api,
            idGenerator = {
                genCalls.incrementAndGet()
                "SHOULDNOT"
            },
        )

        val recovered = repo.ensureHisabIdAndProfile("Alice Rahman", "", false)
        assertTrue(recovered.isSuccess)
        assertEquals("RECOVER29", recovered.getOrNull())
        assertEquals(0, genCalls.get())
        assertEquals("RECOVER29", api.publicProfiles["uid-alice-1"]?.optString("hisab_id"))
    }

    @Test
    fun concurrentCallsClaimSingleStableIdAndIgnoreOtherUsersCachedId() = runBlocking {
        val api = FakeSocialRemoteApi()
        api.hisabIds["OTHERUSER"] = JSONObject()
            .put("hisab_id", "OTHERUSER")
            .put("uid", "uid-bob-2")

        val counter = AtomicInteger(0)
        val ids = listOf("ALICE772K", "ALICE883M", "ALICE994N")
        val repo = SocialRepository(
            context = null,
            remoteApi = api,
            idGenerator = { ids[counter.getAndIncrement()] },
        )

        val results = coroutineScope {
            (1..6).map {
                async {
                    repo.ensureHisabIdAndProfile(
                        displayName = "Alice Rahman",
                        photoDataUri = "",
                        monitoringEnabled = false,
                        localCachedId = "OTHERUSER",
                    )
                }
            }.awaitAll()
        }

        assertTrue(results.all { it.isSuccess })
        val distinct = results.map { it.getOrThrow() }.toSet()
        assertEquals(setOf("ALICE772K"), distinct)
        assertEquals(1, api.insertedHisabIds.size)
    }

    @Test
    fun networkFailureFailsFastWithoutInfiniteRetry() = runBlocking {
        val api = FakeSocialRemoteApi()
        api.failNextWith = IllegalStateException("Network timeout")
        val genCalls = AtomicInteger(0)
        val repo = SocialRepository(
            context = null,
            remoteApi = api,
            idGenerator = {
                genCalls.incrementAndGet()
                "NEVERUSED"
            },
        )

        val result = repo.ensureHisabIdAndProfile("Alice", "", false)
        assertTrue(result.isFailure)
        assertEquals(0, genCalls.get())
    }

    @Test
    fun settingsProfileShowsCompactHisabIdCopiesToClipboardAndHasNoGenerateButton() {
        val en = stringsFor(AppLanguage.EN)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("empty", ""))

        val state = HisabUiState(
            prefs = UserPreferences(
                language = AppLanguage.EN,
                themeMode = ThemeMode.DARK,
                hisabId = "HSB84KM2P",
            ),
            strings = en,
            currentUser = HisabUser("uid-alice-1", "alice@example.com", "Alice Rahman", null),
            socialState = SocialUiSnapshot(myHisabId = "HSB84KM2P"),
            ready = true,
        )

        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    state = state,
                    onBack = {},
                    onLanguageChange = {},
                    onCurrencyChange = {},
                    onThemeModeChange = {},
                    onAccentChange = {},
                    onBanglaDigitsChange = {},
                    onSetPin = {},
                    onRemovePin = {},
                    onBiometricLockChange = {},
                    onPrivacyModeChange = {},
                    onNotificationsConfigChange = { _, _, _ -> },
                    onSaveAccount = {},
                    onBudgetCycleStartDayChange = {},
                    onZeroBasedChange = {},
                    onImportCsv = { _, _ -> },
                    onExportJsonBackup = { "{}" },
                    onDeleteAllData = {},
                    onGoogleSignedIn = {},
                    onSignOutComplete = {},
                    onSyncNow = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("generate_hisab_id_button").assertDoesNotExist()
        composeRule.onNodeWithText("Generate Hisab ID").assertDoesNotExist()
        composeRule.onNodeWithText("Loading...").assertDoesNotExist()

        composeRule.onNodeWithTag("profile_hisab_id_badge").assertIsDisplayed()
        composeRule.onNodeWithText("${en.hisabIdLabel}: HSB84KM2P").assertIsDisplayed()

        composeRule.onNodeWithTag("copy_hisab_id_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hisab_id_copied_msg").assertIsDisplayed()
        composeRule.onNodeWithText("Hisab ID copied!").assertIsDisplayed()
        assertEquals("HSB84KM2P", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun settingsProfileShowsLoadingOnlyWhenCheckingAndErrorWithRetryOnFailure() {
        val en = stringsFor(AppLanguage.EN)
        val user = HisabUser("uid-alice-1", "alice@example.com", "Alice Rahman", null)
        var uiState by mutableStateOf(
            HisabUiState(
                prefs = UserPreferences(language = AppLanguage.EN, themeMode = ThemeMode.DARK),
                strings = en,
                currentUser = user,
                hisabIdLoading = true,
                hisabIdError = null,
                ready = true,
            ),
        )
        var claimCalls = 0

        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    state = uiState,
                    onBack = {},
                    onLanguageChange = {},
                    onCurrencyChange = {},
                    onThemeModeChange = {},
                    onAccentChange = {},
                    onBanglaDigitsChange = {},
                    onSetPin = {},
                    onRemovePin = {},
                    onBiometricLockChange = {},
                    onPrivacyModeChange = {},
                    onNotificationsConfigChange = { _, _, _ -> },
                    onSaveAccount = {},
                    onBudgetCycleStartDayChange = {},
                    onZeroBasedChange = {},
                    onImportCsv = { _, _ -> },
                    onExportJsonBackup = { "{}" },
                    onDeleteAllData = {},
                    onClaimHisabId = { claimCalls++ },
                    onGoogleSignedIn = {},
                    onSignOutComplete = {},
                    onSyncNow = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("profile_hisab_id_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("generate_hisab_id_button").assertDoesNotExist()
        composeRule.onNodeWithText("Loading...").assertDoesNotExist()

        uiState = uiState.copy(
            hisabIdLoading = false,
            hisabIdError = "Connection failed",
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("profile_hisab_id_loading").assertDoesNotExist()
        composeRule.onNodeWithTag("profile_hisab_id_error").assertIsDisplayed()
        composeRule.onNodeWithTag("profile_hisab_id_error").assertTextContains("Connection failed")
        composeRule.onNodeWithTag("retry_hisab_id_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, claimCalls)
    }

    @Test
    fun settingsProfileAutomaticallyTriggersHisabIdCheckWhenBlankAndSignedIn() {
        val en = stringsFor(AppLanguage.EN)
        var autoCheckCount = 0
        val state = HisabUiState(
            prefs = UserPreferences(language = AppLanguage.EN, themeMode = ThemeMode.DARK),
            strings = en,
            currentUser = HisabUser("uid-alice-1", "alice@example.com", "Alice Rahman", null),
            hisabIdLoading = false,
            hisabIdError = null,
            ready = true,
        )

        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    state = state,
                    onBack = {},
                    onLanguageChange = {},
                    onCurrencyChange = {},
                    onThemeModeChange = {},
                    onAccentChange = {},
                    onBanglaDigitsChange = {},
                    onSetPin = {},
                    onRemovePin = {},
                    onBiometricLockChange = {},
                    onPrivacyModeChange = {},
                    onNotificationsConfigChange = { _, _, _ -> },
                    onSaveAccount = {},
                    onBudgetCycleStartDayChange = {},
                    onZeroBasedChange = {},
                    onImportCsv = { _, _ -> },
                    onExportJsonBackup = { "{}" },
                    onDeleteAllData = {},
                    onClaimHisabId = { autoCheckCount++ },
                    onGoogleSignedIn = {},
                    onSignOutComplete = {},
                    onSyncNow = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, autoCheckCount)
    }

    @Test
    fun saveableStateHolderPreservesLedgerFilterStateAcrossRapidTabSwitches() {
        val en = stringsFor(AppLanguage.EN)
        val state = HisabUiState(
            prefs = UserPreferences(language = AppLanguage.EN, themeMode = ThemeMode.DARK),
            strings = en,
            accounts = listOf(
                AccountEntity(id = "acc_cash", name = "Cash", accountType = "CASH", openingBalanceMinor = 50000L),
            ),
            accountBalances = mapOf("acc_cash" to 50000L),
            liquidBalanceMinor = 50000L,
            ready = true,
        )
        var activeTab by mutableStateOf(1) // Start on Ledger

        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.DARK) {
                val stateHolder = rememberSaveableStateHolder()
                Box(modifier = Modifier.fillMaxSize()) {
                    stateHolder.SaveableStateProvider(activeTab) {
                        when (activeTab) {
                            0 -> HomeDashboardScreen(
                                state = state,
                                onTogglePrivacy = {},
                                onOpenSettings = {},
                                onQuickAdd = { _, _, _ -> },
                                onOpenLedger = {},
                                onOpenBudgets = {},
                                onEditTransaction = {},
                            )
                            1 -> LedgerScreen(
                                state = state,
                                onEditTransaction = {},
                                onDeleteTransaction = {},
                                onDuplicateTransaction = {},
                            )
                            else -> MoreHubScreen(
                                state = state,
                                onOpenPlan = {},
                                onOpenJournal = {},
                                onOpenSharedSplitter = {},
                                onOpenRecurring = {},
                                onOpenAccounts = {},
                                onOpenThemes = {},
                                onOpenRewards = {},
                                onOpenFriends = {},
                                onOpenSettings = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ledger_search_input").performTextInput("coffee")
        composeRule.waitForIdle()

        // Rapidly switch Home -> More -> Home -> Ledger
        activeTab = 0
        composeRule.waitForIdle()
        activeTab = 2
        composeRule.waitForIdle()
        activeTab = 0
        composeRule.waitForIdle()
        activeTab = 1
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ledger_search_input").assertTextContains("coffee")
    }
}
