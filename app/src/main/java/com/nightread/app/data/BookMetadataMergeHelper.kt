package com.nightread.app.data

import android.content.Context
import android.content.SharedPreferences
import java.io.File

internal object BookMetadataMergeHelper {

    fun exportSyncBundle(context: Context, books: List<BookEntity>): SyncBookMetadataBundlePayload {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(BookMetadataSyncStore.PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        var maxTs = prefs.getLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, 0L)
        val editor = prefs.edit()
        var seededPrefs = false

        val items = ArrayList<BookMetadataOverrideSyncPayload>()
        val exportedSyncKeys = HashSet<String>(books.size)
        val exportedSha1s = HashSet<String>(books.size)

        for (book in books) {
            if (book.sha1.isBlank()) continue
            val fn = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
            val syncKey = SyncKeyHelper.getSyncKey(fn, book.sha1)
            if (syncKey.isBlank()) continue

            var metaTs = prefs.getLong(BookMetadataSyncStore.KEY_META_TS_PREFIX + book.sha1, 0L)
            var tagsTs = prefs.getLong(BookMetadataSyncStore.KEY_TAGS_TS_PREFIX + book.sha1, 0L)
            var coverState = prefs.getString(
                BookMetadataSyncStore.KEY_COVER_STATE_PREFIX + book.sha1,
                BookMetadataSyncStore.COVER_STATE_DEFAULT
            ) ?: BookMetadataSyncStore.COVER_STATE_DEFAULT
            var coverHash = prefs.getString(BookMetadataSyncStore.KEY_COVER_HASH_PREFIX + book.sha1, null)
                ?.takeIf { it.isNotBlank() }

            if (coverState == BookMetadataSyncStore.COVER_STATE_DEFAULT &&
                BookMetadataCoverAssetHelper.isCustomCoverPath(book.coverPath)
            ) {
                val computed = book.coverPath?.let { BookMetadataCoverAssetHelper.computeCoverSha1(File(it)) }
                if (!computed.isNullOrBlank()) {
                    coverState = BookMetadataSyncStore.COVER_STATE_CUSTOM
                    coverHash = computed
                    if (metaTs <= 0L) metaTs = now
                    editor.putString(
                        BookMetadataSyncStore.KEY_COVER_STATE_PREFIX + book.sha1,
                        BookMetadataSyncStore.COVER_STATE_CUSTOM
                    )
                        .putString(BookMetadataSyncStore.KEY_COVER_HASH_PREFIX + book.sha1, computed)
                        .putLong(BookMetadataSyncStore.KEY_META_TS_PREFIX + book.sha1, metaTs)
                    seededPrefs = true
                }
            }
            if (coverState == BookMetadataSyncStore.COVER_STATE_CUSTOM &&
                coverHash.isNullOrBlank() &&
                !book.coverPath.isNullOrBlank()
            ) {
                val computed = BookMetadataCoverAssetHelper.computeCoverSha1(File(book.coverPath))
                if (!computed.isNullOrBlank()) {
                    coverHash = computed
                    editor.putString(BookMetadataSyncStore.KEY_COVER_HASH_PREFIX + book.sha1, computed)
                    seededPrefs = true
                }
            }

            val normalizedTags = BookShelvesHelper.formatShelves(BookShelvesHelper.parseShelves(book.tags))
            if (!normalizedTags.isNullOrBlank() && tagsTs <= 0L) {
                tagsTs = now
                editor.putLong(BookMetadataSyncStore.KEY_TAGS_TS_PREFIX + book.sha1, tagsTs)
                seededPrefs = true
            }

            if (metaTs <= 0L && tagsTs <= 0L) continue

            if (metaTs > maxTs) maxTs = metaTs
            if (tagsTs > maxTs) maxTs = tagsTs

            exportedSyncKeys.add(syncKey)
            exportedSha1s.add(book.sha1)

            items.add(
                BookMetadataOverrideSyncPayload(
                    syncKey = syncKey,
                    sha1 = book.sha1,
                    matchTitle = book.title,
                    matchAuthor = book.author,
                    title = if (metaTs > 0L) book.title else null,
                    author = if (metaTs > 0L) book.author else null,
                    series = if (metaTs > 0L) book.series else null,
                    seriesIndex = if (metaTs > 0L && !book.series.isNullOrBlank()) book.seriesIndex else null,
                    language = if (metaTs > 0L) book.language else null,
                    annotation = if (metaTs > 0L) book.annotation else null,
                    coverState = if (metaTs > 0L) coverState else BookMetadataSyncStore.COVER_STATE_DEFAULT,
                    coverHash = if (metaTs > 0L && coverState == BookMetadataSyncStore.COVER_STATE_CUSTOM) coverHash else null,
                    metaUpdatedAt = metaTs,
                    tags = normalizedTags,
                    tagsUpdatedAt = tagsTs
                )
            )
        }

        // Preserve remote overrides for books not present on this device (e.g. progressAndNotesOnly
        // or before a newly added cloud book is downloaded).
        for (cached in readCachedRemoteOverrides(appCtx)) {
            val k = cached.syncKey.ifBlank { cached.sha1 }
            if ((cached.sha1.isNotBlank() && cached.sha1 in exportedSha1s) ||
                (k.isNotBlank() && k in exportedSyncKeys)
            ) {
                continue
            }
            if (cached.metaUpdatedAt <= 0L && cached.tagsUpdatedAt <= 0L) continue
            if (cached.metaUpdatedAt > maxTs) maxTs = cached.metaUpdatedAt
            if (cached.tagsUpdatedAt > maxTs) maxTs = cached.tagsUpdatedAt
            items.add(cached)
        }

        if (seededPrefs) {
            if (maxTs > prefs.getLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, 0L)) {
                editor.putLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, maxTs)
            }
            editor.commit()
        }

        return SyncBookMetadataBundlePayload(
            version = 1,
            lastUpdated = maxTs,
            items = items
        )
    }

    suspend fun mergeRemoteBundle(
        context: Context,
        remote: SyncBookMetadataBundlePayload,
        bookDao: BookDao
    ): BookMetadataSyncStore.MergeResult {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(BookMetadataSyncStore.PREFS_NAME, Context.MODE_PRIVATE)
        val dedupRemote = deduplicatePayloadItems(remote.items)
        saveCachedRemoteOverrides(appCtx, dedupRemote, remote.lastUpdated)

        val localBooks = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
        if (localBooks.isEmpty()) {
            return BookMetadataSyncStore.MergeResult(
                localChanged = false,
                remoteNeedsUpload = false,
                neededCoverDownloads = emptyList()
            )
        }

        val bySha1 = HashMap<String, BookEntity>(localBooks.size)
        val bySyncKey = HashMap<String, BookEntity>(localBooks.size)
        for (book in localBooks) {
            if (book.sha1.isNotBlank()) bySha1[book.sha1] = book
            val fn = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
            val sk = SyncKeyHelper.getSyncKey(fn, book.sha1)
            if (sk.isNotBlank()) bySyncKey[sk] = book
        }
        val dedupIndex = BookDeduplicationIndex(localBooks)

        val booksToUpdate = ArrayList<BookEntity>()
        val editor = prefs.edit()
        val consumedSha1s = HashSet<String>()
        val neededCoverDownloads = ArrayList<BookMetadataSyncStore.NeededCoverDownload>()
        var localChanged = false
        var remoteNeedsUpload = false
        var maxGlobalTs = prefs.getLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, 0L)
        var prefsDirty = false

        for (r in dedupRemote) {
            val matchTitle = r.matchTitle.ifBlank { r.title.orEmpty() }
            val matchAuthor = r.matchAuthor ?: r.author
            val matched = bySha1[r.sha1]
                ?: bySyncKey[r.syncKey]
                ?: if (matchTitle.isNotBlank()) {
                    dedupIndex.findDuplicate(
                        BookEntity(sha1 = r.sha1, title = matchTitle, author = matchAuthor)
                    )?.existing
                } else {
                    null
                }

            if (matched == null) continue
            consumedSha1s.add(matched.sha1)

            val applied = applyOverrideToBook(
                appCtx = appCtx,
                prefs = prefs,
                editor = editor,
                matched = matched,
                remoteItem = r
            )
            if (applied.updatedBook != null) {
                booksToUpdate.add(applied.updatedBook)
                localChanged = true
            }
            if (applied.remoteNeedsUpload) {
                remoteNeedsUpload = true
            }
            if (applied.neededCoverDownload != null) {
                neededCoverDownloads.add(applied.neededCoverDownload)
            }
            if (applied.maxTs > maxGlobalTs) {
                maxGlobalTs = applied.maxTs
            }
            if (applied.prefsModified) {
                prefsDirty = true
            }
        }

        // Check any local edited/shelved books missing from remote
        for (book in localBooks) {
            if (book.sha1 in consumedSha1s) continue
            val localMetaTs = prefs.getLong(BookMetadataSyncStore.KEY_META_TS_PREFIX + book.sha1, 0L)
            val localTagsTs = prefs.getLong(BookMetadataSyncStore.KEY_TAGS_TS_PREFIX + book.sha1, 0L)
            if (localMetaTs > 0L || localTagsTs > 0L || !book.tags.isNullOrBlank() ||
                BookMetadataCoverAssetHelper.isCustomCoverPath(book.coverPath)
            ) {
                remoteNeedsUpload = true
                break
            }
        }

        if (booksToUpdate.isNotEmpty()) {
            booksToUpdate.chunked(200).forEach { chunk ->
                bookDao.updateBooks(chunk)
            }
            booksToUpdate.forEach { ReaderDocumentCache.invalidate(it.sha1) }
        }
        if (prefsDirty || maxGlobalTs > prefs.getLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, 0L)) {
            editor.putLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, maxGlobalTs)
            editor.commit()
        }

        return BookMetadataSyncStore.MergeResult(
            localChanged = localChanged,
            remoteNeedsUpload = remoteNeedsUpload,
            neededCoverDownloads = neededCoverDownloads
        )
    }

    /**
     * Applies any previously synced remote metadata/cover/shelf override to a book right after
     * it is downloaded and inserted into Room (e.g., when a new book arrives from cloud during
     * Stage 5 of SyncOrchestrator or is imported by LibraryScanner).
     */
    suspend fun applyCachedOverrideOnBookReady(
        context: Context,
        book: BookEntity,
        backend: SyncBackend?,
        profileFolder: String?,
        bookDao: BookDao,
        preloadedCachedItems: List<BookMetadataOverrideSyncPayload>? = null
    ): BookEntity {
        val appCtx = context.applicationContext ?: context
        val cachedItems = preloadedCachedItems ?: readCachedRemoteOverrides(appCtx)
        if (cachedItems.isEmpty()) return book

        val fn = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
        val syncKey = SyncKeyHelper.getSyncKey(fn, book.sha1)
        val matchedItem = cachedItems.firstOrNull { item ->
            (book.sha1.isNotBlank() && item.sha1 == book.sha1) ||
                (syncKey.isNotBlank() && item.syncKey == syncKey) ||
                run {
                    val mTitle = item.matchTitle.ifBlank { item.title.orEmpty() }
                    mTitle.isNotBlank() && BookDeduplicator.matchReason(
                        BookEntity(sha1 = item.sha1, title = mTitle, author = item.matchAuthor ?: item.author),
                        book
                    ) != null
                }
        } ?: return book

        val prefs = appCtx.getSharedPreferences(BookMetadataSyncStore.PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val applied = applyOverrideToBook(
            appCtx = appCtx,
            prefs = prefs,
            editor = editor,
            matched = book,
            remoteItem = matchedItem
        )
        var current = applied.updatedBook ?: book
        if (applied.maxTs > prefs.getLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, 0L)) {
            editor.putLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, applied.maxTs)
        }
        if (applied.prefsModified) {
            editor.commit()
        }

        val coverNeed = applied.neededCoverDownload
        if (coverNeed != null && backend != null && !profileFolder.isNullOrBlank()) {
            val downloadedFile = BookMetadataCoverAssetHelper.downloadCustomCoverAsset(
                context = appCtx,
                backend = backend,
                profileFolder = profileFolder,
                bookSha1 = coverNeed.bookSha1,
                coverHash = coverNeed.coverHash
            )
            if (downloadedFile != null) {
                current = current.copy(coverPath = downloadedFile.absolutePath)
                bookDao.updateBook(current)
                ReaderDocumentCache.invalidate(current.sha1)
                return current
            } else {
                // Allow retry on future sync if downloading the custom cover asset failed now.
                BookMetadataSyncStore.resetMetaTimestampForCoverRetry(appCtx, current.sha1)
            }
        } else if (coverNeed != null) {
            // Applied without a sync backend (e.g. LibraryScanner): keep cover downloadable on next sync.
            BookMetadataSyncStore.resetMetaTimestampForCoverRetry(appCtx, current.sha1)
        }

        if (applied.updatedBook != null) {
            bookDao.updateBook(current)
            ReaderDocumentCache.invalidate(current.sha1)
        }
        return current
    }

    fun readCachedRemoteOverrides(context: Context): List<BookMetadataOverrideSyncPayload> {
        val prefs = context.getSharedPreferences(BookMetadataSyncStore.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(BookMetadataSyncStore.KEY_REMOTE_OVERRIDES_CACHE, null)
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val adapter = YandexDiskManager.moshi.adapter(SyncBookMetadataBundlePayload::class.java)
            adapter.fromJson(raw)?.items.orEmpty()
        }.getOrDefault(emptyList())
    }

    private data class SingleApplyResult(
        val updatedBook: BookEntity?,
        val remoteNeedsUpload: Boolean,
        val neededCoverDownload: BookMetadataSyncStore.NeededCoverDownload?,
        val maxTs: Long,
        val prefsModified: Boolean
    )

    private fun applyOverrideToBook(
        appCtx: Context,
        prefs: SharedPreferences,
        editor: SharedPreferences.Editor,
        matched: BookEntity,
        remoteItem: BookMetadataOverrideSyncPayload
    ): SingleApplyResult {
        val localMetaTs = prefs.getLong(BookMetadataSyncStore.KEY_META_TS_PREFIX + matched.sha1, 0L)
        val localTagsTs = prefs.getLong(BookMetadataSyncStore.KEY_TAGS_TS_PREFIX + matched.sha1, 0L)

        var working = matched
        var changed = false
        var remoteNeedsUpload = false
        var neededCover: BookMetadataSyncStore.NeededCoverDownload? = null
        var maxTs = 0L
        var prefsModified = false

        // 1. Metadata + Cover LWW
        if (remoteItem.metaUpdatedAt > localMetaTs && remoteItem.metaUpdatedAt > 0L) {
            val nextTitle = remoteItem.title?.takeIf { it.isNotBlank() } ?: working.title
            val nextAuthor = remoteItem.author ?: working.author
            val nextSeries = remoteItem.series?.takeIf { it.isNotBlank() }
            val nextSeriesIndex = if (nextSeries != null) remoteItem.seriesIndex?.takeIf { it > 0 } else null
            val nextLanguage = remoteItem.language?.takeIf { it.isNotBlank() } ?: working.language
            val nextAnnotation = remoteItem.annotation?.takeIf { it.isNotBlank() }

            var nextCoverPath = working.coverPath
            when (remoteItem.coverState) {
                BookMetadataSyncStore.COVER_STATE_CLEARED -> {
                    if (working.coverPath != null) {
                        BookMetadataCoverAssetHelper.deleteCoverFilesForSha1(appCtx, working.sha1, working.coverPath)
                        nextCoverPath = null
                    }
                    editor.putString(
                        BookMetadataSyncStore.KEY_COVER_STATE_PREFIX + working.sha1,
                        BookMetadataSyncStore.COVER_STATE_CLEARED
                    )
                    editor.remove(BookMetadataSyncStore.KEY_COVER_HASH_PREFIX + working.sha1)
                    prefsModified = true
                }
                BookMetadataSyncStore.COVER_STATE_CUSTOM -> {
                    val hash = remoteItem.coverHash?.takeIf { it.isNotBlank() }
                    if (hash != null) {
                        val existingCustom = BookMetadataCoverAssetHelper.findLocalCustomCover(appCtx, working.sha1, hash)
                        if (existingCustom != null) {
                            nextCoverPath = existingCustom.absolutePath
                        } else {
                            neededCover = BookMetadataSyncStore.NeededCoverDownload(working.sha1, hash)
                        }
                        editor.putString(
                            BookMetadataSyncStore.KEY_COVER_STATE_PREFIX + working.sha1,
                            BookMetadataSyncStore.COVER_STATE_CUSTOM
                        )
                        editor.putString(BookMetadataSyncStore.KEY_COVER_HASH_PREFIX + working.sha1, hash)
                        prefsModified = true
                    }
                }
                else -> {
                    editor.putString(
                        BookMetadataSyncStore.KEY_COVER_STATE_PREFIX + working.sha1,
                        BookMetadataSyncStore.COVER_STATE_DEFAULT
                    )
                    editor.remove(BookMetadataSyncStore.KEY_COVER_HASH_PREFIX + working.sha1)
                    prefsModified = true
                }
            }

            if (nextTitle != working.title ||
                nextAuthor != working.author ||
                nextSeries != working.series ||
                nextSeriesIndex != working.seriesIndex ||
                nextLanguage != working.language ||
                nextAnnotation != working.annotation ||
                nextCoverPath != working.coverPath
            ) {
                working = working.copy(
                    title = nextTitle,
                    author = nextAuthor,
                    series = nextSeries,
                    seriesIndex = nextSeriesIndex,
                    language = nextLanguage,
                    annotation = nextAnnotation,
                    coverPath = nextCoverPath
                )
                changed = true
            }
            editor.putLong(BookMetadataSyncStore.KEY_META_TS_PREFIX + working.sha1, remoteItem.metaUpdatedAt)
            prefsModified = true
            if (remoteItem.metaUpdatedAt > maxTs) maxTs = remoteItem.metaUpdatedAt
        } else if (localMetaTs > remoteItem.metaUpdatedAt) {
            remoteNeedsUpload = true
        } else if (remoteItem.metaUpdatedAt > 0L && remoteItem.coverState == BookMetadataSyncStore.COVER_STATE_CUSTOM) {
            val hash = remoteItem.coverHash?.takeIf { it.isNotBlank() }
            if (hash != null && BookMetadataCoverAssetHelper.findLocalCustomCover(appCtx, working.sha1, hash) == null) {
                neededCover = BookMetadataSyncStore.NeededCoverDownload(working.sha1, hash)
            }
        }

        // 2. Shelves / Tags LWW (with first-sync safety union)
        val normalizedRemoteTags = BookShelvesHelper.formatShelves(BookShelvesHelper.parseShelves(remoteItem.tags))
        val normalizedLocalTags = BookShelvesHelper.formatShelves(BookShelvesHelper.parseShelves(working.tags))
        if (remoteItem.tagsUpdatedAt > localTagsTs && remoteItem.tagsUpdatedAt > 0L) {
            if (localTagsTs == 0L && !normalizedLocalTags.isNullOrBlank()) {
                val mergedTags = BookShelvesHelper.formatShelves(
                    BookShelvesHelper.parseShelves(normalizedLocalTags) +
                        BookShelvesHelper.parseShelves(normalizedRemoteTags)
                )
                if (mergedTags != working.tags) {
                    working = working.copy(tags = mergedTags)
                    changed = true
                }
                val resolvedTs = if (mergedTags != normalizedRemoteTags) {
                    remoteNeedsUpload = true
                    maxOf(remoteItem.tagsUpdatedAt, System.currentTimeMillis())
                } else {
                    remoteItem.tagsUpdatedAt
                }
                editor.putLong(BookMetadataSyncStore.KEY_TAGS_TS_PREFIX + working.sha1, resolvedTs)
                prefsModified = true
                if (resolvedTs > maxTs) maxTs = resolvedTs
            } else {
                if (normalizedRemoteTags != working.tags) {
                    working = working.copy(tags = normalizedRemoteTags)
                    changed = true
                }
                editor.putLong(BookMetadataSyncStore.KEY_TAGS_TS_PREFIX + working.sha1, remoteItem.tagsUpdatedAt)
                prefsModified = true
                if (remoteItem.tagsUpdatedAt > maxTs) maxTs = remoteItem.tagsUpdatedAt
            }
        } else if (localTagsTs > remoteItem.tagsUpdatedAt ||
            (!normalizedLocalTags.isNullOrBlank() && remoteItem.tagsUpdatedAt == 0L)
        ) {
            remoteNeedsUpload = true
        }

        return SingleApplyResult(
            updatedBook = if (changed) working else null,
            remoteNeedsUpload = remoteNeedsUpload,
            neededCoverDownload = neededCover,
            maxTs = maxTs,
            prefsModified = prefsModified
        )
    }

    private fun deduplicatePayloadItems(
        items: List<BookMetadataOverrideSyncPayload>
    ): List<BookMetadataOverrideSyncPayload> {
        val byKey = LinkedHashMap<String, BookMetadataOverrideSyncPayload>()
        for (item in items) {
            val key = item.syncKey.ifBlank { item.sha1 }
            if (key.isBlank()) continue
            val prev = byKey[key]
            if (prev == null) {
                byKey[key] = item
            } else {
                val useNewMeta = item.metaUpdatedAt > prev.metaUpdatedAt
                val useNewTags = item.tagsUpdatedAt > prev.tagsUpdatedAt
                byKey[key] = BookMetadataOverrideSyncPayload(
                    syncKey = prev.syncKey.ifBlank { item.syncKey },
                    sha1 = item.sha1.ifBlank { prev.sha1 },
                    matchTitle = if (useNewMeta && !item.matchTitle.isBlank()) item.matchTitle else prev.matchTitle.ifBlank { item.matchTitle },
                    matchAuthor = if (useNewMeta && !item.matchAuthor.isNullOrBlank()) item.matchAuthor else prev.matchAuthor ?: item.matchAuthor,
                    title = if (useNewMeta) item.title else prev.title,
                    author = if (useNewMeta) item.author else prev.author,
                    series = if (useNewMeta) item.series else prev.series,
                    seriesIndex = if (useNewMeta) item.seriesIndex else prev.seriesIndex,
                    language = if (useNewMeta) item.language else prev.language,
                    annotation = if (useNewMeta) item.annotation else prev.annotation,
                    coverState = if (useNewMeta) item.coverState else prev.coverState,
                    coverHash = if (useNewMeta) item.coverHash else prev.coverHash,
                    metaUpdatedAt = maxOf(prev.metaUpdatedAt, item.metaUpdatedAt),
                    tags = if (useNewTags) item.tags else prev.tags,
                    tagsUpdatedAt = maxOf(prev.tagsUpdatedAt, item.tagsUpdatedAt)
                )
            }
        }
        return byKey.values.toList()
    }

    private fun saveCachedRemoteOverrides(
        context: Context,
        items: List<BookMetadataOverrideSyncPayload>,
        lastUpdated: Long
    ) {
        val existing = readCachedRemoteOverrides(context)
        val merged = deduplicatePayloadItems(existing + items)
        val prefs = context.getSharedPreferences(BookMetadataSyncStore.PREFS_NAME, Context.MODE_PRIVATE)
        val adapter = YandexDiskManager.moshi.adapter(SyncBookMetadataBundlePayload::class.java)
        val bundle = SyncBookMetadataBundlePayload(
            version = 1,
            lastUpdated = maxOf(lastUpdated, prefs.getLong(BookMetadataSyncStore.KEY_GLOBAL_UPDATED_AT, 0L)),
            items = merged
        )
        prefs.edit().putString(BookMetadataSyncStore.KEY_REMOTE_OVERRIDES_CACHE, adapter.toJson(bundle)).commit()
    }
}
