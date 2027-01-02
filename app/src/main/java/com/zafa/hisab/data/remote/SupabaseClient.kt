package com.zafa.hisab.data.remote

import android.content.Context
import android.util.Base64
import android.util.Log
import com.zafa.hisab.BuildConfig
import io.github.jan.supabase.SupabaseClient as SupabaseSdkClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.createSupabaseClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

private const val TAG = "SupabaseClient"

data class HisabUser(
    val uid: String,
    val email: String? = null,
    val displayName: String? = null,
    val photoUrl: String? = null,
    val isEmailVerified: Boolean = false,
)

enum class AuthSessionStatus {
    INITIALIZING,
    AUTHENTICATED,
    NOT_AUTHENTICATED,
    REFRESH_ERROR,
}

class SupabaseException(
    val statusCode: Int,
    override val message: String,
    val errorCode: String? = null,
) : IOException(message)

object SupabaseTimestamp {
    private val ISO_PREFIX_REGEX = Regex("^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})")

    fun parseIsoMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val prefix = ISO_PREFIX_REGEX.find(raw.trim())?.groupValues?.get(1) ?: return 0L
        return runCatching {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            fmt.parse(prefix)?.time ?: 0L
        }.getOrDefault(0L)
    }
}

/**
 * Single Supabase client authority for the entire Hisab app.
 *
 * - Owns the single official Supabase Kotlin SDK client (`supabaseSdk`) with [Auth] installed
 *   and hardware-backed [EncryptedSessionStore] session persistence.
 * - Exposes [authState] and [sessionStatus] derived directly from `supabaseSdk.auth.sessionStatus`.
 * - Reuses the live Supabase Auth SDK access token & refresh flow for all PostgREST, Storage,
 *   and Edge Function calls so there is zero duplicate token storage or auth state drift.
 */
object SupabaseClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var initialized = false

    @Volatile
    private var sdk: SupabaseSdkClient? = null

    @Volatile
    private var sessionObserverJob: Job? = null

    private val refreshMutex = Mutex()

    private val _authState = MutableStateFlow<HisabUser?>(null)
    val authState: StateFlow<HisabUser?> = _authState.asStateFlow()

    private val _sessionStatus = MutableStateFlow(AuthSessionStatus.NOT_AUTHENTICATED)
    val sessionStatus: StateFlow<AuthSessionStatus> = _sessionStatus.asStateFlow()

    fun isValidSupabaseUrl(url: String): Boolean {
        val cleaned = url.trim().removeSurrounding("\"").removeSurrounding("'").trimEnd('/')
        return cleaned.startsWith("https://") &&
            cleaned.length > "https://".length &&
            !cleaned.any { it.isWhitespace() } &&
            !cleaned.contains("YOUR_", ignoreCase = true)
    }

    fun isValidSupabaseAnonKey(key: String): Boolean {
        val cleaned = key.trim().removeSurrounding("\"").removeSurrounding("'")
        return cleaned.isNotBlank() &&
            !cleaned.any { it.isWhitespace() } &&
            !cleaned.contains("YOUR_", ignoreCase = true)
    }

    val baseUrl: String
        get() = BuildConfig.SUPABASE_URL.trim().removeSurrounding("\"").removeSurrounding("'").trimEnd('/')

    val anonKey: String
        get() = BuildConfig.SUPABASE_ANON_KEY.trim().removeSurrounding("\"").removeSurrounding("'")

    val googleWebClientId: String
        get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim().removeSurrounding("\"").removeSurrounding("'")

    val isConfigured: Boolean
        get() = isValidSupabaseUrl(baseUrl) && isValidSupabaseAnonKey(anonKey)

    val supabaseSdk: SupabaseSdkClient?
        get() = sdk

    val currentUser: HisabUser?
        get() = _authState.value

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext ?: context
        initialized = true
        if (!isConfigured) {
            _sessionStatus.value = AuthSessionStatus.NOT_AUTHENTICATED
            _authState.value = null
            return
        }
        val sessionStore = EncryptedSessionStore(appCtx)
        val client = createSupabaseClient(
            supabaseUrl = baseUrl,
            supabaseKey = anonKey,
        ) {
            httpEngine = OkHttp.create()
            install(Auth) {
                sessionManager = sessionStore
                codeVerifierCache = sessionStore
                autoLoadFromStorage = true
                autoSaveToStorage = true
                alwaysAutoRefresh = true
            }
        }
        sdk = client
        _sessionStatus.value = AuthSessionStatus.INITIALIZING
        sessionObserverJob?.cancel()
        sessionObserverJob = scope.launch {
            client.auth.sessionStatus.collect { status ->
                when (status) {
                    is SessionStatus.Initializing -> {
                        _sessionStatus.value = AuthSessionStatus.INITIALIZING
                    }
                    is SessionStatus.Authenticated -> {
                        val mapped = status.session.user?.let(::mapUserInfo)
                        _authState.value = mapped
                        _sessionStatus.value = if (mapped != null) {
                            AuthSessionStatus.AUTHENTICATED
                        } else {
                            AuthSessionStatus.NOT_AUTHENTICATED
                        }
                    }
                    is SessionStatus.NotAuthenticated -> {
                        _authState.value = null
                        _sessionStatus.value = AuthSessionStatus.NOT_AUTHENTICATED
                    }
                    is SessionStatus.RefreshFailure -> {
                        Log.w(TAG, "Supabase session refresh failed: ${status.cause}")
                        val errMsg = status.cause.toString().lowercase(Locale.US)
                        val isAuthInvalid = "invalid_grant" in errMsg ||
                            "refresh_token" in errMsg ||
                            "401" in errMsg ||
                            "unauthorized" in errMsg
                        if (isAuthInvalid) {
                            _authState.value = null
                            _sessionStatus.value = AuthSessionStatus.NOT_AUTHENTICATED
                            runCatching { client.auth.clearSession() }
                        } else {
                            _sessionStatus.value = AuthSessionStatus.REFRESH_ERROR
                        }
                    }
                }
            }
        }
    }

    internal fun requireSdk(): SupabaseSdkClient {
        requireConfigured()
        return sdk ?: throw SupabaseException(
            statusCode = 0,
            message = "Supabase client is not initialized.",
            errorCode = "SUPABASE_NOT_CONFIGURED",
        )
    }

    fun requireConfigured() {
        if (!isConfigured) {
            throw SupabaseException(
                statusCode = 0,
                message = "Supabase is not configured for this build. Set SUPABASE_URL and SUPABASE_ANON_KEY in your Secrets.",
                errorCode = "SUPABASE_NOT_CONFIGURED",
            )
        }
    }

    internal fun setAuthenticatedUserForState(user: HisabUser?) {
        _authState.value = user
        _sessionStatus.value = if (user != null) {
            AuthSessionStatus.AUTHENTICATED
        } else {
            AuthSessionStatus.NOT_AUTHENTICATED
        }
    }

    internal fun mapUserInfo(info: UserInfo): HisabUser {
        val meta = info.userMetadata
        fun metaString(key: String): String? =
            (meta?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        val displayName = metaString("full_name")
            ?: metaString("name")
            ?: metaString("display_name")
        val photoUrl = metaString("avatar_url")
            ?: metaString("picture")
            ?: metaString("photo_url")
        return HisabUser(
            uid = info.id,
            email = info.email?.takeIf { it.isNotBlank() },
            displayName = displayName,
            photoUrl = photoUrl,
            isEmailVerified = info.emailConfirmedAt != null,
        )
    }

    internal fun parseUserJson(obj: JSONObject): HisabUser {
        val uid = obj.optString("id").ifBlank { obj.optString("uid") }
        val meta = obj.optJSONObject("user_metadata")
        val displayName = meta?.optString("full_name")?.takeIf { it.isNotBlank() }
            ?: meta?.optString("name")?.takeIf { it.isNotBlank() }
            ?: obj.optString("display_name").takeIf { it.isNotBlank() }
        val photoUrl = meta?.optString("avatar_url")?.takeIf { it.isNotBlank() }
            ?: meta?.optString("picture")?.takeIf { it.isNotBlank() }
            ?: obj.optString("photo_url").takeIf { it.isNotBlank() }
        val email = obj.optString("email").takeIf { it.isNotBlank() }
        val confirmedAt = obj.optString("email_confirmed_at")
        val verified = obj.optBoolean("email_verified", confirmedAt.isNotBlank())
        return HisabUser(
            uid = uid,
            email = email,
            displayName = displayName,
            photoUrl = photoUrl,
            isEmailVerified = verified,
        )
    }

    internal fun parseErrorMessage(code: Int, rawBody: String): SupabaseException {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
        val msg = json?.optString("error_description")?.takeIf { it.isNotBlank() }
            ?: json?.optString("msg")?.takeIf { it.isNotBlank() }
            ?: json?.optString("message")?.takeIf { it.isNotBlank() }
            ?: json?.optString("error")?.takeIf { it.isNotBlank() }
            ?: rawBody.take(220).ifBlank { "HTTP $code" }
        val errCode = json?.optString("error_code")?.takeIf { it.isNotBlank() }
            ?: json?.optString("code")?.takeIf { it.isNotBlank() }
        return SupabaseException(statusCode = code, message = msg, errorCode = errCode)
    }

    suspend fun getValidAccessToken(forceRefresh: Boolean = false): String {
        val client = requireSdk()
        val existing = client.auth.currentSessionOrNull()
            ?: throw SupabaseException(401, "Sign in required.", "AUTH_REQUIRED")
        val nowEpochSeconds = System.currentTimeMillis() / 1000L
        val expiresAtSeconds = existing.expiresAt.epochSeconds
        val needsRefresh = forceRefresh || nowEpochSeconds >= expiresAtSeconds - 60L
        if (!needsRefresh && existing.accessToken.isNotBlank()) {
            return existing.accessToken
        }
        return refreshMutex.withLock {
            val latest = client.auth.currentSessionOrNull()
                ?: throw SupabaseException(401, "Sign in required.", "AUTH_REQUIRED")
            val stillValid = !forceRefresh &&
                (System.currentTimeMillis() / 1000L) < latest.expiresAt.epochSeconds - 60L
            if (stillValid && latest.accessToken.isNotBlank()) {
                return@withLock latest.accessToken
            }
            try {
                client.auth.refreshCurrentSession()
            } catch (e: Exception) {
                val msg = e.message.orEmpty().lowercase(Locale.US)
                if ("invalid_grant" in msg || "401" in msg || "refresh_token" in msg) {
                    runCatching { client.auth.clearSession() }
                    setAuthenticatedUserForState(null)
                    throw SupabaseException(401, "Your session expired. Please sign in again.", "SESSION_EXPIRED")
                }
                throw e
            }
            client.auth.currentAccessTokenOrNull()
                ?: throw SupabaseException(401, "Sign in required.", "AUTH_REQUIRED")
        }
    }

    private suspend fun executeAuthenticated(
        method: String,
        url: String,
        bodyBytes: ByteArray? = null,
        contentType: okhttp3.MediaType = JSON_MEDIA_TYPE,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        fun runOnce(token: String): Pair<Int, String> {
            val builder = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
            extraHeaders.forEach { (k, v) -> builder.addHeader(k, v) }
            when (method) {
                "GET" -> builder.get()
                "DELETE" -> builder.delete()
                "POST" -> builder.post((bodyBytes ?: ByteArray(0)).toRequestBody(contentType))
                "PUT" -> builder.put((bodyBytes ?: ByteArray(0)).toRequestBody(contentType))
                "PATCH" -> builder.patch((bodyBytes ?: ByteArray(0)).toRequestBody(contentType))
                else -> error("Unsupported HTTP method: $method")
            }
            return httpClient.newCall(builder.build()).execute().use { res ->
                res.code to res.body?.string().orEmpty()
            }
        }

        val firstToken = getValidAccessToken(forceRefresh = false)
        var (code, raw) = runOnce(firstToken)
        if (code == 401 && sdk?.auth?.currentSessionOrNull() != null) {
            val refreshed = runCatching { getValidAccessToken(forceRefresh = true) }.getOrNull()
            if (!refreshed.isNullOrBlank() && refreshed != firstToken) {
                val retry = runOnce(refreshed)
                code = retry.first
                raw = retry.second
            }
        }
        code to raw
    }

    suspend fun restGetArray(table: String, query: String = ""): JSONArray {
        val url = if (query.isBlank()) "$baseUrl/rest/v1/$table" else "$baseUrl/rest/v1/$table?$query"
        val (code, raw) = executeAuthenticated("GET", url)
        if (code !in 200..299) throw parseErrorMessage(code, raw)
        return if (raw.isBlank()) JSONArray() else JSONArray(raw)
    }

    suspend fun restUpsert(table: String, payload: JSONObject, onConflict: String? = null) {
        val q = if (!onConflict.isNullOrBlank()) "?on_conflict=$onConflict" else ""
        val (code, raw) = executeAuthenticated(
            method = "POST",
            url = "$baseUrl/rest/v1/$table$q",
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8),
            extraHeaders = mapOf("Prefer" to "resolution=merge-duplicates,return=minimal"),
        )
        if (code !in 200..299) throw parseErrorMessage(code, raw)
    }

    suspend fun restInsert(table: String, payload: JSONObject) {
        val (code, raw) = executeAuthenticated(
            method = "POST",
            url = "$baseUrl/rest/v1/$table",
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8),
            extraHeaders = mapOf("Prefer" to "return=minimal"),
        )
        if (code !in 200..299) throw parseErrorMessage(code, raw)
    }

    suspend fun restPatch(table: String, filterQuery: String, payload: JSONObject) {
        val (code, raw) = executeAuthenticated(
            method = "PATCH",
            url = "$baseUrl/rest/v1/$table?$filterQuery",
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8),
            extraHeaders = mapOf("Prefer" to "return=minimal"),
        )
        if (code !in 200..299) throw parseErrorMessage(code, raw)
    }

    suspend fun restDelete(table: String, filterQuery: String) {
        val (code, raw) = executeAuthenticated(
            method = "DELETE",
            url = "$baseUrl/rest/v1/$table?$filterQuery",
            extraHeaders = mapOf("Prefer" to "return=minimal"),
        )
        if (code !in 200..299) throw parseErrorMessage(code, raw)
    }

    suspend fun storageUpload(bucket: String, objectPath: String, bytes: ByteArray, mimeType: String): String {
        val cleanPath = objectPath.trimStart('/')
        val (code, raw) = executeAuthenticated(
            method = "PUT",
            url = "$baseUrl/storage/v1/object/$bucket/$cleanPath",
            bodyBytes = bytes,
            contentType = mimeType.toMediaType(),
            extraHeaders = mapOf(
                "x-upsert" to "true",
                "Cache-Control" to "3600",
            ),
        )
        if (code !in 200..299) throw parseErrorMessage(code, raw)
        return "$baseUrl/storage/v1/object/public/$bucket/$cleanPath"
    }

    suspend fun storageDelete(bucket: String, objectPath: String) {
        val cleanPath = objectPath.trimStart('/')
        val (code, raw) = executeAuthenticated(
            method = "DELETE",
            url = "$baseUrl/storage/v1/object/$bucket/$cleanPath",
        )
        if (code !in 200..299 && code != 404) {
            throw parseErrorMessage(code, raw)
        }
    }

    suspend fun invokeEdgeFunction(functionName: String, body: JSONObject): JSONObject {
        val (code, raw) = executeAuthenticated(
            method = "POST",
            url = "$baseUrl/functions/v1/$functionName",
            bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
        )
        if (code !in 200..299) throw parseErrorMessage(code, raw)
        return if (raw.isBlank()) JSONObject() else JSONObject(raw)
    }

    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun logWarning(scope: String, error: Throwable) {
        Log.w(TAG, "$scope: ${error.message}")
    }

    fun decodeBase64(b64: String): ByteArray = Base64.decode(b64, Base64.DEFAULT)
}
