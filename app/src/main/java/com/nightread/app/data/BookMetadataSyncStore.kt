package com.nightread.app.data

import android.content.Context
import java.io.File

/**
 * Tracks per-book timestamps and cover override states so edited book metadata
 * (title, author, series, seriesIndex, language, annotation), custom/cleared covers,
 * and custom shelves (tags) sync across devices via LWW without modifying source book files
 * or changing their SHA-1 identifiers.
 */
object BookMetadataSyncStore {
    internal const val PREFS_NAME = "book_metadata_sync_prefs"
    internal const val KEY_META_TS_PREFIX = "meta_ts_"
    internal const val KEY_TAGS_TS_PREFIX = "tags_ts_"
    internal const val KEY_COVER_STATE_PREFIX = "cover_state_"
    internal const val KEY_COVER_HASH_PREFIX = "cover_hash_"
    internal const val KEY_GLOBAL_UPDATED_AT = "meta_global_updated_at"
    internal const val KEY_REMOTE_OVERRIDES_CACHE = "remote_overrides_cache"
    private const val KEY_UPLOADED_COVERS_PREFIX = "uploaded_covers_"

    const val COVER_STATE_DEFAULT = "default"
    const val COVER_STATE_CUSTOM = "custom"
    const val COVER_STATE_CLEARED = "cleared"

    enum class CoverAction {
        UNCHANGED,
        CUSTOM,
        CLEARED
    }

    data class NeededCoverDownload(
        val bookSha1: String,
        val coverHash: String
    )

    data class MergeResult(
        val localChanged: Boolean,
        val remoteNeedsUpload: Boolean,
        val neededCoverDownloads: List<NeededCoverDownload> = emptyList()
    )

    fun getLastUpdatedAt(context: Context): Long {
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_GLOBAL_UPDATED_AT, 0L)
    }

    fun getBookMetaUpdatedAt(context: Context, sha1: String): Long {
        if (sha1.isBlank()) return 0L
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_META_TS_PREFIX + sha1, 0L)
    }

    fun getBookTagsUpdatedAt(context: Context, sha1: String): Long {
        if (sha1.isBlank()) return 0L
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_TAGS_TS_PREFIX + sha1, 0L)
    }

    fun getCoverState(context: Context, sha1: String): String {
        if (sha1.isBlank()) return COVER_STATE_DEFAULT
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_COVER_STATE_PREFIX + sha1, COVER_STATE_DEFAULT) ?: COVER_STATE_DEFAULT
    }

    fun getCoverHash(context: Context, sha1: String): String? {
        if (sha1.isBlank()) return null
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_COVER_HASH_PREFIX + sha1, null)?.takeIf { it.isNotBlank() }
    }

    fun isCoverExplicitlyCleared(context: Context, sha1: String): Boolean {
        return getCoverState(context, sha1) == COVER_STATE_CLEARED
    }

    fun resetMetaTimestampForCoverRetry(context: Context, sha1: String) {
        if (sha1.isBlank()) return
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_META_TS_PREFIX + sha1).commit()
    }

    fun isCustomCoverPath(path: String?): Boolean =
        BookMetadataCoverAssetHelper.isCustomCoverPath(path)

    fun computeCoverSha1(file: File): String? =
        BookMetadataCoverAssetHelper.computeCoverSha1(file)

    fun findLocalCustomCover(context: Context, sha1: String, coverHash: String): File? =
        BookMetadataCoverAssetHelper.findLocalCustomCover(context, sha1, coverHash)

    fun deleteCoverFilesForSha1(context: Context, sha1: String, currentCoverPath: String? = null) =
        BookMetadataCoverAssetHelper.deleteCoverFilesForSha1(context, sha1, currentCoverPath)

    fun recordMetadataEdit(
        context: Context,
        book: BookEntity,
        coverAction: CoverAction = CoverAction.UNCHANGED,
        timestamp: Long = System.currentTimeMillis()
    ) {
        if (book.sha1.isBlank()) return
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prevGlobal = prefs.getLong(KEY_GLOBAL_UPDATED_AT, 0L)
        val effectiveTs = maxOf(timestamp, prefs.getLong(KEY_META_TS_PREFIX + book.sha1, 0L) + 1L)
        val editor = prefs.edit()
            .putLong(KEY_META_TS_PREFIX + book.sha1, effectiveTs)
            .putLong(KEY_GLOBAL_UPDATED_AT, maxOf(prevGlobal, effectiveTs))

        when (coverAction) {
            CoverAction.CUSTOM -> {
                val coverFile = book.coverPath?.let { File(it) }
                val hash = if (coverFile != null) computeCoverSha1(coverFile) else null
                if (!hash.isNullOrBlank()) {
                    editor.putString(KEY_COVER_STATE_PREFIX + book.sha1, COVER_STATE_CUSTOM)
                    editor.putString(KEY_COVER_HASH_PREFIX + book.sha1, hash)
                }
            }
            CoverAction.CLEARED -> {
                editor.putString(KEY_COVER_STATE_PREFIX + book.sha1, COVER_STATE_CLEARED)
                editor.remove(KEY_COVER_HASH_PREFIX + book.sha1)
            }
            CoverAction.UNCHANGED -> {
                val existingState = prefs.getString(KEY_COVER_STATE_PREFIX + book.sha1, null)
                if (existingState == null && isCustomCoverPath(book.coverPath)) {
                    val hash = book.coverPath?.let { computeCoverSha1(File(it)) }
                    if (!hash.isNullOrBlank()) {
                        editor.putString(KEY_COVER_STATE_PREFIX + book.sha1, COVER_STATE_CUSTOM)
                        editor.putString(KEY_COVER_HASH_PREFIX + book.sha1, hash)
                    }
                }
            }
        }

        editor.commit()
        SyncOutboxManager.markBookMetadataDirty(appCtx, effectiveTs)
        runCatching {
            com.nightread.app.service.ProgressSyncWorker.schedulePendingSync(appCtx, delaySeconds = 3L)
        }
    }

    fun recordTagsChange(
        context: Context,
        sha1: String,
        timestamp: Long = System.currentTimeMillis()
    ) {
        if (sha1.isBlank()) return
        recordBatchTagsChanges(context, listOf(sha1), timestamp)
    }

    fun recordBatchTagsChanges(
        context: Context,
        sha1s: Collection<String>,
        timestamp: Long = System.currentTimeMillis()
    ) {
        if (sha1s.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var maxTs = prefs.getLong(KEY_GLOBAL_UPDATED_AT, 0L)
        var anyRecorded = false
        for (sha1 in sha1s) {
            if (sha1.isBlank()) continue
            val prev = prefs.getLong(KEY_TAGS_TS_PREFIX + sha1, 0L)
            val effectiveTs = maxOf(timestamp, prev + 1L)
            editor.putLong(KEY_TAGS_TS_PREFIX + sha1, effectiveTs)
            if (effectiveTs > maxTs) maxTs = effectiveTs
            anyRecorded = true
        }
        if (!anyRecorded) return
        editor.putLong(KEY_GLOBAL_UPDATED_AT, maxTs)
        editor.commit()
        SyncOutboxManager.markBookMetadataDirty(appCtx, maxTs)
        runCatching {
            com.nightread.app.service.ProgressSyncWorker.schedulePendingSync(appCtx, delaySeconds = 3L)
        }
    }

    fun getUploadedCoverHashes(context: Context, backendName: String): Set<String> {
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_UPLOADED_COVERS_PREFIX + backendName, emptySet())?.toSet() ?: emptySet()
    }

    fun markCoverUploaded(context: Context, backendName: String, coverHash: String) {
        if (backendName.isBlank() || coverHash.isBlank()) return
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_UPLOADED_COVERS_PREFIX + backendName, emptySet())?.toMutableSet()
            ?: mutableSetOf()
        if (current.add(coverHash)) {
            prefs.edit().putStringSet(KEY_UPLOADED_COVERS_PREFIX + backendName, current).commit()
        }
    }

    fun collectCoversToUpload(
        context: Context,
        books: List<BookEntity>,
        backendName: String
    ): List<Pair<String, File>> {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uploaded = getUploadedCoverHashes(appCtx, backendName)
        val result = ArrayList<Pair<String, File>>()
        val seenHashes = HashSet<String>()

        for (book in books) {
            if (book.sha1.isBlank() || book.coverPath.isNullOrBlank()) continue
            val state = prefs.getString(KEY_COVER_STATE_PREFIX + book.sha1, COVER_STATE_DEFAULT)
            val isCustom = state == COVER_STATE_CUSTOM || isCustomCoverPath(book.coverPath)
            if (!isCustom) continue

            val coverFile = File(book.coverPath)
            if (!coverFile.exists() || !coverFile.isFile || coverFile.length() <= 0L) continue

            var hash = prefs.getString(KEY_COVER_HASH_PREFIX + book.sha1, null)
            if (hash.isNullOrBlank()) {
                hash = computeCoverSha1(coverFile)
                if (!hash.isNullOrBlank()) {
                    prefs.edit()
                        .putString(KEY_COVER_STATE_PREFIX + book.sha1, COVER_STATE_CUSTOM)
                        .putString(KEY_COVER_HASH_PREFIX + book.sha1, hash)
                        .commit()
                }
            }
            if (hash.isNullOrBlank()) continue
            if (hash !in uploaded && seenHashes.add(hash)) {
                result.add(hash to coverFile)
            }
        }
        return result
    }

    fun hasPendingLocalCustomCoverDownload(context: Context, books: List<BookEntity>): Boolean {
        val appCtx = context.applicationContext ?: context
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        for (book in books) {
            if (book.sha1.isBlank()) continue
            val state = prefs.getString(KEY_COVER_STATE_PREFIX + book.sha1, COVER_STATE_DEFAULT)
            if (state != COVER_STATE_CUSTOM) continue
            val hash = prefs.getString(KEY_COVER_HASH_PREFIX + book.sha1, null)?.takeIf { it.isNotBlank() } ?: continue
            if (findLocalCustomCover(appCtx, book.sha1, hash) == null) {
                return true
            }
        }
        return false
    }

    fun exportSyncBundle(context: Context, books: List<BookEntity>): SyncBookMetadataBundlePayload =
        BookMetadataMergeHelper.exportSyncBundle(context, books)

    suspend fun mergeRemoteBundle(
        context: Context,
        remote: SyncBookMetadataBundlePayload,
        bookDao: BookDao
    ): MergeResult = BookMetadataMergeHelper.mergeRemoteBundle(context, remote, bookDao)

    internal fun loadCachedRemoteOverrides(context: Context): List<BookMetadataOverrideSyncPayload> =
        BookMetadataMergeHelper.readCachedRemoteOverrides(context.applicationContext ?: context)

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
    ): BookEntity = BookMetadataMergeHelper.applyCachedOverrideOnBookReady(
        context = context,
        book = book,
        backend = backend,
        profileFolder = profileFolder,
        bookDao = bookDao,
        preloadedCachedItems = preloadedCachedItems
    )

    suspend fun downloadCustomCoverAsset(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        bookSha1: String,
        coverHash: String
    ): File? = BookMetadataCoverAssetHelper.downloadCustomCoverAsset(
        context = context,
        backend = backend,
        profileFolder = profileFolder,
        bookSha1 = bookSha1,
        coverHash = coverHash
    )
}
