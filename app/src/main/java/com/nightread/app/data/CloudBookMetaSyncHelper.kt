package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Helper для синхронизации метаданных книг, заметок и закладок с облачным провайдером.
 */
internal object CloudBookMetaSyncHelper {
    private const val TAG = "CloudProgressSyncHelper"
    internal const val TOMBSTONE_RETENTION_MS = 90L * 24L * 60L * 60L * 1000L
    internal const val META_STEP_TIMEOUT_MS = 12_000L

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
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        if (!backend.isConfigured(context) || !backend.hasNetworkConnection(context)) {
            onHealthResult?.invoke(false)
            return@withContext (0 to 0)
        }
        currentCoroutineContext().ensureActive()
        if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")

        val syncStartedAt = System.currentTimeMillis()
        val tombstoneCutoff = syncStartedAt - TOMBSTONE_RETENTION_MS
        val database = AppDatabase.getDatabase(context)
        val noteDao = database.noteDao()
        val bookmarkDao = BookmarkDatabase.getDatabase(context).bookmarkDao()

        val allBooks = runCatching { database.bookDao().getAllBooksSync() }.getOrDefault(emptyList())
        val localBooksBySha1 = HashMap<String, BookEntity>(allBooks.size)
        val localBooksByTitle = HashMap<String, BookEntity>(allBooks.size)
        val localBooksBySyncKey = HashMap<String, BookEntity>(allBooks.size)
        for (book in allBooks) {
            if (book.sha1.isNotBlank()) localBooksBySha1[book.sha1] = book
            if (book.title.isNotBlank()) {
                localBooksByTitle[book.title.trim().lowercase(java.util.Locale.ROOT)] = book
            }
            val fn = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
            val sk = SyncKeyHelper.getSyncKey(fn, book.sha1)
            if (sk.isNotBlank()) localBooksBySyncKey[sk] = book
        }

        fun resolveSyncKey(bookId: String, title: String): String {
            val matched = localBooksBySha1[bookId]
                ?: localBooksByTitle[title.trim().lowercase(java.util.Locale.ROOT)]
            val resolvedSha1 = matched?.sha1 ?: bookId
            val effectiveTitle = matched?.title?.ifBlank { title } ?: title
            val fn = matched?.filePath?.let { File(it).name } ?: "${effectiveTitle.ifBlank { "book" }}.fb2"
            return SyncKeyHelper.getSyncKey(fn, resolvedSha1)
        }

        fun resolveLocalSha1(rawBookId: String, title: String, syncKey: String): String {
            return localBooksBySha1[rawBookId]?.sha1
                ?: localBooksBySyncKey[syncKey]?.sha1
                ?: localBooksByTitle[title.trim().lowercase(java.util.Locale.ROOT)]?.sha1
                ?: rawBookId
        }

        val allLocalNotes = runCatching { noteDao.getAllNotesIncludingDeletedSync() }.getOrDefault(emptyList())
        val allLocalBookmarks = runCatching { bookmarkDao.getAllBookmarksIncludingDeletedSync() }.getOrDefault(emptyList())

        val normalizedLocalNotes = allLocalNotes.map { n ->
            val uuid = n.syncUuid.takeIf { it.isNotBlank() }
                ?: NoteManager.deterministicLegacyUuid(n.bookTitle, n.charOffset, n.selectedText, n.noteText)
            val upd = if (n.updatedAt > 0L) n.updatedAt else n.timestamp
            if (uuid != n.syncUuid || upd != n.updatedAt) {
                runCatching { noteDao.updateSyncMetadata(n.id, uuid, upd) }
                n.copy(syncUuid = uuid, updatedAt = upd)
            } else n
        }
        val normalizedLocalBookmarks = allLocalBookmarks.map { b ->
            val uuid = b.syncUuid.takeIf { it.isNotBlank() }
                ?: BookmarkSyncManager.deterministicLegacyUuid(b.bookTitle, b.charOffset, b.snippet)
            val upd = if (b.updatedAt > 0L) b.updatedAt else b.timestamp
            if (uuid != b.syncUuid || upd != b.updatedAt) {
                runCatching { bookmarkDao.updateSyncMetadata(b.id, uuid, upd) }
                b.copy(syncUuid = uuid, updatedAt = upd)
            } else b
        }

        val deletedNoteKeys = NoteManager.getDeletedKeys(context)
        val deletedBookmarkKeys = BookmarkSyncManager.getDeletedKeys(context)
        val deletedSha1s = runCatching { database.deletedBookDao().getAllDeletedSha1s().toSet() }.getOrDefault(emptySet())

        val localNotesByKey = HashMap<String, MutableList<NoteEntity>>()
        for (n in normalizedLocalNotes) {
            val sk = resolveSyncKey(n.bookId, n.bookTitle)
            if (sk.isNotBlank()) localNotesByKey.getOrPut(sk) { mutableListOf() }.add(n)
        }
        val localBookmarksByKey = HashMap<String, MutableList<BookmarkEntity>>()
        for (b in normalizedLocalBookmarks) {
            val sk = resolveSyncKey(b.bookSha1, b.bookTitle)
            if (sk.isNotBlank()) localBookmarksByKey.getOrPut(sk) { mutableListOf() }.add(b)
        }

        val folder = resolvedFolder ?: backend.resolveSyncFolder(context)
        val metaFolder = backend.normalizePath("$folder/Meta")
        val metaAdapter = YandexDiskManager.moshi.adapter(BookMetaBundlePayload::class.java)

        // One-time legacy migration from sync_notes.json & sync_bookmarks.json when running full sync
        val legacyNotesByKey = HashMap<String, MutableList<NoteSyncPayload>>()
        val legacyBookmarksByKey = HashMap<String, MutableList<BookmarkSyncPayload>>()
        var legacyMigrationAttempted = false
        var legacyDownloadError = false
        val backendUnreachable = java.util.concurrent.atomic.AtomicBoolean(false)

        suspend fun downloadTextWithRetry(remotePath: String, label: String): CloudTextResult? {
            for (attempt in 0..1) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                if (!backend.hasNetworkConnection(context)) {
                    backendUnreachable.set(true)
                    return null
                }
                val res = try {
                    kotlinx.coroutines.withTimeoutOrNull(META_STEP_TIMEOUT_MS) {
                        backend.downloadTextDetailed(context, remotePath)
                    }
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (SyncCancellationManager.isCancelled()) throw e
                    if (attempt == 0 && backend.hasNetworkConnection(context)) {
                        kotlinx.coroutines.delay(500L)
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
                            kotlinx.coroutines.delay(500L)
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
                            kotlinx.coroutines.delay(500L)
                            continue
                        }
                        return res
                    }
                    else -> return res
                }
            }
            return null
        }

        if (targetBookSha1 == null && !SyncSettingsManager.isLegacyMetaMigrated(context, backend.provider, folder)) {
            legacyMigrationAttempted = true
            val legacyNotesAdapter = YandexDiskManager.moshi.adapter(SyncNotesBundlePayload::class.java)
            val legacyNotesRes = downloadTextWithRetry(
                backend.normalizePath("$folder/sync_notes.json"),
                "legacy sync_notes.json"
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
                    backend.normalizePath("$folder/sync_bookmarks.json"),
                    "legacy sync_bookmarks.json"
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
        }

        val dirtyMetaIds = SyncOutboxManager.getDirtyMetaBookIds(context)
        val notesDirtyGlobal = SyncOutboxManager.isNotesDirty(context) && dirtyMetaIds.isEmpty()
        val bookmarksDirtyGlobal = SyncOutboxManager.isBookmarksDirty(context) && dirtyMetaIds.isEmpty()

        val remoteMetaByKey = HashMap<String, ResourceItem>()
        val candidateKeys = LinkedHashSet<String>()
        var listFailed = false

        if (!targetBookSha1.isNullOrBlank()) {
            val targetTitle = localBooksBySha1[targetBookSha1]?.title.orEmpty()
            val targetKey = resolveSyncKey(targetBookSha1, targetTitle)
            if (targetKey.isNotBlank()) candidateKeys.add(targetKey)
        } else if (!backendUnreachable.get()) {
            val remoteFiles = run {
                var resultList: List<ResourceItem>? = null
                for (attempt in 0..1) {
                    currentCoroutineContext().ensureActive()
                    if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                    if (!backend.hasNetworkConnection(context)) {
                        listFailed = true
                        backendUnreachable.set(true)
                        break
                    }
                    try {
                        val fetched = kotlinx.coroutines.withTimeoutOrNull(META_STEP_TIMEOUT_MS) {
                            backend.listFilesFast(context, metaFolder)
                        }
                        if (fetched != null) {
                            resultList = fetched
                            break
                        }
                        if (attempt == 0 && backend.hasNetworkConnection(context)) {
                            Log.w(TAG, "[${backend.displayName}] Timeout listing Meta/; retrying once")
                            kotlinx.coroutines.delay(500L)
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
                            kotlinx.coroutines.delay(500L)
                        } else {
                            Log.w(TAG, "[${backend.displayName}] Failed listing Meta/: ${e.message}")
                            listFailed = true
                            if (!backend.hasNetworkConnection(context)) backendUnreachable.set(true)
                            break
                        }
                    }
                }
                resultList ?: emptyList()
            }
            for (item in remoteFiles) {
                if (item.name.endsWith(".json", ignoreCase = true)) {
                    val key = item.name.removeSuffix(".json")
                    if (key.isNotBlank()) {
                        remoteMetaByKey[key] = item
                        candidateKeys.add(key)
                    }
                }
            }
            candidateKeys.addAll(localNotesByKey.keys)
            candidateKeys.addAll(localBookmarksByKey.keys)
            candidateKeys.addAll(legacyNotesByKey.keys)
            candidateKeys.addAll(legacyBookmarksByKey.keys)
        }

        if (backendUnreachable.get()) {
            Log.w(TAG, "[${backend.displayName}] Meta sync aborted early (backend unreachable); keeping dirty flags")
            onHealthResult?.invoke(false)
            return@withContext (0 to 0)
        }

        if (candidateKeys.isEmpty()) {
            val emptyHealthy = !listFailed && !legacyDownloadError
            if (targetBookSha1 == null && legacyMigrationAttempted && emptyHealthy) {
                SyncSettingsManager.markLegacyMetaMigrated(context, backend.provider, folder)
            }
            if (emptyHealthy && clearDirtyFlags) {
                if (targetBookSha1 == null) {
                    SyncOutboxManager.markNotesSynced(context, syncStartedAt)
                    SyncOutboxManager.markBookmarksSynced(context, syncStartedAt)
                } else {
                    SyncOutboxManager.markBookMetaSynced(context, targetBookSha1, syncStartedAt)
                }
            }
            onHealthResult?.invoke(emptyHealthy)
            return@withContext (0 to 0)
        }

        val keysToProcess = ArrayList<String>(candidateKeys.size)
        val resultingRevisions = LinkedHashMap<String, Long>(knownMetaRevisions)

        for (sk in candidateKeys) {
            val localNotes = localNotesByKey[sk].orEmpty()
            val localBms = localBookmarksByKey[sk].orEmpty()
            val isBookDirty = !targetBookSha1.isNullOrBlank() ||
                localNotes.any { it.bookId in dirtyMetaIds } ||
                localBms.any { it.bookSha1 in dirtyMetaIds } ||
                (notesDirtyGlobal && localNotes.isNotEmpty()) ||
                (bookmarksDirtyGlobal && localBms.isNotEmpty()) ||
                legacyNotesByKey.containsKey(sk) ||
                legacyBookmarksByKey.containsKey(sk) ||
                !remoteMetaByKey.containsKey(sk)
            val remoteItem = remoteMetaByKey[sk]
            val remoteModifiedMs = parseRemoteTimestamp(remoteItem?.modified)
            val knownRev = knownMetaRevisions[sk] ?: 0L

            if (targetBookSha1 == null && !isBookDirty && remoteItem != null &&
                knownRev > 0L && remoteModifiedMs > 0L && remoteModifiedMs <= knownRev
            ) {
                resultingRevisions[sk] = knownRev
            } else {
                keysToProcess.add(sk)
            }
        }

        val downloadedBundles = ConcurrentHashMap<String, BookMetaBundlePayload?>()
        val downloadErrors = ConcurrentHashMap<String, Boolean>()
        if (keysToProcess.isNotEmpty()) {
            val totalMeta = keysToProcess.size
            val doneCounter = java.util.concurrent.atomic.AtomicInteger(0)
            val consecutiveMetaDlFailures = java.util.concurrent.atomic.AtomicInteger(0)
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
                            val outcome = downloadTextWithRetry(remotePath, "Meta $sk")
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
                                        downloadedBundles[sk] = null
                                    } else {
                                        try {
                                            downloadedBundles[sk] = metaAdapter.fromJson(outcome.text)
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
                                    downloadedBundles[sk] = null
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
        }

        val notesToUpsert = mutableListOf<NoteEntity>()
        val bookmarksToUpsert = mutableListOf<BookmarkEntity>()
        var downloadedCount = 0
        var uploadedCount = 0
        var ensuredMetaDir = false
        var uploadFailed = false

        var consecutiveMetaUploadFailures = 0

        for (sk in keysToProcess) {
            if (downloadErrors[sk] == true) continue
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")

            val remoteBundle = downloadedBundles[sk]
            val localNotes = localNotesByKey[sk].orEmpty()
            val localBookmarks = localBookmarksByKey[sk].orEmpty()
            val legacyNotes = legacyNotesByKey[sk].orEmpty()
            val legacyBookmarks = legacyBookmarksByKey[sk].orEmpty()

            if (remoteBundle == null && localNotes.isEmpty() && localBookmarks.isEmpty() &&
                legacyNotes.isEmpty() && legacyBookmarks.isEmpty()
            ) {
                continue
            }

            // 1) Deduplicate incoming remote + legacy notes for this book
            val incomingNotesByUuid = LinkedHashMap<String, NoteSyncPayload>()
            for (r in (remoteBundle?.notes.orEmpty() + legacyNotes)) {
                val rUuid = r.syncUuid.ifBlank {
                    NoteManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
                }
                val rUpd = maxOf(r.updatedAt, r.timestamp)
                val delKey = NoteManager.buildSyncKey(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
                val normalized = r.copy(
                    syncKey = sk,
                    syncUuid = rUuid,
                    updatedAt = rUpd,
                    isDeleted = r.isDeleted || (!r.isDeleted && r.syncUuid.isBlank() && delKey in deletedNoteKeys)
                )
                val prev = incomingNotesByUuid[rUuid]
                if (prev == null || normalized.updatedAt > prev.updatedAt || (normalized.isDeleted && !prev.isDeleted && normalized.updatedAt >= prev.updatedAt)) {
                    incomingNotesByUuid[rUuid] = normalized
                }
            }

            // 2) Merge notes with local DB
            val localNoteByUuid = HashMap<String, NoteEntity>(localNotes.size)
            val localNoteByLegacyUuid = HashMap<String, NoteEntity>(localNotes.size)
            val localNoteByIdentity = HashMap<String, NoteEntity>(localNotes.size)
            for (ln in localNotes) {
                localNoteByUuid[ln.syncUuid] = ln
                localNoteByLegacyUuid[NoteManager.deterministicLegacyUuid(ln.bookTitle, ln.charOffset, ln.selectedText, ln.noteText)] = ln
                localNoteByIdentity[NoteManager.buildContentIdentityKey(ln.bookTitle, ln.charOffset, ln.selectedText, ln.noteText)] = ln
            }

            val mergedNoteMap = LinkedHashMap<String, NoteSyncPayload>()
            val consumedLocalNoteUuids = HashSet<String>()
            var bookNeedsUpload = legacyNotes.isNotEmpty() || legacyBookmarks.isNotEmpty()

            for ((rUuid, r) in incomingNotesByUuid) {
                val rLegacyUuid = NoteManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
                val rIdentity = NoteManager.buildContentIdentityKey(r.bookTitle, r.charOffset, r.selectedText, r.noteText)
                val matchedLocal = localNoteByUuid[rUuid]
                    ?: localNoteByLegacyUuid[rUuid]
                    ?: localNoteByUuid[rLegacyUuid]
                    ?: localNoteByIdentity[rIdentity]

                if (matchedLocal == null) {
                    if (!r.isDeleted) {
                        val resolvedBookId = resolveLocalSha1(r.bookId, r.bookTitle, sk)
                        notesToUpsert.add(
                            NoteEntity(
                                bookId = resolvedBookId,
                                bookTitle = r.bookTitle,
                                selectedText = r.selectedText,
                                noteText = r.noteText,
                                charOffset = r.charOffset,
                                timestamp = r.timestamp,
                                locatorJson = r.locatorJson,
                                color = r.color,
                                syncUuid = rUuid,
                                updatedAt = maxOf(r.updatedAt, r.timestamp),
                                isDeleted = false,
                                anchorSnippet = r.anchorSnippet
                            )
                        )
                        downloadedCount++
                        mergedNoteMap[rUuid] = r
                    } else if (r.updatedAt >= tombstoneCutoff) {
                        mergedNoteMap[rUuid] = r
                    } else {
                        bookNeedsUpload = true
                    }
                } else {
                    consumedLocalNoteUuids.add(matchedLocal.syncUuid)
                    val localUpd = maxOf(matchedLocal.updatedAt, matchedLocal.timestamp)
                    val remoteUpd = maxOf(r.updatedAt, r.timestamp)
                    val canonicalUuid = if (matchedLocal.syncUuid == rUuid) {
                        rUuid
                    } else if (r.syncUuid.isNotBlank() && (remoteUpd >= localUpd || matchedLocal.syncUuid.isBlank())) {
                        r.syncUuid
                    } else {
                        matchedLocal.syncUuid
                    }
                    if (canonicalUuid != matchedLocal.syncUuid || canonicalUuid != rUuid) {
                        bookNeedsUpload = true
                    }

                    val remoteWins = remoteUpd > localUpd ||
                        (remoteUpd == localUpd && r.isDeleted && !matchedLocal.isDeleted)

                    if (remoteWins) {
                        if (!r.isDeleted || !matchedLocal.isDeleted || matchedLocal.syncUuid != canonicalUuid) {
                            notesToUpsert.add(
                                matchedLocal.copy(
                                    selectedText = r.selectedText.ifBlank { matchedLocal.selectedText },
                                    noteText = r.noteText,
                                    charOffset = r.charOffset,
                                    timestamp = r.timestamp,
                                    locatorJson = r.locatorJson ?: matchedLocal.locatorJson,
                                    color = r.color,
                                    syncUuid = canonicalUuid,
                                    updatedAt = remoteUpd,
                                    isDeleted = r.isDeleted,
                                    anchorSnippet = r.anchorSnippet.ifBlank { matchedLocal.anchorSnippet }
                                )
                            )
                            if (!r.isDeleted && matchedLocal.isDeleted) downloadedCount++
                        }
                        if (!r.isDeleted || remoteUpd >= tombstoneCutoff) {
                            mergedNoteMap[canonicalUuid] = r.copy(syncUuid = canonicalUuid, updatedAt = remoteUpd)
                        }
                    } else {
                        if (matchedLocal.syncUuid != canonicalUuid) {
                            notesToUpsert.add(matchedLocal.copy(syncUuid = canonicalUuid))
                        }
                        if (localUpd > remoteUpd || matchedLocal.isDeleted != r.isDeleted ||
                            matchedLocal.noteText != r.noteText || matchedLocal.color != r.color ||
                            r.syncUuid.isBlank()
                        ) {
                            bookNeedsUpload = true
                        }
                        if (!matchedLocal.isDeleted || localUpd >= tombstoneCutoff) {
                            mergedNoteMap[canonicalUuid] = NoteSyncPayload(
                                syncKey = sk,
                                bookId = matchedLocal.bookId,
                                bookTitle = matchedLocal.bookTitle,
                                selectedText = matchedLocal.selectedText,
                                noteText = matchedLocal.noteText,
                                charOffset = matchedLocal.charOffset,
                                timestamp = matchedLocal.timestamp,
                                locatorJson = matchedLocal.locatorJson,
                                color = matchedLocal.color,
                                syncUuid = canonicalUuid,
                                updatedAt = localUpd,
                                isDeleted = matchedLocal.isDeleted,
                                anchorSnippet = matchedLocal.anchorSnippet
                            )
                        }
                    }
                }
            }

            for (ln in localNotes) {
                if (ln.syncUuid in consumedLocalNoteUuids) continue
                val localUpd = maxOf(ln.updatedAt, ln.timestamp)
                if (ln.isDeleted && localUpd < tombstoneCutoff) continue
                bookNeedsUpload = true
                uploadedCount++
                mergedNoteMap[ln.syncUuid] = NoteSyncPayload(
                    syncKey = sk,
                    bookId = ln.bookId,
                    bookTitle = ln.bookTitle,
                    selectedText = ln.selectedText,
                    noteText = ln.noteText,
                    charOffset = ln.charOffset,
                    timestamp = ln.timestamp,
                    locatorJson = ln.locatorJson,
                    color = ln.color,
                    syncUuid = ln.syncUuid,
                    updatedAt = localUpd,
                    isDeleted = ln.isDeleted,
                    anchorSnippet = ln.anchorSnippet
                )
            }

            // 3) Deduplicate incoming remote + legacy bookmarks for this book
            val incomingBmsByUuid = LinkedHashMap<String, BookmarkSyncPayload>()
            for (r in (remoteBundle?.bookmarks.orEmpty() + legacyBookmarks)) {
                val rUuid = r.syncUuid.ifBlank {
                    BookmarkSyncManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.snippet)
                }
                val rUpd = maxOf(r.updatedAt, r.timestamp)
                val delKey = BookmarkSyncManager.buildSyncKey(r.bookTitle, r.charOffset, r.snippet)
                val normalized = r.copy(
                    syncKey = sk,
                    syncUuid = rUuid,
                    updatedAt = rUpd,
                    isDeleted = r.isDeleted || (!r.isDeleted && r.syncUuid.isBlank() && delKey in deletedBookmarkKeys)
                )
                val prev = incomingBmsByUuid[rUuid]
                if (prev == null || normalized.updatedAt > prev.updatedAt || (normalized.isDeleted && !prev.isDeleted && normalized.updatedAt >= prev.updatedAt)) {
                    incomingBmsByUuid[rUuid] = normalized
                }
            }

            val localBmByUuid = HashMap<String, BookmarkEntity>(localBookmarks.size)
            val localBmByLegacyUuid = HashMap<String, BookmarkEntity>(localBookmarks.size)
            val localBmByIdentity = HashMap<String, BookmarkEntity>(localBookmarks.size)
            for (lb in localBookmarks) {
                localBmByUuid[lb.syncUuid] = lb
                localBmByLegacyUuid[BookmarkSyncManager.deterministicLegacyUuid(lb.bookTitle, lb.charOffset, lb.snippet)] = lb
                localBmByIdentity[BookmarkSyncManager.buildSyncKey(lb.bookTitle, lb.charOffset, lb.snippet)] = lb
            }

            val mergedBmMap = LinkedHashMap<String, BookmarkSyncPayload>()
            val consumedLocalBmUuids = HashSet<String>()

            for ((rUuid, r) in incomingBmsByUuid) {
                val rLegacyUuid = BookmarkSyncManager.deterministicLegacyUuid(r.bookTitle, r.charOffset, r.snippet)
                val rIdentity = BookmarkSyncManager.buildSyncKey(r.bookTitle, r.charOffset, r.snippet)
                val matchedLocal = localBmByUuid[rUuid]
                    ?: localBmByLegacyUuid[rUuid]
                    ?: localBmByUuid[rLegacyUuid]
                    ?: localBmByIdentity[rIdentity]

                if (matchedLocal == null) {
                    if (!r.isDeleted) {
                        val resolvedBookSha1 = resolveLocalSha1(r.bookSha1, r.bookTitle, sk)
                        bookmarksToUpsert.add(
                            BookmarkEntity(
                                bookSha1 = resolvedBookSha1,
                                bookTitle = r.bookTitle,
                                charOffset = r.charOffset,
                                pageIndex = r.pageIndex,
                                snippet = r.snippet,
                                timestamp = r.timestamp,
                                syncUuid = rUuid,
                                updatedAt = maxOf(r.updatedAt, r.timestamp),
                                isDeleted = false,
                                anchorSnippet = r.anchorSnippet
                            )
                        )
                        downloadedCount++
                        mergedBmMap[rUuid] = r
                    } else if (r.updatedAt >= tombstoneCutoff) {
                        mergedBmMap[rUuid] = r
                    } else {
                        bookNeedsUpload = true
                    }
                } else {
                    consumedLocalBmUuids.add(matchedLocal.syncUuid)
                    val localUpd = maxOf(matchedLocal.updatedAt, matchedLocal.timestamp)
                    val remoteUpd = maxOf(r.updatedAt, r.timestamp)
                    val canonicalUuid = if (matchedLocal.syncUuid == rUuid) {
                        rUuid
                    } else if (r.syncUuid.isNotBlank() && (remoteUpd >= localUpd || matchedLocal.syncUuid.isBlank())) {
                        r.syncUuid
                    } else {
                        matchedLocal.syncUuid
                    }
                    if (canonicalUuid != matchedLocal.syncUuid || canonicalUuid != rUuid) {
                        bookNeedsUpload = true
                    }

                    val remoteWins = remoteUpd > localUpd ||
                        (remoteUpd == localUpd && r.isDeleted && !matchedLocal.isDeleted)

                    if (remoteWins) {
                        if (!r.isDeleted || !matchedLocal.isDeleted || matchedLocal.syncUuid != canonicalUuid) {
                            bookmarksToUpsert.add(
                                matchedLocal.copy(
                                    charOffset = r.charOffset,
                                    pageIndex = r.pageIndex,
                                    snippet = r.snippet.ifBlank { matchedLocal.snippet },
                                    timestamp = r.timestamp,
                                    syncUuid = canonicalUuid,
                                    updatedAt = remoteUpd,
                                    isDeleted = r.isDeleted,
                                    anchorSnippet = r.anchorSnippet.ifBlank { matchedLocal.anchorSnippet }
                                )
                            )
                            if (!r.isDeleted && matchedLocal.isDeleted) downloadedCount++
                        }
                        if (!r.isDeleted || remoteUpd >= tombstoneCutoff) {
                            mergedBmMap[canonicalUuid] = r.copy(syncUuid = canonicalUuid, updatedAt = remoteUpd)
                        }
                    } else {
                        if (matchedLocal.syncUuid != canonicalUuid) {
                            bookmarksToUpsert.add(matchedLocal.copy(syncUuid = canonicalUuid))
                        }
                        if (localUpd > remoteUpd || matchedLocal.isDeleted != r.isDeleted ||
                            matchedLocal.snippet != r.snippet || r.syncUuid.isBlank()
                        ) {
                            bookNeedsUpload = true
                        }
                        if (!matchedLocal.isDeleted || localUpd >= tombstoneCutoff) {
                            mergedBmMap[canonicalUuid] = BookmarkSyncPayload(
                                syncKey = sk,
                                bookSha1 = matchedLocal.bookSha1,
                                bookTitle = matchedLocal.bookTitle,
                                charOffset = matchedLocal.charOffset,
                                pageIndex = matchedLocal.pageIndex,
                                snippet = matchedLocal.snippet,
                                timestamp = matchedLocal.timestamp,
                                syncUuid = canonicalUuid,
                                updatedAt = localUpd,
                                isDeleted = matchedLocal.isDeleted,
                                anchorSnippet = matchedLocal.anchorSnippet
                            )
                        }
                    }
                }
            }

            for (lb in localBookmarks) {
                if (lb.syncUuid in consumedLocalBmUuids) continue
                val localUpd = maxOf(lb.updatedAt, lb.timestamp)
                if (lb.isDeleted && localUpd < tombstoneCutoff) continue
                bookNeedsUpload = true
                uploadedCount++
                mergedBmMap[lb.syncUuid] = BookmarkSyncPayload(
                    syncKey = sk,
                    bookSha1 = lb.bookSha1,
                    bookTitle = lb.bookTitle,
                    charOffset = lb.charOffset,
                    pageIndex = lb.pageIndex,
                    snippet = lb.snippet,
                    timestamp = lb.timestamp,
                    syncUuid = lb.syncUuid,
                    updatedAt = localUpd,
                    isDeleted = lb.isDeleted,
                    anchorSnippet = lb.anchorSnippet
                )
            }

            val remoteItemMod = parseRemoteTimestamp(remoteMetaByKey[sk]?.modified)
            val currentRemoteRev = maxOf(remoteItemMod, remoteBundle?.lastUpdated ?: 0L)

            if (bookNeedsUpload || (remoteBundle == null && (mergedNoteMap.isNotEmpty() || mergedBmMap.isNotEmpty()))) {
                if (backendUnreachable.get()) {
                    uploadFailed = true
                    continue
                }
                if (!ensuredMetaDir) {
                    var dirOk = false
                    for (attempt in 0..1) {
                        currentCoroutineContext().ensureActive()
                        if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                        if (!backend.hasNetworkConnection(context)) break
                        val stepOk = try {
                            kotlinx.coroutines.withTimeoutOrNull(META_STEP_TIMEOUT_MS) {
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
                        if (stepOk) {
                            dirOk = true
                            break
                        }
                        if (attempt == 0 && backend.hasNetworkConnection(context)) {
                            kotlinx.coroutines.delay(500L)
                        }
                    }
                    if (!dirOk) {
                        backendUnreachable.set(true)
                        uploadFailed = true
                        continue
                    }
                    ensuredMetaDir = true
                }
                val sampleBookSha1 = localNotes.firstOrNull()?.bookId
                    ?: localBookmarks.firstOrNull()?.bookSha1
                    ?: localBooksBySyncKey[sk]?.sha1
                    ?: remoteBundle?.bookSha1.orEmpty()
                val sampleTitle = localNotes.firstOrNull()?.bookTitle
                    ?: localBookmarks.firstOrNull()?.bookTitle
                    ?: localBooksBySyncKey[sk]?.title
                    ?: remoteBundle?.bookTitle.orEmpty()
                val now = System.currentTimeMillis()
                val bundle = BookMetaBundlePayload(
                    version = 2,
                    syncKey = sk,
                    bookSha1 = sampleBookSha1,
                    bookTitle = sampleTitle,
                    lastUpdated = now,
                    notes = mergedNoteMap.values.sortedBy { it.charOffset },
                    bookmarks = mergedBmMap.values.sortedBy { it.charOffset }
                )
                val metaJson = metaAdapter.toJson(bundle)
                val remoteMetaPath = backend.normalizePath("$metaFolder/$sk.json")
                var uploaded = false
                var fatalUploadErr = false
                for (attempt in 0..1) {
                    currentCoroutineContext().ensureActive()
                    if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                    if (!backend.hasNetworkConnection(context)) {
                        fatalUploadErr = true
                        break
                    }
                    val stepOk = try {
                        kotlinx.coroutines.withTimeoutOrNull(META_STEP_TIMEOUT_MS) {
                            backend.uploadJson(context, remoteMetaPath, metaJson)
                        } == true
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (SyncCancellationManager.isCancelled()) throw e
                        false
                    } catch (e: Exception) {
                        Log.w(TAG, "[${backend.displayName}] Upload failed for Meta $sk: ${e.message}")
                        if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(e)) {
                            fatalUploadErr = true
                        }
                        false
                    }
                    if (stepOk) {
                        uploaded = true
                        break
                    }
                    if (fatalUploadErr) break
                    if (attempt == 0 && backend.hasNetworkConnection(context)) {
                        kotlinx.coroutines.delay(500L)
                    }
                }
                if (uploaded) {
                    consecutiveMetaUploadFailures = 0
                    resultingRevisions[sk] = now
                } else {
                    uploadFailed = true
                    consecutiveMetaUploadFailures++
                    if (fatalUploadErr || !backend.hasNetworkConnection(context) || consecutiveMetaUploadFailures >= 3) {
                        backendUnreachable.set(true)
                    }
                }
            } else if (currentRemoteRev > 0L) {
                resultingRevisions[sk] = currentRemoteRev
            }
        }

        if (notesToUpsert.isNotEmpty()) {
            noteDao.insertNotes(notesToUpsert)
        }
        if (bookmarksToUpsert.isNotEmpty()) {
            bookmarkDao.insertBookmarks(bookmarksToUpsert)
        }
        runCatching { noteDao.purgeOldDeletedNotes(tombstoneCutoff) }
        runCatching { bookmarkDao.purgeOldDeletedBookmarks(tombstoneCutoff) }

        val metaFullyHealthy = !backendUnreachable.get() && !listFailed && !legacyDownloadError && downloadErrors.isEmpty() && !uploadFailed
        if (targetBookSha1 == null && legacyMigrationAttempted && !legacyDownloadError && !backendUnreachable.get() && !uploadFailed && downloadErrors.isEmpty()) {
            SyncSettingsManager.markLegacyMetaMigrated(context, backend.provider, folder)
        }
        if (targetBookSha1 == null) {
            onMetaRevisionsUpdated?.invoke(resultingRevisions)
            if (metaFullyHealthy) {
                if (clearDirtyFlags) {
                    SyncOutboxManager.markNotesSynced(context, syncStartedAt)
                    SyncOutboxManager.markBookmarksSynced(context, syncStartedAt)
                }
            } else {
                Log.w(
                    TAG,
                    "[${backend.displayName}] Keeping notes/bookmarks dirty flags (unreachable=${backendUnreachable.get()}, listFailed=$listFailed, dlErrors=${downloadErrors.size}, uploadFailed=$uploadFailed)"
                )
            }
        } else if (metaFullyHealthy && clearDirtyFlags) {
            SyncOutboxManager.markBookMetaSynced(context, targetBookSha1, syncStartedAt)
        }
        onHealthResult?.invoke(metaFullyHealthy)

        Log.d(
            TAG,
            "[${backend.displayName}] BookMeta synced (${keysToProcess.size} books): downloaded=$downloadedCount, uploaded=$uploadedCount, healthy=$metaFullyHealthy"
        )
        downloadedCount to uploadedCount
    }

    suspend fun syncNotesWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null
    ): Pair<Int, Int> = syncBookMetaWithBackend(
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
    ): Pair<Int, Int> = syncBookMetaWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1
    )

    internal fun parseRemoteTimestamp(dateStr: String?): Long {
        if (dateStr.isNullOrBlank()) return 0L
        dateStr.toLongOrNull()?.let { return it }
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss Z"
        )
        for (pattern in patterns) {
            try {
                val sdf = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
                sdf.timeZone = java.util.TimeZone.getTimeZone("UTC")
                val parsed = sdf.parse(dateStr)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
