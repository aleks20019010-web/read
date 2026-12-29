package com.nightread.app.data

import android.content.Context
import android.content.SharedPreferences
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
import retrofit2.HttpException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal data class CloudProgressSyncResult(
    val failedProgressKeys: Set<String>,
    val protectedLocalSha1s: HashSet<String>
)

internal object SyncProgressStageHelper {
    private const val TAG = "SYNC_ORCHESTRATOR"

    suspend fun syncIncomingProgress(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        progressFolder: String,
        cloudManifest: SyncManifestPayload?,
        progressAdapter: JsonAdapter<BookProgressPayload>,
        progressTracker: SyncProgressTracker,
        bookDao: BookDao,
        allLocalBooks: MutableList<BookEntity>,
        localBooksBySyncKey: HashMap<String, BookEntity>,
        localBooksBySha1: HashMap<String, BookEntity>,
        localIndexBySha1: HashMap<String, Int>,
        localDedupIndex: BookDeduplicationIndex,
        deletedSha1s: Set<String>,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>,
        readerPrefs: SharedPreferences,
        safeProgressManager: SafeProgressManager,
        syncDeviceId: String,
        checkCancellation: suspend () -> Unit
    ): CloudProgressSyncResult {
        val hasManifest = cloudManifest != null && cloudManifest.items.isNotEmpty()
        if (hasManifest && cloudManifest != null) {
            Log.d(TAG, "[$providerLabel] Fast sync: Loaded cloud sync manifest with ${cloudManifest.items.size} items.")
            for (cloudProgress in cloudManifest.items) {
                if (cloudProgress.sha1 in deletedSha1s) continue
                val existing = cloudProgressMap[cloudProgress.sha1]
                if (existing == null || cloudProgress.lastReadTime > existing.lastReadTime) {
                    cloudProgressMap[cloudProgress.sha1] = cloudProgress
                }
            }
        }

        checkCancellation()
        val progressItems = listProgressItemsWithRetry(
            context = context,
            backend = backend,
            providerLabel = providerLabel,
            progressFolder = progressFolder,
            checkCancellation = checkCancellation
        )

        val manifestCutoff = if (hasManifest && cloudManifest != null) cloudManifest.lastUpdated - 60_000L else 0L
        val itemsToFetch = progressItems.filter { item ->
            if (!item.name.endsWith(".json", ignoreCase = true)) return@filter false
            val keyFromName = item.name.removeSuffix(".json")
            val shaFromKey = if (keyFromName.contains("_")) keyFromName.substringAfterLast("_") else keyFromName
            if (shaFromKey in deletedSha1s || keyFromName in deletedSha1s) {
                runCatching { backend.deleteFile(context, item.path) }
                return@filter false
            }
            if (!hasManifest) return@filter true
            val modifiedMs = parseTimestamp(item.modified)
            !cloudProgressMap.containsKey(keyFromName) || modifiedMs == 0L || modifiedMs > manifestCutoff
        }

        if (itemsToFetch.isNotEmpty() || hasManifest) {
            val totalProgressStage = if (itemsToFetch.isNotEmpty()) itemsToFetch.size else cloudProgressMap.size
            progressTracker.startStage(
                "Синхронизация прогресса",
                totalProgressStage,
                if (itemsToFetch.isEmpty()) "Быстрая синхронизация прогресса ($providerLabel)..." else "Синхронизация прогресса ($providerLabel)..."
            )
        }

        val failedProgressKeys = ConcurrentHashMap.newKeySet<String>()
        if (itemsToFetch.isNotEmpty()) {
            fetchRemoteProgressPayloads(
                context = context,
                backend = backend,
                providerLabel = providerLabel,
                progressFolder = progressFolder,
                itemsToFetch = itemsToFetch,
                progressAdapter = progressAdapter,
                progressTracker = progressTracker,
                deletedSha1s = deletedSha1s,
                cloudProgressMap = cloudProgressMap,
                failedProgressKeys = failedProgressKeys,
                checkCancellation = checkCancellation
            )
        }

        checkCancellation()
        val protectedLocalSha1s = applyCloudProgressToLocalBooks(
            context = context,
            backend = backend,
            providerLabel = providerLabel,
            bookDao = bookDao,
            allLocalBooks = allLocalBooks,
            localBooksBySyncKey = localBooksBySyncKey,
            localBooksBySha1 = localBooksBySha1,
            localIndexBySha1 = localIndexBySha1,
            localDedupIndex = localDedupIndex,
            cloudProgressMap = cloudProgressMap,
            readerPrefs = readerPrefs,
            safeProgressManager = safeProgressManager,
            syncDeviceId = syncDeviceId,
            checkCancellation = checkCancellation
        )

        return CloudProgressSyncResult(
            failedProgressKeys = failedProgressKeys,
            protectedLocalSha1s = protectedLocalSha1s
        )
    }

    private suspend fun listProgressItemsWithRetry(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        progressFolder: String,
        checkCancellation: suspend () -> Unit
    ): List<ResourceItem> {
        var fetched: List<ResourceItem>? = null
        for (attempt in 0..1) {
            checkCancellation()
            if (!backend.hasNetworkConnection(context)) break
            try {
                val listRes = withTimeoutOrNull(15_000L) {
                    backend.listFilesFast(context, progressFolder)
                }
                if (listRes != null) {
                    fetched = listRes
                    break
                }
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[$providerLabel] Timeout listing Progress/; retrying once")
                    delay(500L)
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    delay(500L)
                }
            } catch (e: HttpException) {
                if (e.code() == 401 || e.code() == 403) throw e
                if (attempt == 0 && CloudProfileSyncHelper.isTransientTransferError(e) && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[$providerLabel] Transient HTTP ${e.code()} listing Progress/; retrying once")
                    delay(500L)
                } else {
                    Log.e(TAG, "[$providerLabel] Failed to fetch progress files list (HTTP ${e.code()})", e)
                    break
                }
            } catch (e: Exception) {
                if (e.message?.contains("401") == true) throw e
                if (attempt == 0 && !CloudProfileSyncHelper.isFatalAuthOrHostFailure(e) && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[$providerLabel] Error listing Progress/ (${e.message}); retrying once")
                    delay(500L)
                } else {
                    Log.e(TAG, "[$providerLabel] Failed to fetch progress files list", e)
                    break
                }
            }
        }
        return fetched ?: emptyList()
    }

    private suspend fun fetchRemoteProgressPayloads(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        progressFolder: String,
        itemsToFetch: List<ResourceItem>,
        progressAdapter: JsonAdapter<BookProgressPayload>,
        progressTracker: SyncProgressTracker,
        deletedSha1s: Set<String>,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>,
        failedProgressKeys: MutableSet<String>,
        checkCancellation: suspend () -> Unit
    ) {
        val progressSemaphore = Semaphore(10)
        val progressFetchDone = AtomicInteger(0)
        val progressFetchAborted = AtomicBoolean(false)
        val consecutiveProgressFailures = AtomicInteger(0)
        coroutineScope {
            val progressJobs = itemsToFetch.map { item ->
                async {
                    progressSemaphore.withPermit {
                        checkCancellation()
                        val itemSyncKey = item.name.removeSuffix(".json")
                        if (progressFetchAborted.get()) {
                            failedProgressKeys.add(itemSyncKey)
                            val done = progressFetchDone.incrementAndGet()
                            synchronized(progressTracker) {
                                progressTracker.updateProgress(
                                    done,
                                    itemsToFetch.size,
                                    "Пропуск прогресса ($providerLabel): $done из ${itemsToFetch.size}"
                                )
                            }
                            return@withPermit
                        }
                        try {
                            val cleanPath = backend.normalizePath(item.path.ifBlank { "$progressFolder/${item.name}" })
                            var itemCompleted = false
                            for (attempt in 0..1) {
                                checkCancellation()
                                if (progressFetchAborted.get() || !backend.hasNetworkConnection(context)) {
                                    if (!backend.hasNetworkConnection(context)) {
                                        progressFetchAborted.set(true)
                                    }
                                    break
                                }
                                val fetchOutcome = try {
                                    withTimeoutOrNull(12_000L) {
                                        backend.downloadTextDetailed(context, cleanPath)
                                    }
                                } catch (e: CancellationException) {
                                    currentCoroutineContext().ensureActive()
                                    if (SyncCancellationManager.isCancelled()) throw e
                                    if (attempt == 0 && backend.hasNetworkConnection(context)) {
                                        delay(500L)
                                        continue
                                    }
                                    break
                                }
                                when (fetchOutcome) {
                                    null -> {
                                        if (attempt == 0 && backend.hasNetworkConnection(context)) {
                                            Log.w(TAG, "[$providerLabel] Timeout downloading progress for ${item.name}; retrying once")
                                            delay(500L)
                                            continue
                                        }
                                        val streak = consecutiveProgressFailures.incrementAndGet()
                                        Log.w(TAG, "[$providerLabel] Timeout downloading progress for ${item.name} after retry (streak=$streak)")
                                        if (!backend.hasNetworkConnection(context) || streak >= 6) {
                                            Log.w(TAG, "[$providerLabel] Aborting remaining progress downloads after $streak consecutive failures")
                                            progressFetchAborted.set(true)
                                        }
                                    }
                                    is CloudTextResult.Found -> {
                                        consecutiveProgressFailures.set(0)
                                        itemCompleted = true
                                        val jsonStr = fetchOutcome.text
                                        val cloudProgress = if (jsonStr.isNotBlank()) {
                                            runCatching { progressAdapter.fromJson(jsonStr) }.getOrNull()
                                        } else {
                                            null
                                        }
                                        if (cloudProgress != null) {
                                            if (cloudProgress.sha1 in deletedSha1s) {
                                                runCatching { backend.deleteFile(context, item.path) }
                                            } else {
                                                cloudProgressMap.merge(cloudProgress.sha1, cloudProgress) { old, incoming ->
                                                    if (incoming.lastReadTime >= old.lastReadTime) incoming else old
                                                }
                                            }
                                        }
                                        break
                                    }
                                    is CloudTextResult.NotFound -> {
                                        consecutiveProgressFailures.set(0)
                                        itemCompleted = true
                                        break
                                    }
                                    is CloudTextResult.Error -> {
                                        if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(fetchOutcome.error)) {
                                            Log.e(TAG, "[$providerLabel] Fatal auth/host error downloading progress for ${item.name}", fetchOutcome.error)
                                            progressFetchAborted.set(true)
                                            break
                                        }
                                        if (attempt == 0 && CloudProfileSyncHelper.isTransientTransferError(fetchOutcome.error) && backend.hasNetworkConnection(context)) {
                                            Log.w(TAG, "[$providerLabel] Transient error downloading progress for ${item.name}; retrying once")
                                            delay(500L)
                                            continue
                                        }
                                        val streak = consecutiveProgressFailures.incrementAndGet()
                                        Log.e(TAG, "[$providerLabel] Error downloading progress for ${item.name} (streak=$streak)", fetchOutcome.error)
                                        if (!backend.hasNetworkConnection(context) || streak >= 6) {
                                            progressFetchAborted.set(true)
                                        }
                                        break
                                    }
                                }
                            }
                            if (!itemCompleted) {
                                failedProgressKeys.add(itemSyncKey)
                            }
                        } catch (e: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            if (SyncCancellationManager.isCancelled()) throw e
                            failedProgressKeys.add(itemSyncKey)
                            Log.w(TAG, "[$providerLabel] Progress download cancelled for ${item.name}: ${e.message}")
                            if (!backend.hasNetworkConnection(context)) {
                                progressFetchAborted.set(true)
                            }
                        } catch (e: Exception) {
                            failedProgressKeys.add(itemSyncKey)
                            Log.e(TAG, "[$providerLabel] Error downloading progress for ${item.name}", e)
                            if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(e) || !backend.hasNetworkConnection(context)) {
                                progressFetchAborted.set(true)
                            }
                        } finally {
                            val done = progressFetchDone.incrementAndGet()
                            synchronized(progressTracker) {
                                progressTracker.updateProgress(
                                    done,
                                    itemsToFetch.size,
                                    "Загрузка прогресса ($providerLabel): $done из ${itemsToFetch.size}"
                                )
                            }
                        }
                    }
                }
            }
            progressJobs.awaitAll()
        }
    }

    private suspend fun applyCloudProgressToLocalBooks(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        bookDao: BookDao,
        allLocalBooks: MutableList<BookEntity>,
        localBooksBySyncKey: HashMap<String, BookEntity>,
        localBooksBySha1: HashMap<String, BookEntity>,
        localIndexBySha1: HashMap<String, Int>,
        localDedupIndex: BookDeduplicationIndex,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>,
        readerPrefs: SharedPreferences,
        safeProgressManager: SafeProgressManager,
        syncDeviceId: String,
        checkCancellation: suspend () -> Unit
    ): HashSet<String> {
        val protectedLocalSha1s = HashSet<String>()
        val orderedCloudProgress = cloudProgressMap.values.sortedWith(
            compareByDescending<BookProgressPayload> { it.lastReadTime }
                .thenByDescending { it.charOffset }
        )
        for (cloudProgress in orderedCloudProgress) {
            checkCancellation()
            val localBook = BookReadingStatus.findMatchingLocalBook(
                cloud = cloudProgress,
                localBooks = allLocalBooks,
                bySyncKey = localBooksBySyncKey,
                bySha1 = localBooksBySha1,
                dedupIndex = localDedupIndex
            )
            if (localBook != null) {
                if (cloudProgress.history.isNotEmpty()) {
                    PositionHistoryManager.mergeWithCloudHistory(context, localBook.sha1, cloudProgress.history)
                }
                val resolved = BookReadingStatus.resolveIncomingCloudProgress(localBook, cloudProgress)
                if (resolved != null) {
                    bookDao.updateProgressAndPage(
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
                    val updatedLocalBook = localBook.copy(
                        currentProgressChar = resolved.charOffset,
                        currentPageIndex = resolved.pageIndex,
                        totalCharacters = resolved.totalChars,
                        lastReadTime = resolved.lastReadTime
                    )
                    if (localBook.sha1.isNotEmpty()) {
                        localBooksBySha1[localBook.sha1] = updatedLocalBook
                        localIndexBySha1[localBook.sha1]?.let { idx -> allLocalBooks[idx] = updatedLocalBook }
                    }
                    val updatedFn = updatedLocalBook.filePath?.let { File(it).name } ?: "${updatedLocalBook.title}.fb2"
                    val updatedSyncKey = SyncKeyHelper.getSyncKey(updatedFn, updatedLocalBook.sha1)
                    if (updatedSyncKey.isNotEmpty()) {
                        localBooksBySyncKey[updatedSyncKey] = updatedLocalBook
                    }
                    localDedupIndex.addOrUpdate(updatedLocalBook)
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
                    Log.d(TAG, "[$providerLabel] Updated local progress for: ${localBook.title} (offset: ${resolved.charOffset}/${resolved.totalChars})")
                } else {
                    val dismissed = SyncSettingsManager.isCloudConflictDismissed(
                        context,
                        localBook.sha1,
                        cloudProgress.lastReadTime,
                        cloudProgress.charOffset
                    )
                    val isAnotherDevice = cloudProgress.deviceId.isBlank() || cloudProgress.deviceId != syncDeviceId
                    val neverPushedHere = SyncSettingsManager.getLastPushedOffset(context, localBook.sha1) < 0
                    val shouldProtectCloudAhead = BookReadingStatus.isLocalFarBehindCloud(localBook, cloudProgress) &&
                        (isAnotherDevice || neverPushedHere) &&
                        !dismissed
                    val shouldRecordBackwardRegression = BookReadingStatus.isBackwardRegression(localBook, cloudProgress) &&
                        cloudProgress.lastReadTime > localBook.lastReadTime &&
                        !dismissed
                    if (shouldProtectCloudAhead) {
                        protectedLocalSha1s.add(localBook.sha1)
                        Log.w(
                            TAG,
                            "[$providerLabel] Protecting cloud progress for '${localBook.title}' (local=${localBook.currentProgressChar} p${localBook.currentPageIndex}, cloud=${cloudProgress.charOffset} p${cloudProgress.page})"
                        )
                    }
                    if (shouldProtectCloudAhead || shouldRecordBackwardRegression) {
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
        return protectedLocalSha1s
    }

    suspend fun uploadChangedProgressAndManifest(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        progressFolder: String,
        manifestPath: String,
        bookDao: BookDao,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>,
        failedProgressKeys: Set<String>,
        protectedLocalSha1s: Set<String>,
        deletedSha1s: Set<String>,
        syncDeviceId: String,
        progressAdapter: JsonAdapter<BookProgressPayload>,
        manifestAdapter: JsonAdapter<SyncManifestPayload>,
        updatedMetaRevisions: Map<String, Long>,
        profileSyncTimestamps: ProfileSyncTimestamps,
        progressTracker: SyncProgressTracker,
        checkCancellation: suspend () -> Unit
    ) {
        val updatedLocalBooks = try {
            bookDao.getBooksWithProgressSync()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get local books for progress upload", e)
            emptyList()
        }

        val uploadCloudProgressIndex = BookReadingStatus.CloudProgressIndex(cloudProgressMap)
        val toUploadProgress = updatedLocalBooks.mapNotNull { localBook ->
            checkCancellation()
            if (localBook.sha1 in protectedLocalSha1s) return@mapNotNull null
            val fileName = localBook.filePath?.let { File(it).name } ?: "${localBook.title}.fb2"
            val syncKey = SyncKeyHelper.getSyncKey(fileName, localBook.sha1)
            if (syncKey.isEmpty()) return@mapNotNull null
            val cloudProgress = uploadCloudProgressIndex.findMatch(localBook, syncKey)
            if (cloudProgress == null && (syncKey in failedProgressKeys || localBook.sha1 in failedProgressKeys)) {
                Log.w(TAG, "[$providerLabel] Skipping progress upload for '${localBook.title}': remote download failed earlier")
                return@mapNotNull null
            }
            if (BookReadingStatus.shouldUploadLocalProgress(localBook, cloudProgress)) {
                Triple(localBook, syncKey, "$syncKey.json")
            } else {
                null
            }
        }

        val syncDeviceName = SyncSettingsManager.getDeviceDisplayName()

        if (toUploadProgress.isNotEmpty()) {
            checkCancellation()
            progressTracker.startStage("Отправка прогресса", toUploadProgress.size, "Отправка прогресса чтения ($providerLabel)...")
            val uploadProgressSemaphore = Semaphore(10)
            val progressUploadDone = AtomicInteger(0)
            coroutineScope {
                val progressUploadJobs = toUploadProgress.map { (localBook, syncKey, cloudProgressName) ->
                    async {
                        uploadProgressSemaphore.withPermit {
                            checkCancellation()
                            try {
                                val anchorSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, localBook.sha1)
                                val history = PositionHistoryManager.getHistoryForBook(context, localBook.sha1)
                                val payload = BookReadingStatus.buildCloudPayload(
                                    book = localBook,
                                    syncKey = syncKey,
                                    anchorSnippet = anchorSnippet,
                                    deviceId = syncDeviceId,
                                    deviceName = syncDeviceName,
                                    history = history
                                )
                                val json = progressAdapter.toJson(payload)
                                val cleanPath = backend.normalizePath("$progressFolder/$cloudProgressName")
                                var uploadedOk = backend.uploadJson(context, cleanPath, json)
                                if (!uploadedOk && backend.hasNetworkConnection(context)) {
                                    delay(400L)
                                    uploadedOk = backend.uploadJson(context, cleanPath, json)
                                }
                                if (uploadedOk) {
                                    cloudProgressMap[syncKey] = payload
                                    SyncSettingsManager.markProgressPushed(
                                        context,
                                        localBook.sha1,
                                        localBook.currentProgressChar,
                                        localBook.lastReadTime
                                    )
                                    SyncOutboxManager.markProgressUploaded(
                                        context,
                                        localBook.sha1,
                                        localBook.currentProgressChar,
                                        localBook.lastReadTime
                                    )
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.e(TAG, "[$providerLabel] Error uploading progress for '${localBook.title}'", e)
                            } finally {
                                val done = progressUploadDone.incrementAndGet()
                                synchronized(progressTracker) {
                                    progressTracker.updateProgress(
                                        done,
                                        toUploadProgress.size,
                                        "Отправка прогресса ($providerLabel): $done из ${toUploadProgress.size}"
                                    )
                                }
                            }
                        }
                    }
                }
                progressUploadJobs.awaitAll()
            }
        }

        checkCancellation()

        // Push manifest sync_index.json
        try {
            val mergedMap = LinkedHashMap<String, BookProgressPayload>(cloudProgressMap)
            mergedMap.entries.removeAll { it.value.sha1 in deletedSha1s }
            val manifestIndex = BookReadingStatus.CloudProgressIndex(mergedMap)
            for (book in updatedLocalBooks) {
                checkCancellation()
                if (book.sha1 in protectedLocalSha1s) continue
                if (!BookReadingStatus.hasStartedReading(book)) continue
                val fileName = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
                val syncKey = SyncKeyHelper.getSyncKey(fileName, book.sha1)
                if (syncKey.isEmpty()) continue
                val existing = mergedMap[syncKey] ?: manifestIndex.findMatch(book, syncKey)
                if (existing == null && (syncKey in failedProgressKeys || book.sha1 in failedProgressKeys)) continue
                if (BookReadingStatus.shouldUploadLocalProgress(book, existing)) {
                    val anchorSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, book.sha1)
                    val history = PositionHistoryManager.getHistoryForBook(context, book.sha1)
                    mergedMap[syncKey] = BookReadingStatus.buildCloudPayload(
                        book = book,
                        syncKey = syncKey,
                        anchorSnippet = anchorSnippet,
                        deviceId = syncDeviceId,
                        deviceName = syncDeviceName,
                        history = history
                    )
                }
            }
            val manifest = SyncManifestPayload(
                version = 1,
                lastUpdated = System.currentTimeMillis(),
                items = mergedMap.values.toList(),
                metaVersion = 2,
                metaRevisions = updatedMetaRevisions,
                profileUpdatedAt = profileSyncTimestamps.profileUpdatedAt,
                libraryFlagsUpdatedAt = profileSyncTimestamps.libraryFlagsUpdatedAt,
                ttsDictionaryUpdatedAt = profileSyncTimestamps.ttsDictionaryUpdatedAt,
                readingStatsUpdatedAt = profileSyncTimestamps.readingStatsUpdatedAt,
                bookMetadataUpdatedAt = profileSyncTimestamps.bookMetadataUpdatedAt
            )
            val manifestJson = manifestAdapter.toJson(manifest)
            backend.uploadJson(context, manifestPath, manifestJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "[$providerLabel] Failed pushing manifest", e)
        }
    }

    private fun parseTimestamp(dateStr: String?): Long {
        if (dateStr.isNullOrBlank()) return 0L
        dateStr.toLongOrNull()?.let { return it }

        val isoPatterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (pattern in isoPatterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val parsed = sdf.parse(dateStr)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }

        // RFC 1123 HTTP-date used by WebDAV getlastmodified (e.g. "Thu, 10 Dec 2026 12:00:00 GMT")
        val rfcPatterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy"
        )
        for (pattern in rfcPatterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("GMT")
                val parsed = sdf.parse(dateStr)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
