package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

internal object BookMetadataCoverAssetHelper {
    private const val TAG = "BookMetadataSyncStore"

    fun isCustomCoverPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return File(path).name.contains("_custom_")
    }

    fun computeCoverSha1(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-1")
            val buffer = ByteArray(16 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    fun findLocalCustomCover(context: Context, sha1: String, coverHash: String): File? {
        if (sha1.isBlank() || coverHash.isBlank()) return null
        val appCtx = context.applicationContext ?: context
        val coversDir = File(appCtx.filesDir, "covers")
        if (!coversDir.exists()) return null
        val direct = File(coversDir, "${sha1}_custom_${coverHash.take(8)}.jpg")
        if (direct.exists() && direct.isFile && direct.length() > 0L) {
            return direct
        }
        val candidates = coversDir.listFiles()?.filter {
            it.isFile && it.length() > 0L && it.name.startsWith("${sha1}_custom_")
        }.orEmpty()
        for (candidate in candidates) {
            if (computeCoverSha1(candidate) == coverHash) {
                return candidate
            }
        }
        return null
    }

    fun deleteCoverFilesForSha1(context: Context, sha1: String, currentCoverPath: String? = null) {
        if (sha1.isBlank()) return
        val appCtx = context.applicationContext ?: context
        val coversDir = File(appCtx.filesDir, "covers")
        if (coversDir.exists()) {
            coversDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("${sha1}_custom_") || file.name == "$sha1.jpg") {
                    runCatching { file.delete() }
                }
            }
        }
        if (!currentCoverPath.isNullOrBlank()) {
            val f = File(currentCoverPath)
            if (f.exists() && f.parentFile?.absolutePath == coversDir.absolutePath) {
                runCatching { f.delete() }
            }
        }
    }

    suspend fun downloadCustomCoverAsset(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        bookSha1: String,
        coverHash: String
    ): File? {
        if (bookSha1.isBlank() || coverHash.isBlank()) return null
        val appCtx = context.applicationContext ?: context
        findLocalCustomCover(appCtx, bookSha1, coverHash)?.let { existing ->
            BookMetadataSyncStore.markCoverUploaded(appCtx, backend.displayName, coverHash)
            return existing
        }

        val remoteCoverPath = backend.normalizePath("$profileFolder/covers/$coverHash.jpg")
        val tempFile = File(appCtx.cacheDir, "temp_cover_${bookSha1.take(8)}_${coverHash.take(8)}_${System.currentTimeMillis()}.jpg")
        return try {
            val ok = backend.downloadFile(appCtx, remoteCoverPath, tempFile)
            if (!ok || !tempFile.exists() || tempFile.length() <= 0L) {
                return null
            }
            val coversDir = File(appCtx.filesDir, "covers")
            if (!coversDir.exists()) coversDir.mkdirs()
            deleteCoverFilesForSha1(appCtx, bookSha1)
            val targetFile = File(coversDir, "${bookSha1}_custom_${coverHash.take(8)}.jpg")
            tempFile.copyTo(targetFile, overwrite = true)
            BookMetadataSyncStore.markCoverUploaded(appCtx, backend.displayName, coverHash)
            targetFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[${backend.displayName}] Failed downloading custom cover $coverHash for $bookSha1: ${e.message}")
            null
        } finally {
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }
}
