package com.zafa.hisab

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialCustomException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.zafa.hisab.core.ProfilePictureHelper
import com.zafa.hisab.data.local.UserPreferences
import com.zafa.hisab.data.remote.AuthSessionStatus
import com.zafa.hisab.data.remote.AuthSyncTracker
import com.zafa.hisab.data.remote.GoogleSignInNonce
import com.zafa.hisab.data.remote.HisabAuthManager
import com.zafa.hisab.data.remote.HisabUser
import com.zafa.hisab.data.remote.SupabaseClient
import com.zafa.hisab.data.remote.SupabaseException
import com.zafa.hisab.data.remote.SupabaseTimestamp
import com.zafa.hisab.ui.HisabUiState
import com.zafa.hisab.ui.components.HisabAvatar
import com.zafa.hisab.ui.theme.HisabTheme
import com.zafa.hisab.ui.theme.ThemeMode
import org.json.JSONObject
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xxhdpi")
class HisabGoogleAuthAndAvatarTest {

    @get:Rule
    val composeRule = createComposeRule()

    // --- Google Sign-In session deduplication & lifecycle ---

    @Test
    fun authSyncTrackerRunsOncePerUidAndResetsOnSignOut() {
        val tracker = AuthSyncTracker()
        assertFalse(tracker.isSameUser("uid_1"))

        // First sign-in triggers sync
        assertTrue(tracker.markSyncedIfNew("uid_1"))
        assertTrue(tracker.isSameUser("uid_1"))

        // Duplicate AuthStateListener + UI callback for same UID is suppressed
        assertFalse(tracker.markSyncedIfNew("uid_1"))

        // Blank UID never triggers sync
        assertFalse(tracker.markSyncedIfNew(""))

        // Switching to a second account triggers sync once for new UID
        assertFalse(tracker.isSameUser("uid_2"))
        assertTrue(tracker.markSyncedIfNew("uid_2"))
        assertFalse(tracker.markSyncedIfNew("uid_2"))

        // Sign-out clears tracking so next sign-in of same user syncs fresh
        tracker.clear()
        assertNull(tracker.lastSyncedUid)
        assertTrue(tracker.markSyncedIfNew("uid_2"))
    }

    // --- Supabase Auth & Credential Manager error classification ---

    @Test
    fun classifySignInErrorHandlesSupabaseConfigAuthAndNetworkCases() {
        val unconfigured = HisabAuthManager.classifySignInError(
            SupabaseException(0, "missing", "SUPABASE_NOT_CONFIGURED"),
        )
        assertTrue(unconfigured.contains("SUPABASE_URL"))
        assertTrue(unconfigured.contains("SUPABASE_ANON_KEY"))

        val missingWebClient = HisabAuthManager.classifySignInError(
            SupabaseException(0, "missing", "GOOGLE_WEB_CLIENT_ID_MISSING"),
        )
        assertTrue(missingWebClient.contains("GOOGLE_WEB_CLIENT_ID"))

        val expired = HisabAuthManager.classifySignInError(
            SupabaseException(401, "expired", "SESSION_EXPIRED"),
        )
        assertTrue(expired.contains("expired", ignoreCase = true))

        val invalidCreds = HisabAuthManager.classifySignInError(
            SupabaseException(400, "Invalid login credentials", "invalid_credentials"),
        )
        assertTrue(invalidCreds.contains("Invalid email or password", ignoreCase = true))

        val unconfirmed = HisabAuthManager.classifySignInError(
            SupabaseException(400, "Email not confirmed", "email_not_confirmed"),
        )
        assertTrue(unconfirmed.contains("verify your email", ignoreCase = true))

        val alreadyExists = HisabAuthManager.classifySignInError(
            SupabaseException(422, "User already registered", "user_already_exists"),
        )
        assertTrue(alreadyExists.contains("already exists", ignoreCase = true))

        val providerDisabled = HisabAuthManager.classifySignInError(
            SupabaseException(400, "Unsupported provider: provider is not enabled"),
        )
        assertTrue(providerDisabled.contains("not enabled", ignoreCase = true))

        val normalCancel = HisabAuthManager.classifySignInError(
            GetCredentialCancellationException("User dismissed"),
        )
        assertTrue(normalCancel.contains("cancelled", ignoreCase = true))
        assertFalse(normalCancel.contains("SHA-1", ignoreCase = true))

        val configCancel = HisabAuthManager.classifySignInError(
            GetCredentialCancellationException("[28444] Developer console is not set up correctly"),
        )
        assertTrue(configCancel.contains("SHA-1", ignoreCase = true))
        assertTrue(configCancel.contains("com.zafa.hisab"))
        assertTrue(configCancel.contains("28444"))
        assertTrue(configCancel.contains("GOOGLE_WEB_CLIENT_ID"))

        val customConfigErr = HisabAuthManager.classifySignInError(
            GetCredentialCustomException(
                "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL",
                "[28444] Developer console is not set up correctly",
            ),
        )
        assertTrue(customConfigErr.contains("28444"))
        assertTrue(customConfigErr.contains("com.zafa.hisab"))

        val customOtherErr = HisabAuthManager.classifySignInError(
            GetCredentialCustomException("custom.type", "Internal error 16"),
        )
        assertTrue(customOtherErr.contains("custom.type"))
        assertTrue(customOtherErr.contains("Internal error 16"))

        val interrupted = HisabAuthManager.classifySignInError(
            GetCredentialInterruptedException("Interrupted"),
        )
        assertTrue(interrupted.contains("interrupted", ignoreCase = true))

        val unsupported = HisabAuthManager.classifySignInError(
            GetCredentialUnsupportedException("Unsupported"),
        )
        assertTrue(unsupported.contains("Play Services", ignoreCase = true))

        val noCred = HisabAuthManager.classifySignInError(NoCredentialException("None"))
        assertTrue(noCred.contains("No Google account", ignoreCase = true))

        val providerConfigErr = HisabAuthManager.classifySignInError(
            GetCredentialProviderConfigurationException("Provider missing"),
        )
        assertTrue(providerConfigErr.contains("misconfigured", ignoreCase = true))

        val badToken = HisabAuthManager.classifySignInError(
            GoogleIdTokenParsingException(RuntimeException("bad token")),
        )
        assertTrue(badToken.contains("token", ignoreCase = true))

        val network = HisabAuthManager.classifySignInError(IOException("Connection reset"))
        assertTrue(network.contains("Network error", ignoreCase = true))

        val fallbackMsg = HisabAuthManager.classifySignInError(
            IllegalStateException("Unexpected boom"),
        )
        assertEquals("Unexpected boom", fallbackMsg)
    }

    // --- Google Sign-In nonce, Web Client ID validation & auth state transitions ---

    @Test
    fun googleSignInNonceGeneratesUniqueRawAndSha256HexDigest() {
        val raw1 = GoogleSignInNonce.generateRawNonce()
        val raw2 = GoogleSignInNonce.generateRawNonce()
        assertTrue(raw1.length >= 32)
        assertFalse(raw1 == raw2)
        assertFalse(raw1.contains("="))
        assertFalse(raw1.contains("+"))
        assertFalse(raw1.contains("/"))

        val hash1 = GoogleSignInNonce.hashSha256Hex(raw1)
        val hash1Repeat = GoogleSignInNonce.hashSha256Hex(raw1)
        assertEquals(64, hash1.length)
        assertEquals(hash1, hash1Repeat)
        assertTrue(hash1.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun webClientIdAndSupabaseConfigValidationChecksRequiredFormats() {
        assertTrue(HisabAuthManager.isValidGoogleWebClientId("123456-abc.apps.googleusercontent.com"))
        assertTrue(HisabAuthManager.isValidGoogleWebClientId("  \"123456-abc.apps.googleusercontent.com\"  "))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId(""))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId("   "))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId(".apps.googleusercontent.com"))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId("missingdash.apps.googleusercontent.com"))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId("123456-abc withspace.apps.googleusercontent.com"))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId("GOCSPX-secret.apps.googleusercontent.com"))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId("YOUR_CLIENT_ID.apps.googleusercontent.com"))
        assertFalse(HisabAuthManager.isValidGoogleWebClientId("not-a-google-client-id"))

        assertTrue(SupabaseClient.isValidSupabaseUrl("https://example.supabase.co"))
        assertFalse(SupabaseClient.isValidSupabaseUrl("http://insecure.supabase.co"))
        assertFalse(SupabaseClient.isValidSupabaseUrl("https://"))
        assertFalse(SupabaseClient.isValidSupabaseUrl("https://YOUR_PROJECT.supabase.co"))

        assertTrue(SupabaseClient.isValidSupabaseAnonKey("sb_publishable_valid_key"))
        assertFalse(SupabaseClient.isValidSupabaseAnonKey(""))
        assertFalse(SupabaseClient.isValidSupabaseAnonKey("YOUR_ANON_KEY"))

        val ready = HisabAuthManager.inspectConfiguration(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "sb_publishable_valid_key",
            googleWebClientId = "123456-abc.apps.googleusercontent.com",
        )
        assertTrue(ready.isReady)

        val missingWeb = HisabAuthManager.inspectConfiguration(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "sb_publishable_valid_key",
            googleWebClientId = "",
        )
        assertFalse(missingWeb.isReady)
        assertTrue(missingWeb.hasValidSupabaseUrl)
        assertTrue(missingWeb.hasValidSupabaseAnonKey)
        assertFalse(missingWeb.hasValidGoogleWebClientId)
    }

    @Test
    fun explicitGoogleButtonRequestUsesGetSignInWithGoogleOptionWithServerClientIdAndNonce() {
        val rawNonce = GoogleSignInNonce.generateRawNonce()
        val hashedNonce = GoogleSignInNonce.hashSha256Hex(rawNonce)
        val webClientId = "123456-abc.apps.googleusercontent.com"

        val request = HisabAuthManager.buildGoogleButtonCredentialRequest(
            webClientId = webClientId,
            hashedNonce = hashedNonce,
        )

        assertEquals(1, request.credentialOptions.size)
        val option = request.credentialOptions.single()
        assertTrue(option is GetSignInWithGoogleOption)
        val googleOption = option as GetSignInWithGoogleOption
        assertEquals(webClientId, googleOption.serverClientId)
        assertEquals(hashedNonce, googleOption.nonce)
    }

    @Test
    fun authStateTransitionsTrackLoginProfileAndLogoutCleanly() {
        try {
            val testUser = HisabUser(
                uid = "supabase-uid-1",
                email = "user@example.com",
                displayName = "Test User",
                photoUrl = "https://lh3.googleusercontent.com/a/test=s96-c",
                isEmailVerified = true,
            )
            HisabAuthManager.recordPhoto(testUser.photoUrl, testUser.uid)
            SupabaseClient.setAuthenticatedUserForState(testUser)

            assertEquals(AuthSessionStatus.AUTHENTICATED, HisabAuthManager.sessionStatus.value)
            assertEquals("supabase-uid-1", HisabAuthManager.currentUser?.uid)
            assertEquals(
                "https://lh3.googleusercontent.com/a/test=s256-c",
                HisabAuthManager.lastCredentialPhotoUrlFor("supabase-uid-1"),
            )
            assertNull(HisabAuthManager.lastCredentialPhotoUrlFor("other-uid"))

            // Simulate logout cleanup
            HisabAuthManager.clearPhoto()
            SupabaseClient.setAuthenticatedUserForState(null)

            assertEquals(AuthSessionStatus.NOT_AUTHENTICATED, HisabAuthManager.sessionStatus.value)
            assertNull(HisabAuthManager.currentUser)
            assertNull(HisabAuthManager.lastCredentialPhotoUrlFor("supabase-uid-1"))
        } finally {
            HisabAuthManager.clearPhoto()
            SupabaseClient.setAuthenticatedUserForState(null)
        }
    }

    @Test
    fun supabaseTimestampAndJsonHelpersParseValidPayloads() {
        val parsedMs = SupabaseTimestamp.parseIsoMillis("2027-01-01T00:00:00.123456+00:00")
        assertTrue(parsedMs > 0L)
        assertEquals(0L, SupabaseTimestamp.parseIsoMillis(null))
        assertEquals(0L, SupabaseTimestamp.parseIsoMillis("invalid"))

        val user = SupabaseClient.parseUserJson(
            JSONObject()
                .put("id", "uuid-123")
                .put("email", "zafa@example.com")
                .put("email_confirmed_at", "2027-01-01T00:00:00Z")
                .put(
                    "user_metadata",
                    JSONObject()
                        .put("full_name", "ZaFa User")
                        .put("avatar_url", "https://lh3.googleusercontent.com/a/u=s96-c"),
                ),
        )
        assertEquals("uuid-123", user.uid)
        assertEquals("zafa@example.com", user.email)
        assertEquals("ZaFa User", user.displayName)
        assertEquals("https://lh3.googleusercontent.com/a/u=s96-c", user.photoUrl)
        assertTrue(user.isEmailVerified)

        val err = SupabaseClient.parseErrorMessage(
            401,
            JSONObject().put("msg", "JWT expired").put("error_code", "bad_jwt").toString(),
        )
        assertEquals(401, err.statusCode)
        assertEquals("JWT expired", err.message)
        assertEquals("bad_jwt", err.errorCode)
    }

    // --- Session persistence safety for Google photo URL ---

    @Test
    fun signedOutStateNeverExposesCachedGooglePhotoUrl() {
        val state = HisabUiState(
            currentUser = null,
            prefs = UserPreferences(
                googlePhotoUrl = "https://lh3.googleusercontent.com/a/cached=s96-c",
            ),
        )
        assertNull(state.effectiveGooglePhotoUrl)
    }

    // --- Google Profile Picture URL normalization & priority ---

    @Test
    fun normalizeGooglePhotoUrlUpgradesSmallThumbnailsAndValidatesHttps() {
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocIxyz=s256-c",
            ProfilePictureHelper.normalizeGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocIxyz=s96-c"),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocIxyz=s256-c",
            ProfilePictureHelper.normalizeGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocIxyz=s128"),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocIxyz=s400-c",
            ProfilePictureHelper.normalizeGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocIxyz=s400-c"),
        )
        assertEquals(
            "https://example.com/avatar.png",
            ProfilePictureHelper.normalizeGooglePhotoUrl("  https://example.com/avatar.png  "),
        )

        // Google-hosted HTTP URLs upgrade safely to HTTPS
        assertEquals(
            "https://lh3.googleusercontent.com/a/insecure=s256-c",
            ProfilePictureHelper.normalizeGooglePhotoUrl("http://lh3.googleusercontent.com/a/insecure=s96-c"),
        )
        // Extended Google crop suffixes normalize properly
        assertEquals(
            "https://lh3.googleusercontent.com/a/ACg8ocIxyz=s256-c",
            ProfilePictureHelper.normalizeGooglePhotoUrl("https://lh3.googleusercontent.com/a/ACg8ocIxyz=s96-c-mo"),
        )
        // Invalid / non-Google insecure / blank URLs rejected cleanly
        assertNull(ProfilePictureHelper.normalizeGooglePhotoUrl(null))
        assertNull(ProfilePictureHelper.normalizeGooglePhotoUrl(""))
        assertNull(ProfilePictureHelper.normalizeGooglePhotoUrl("   "))
        assertNull(ProfilePictureHelper.normalizeGooglePhotoUrl("http://example.com/a/insecure.png"))
        assertNull(ProfilePictureHelper.normalizeGooglePhotoUrl("not a url"))
        assertNull(ProfilePictureHelper.normalizeGooglePhotoUrl("content://media/external/images/1"))
    }

    @Test
    fun resolveGooglePhotoUrlAppliesStrictPriorityOrder() {
        val cred = "https://lh3.googleusercontent.com/a/cred=s96-c"
        val fb = "https://lh3.googleusercontent.com/a/fb=s96-c"
        val provider = "https://lh3.googleusercontent.com/a/prov=s96-c"
        val cached = "https://lh3.googleusercontent.com/a/cache=s96-c"

        // 1. Fresh Credential Manager photo wins
        assertEquals(
            "https://lh3.googleusercontent.com/a/cred=s256-c",
            ProfilePictureHelper.resolveGooglePhotoUrl(cred, fb, provider, cached),
        )
        // 2. Falls back to HisabUser.photoUrl when callback photo missing/invalid
        assertEquals(
            "https://lh3.googleusercontent.com/a/fb=s256-c",
            ProfilePictureHelper.resolveGooglePhotoUrl("http://bad", fb, provider, cached),
        )
        // 3. Falls back to Google providerData photo
        assertEquals(
            "https://lh3.googleusercontent.com/a/prov=s256-c",
            ProfilePictureHelper.resolveGooglePhotoUrl(null, "", provider, cached),
        )
        // 4. Falls back to persisted DataStore URL after restart
        assertEquals(
            "https://lh3.googleusercontent.com/a/cache=s256-c",
            ProfilePictureHelper.resolveGooglePhotoUrl(null, null, null, cached),
        )
        // 5. Returns null when no valid URL exists
        assertNull(ProfilePictureHelper.resolveGooglePhotoUrl(null, "", "bad", "http://insecure"))
    }

    // --- HisabAvatar Compose rendering & fallback ---

    @Test
    fun avatarRendersInitialsWhenGooglePhotoMissingOrInvalid() {
        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.LIGHT) {
                HisabAvatar(
                    displayName = "Zakia Hasan",
                    customPhotoDataUri = null,
                    googlePhotoUrl = "http://invalid-insecure-url.example/pic.jpg",
                )
            }
        }

        composeRule.onNodeWithTag("avatar_initials", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("ZH", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_google_image", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("avatar_custom_image", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun avatarRequestsGoogleImageWhenValidHttpsUrlAvailable() {
        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.LIGHT) {
                HisabAvatar(
                    displayName = "Zakia Hasan",
                    customPhotoDataUri = null,
                    googlePhotoUrl = "https://lh3.googleusercontent.com/a/valid_user=s96-c",
                )
            }
        }

        // Initials remain underneath while remote image loads; AsyncImage node is mounted
        composeRule.onNodeWithTag("avatar_initials", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("avatar_google_image", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("avatar_custom_image", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun avatarPrioritizesCustomLocalPhotoOverGooglePhoto() {
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.parseColor("#10B981"))
        }
        val dataUri = ProfilePictureHelper.compressBitmapToDataUri(bmp)
        bmp.recycle()
        assertNotNull(dataUri)

        composeRule.setContent {
            HisabTheme(themeMode = ThemeMode.LIGHT) {
                HisabAvatar(
                    displayName = "Zakia Hasan",
                    customPhotoDataUri = dataUri,
                    googlePhotoUrl = "https://lh3.googleusercontent.com/a/valid_user=s96-c",
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("avatar_custom_image"),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("avatar_custom_image", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("avatar_google_image", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun compressUriToDataUriDecodesRealFileAndContentUriWithinSizeLimit() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val sourceBmp = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.parseColor("#0F766E"))
        }
        val tempFile = java.io.File(ctx.cacheDir, "picker_sample.jpg")
        java.io.FileOutputStream(tempFile).use { out ->
            assertTrue(sourceBmp.compress(Bitmap.CompressFormat.JPEG, 92, out))
        }
        sourceBmp.recycle()

        try {
            val fileRes = ProfilePictureHelper.compressUriToDataUri(ctx, android.net.Uri.fromFile(tempFile))
            assertTrue("Expected file URI compression to succeed, got: ${fileRes.exceptionOrNull()}", fileRes.isSuccess)
            val fileDataUri = fileRes.getOrThrow()
            assertTrue(fileDataUri.startsWith("data:image/jpeg;base64,"))
            val fileBytes = ProfilePictureHelper.estimatedByteSize(fileDataUri)
            assertTrue("Expected $fileBytes within 1..${ProfilePictureHelper.MAX_AVATAR_BYTES}", fileBytes in 1..ProfilePictureHelper.MAX_AVATAR_BYTES)
            val decoded = ProfilePictureHelper.decodeDataUriBitmap(fileDataUri)
            assertNotNull(decoded)
            assertEquals(decoded!!.width, decoded.height)

            // Also verify content:// URI served through ContentResolver ParcelFileDescriptor
            val authority = "com.zafa.hisab.testpicker"
            val testProvider = object : android.content.ContentProvider() {
                override fun onCreate() = true
                override fun query(
                    uri: android.net.Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): android.database.Cursor? = null
                override fun getType(uri: android.net.Uri) = "image/jpeg"
                override fun insert(uri: android.net.Uri, values: android.content.ContentValues?) = null
                override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?) = 0
                override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
                override fun openFile(uri: android.net.Uri, mode: String): android.os.ParcelFileDescriptor =
                    android.os.ParcelFileDescriptor.open(tempFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val providerInfo = android.content.pm.ProviderInfo().apply { this.authority = authority }
            testProvider.attachInfo(ctx, providerInfo)
            org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, testProvider)
            val contentUri = android.net.Uri.parse("content://$authority/media/42")
            val contentRes = ProfilePictureHelper.compressUriToDataUri(ctx, contentUri)
            assertTrue("Expected content:// URI compression to succeed, got: ${contentRes.exceptionOrNull()}", contentRes.isSuccess)
            val contentBytes = ProfilePictureHelper.estimatedByteSize(contentRes.getOrThrow())
            assertTrue(contentBytes in 1..ProfilePictureHelper.MAX_AVATAR_BYTES)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun compressUriToDataUriFailsCleanlyForMissingUri() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val missingUri = android.net.Uri.fromFile(java.io.File(ctx.cacheDir, "does_not_exist_12345.jpg"))
        val res = ProfilePictureHelper.compressUriToDataUri(ctx, missingUri)
        assertTrue(res.isFailure)
    }

    @Test
    fun persistReceiptImageCopiesFileIntoAppPrivateStorage() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val tempFile = java.io.File(ctx.cacheDir, "receipt_sample.jpg")
        tempFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4))
        var copiedFile: java.io.File? = null
        try {
            val res = ProfilePictureHelper.persistReceiptImage(ctx, android.net.Uri.fromFile(tempFile))
            assertTrue("Expected receipt copy to succeed, got: ${res.exceptionOrNull()}", res.isSuccess)
            val persistedUri = android.net.Uri.parse(res.getOrThrow())
            assertEquals("file", persistedUri.scheme)
            copiedFile = java.io.File(persistedUri.path!!)
            assertTrue(copiedFile.exists())
            assertTrue(copiedFile.parentFile?.name == "receipts")
            assertEquals(8L, copiedFile.length())
        } finally {
            tempFile.delete()
            copiedFile?.delete()
        }
    }

    @Test
    fun budgetAiParseAdviceJsonStripsCodeFencesAndRejectsCorruptPayload() {
        val fenced = """
            ```json
            {"headline":"On track","patternSummary":"Steady","exceedRiskSummary":"Low","dailyAllowanceNote":"Ok","categoryRecommendations":["Cut tea"],"highSpendAlerts":[],"confidenceExplanation":"Good"}
            ```
        """.trimIndent()
        val parsed = com.zafa.hisab.data.remote.BudgetAiAssistant.parseAdviceJson(
            jsonString = fenced,
            fallbackRisk = com.zafa.hisab.core.ExceedRiskLevel.LOW,
            modelUsed = "gemini-4-hydrogen",
        )
        assertEquals("On track", parsed.headline)
        assertEquals(listOf("Cut tea"), parsed.categoryRecommendations)

        val bad = runCatching {
            com.zafa.hisab.data.remote.BudgetAiAssistant.parseAdviceJson(
                jsonString = "not json at all",
                fallbackRisk = com.zafa.hisab.core.ExceedRiskLevel.LOW,
                modelUsed = "gemini-4-hydrogen",
            )
        }
        assertTrue(bad.isFailure)
        assertTrue(bad.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun encryptedSessionStoreHandlesCodeVerifierCacheAndClientInitWithoutDefaultSettings() = kotlinx.coroutines.runBlocking {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = com.zafa.hisab.data.remote.EncryptedSessionStore(ctx)
        assertNull(store.loadCodeVerifier())
        store.saveCodeVerifier("pkce_verifier_123")
        assertEquals("pkce_verifier_123", store.loadCodeVerifier())
        store.deleteCodeVerifier()
        assertNull(store.loadCodeVerifier())

        // Must never throw IllegalStateException from multiplatform-settings SettingsInitializer
        SupabaseClient.init(ctx)
    }
}
