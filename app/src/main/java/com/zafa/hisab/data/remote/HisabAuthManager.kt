package com.zafa.hisab.data.remote

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.util.Base64
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialCustomException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.zafa.hisab.core.ProfilePictureHelper
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.exceptions.HttpRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "HisabAuth"

/**
 * Pure JVM helper ensuring side-effect sync batches (Hisab ID claim, social refresh, reminder sync)
 * execute at most once per active signed-in session UID, preventing duplicate triggers from
 * overlapping auth state emissions and UI callbacks.
 */
class AuthSyncTracker {
    @Volatile
    var lastSyncedUid: String? = null
        private set

    fun isSameUser(uid: String?): Boolean = uid != null && uid == lastSyncedUid

    fun markSyncedIfNew(uid: String): Boolean {
        if (uid.isBlank() || uid == lastSyncedUid) return false
        lastSyncedUid = uid
        return true
    }

    fun clear() {
        lastSyncedUid = null
    }
}

/**
 * Pure JVM nonce utilities for Google Credential Manager + Supabase ID-token sign-in.
 * Google receives the SHA-256 hex digest; Supabase receives the original unhashed [rawNonce].
 */
object GoogleSignInNonce {
    fun generateRawNonce(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun hashSha256Hex(rawNonce: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawNonce.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append("%02x".format(b))
            }
        }
    }
}

sealed interface GoogleSignInOutcome {
    data class Success(val user: HisabUser) : GoogleSignInOutcome
    data class Cancelled(val message: String) : GoogleSignInOutcome
    data class Failure(val message: String) : GoogleSignInOutcome
}

object HisabAuthManager {
    val authState: StateFlow<HisabUser?> get() = SupabaseClient.authState
    val sessionStatus: StateFlow<AuthSessionStatus> get() = SupabaseClient.sessionStatus
    val currentUser: HisabUser? get() = SupabaseClient.currentUser

    private val signInInFlight = AtomicBoolean(false)

    @Volatile
    var lastCredentialPhotoUrl: String? = null
        private set

    @Volatile
    private var lastCredentialPhotoUid: String? = null

    fun init(context: Context) {
        SupabaseClient.init(context)
    }

    data class GoogleSignInConfigStatus(
        val hasValidSupabaseUrl: Boolean,
        val hasValidSupabaseAnonKey: Boolean,
        val hasValidGoogleWebClientId: Boolean,
    ) {
        val isReady: Boolean
            get() = hasValidSupabaseUrl && hasValidSupabaseAnonKey && hasValidGoogleWebClientId
    }

    fun inspectConfiguration(
        supabaseUrl: String = SupabaseClient.baseUrl,
        supabaseAnonKey: String = SupabaseClient.anonKey,
        googleWebClientId: String = SupabaseClient.googleWebClientId,
    ): GoogleSignInConfigStatus = GoogleSignInConfigStatus(
        hasValidSupabaseUrl = SupabaseClient.isValidSupabaseUrl(supabaseUrl),
        hasValidSupabaseAnonKey = SupabaseClient.isValidSupabaseAnonKey(supabaseAnonKey),
        hasValidGoogleWebClientId = isValidGoogleWebClientId(googleWebClientId),
    )

    fun isValidGoogleWebClientId(clientId: String): Boolean {
        val trimmed = clientId.trim().removeSurrounding("\"").removeSurrounding("'")
        if (trimmed.isBlank()) return false
        if (!trimmed.endsWith(".apps.googleusercontent.com")) return false
        val prefix = trimmed.removeSuffix(".apps.googleusercontent.com")
        if (prefix.isBlank() || !prefix.contains('-')) return false
        if (trimmed.any { it.isWhitespace() }) return false
        if (trimmed.startsWith("GOCSPX-", ignoreCase = true)) return false
        if (trimmed.contains("YOUR_", ignoreCase = true)) return false
        return true
    }

    internal fun buildGoogleButtonCredentialRequest(
        webClientId: String,
        hashedNonce: String,
    ): GetCredentialRequest {
        val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId = webClientId)
            .setNonce(hashedNonce)
            .build()
        return GetCredentialRequest.Builder()
            .addCredentialOption(signInWithGoogleOption)
            .build()
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext?.findActivity()
        else -> null
    }

    fun lastCredentialPhotoUrlFor(uid: String?): String? {
        val url = lastCredentialPhotoUrl ?: return null
        val ownerUid = lastCredentialPhotoUid
        if (ownerUid == null || uid == null || ownerUid == uid) return url
        return null
    }

    internal fun recordPhoto(url: String?, uid: String?) {
        lastCredentialPhotoUrl = ProfilePictureHelper.normalizeGooglePhotoUrl(url)
        lastCredentialPhotoUid = if (lastCredentialPhotoUrl != null) uid else null
    }

    internal fun clearPhoto() {
        lastCredentialPhotoUrl = null
        lastCredentialPhotoUid = null
    }

    internal fun isPlayServicesConfigCancellation(message: String): Boolean {
        val lower = message.lowercase()
        return "28444" in lower ||
            "12500" in lower ||
            "developer_error" in lower ||
            "developer console" in lower ||
            "not whitelisted" in lower ||
            "signature mismatch" in lower ||
            "certificate hash" in lower ||
            "misconfigured" in lower ||
            "reauth failed" in lower
    }

    private fun sanitizeDiagnosticDetail(raw: String): String = raw
        .replace('\n', ' ')
        .replace('\r', ' ')
        .replace('\t', ' ')
        .trim()
        .take(140)

    private fun formatConfigMismatchMessage(rawDetail: String): String {
        val cleanDetail = sanitizeDiagnosticDetail(rawDetail)
        val detailSuffix = if (cleanDetail.isNotBlank()) " ($cleanDetail)" else ""
        return "Google Sign-In configuration mismatch$detailSuffix. Verify your Android OAuth client package name (com.zafa.hisab), this APK's SHA-1 fingerprint, and that GOOGLE_WEB_CLIENT_ID is your Web OAuth Client ID."
    }

    fun classifySignInError(error: Throwable): String {
        val msg = error.message.orEmpty()
        val lower = msg.lowercase()
        return when {
            error is SupabaseException && error.errorCode == "SUPABASE_NOT_CONFIGURED" ->
                "Supabase is not configured yet. Add SUPABASE_URL and SUPABASE_ANON_KEY to your build secrets."
            error is SupabaseException && error.errorCode == "GOOGLE_WEB_CLIENT_ID_MISSING" ->
                "Google Sign-In is missing GOOGLE_WEB_CLIENT_ID (your Web OAuth Client ID ending in .apps.googleusercontent.com)."
            error is SupabaseException && error.errorCode == "SESSION_EXPIRED" ->
                "Your session expired. Please sign in again."
            error is GetCredentialCancellationException -> {
                if (isPlayServicesConfigCancellation(msg)) {
                    formatConfigMismatchMessage(msg)
                } else {
                    "Google Sign-In was cancelled."
                }
            }
            error is NoCredentialException ->
                "No Google account is available on this device. Add a Google account in device Settings and try again."
            error is GetCredentialInterruptedException ->
                "Google Sign-In was interrupted. Please try again."
            error is GetCredentialUnsupportedException ->
                "Google Sign-In via Credential Manager is unavailable on this device. Update Google Play Services and try again."
            error is GetCredentialProviderConfigurationException ->
                "Google Sign-In provider is unavailable or misconfigured on this device. Check Google Play Services and Android OAuth client setup."
            error is GetCredentialCustomException -> {
                if (isPlayServicesConfigCancellation(msg)) {
                    formatConfigMismatchMessage(msg)
                } else {
                    val detail = sanitizeDiagnosticDetail(msg)
                    if (detail.isNotBlank()) {
                        "Google Sign-In failed (${error.type}): $detail"
                    } else {
                        "Google Sign-In failed (${error.type}). Please try again."
                    }
                }
            }
            error is GoogleIdTokenParsingException ->
                "Could not read the Google ID token. Please try again."
            error is AuthRestException -> {
                when {
                    lower.contains("invalid login credentials") || lower.contains("invalid_grant") ->
                        "Invalid email or password. Please check your details and try again."
                    lower.contains("email not confirmed") ->
                        "Please verify your email address from the inbox link before signing in."
                    lower.contains("user already registered") || lower.contains("already exists") ->
                        "An account with this email already exists. Try signing in instead."
                    lower.contains("password should be at least") ->
                        "Password is too short. Use at least 6 characters."
                    lower.contains("provider is not enabled") || lower.contains("unsupported provider") ->
                        "Google Sign-In is not enabled in Supabase Authentication settings."
                    lower.contains("nonce") ->
                        "Security nonce check failed during Google Sign-In. Please retry."
                    msg.isNotBlank() -> msg
                    else -> "Authentication failed. Please try again."
                }
            }
            lower.contains("invalid login credentials") || lower.contains("invalid_grant") ->
                "Invalid email or password. Please check your details and try again."
            lower.contains("email not confirmed") ->
                "Please verify your email address from the inbox link before signing in."
            lower.contains("user already registered") || lower.contains("already exists") ->
                "An account with this email already exists. Try signing in instead."
            lower.contains("password should be at least") ->
                "Password is too short. Use at least 6 characters."
            lower.contains("access_denied") || lower.contains("cancelled") ->
                "Google Sign-In was cancelled."
            lower.contains("provider is not enabled") || lower.contains("unsupported provider") ->
                "Google Sign-In is not enabled in Supabase Authentication settings."
            error is HttpRequestException || (error is IOException && error !is SupabaseException) ->
                "Network error while signing in. Check your internet connection and try again."
            isPlayServicesConfigCancellation(msg) ->
                formatConfigMismatchMessage(msg)
            msg.isNotBlank() -> msg
            else -> "Sign-in failed. Please try again."
        }
    }

    /**
     * Native Google Sign-In using Google's official explicit button flow
     * (`GetSignInWithGoogleOption` via Credential Manager) -> Google ID Token -> Supabase Auth SDK
     * `signInWith(IDToken)`.
     *
     * Uses ONLY the Google OAuth Web Application Client ID ([SupabaseClient.googleWebClientId]) as
     * `serverClientId`, passes a SHA-256 hashed nonce to Google, and sends the original raw nonce
     * to Supabase Auth for replay protection.
     */
    suspend fun signInWithGoogle(
        context: Context,
        credentialManager: CredentialManager = CredentialManager.create(context),
    ): GoogleSignInOutcome {
        if (!signInInFlight.compareAndSet(false, true)) {
            return GoogleSignInOutcome.Cancelled("Sign-in is already in progress.")
        }
        try {
            SupabaseClient.init(context)
            val config = inspectConfiguration()
            if (!config.hasValidSupabaseUrl || !config.hasValidSupabaseAnonKey) {
                return GoogleSignInOutcome.Failure(
                    classifySignInError(SupabaseException(0, "", "SUPABASE_NOT_CONFIGURED")),
                )
            }
            val webClientId = SupabaseClient.googleWebClientId
            if (!config.hasValidGoogleWebClientId) {
                return GoogleSignInOutcome.Failure(
                    classifySignInError(SupabaseException(0, "", "GOOGLE_WEB_CLIENT_ID_MISSING")),
                )
            }

            val rawNonce = GoogleSignInNonce.generateRawNonce()
            val hashedNonce = GoogleSignInNonce.hashSha256Hex(rawNonce)
            val request = buildGoogleButtonCredentialRequest(
                webClientId = webClientId,
                hashedNonce = hashedNonce,
            )
            // Use MutableContextWrapper over the foreground Activity to prevent Activity leaks
            // across configuration changes, per Android Credential Manager guidance.
            val uiContext = MutableContextWrapper(context.findActivity() ?: context)
            val credentialResponse = credentialManager.getCredential(
                request = request,
                context = uiContext,
            )

            val credential = credentialResponse.credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return GoogleSignInOutcome.Failure("Google did not return a valid ID token credential.")
            }

            val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
            val googleIdToken = googleCredential.idToken
            if (googleIdToken.isBlank()) {
                return GoogleSignInOutcome.Failure("Google returned an empty ID token.")
            }
            val googlePhotoUrl = googleCredential.profilePictureUri?.toString()

            val user = withContext(Dispatchers.IO) {
                val sdk = SupabaseClient.requireSdk()
                sdk.auth.signInWith(IDToken) {
                    idToken = googleIdToken
                    provider = Google
                    nonce = rawNonce
                }
                val session = sdk.auth.currentSessionOrNull()
                    ?: throw SupabaseException(401, "Supabase did not return a valid session.")
                val userInfo = session.user ?: sdk.auth.currentUserOrNull()
                    ?: throw SupabaseException(401, "Supabase did not return a user profile.")
                val mapped = SupabaseClient.mapUserInfo(userInfo).let { base ->
                    if (base.photoUrl.isNullOrBlank() && !googlePhotoUrl.isNullOrBlank()) {
                        base.copy(photoUrl = googlePhotoUrl)
                    } else {
                        base
                    }
                }
                recordPhoto(googlePhotoUrl ?: mapped.photoUrl, mapped.uid)
                SupabaseClient.setAuthenticatedUserForState(mapped)
                mapped
            }
            return GoogleSignInOutcome.Success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            return if (isPlayServicesConfigCancellation(e.message.orEmpty())) {
                Log.w(TAG, "Google Sign-In config cancellation: ${e.message}")
                GoogleSignInOutcome.Failure(classifySignInError(e))
            } else {
                GoogleSignInOutcome.Cancelled(classifySignInError(e))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Google Sign-In failed (${e.javaClass.simpleName}): ${e.message}")
            return GoogleSignInOutcome.Failure(classifySignInError(e))
        } finally {
            signInInFlight.set(false)
        }
    }

    suspend fun signInWithEmail(
        context: Context,
        email: String,
        password: String,
    ): Result<HisabUser> = withContext(Dispatchers.IO) {
        runCatching {
            SupabaseClient.init(context)
            val sdk = SupabaseClient.requireSdk()
            val cleanEmail = email.trim()
            require(cleanEmail.contains("@")) { "Enter a valid email address." }
            require(password.length >= 6) { "Password must be at least 6 characters." }
            sdk.auth.signInWith(Email) {
                this.email = cleanEmail
                this.password = password
            }
            val userInfo = sdk.auth.currentUserOrNull()
                ?: throw IllegalStateException("Sign-in did not return a user session.")
            val mapped = SupabaseClient.mapUserInfo(userInfo)
            recordPhoto(mapped.photoUrl, mapped.uid)
            SupabaseClient.setAuthenticatedUserForState(mapped)
            mapped
        }
    }

    sealed interface SignUpOutcome {
        data class SignedIn(val user: HisabUser) : SignUpOutcome
        data class ConfirmationRequired(val email: String) : SignUpOutcome
    }

    suspend fun signUpWithEmail(
        context: Context,
        email: String,
        password: String,
        displayName: String = "",
    ): Result<SignUpOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            SupabaseClient.init(context)
            val sdk = SupabaseClient.requireSdk()
            val cleanEmail = email.trim()
            require(cleanEmail.contains("@")) { "Enter a valid email address." }
            require(password.length >= 6) { "Password must be at least 6 characters." }
            sdk.auth.signUpWith(Email) {
                this.email = cleanEmail
                this.password = password
                if (displayName.isNotBlank()) {
                    this.data = buildJsonObject {
                        put("full_name", displayName.trim().take(80))
                    }
                }
            }
            val session = sdk.auth.currentSessionOrNull()
            val userInfo = session?.user
            if (session != null && userInfo != null) {
                val mapped = SupabaseClient.mapUserInfo(userInfo)
                recordPhoto(mapped.photoUrl, mapped.uid)
                SupabaseClient.setAuthenticatedUserForState(mapped)
                SignUpOutcome.SignedIn(mapped)
            } else {
                SignUpOutcome.ConfirmationRequired(cleanEmail)
            }
        }
    }

    /**
     * Refreshes an already-restored Supabase user profile on cold start.
     * Offline or transient errors keep the encrypted session intact.
     */
    fun refreshSignedInUserProfile(
        scope: CoroutineScope,
        onRefreshed: (HisabUser, String?) -> Unit,
    ) {
        val sdk = SupabaseClient.supabaseSdk ?: return
        if (sdk.auth.currentSessionOrNull() == null) return
        scope.launch {
            try {
                val refreshedInfo = sdk.auth.retrieveUserForCurrentSession(updateSession = true)
                val refreshed = SupabaseClient.mapUserInfo(refreshedInfo)
                SupabaseClient.setAuthenticatedUserForState(refreshed)
                val photoUrl = ProfilePictureHelper.extractGooglePhotoUrl(
                    user = refreshed,
                    credentialPhotoUrl = lastCredentialPhotoUrlFor(refreshed.uid),
                )
                onRefreshed(refreshed, photoUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Profile refresh skipped (offline or transient): ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Signs out from Supabase Auth, clears encrypted session storage, and clears Google Credential
     * Manager state so account switching works reliably on the next login.
     */
    suspend fun signOut(context: Context? = null) {
        withContext(NonCancellable) {
            clearPhoto()
            val sdk = SupabaseClient.supabaseSdk
            if (sdk != null) {
                runCatching {
                    sdk.auth.signOut()
                }.onFailure { e ->
                    Log.w(TAG, "Remote sign-out skipped (offline or transient): ${e.javaClass.simpleName}")
                    runCatching { sdk.auth.clearSession() }
                }
            }
            SupabaseClient.setAuthenticatedUserForState(null)
            if (context != null) {
                runCatching {
                    CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
                }.onFailure { e ->
                    Log.w(TAG, "Credential Manager clear state skipped: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}
