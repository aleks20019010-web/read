package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.nio.charset.StandardCharsets

class YandexSyncBackend(private val context: Context) : SyncBackend {
    override val provider: SyncProvider = SyncProvider.YANDEX_DISK
    override val displayName: String = "Яндекс Диск"
    private val cloudFileService = CloudFileService(context)

    override fun isConfigured(context: Context): Boolean = YandexDiskManager.isAuthorized(context)

    override fun hasNetworkConnection(context: Context): Boolean = SyncNetworkChecker(context).isConnected()

    override fun normalizePath(path: String): String = YandexDiskManager.normalizePath(path)

    override fun cachePathKey(remotePath: String): String = normalizePath(remotePath)

    override fun getSyncFolder(context: Context): String = YandexDiskManager.getSyncFolder(context)

    override fun setSyncFolder(context: Context, folder: String) {
        YandexDiskManager.setSyncFolder(context, folder)
    }

    override suspend fun resolveSyncFolder(context: Context): String {
        val raw = getSyncFolder(context)
        val resolved = try {
            YandexDiskManager.resolveCaseInsensitivePath(context, raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: retrofit2.HttpException) {
            if (e.code() == 401) throw e
            raw
        } catch (_: Exception) {
            raw
        }
        if (resolved != raw) {
            setSyncFolder(context, resolved)
        }
        return resolved
    }

    override suspend fun ensureDirectory(context: Context, path: String): Boolean {
        val token = YandexDiskManager.getToken(context)
            ?: throw java.io.IOException("Ошибка авторизации Яндекс Диска: отсутствует токен")
        val authHeader = "OAuth $token"
        val cleanPath = normalizePath(path)
        if (cleanPath == "/") return true

        val segments = cleanPath.split('/').filter { it.isNotEmpty() }
        var current = ""
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            current += "/$segment"
            try {
                val resp = YandexDiskManager.profileApi.createDirectory(authHeader, current)
                if (resp.code() == 401) {
                    YandexDiskManager.clearToken(context)
                    throw retrofit2.HttpException(resp)
                }
                if (resp.code() == 409) {
                    // 409 Conflict indicates the directory already exists on Yandex Disk.
                    Log.d("YandexSyncBackend", "Directory already exists (HTTP 409): $current")
                } else if (!resp.isSuccessful) {
                    throw retrofit2.HttpException(resp)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: retrofit2.HttpException) {
                if (e.code() == 401) YandexDiskManager.clearToken(context)
                throw e
            }
        }
        return true
    }

    override suspend fun listFiles(context: Context, folderPath: String): List<ResourceItem> {
        val token = YandexDiskManager.getToken(context)
            ?: throw IllegalStateException("Ошибка авторизации Яндекс Диска: отсутствует токен")
        return YandexDiskManager.getAllFilesFromFolder(
            context = context,
            authHeader = "OAuth $token",
            path = normalizePath(folderPath),
            throwOnError = true
        )
    }

    override suspend fun listFilesFast(context: Context, folderPath: String): List<ResourceItem> {
        val token = YandexDiskManager.getToken(context)
            ?: throw IllegalStateException("Ошибка авторизации Яндекс Диска: отсутствует токен")
        return YandexDiskManager.getAllFilesFromFolder(
            context = context,
            authHeader = "OAuth $token",
            path = normalizePath(folderPath),
            throwOnError = true,
            fastMode = true
        )
    }

    override suspend fun listFolders(context: Context, folderPath: String, throwOnError: Boolean): List<ResourceItem> {
        return YandexDiskManager.getFolders(context, normalizePath(folderPath), throwOnError = throwOnError)
    }

    override suspend fun downloadFile(context: Context, remotePath: String, destinationFile: File): Boolean {
        return cloudFileService.downloadFile(normalizePath(remotePath), destinationFile)
    }

    override suspend fun uploadFile(
        context: Context,
        localFile: File,
        remotePath: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)?
    ): Boolean {
        return cloudFileService.uploadFile(localFile, normalizePath(remotePath), onProgress)
    }

    override suspend fun deleteFile(context: Context, remotePath: String): Boolean {
        return cloudFileService.deleteFile(normalizePath(remotePath))
    }

    override suspend fun getFileMetadata(context: Context, remotePath: String): ResourceItem? {
        val token = YandexDiskManager.getToken(context) ?: return null
        return try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val clean = normalizePath(remotePath)
            val meta = YandexDiskManager.profileApi.getResource("OAuth $token", clean, limit = 1)
            ResourceItem(
                name = meta.name ?: java.io.File(clean).name,
                type = meta.type ?: "file",
                path = meta.path ?: clean,
                size = meta.size,
                modified = meta.modified
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun downloadTextDetailed(context: Context, remotePath: String): CloudTextResult {
        val token = YandexDiskManager.getToken(context)
            ?: return CloudTextResult.Error(java.io.IOException("Ошибка авторизации Яндекс Диска: отсутствует токен"))
        return try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val clean = normalizePath(remotePath)
            val link = YandexDiskManager.profileApi.getDownloadLink("OAuth $token", clean)
            val text = YandexDiskManager.profileApi.downloadFile(link.href).use { it.string() }
            CloudTextResult.Found(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: retrofit2.HttpException) {
            if (e.code() == 404) {
                CloudTextResult.NotFound
            } else {
                if (e.code() == 401) YandexDiskManager.clearToken(context)
                CloudTextResult.Error(e)
            }
        } catch (e: Exception) {
            CloudTextResult.Error(e)
        }
    }

    override suspend fun downloadText(context: Context, remotePath: String): String? {
        return when (val res = downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> res.text
            else -> null
        }
    }

    override suspend fun uploadJson(context: Context, remotePath: String, json: String): Boolean {
        val token = YandexDiskManager.getToken(context) ?: return false
        val authHeader = "OAuth $token"
        val cleanPath = normalizePath(remotePath)
        return try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val link = try {
                YandexDiskManager.profileApi.getUploadLink(authHeader, cleanPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: retrofit2.HttpException) {
                if (e.code() == 401) {
                    YandexDiskManager.clearToken(context)
                    return false
                }
                if (e.code() == 404 || e.code() == 409) {
                    val syncFolder = getSyncFolder(context)
                    ensureDirectory(context, syncFolder)
                    val parentDir = cleanPath.substringBeforeLast('/', "")
                    if (parentDir.isNotBlank() && parentDir != "/" && parentDir != syncFolder) {
                        ensureDirectory(context, parentDir)
                    }
                    YandexDiskManager.profileApi.getUploadLink(authHeader, cleanPath)
                } else {
                    throw e
                }
            }
            val resp = YandexDiskManager.profileApi.uploadFile(
                link.href,
                json.toByteArray(StandardCharsets.UTF_8).toRequestBody("application/json".toMediaType())
            )
            if (resp.code() == 401) YandexDiskManager.clearToken(context)
            resp.isSuccessful
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override fun saveSyncTimestamp(context: Context) {
        YandexDiskManager.saveSyncTimestamp(context)
    }

    override fun getLastSyncTimestamp(context: Context): Long {
        return YandexDiskManager.getLastSyncTimestamp(context)
    }
}

class KaraDavSyncBackend(private val context: Context) : SyncBackend {
    override val provider: SyncProvider = SyncProvider.KARADAV
    override val displayName: String = "KaraDAV"

    override fun isConfigured(context: Context): Boolean = KaraDavManager.isConfigured(context)

    override fun hasNetworkConnection(context: Context): Boolean =
        SyncNetworkChecker(context).isLocalOrInternetConnected()

    override fun normalizePath(path: String): String = KaraDavManager.normalizePath(path)

    override fun cachePathKey(remotePath: String): String = "karadav:${normalizePath(remotePath)}"

    override fun getSyncFolder(context: Context): String = KaraDavManager.getSyncFolder(context)

    override fun setSyncFolder(context: Context, folder: String) {
        KaraDavManager.setSyncFolder(context, folder)
    }

    override suspend fun resolveSyncFolder(context: Context): String = normalizePath(getSyncFolder(context))

    override suspend fun ensureDirectory(context: Context, path: String): Boolean {
        return KaraDavManager.ensureDirectory(context, normalizePath(path))
    }

    override suspend fun listFiles(context: Context, folderPath: String): List<ResourceItem> {
        return KaraDavManager.listFiles(context, normalizePath(folderPath))
    }

    override suspend fun listFilesFast(context: Context, folderPath: String): List<ResourceItem> {
        return KaraDavManager.listFiles(context, normalizePath(folderPath), fastMetadata = true)
    }

    override suspend fun listFolders(context: Context, folderPath: String, throwOnError: Boolean): List<ResourceItem> {
        return KaraDavManager.listFolders(context, normalizePath(folderPath), throwOnError = throwOnError)
    }

    override suspend fun downloadFile(context: Context, remotePath: String, destinationFile: File): Boolean {
        return KaraDavManager.downloadFile(context, normalizePath(remotePath), destinationFile)
    }

    override suspend fun uploadFile(
        context: Context,
        localFile: File,
        remotePath: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)?
    ): Boolean {
        return KaraDavManager.uploadFile(context, localFile, normalizePath(remotePath), onProgress)
    }

    override suspend fun deleteFile(context: Context, remotePath: String): Boolean {
        return KaraDavManager.deleteFile(context, normalizePath(remotePath))
    }

    override suspend fun getFileMetadata(context: Context, remotePath: String): ResourceItem? {
        return KaraDavManager.getFileMetadata(context, normalizePath(remotePath))
    }

    override suspend fun downloadTextDetailed(context: Context, remotePath: String): CloudTextResult {
        return KaraDavManager.downloadTextDetailed(context, normalizePath(remotePath))
    }

    override suspend fun downloadText(context: Context, remotePath: String): String? {
        return KaraDavManager.downloadText(context, normalizePath(remotePath))
    }

    override suspend fun uploadJson(context: Context, remotePath: String, json: String): Boolean {
        return KaraDavManager.uploadJson(context, normalizePath(remotePath), json)
    }

    override fun saveSyncTimestamp(context: Context) {
        KaraDavManager.saveSyncTimestamp(context)
    }

    override fun getLastSyncTimestamp(context: Context): Long {
        return KaraDavManager.getLastSyncTimestamp(context)
    }
}
