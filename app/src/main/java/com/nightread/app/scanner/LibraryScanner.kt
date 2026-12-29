package com.nightread.app.scanner

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookCache
import com.nightread.app.data.BookDao
import com.nightread.app.data.BookEntity
import com.nightread.app.scanner.processors.ZipProcessor
import com.nightread.app.ui.CustomToast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class LibraryScanner(
    private val context: Context,
    private val bookDao: BookDao
) {
    companion object {
        private const val TAG = "LibraryScanner"
        private const val SCAN_COOLDOWN_MS = 3000L
        private val PARALLEL_WORKERS: Int
            get() = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)

        @Volatile
        private var INSTANCE: LibraryScanner? = null

        fun getInstance(context: Context, bookDao: BookDao): LibraryScanner {
            val appContext = context.applicationContext ?: context
            val current = INSTANCE
            if (current != null && current.context === appContext && current.bookDao === bookDao) {
                return current
            }
            return synchronized(this) {
                val existing = INSTANCE
                if (existing != null && existing.context === appContext && existing.bookDao === bookDao) {
                    existing
                } else {
                    if (existing != null && existing.isScanning) {
                        existing.cancelScanning()
                    }
                    LibraryScanner(appContext, bookDao).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }

    // Состояние
    private val _isScanning = AtomicBoolean(false)
    val isScanning: Boolean get() = _isScanning.get()
    private val isBackfillingSeries = AtomicBoolean(false)

    private var scanJob: Job? = null
    private var lastScanTime = 0L

    // Компоненты
    private val progressManager = ProgressManager()
    private val etaCalculator = EtaCalculator()
    private val memoryMonitor = MemoryMonitor()
    private val scanPrefs = ScannerPreferences(context)

    // Flow для прогресса
    val progress: StateFlow<ScanProgress> = progressManager.progress

    // Корутин скоуп
    private val scannerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun checkForNewBooks(silent: Boolean = true): Job {
        return scanBooks(force = false, silent = silent)
    }

    /**
     * Быстрый импорт одного нового файла без сканирования всей библиотеки.
     * Возвращает true, если книга была успешно добавлена.
     */
    suspend fun importSingleFile(file: File): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!file.exists() || !file.isFile || !file.canRead()) return@withContext false
            if (!LibraryFileDiscoveryHelper.hasSupportedBookExtension(file.name)) return@withContext false

            val normalizedPath = LibraryFileDiscoveryHelper.normalizePathFast(file.absolutePath)
            val normalizedKey = normalizedPath.lowercase()
            val db = AppDatabase.getDatabase(context)
            val deletedDao = db.deletedBookDao()
            val deletedPaths = try {
                deletedDao.getAllDeletedPaths().map { LibraryFileDiscoveryHelper.normalizePathKey(it) }.toHashSet()
            } catch (_: Throwable) {
                emptySet()
            }
            if (normalizedKey in deletedPaths) {
                return@withContext false
            }

            val existingPaths = try {
                bookDao.getAllBookPaths().map { LibraryFileDiscoveryHelper.normalizePathKey(it) }.toHashSet()
            } catch (_: Throwable) {
                emptySet()
            }
            if (normalizedKey in existingPaths) {
                return@withContext false
            }

            if (file.name.lowercase().endsWith(".zip") &&
                !file.name.lowercase().endsWith(".fb2.zip") &&
                !file.name.lowercase().endsWith(".fb3.zip")
            ) {
                if (!ZipProcessor.hasSupportedBookInside(file)) return@withContext false
            }

            val result = withTimeoutOrNull(LibraryBookProcessorHelper.TIMEOUT_PER_BOOK_MS) {
                LibraryBookProcessorHelper.processBook(context, file)
            }
            if (result is ProcessResult.Success) {
                val deletedSha1s = try {
                    deletedDao.getAllDeletedSha1s().toHashSet()
                } catch (_: Throwable) {
                    emptySet()
                }
                if (result.entity.sha1 in deletedSha1s) {
                    return@withContext false
                }
                val isNew = bookDao.importOrUpdateBookReturningIsNew(result.entity)
                LibraryBookProcessorHelper.updateCache(context, listOf(result), listOf(file))
                if (isNew) {
                    LibraryBookProcessorHelper.applyCachedRemoteState(context, bookDao, result.entity)
                    Log.d(TAG, "Fast single-file import succeeded: ${result.entity.title}")
                } else {
                    val dupKey = "${LibraryFileDiscoveryHelper.normalizePathFast(file.absolutePath)}|${file.length()}|${file.lastModified()}"
                    scanPrefs.addDuplicateSkippedEntries(listOf(dupKey))
                    Log.d(TAG, "Fast single-file import skipped duplicate: ${result.entity.title} (${file.absolutePath})")
                }
                return@withContext isNew
            }
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Error in importSingleFile for ${file.name}", e)
            false
        }
    }

    /**
     * Запуск сканирования:
     * - force = false: быстрое инкрементальное сканирование (только новые книги через MediaStore + целевые папки)
     * - force = true: полное сканирование (включая корень хранилища, очистку и дозагрузку отсутствующих обложек)
     * - silent = true: фоновый режим без показа баннера прогресса, пока не найдены новые книги
     */
    suspend fun scanBooks(force: Boolean = false, silent: Boolean = false): Job {
        if (_isScanning.get()) {
            Log.d(TAG, "Scan already in progress")
            return scanJob ?: CompletableDeferred(Unit)
        }

        if (!force) {
            val now = System.currentTimeMillis()
            if (now - lastScanTime < SCAN_COOLDOWN_MS) {
                Log.d(TAG, "Recent scan, skipping")
                return CompletableDeferred(Unit)
            }
        }

        if (!_isScanning.compareAndSet(false, true)) {
            Log.d(TAG, "Scan already in progress")
            return scanJob ?: CompletableDeferred(Unit)
        }
        etaCalculator.reset()

        scanJob = scannerScope.launch {
            try {
                performScan(force = force, silent = silent)
                lastScanTime = System.currentTimeMillis()
                scanPrefs.saveLastScanTime(lastScanTime)
            } catch (e: CancellationException) {
                Log.d(TAG, "Scan cancelled")
                if (!silent) {
                    progressManager.forceUpdate {
                        it.copy(phase = ScanPhase.CANCELLED, overallProgress = 100)
                    }
                }
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Out of memory during scan", e)
                System.gc()
                if (!silent) {
                    try {
                        withContext(Dispatchers.Main) {
                            CustomToast.show(
                                context,
                                "Недостаточно памяти для сканирования",
                                Toast.LENGTH_LONG
                            )
                        }
                    } catch (toastError: Exception) {
                        Log.e(TAG, "Cannot show toast", toastError)
                    }
                    progressManager.forceUpdate {
                        it.copy(
                            phase = ScanPhase.ERROR,
                            overallProgress = 100,
                            currentFile = "Ошибка памяти"
                        )
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Scan error", e)
                if (!silent) {
                    try {
                        withContext(Dispatchers.Main) {
                            CustomToast.show(
                                context,
                                "Ошибка сканирования: ${e.message}",
                                Toast.LENGTH_LONG
                            )
                        }
                    } catch (toastError: Exception) {
                        Log.e(TAG, "Cannot show toast", toastError)
                    }
                    progressManager.forceUpdate {
                        it.copy(
                            phase = ScanPhase.ERROR,
                            overallProgress = 100,
                            currentFile = "Ошибка: ${e.message}"
                        )
                    }
                }
            } finally {
                _isScanning.set(false)
                scanJob = null
                if (force) {
                    try {
                        LibraryMaintenanceHelper.cleanupCache(context)
                    } catch (e: Throwable) {
                        Log.e(TAG, "Error cleaning cache", e)
                    }
                }
            }
        }

        return scanJob ?: CompletableDeferred(Unit)
    }

    private suspend fun performScan(force: Boolean, silent: Boolean) {
        val startTime = System.currentTimeMillis()

        Log.d(TAG, "Starting scan (force=$force, silent=$silent)")

        if (!silent) {
            progressManager.forceUpdate {
                it.copy(
                    phase = ScanPhase.INITIALIZING,
                    overallProgress = 0,
                    currentFile = if (force) "Подготовка полного сканирования..." else "Поиск новых книг..."
                )
            }
        }

        val knownBookDirs = LinkedHashSet<File>()
        val existingPaths = withContext(Dispatchers.IO) {
            try {
                val raw = bookDao.getAllBookPaths()
                val set = HashSet<String>(raw.size * 3)
                for (p in raw) {
                    val norm = LibraryFileDiscoveryHelper.normalizePathFast(p)
                    set.add(p)
                    set.add(norm)
                    set.add(norm.lowercase())
                    if (knownBookDirs.size < 200) {
                        val parent = File(norm).parentFile
                        if (parent != null) knownBookDirs.add(parent)
                    }
                }
                set
            } catch (e: Throwable) {
                Log.e(TAG, "Error getting existing book paths", e)
                HashSet<String>()
            }
        }

        if (force) {
            scanPrefs.clearDuplicateSkippedCache()
        }
        val duplicateSkippedCache = if (force) emptySet<String>() else scanPrefs.getDuplicateSkippedCache()

        val bookCacheByPath = if (force) {
            emptyMap<String, BookCache>()
        } else {
            withContext(Dispatchers.IO) {
                try {
                    val allCached = AppDatabase.getDatabase(context).bookCacheDao().getAll()
                    val map = HashMap<String, BookCache>(allCached.size)
                    for (entry in allCached) {
                        map[LibraryFileDiscoveryHelper.normalizePathKey(entry.path)] = entry
                    }
                    map
                } catch (e: Throwable) {
                    Log.e(TAG, "Error reading book_cache", e)
                    emptyMap<String, BookCache>()
                }
            }
        }

        val discoveredFiles = LibraryFileDiscoveryHelper.scanFilesWithProgress(
            context = context,
            scanPrefs = scanPrefs,
            progressManager = progressManager,
            memoryMonitor = memoryMonitor,
            isScanning = _isScanning,
            fullScan = force,
            silent = silent,
            existingPaths = existingPaths,
            bookCacheByPath = bookCacheByPath,
            knownBookDirs = knownBookDirs
        )
        Log.d(TAG, "Discovered ${discoveredFiles.size} candidate files (existing DB paths: ${existingPaths.size / 3}, cached: ${bookCacheByPath.size})")

        val deletedPathsSet = withContext(Dispatchers.IO) {
            try {
                val rawDeleted = AppDatabase.getDatabase(context).deletedBookDao().getAllDeletedPaths()
                val set = HashSet<String>(rawDeleted.size * 3)
                for (p in rawDeleted) {
                    val norm = LibraryFileDiscoveryHelper.normalizePathFast(p)
                    set.add(p)
                    set.add(norm)
                    set.add(norm.lowercase())
                }
                set
            } catch (_: Throwable) {
                HashSet<String>()
            }
        }

        val booksToProcess = discoveredFiles.filter { file ->
            val path = file.absolutePath
            val norm = LibraryFileDiscoveryHelper.normalizePathFast(path)
            val key = norm.lowercase()
            if (path in existingPaths || norm in existingPaths || key in existingPaths) return@filter false
            if (path in deletedPathsSet || norm in deletedPathsSet || key in deletedPathsSet) return@filter false
            val size = file.length()
            val mod = file.lastModified()
            if (duplicateSkippedCache.isNotEmpty()) {
                val sig = "$norm|$size|$mod"
                val keySig = "$key|$size|$mod"
                if (sig in duplicateSkippedCache || keySig in duplicateSkippedCache) return@filter false
            }
            if (bookCacheByPath.isNotEmpty()) {
                val cached = bookCacheByPath[key]
                if (cached != null && cached.fileSize == size && mod <= cached.lastScanned) {
                    return@filter false
                }
            }
            true
        }

        if (booksToProcess.isEmpty()) {
            val repairedCovers = if (force) {
                LibraryMaintenanceHelper.cleanupInvalidEntriesAndBackfillCovers(
                    context = context,
                    bookDao = bookDao,
                    scanPrefs = scanPrefs,
                    progressManager = progressManager,
                    isScanning = _isScanning,
                    isBackfillingSeries = isBackfillingSeries,
                    parallelWorkers = PARALLEL_WORKERS
                )
            } else {
                0
            }
            val durationMs = System.currentTimeMillis() - startTime
            Log.d(TAG, "No new books found in ${durationMs}ms (force=$force, repairedCovers=$repairedCovers)")

            if (!silent) {
                val statusText = when {
                    repairedCovers > 0 -> "Обновлено обложек: $repairedCovers"
                    discoveredFiles.isEmpty() -> "Книги не найдены на устройстве"
                    else -> "Новых книг нет (всего: ${discoveredFiles.size})"
                }
                progressManager.forceUpdate {
                    it.copy(
                        phase = ScanPhase.COMPLETED,
                        overallProgress = 100,
                        booksFound = discoveredFiles.size,
                        booksAdded = 0,
                        booksSkipped = discoveredFiles.size,
                        eta = statusText
                    )
                }
            }
            try {
                scanPrefs.saveLastScanCount(0)
            } catch (e: Throwable) {
                Log.e(TAG, "Error saving scan count", e)
            }
            return
        }

        if (!silent) {
            progressManager.forceUpdate {
                it.copy(
                    phase = ScanPhase.PROCESSING_BOOKS,
                    overallProgress = 25,
                    booksFound = booksToProcess.size,
                    booksProcessed = 0,
                    booksAdded = 0,
                    currentFile = "Добавление новых книг: ${booksToProcess.size}..."
                )
            }
        }

        val addedCount = LibraryBookProcessorHelper.processBooksInBatches(
            context = context,
            bookDao = bookDao,
            scanPrefs = scanPrefs,
            progressManager = progressManager,
            etaCalculator = etaCalculator,
            memoryMonitor = memoryMonitor,
            isScanning = _isScanning,
            parallelWorkers = PARALLEL_WORKERS,
            books = booksToProcess,
            silent = silent
        )
        val repairedCovers = if (force) {
            LibraryMaintenanceHelper.cleanupInvalidEntriesAndBackfillCovers(
                context = context,
                bookDao = bookDao,
                scanPrefs = scanPrefs,
                progressManager = progressManager,
                isScanning = _isScanning,
                isBackfillingSeries = isBackfillingSeries,
                parallelWorkers = PARALLEL_WORKERS
            )
        } else {
            0
        }

        val duration = ((System.currentTimeMillis() - startTime) / 1000).coerceAtLeast(0)

        try {
            scanPrefs.saveLastScanCount(addedCount)
            scanPrefs.saveLastScanDuration(duration)
        } catch (e: Exception) {
            Log.e(TAG, "Error saving scan stats", e)
        }

        if (!silent || addedCount > 0) {
            val summaryEta = buildString {
                if (addedCount > 0) {
                    append("Добавлено книг: $addedCount")
                    if (duration > 0) append(" (${duration}с)")
                } else {
                    append("Завершено за ${duration}с")
                }
                if (repairedCovers > 0) append(" • обложек: +$repairedCovers")
            }

            progressManager.forceUpdate {
                it.copy(
                    phase = ScanPhase.COMPLETED,
                    overallProgress = 100,
                    phaseProgress = 100,
                    booksAdded = addedCount,
                    eta = summaryEta,
                    speed = "Готово"
                )
            }
        }

        Log.d(TAG, "Scan completed in ${duration}s. Added: $addedCount, Repaired covers: $repairedCovers")
    }

    suspend fun quickCleanupInvalidEntries(): Int =
        LibraryMaintenanceHelper.quickCleanupInvalidEntries(
            context = context,
            bookDao = bookDao,
            scanPrefs = scanPrefs,
            isBackfillingSeries = isBackfillingSeries
        )

    suspend fun backfillAutoSeriesForExistingBooks(force: Boolean = false): Int =
        LibraryMaintenanceHelper.backfillAutoSeriesForExistingBooks(
            context = context,
            bookDao = bookDao,
            scanPrefs = scanPrefs,
            isBackfillingSeries = isBackfillingSeries,
            force = force
        )

    suspend fun deduplicateExistingLibrary(): Int =
        LibraryMaintenanceHelper.deduplicateExistingLibrary(
            context = context,
            bookDao = bookDao,
            scanPrefs = scanPrefs
        )

    suspend fun processSingleFile(file: File): BookEntity? {
        val result = LibraryBookProcessorHelper.processBook(context, file)
        return if (result is ProcessResult.Success) result.entity else null
    }

    fun cancelScanning() {
        _isScanning.set(false)
        scanJob?.cancel()
        scanJob = null
    }

    fun getState(): ScannerState {
        return progress.value.toScannerState()
    }

    suspend fun needsScan(): Boolean {
        if (_isScanning.get()) return false

        val now = System.currentTimeMillis()
        if (now - lastScanTime < SCAN_COOLDOWN_MS) return false

        return try {
            val currentHash = scanPrefs.calculateMediaStoreHash()
            scanPrefs.isLibraryChanged(currentHash)
        } catch (e: Exception) {
            Log.e(TAG, "Error in needsScan", e)
            true
        }
    }

    sealed interface ProcessResult {
        val entity: BookEntity?

        data class Success(override val entity: BookEntity) : ProcessResult
        data object Skipped : ProcessResult {
            override val entity: BookEntity? = null
        }
        data class Error(override val entity: BookEntity? = null, val exception: Exception? = null) : ProcessResult
    }
}
