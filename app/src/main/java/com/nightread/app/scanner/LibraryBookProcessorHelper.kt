package com.nightread.app.scanner

import android.content.Context
import android.net.Uri
import android.util.Log
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookCache
import com.nightread.app.data.BookDao
import com.nightread.app.data.BookDeduplicationIndex
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookMetadataOverrideSyncPayload
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.LibraryBookFlagSyncPayload
import com.nightread.app.data.LibraryFlagsSyncStore
import com.nightread.app.scanner.processors.BookProcessor
import com.nightread.app.scanner.processors.BookSource
import com.nightread.app.scanner.processors.EpubProcessor
import com.nightread.app.scanner.processors.Fb2Processor
import com.nightread.app.scanner.processors.Fb3Processor
import com.nightread.app.scanner.processors.MobiProcessor
import com.nightread.app.scanner.processors.ZipProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal object LibraryBookProcessorHelper {
    private const val TAG = "LibraryScanner"
    private const val BATCH_SIZE = 24
    private const val MAX_ZIP_SIZE_MB = 25
    internal const val TIMEOUT_PER_BOOK_MS = 15_000L

    private val fb2Processor = Fb2Processor()
    private val epubProcessor = EpubProcessor()
    private val fb3Processor = Fb3Processor()
    private val mobiProcessor = MobiProcessor()
    private val zipProcessor = ZipProcessor()

    suspend fun processBooksInBatches(
        context: Context,
        bookDao: BookDao,
        scanPrefs: ScannerPreferences,
        progressManager: ProgressManager,
        etaCalculator: EtaCalculator,
        memoryMonitor: MemoryMonitor,
        isScanning: AtomicBoolean,
        parallelWorkers: Int,
        books: List<File>,
        silent: Boolean = false
    ): Int {
        val totalBooks = books.size
        var processedCount = 0
        var addedCount = 0
        var skippedCount = 0

        val sortedBooks = books.sortedBy { it.length() }
        val deletedDao = AppDatabase.getDatabase(context).deletedBookDao()
        val deletedSha1s = withContext(Dispatchers.IO) {
            try { deletedDao.getAllDeletedSha1s().toHashSet() } catch (_: Throwable) { emptySet() }
        }
        val deletedPaths = withContext(Dispatchers.IO) {
            try {
                deletedDao.getAllDeletedPaths().map { LibraryFileDiscoveryHelper.normalizePathKey(it) }.toHashSet()
            } catch (_: Throwable) {
                emptySet()
            }
        }
        val sharedDeduplicationIndex = withContext(Dispatchers.IO) {
            try {
                BookDeduplicationIndex(bookDao.getAllBooksSync())
            } catch (_: Throwable) {
                null
            }
        }
        val cachedRemoteOverrides = withContext(Dispatchers.IO) {
            runCatching { BookMetadataSyncStore.loadCachedRemoteOverrides(context) }.getOrDefault(emptyList())
        }
        val cachedRemoteFlags = withContext(Dispatchers.IO) {
            runCatching { LibraryFlagsSyncStore.loadCachedRemoteFlags(context) }.getOrDefault(emptyList())
        }

        sortedBooks.chunked(BATCH_SIZE).forEachIndexed { _, batch ->
            if (!isScanning.get()) {
                throw CancellationException()
            }

            val batchResults = processBookBatch(context, batch, isScanning, parallelWorkers)
            val fileByPath = batch.associateBy { it.absolutePath }
            val allParsedEntities = batchResults.mapNotNull { it.entity }
            val entities = allParsedEntities.filter { entity ->
                val normKey = entity.filePath?.let { LibraryFileDiscoveryHelper.normalizePathKey(it) }
                entity.sha1 !in deletedSha1s && (normKey == null || normKey !in deletedPaths)
            }
            skippedCount += (batch.size - entities.size)

            if (entities.isNotEmpty()) {
                try {
                    val importResult = if (sharedDeduplicationIndex != null) {
                        bookDao.importOrUpdateBooksWithIndex(entities, sharedDeduplicationIndex)
                    } else {
                        bookDao.importOrUpdateBooksWithResult(entities)
                    }
                    addedCount += importResult.addedCount
                    skippedCount += (entities.size - importResult.addedCount).coerceAtLeast(0)

                    if (importResult.addedCount > 0 && (cachedRemoteOverrides.isNotEmpty() || cachedRemoteFlags.isNotEmpty())) {
                        val dupSet = importResult.duplicateFilePaths.mapTo(HashSet()) { LibraryFileDiscoveryHelper.normalizePathKey(it) }
                        for (entity in entities) {
                            val normPath = entity.filePath?.let { LibraryFileDiscoveryHelper.normalizePathKey(it) }
                            if (normPath != null && normPath in dupSet) continue
                            applyCachedRemoteState(
                                context = context,
                                bookDao = bookDao,
                                entity = entity,
                                dedupIndex = sharedDeduplicationIndex,
                                preloadedOverrides = cachedRemoteOverrides,
                                preloadedFlags = cachedRemoteFlags
                            )
                        }
                    }

                    if (importResult.duplicateFilePaths.isNotEmpty()) {
                        val dupSignatures = importResult.duplicateFilePaths.mapNotNull { path ->
                            val f = fileByPath[path] ?: File(path)
                            if (f.exists() && f.isFile) {
                                "${LibraryFileDiscoveryHelper.normalizePathFast(f.absolutePath)}|${f.length()}|${f.lastModified()}"
                            } else {
                                null
                            }
                        }
                        if (dupSignatures.isNotEmpty()) {
                            scanPrefs.addDuplicateSkippedEntries(dupSignatures)
                        }
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Batch importOrUpdateBooksWithResult failed, falling back per book: ${e.message}")
                    val dupSignatures = mutableListOf<String>()
                    for (entity in entities) {
                        try {
                            val isNew = bookDao.importOrUpdateBookReturningIsNew(entity)
                            if (isNew) {
                                addedCount++
                                applyCachedRemoteState(
                                    context = context,
                                    bookDao = bookDao,
                                    entity = entity,
                                    dedupIndex = sharedDeduplicationIndex,
                                    preloadedOverrides = cachedRemoteOverrides,
                                    preloadedFlags = cachedRemoteFlags
                                )
                            } else {
                                skippedCount++
                                entity.filePath?.let { path ->
                                    val f = fileByPath[path] ?: File(path)
                                    if (f.exists() && f.isFile) {
                                        dupSignatures.add("${LibraryFileDiscoveryHelper.normalizePathFast(f.absolutePath)}|${f.length()}|${f.lastModified()}")
                                    }
                                }
                            }
                        } catch (e2: Throwable) {
                            Log.e(TAG, "Failed to import: ${entity.title}", e2)
                            skippedCount++
                        }
                    }
                    if (dupSignatures.isNotEmpty()) {
                        scanPrefs.addDuplicateSkippedEntries(dupSignatures)
                    }
                }
            }

            try {
                updateCache(context, batchResults, batch)
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to update cache", e)
            }

            processedCount += batch.size

            val overallProgress = 25 + ((processedCount.toFloat() / totalBooks) * 70).toInt()

            if (!silent || addedCount > 0) {
                progressManager.update { current ->
                    current.copy(
                        phase = ScanPhase.PROCESSING_BOOKS,
                        phaseProgress = ((processedCount.toFloat() / totalBooks) * 100).toInt(),
                        overallProgress = overallProgress,
                        booksFound = totalBooks,
                        booksProcessed = processedCount,
                        booksAdded = addedCount,
                        booksSkipped = skippedCount,
                        currentFile = batch.lastOrNull()?.name ?: "",
                        eta = etaCalculator.calculate(processedCount, totalBooks),
                        speed = etaCalculator.getSpeed(),
                        memoryUsed = memoryMonitor.getMemoryStatus()
                    )
                }
            }

            if (memoryMonitor.isMemoryLow()) {
                delay(300)
                System.gc()
            }
        }

        return addedCount
    }

    private suspend fun processBookBatch(
        context: Context,
        batch: List<File>,
        isScanning: AtomicBoolean,
        parallelWorkers: Int
    ): List<LibraryScanner.ProcessResult> {
        return coroutineScope {
            val semaphore = Semaphore(parallelWorkers)
            batch.map { file ->
                async(Dispatchers.IO) {
                    semaphore.acquire()
                    try {
                        if (!isScanning.get()) return@async LibraryScanner.ProcessResult.Skipped
                        currentCoroutineContext().ensureActive()
                        val result = withTimeoutOrNull(TIMEOUT_PER_BOOK_MS) {
                            processBook(context, file)
                        }
                        result ?: LibraryScanner.ProcessResult.Skipped
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.e(TAG, "Error processing ${file.name}", e)
                        LibraryScanner.ProcessResult.Error(null, Exception(e))
                    } finally {
                        semaphore.release()
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun processBook(context: Context, file: File): LibraryScanner.ProcessResult {
        return try {
            if (!file.exists() || !file.canRead()) {
                return LibraryScanner.ProcessResult.Skipped
            }

            val fileSize = file.length()
            if (fileSize <= 0 || fileSize > LibraryFileDiscoveryHelper.MAX_FILE_SIZE_BYTES) {
                return LibraryScanner.ProcessResult.Skipped
            }

            if (file.name.lowercase().endsWith(".zip")) {
                val sizeMB = fileSize / (1024 * 1024)
                if (sizeMB > MAX_ZIP_SIZE_MB) {
                    return LibraryScanner.ProcessResult.Skipped
                }
            }

            val processor = getProcessorForFile(file) ?: return LibraryScanner.ProcessResult.Skipped

            val bookSource = BookSource(
                uri = Uri.fromFile(file),
                name = file.name,
                size = fileSize,
                modified = file.lastModified(),
                realPath = file.absolutePath
            )

            val entity = processor.process(bookSource, context)
            if (entity != null) {
                LibraryScanner.ProcessResult.Success(entity)
            } else {
                LibraryScanner.ProcessResult.Skipped
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.e(TAG, "Security exception: ${file.name}", e)
            LibraryScanner.ProcessResult.Error(exception = e)
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM: ${file.name}", e)
            System.gc()
            LibraryScanner.ProcessResult.Error(exception = Exception(e))
        } catch (e: Throwable) {
            Log.e(TAG, "Error: ${file.name}", e)
            LibraryScanner.ProcessResult.Error(exception = if (e is Exception) e else Exception(e))
        }
    }

    private fun getProcessorForFile(file: File): BookProcessor? {
        val name = file.name.lowercase()
        when {
            name.endsWith(".txt") -> return null
            name.endsWith(".fb2.zip") || name.endsWith(".fbz") -> return zipProcessor
            name.endsWith(".fb2") -> return fb2Processor
            name.endsWith(".epub") -> return epubProcessor
            name.endsWith(".fb3") || name.endsWith(".fb3.zip") -> return fb3Processor
            name.endsWith(".mobi") || name.endsWith(".azw") || name.endsWith(".azw3") -> return mobiProcessor
            name.endsWith(".zip") -> return if (ZipProcessor.hasSupportedBookInside(file)) zipProcessor else null
        }

        return try {
            val headerBytes = ByteArray(1024)
            val readCount = file.inputStream().use { it.read(headerBytes) }
            if (readCount > 0) {
                val headerStr = String(headerBytes, 0, readCount, Charsets.UTF_8).lowercase()
                when {
                    headerStr.contains("<fictionbook") -> fb2Processor
                    headerBytes[0] == 'P'.code.toByte() && headerBytes[1] == 'K'.code.toByte() -> {
                        if (ZipProcessor.hasSupportedBookInside(file)) zipProcessor else null
                    }
                    headerStr.contains("bookmobi") -> mobiProcessor
                    else -> null
                }
            } else {
                null
            }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "Out-of-memory while probing file ${file.name}", e)
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun applyCachedRemoteState(
        context: Context,
        bookDao: BookDao,
        entity: BookEntity,
        dedupIndex: BookDeduplicationIndex? = null,
        preloadedOverrides: List<BookMetadataOverrideSyncPayload>? = null,
        preloadedFlags: List<LibraryBookFlagSyncPayload>? = null
    ) {
        if (preloadedOverrides != null && preloadedOverrides.isEmpty() &&
            preloadedFlags != null && preloadedFlags.isEmpty()
        ) {
            return
        }
        runCatching {
            val stored = if (entity.sha1.isNotBlank()) bookDao.getBookBySha1(entity.sha1) ?: entity else entity
            val metaApplied = BookMetadataSyncStore.applyCachedOverrideOnBookReady(
                context = context,
                book = stored,
                backend = null,
                profileFolder = null,
                bookDao = bookDao,
                preloadedCachedItems = preloadedOverrides
            )
            val fullyApplied = LibraryFlagsSyncStore.applyCachedFlagsOnBookReady(
                context = context,
                book = metaApplied,
                bookDao = bookDao,
                preloadedCachedItems = preloadedFlags
            )
            if (fullyApplied != stored) {
                dedupIndex?.addOrUpdate(fullyApplied)
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed applying cached sync state for '${entity.title}': ${e.message}")
        }
    }

    suspend fun updateCache(
        context: Context,
        results: List<LibraryScanner.ProcessResult>,
        files: List<File>
    ) {
        try {
            val now = System.currentTimeMillis()
            val cacheList = results.zip(files).mapNotNull { (result, file) ->
                if (!file.exists() || !file.isFile) return@mapNotNull null
                val size = file.length()
                val format = file.extension.lowercase()
                when (result) {
                    is LibraryScanner.ProcessResult.Success -> {
                        val entity = result.entity
                        BookCache(
                            path = file.absolutePath,
                            fingerprint = entity.sha1,
                            textHash = null,
                            author = entity.author ?: "Неизвестен",
                            title = entity.title,
                            fileSize = size,
                            lastScanned = now,
                            format = format
                        )
                    }
                    is LibraryScanner.ProcessResult.Skipped -> {
                        BookCache(
                            path = file.absolutePath,
                            fingerprint = "SKIPPED",
                            textHash = null,
                            author = "",
                            title = file.name,
                            fileSize = size,
                            lastScanned = now,
                            format = format
                        )
                    }
                    is LibraryScanner.ProcessResult.Error -> {
                        val ex = result.exception
                        val cause = ex?.cause
                        val isTransient = ex is SecurityException ||
                            ex is OutOfMemoryError ||
                            ex is CancellationException ||
                            cause is SecurityException ||
                            cause is OutOfMemoryError ||
                            cause is CancellationException
                        if (isTransient) {
                            null
                        } else {
                            BookCache(
                                path = file.absolutePath,
                                fingerprint = "ERROR",
                                textHash = null,
                                author = "",
                                title = file.name,
                                fileSize = size,
                                lastScanned = now,
                                format = format
                            )
                        }
                    }
                }
            }

            if (cacheList.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    try {
                        val db = AppDatabase.getDatabase(context)
                        db.bookCacheDao().insertAll(cacheList)
                    } catch (e: Exception) {
                        Log.e(TAG, "DB insert cache failed", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update cache", e)
        }
    }
}
