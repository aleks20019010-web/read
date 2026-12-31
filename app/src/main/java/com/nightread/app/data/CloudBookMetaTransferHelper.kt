package com.nightread.app.data

import android.content.Context
import android.util.Log
import com.squareup.moshi.JsonAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Результат разовой загрузки legacy-файлов заметок и закладок.
 */
internal data class LegacyMetaLoadResult(
    val notesByKey: Map<String, List<NoteSyncPayload>>,
    val bookmarksByKey: Map<String, List<BookmarkSyncPayload>>,
    val attempted: Boolean,
    val hadError: Boolean
)

/**
 * Сетевые операции с повторами, таймаутами и защитой от сбоев для синхронизации Meta/.
 */
internal object CloudBookMetaTransferHelper {
    private const val TAG = "CloudProgressSyncHelper"

    suspend fun downloadTextWithRetry(
        context: Context,
        backend: SyncBackend,
        remotePath: String,
        label: String,
        backendUnreachable: AtomicBoolean
    ): CloudTextResult? {
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (!backend.hasNetworkConnection(context)) {
                backendUnreachable.set(true)
                return null
            }
            val res = try {
                withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                    backend.downloadTextDetailed(context, remotePath)
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    delay(500L)
                    continue
                }
                return null
            } catch (e: Exception) {
                CloudTextResult.Error(e)
            }
            when (res) {
                null -> {
                    if (attempt == 0 && backend.hasNetworkConnection(context)) {
                        Log.w(TAG, "[${backend.displayName}] Timeout downloading $label; retrying once")
                        delay(500L)
                        continue
                    }
                    return null
                }
                is CloudTextResult.Error -> {
                    if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(res.error)) {
                        backendUnreachable.set(true)
                        return res
                    }
                    if (attempt == 0 && CloudProfileSyncHelper.isTransientTransferError(res.error) && backend.hasNetworkConnection(context)) {
                        Log.w(TAG, "[${backend.displayName}] Transient error downloading $label (${res.error.message}); retrying once")
                        delay(500L)
                        continue
                    }
                    return res
                }
                else -> return res
            }
        }
        return null
    }

    suspend fun loadLegacyMetaIfNeeded(
        context: Context,
        backend: SyncBackend,
        folder: String,
        deletedNoteKeys: Set<String>,
        deletedBookmarkKeys: Set<String>,
        backendUnreachable: AtomicBoolean,
        resolveSyncKey: (bookId: String, title: String) -> String
    ): LegacyMetaLoadResult {
        val legacyNotesByKey = HashMap<String, MutableList<NoteSyncPayload>>()
        val legacyBookmarksByKey = HashMap<String, MutableList<BookmarkSyncPayload>>()
        var legacyDownloadError = false

        val legacyNotesAdapter = YandexDiskManager.moshi.adapter(SyncNotesBundlePayload::class.java)
        val legacyNotesRes = downloadTextWithRetry(
            context = context,
            backend = backend,
            remotePath = backend.normalizePath("$folder/sync_notes.json"),
            label = "legacy sync_notes.json",
            backendUnreachable = backendUnreachable
        )
        when (legacyNotesRes) {
            null -> {
                Log.w(TAG, "[${backend.displayName}] Timeout reading legacy sync_notes.json after retry")
                legacyDownloadError = true
                if (!backend.hasNetworkConnection(context)) backendUnreachable.set(true)
            }
            is CloudTextResult.Found -> {
                val items = runCatching { legacyNotesAdapter.fromJson(legacyNotesRes.text)?.notes.orEmpty() }
                    .getOrElse { emptyList() }
                for (item in items) {
                    val sk = item.syncKey.ifBlank { resolveSyncKey(item.bookId, item.bookTitle) }
                    if (sk.isBlank()) continue
                    val uuid = item.syncUuid.ifBlank {
                        NoteManager.deterministicLegacyUuid(item.bookTitle, item.charOffset, item.selectedText, item.noteText)
                    }
                    val delKey = NoteManager.buildSyncKey(item.bookTitle, item.charOffset, item.selectedText, item.noteText)
                    val converted = item.copy(
                        syncKey = sk,
                        syncUuid = uuid,
                        updatedAt = maxOf(item.updatedAt, item.timestamp),
                        isDeleted = item.isDeleted || (delKey in deletedNoteKeys)
                    )
                    legacyNotesByKey.getOrPut(sk) { mutableListOf() }.add(converted)
                }
            }
            is CloudTextResult.NotFound -> Unit
            is CloudTextResult.Error -> {
                legacyDownloadError = true
                if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(legacyNotesRes.error) || !backend.hasNetworkConnection(context)) {
                    backendUnreachable.set(true)
                }
            }
        }

        if (!backendUnreachable.get()) {
            val legacyBookmarksAdapter = YandexDiskManager.moshi.adapter(SyncBookmarksBundlePayload::class.java)
            val legacyBookmarksRes = downloadTextWithRetry(
                context = context,
                backend = backend,
                remotePath = backend.normalizePath("$folder/sync_bookmarks.json"),
                label = "legacy sync_bookmarks.json",
                backendUnreachable = backendUnreachable
            )
            when (legacyBookmarksRes) {
                null -> {
                    Log.w(TAG, "[${backend.displayName}] Timeout reading legacy sync_bookmarks.json after retry")
                    legacyDownloadError = true
                    if (!backend.hasNetworkConnection(context)) backendUnreachable.set(true)
                }
                is CloudTextResult.Found -> {
                    val items = runCatching { legacyBookmarksAdapter.fromJson(legacyBookmarksRes.text)?.bookmarks.orEmpty() }
                        .getOrElse { emptyList() }
                    for (item in items) {
                        val sk = item.syncKey.ifBlank { resolveSyncKey(item.bookSha1, item.bookTitle) }
                        if (sk.isBlank()) continue
                        val uuid = item.syncUuid.ifBlank {
                            BookmarkSyncManager.deterministicLegacyUuid(item.bookTitle, item.charOffset, item.snippet)
                        }
                        val delKey = BookmarkSyncManager.buildSyncKey(item.bookTitle, item.charOffset, item.snippet)
                        val converted = item.copy(
                            syncKey = sk,
                            syncUuid = uuid,
                            updatedAt = maxOf(item.updatedAt, item.timestamp),
                            isDeleted = item.isDeleted || (delKey in deletedBookmarkKeys)
                        )
                        legacyBookmarksByKey.getOrPut(sk) { mutableListOf() }.add(converted)
                    }
                }
                is CloudTextResult.NotFound -> Unit
                is CloudTextResult.Error -> {
                    legacyDownloadError = true
                    if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(legacyBookmarksRes.error) || !backend.hasNetworkConnection(context)) {
                        backendUnreachable.set(true)
                    }
                }
            }
        }

        return LegacyMetaLoadResult(
            notesByKey = legacyNotesByKey,
            bookmarksByKey = legacyBookmarksByKey,
            attempted = true,
            hadError = legacyDownloadError
        )
    }

    suspend fun listMetaFilesWithRetry(
        context: Context,
        backend: SyncBackend,
        metaFolder: String,
        backendUnreachable: AtomicBoolean
    ): Pair<List<ResourceItem>, Boolean> {
        var resultList: List<ResourceItem>? = null
        var listFailed = false
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (!backend.hasNetworkConnection(context)) {
                listFailed = true
                backendUnreachable.set(true)
                break
            }
            try {
                val fetched = withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                    backend.listFilesFast(context, metaFolder)
                }
                if (fetched != null) {
                    resultList = fetched
                    break
                }
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[${backend.displayName}] Timeout listing Meta/; retrying once")
                    delay(500L)
                } else {
                    Log.w(TAG, "[${backend.displayName}] Timeout listing Meta/ after retry")
                    listFailed = true
                    if (!backend.hasNetworkConnection(context)) backendUnreachable.set(true)
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                listFailed = true
                if (!backend.hasNetworkConnection(context)) backendUnreachable.set(true)
                break
            } catch (e: Exception) {
                if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(e)) {
                    Log.w(TAG, "[${backend.displayName}] Fatal error listing Meta/: ${e.message}")
                    listFailed = true
                    backendUnreachable.set(true)
                    break
                }
                if (attempt == 0 && CloudProfileSyncHelper.isTransientTransferError(e) && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[${backend.displayName}] Transient error listing Meta/ (${e.message}); retrying once")
                    delay(500L)
                } else {
                    Log.w(TAG, "[${backend.displayName}] Failed listing Meta/: ${e.message}")
                    listFailed = true
                    if (!backend.hasNetworkConnection(context)) backendUnreachable.set(true)
                    break
                }
            }
        }
        return (resultList ?: emptyList()) to listFailed
    }

    suspend fun downloadMetaBundles(
        context: Context,
        backend: SyncBackend,
        metaFolder: String,
        keysToProcess: List<String>,
        deletedSha1s: Set<String>,
        metaAdapter: JsonAdapter<BookMetaBundlePayload>,
        backendUnreachable: AtomicBoolean,
        onProgress: ((completed: Int, total: Int, label: String) -> Unit)?
    ): Pair<Map<String, BookMetaBundlePayload>, Map<String, Boolean>> {
        val downloadedBundles = ConcurrentHashMap<String, BookMetaBundlePayload>()
        val downloadErrors = ConcurrentHashMap<String, Boolean>()
        if (keysToProcess.isEmpty()) return downloadedBundles to downloadErrors

        val totalMeta = keysToProcess.size
        val doneCounter = AtomicInteger(0)
        val consecutiveMetaDlFailures = AtomicInteger(0)
        onProgress?.invoke(0, totalMeta, "Заметки и закладки")
        val sem = Semaphore(4)
        coroutineScope {
            keysToProcess.map { sk ->
                async {
                    sem.withPermit {
                        currentCoroutineContext().ensureActive()
                        if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                        if (backendUnreachable.get()) {
                            downloadErrors[sk] = true
                            val done = doneCounter.incrementAndGet()
                            onProgress?.invoke(done, totalMeta, "Пропуск заметок")
                            return@withPermit
                        }
                        val shaFromKey = if (sk.contains("_")) sk.substringAfterLast("_") else sk
                        if (shaFromKey in deletedSha1s || sk in deletedSha1s) {
                            val remotePath = backend.normalizePath("$metaFolder/$sk.json")
                            runCatching { backend.deleteFile(context, remotePath) }
                            val done = doneCounter.incrementAndGet()
                            onProgress?.invoke(done, totalMeta, "Удаление заметок")
                            return@withPermit
                        }
                        val remotePath = backend.normalizePath("$metaFolder/$sk.json")
                        val outcome = downloadTextWithRetry(
                            context = context,
                            backend = backend,
                            remotePath = remotePath,
                            label = "Meta $sk",
                            backendUnreachable = backendUnreachable
                        )
                        when (outcome) {
                            null -> {
                                val streak = consecutiveMetaDlFailures.incrementAndGet()
                                Log.w(TAG, "Timeout downloading Meta $sk on ${backend.displayName} after retry (streak=$streak)")
                                downloadErrors[sk] = true
                                if (!backend.hasNetworkConnection(context) || streak >= 4) {
                                    Log.w(TAG, "Aborting remaining meta downloads after $streak consecutive failures")
                                    backendUnreachable.set(true)
                                }
                            }
                            is CloudTextResult.Found -> {
                                consecutiveMetaDlFailures.set(0)
                                if (outcome.text.isBlank()) {
                                    downloadedBundles.remove(sk)
                                } else {
                                    try {
                                        val parsed = metaAdapter.fromJson(outcome.text)
                                        if (parsed != null) {
                                            downloadedBundles[sk] = parsed
                                        } else {
                                            downloadedBundles.remove(sk)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Corrupt Meta JSON $sk on ${backend.displayName}: ${e.message}")
                                        downloadErrors[sk] = true
                                    }
                                }
                            }
                            is CloudTextResult.NotFound -> {
                                consecutiveMetaDlFailures.set(0)
                                downloadedBundles.remove(sk)
                            }
                            is CloudTextResult.Error -> {
                                val streak = consecutiveMetaDlFailures.incrementAndGet()
                                Log.w(TAG, "Error downloading Meta $sk on ${backend.displayName} (streak=$streak): ${outcome.error.message}")
                                downloadErrors[sk] = true
                                if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(outcome.error) ||
                                    !backend.hasNetworkConnection(context) ||
                                    streak >= 4
                                ) {
                                    backendUnreachable.set(true)
                                }
                            }
                        }
                        val done = doneCounter.incrementAndGet()
                        onProgress?.invoke(done, totalMeta, "Заметки и закладки")
                    }
                }
            }.awaitAll()
        }
        return downloadedBundles to downloadErrors
    }

    suspend fun ensureMetaDirectoryWithRetry(
        context: Context,
        backend: SyncBackend,
        folder: String,
        metaFolder: String
    ): Boolean {
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (!backend.hasNetworkConnection(context)) break
            val stepOk = try {
                withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                    backend.ensureDirectory(context, folder)
                    backend.ensureDirectory(context, metaFolder)
                    true
                } == true
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                false
            } catch (e: Exception) {
                Log.w(TAG, "[${backend.displayName}] ensureDirectory($metaFolder) failed: ${e.message}")
                if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(e)) break
                false
            }
            if (stepOk) return true
            if (attempt == 0 && backend.hasNetworkConnection(context)) {
                delay(500L)
            }
        }
        return false
    }

    suspend fun uploadMetaBundleWithRetry(
        context: Context,
        backend: SyncBackend,
        remoteMetaPath: String,
        metaKey: String,
        metaJson: String
    ): Pair<Boolean, Boolean> {
        var fatalUploadErr = false
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (!backend.hasNetworkConnection(context)) {
                fatalUploadErr = true
                break
            }
            val stepOk = try {
                withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                    backend.uploadJson(context, remoteMetaPath, metaJson)
                } == true
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                false
            } catch (e: Exception) {
                Log.w(TAG, "[${backend.displayName}] Upload failed for Meta $metaKey: ${e.message}")
                if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(e)) {
                    fatalUploadErr = true
                }
                false
            }
            if (stepOk) return true to false
            if (fatalUploadErr) break
            if (attempt == 0 && backend.hasNetworkConnection(context)) {
                delay(500L)
            }
        }
        return false to fatalUploadErr
    }
}
