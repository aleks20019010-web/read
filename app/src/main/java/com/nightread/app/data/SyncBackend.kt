package com.nightread.app.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import java.io.File

enum class SyncProvider(val id: String) {
    YANDEX_DISK("yandex"),
    KARADAV("karadav");

    companion object {
        fun fromId(id: String?): SyncProvider {
            return values().firstOrNull { it.id.equals(id, ignoreCase = true) } ?: YANDEX_DISK
        }
    }
}

sealed class CloudTextResult {
    data class Found(val text: String) : CloudTextResult()
    object NotFound : CloudTextResult()
    data class Error(val error: Throwable) : CloudTextResult()
}

interface SyncBackend {
    val provider: SyncProvider
    val displayName: String

    fun isConfigured(context: Context): Boolean
    fun hasNetworkConnection(context: Context): Boolean
    fun normalizePath(path: String): String
    fun cachePathKey(remotePath: String): String

    fun getSyncFolder(context: Context): String
    fun setSyncFolder(context: Context, folder: String)
    suspend fun resolveSyncFolder(context: Context): String

    suspend fun ensureDirectory(context: Context, path: String): Boolean
    suspend fun listFiles(context: Context, folderPath: String): List<ResourceItem>
    suspend fun listFilesFast(context: Context, folderPath: String): List<ResourceItem> = listFiles(context, folderPath)
    suspend fun listFolders(context: Context, folderPath: String = "/", throwOnError: Boolean = false): List<ResourceItem>

    suspend fun downloadFile(context: Context, remotePath: String, destinationFile: File): Boolean
    suspend fun uploadFile(
        context: Context,
        localFile: File,
        remotePath: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): Boolean

    suspend fun deleteFile(context: Context, remotePath: String): Boolean
    suspend fun getFileMetadata(context: Context, remotePath: String): ResourceItem?

    suspend fun downloadText(context: Context, remotePath: String): String?
    suspend fun downloadTextDetailed(context: Context, remotePath: String): CloudTextResult {
        return try {
            val text = downloadText(context, remotePath)
            if (text != null) CloudTextResult.Found(text) else CloudTextResult.NotFound
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CloudTextResult.Error(e)
        }
    }
    suspend fun uploadJson(context: Context, remotePath: String, json: String): Boolean

    fun saveSyncTimestamp(context: Context)
    fun getLastSyncTimestamp(context: Context): Long
}

object SyncBackendFactory {
    fun create(context: Context, provider: SyncProvider): SyncBackend {
        val appCtx = context.applicationContext
        return when (provider) {
            SyncProvider.YANDEX_DISK -> YandexSyncBackend(appCtx)
            SyncProvider.KARADAV -> KaraDavSyncBackend(appCtx)
        }
    }

    fun getConfiguredBackends(context: Context): List<SyncBackend> {
        val appCtx = context.applicationContext
        val list = mutableListOf<SyncBackend>()
        if (YandexDiskManager.isAuthorized(appCtx)) {
            list.add(YandexSyncBackend(appCtx))
        }
        if (KaraDavManager.isConfigured(appCtx)) {
            list.add(KaraDavSyncBackend(appCtx))
        }
        return list
    }

    fun getLastSyncTimestampAcrossProviders(context: Context): Long {
        return maxOf(
            YandexDiskManager.getLastSyncTimestamp(context),
            KaraDavManager.getLastSyncTimestamp(context)
        )
    }
}
