package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Единый helper для отправки и загрузки прогресса чтения на все настроенные провайдеры
 * (Яндекс Диск и/или KaraDAV).
 */
object CloudProgressSyncHelper {
    private const val TAG = "CloudProgressSyncHelper"

    suspend fun pushProgressToConfiguredBackends(
        context: Context,
        sha1: String,
        progressChar: Int,
        respectGlobalCancel: Boolean = true,
        forceOverwriteRemote: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val backends = SyncBackendFactory.getConfiguredBackends(context)
        if (backends.isEmpty()) return@withContext false

        val database = AppDatabase.getDatabase(context)
        val book = database.bookDao().getBookBySha1(sha1) ?: return@withContext false
        val effectiveChar = if (forceOverwriteRemote) {
            progressChar.coerceAtLeast(0)
        } else {
            maxOf(progressChar, book.currentProgressChar)
        }
        if (effectiveChar <= 0 && book.currentPageIndex <= 0) {
            Log.d(TAG, "Skipping progress push for unstarted book $sha1")
            return@withContext false
        }

        val myDeviceId = SyncSettingsManager.getDeviceId(context)
        val neverPushedHere = SyncSettingsManager.getLastPushedOffset(context, sha1) < 0
        val fileName = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
        val syncKey = SyncKeyHelper.getSyncKey(fileName, sha1)
        val anchorSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, sha1).ifBlank {
            ReaderDocumentCache.getRawContent(sha1)
                ?.let { ReadingPositionAnchorHelper.extractSnippet(it, effectiveChar) }
                .orEmpty()
        }
        val history = PositionHistoryManager.getHistoryForBook(context, sha1)
        val effectiveBookForCheck = book.copy(currentProgressChar = effectiveChar)
        val payload = BookReadingStatus.buildCloudPayload(
            book = book,
            syncKey = syncKey,
            overrideCharOffset = effectiveChar,
            anchorSnippet = anchorSnippet,
            deviceId = myDeviceId,
            deviceName = SyncSettingsManager.getDeviceDisplayName(),
            history = history
        )
        val progressAdapter = YandexDiskManager.moshi.adapter(BookProgressPayload::class.java)
        val json = progressAdapter.toJson(payload)

        var anySucceeded = false
        var anyProtected = false
        var lastError: Exception? = null

        for (backend in backends) {
            currentCoroutineContext().ensureActive()
            if (respectGlobalCancel && SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            if (!backend.hasNetworkConnection(context)) {
                Log.d(TAG, "Skipping progress push to ${backend.displayName}: no network")
                continue
            }
            try {
                val folder = backend.resolveSyncFolder(context)
                val progressPath = backend.normalizePath("$folder/Progress/$syncKey.json")

                // Protect existing further cloud progress from being silently overwritten after reinstall / on a new device.
                if (!forceOverwriteRemote) {
                    val existingRemote = try {
                        withTimeoutOrNull(8_000L) {
                            val existingJson = backend.downloadText(context, progressPath)
                            if (!existingJson.isNullOrBlank()) progressAdapter.fromJson(existingJson) else null
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (existingRemote != null && BookReadingStatus.isLocalFarBehindCloud(effectiveBookForCheck, existingRemote)) {
                        val isAnotherDevice = existingRemote.deviceId.isBlank() || existingRemote.deviceId != myDeviceId
                        val dismissed = SyncSettingsManager.isCloudConflictDismissed(
                            context,
                            sha1,
                            existingRemote.lastReadTime,
                            existingRemote.charOffset
                        )
                        if ((isAnotherDevice || neverPushedHere) && !dismissed) {
                            Log.w(
                                TAG,
                                "Skipping progress overwrite on ${backend.displayName} for $syncKey: local offset=$effectiveChar page=${book.currentPageIndex} is behind cloud offset=${existingRemote.charOffset} page=${existingRemote.page}"
                            )
                            PositionHistoryManager.savePendingCloudConflict(
                                context = context,
                                sha1 = sha1,
                                backendName = backend.displayName,
                                payload = existingRemote
                            )
                            anyProtected = true
                            continue
                        }
                    }
                }

                if (!backend.uploadJson(context, progressPath, json)) {
                    backend.ensureDirectory(context, folder)
                    backend.ensureDirectory(context, "$folder/Progress")
                    if (backend.uploadJson(context, progressPath, json)) {
                        anySucceeded = true
                        Log.d(TAG, "Pushed progress to ${backend.displayName} for $syncKey (${payload.progress}%)")
                    }
                } else {
                    anySucceeded = true
                    Log.d(TAG, "Pushed progress to ${backend.displayName} for $syncKey (${payload.progress}%)")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed pushing progress to ${backend.displayName}: ${e.message}")
                lastError = e
            }
        }

        if (!anySucceeded && anyProtected) {
            // Avoid infinite WorkManager retries while preserving the pending conflict dialog for the user.
            return@withContext true
        }
        if (!anySucceeded && lastError != null) {
            throw lastError
        }
        anySucceeded
    }

    data class CloudBookProgressCheck(
        val backendName: String,
        val deviceName: String,
        val resolved: BookReadingStatus.ResolvedProgress?,
        val cloudOffset: Int,
        val cloudPage: Int,
        val cloudPercent: Int,
        val cloudTotalChars: Int,
        val cloudTimestamp: Long,
        val cloudAnchorSnippet: String,
        val localOffset: Int,
        val localPage: Int,
        val localPercent: Int,
        val localTimestamp: Long,
        val localAnchorSnippet: String,
        val isRegression: Boolean,
        val autoApply: Boolean,
        val history: List<ProgressHistoryPoint>,
        val alternateOptions: List<PositionHistoryManager.PendingCloudConflictOption> = emptyList()
    )

    /**
     * Converts a stored PendingCloudConflict into a UI-ready BookEntity + CloudBookProgressCheck
     * so the user can resolve conflicts straight from the Sync screen.
     */
    suspend fun buildConflictCheckForPending(
        context: Context,
        pending: PositionHistoryManager.PendingCloudConflict
    ): Pair<BookEntity, CloudBookProgressCheck>? =
        CloudProgressConflictInspector.buildConflictCheckForPending(context, pending)

    /**
     * Lightweight single-book check against configured cloud backends (Yandex Disk / KaraDAV)
     * plus unresolved background conflicts. Also merges cloud position history ring buffer.
     */
    suspend fun inspectCloudProgressForBook(
        context: Context,
        sha1: String
    ): CloudBookProgressCheck? =
        CloudProgressConflictInspector.inspectCloudProgressForBook(context, sha1)

    suspend fun downloadProgressFromBackend(
        context: Context,
        backend: SyncBackend
    ) = CloudProgressDownloadHelper.downloadProgressFromBackend(context, backend)

    suspend fun syncBookMetaWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null,
        knownMetaRevisions: Map<String, Long> = emptyMap(),
        onMetaRevisionsUpdated: ((Map<String, Long>) -> Unit)? = null,
        onProgress: ((completed: Int, total: Int, label: String) -> Unit)? = null,
        clearDirtyFlags: Boolean = true,
        onHealthResult: ((healthy: Boolean) -> Unit)? = null
    ): Pair<Int, Int> = CloudBookMetaSyncHelper.syncBookMetaWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1,
        knownMetaRevisions = knownMetaRevisions,
        onMetaRevisionsUpdated = onMetaRevisionsUpdated,
        onProgress = onProgress,
        clearDirtyFlags = clearDirtyFlags,
        onHealthResult = onHealthResult
    )

    suspend fun syncNotesWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null
    ): Pair<Int, Int> = CloudBookMetaSyncHelper.syncNotesWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1
    )

    suspend fun syncBookmarksWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null
    ): Pair<Int, Int> = CloudBookMetaSyncHelper.syncBookmarksWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1
    )
}
