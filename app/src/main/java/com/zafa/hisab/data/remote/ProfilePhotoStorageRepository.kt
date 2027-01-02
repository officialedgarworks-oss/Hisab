package com.zafa.hisab.data.remote

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException

private const val TAG = "ProfilePhotoStorage"

/**
 * Abstraction over Supabase Storage avatar persistence for easy unit testing
 * and explicit fallback handling when Supabase is not configured or offline.
 */
interface ProfilePhotoStorageClient {
    suspend fun uploadAvatar(uid: String, jpegBytes: ByteArray): Result<String>
    suspend fun deleteAvatar(uid: String): Result<Unit>
}

class ProfilePhotoStorageRepository : ProfilePhotoStorageClient {

    companion object {
        const val BUCKET_AVATARS = "avatars"
        const val MAX_UPLOAD_BYTES = 2 * 1024 * 1024 // Matches Supabase avatars bucket 2 MB cap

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
            val rawUrl = SupabaseClient.storageUpload(
                bucket = BUCKET_AVATARS,
                objectPath = path,
                bytes = jpegBytes,
                mimeType = "image/jpeg",
            )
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
            SupabaseClient.storageDelete(BUCKET_AVATARS, path)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete avatar for uid=$uid: ${e.message}", e)
            Result.failure(e)
        }
    }
}
