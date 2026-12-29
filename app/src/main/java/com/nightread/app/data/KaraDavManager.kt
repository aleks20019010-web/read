package com.nightread.app.data

import android.content.Context
import java.io.File

data class KaraDavConfig(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val syncFolder: String = "/Books",
    val allowInsecureSsl: Boolean = false
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank()
}

data class KaraDavTestResult(
    val success: Boolean,
    val message: String,
    val folderExists: Boolean = false,
    val fileCount: Int = 0
)

/**
 * WebDAV-клиент и менеджер настроек для синхронизации с KaraDAV на домашнем ПК.
 */
object KaraDavManager {
    fun normalizeServerUrl(rawUrl: String): String =
        KaraDavConfigStore.normalizeServerUrl(rawUrl)

    fun normalizePath(path: String): String =
        KaraDavConfigStore.normalizePath(path)

    fun getConfig(context: Context): KaraDavConfig =
        KaraDavConfigStore.getConfig(context)

    fun saveConfig(context: Context, config: KaraDavConfig) {
        KaraDavConfigStore.saveConfig(context, config)
    }

    fun clearConfig(context: Context) {
        KaraDavConfigStore.clearConfig(context)
    }

    fun isConfigured(context: Context): Boolean =
        KaraDavConfigStore.isConfigured(context)

    fun getSyncFolder(context: Context): String =
        KaraDavConfigStore.getSyncFolder(context)

    fun setSyncFolder(context: Context, folder: String) {
        KaraDavConfigStore.setSyncFolder(context, folder)
    }

    fun saveSyncTimestamp(context: Context) {
        KaraDavConfigStore.saveSyncTimestamp(context)
    }

    fun getLastSyncTimestamp(context: Context): Long =
        KaraDavConfigStore.getLastSyncTimestamp(context)

    suspend fun testConnection(config: KaraDavConfig, context: Context? = null): KaraDavTestResult =
        KaraDavOperationsHelper.testConnection(config, context)

    suspend fun listResources(
        context: Context,
        folderPath: String,
        configOverride: KaraDavConfig? = null,
        fastMetadata: Boolean = false
    ): List<ResourceItem> =
        KaraDavOperationsHelper.listResources(context, folderPath, configOverride, fastMetadata)

    suspend fun listFiles(
        context: Context,
        folderPath: String,
        fastMetadata: Boolean = false
    ): List<ResourceItem> =
        KaraDavOperationsHelper.listFiles(context, folderPath, fastMetadata)

    suspend fun listFolders(
        context: Context,
        folderPath: String = "/",
        throwOnError: Boolean = false
    ): List<ResourceItem> =
        KaraDavOperationsHelper.listFolders(context, folderPath, throwOnError)

    suspend fun getFileMetadata(context: Context, remotePath: String): ResourceItem? =
        KaraDavOperationsHelper.getFileMetadata(context, remotePath)

    suspend fun ensureDirectory(context: Context, folderPath: String): Boolean =
        KaraDavOperationsHelper.ensureDirectory(context, folderPath)

    suspend fun downloadFile(context: Context, remotePath: String, destinationFile: File): Boolean =
        KaraDavOperationsHelper.downloadFile(context, remotePath, destinationFile)

    suspend fun downloadTextDetailed(context: Context, remotePath: String): CloudTextResult =
        KaraDavOperationsHelper.downloadTextDetailed(context, remotePath)

    suspend fun downloadText(context: Context, remotePath: String): String? =
        KaraDavOperationsHelper.downloadText(context, remotePath)

    suspend fun uploadFile(
        context: Context,
        localFile: File,
        remotePath: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): Boolean =
        KaraDavOperationsHelper.uploadFile(context, localFile, remotePath, onProgress)

    suspend fun uploadJson(context: Context, remotePath: String, json: String): Boolean =
        KaraDavOperationsHelper.uploadJson(context, remotePath, json)

    suspend fun deleteFile(context: Context, remotePath: String): Boolean =
        KaraDavOperationsHelper.deleteFile(context, remotePath)
}
