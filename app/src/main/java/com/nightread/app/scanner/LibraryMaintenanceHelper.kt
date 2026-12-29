package com.nightread.app.scanner

import android.content.Context
import android.util.Log
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookCache
import com.nightread.app.data.BookCacheCleaner
import com.nightread.app.data.BookDao
import com.nightread.app.data.BookDeduplicationIndex
import com.nightread.app.data.BookDeduplicator
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookFormatHelper
import com.nightread.app.data.BookMaintenanceRow
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.BookSeriesBackfillUpdate
import com.nightread.app.data.SeriesRecognitionEngine
import com.nightread.app.scanner.processors.BookCoverBackfillHelper
import com.nightread.app.scanner.processors.ZipProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal object LibraryMaintenanceHelper {
    private const val TAG = "LibraryScanner"
    private const val AUTO_SERIES_BACKFILL_VERSION = 2

    /**
     * Fast, silent startup cleanup that removes previously imported .txt files,
     * non-book files (e.g., CMakeLists, README, LICENSE), and .zip archives without e-books.
     */
    suspend fun quickCleanupInvalidEntries(
        context: Context,
        bookDao: BookDao,
        scanPrefs: ScannerPreferences,
        isBackfillingSeries: AtomicBoolean
    ): Int = withContext(Dispatchers.IO) {
        try {
            val allBooks = try { bookDao.getBooksForMaintenance() } catch (_: Throwable) { emptyList() }
            if (allBooks.isEmpty()) return@withContext 0

            val invalidSha1s = mutableListOf<String>()
            for (book in allBooks) {
                if (isInvalidLibraryEntry(book.filePath, book.fileSize, book.title, book.author)) {
                    invalidSha1s.add(book.sha1)
                }
            }

            if (invalidSha1s.isNotEmpty()) {
                invalidSha1s.chunked(200).forEach { chunk ->
                    try {
                        bookDao.deleteBooksBySha1s(chunk)
                    } catch (e: Throwable) {
                        Log.w(TAG, "Failed deleting invalid startup entries", e)
                    }
                }
                Log.d(TAG, "Quick startup cleanup removed ${invalidSha1s.size} invalid entries")
            }
            backfillAutoSeriesForExistingBooks(
                context = context,
                bookDao = bookDao,
                scanPrefs = scanPrefs,
                isBackfillingSeries = isBackfillingSeries,
                force = false
            )
            val mergedDuplicates = deduplicateExistingLibrary(context, bookDao, scanPrefs)
            val invalidSet = invalidSha1s.toHashSet()
            val activeSha1s = allBooks.asSequence()
                .map { it.sha1 }
                .filterTo(HashSet()) { it !in invalidSet }
            BookCacheCleaner.cleanupOrphanedBookCaches(context, activeSha1s)
            invalidSha1s.size + mergedDuplicates
        } catch (e: Throwable) {
            Log.e(TAG, "Error during quickCleanupInvalidEntries", e)
            0
        }
    }

    /**
     * Тихий фоновый доразбор серий и номеров книг у уже добавленных в базу записей
     * с пустыми series или seriesIndex. Не затрагивает прогресс чтения и файлы.
     */
    suspend fun backfillAutoSeriesForExistingBooks(
        context: Context,
        bookDao: BookDao,
        scanPrefs: ScannerPreferences,
        isBackfillingSeries: AtomicBoolean,
        force: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        if (!force && scanPrefs.getAutoSeriesBackfillVersion() >= AUTO_SERIES_BACKFILL_VERSION) {
            return@withContext 0
        }
        if (!isBackfillingSeries.compareAndSet(false, true)) {
            return@withContext 0
        }
        try {
            val candidates = try {
                bookDao.getBooksNeedingSeriesBackfill()
            } catch (e: Throwable) {
                Log.w(TAG, "Failed querying books needing series backfill", e)
                return@withContext 0
            }
            if (candidates.isEmpty()) {
                scanPrefs.setAutoSeriesBackfillVersion(AUTO_SERIES_BACKFILL_VERSION)
                return@withContext 0
            }

            val updates = ArrayList<BookSeriesBackfillUpdate>()
            for (row in candidates) {
                if (BookMetadataSyncStore.getBookMetaUpdatedAt(context, row.sha1) > 0L) {
                    continue
                }
                val resolved = SeriesRecognitionEngine.resolveMissingSeries(
                    title = row.title,
                    filePath = row.filePath,
                    existingSeries = row.series,
                    existingSeriesIndex = row.seriesIndex
                ) ?: continue

                if (resolved.series != row.series || resolved.seriesIndex != row.seriesIndex) {
                    updates.add(
                        BookSeriesBackfillUpdate(
                            sha1 = row.sha1,
                            series = resolved.series,
                            seriesIndex = resolved.seriesIndex
                        )
                    )
                }
            }

            if (updates.isNotEmpty()) {
                updates.chunked(200).forEach { chunk ->
                    bookDao.applySeriesBackfillBatch(chunk)
                }
                Log.d(TAG, "Auto-series backfill updated ${updates.size} existing books")
            }
            scanPrefs.setAutoSeriesBackfillVersion(AUTO_SERIES_BACKFILL_VERSION)
            updates.size
        } catch (e: Throwable) {
            Log.e(TAG, "Error during backfillAutoSeriesForExistingBooks", e)
            0
        } finally {
            isBackfillingSeries.set(false)
        }
    }

    /**
     * Безопасно объединяет уже существующие дубликаты в Room БД (разные SHA-1 / разные папки,
     * но одинаковые книга + автор / серия+номер / аннотация / размер+имя файла).
     * Физические файлы на устройстве НЕ удаляются; прогресс чтения, избранное и обложки сохраняются.
     */
    suspend fun deduplicateExistingLibrary(
        context: Context,
        bookDao: BookDao,
        scanPrefs: ScannerPreferences
    ): Int = withContext(Dispatchers.IO) {
        try {
            val allBooks = try { bookDao.getAllBooksSync() } catch (_: Throwable) { emptyList() }
            if (allBooks.size < 2) return@withContext 0

            // Сортируем по ценности записи: сначала книги с прогрессом чтения, избранные, с существующим файлом и обложкой
            val prioritized = allBooks.sortedWith(
                compareByDescending<BookEntity> { BookDeduplicator.survivorScore(it) }
                    .thenByDescending { it.lastReadTime }
                    .thenBy { it.dateAdded }
            )

            val index = BookDeduplicationIndex()
            val survivorsToUpdate = LinkedHashMap<String, BookEntity>()
            val duplicateSha1sToDelete = ArrayList<String>()
            val skippedFileSignatures = ArrayList<String>()
            val duplicateCacheEntries = ArrayList<BookCache>()

            for (book in prioritized) {
                val match = index.findDuplicate(book)
                if (match != null && match.existing.sha1 != book.sha1) {
                    val currentSurvivor = survivorsToUpdate[match.existing.sha1] ?: match.existing
                    val merged = BookDeduplicator.mergeDuplicate(currentSurvivor, book)
                    if (merged != currentSurvivor) {
                        survivorsToUpdate[merged.sha1] = merged
                        index.addOrUpdate(merged)
                    }
                    duplicateSha1sToDelete.add(book.sha1)

                    // Запоминаем путь дубликата, чтобы инкрементальное сканирование не парсило его снова
                    val dupPath = book.filePath
                    if (!dupPath.isNullOrBlank() && dupPath != merged.filePath) {
                        try {
                            val f = File(dupPath)
                            if (f.exists() && f.isFile) {
                                val size = f.length()
                                val mod = f.lastModified()
                                skippedFileSignatures.add("${LibraryFileDiscoveryHelper.normalizePathFast(f.absolutePath)}|$size|$mod")
                                duplicateCacheEntries.add(
                                    BookCache(
                                        path = f.absolutePath,
                                        fingerprint = book.sha1,
                                        textHash = null,
                                        author = book.author ?: "Неизвестен",
                                        title = book.title,
                                        fileSize = size,
                                        lastScanned = System.currentTimeMillis(),
                                        format = f.extension.lowercase()
                                    )
                                )
                            }
                        } catch (e: Throwable) {
                            Log.w(TAG, "Failed recording deduplicated book in cache: ${book.filePath}", e)
                        }
                    }
                    Log.d(
                        TAG,
                        "Deduplicating DB entry (${match.reason}): removing '${book.title}' (${book.sha1}, ${book.filePath}), keeping '${merged.title}' (${merged.sha1}, ${merged.filePath})"
                    )
                } else {
                    index.addOrUpdate(book)
                }
            }

            if (survivorsToUpdate.isNotEmpty() || duplicateSha1sToDelete.isNotEmpty()) {
                try {
                    bookDao.applyDeduplicationBatch(
                        survivorsToUpdate = survivorsToUpdate.values.toList(),
                        duplicateSha1sToDelete = duplicateSha1sToDelete
                    )
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed applying deduplication batch, falling back to individual ops", e)
                    for (updated in survivorsToUpdate.values) {
                        try {
                            bookDao.updateBook(updated)
                        } catch (inner: Throwable) {
                            Log.w(TAG, "Failed updating deduplicated survivor ${updated.sha1}", inner)
                        }
                    }
                    duplicateSha1sToDelete.chunked(200).forEach { chunk ->
                        try {
                            bookDao.deleteBooksBySha1s(chunk)
                        } catch (inner: Throwable) {
                            Log.w(TAG, "Failed deleting duplicate DB entries", inner)
                        }
                    }
                }
            }

            if (duplicateSha1sToDelete.isNotEmpty()) {
                if (skippedFileSignatures.isNotEmpty()) {
                    scanPrefs.addDuplicateSkippedEntries(skippedFileSignatures)
                }
                if (duplicateCacheEntries.isNotEmpty()) {
                    try {
                        val cacheDao = AppDatabase.getDatabase(context).bookCacheDao()
                        duplicateCacheEntries.chunked(500).forEach { chunk ->
                            cacheDao.insertAll(chunk)
                        }
                    } catch (e: Throwable) {
                        Log.w(TAG, "Failed persisting deduplicated files in book_cache", e)
                    }
                }
                Log.d(TAG, "Existing library deduplication merged and removed ${duplicateSha1sToDelete.size} duplicate rows")
            }

            duplicateSha1sToDelete.size
        } catch (e: Throwable) {
            Log.e(TAG, "Error during deduplicateExistingLibrary", e)
            0
        }
    }

    /**
     * Cleans up previously imported .txt entries and bookless .zip archives from the DB,
     * and backfills missing or purged covers for existing books using the improved extractors.
     */
    suspend fun cleanupInvalidEntriesAndBackfillCovers(
        context: Context,
        bookDao: BookDao,
        scanPrefs: ScannerPreferences,
        progressManager: ProgressManager,
        isScanning: AtomicBoolean,
        isBackfillingSeries: AtomicBoolean,
        parallelWorkers: Int
    ): Int {
        val repairedCovers = AtomicInteger(0)
        try {
            backfillAutoSeriesForExistingBooks(
                context = context,
                bookDao = bookDao,
                scanPrefs = scanPrefs,
                isBackfillingSeries = isBackfillingSeries,
                force = true
            )
            deduplicateExistingLibrary(context, bookDao, scanPrefs)
            val allBooks = withContext(Dispatchers.IO) {
                try { bookDao.getBooksForMaintenance() } catch (_: Throwable) { emptyList() }
            }
            if (allBooks.isEmpty()) return 0

            val checkedNoCover = scanPrefs.getCheckedNoCoverSha1s()
            val invalidSha1s = mutableListOf<String>()
            val booksNeedingCovers = mutableListOf<BookMaintenanceRow>()

            for (book in allBooks) {
                if (!isScanning.get()) break
                val path = book.filePath

                if (isInvalidLibraryEntry(book.filePath, book.fileSize, book.title, book.author)) {
                    invalidSha1s.add(book.sha1)
                    continue
                }

                // Skip books already verified to have no embedded cover or explicitly cleared by the user
                if (book.coverPath.isNullOrBlank() &&
                    (book.sha1 in checkedNoCover ||
                        BookMetadataSyncStore.isCoverExplicitlyCleared(context, book.sha1))
                ) {
                    continue
                }

                val existingCover = book.coverPath
                val needsCover = existingCover.isNullOrBlank() ||
                    existingCover.contains("/cache/") ||
                    try {
                        val cf = File(existingCover)
                        !cf.exists() || cf.length() == 0L
                    } catch (_: Throwable) {
                        true
                    }

                if (needsCover && !path.isNullOrBlank()) {
                    booksNeedingCovers.add(book)
                }
            }

            if (invalidSha1s.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    invalidSha1s.chunked(200).forEach { chunk ->
                        try {
                            bookDao.deleteBooksBySha1s(chunk)
                        } catch (e: Throwable) {
                            Log.w(TAG, "Failed to delete invalid entries", e)
                        }
                    }
                }
                Log.d(TAG, "Cleaned up ${invalidSha1s.size} invalid (.txt / bookless .zip) entries")
            }

            if (booksNeedingCovers.isNotEmpty()) {
                val totalToFix = booksNeedingCovers.size
                val processedCovers = AtomicInteger(0)
                val newlyConfirmedNoCover = Collections.synchronizedList(mutableListOf<String>())
                val coverSemaphore = Semaphore(parallelWorkers.coerceAtMost(4))

                coroutineScope {
                    booksNeedingCovers.map { book ->
                        async(Dispatchers.IO) {
                            coverSemaphore.acquire()
                            try {
                                if (!isScanning.get()) return@async
                                currentCoroutineContext().ensureActive()

                                val path = book.filePath ?: return@async
                                val file = File(path)
                                if (!file.exists() || !file.canRead()) return@async

                                val newCoverPath = withTimeoutOrNull(8_000L) {
                                    BookCoverBackfillHelper.extractCoverForFile(file, book.sha1, context)
                                }
                                if (!newCoverPath.isNullOrBlank()) {
                                    try {
                                        bookDao.updateCoverPath(book.sha1, newCoverPath)
                                        repairedCovers.incrementAndGet()
                                    } catch (e: Throwable) {
                                        Log.w(TAG, "Failed updating coverPath for ${book.sha1}", e)
                                    }
                                } else {
                                    newlyConfirmedNoCover.add(book.sha1)
                                }

                                val done = processedCovers.incrementAndGet()
                                if (done % 5 == 0 || done == totalToFix) {
                                    progressManager.update {
                                        it.copy(
                                            phase = ScanPhase.PROCESSING_BOOKS,
                                            overallProgress = 90 + ((done.toFloat() / totalToFix) * 9).toInt().coerceAtMost(9),
                                            currentFile = "Поиск обложек: $done/$totalToFix"
                                        )
                                    }
                                }
                            } finally {
                                coverSemaphore.release()
                            }
                        }
                    }.awaitAll()
                }

                if (newlyConfirmedNoCover.isNotEmpty()) {
                    scanPrefs.markCheckedNoCover(newlyConfirmedNoCover)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Error during cleanup/cover backfill", e)
        }
        return repairedCovers.get()
    }

    suspend fun cleanupCache(context: Context) {
        try {
            withContext(Dispatchers.IO) {
                val db = AppDatabase.getDatabase(context)
                val missingPaths = db.bookCacheDao().getAll().mapNotNull { entry ->
                    val rawExists = try { File(entry.path).exists() } catch (_: Throwable) { false }
                    val normPath = LibraryFileDiscoveryHelper.normalizePathFast(entry.path)
                    val normExists = if (normPath != entry.path) {
                        try { File(normPath).exists() } catch (_: Throwable) { false }
                    } else {
                        rawExists
                    }
                    if (!rawExists && !normExists) entry.path else null
                }

                if (missingPaths.isNotEmpty()) {
                    missingPaths.chunked(500).forEach { chunk ->
                        db.bookCacheDao().deleteByPaths(chunk)
                    }
                    Log.d(TAG, "Cache cleanup removed ${missingPaths.size} missing file entries")
                }

                // Clean up stale temp extraction files from interrupted ZIP scans (> 1 hour old)
                val cutoffMs = System.currentTimeMillis() - 60L * 60L * 1000L
                context.cacheDir.listFiles()?.forEach { temp ->
                    val name = temp.name
                    if ((name.startsWith("inner_book_") || name.startsWith("cover_zip_")) &&
                        temp.isFile && temp.lastModified() < cutoffMs
                    ) {
                        runCatching { temp.delete() }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cache cleanup failed", e)
        }
    }

    private fun isInvalidLibraryEntry(
        path: String?,
        fileSize: Long,
        title: String,
        author: String?
    ): Boolean {
        val rawPath = path?.trim().orEmpty()
        val lowerPath = rawPath.lowercase()
        if (lowerPath.isEmpty()) return false

        // Always reject .txt files
        if (lowerPath.endsWith(".txt")) return true

        // Supported e-book extensions
        val hasSupportedExt = lowerPath.endsWith(".fb2") ||
            lowerPath.endsWith(".epub") ||
            lowerPath.endsWith(".fb3") ||
            lowerPath.endsWith(".mobi") ||
            lowerPath.endsWith(".azw") ||
            lowerPath.endsWith(".azw3") ||
            lowerPath.endsWith(".fbz") ||
            lowerPath.endsWith(".fb2.zip") ||
            lowerPath.endsWith(".fb3.zip")

        if (hasSupportedExt) return false

        if (lowerPath.endsWith(".zip")) {
            val file = File(rawPath)
            if (file.exists() && file.canRead()) {
                return !ZipProcessor.hasSupportedBookInside(file)
            }
            // If file is missing or unreadable, still remove obvious previously-imported non-book zips
            val fileName = file.name
            if (!BookFormatHelper.isCloudBookCandidate(fileName, fileSize)) {
                return true
            }
            if (title.trim().lowercase().endsWith(".zip") && BookDeduplicator.isUnknownAuthor(author)) {
                return true
            }
            return false
        }

        // Any other file extension (e.g., CMakeLists.txt, README.md, LICENSE, .xml, .json, extensionless junk)
        return true
    }
}
