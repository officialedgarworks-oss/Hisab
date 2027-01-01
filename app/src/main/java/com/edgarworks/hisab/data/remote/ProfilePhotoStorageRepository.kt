package com.edgarworks.hisab.data.remote

import android.util.Base64
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageMetadata
import com.google.firebase.storage.storage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

private const val TAG = "ProfilePhotoStorage"

/**
 * Abstraction over Firebase Storage avatar persistence for easy unit testing
 * and explicit error/fallback handling when Storage has not yet been enabled.
 */
interface ProfilePhotoStorageClient {
    suspend fun uploadAvatar(uid: String, jpegBytes: ByteArray): Result<String>
    suspend fun deleteAvatar(uid: String): Result<Unit>
}

class ProfilePhotoStorageRepository(
    private val storageProvider: () -> FirebaseStorage = { Firebase.storage },
) : ProfilePhotoStorageClient {

    companion object {
        const val MAX_UPLOAD_BYTES = 2 * 1024 * 1024 // Matches storage.rules 2 MB cap

        fun avatarStoragePath(uid: String): String {
            require(uid.isNotBlank() && !uid.contains('/') && !uid.contains("..")) {
                "Invalid user ID for avatar storage path"
            }
            return "users/$uid/avatar.jpg"
        }

        fun appendCacheBuster(url: String, timestampMillis: Long): String {
            val clean = url.trim()
            if (clean.isEmpty()) return clean
            val sep = if (clean.contains('?')) '&' else '?'
            return "${clean}${sep}v=$timestampMillis"
        }

        fun decodeJpegBytesFromDataUri(dataUri: String): ByteArray? {
            if (!dataUri.startsWith("data:image/")) return null
            val comma = dataUri.indexOf(',')
            if (comma <= 0 || comma >= dataUri.lastIndex) return null
            return runCatching {
                Base64.decode(dataUri.substring(comma + 1), Base64.DEFAULT)
            }.getOrNull()
        }

        fun validateUploadPayload(uid: String, jpegBytes: ByteArray) {
            avatarStoragePath(uid)
            require(jpegBytes.isNotEmpty()) { "Avatar image bytes are empty." }
            require(jpegBytes.size <= MAX_UPLOAD_BYTES) {
                "Avatar image exceeds 2 MB limit (${jpegBytes.size} bytes)."
            }
        }
    }

    override suspend fun uploadAvatar(uid: String, jpegBytes: ByteArray): Result<String> {
        return try {
            validateUploadPayload(uid, jpegBytes)
            val path = avatarStoragePath(uid)
            val ref = storageProvider().reference.child(path)
            val metadata = StorageMetadata.Builder()
                .setContentType("image/jpeg")
                .setCacheControl("public, max-age=3600")
                .build()
            ref.putBytes(jpegBytes, metadata).await()
            val rawUrl = ref.downloadUrl.await().toString()
            val versionedUrl = appendCacheBuster(rawUrl, System.currentTimeMillis())
            Result.success(versionedUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to upload avatar for uid=$uid: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun deleteAvatar(uid: String): Result<Unit> {
        return try {
            val path = avatarStoragePath(uid)
            val ref = storageProvider().reference.child(path)
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: StorageException) {
            if (e.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND) {
                Result.success(Unit)
            } else {
                Log.w(TAG, "Failed to delete avatar for uid=$uid: ${e.message}", e)
                Result.failure(e)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete avatar for uid=$uid: ${e.message}", e)
            Result.failure(e)
        }
    }
}
