package com.nightread.app.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal object SyncFileTransferHelper {
    private const val TAG = "SYNC_ORCHESTRATOR"

    suspend fun executeTransfers(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        syncFolder: String,
        progressFolder: String,
        plan: CloudAnalysisPlan,
        bookDao: BookDao,
        cacheManager: SyncCacheManager,
        progressTracker: SyncProgressTracker,
        localBooksBySha1: Map<String, BookEntity>,
        deletedSha1s: Set<String>,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>,
        readerPrefs: SharedPreferences,
        safeProgressManager: SafeProgressManager,
        priorUploaded: Int,
        priorDownloaded: Int,
        uploadedCount: AtomicInteger,
        downloadedCount: AtomicInteger,
        checkCancellation: suspend () -> Unit
    ) {
        val toUploadBooks = plan.toUploadBooks
        val toDownloadPaths = plan.toDownloadPaths
        val toDeleteCloudBooks = plan.toDeleteCloudBooks

        progressTracker.updateStats(
            toUpload = toUploadBooks.size,
            toDownload = toDownloadPaths.size,
            uploaded = priorUploaded,
            downloaded = priorDownloaded
        )

        Log.d(TAG, "[$providerLabel] To upload: ${toUploadBooks.size}, To download: ${toDownloadPaths.size}, To delete from cloud: ${toDeleteCloudBooks.size}")

        // Удаление удалённых книг из облака (Yandex Диск / WebDAV)
        if (toDeleteCloudBooks.isNotEmpty()) {
            deleteCloudBooks(
                context = context,
                backend = backend,
                providerLabel = providerLabel,
                syncFolder = syncFolder,
                progressFolder = progressFolder,
                toDeleteCloudBooks = toDeleteCloudBooks,
                cacheManager = cacheManager,
                progressTracker = progressTracker,
                checkCancellation = checkCancellation
            )
        }

        // Stage 4: Загрузка на сервер/диск (Upload)
        val uploadFailures = AtomicInteger(0)
        val lastUploadError = AtomicReference<Throwable?>(null)
        if (toUploadBooks.isNotEmpty()) {
            uploadBooks(
                context = context,
                backend = backend,
                providerLabel = providerLabel,
                syncFolder = syncFolder,
                toUploadBooks = toUploadBooks,
                toDownloadCount = toDownloadPaths.size,
                cacheManager = cacheManager,
                progressTracker = progressTracker,
                priorUploaded = priorUploaded,
                priorDownloaded = priorDownloaded,
                uploadedCount = uploadedCount,
                uploadFailures = uploadFailures,
                lastUploadError = lastUploadError,
                checkCancellation = checkCancellation
            )
        }

        progressTracker.clearFileTransfer()

        // Stage 5: Скачивание (Download)
        val downloadFailures = AtomicInteger(0)
        val lastDownloadError = AtomicReference<Throwable?>(null)
        val booksDirectory = getLocalBooksDirectory(context)

        if (toDownloadPaths.isNotEmpty()) {
            downloadBooks(
                context = context,
                backend = backend,
                providerLabel = providerLabel,
                syncFolder = syncFolder,
                progressFolder = progressFolder,
                toDownloadPaths = toDownloadPaths,
                toUploadCount = toUploadBooks.size,
                cloudFileByPath = plan.cloudFileByPath,
                booksDirectory = booksDirectory,
                bookDao = bookDao,
                cacheManager = cacheManager,
                progressTracker = progressTracker,
                localBooksBySha1 = localBooksBySha1,
                deletedSha1s = deletedSha1s,
                cloudProgressMap = cloudProgressMap,
                readerPrefs = readerPrefs,
                safeProgressManager = safeProgressManager,
                priorUploaded = priorUploaded,
                priorDownloaded = priorDownloaded,
                uploadedCount = uploadedCount,
                downloadedCount = downloadedCount,
                downloadFailures = downloadFailures,
                lastDownloadError = lastDownloadError,
                checkCancellation = checkCancellation
            )
        }

        checkCancellation()

        val failedDownloads = downloadFailures.get()
        val failedUploads = uploadFailures.get()
        val allDownloadsFailed = toDownloadPaths.isNotEmpty() && downloadedCount.get() == 0 && failedDownloads >= toDownloadPaths.size
        val allUploadsFailed = toUploadBooks.isNotEmpty() && uploadedCount.get() == 0 && failedUploads >= toUploadBooks.size
        if ((allDownloadsFailed && uploadedCount.get() == 0 && failedUploads == 0) ||
            (allUploadsFailed && downloadedCount.get() == 0 && failedDownloads == 0) ||
            (allDownloadsFailed && allUploadsFailed)
        ) {
            val cause = lastDownloadError.get() ?: lastUploadError.get()
            throw cause ?: IOException("Не удалось обменяться файлами с $providerLabel. Проверьте подключение и авторизацию.")
        }
    }

    private suspend fun deleteCloudBooks(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        syncFolder: String,
        progressFolder: String,
        toDeleteCloudBooks: List<CloudDeletionItem>,
        cacheManager: SyncCacheManager,
        progressTracker: SyncProgressTracker,
        checkCancellation: suspend () -> Unit
    ) {
        checkCancellation()
        progressTracker.startStage("Удаление из облака", toDeleteCloudBooks.size, "Удаление удалённых книг ($providerLabel)...")
        val deleteSemaphore = Semaphore(4)
        coroutineScope {
            val delJobs = toDeleteCloudBooks.map { item ->
                async {
                    deleteSemaphore.withPermit {
                        checkCancellation()
                        try {
                            val deleted = backend.deleteFile(context, item.path)
                            Log.d(TAG, "[$providerLabel] Deleted remote book ${item.fileName} (success=$deleted)")
                            cacheManager.deleteByPath(item.cacheKey)
                            cacheManager.deleteByPath(item.path)

                            val itemSha1 = item.sha1
                            val syncKey = if (!itemSha1.isNullOrEmpty()) {
                                SyncKeyHelper.getSyncKey(item.fileName, itemSha1)
                            } else null

                            if (!syncKey.isNullOrEmpty()) {
                                backend.deleteFile(context, backend.normalizePath("$progressFolder/$syncKey.json"))
                                backend.deleteFile(context, backend.normalizePath("$syncFolder/Meta/$syncKey.json"))
                            }
                            if (!itemSha1.isNullOrEmpty()) {
                                backend.deleteFile(context, backend.normalizePath("$progressFolder/$itemSha1.json"))
                                backend.deleteFile(context, backend.normalizePath("$syncFolder/Meta/$itemSha1.json"))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "[$providerLabel] Failed deleting remote book ${item.fileName}", e)
                        }
                    }
                }
            }
            delJobs.awaitAll()
        }
    }

    private suspend fun uploadBooks(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        syncFolder: String,
        toUploadBooks: List<BookEntity>,
        toDownloadCount: Int,
        cacheManager: SyncCacheManager,
        progressTracker: SyncProgressTracker,
        priorUploaded: Int,
        priorDownloaded: Int,
        uploadedCount: AtomicInteger,
        uploadFailures: AtomicInteger,
        lastUploadError: AtomicReference<Throwable?>,
        checkCancellation: suspend () -> Unit
    ) {
        checkCancellation()
        progressTracker.startStage("Загрузка на диск", toUploadBooks.size, "Загрузка книг ($providerLabel)...")
        val uploadProcessedCount = AtomicInteger(0)
        val uploadSemaphore = Semaphore(8)
        val activeUploadFileToken = AtomicReference<String?>(null)
        coroutineScope {
            val jobs = toUploadBooks.map { book ->
                async {
                    uploadSemaphore.withPermit {
                        checkCancellation()
                        var claimedTokenPath: String? = null
                        try {
                            val localFile = book.filePath?.let { File(it) }
                            val originalName = localFile?.name ?: "${book.title}.fb2"
                            if (localFile != null && localFile.exists()) {
                                val remotePath = backend.normalizePath("$syncFolder/$originalName")
                                val cacheKey = backend.cachePathKey(remotePath)

                                if (activeUploadFileToken.compareAndSet(null, remotePath)) {
                                    claimedTokenPath = remotePath
                                    progressTracker.updateFileTransfer(
                                        fileName = originalName,
                                        bytesTransferred = 0L,
                                        totalBytes = localFile.length()
                                    )
                                }

                                val success = backend.uploadFile(context, localFile, remotePath) { written, total ->
                                    if (activeUploadFileToken.get() == remotePath ||
                                        activeUploadFileToken.compareAndSet(null, remotePath)
                                    ) {
                                        claimedTokenPath = remotePath
                                        progressTracker.updateFileTransfer(
                                            fileName = originalName,
                                            bytesTransferred = written,
                                            totalBytes = total
                                        )
                                    }
                                }
                                if (success) {
                                    uploadedCount.incrementAndGet()
                                    try {
                                        val meta = backend.getFileMetadata(context, remotePath)
                                        val modified = meta?.modified ?: ""
                                        val size = meta?.size ?: localFile.length()
                                        cacheManager.save(book.sha1, cacheKey, modified, size)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Log.e(TAG, "[$providerLabel] Error caching metadata after upload", e)
                                    }
                                } else {
                                    uploadFailures.incrementAndGet()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            uploadFailures.incrementAndGet()
                            lastUploadError.compareAndSet(null, e)
                            SyncErrorHandler.logError("SyncOrchestrator Upload ($providerLabel)", e, true)
                        } finally {
                            claimedTokenPath?.let { tokenPath ->
                                activeUploadFileToken.compareAndSet(tokenPath, null)
                            }
                            val processed = uploadProcessedCount.incrementAndGet()
                            val currentUploaded = priorUploaded + uploadedCount.get()
                            synchronized(progressTracker) {
                                progressTracker.updateProgress(processed, toUploadBooks.size, "Загрузка ($providerLabel): $processed из ${toUploadBooks.size}")
                                progressTracker.updateStats(
                                    toUpload = toUploadBooks.size,
                                    toDownload = toDownloadCount,
                                    uploaded = currentUploaded,
                                    downloaded = priorDownloaded
                                )
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private suspend fun downloadBooks(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        syncFolder: String,
        progressFolder: String,
        toDownloadPaths: List<String>,
        toUploadCount: Int,
        cloudFileByPath: Map<String, ResourceItem>,
        booksDirectory: File,
        bookDao: BookDao,
        cacheManager: SyncCacheManager,
        progressTracker: SyncProgressTracker,
        localBooksBySha1: Map<String, BookEntity>,
        deletedSha1s: Set<String>,
        cloudProgressMap: ConcurrentHashMap<String, BookProgressPayload>,
        readerPrefs: SharedPreferences,
        safeProgressManager: SafeProgressManager,
        priorUploaded: Int,
        priorDownloaded: Int,
        uploadedCount: AtomicInteger,
        downloadedCount: AtomicInteger,
        downloadFailures: AtomicInteger,
        lastDownloadError: AtomicReference<Throwable?>,
        checkCancellation: suspend () -> Unit
    ) {
        checkCancellation()
        progressTracker.startStage("Скачивание с диска", toDownloadPaths.size, "Скачивание книг ($providerLabel)...")
        val downloadProcessedCount = AtomicInteger(0)
        val downloadSemaphore = Semaphore(8)
        val downloadDedupIndex = BookDeduplicationIndex(localBooksBySha1.values)
        val downloadCloudProgressIndex = BookReadingStatus.CloudProgressIndex(cloudProgressMap)
        val dedupMutex = Mutex()
        coroutineScope {
            val jobs = toDownloadPaths.map { remotePath ->
                async {
                    downloadSemaphore.withPermit {
                        checkCancellation()

                        val originalName = File(remotePath).name
                        val cacheKey = backend.cachePathKey(remotePath)
                        val tempFile = File(context.cacheDir, "temp_down_${System.currentTimeMillis()}_${UUID.randomUUID()}_$originalName")
                        try {
                            val success = backend.downloadFile(context, remotePath, tempFile)
                            if (!success || !tempFile.exists()) {
                                downloadFailures.incrementAndGet()
                            } else {
                                val parsed = CloudBookParser.parseDownloadedBook(tempFile, originalName, context)
                                if (parsed == null) {
                                    Log.w(TAG, "[$providerLabel] Skipping downloaded non-book file: $originalName")
                                    try {
                                        val cloudModified = cloudFileByPath[remotePath]?.modified ?: ""
                                        cacheManager.save(CloudFileCache.NON_BOOK_MARKER, cacheKey, cloudModified, tempFile.length())
                                    } catch (_: Exception) {
                                    }
                                    return@withPermit
                                }

                                val finalSha1 = parsed.sha1
                                if (finalSha1 in deletedSha1s) {
                                    Log.d(TAG, "[$providerLabel] Deleting downloaded book from cloud (deleted by user): $originalName ($finalSha1)")
                                    parsed.coverPath?.let { cp ->
                                        runCatching { File(cp).delete() }
                                    }
                                    try {
                                        backend.deleteFile(context, remotePath)
                                        cacheManager.deleteByPath(cacheKey)
                                        cacheManager.deleteByPath(remotePath)
                                        val syncKey = SyncKeyHelper.getSyncKey(originalName, finalSha1)
                                        backend.deleteFile(context, backend.normalizePath("$progressFolder/$syncKey.json"))
                                        backend.deleteFile(context, backend.normalizePath("$progressFolder/$finalSha1.json"))
                                        backend.deleteFile(context, backend.normalizePath("$syncFolder/Meta/$syncKey.json"))
                                        backend.deleteFile(context, backend.normalizePath("$syncFolder/Meta/$finalSha1.json"))
                                    } catch (e: Exception) {
                                        Log.w(TAG, "[$providerLabel] Error deleting remote book for $originalName after parse", e)
                                    }
                                    return@withPermit
                                }

                                val finalTitle = parsed.title
                                val finalAuthor = parsed.author

                                try {
                                    val baseBook = BookEntity(
                                        sha1 = finalSha1,
                                        title = finalTitle,
                                        author = finalAuthor,
                                        category = "Локальные",
                                        filePath = File(booksDirectory, originalName).absolutePath,
                                        series = parsed.series,
                                        seriesIndex = parsed.seriesIndex,
                                        language = parsed.language,
                                        fileSize = tempFile.length(),
                                        review = null,
                                        isFavorite = false,
                                        coverPath = parsed.coverPath,
                                        annotation = parsed.annotation,
                                        coverGradientStart = getRandomGradientStartColor(),
                                        coverGradientEnd = getRandomGradientEndColor()
                                    )
                                    val syncKey = SyncKeyHelper.getSyncKey(originalName, finalSha1)
                                    val cloudProgress = downloadCloudProgressIndex.findMatch(baseBook, syncKey)
                                    val resolvedCloud = if (cloudProgress != null) {
                                        BookReadingStatus.resolveIncomingCloudProgress(baseBook, cloudProgress)
                                    } else {
                                        null
                                    }
                                    val candidateBook = if (resolvedCloud != null) {
                                        baseBook.copy(
                                            currentProgressChar = resolvedCloud.charOffset,
                                            currentPageIndex = resolvedCloud.pageIndex,
                                            totalCharacters = resolvedCloud.totalChars,
                                            lastReadTime = resolvedCloud.lastReadTime
                                        )
                                    } else {
                                        baseBook
                                    }

                                    dedupMutex.withLock {
                                        val dupMatch = downloadDedupIndex.findDuplicate(candidateBook)
                                        val existingValidFile = dupMatch?.existing?.filePath?.let { File(it).exists() } == true

                                        if (dupMatch != null && existingValidFile) {
                                            val merged = BookDeduplicator.mergeDuplicate(
                                                dupMatch.existing,
                                                candidateBook.copy(filePath = dupMatch.existing.filePath)
                                            )
                                            if (merged != dupMatch.existing) {
                                                bookDao.updateBook(merged)
                                                downloadDedupIndex.addOrUpdate(merged)
                                                if (merged.lastReadTime > dupMatch.existing.lastReadTime && BookReadingStatus.hasStartedReading(merged)) {
                                                    readerPrefs.edit()
                                                        .putInt("book_page_${merged.sha1}", merged.currentPageIndex)
                                                        .putInt(SettingsManager.bookCharOffsetKey(merged.sha1), merged.currentProgressChar)
                                                        .putLong("book_last_timestamp_${merged.sha1}", merged.lastReadTime)
                                                        .apply()
                                                    safeProgressManager.saveProgressWithTimestamp(
                                                        bookId = merged.sha1,
                                                        pageIndex = merged.currentPageIndex,
                                                        totalPages = 0,
                                                        textOffset = merged.currentProgressChar,
                                                        timestamp = merged.lastReadTime
                                                    )
                                                }
                                            }
                                            try {
                                                val cloudModified = cloudFileByPath[remotePath]?.modified ?: ""
                                                cacheManager.save(merged.sha1, cacheKey, cloudModified, tempFile.length())
                                            } catch (e: Exception) {
                                                Log.e(TAG, "Error caching duplicate cloud mapping", e)
                                            }
                                        } else {
                                            var localFile = File(booksDirectory, originalName)
                                            if (dupMatch == null && localFile.exists() && localFile.length() > 0L) {
                                                val dotIdx = originalName.lastIndexOf('.')
                                                val uniqueName = if (dotIdx > 0) {
                                                    "${originalName.substring(0, dotIdx)}_${finalSha1.take(6)}${originalName.substring(dotIdx)}"
                                                } else {
                                                    "${originalName}_${finalSha1.take(6)}"
                                                }
                                                localFile = File(booksDirectory, uniqueName)
                                            }
                                            tempFile.copyTo(localFile, overwrite = true)

                                            val newBook = candidateBook.copy(filePath = localFile.absolutePath)
                                            val savedBookRaw = if (dupMatch != null) {
                                                val merged = BookDeduplicator.mergeDuplicate(dupMatch.existing, newBook)
                                                bookDao.updateBook(merged)
                                                downloadDedupIndex.addOrUpdate(merged)
                                                merged
                                            } else {
                                                bookDao.insertBook(newBook)
                                                downloadDedupIndex.addOrUpdate(newBook)
                                                newBook
                                            }
                                            val savedBookMeta = BookMetadataSyncStore.applyCachedOverrideOnBookReady(
                                                context = context,
                                                book = savedBookRaw,
                                                backend = backend,
                                                profileFolder = backend.normalizePath("$syncFolder/Profile"),
                                                bookDao = bookDao
                                            )
                                            val savedBook = LibraryFlagsSyncStore.applyCachedFlagsOnBookReady(
                                                context = context,
                                                book = savedBookMeta,
                                                bookDao = bookDao
                                            )
                                            if (savedBook != savedBookRaw) {
                                                downloadDedupIndex.addOrUpdate(savedBook)
                                            }
                                            val savedSha1 = savedBook.sha1
                                            downloadedCount.incrementAndGet()
                                            if (cloudProgress != null && cloudProgress.history.isNotEmpty()) {
                                                PositionHistoryManager.mergeWithCloudHistory(
                                                    context,
                                                    savedSha1,
                                                    cloudProgress.history
                                                )
                                            }
                                            if (resolvedCloud != null) {
                                                cloudProgress?.anchorSnippet?.takeIf { it.isNotBlank() }?.let { snippet ->
                                                    ReadingPositionAnchorHelper.saveLastAnchorSnippet(
                                                        context,
                                                        savedSha1,
                                                        snippet
                                                    )
                                                }
                                                readerPrefs.edit()
                                                    .putInt("book_page_$savedSha1", resolvedCloud.pageIndex)
                                                    .putInt(SettingsManager.bookCharOffsetKey(savedSha1), resolvedCloud.charOffset)
                                                    .putLong("book_last_timestamp_$savedSha1", resolvedCloud.lastReadTime)
                                                    .apply()
                                                safeProgressManager.saveProgressWithTimestamp(
                                                    bookId = savedSha1,
                                                    pageIndex = resolvedCloud.pageIndex,
                                                    totalPages = 0,
                                                    textOffset = resolvedCloud.charOffset,
                                                    timestamp = resolvedCloud.lastReadTime
                                                )
                                            }
                                            try {
                                                val cloudModified = cloudFileByPath[remotePath]?.modified ?: ""
                                                cacheManager.save(savedSha1, cacheKey, cloudModified, tempFile.length())
                                            } catch (e: Exception) {
                                                Log.e(TAG, "Error caching after download", e)
                                            }
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e(TAG, "Exception creating or inserting BookEntity for $finalTitle", e)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            downloadFailures.incrementAndGet()
                            lastDownloadError.compareAndSet(null, e)
                            SyncErrorHandler.logError("SyncOrchestrator Download ($providerLabel)", e, true)
                        } finally {
                            try {
                                if (tempFile.exists()) tempFile.delete()
                            } catch (_: Exception) {
                            }
                            val processed = downloadProcessedCount.incrementAndGet()
                            val currentDownloaded = priorDownloaded + downloadedCount.get()
                            val currentUploaded = priorUploaded + uploadedCount.get()
                            synchronized(progressTracker) {
                                progressTracker.updateProgress(processed, toDownloadPaths.size, "Скачивание ($providerLabel): $processed из ${toDownloadPaths.size}")
                                progressTracker.updateStats(
                                    toUpload = toUploadCount,
                                    toDownload = toDownloadPaths.size,
                                    uploaded = currentUploaded,
                                    downloaded = currentDownloaded
                                )
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private fun getLocalBooksDirectory(context: Context): File {
        val customUriStr = SyncSettingsManager.getDownloadFolderUri(context)
        if (customUriStr != null) {
            try {
                val uri = Uri.parse(customUriStr)
                val path = SyncSettingsManager.resolveUriToPath(context, uri)
                if (path != null) {
                    val customDir = File(path)
                    if (!customDir.exists()) customDir.mkdirs()
                    if (customDir.exists() && customDir.canWrite()) return customDir
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot write to custom folder: ${e.message}")
            }
        }

        val externalBooksDir = File(Environment.getExternalStorageDirectory(), "Books")
        try {
            if (!externalBooksDir.exists()) externalBooksDir.mkdirs()
            if (externalBooksDir.exists() && externalBooksDir.canWrite()) return externalBooksDir
        } catch (e: Exception) {
            Log.w(TAG, "Cannot write to public Books folder: ${e.message}")
        }

        val extFilesDir = context.getExternalFilesDir("Books")
        if (extFilesDir != null && (extFilesDir.exists() || extFilesDir.mkdirs())) {
            return extFilesDir
        }

        val internalBooksDir = File(context.filesDir, "books")
        if (!internalBooksDir.exists()) internalBooksDir.mkdirs()
        return internalBooksDir
    }

    private fun getRandomGradientStartColor(): String {
        val colors = listOf("#E0A96D", "#D4A373", "#CCA43B", "#C5A880", "#B5838D", "#E5989B")
        return colors.random()
    }

    private fun getRandomGradientEndColor(): String {
        val colors = listOf("#201A15", "#432818", "#3D348B", "#6F4E37", "#582F0E", "#6A4C93")
        return colors.random()
    }
}
