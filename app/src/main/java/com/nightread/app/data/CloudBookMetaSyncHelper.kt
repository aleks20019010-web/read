package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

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
                localBooksByTitle[book.title.trim().lowercase(Locale.ROOT)] = book
            }
            val fn = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
            val sk = SyncKeyHelper.getSyncKey(fn, book.sha1)
            if (sk.isNotBlank()) localBooksBySyncKey[sk] = book
        }

        fun resolveSyncKey(bookId: String, title: String): String {
            val matched = localBooksBySha1[bookId]
                ?: localBooksByTitle[title.trim().lowercase(Locale.ROOT)]
            val resolvedSha1 = matched?.sha1 ?: bookId
            val effectiveTitle = matched?.title?.ifBlank { title } ?: title
            val fn = matched?.filePath?.let { File(it).name } ?: "${effectiveTitle.ifBlank { "book" }}.fb2"
            return SyncKeyHelper.getSyncKey(fn, resolvedSha1)
        }

        fun resolveLocalSha1(rawBookId: String, title: String, syncKey: String): String {
            return localBooksBySha1[rawBookId]?.sha1
                ?: localBooksBySyncKey[syncKey]?.sha1
                ?: localBooksByTitle[title.trim().lowercase(Locale.ROOT)]?.sha1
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
        val backendUnreachable = AtomicBoolean(false)

        // One-time legacy migration from sync_notes.json & sync_bookmarks.json when running full sync
        val legacyLoadResult = if (targetBookSha1 == null && !SyncSettingsManager.isLegacyMetaMigrated(context, backend.provider, folder)) {
            CloudBookMetaTransferHelper.loadLegacyMetaIfNeeded(
                context = context,
                backend = backend,
                folder = folder,
                deletedNoteKeys = deletedNoteKeys,
                deletedBookmarkKeys = deletedBookmarkKeys,
                backendUnreachable = backendUnreachable,
                resolveSyncKey = ::resolveSyncKey
            )
        } else {
            LegacyMetaLoadResult(
                notesByKey = emptyMap(),
                bookmarksByKey = emptyMap(),
                attempted = false,
                hadError = false
            )
        }
        val legacyNotesByKey = legacyLoadResult.notesByKey
        val legacyBookmarksByKey = legacyLoadResult.bookmarksByKey
        val legacyMigrationAttempted = legacyLoadResult.attempted
        val legacyDownloadError = legacyLoadResult.hadError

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
            val (remoteFiles, failed) = CloudBookMetaTransferHelper.listMetaFilesWithRetry(
                context = context,
                backend = backend,
                metaFolder = metaFolder,
                backendUnreachable = backendUnreachable
            )
            listFailed = failed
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

        val (downloadedBundles, downloadErrors) = CloudBookMetaTransferHelper.downloadMetaBundles(
            context = context,
            backend = backend,
            metaFolder = metaFolder,
            keysToProcess = keysToProcess,
            deletedSha1s = deletedSha1s,
            metaAdapter = metaAdapter,
            backendUnreachable = backendUnreachable,
            onProgress = onProgress
        )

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

            val mergeResult = CloudBookMetaMergeHelper.mergeBookMeta(
                syncKey = sk,
                remoteBundle = remoteBundle,
                localNotes = localNotes,
                localBookmarks = localBookmarks,
                legacyNotes = legacyNotes,
                legacyBookmarks = legacyBookmarks,
                deletedNoteKeys = deletedNoteKeys,
                deletedBookmarkKeys = deletedBookmarkKeys,
                tombstoneCutoff = tombstoneCutoff,
                resolveLocalSha1 = ::resolveLocalSha1
            )
            notesToUpsert.addAll(mergeResult.notesToUpsert)
            bookmarksToUpsert.addAll(mergeResult.bookmarksToUpsert)
            downloadedCount += mergeResult.downloadedCount
            uploadedCount += mergeResult.uploadedCount

            val remoteItemMod = parseRemoteTimestamp(remoteMetaByKey[sk]?.modified)
            val currentRemoteRev = maxOf(remoteItemMod, remoteBundle?.lastUpdated ?: 0L)

            if (mergeResult.bookNeedsUpload || (remoteBundle == null && (mergeResult.mergedNotes.isNotEmpty() || mergeResult.mergedBookmarks.isNotEmpty()))) {
                if (backendUnreachable.get()) {
                    uploadFailed = true
                    continue
                }
                if (!ensuredMetaDir) {
                    val dirOk = CloudBookMetaTransferHelper.ensureMetaDirectoryWithRetry(
                        context = context,
                        backend = backend,
                        folder = folder,
                        metaFolder = metaFolder
                    )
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
                    notes = mergeResult.mergedNotes.values.sortedBy { it.charOffset },
                    bookmarks = mergeResult.mergedBookmarks.values.sortedBy { it.charOffset }
                )
                val metaJson = metaAdapter.toJson(bundle)
                val remoteMetaPath = backend.normalizePath("$metaFolder/$sk.json")
                val (uploaded, fatalUploadErr) = CloudBookMetaTransferHelper.uploadMetaBundleWithRetry(
                    context = context,
                    backend = backend,
                    remoteMetaPath = remoteMetaPath,
                    metaKey = sk,
                    metaJson = metaJson
                )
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
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val parsed = sdf.parse(dateStr)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
