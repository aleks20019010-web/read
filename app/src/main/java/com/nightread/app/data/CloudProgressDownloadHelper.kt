package com.nightread.app.data

import android.content.Context
import android.util.Log
import com.squareup.moshi.JsonAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal object CloudProgressDownloadHelper {
    private const val TAG = "CloudProgressSyncHelper"

    suspend fun downloadProgressFromBackend(
        context: Context,
        backend: SyncBackend
    ) = withContext(Dispatchers.IO) {
        if (!backend.isConfigured(context) || !backend.hasNetworkConnection(context)) return@withContext
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val database = AppDatabase.getDatabase(context)
            val syncFolder = backend.resolveSyncFolder(context)
            val progressFolder = "$syncFolder/Progress"

            val progressAdapter = YandexDiskManager.moshi.adapter(BookProgressPayload::class.java)
            val manifestAdapter = YandexDiskManager.moshi.adapter(SyncManifestPayload::class.java)
            val cloudProgressMap = ConcurrentHashMap<String, BookProgressPayload>()

            val cloudManifest = fetchCloudManifest(context, backend, syncFolder, manifestAdapter)

            val hasManifest = cloudManifest != null && cloudManifest.items.isNotEmpty()
            if (hasManifest && cloudManifest != null) {
                for (entry in cloudManifest.items) {
                    val existing = cloudProgressMap[entry.sha1]
                    if (existing == null || entry.lastReadTime >= existing.lastReadTime) {
                        cloudProgressMap[entry.sha1] = entry
                    }
                }
            }

            val progressItems = listProgressFiles(context, backend, progressFolder)

            val manifestCutoff = if (hasManifest && cloudManifest != null) cloudManifest.lastUpdated - 60_000L else 0L
            val itemsToFetch = progressItems.filter { item ->
                if (!item.name.endsWith(".json", ignoreCase = true)) return@filter false
                if (!hasManifest) return@filter true
                val keyFromName = item.name.removeSuffix(".json")
                val modifiedMs = CloudBookMetaSyncHelper.parseRemoteTimestamp(item.modified)
                !cloudProgressMap.containsKey(keyFromName) || modifiedMs == 0L || modifiedMs > manifestCutoff
            }

            if (itemsToFetch.isNotEmpty()) {
                downloadProgressEntries(
                    context = context,
                    backend = backend,
                    progressFolder = progressFolder,
                    itemsToFetch = itemsToFetch,
                    progressAdapter = progressAdapter,
                    cloudProgressMap = cloudProgressMap
                )
            }

            if (cloudProgressMap.isEmpty()) return@withContext

            applyCloudProgressMap(
                context = context,
                backend = backend,
                database = database,
                progressFolder = progressFolder,
                cloudProgressMap = cloudProgressMap
            )
            CloudBookMetaSyncHelper.syncBookMetaWithBackend(context, backend, syncFolder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed downloading progress from ${backend.displayName}: ${e.message}")
        }
    }

    private suspend fun fetchCloudManifest(
        context: Context,
        backend: SyncBackend,
        syncFolder: String,
        manifestAdapter: JsonAdapter<SyncManifestPayload>
    ): SyncManifestPayload? {
        var parsed: SyncManifestPayload? = null
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (!backend.hasNetworkConnection(context)) break
            val res = try {
                withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                    backend.downloadTextDetailed(context, backend.normalizePath("$syncFolder/sync_index.json"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CloudTextResult.Error(e)
            }
            when (res) {
                null -> if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    delay(400L)
                    continue
                }
                is CloudTextResult.Found -> {
                    parsed = if (res.text.isNotBlank()) runCatching { manifestAdapter.fromJson(res.text) }.getOrNull() else null
                    break
                }
                is CloudTextResult.NotFound -> break
                is CloudTextResult.Error -> {
                    if (attempt == 0 && !CloudProfileSyncHelper.isFatalAuthOrHostFailure(res.error) &&
                        CloudProfileSyncHelper.isTransientTransferError(res.error) &&
                        backend.hasNetworkConnection(context)
                    ) {
                        delay(400L)
                        continue
                    }
                    break
                }
            }
        }
        return parsed
    }

    private suspend fun listProgressFiles(
        context: Context,
        backend: SyncBackend,
        progressFolder: String
    ): List<ResourceItem> {
        var list: List<ResourceItem>? = null
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (!backend.hasNetworkConnection(context)) break
            try {
                val res = withTimeoutOrNull(15_000L) {
                    backend.listFilesFast(context, progressFolder)
                }
                if (res != null) {
                    list = res
                    break
                }
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    delay(400L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == 0 && !CloudProfileSyncHelper.isFatalAuthOrHostFailure(e) &&
                    CloudProfileSyncHelper.isTransientTransferError(e) &&
                    backend.hasNetworkConnection(context)
                ) {
                    delay(400L)
                } else {
                    break
                }
            }
        }
        return list ?: emptyList()
    }

    private suspend fun downloadProgressEntries(
        context: Context,
        backend: SyncBackend,
        progressFolder: String,
        itemsToFetch: List<ResourceItem>,
        progressAdapter: JsonAdapter<BookProgressPayload>,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>
    ) {
        val semaphore = Semaphore(6)
        val aborted = AtomicBoolean(false)
        val consecutiveFailures = AtomicInteger(0)
        coroutineScope {
            itemsToFetch.map { item ->
                async {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                        if (aborted.get()) return@withPermit
                        val cleanPath = backend.normalizePath(item.path.ifBlank { "$progressFolder/${item.name}" })
                        for (attempt in 0..1) {
                            currentCoroutineContext().ensureActive()
                            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                            if (aborted.get() || !backend.hasNetworkConnection(context)) {
                                if (!backend.hasNetworkConnection(context)) aborted.set(true)
                                break
                            }
                            val res = try {
                                withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                                    backend.downloadTextDetailed(context, cleanPath)
                                }
                            } catch (e: CancellationException) {
                                currentCoroutineContext().ensureActive()
                                if (SyncCancellationManager.isCancelled()) throw e
                                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                                    delay(400L)
                                    continue
                                }
                                break
                            } catch (e: Exception) {
                                CloudTextResult.Error(e)
                            }
                            when (res) {
                                null -> {
                                    if (attempt == 0 && backend.hasNetworkConnection(context)) {
                                        delay(400L)
                                        continue
                                    }
                                    if (!backend.hasNetworkConnection(context) || consecutiveFailures.incrementAndGet() >= 6) {
                                        aborted.set(true)
                                    }
                                }
                                is CloudTextResult.Found -> {
                                    consecutiveFailures.set(0)
                                    if (res.text.isNotBlank()) {
                                        val cloudProgress = runCatching { progressAdapter.fromJson(res.text) }.getOrNull()
                                        if (cloudProgress != null) {
                                            cloudProgressMap.merge(cloudProgress.sha1, cloudProgress) { old, incoming ->
                                                if (incoming.lastReadTime >= old.lastReadTime) incoming else old
                                            }
                                        }
                                    }
                                    break
                                }
                                is CloudTextResult.NotFound -> {
                                    consecutiveFailures.set(0)
                                    break
                                }
                                is CloudTextResult.Error -> {
                                    if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(res.error)) {
                                        aborted.set(true)
                                        break
                                    }
                                    if (attempt == 0 && CloudProfileSyncHelper.isTransientTransferError(res.error) && backend.hasNetworkConnection(context)) {
                                        delay(400L)
                                        continue
                                    }
                                    Log.w(TAG, "Error downloading progress file ${item.name} from ${backend.displayName}: ${res.error.message}")
                                    if (!backend.hasNetworkConnection(context) || consecutiveFailures.incrementAndGet() >= 6) {
                                        aborted.set(true)
                                    }
                                    break
                                }
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun applyCloudProgressMap(
        context: Context,
        backend: SyncBackend,
        database: AppDatabase,
        progressFolder: String,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>
    ) {
        val allBooks = database.bookDao().getAllBooksSync()
        if (allBooks.isEmpty()) return

        val deletedSha1s = try {
            database.deletedBookDao().getAllDeletedSha1s().toHashSet()
        } catch (_: Exception) {
            emptySet()
        }
        val localBooksList = allBooks.toMutableList()
        val localBooksByKey = HashMap<String, BookEntity>(allBooks.size)
        val localBooksBySha1 = HashMap<String, BookEntity>(allBooks.size)
        val localIndexBySha1 = HashMap<String, Int>(allBooks.size)
        for ((idx, b) in localBooksList.withIndex()) {
            val fn = b.filePath?.let { p -> File(p).name } ?: "${b.title}.fb2"
            val key = SyncKeyHelper.getSyncKey(fn, b.sha1)
            if (key.isNotEmpty()) localBooksByKey[key] = b
            if (b.sha1.isNotEmpty()) {
                localBooksBySha1[b.sha1] = b
                localIndexBySha1[b.sha1] = idx
            }
        }
        val dedupIndex = BookDeduplicationIndex(localBooksList)

        val readerPrefs = context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        val safeProgressManager = SafeProgressManager.getInstance(context)

        val orderedProgress = cloudProgressMap.values.sortedWith(
            compareByDescending<BookProgressPayload> { it.lastReadTime }
                .thenByDescending { it.charOffset }
        )
        for (cloudProgress in orderedProgress) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (cloudProgress.sha1 in deletedSha1s) {
                try {
                    val fn = "${cloudProgress.title?.takeIf { it.isNotBlank() } ?: "book"}.fb2"
                    val syncKey = SyncKeyHelper.getSyncKey(fn, cloudProgress.sha1)
                    if (syncKey.isNotBlank()) {
                        backend.deleteFile(context, backend.normalizePath("$progressFolder/$syncKey.json"))
                    }
                    if (cloudProgress.sha1.isNotBlank()) {
                        backend.deleteFile(context, backend.normalizePath("$progressFolder/${cloudProgress.sha1}.json"))
                    }
                } catch (_: Exception) {}
                continue
            }
            val localBook = BookReadingStatus.findMatchingLocalBook(
                cloud = cloudProgress,
                localBooks = localBooksList,
                bySyncKey = localBooksByKey,
                bySha1 = localBooksBySha1,
                dedupIndex = dedupIndex
            )
            if (localBook != null) {
                if (cloudProgress.history.isNotEmpty()) {
                    PositionHistoryManager.mergeWithCloudHistory(context, localBook.sha1, cloudProgress.history)
                }
                val resolved = BookReadingStatus.resolveIncomingCloudProgress(localBook, cloudProgress)
                if (resolved != null) {
                    database.bookDao().updateProgressAndPage(
                        sha1 = localBook.sha1,
                        charOffset = resolved.charOffset,
                        pageIndex = resolved.pageIndex,
                        totalChars = resolved.totalChars,
                        timestamp = resolved.lastReadTime
                    )
                    if (cloudProgress.anchorSnippet.isNotBlank()) {
                        ReadingPositionAnchorHelper.saveLastAnchorSnippet(
                            context,
                            localBook.sha1,
                            cloudProgress.anchorSnippet
                        )
                    }
                    PositionHistoryManager.clearPendingCloudConflict(context, localBook.sha1)

                    val updatedBook = localBook.copy(
                        currentProgressChar = resolved.charOffset,
                        currentPageIndex = resolved.pageIndex,
                        totalCharacters = resolved.totalChars,
                        lastReadTime = resolved.lastReadTime
                    )
                    if (localBook.sha1.isNotEmpty()) {
                        localBooksBySha1[localBook.sha1] = updatedBook
                        localIndexBySha1[localBook.sha1]?.let { idx -> localBooksList[idx] = updatedBook }
                    }
                    val fn = updatedBook.filePath?.let { p -> File(p).name } ?: "${updatedBook.title}.fb2"
                    val syncKey = SyncKeyHelper.getSyncKey(fn, updatedBook.sha1)
                    if (syncKey.isNotEmpty()) localBooksByKey[syncKey] = updatedBook
                    dedupIndex.addOrUpdate(updatedBook)

                    readerPrefs.edit()
                        .putInt("book_page_${localBook.sha1}", resolved.pageIndex)
                        .putInt(SettingsManager.bookCharOffsetKey(localBook.sha1), resolved.charOffset)
                        .putLong("book_last_timestamp_${localBook.sha1}", resolved.lastReadTime)
                        .apply()
                    safeProgressManager.saveProgressWithTimestamp(
                        bookId = localBook.sha1,
                        pageIndex = resolved.pageIndex,
                        totalPages = 0,
                        textOffset = resolved.charOffset,
                        timestamp = resolved.lastReadTime
                    )
                } else if (
                    BookReadingStatus.isBackwardRegression(localBook, cloudProgress) &&
                    cloudProgress.lastReadTime > localBook.lastReadTime &&
                    !SyncSettingsManager.isCloudConflictDismissed(
                        context,
                        localBook.sha1,
                        cloudProgress.lastReadTime,
                        cloudProgress.charOffset
                    )
                ) {
                    PositionHistoryManager.savePendingCloudConflict(
                        context = context,
                        sha1 = localBook.sha1,
                        backendName = backend.displayName,
                        payload = cloudProgress
                    )
                }
            }
        }
    }
}
