package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.HttpException
import java.io.File

internal object YandexDiskFileTransferHelper {
    private const val TAG = "YandexDiskManager"

    suspend fun downloadFileToTemp(context: Context, path: String, tempFile: File): Boolean = withContext(Dispatchers.IO) {
        val token = YandexDiskManager.getToken(context) ?: return@withContext false
        val authHeader = "OAuth $token"
        val cleanPath = YandexDiskPathAndFolderHelper.normalizePath(path)
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            Log.d(TAG, "downloadFileToTemp: Downloading cleanPath='$cleanPath'")
            val linkResponse = YandexDiskHttpClientFactory.api.getDownloadLink(authHeader, cleanPath)
            val responseBody = YandexDiskHttpClientFactory.api.downloadFile(linkResponse.href)
            tempFile.outputStream().use { output ->
                responseBody.byteStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            Log.d(TAG, "downloadFileToTemp successful for: $cleanPath")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            Log.e(TAG, "downloadFileToTemp failed with HTTP error: Code ${e.code()}. Body: ${e.response()?.errorBody()?.string()}", e)
            if (e.code() == 401) {
                YandexDiskManager.clearToken(context)
            }
            false
        } catch (e: Exception) {
            Log.e(TAG, "downloadFileToTemp failed for path: $cleanPath", e)
            false
        }
    }

    suspend fun uploadBook(context: Context, cleanPath: String, file: File): Boolean = withContext(Dispatchers.IO) {
        val token = YandexDiskManager.getToken(context) ?: return@withContext false
        val authHeader = "OAuth $token"
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val originalName = file.name
            val totalSize = file.length()

            val sha1 = if (EpubIdentifierHelper.isEpub(file)) {
                EpubIdentifierHelper.getEpubMetadata(file)?.identifier
            } else {
                Sha1Helper.computeSha1Stream(file.inputStream())
            } ?: Sha1Helper.computeSha1Stream(file.inputStream())

            YandexSyncState.update {
                it.copy(
                    currentFileName = originalName,
                    currentFileBytesTransferred = 0L,
                    currentFileTotalBytes = totalSize
                )
            }

            val linkResponse = YandexDiskHttpClientFactory.api.getUploadLink(authHeader, cleanPath)

            val baseBody = file.asRequestBody("application/octet-stream".toMediaType())
            var lastUpdateBytes = 0L
            val updateThreshold = 50 * 1024 // 50 KB

            val progressBody = ProgressRequestBody(baseBody) { bytesWritten, total ->
                val currentTotal = if (total > 0) total else totalSize
                if (bytesWritten < lastUpdateBytes) {
                    lastUpdateBytes = 0L
                }
                if (bytesWritten - lastUpdateBytes >= updateThreshold || bytesWritten >= currentTotal) {
                    lastUpdateBytes = bytesWritten
                    YandexSyncState.update {
                        it.copy(
                            currentFileBytesTransferred = bytesWritten,
                            currentFileTotalBytes = currentTotal
                        )
                    }
                }
            }

            val uploadResp = YandexDiskHttpClientFactory.api.uploadFile(linkResponse.href, progressBody)
            if (!uploadResp.isSuccessful) {
                if (uploadResp.code() == 401) YandexDiskManager.clearToken(context)
                Log.e(TAG, "Error uploading book $cleanPath: HTTP ${uploadResp.code()}")
                return@withContext false
            }

            // Получаем метаданные загруженного файла для получения даты модификации
            val metaResponse = YandexDiskHttpClientFactory.api.getResource(authHeader, cleanPath, limit = 1)
            val modified = metaResponse.modified ?: ""

            // Сохраняем в кэш
            val db = AppDatabase.getDatabase(context)
            val cache = CloudFileCache(db.cloudFileDao())
            cache.save(sha1, cleanPath, modified, totalSize)

            Log.d(TAG, "Uploaded book and cached SHA-1: $cleanPath")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            Log.e(TAG, "Error uploading book: $cleanPath", e)
            false
        } finally {
            YandexSyncState.update {
                it.copy(
                    currentFileName = null,
                    currentFileBytesTransferred = 0L,
                    currentFileTotalBytes = 0L
                )
            }
        }
    }

    suspend fun deleteFile(context: Context, path: String): Boolean = withContext(Dispatchers.IO) {
        val token = YandexDiskManager.getToken(context) ?: return@withContext false
        val authHeader = "OAuth $token"
        val cleanPath = YandexDiskPathAndFolderHelper.normalizePath(path)
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            Log.d(TAG, "deleteFile: Deleting resource '$cleanPath'")
            val response = YandexDiskHttpClientFactory.api.deleteResource(authHeader, cleanPath, permanently = true)
            if (response.isSuccessful || response.code() == 404) {
                Log.d(TAG, "deleteFile successful: $cleanPath (code=${response.code()})")
                true
            } else {
                Log.e(TAG, "deleteFile failed with code: ${response.code()} for path: $cleanPath")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "deleteFile failed for path: $cleanPath", e)
            false
        }
    }
}
