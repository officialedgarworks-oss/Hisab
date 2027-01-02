package com.zafa.hisab.data.remote

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "EncryptedSessionStore"
private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
private const val KEY_ALIAS = "hisab_supabase_session_aes_key"
private const val ENC_PREFS_NAME = "hisab_supabase_auth_enc"
private const val LEGACY_PREFS_NAME = "hisab_supabase_auth"
private const val KEY_SESSION_CIPHERTEXT = "session_ciphertext_v1"
private const val KEY_SESSION_IV = "session_iv_v1"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_TAG_BITS = 128

/**
 * Hardware-backed Android Keystore AES-256-GCM implementation of Supabase Auth's [SessionManager].
 *
 * - On real Android devices, the serialized [UserSession] is encrypted with an AES-256-GCM key
 *   stored inside `AndroidKeyStore` before writing to private app preferences (no plaintext tokens on disk).
 * - On JVM/Robolectric test environments where `AndroidKeyStore` is unavailable, sessions stay in
 *   process memory rather than silently falling back to plaintext disk storage.
 * - On initialization, any legacy plaintext `hisab_supabase_auth` preferences are wiped cleanly.
 */
class EncryptedSessionStore(context: Context) : SessionManager {

    private val appContext = context.applicationContext ?: context
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(ENC_PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    // Used exclusively when AndroidKeyStore is absent (e.g., Robolectric / local JVM unit tests).
    @Volatile
    private var inMemoryFallback: String? = null

    private val keyStoreAvailable: Boolean = runCatching {
        KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        true
    }.getOrElse { false }

    init {
        // Ensure no stale plaintext session remains from earlier versions.
        runCatching {
            val legacy = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            if (legacy.all.isNotEmpty()) {
                legacy.edit().clear().apply()
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    internal fun encryptText(plaintext: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) to
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    internal fun decryptText(ivB64: String, ciphertextB64: String): String {
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val ciphertext = Base64.decode(ciphertextB64, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    override suspend fun saveSession(session: UserSession) {
        withContext(Dispatchers.IO) {
            val serialized = json.encodeToString(session)
            if (!keyStoreAvailable) {
                inMemoryFallback = serialized
                return@withContext
            }
            runCatching {
                val (ivB64, cipherB64) = encryptText(serialized)
                prefs.edit()
                    .putString(KEY_SESSION_IV, ivB64)
                    .putString(KEY_SESSION_CIPHERTEXT, cipherB64)
                    .apply()
            }.onFailure { err ->
                Log.w(TAG, "Failed to encrypt Supabase session; clearing stored copy (${err.javaClass.simpleName})")
                clearDisk()
            }
        }
    }

    override suspend fun loadSession(): UserSession? = withContext(Dispatchers.IO) {
        val raw = if (!keyStoreAvailable) {
            inMemoryFallback
        } else {
            val ivB64 = prefs.getString(KEY_SESSION_IV, null)
            val cipherB64 = prefs.getString(KEY_SESSION_CIPHERTEXT, null)
            if (ivB64.isNullOrBlank() || cipherB64.isNullOrBlank()) {
                return@withContext null
            }
            runCatching { decryptText(ivB64, cipherB64) }
                .onFailure { err ->
                    // Corrupted or rotated keystore entry — wipe cleanly so user can sign in fresh.
                    Log.w(TAG, "Unable to decrypt stored session; clearing (${err.javaClass.simpleName})")
                    clearDisk()
                }
                .getOrNull()
        } ?: return@withContext null

        runCatching { json.decodeFromString<UserSession>(raw) }
            .onFailure { err ->
                Log.w(TAG, "Stored session JSON invalid; clearing (${err.javaClass.simpleName})")
                clearAll()
            }
            .getOrNull()
    }

    override suspend fun deleteSession() {
        withContext(Dispatchers.IO) {
            clearAll()
        }
    }

    private fun clearDisk() {
        prefs.edit()
            .remove(KEY_SESSION_IV)
            .remove(KEY_SESSION_CIPHERTEXT)
            .apply()
    }

    private fun clearAll() {
        inMemoryFallback = null
        clearDisk()
    }
}
