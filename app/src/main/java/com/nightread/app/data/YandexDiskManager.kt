package com.nightread.app.data

import android.content.Context
import android.util.Log
import com.nightread.app.BuildConfig
import com.nightread.app.core.preferences.SyncPreferences
import com.nightread.app.service.AutoSyncScheduler
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import retrofit2.HttpException
import java.io.File
import java.io.IOException

object YandexDiskManager {

    private const val TAG = "YandexDiskManager"
    private const val PREFS_NAME = "yandex_prefs"
    private const val KEY_TOKEN = "oauth_token"

    // Client ID comes from BuildConfig.YANDEX_CLIENT_ID (defined once in app/build.gradle.kts).
    val CLIENT_ID: String = BuildConfig.YANDEX_CLIENT_ID

    val moshi: Moshi
        get() = YandexDiskHttpClientFactory.moshi

    val api: YandexDiskApi
        get() = YandexDiskHttpClientFactory.api

    val profileApi: YandexDiskApi
        get() = YandexDiskHttpClientFactory.profileApi

    suspend fun getFolders(
        context: Context,
        path: String = "/",
        throwOnError: Boolean = false
    ): List<ResourceItem> = YandexDiskPathAndFolderHelper.getFolders(context, path, throwOnError)

    fun normalizePath(path: String): String = YandexDiskPathAndFolderHelper.normalizePath(path)

    fun getSyncFolder(context: Context): String {
        val syncPrefs = SyncPreferences(context)
        return normalizePath(syncPrefs.syncFolder)
    }

    fun setSyncFolder(context: Context, folder: String) {
        val syncPrefs = SyncPreferences(context)
        syncPrefs.syncFolder = normalizePath(folder)
    }

    /**
     * Helper to compute SHA-1 of the FB2 content (unzipped if necessary)
     */
    fun computeSha1FromContent(file: File): String? {
        return Sha1Helper.computeSha1FromContent(file)
    }

    /**
     * Checks if user has authorized Yandex Disk
     */
    fun isAuthorized(context: Context): Boolean {
        return !getToken(context).isNullOrBlank()
    }

    /**
     * Gets the stored OAuth Token
     */
    fun getToken(context: Context): String? {
        YandexDiskHttpClientFactory.setAppContext(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_TOKEN, null)
    }

    /**
     * Saves the Yandex Disk OAuth Token
     */
    fun saveToken(context: Context, token: String) {
        YandexDiskHttpClientFactory.setAppContext(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_TOKEN, token).apply()
        Log.d(TAG, "Yandex Disk OAuth Token saved successfully.")
        runCatching {
            if (SettingsManager.isAutoSyncEnabled(context)) {
                AutoSyncScheduler.scheduleAutoSync(
                    context = context,
                    forceReplace = true,
                    targetProvider = SyncProvider.YANDEX_DISK,
                    resetFromUserChange = false
                )
            }
        }
    }

    /**
     * Clears Yandex Disk authorization
     */
    fun clearToken(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_TOKEN).apply()
        Log.d(TAG, "Yandex Disk OAuth Token cleared.")
    }

    /**
     * Fetches general disk info from Yandex Disk API
     */
    suspend fun getDiskInfo(context: Context): DiskInfoResponse = withContext(Dispatchers.IO) {
        val token = getToken(context) ?: throw IllegalStateException("Not authorized")
        try {
            YandexDiskHttpClientFactory.retryWithDelay(maxAttempts = 2, initialDelayMs = 500) {
                YandexDiskHttpClientFactory.metadataApi.getDiskInfo("OAuth $token")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            if (e.code() == 401) {
                Log.e("AUTH_ERROR", "getDiskInfo: Token is invalid/expired. Clearing token.")
                clearToken(context)
            }
            throw e
        } catch (e: Exception) {
            Log.e("AUTH_ERROR", "getDiskInfo: API call failed.", e)
            throw e
        }
    }

    /**
     * Проверяет токен перед сохранением, запрашивая информацию о диске.
     * Возвращает Pair(успех, понятная ошибка при неудаче).
     */
    suspend fun connectWithError(context: Context, token: String): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
        try {
            val authHeader = "OAuth $token"
            Log.d("AUTH_ERROR", "connect: Validating received token...")
            YandexDiskHttpClientFactory.retryWithDelay(maxAttempts = 2, initialDelayMs = 500) {
                YandexDiskHttpClientFactory.metadataApi.getDiskInfo(authHeader)
            }
            saveToken(context, token)
            Log.d("AUTH_ERROR", "connect: Token successfully validated and saved.")
            true to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("AUTH_ERROR", "connect: Validation failed for token. Token NOT saved.", e)
            false to SyncErrorHandler.getUserFriendlyMessage(e)
        }
    }

    /**
     * Проверяет токен перед сохранением, запрашивая информацию о диске.
     * Возвращает true, если токен валидный и подключение успешно.
     */
    suspend fun connect(context: Context, token: String): Boolean {
        return connectWithError(context, token).first
    }

    suspend fun resolveCaseInsensitivePath(context: Context, path: String): String =
        YandexDiskPathAndFolderHelper.resolveCaseInsensitivePath(context, path)

    suspend fun getAllFilesFromFolder(
        context: Context?,
        authHeader: String,
        path: String,
        onProgress: ((String) -> Unit)? = null,
        throwOnError: Boolean = false,
        fastMode: Boolean = false
    ): List<ResourceItem> = YandexDiskPathAndFolderHelper.getAllFilesFromFolder(
        context = context,
        authHeader = authHeader,
        path = path,
        onProgress = onProgress,
        throwOnError = throwOnError,
        fastMode = fastMode
    )

    suspend fun downloadFileToTemp(context: Context, path: String, tempFile: File): Boolean =
        YandexDiskFileTransferHelper.downloadFileToTemp(context, path, tempFile)

    suspend fun uploadBook(context: Context, cleanPath: String, file: File): Boolean =
        YandexDiskFileTransferHelper.uploadBook(context, cleanPath, file)

    suspend fun pushProgressToCloud(context: Context, sha1: String, progressChar: Int) =
        YandexDiskProgressSyncHelper.pushProgressToCloud(context, sha1, progressChar)

    suspend fun downloadProgressFromCloud(context: Context) =
        YandexDiskProgressSyncHelper.downloadProgressFromCloud(context)

    suspend fun pushSyncManifestToCloud(
        context: Context,
        existingCloudProgress: Map<String, BookProgressPayload> = emptyMap()
    ): Boolean = YandexDiskProgressSyncHelper.pushSyncManifestToCloud(context, existingCloudProgress)

    suspend fun fetchSyncManifestFromCloud(context: Context): SyncManifestPayload? =
        YandexDiskProgressSyncHelper.fetchSyncManifestFromCloud(context)

    suspend fun pushAllProgressToCloud(context: Context) =
        YandexDiskProgressSyncHelper.pushAllProgressToCloud(context)

    fun saveSyncTimestamp(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong("last_sync_time", System.currentTimeMillis()).apply()
    }

    fun getLastSyncTimestamp(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong("last_sync_time", 0L)
    }

    suspend fun deleteFile(context: Context, path: String): Boolean =
        YandexDiskFileTransferHelper.deleteFile(context, path)
}

class ProgressRequestBody(
    private val delegate: RequestBody,
    private val onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit
) : RequestBody() {

    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = try {
        delegate.contentLength()
    } catch (e: IOException) {
        -1L
    }

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        var bytesWritten = 0L

        val countingSink = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                if (SyncCancellationManager.isCancelled()) {
                    throw IOException("Upload cancelled by user")
                }
                super.write(source, byteCount)
                bytesWritten += byteCount
                onProgress(bytesWritten, total)
            }
        }
        val bufferedSink = countingSink.buffer()
        delegate.writeTo(bufferedSink)
        bufferedSink.flush()
    }
}
