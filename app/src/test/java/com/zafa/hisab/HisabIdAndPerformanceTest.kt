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
import com.zafa.hisab.data.remote.FriendRequestDoc
import com.zafa.hisab.data.remote.HisabUser
import com.zafa.hisab.data.remote.PublicProfileDoc
import com.zafa.hisab.data.remote.SocialRemoteApi
import com.zafa.hisab.data.remote.SocialRepository
import com.zafa.hisab.data.remote.SocialUiSnapshot
import com.zafa.hisab.data.remote.SocialValidationError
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
        val friendRequests = linkedMapOf<String, JSONObject>()
        val friendships = linkedMapOf<String, JSONObject>()
        val blocks = linkedMapOf<String, JSONObject>()
        val insertedHisabIds = mutableListOf<String>()
        val upsertedTables = mutableListOf<String>()
        var failNextWith: Throwable? = null
        val failWriteOnTable = mutableMapOf<String, Throwable>()
        var simulateConflictOnFriendRequestInsert: Boolean = false

        override suspend fun restGetArray(table: String, query: String): JSONArray {
            failNextWith?.let { throw it }
            return when (table) {
                "public_profiles" -> filterRows(publicProfiles.values, query, listOf("uid", "hisab_id"))
                "hisab_ids" -> filterRows(hisabIds.values, query, listOf("uid", "hisab_id"))
                "friend_requests" -> filterRows(friendRequests.values, query, listOf("id", "from_uid", "to_uid", "status"))
                "friendships" -> filterRows(friendships.values, query, listOf("id", "uid1", "uid2"))
                "blocks" -> filterRows(blocks.values, query, listOf("id", "blocker_uid", "blocked_uid"))
                else -> JSONArray()
            }
        }

        override suspend fun restInsert(table: String, body: JSONObject) {
            failNextWith?.let { throw it }
            failWriteOnTable[table]?.let { throw it }
            when (table) {
                "hisab_ids" -> {
                    val id = body.getString("hisab_id")
                    val uid = body.getString("uid")
                    if (hisabIds.containsKey(id) || hisabIds.values.any { it.optString("uid") == uid }) {
                        throw IllegalStateException("Supabase POST /hisab_ids failed (409): 23505 duplicate key value violates unique constraint")
                    }
                    val row = JSONObject()
                        .put("hisab_id", id)
                        .put("uid", uid)
                    hisabIds[id] = row
                    insertedHisabIds += id
                }
                "friend_requests" -> {
                    if (simulateConflictOnFriendRequestInsert) {
                        simulateConflictOnFriendRequestInsert = false
                        throw IllegalStateException("Supabase POST /friend_requests failed (409): 23505 duplicate key value violates unique constraint idx_friend_requests_unique_pending_pair")
                    }
                    val id = body.getString("id")
                    val fromUid = body.getString("from_uid")
                    val toUid = body.getString("to_uid")
                    if (fromUid == toUid) {
                        throw IllegalStateException("Supabase POST /friend_requests failed (400): chk_friend_requests_no_self")
                    }
                    val pair = setOf(fromUid, toUid)
                    val pendingPairExists = friendRequests.values.any {
                        it.optString("status") == "PENDING" &&
                            setOf(it.optString("from_uid"), it.optString("to_uid")) == pair
                    }
                    if (friendRequests.containsKey(id) || pendingPairExists) {
                        throw IllegalStateException("Supabase POST /friend_requests failed (409): 23505 duplicate key value violates unique constraint")
                    }
                    friendRequests[id] = JSONObject(body.toString())
                }
            }
        }

        override suspend fun restUpsert(table: String, body: JSONObject, onConflict: String?) {
            failNextWith?.let { throw it }
            failWriteOnTable[table]?.let { throw it }
            upsertedTables += table
            when (table) {
                "hisab_ids" -> throw SecurityException("RLS violation: UPDATE forbidden on hisab_ids")
                "public_profiles" -> {
                    val uid = body.getString("uid")
                    publicProfiles[uid] = JSONObject(body.toString())
                }
                "friendships" -> {
                    val id = body.getString("id")
                    friendships[id] = JSONObject(body.toString())
                }
                "blocks" -> {
                    val id = body.getString("id")
                    blocks[id] = JSONObject(body.toString())
                }
            }
        }

        override suspend fun restPatch(table: String, query: String, body: JSONObject) {
            failNextWith?.let { throw it }
            failWriteOnTable[table]?.let { throw it }
            val targetMap = when (table) {
                "friend_requests" -> friendRequests
                "public_profiles" -> publicProfiles
                else -> return
            }
            targetMap.values.filter { matchesQuery(it, query, listOf("id", "uid", "from_uid", "to_uid", "status")) }
                .forEach { row ->
                    val keys = body.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        row.put(k, body.get(k))
                    }
                }
        }

        override suspend fun restDelete(table: String, query: String) {
            failNextWith?.let { throw it }
            val targetMap = when (table) {
                "friend_requests" -> friendRequests
                "friendships" -> friendships
                "blocks" -> blocks
                else -> return
            }
            val keysToRemove = targetMap.entries
                .filter { (_, row) -> matchesQuery(row, query, listOf("id", "from_uid", "to_uid")) }
                .map { it.key }
            keysToRemove.forEach { targetMap.remove(it) }
        }

        private fun filterRows(rows: Collection<JSONObject>, query: String, fields: List<String>): JSONArray {
            val out = JSONArray()
            rows.filter { matchesQuery(it, query, fields) }.forEach { out.put(JSONObject(it.toString())) }
            return out
        }

        private fun matchesQuery(row: JSONObject, query: String, fields: List<String>): Boolean {
            for (field in fields) {
                val eq = extractParam(query, "$field=eq.")
                if (eq != null && row.optString(field) != eq) return false
            }
            val orClause = extractOrClause(query)
            if (orClause != null) {
                val parts = orClause.split(',')
                val matchedAny = parts.any { part ->
                    val eqIdx = part.indexOf(".eq.")
                    if (eqIdx <= 0) false
                    else {
                        val f = part.substring(0, eqIdx)
                        val v = part.substring(eqIdx + 4)
                        row.optString(f) == v
                    }
                }
                if (!matchedAny) return false
            }
            return true
        }

        private fun extractOrClause(query: String): String? {
            val idx = query.indexOf("or=(")
            if (idx < 0) return null
            val rest = query.substring(idx + 4)
            val close = rest.indexOf(')')
            return if (close >= 0) rest.substring(0, close) else null
        }

        private fun extractParam(query: String, prefix: String): String? =
            query.split('&').firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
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
    fun databaseInsertFailureOrMissingTableNeverReportsSuccessAndAllowsRetry() = runBlocking {
        val api = FakeSocialRemoteApi()
        api.failWriteOnTable["public_profiles"] = IllegalStateException(
            "Supabase UPSERT /public_profiles failed (404): Could not find the table 'public.public_profiles' in the schema cache",
        )
        val repo = SocialRepository(
            context = null,
            remoteApi = api,
            idGenerator = { "HSB7K92MP" },
        )

        val failedAttempt = repo.ensureHisabIdAndProfile("Alice Rahman", "", false)
        assertTrue(failedAttempt.isFailure)
        assertTrue(failedAttempt.exceptionOrNull()?.message.orEmpty().contains("public_profiles"))

        // Fix DB and retry -> preserves the already claimed ID in hisab_ids and succeeds cleanly.
        api.failWriteOnTable.clear()
        val retryAttempt = repo.ensureHisabIdAndProfile("Alice Rahman", "", false)
        assertTrue(retryAttempt.isSuccess)
        assertEquals("HSB7K92MP", retryAttempt.getOrNull())
        assertEquals(1, api.insertedHisabIds.size)
        assertEquals("HSB7K92MP", api.publicProfiles["uid-alice-1"]?.optString("hisab_id"))
    }

    @Test
    fun lookupUserByHisabIdFindsNormalizedTargetHidesSelfAndBlockedAndPropagatesSchemaError() = runBlocking {
        val api = FakeSocialRemoteApi()
        api.hisabIds["ALICE111"] = JSONObject().put("hisab_id", "ALICE111").put("uid", "uid-alice-1")
        api.publicProfiles["uid-alice-1"] = JSONObject()
            .put("uid", "uid-alice-1")
            .put("hisab_id", "ALICE111")
            .put("display_name", "Alice Rahman")
        // Bob only exists in public_profiles (tests fallback lookup)
        api.publicProfiles["uid-bob-2"] = JSONObject()
            .put("uid", "uid-bob-2")
            .put("hisab_id", "BOB22288")
            .put("display_name", "Bob Hasan")

        val repo = SocialRepository(context = null, remoteApi = api)

        // Lookup Bob with hyphenated/lowercase formatting
        val foundBob = repo.lookupUserByHisabId("bob-22288")
        assertTrue(foundBob.isSuccess)
        assertEquals("uid-bob-2", foundBob.getOrNull()?.uid)
        assertEquals("Bob Hasan", foundBob.getOrNull()?.displayName)

        // Self lookup returns null without error
        val selfLookup = repo.lookupUserByHisabId("ALICE111")
        assertTrue(selfLookup.isSuccess)
        assertEquals(null, selfLookup.getOrNull())

        // Blocking Bob hides him from lookup
        api.blocks["uid-alice-1_uid-bob-2"] = JSONObject()
            .put("id", "uid-alice-1_uid-bob-2")
            .put("blocker_uid", "uid-alice-1")
            .put("blocked_uid", "uid-bob-2")
        val blockedLookup = repo.lookupUserByHisabId("BOB22288")
        assertTrue(blockedLookup.isSuccess)
        assertEquals(null, blockedLookup.getOrNull())

        // Schema cache / table error propagates as failure instead of false "not found"
        api.failNextWith = IllegalStateException("PGRST205 Could not find the table 'public.hisab_ids' in the schema cache")
        val errLookup = repo.lookupUserByHisabId("BOB22288")
        assertTrue(errLookup.isFailure)
    }

    @Test
    fun friendRequestSendAcceptRejectDuplicateAndAuthorizationFlowsWorkEndToEnd() = runBlocking {
        val alice = HisabUser("uid-alice-1", "alice@example.com", "Alice Rahman", null)
        val bob = HisabUser("uid-bob-2", "bob@example.com", "Bob Hasan", null)
        val carol = HisabUser("uid-carol-3", "carol@example.com", "Carol Khan", null)
        val api = FakeSocialRemoteApi(currentUser = alice)
        val alicePub = PublicProfileDoc(uid = alice.uid, hisabId = "ALICE111", displayName = "Alice Rahman")
        val bobPub = PublicProfileDoc(uid = bob.uid, hisabId = "BOB22288", displayName = "Bob Hasan")
        val carolPub = PublicProfileDoc(uid = carol.uid, hisabId = "CAROL333", displayName = "Carol Khan")
        api.publicProfiles[alice.uid] = JSONObject()
            .put("uid", alice.uid).put("hisab_id", alicePub.hisabId).put("display_name", alicePub.displayName)
        api.publicProfiles[bob.uid] = JSONObject()
            .put("uid", bob.uid).put("hisab_id", bobPub.hisabId).put("display_name", bobPub.displayName)
        api.publicProfiles[carol.uid] = JSONObject()
            .put("uid", carol.uid).put("hisab_id", carolPub.hisabId).put("display_name", carolPub.displayName)

        val repo = SocialRepository(context = null, remoteApi = api)

        // 1. Self request is rejected
        val selfReq = repo.sendFriendRequest(alicePub, alicePub)
        assertTrue(selfReq.isFailure)
        assertEquals(SocialValidationError.SELF_ACTION.name, selfReq.exceptionOrNull()?.message)

        // 2. Alice sends request to Bob
        val sendToBob = repo.sendFriendRequest(alicePub, bobPub)
        assertTrue(sendToBob.isSuccess)
        assertEquals(1, api.friendRequests.size)

        // 3. Duplicate outgoing request to Bob is blocked
        val dupOutgoing = repo.sendFriendRequest(alicePub, bobPub)
        assertTrue(dupOutgoing.isFailure)
        assertEquals(SocialValidationError.PENDING_OUTGOING.name, dupOutgoing.exceptionOrNull()?.message)

        // 4. Alice cannot accept her own outgoing request (authorization)
        val outgoingReq = repo.loadSocialState().getOrThrow().outgoingFriendRequests.single()
        val selfAccept = repo.respondFriendRequest(outgoingReq, accept = true)
        assertTrue(selfAccept.isFailure)

        // 5. Switch to Bob: Bob sees incoming request and cannot send reverse duplicate
        api.currentUser = bob
        val reverseAttempt = repo.sendFriendRequest(bobPub, alicePub)
        assertTrue(reverseAttempt.isFailure)
        assertEquals(SocialValidationError.PENDING_INCOMING.name, reverseAttempt.exceptionOrNull()?.message)

        // 6. Carol cannot accept Alice->Bob request
        api.currentUser = carol
        val unauthorizedAccept = repo.respondFriendRequest(outgoingReq, accept = true)
        assertTrue(unauthorizedAccept.isFailure)

        // 7. Bob accepts Alice->Bob request -> creates canonical friendship
        api.currentUser = bob
        val acceptRes = repo.respondFriendRequest(outgoingReq, accept = true)
        assertTrue(acceptRes.isSuccess)
        val bobSocial = repo.loadSocialState().getOrThrow()
        assertEquals(1, bobSocial.friends.size)
        assertTrue(bobSocial.incomingFriendRequests.isEmpty())
        assertEquals("uid-alice-1", bobSocial.friends.single().uid1)
        assertEquals("uid-bob-2", bobSocial.friends.single().uid2)

        // 8. Sending request to an existing friend is rejected
        api.currentUser = alice
        val alreadyFriendsReq = repo.sendFriendRequest(alicePub, bobPub)
        assertTrue(alreadyFriendsReq.isFailure)
        assertEquals(SocialValidationError.ALREADY_FRIENDS.name, alreadyFriendsReq.exceptionOrNull()?.message)

        // 9. Alice sends request to Carol, Carol rejects -> REJECTED & no friendship created
        assertTrue(repo.sendFriendRequest(alicePub, carolPub).isSuccess)
        api.currentUser = carol
        val carolIncoming = repo.loadSocialState().getOrThrow().incomingFriendRequests.single()
        assertTrue(repo.respondFriendRequest(carolIncoming, accept = false).isSuccess)
        val carolAfterReject = repo.loadSocialState().getOrThrow()
        assertTrue(carolAfterReject.friends.isEmpty())
        assertTrue(carolAfterReject.incomingFriendRequests.isEmpty())
        assertEquals("REJECTED", api.friendRequests[carolIncoming.id]?.optString("status"))

        // 10. Simulate race condition 23505 conflict on reverse pending request
        api.currentUser = alice
        api.friendRequests["uid-carol-3_uid-alice-1"] = JSONObject()
            .put("id", "uid-carol-3_uid-alice-1")
            .put("from_uid", carol.uid)
            .put("to_uid", alice.uid)
            .put("status", "PENDING")
        // Verify pre-check catches incoming request cleanly
        val incomingCheck = repo.sendFriendRequest(alicePub, carolPub)
        assertTrue(incomingCheck.isFailure)
        assertEquals(SocialValidationError.PENDING_INCOMING.name, incomingCheck.exceptionOrNull()?.message)

        // Also verify DB 23505 conflict fallback translation on insert
        api.friendRequests.remove("uid-carol-3_uid-alice-1")
        api.simulateConflictOnFriendRequestInsert = true
        val conflictRes = repo.sendFriendRequest(alicePub, carolPub)
        assertTrue(conflictRes.isFailure)
        assertEquals(SocialValidationError.PENDING_OUTGOING.name, conflictRes.exceptionOrNull()?.message)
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
