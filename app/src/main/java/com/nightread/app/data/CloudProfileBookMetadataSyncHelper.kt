package com.nightread.app.data

import android.content.Context
import android.util.Log
import com.nightread.app.data.CloudProfileErrorAndRetryHelper.TransientProfileUploadException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object CloudProfileBookMetadataSyncHelper {
    private const val TAG = "CloudProfileSyncHelper"

    suspend fun syncBookMetadata(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        knownRemoteTs: Long,
        forceUpload: Boolean = false,
        clearDirtyFlags: Boolean = true,
        onNetworkFailure: (() -> Unit)? = null,
        ensureDir: suspend () -> Unit
    ): Long {
        val syncStartedAt = System.currentTimeMillis()
        val localTs = BookMetadataSyncStore.getLastUpdatedAt(context)
        val isDirty = forceUpload || SyncOutboxManager.isBookMetadataDirty(context)
        val bookDao = AppDatabase.getDatabase(context).bookDao()

        // Always fetch book_metadata.json (small JSON): ProgressSyncWorker uploads it
        // without refreshing sync_index.json, so knownRemoteTs can be stale.
        val adapter = YandexDiskManager.moshi.adapter(SyncBookMetadataBundlePayload::class.java)
        val remotePath = backend.normalizePath("$profileFolder/book_metadata.json")

        return when (val res = backend.downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> {
                val remote = runCatching { adapter.fromJson(res.text) }.getOrNull()
                if (remote == null) {
                    val books = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
                    val bundle = BookMetadataSyncStore.exportSyncBundle(context, books)
                    if (bundle.items.isNotEmpty() || isDirty) {
                        ensureDir()
                        val coversOk = uploadPendingCustomCovers(context, backend, profileFolder, books, ensureDir)
                        if (backend.uploadJson(context, remotePath, adapter.toJson(bundle)) && coversOk) {
                            if (clearDirtyFlags) SyncOutboxManager.markBookMetadataSynced(context, syncStartedAt)
                            return bundle.lastUpdated
                        }
                        throw TransientProfileUploadException("Failed uploading book_metadata.json to ${backend.displayName}")
                    }
                    return localTs
                }

                val mergeResult = BookMetadataSyncStore.mergeRemoteBundle(context, remote, bookDao)
                if (mergeResult.neededCoverDownloads.isNotEmpty()) {
                    downloadNeededCovers(
                        context = context,
                        backend = backend,
                        profileFolder = profileFolder,
                        needed = mergeResult.neededCoverDownloads,
                        bookDao = bookDao
                    )
                }

                val books = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
                val hasPendingCovers = BookMetadataSyncStore.collectCoversToUpload(context, books, backend.displayName).isNotEmpty()
                if (mergeResult.remoteNeedsUpload || isDirty || hasPendingCovers) {
                    ensureDir()
                    val coversOk = uploadPendingCustomCovers(context, backend, profileFolder, books, ensureDir)
                    val bundle = BookMetadataSyncStore.exportSyncBundle(context, books)
                    if (backend.uploadJson(context, remotePath, adapter.toJson(bundle)) && coversOk) {
                        if (clearDirtyFlags) SyncOutboxManager.markBookMetadataSynced(context, syncStartedAt)
                        maxOf(BookMetadataSyncStore.getLastUpdatedAt(context), bundle.lastUpdated, remote.lastUpdated)
                    } else {
                        throw TransientProfileUploadException("Failed uploading book_metadata.json to ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markBookMetadataSynced(context, syncStartedAt)
                    maxOf(BookMetadataSyncStore.getLastUpdatedAt(context), remote.lastUpdated)
                }
            }
            is CloudTextResult.NotFound -> {
                val books = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
                val bundle = BookMetadataSyncStore.exportSyncBundle(context, books)
                if (bundle.items.isNotEmpty() || isDirty) {
                    ensureDir()
                    val coversOk = uploadPendingCustomCovers(context, backend, profileFolder, books, ensureDir)
                    if (backend.uploadJson(context, remotePath, adapter.toJson(bundle)) && coversOk) {
                        if (clearDirtyFlags) SyncOutboxManager.markBookMetadataSynced(context, syncStartedAt)
                        bundle.lastUpdated
                    } else {
                        throw TransientProfileUploadException("Failed creating book_metadata.json on ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markBookMetadataSynced(context, syncStartedAt)
                    localTs
                }
            }
            is CloudTextResult.Error -> {
                Log.w(TAG, "[${backend.displayName}] Book metadata download failed: ${res.error.message}")
                if (CloudProfileErrorAndRetryHelper.isFatalAuthOrHostFailure(res.error)) onNetworkFailure?.invoke()
                throw res.error
            }
        }
    }

    private suspend fun uploadPendingCustomCovers(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        books: List<BookEntity>,
        ensureDir: suspend () -> Unit
    ): Boolean {
        val pending = BookMetadataSyncStore.collectCoversToUpload(context, books, backend.displayName)
        if (pending.isEmpty()) return true
        ensureDir()
        val coversFolder = backend.normalizePath("$profileFolder/covers")
        backend.ensureDirectory(context, coversFolder)

        var allOk = true
        for ((coverHash, file) in pending) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            val remoteCoverPath = backend.normalizePath("$coversFolder/$coverHash.jpg")
            val existingMeta = runCatching { backend.getFileMetadata(context, remoteCoverPath) }.getOrNull()
            if (existingMeta != null && (existingMeta.size ?: 0L) > 0L) {
                BookMetadataSyncStore.markCoverUploaded(context, backend.displayName, coverHash)
                continue
            }
            val uploaded = runCatching { backend.uploadFile(context, file, remoteCoverPath) }.getOrDefault(false)
            if (uploaded) {
                BookMetadataSyncStore.markCoverUploaded(context, backend.displayName, coverHash)
            } else {
                allOk = false
                Log.w(TAG, "[${backend.displayName}] Failed uploading custom cover $coverHash.jpg")
            }
        }
        return allOk
    }

    private suspend fun downloadNeededCovers(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        needed: List<BookMetadataSyncStore.NeededCoverDownload>,
        bookDao: BookDao
    ) {
        if (needed.isEmpty()) return
        for (item in needed) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            val targetFile = BookMetadataSyncStore.downloadCustomCoverAsset(
                context = context,
                backend = backend,
                profileFolder = profileFolder,
                bookSha1 = item.bookSha1,
                coverHash = item.coverHash
            )
            if (targetFile != null) {
                runCatching { bookDao.updateCoverPath(item.bookSha1, targetFile.absolutePath) }
                ReaderDocumentCache.invalidate(item.bookSha1)
            } else {
                BookMetadataSyncStore.resetMetaTimestampForCoverRetry(context, item.bookSha1)
            }
        }
    }
}
