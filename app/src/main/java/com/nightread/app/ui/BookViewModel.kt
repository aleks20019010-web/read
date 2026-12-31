package com.nightread.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookDao
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.BookRecommendationEngine
import com.nightread.app.data.RecommendationSignalStore
import com.nightread.app.data.SettingsManager
import com.nightread.app.scanner.LibraryScanner
import com.nightread.app.scanner.ScannerPreferences
import com.nightread.app.service.NewBookScanState
import com.nightread.app.service.ScannerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookViewModel(application: Application) : AndroidViewModel(application) {
    private val database: AppDatabase by lazy { AppDatabase.getDatabase(application) }
    private val bookDao: BookDao by lazy { database.bookDao() }
    private var currentScanJob: kotlinx.coroutines.Job? = null

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _sortOption = MutableStateFlow(SettingsManager.getSortOption(application))
    val sortOption: StateFlow<String> = _sortOption.asStateFlow()

    private val _groupBySeries = MutableStateFlow(SettingsManager.isLibrarySeriesGroupingEnabled(application))
    val groupBySeries: StateFlow<Boolean> = _groupBySeries.asStateFlow()

    init {
        viewModelScope.launch {
            SettingsManager.settingsChanged.collect {
                val persistedSort = SettingsManager.getSortOption(getApplication())
                if (_sortOption.value != persistedSort) {
                    _sortOption.value = persistedSort
                }
                val persistedGroup = SettingsManager.isLibrarySeriesGroupingEnabled(getApplication())
                if (_groupBySeries.value != persistedGroup) {
                    _groupBySeries.value = persistedGroup
                }
            }
        }
    }

    val scanState: StateFlow<ScannerState> = NewBookScanState.state

    val isScanning: Boolean
        get() = NewBookScanState.state.value.isScanning ||
            runCatching { LibraryScanner.getInstance(getApplication<Application>().applicationContext, bookDao).isScanning }.getOrDefault(false)

    val scanProgressText: String
        get() = NewBookScanState.state.value.status

    val allBooks: Flow<List<BookEntity>> = bookDao.getAllBooks()

    private val notesCountByBookFlow: Flow<Map<String, Int>> = database.noteDao()
        .getAllNotes()
        .map { notes ->
            val counts = HashMap<String, Int>()
            for (note in notes) {
                counts[note.bookId] = (counts[note.bookId] ?: 0) + 1
            }
            counts
        }
        .distinctUntilChanged()

    val recommendationSnapshot: StateFlow<BookRecommendationEngine.RecommendationSnapshot> = combine(
        allBooks.distinctUntilChanged { oldList, newList ->
            recommendationSignature(oldList) == recommendationSignature(newList)
        },
        notesCountByBookFlow,
        RecommendationSignalStore.signalVersion
    ) { books, notesCounts, _ ->
        val signals = RecommendationSignalStore.getSnapshot(getApplication())
        BookRecommendationEngine.buildSnapshot(
            allBooks = books,
            notesCountByBookId = notesCounts,
            signals = signals
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = BookRecommendationEngine.RecommendationSnapshot.EMPTY
        )

    val recommendedBooks: StateFlow<List<BookEntity>> = recommendationSnapshot
        .map { it.drawerRecommendations }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    fun recordRecommendationExposure(topSha1s: List<String>) {
        if (topSha1s.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            RecommendationSignalStore.recordTopExposures(getApplication(), topSha1s)
        }
    }

    private fun recommendationSignature(books: List<BookEntity>): Int {
        var h = books.size
        for (b in books) {
            h = 31 * h + b.sha1.hashCode()
            h = 31 * h + b.title.hashCode()
            h = 31 * h + (b.author?.hashCode() ?: 0)
            h = 31 * h + (b.annotation?.length ?: 0)
            h = 31 * h + (b.summary?.length ?: 0)
            h = 31 * h + (b.series?.hashCode() ?: 0)
            h = 31 * h + (b.seriesIndex ?: 0)
            h = 31 * h + b.category.hashCode()
            h = 31 * h + (b.language?.hashCode() ?: 0)
            h = 31 * h + if (b.isFavorite) 1 else 0
            h = 31 * h + if (b.isWantToRead) 1 else 0
            h = 31 * h + b.currentProgressChar
            h = 31 * h + b.totalCharacters
            h = 31 * h + (b.lastReadTime xor (b.lastReadTime ushr 32)).toInt()
        }
        return h
    }

    val searchedBooks: Flow<List<BookEntity>> = _searchQuery.flatMapLatest { query ->
        if (query.isBlank()) {
            allBooks
        } else {
            bookDao.searchBooks("%$query%")
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortOption(option: String) {
        _sortOption.value = option
        SettingsManager.setSortOption(getApplication(), option)
    }

    fun setGroupBySeries(enabled: Boolean) {
        _groupBySeries.value = enabled
        SettingsManager.setLibrarySeriesGroupingEnabled(getApplication(), enabled)
    }

    fun toggleGroupBySeries(): Boolean {
        val next = !_groupBySeries.value
        setGroupBySeries(next)
        return next
    }

    fun sortBooks(books: List<BookEntity>, sortOption: String): List<BookEntity> {
        return com.nightread.app.data.BookSortingHelper.sortBooks(books, sortOption)
    }

    fun openBook(book: BookEntity, context: Context? = null) {
        RecommendationSignalStore.recordBookOpened(getApplication(), book.sha1)
        if (context == null) return
        val intent = android.content.Intent(context, BookDetailActivity::class.java).apply {
            putExtra("BOOK_SHA1", book.sha1)
        }
        context.startActivity(intent)
    }

    fun importBooksFromUris(uris: List<Uri>, context: Context, callback: ((Int, Int) -> Unit)? = null) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val (successCount, total) = BookImportHelper.importBooksFromUris(
                appContext = appContext,
                database = database,
                uris = uris
            )
            withContext(Dispatchers.Main) {
                callback?.invoke(successCount, total)
            }
        }
    }

    fun deleteBook(
        book: BookEntity,
        context: Context? = null,
        deleteFromDevice: Boolean = false,
        onComplete: ((com.nightread.app.data.BookDeletionResult) -> Unit)? = null
    ) {
        deleteBooks(listOf(book), deleteFromDevice = deleteFromDevice, context = context, onComplete = onComplete)
    }

    fun deleteBooks(
        books: List<BookEntity>,
        deleteFromDevice: Boolean,
        context: Context? = null,
        onComplete: ((com.nightread.app.data.BookDeletionResult) -> Unit)? = null
    ) {
        val ctx = context?.applicationContext ?: getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                com.nightread.app.data.BookDeletionManager.deleteBooks(
                    context = ctx,
                    books = books,
                    deleteFromDevice = deleteFromDevice,
                    recordAsDeleted = true
                )
            } catch (e: Exception) {
                Log.e("BookViewModel", "Error deleting books", e)
                com.nightread.app.data.BookDeletionResult(0, 0, 0, books.size)
            }
            if (onComplete != null) {
                withContext(Dispatchers.Main) {
                    onComplete(result)
                }
            }
        }
    }

    fun batchApplyShelfUpdates(
        books: List<BookEntity>,
        shelvesToAdd: Set<String>,
        shelvesToRemove: Set<String>,
        favoriteOverride: Boolean? = null,
        wantToReadOverride: Boolean? = null,
        onComplete: ((Int) -> Unit)? = null
    ) {
        if (books.isEmpty()) {
            onComplete?.invoke(0)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val updatedCount = BookBatchOperationsHelper.applyShelfUpdates(
                appContext = getApplication(),
                bookDao = bookDao,
                books = books,
                shelvesToAdd = shelvesToAdd,
                shelvesToRemove = shelvesToRemove,
                favoriteOverride = favoriteOverride,
                wantToReadOverride = wantToReadOverride
            )
            if (onComplete != null) {
                withContext(Dispatchers.Main) {
                    onComplete(updatedCount)
                }
            }
        }
    }

    fun batchToggleFavorite(
        books: List<BookEntity>,
        onComplete: ((newState: Boolean, changedCount: Int) -> Unit)? = null
    ) {
        val unique = books.distinctBy { it.sha1 }
        if (unique.isEmpty()) {
            onComplete?.invoke(false, 0)
            return
        }
        val targetState = !unique.all { it.isFavorite }
        viewModelScope.launch(Dispatchers.IO) {
            val changedCount = BookBatchOperationsHelper.toggleFavorite(
                appContext = getApplication(),
                bookDao = bookDao,
                unique = unique,
                targetState = targetState
            )
            if (onComplete != null) {
                withContext(Dispatchers.Main) {
                    onComplete(targetState, changedCount)
                }
            }
        }
    }

    fun batchToggleWantToRead(
        books: List<BookEntity>,
        onComplete: ((newState: Boolean, changedCount: Int) -> Unit)? = null
    ) {
        val unique = books.distinctBy { it.sha1 }
        if (unique.isEmpty()) {
            onComplete?.invoke(false, 0)
            return
        }
        val targetState = !unique.all { it.isWantToRead }
        viewModelScope.launch(Dispatchers.IO) {
            val changedCount = BookBatchOperationsHelper.toggleWantToRead(
                appContext = getApplication(),
                bookDao = bookDao,
                unique = unique,
                targetState = targetState
            )
            if (onComplete != null) {
                withContext(Dispatchers.Main) {
                    onComplete(targetState, changedCount)
                }
            }
        }
    }

    fun batchSetReadingStatus(
        books: List<BookEntity>,
        target: BookReadingStatus.ReadingCategory,
        onComplete: ((Int) -> Unit)? = null
    ) {
        val unique = books.distinctBy { it.sha1 }
        if (unique.isEmpty()) {
            onComplete?.invoke(0)
            return
        }
        val appContext = getApplication<Application>().applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val updatedCount = BookBatchOperationsHelper.setReadingStatus(
                appContext = appContext,
                bookDao = bookDao,
                unique = unique,
                target = target
            )
            if (onComplete != null) {
                withContext(Dispatchers.Main) {
                    onComplete(updatedCount)
                }
            }
        }
    }

    fun importBookFromUri(uri: Uri, context: Context, callback: ((Boolean, String) -> Unit)? = null) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val (success, message) = BookImportHelper.importBookFromUri(
                appContext = appContext,
                database = database,
                uri = uri
            )
            withContext(Dispatchers.Main) {
                callback?.invoke(success, message)
            }
        }
    }

    fun clearScanCache() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                bookDao.deleteAllScannedFiles()
                database.bookCacheDao().deleteAll()
                database.deletedBookDao().deleteAllDeletedBooks()
                ScannerPreferences(getApplication<Application>().applicationContext).clearDuplicateSkippedCache()
            } catch (e: Exception) {
                Log.e("BookViewModel", "Error clearing cache", e)
            }
        }
    }

    fun clearLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                bookDao.deleteAllBooks()
                bookDao.deleteAllScannedFiles()
                database.bookCacheDao().deleteAll()
                database.deletedBookDao().deleteAllDeletedBooks()
                ScannerPreferences(getApplication<Application>().applicationContext).clearDuplicateSkippedCache()
            } catch (e: Exception) {
                Log.e("BookViewModel", "Error clearing library", e)
            }
        }
    }

    fun cancelAllScanningTasks() {
        try {
            val context = getApplication<Application>().applicationContext
            LibraryScanner.getInstance(context, bookDao).cancelScanning()
        } catch (e: Exception) {
            Log.e("BookViewModel", "Error stopping scanner instance", e)
        }
        currentScanJob?.cancel()
        currentScanJob = null
        com.nightread.app.service.AutoDiscoveryService.isManualScanning = false
        NewBookScanState.reset()
    }

    fun startLocalBookScan(rootPath: String = "/storage/emulated/0") {
        if (isScanning) {
            Log.d("BookViewModel", "Scan already in progress")
            return
        }
        
        try {
            val context = try {
                getApplication<Application>().applicationContext
            } catch (e: Exception) {
                Log.e("BookViewModel", "Failed to get application context", e)
                com.nightread.app.service.AutoDiscoveryService.isManualScanning = false
                return
            }
            
            val db = try {
                database
            } catch (e: Exception) {
                Log.e("BookViewModel", "Failed to get database", e)
                com.nightread.app.service.AutoDiscoveryService.isManualScanning = false
                return
            }
            
            val dao = try {
                db.bookDao()
            } catch (e: Exception) {
                Log.e("BookViewModel", "Failed to obtain BookDao", e)
                com.nightread.app.service.AutoDiscoveryService.isManualScanning = false
                return
            }
            
            com.nightread.app.service.AutoDiscoveryService.isManualScanning = true
            
            currentScanJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    val scanner = LibraryScanner.getInstance(context, dao)
                    scanner.scanBooks(force = true).join()
                    
                    Log.d("BookViewModel", "Book scan completed successfully")
                } catch (e: OutOfMemoryError) {
                    Log.e("BookViewModel", "Out of memory during scan", e)
                    System.gc()
                    withContext(Dispatchers.Main) {
                        try {
                            CustomToast.show(
                                context,
                                "Недостаточно памяти для сканирования",
                                android.widget.Toast.LENGTH_LONG
                            )
                        } catch (ignored: Exception) {}
                    }
                } catch (e: CancellationException) {
                    Log.d("BookViewModel", "Book scan cancelled")
                    throw e
                } catch (e: Throwable) {
                    Log.e("BookViewModel", "Error during book scan", e)
                    withContext(Dispatchers.Main) {
                        try {
                            CustomToast.show(
                                context,
                                "Ошибка при сканировании: ${e.localizedMessage ?: "неизвестная ошибка"}",
                                android.widget.Toast.LENGTH_LONG
                            )
                        } catch (ignored: Throwable) {}
                    }
                } finally {
                    com.nightread.app.service.AutoDiscoveryService.isManualScanning = false
                }
            }
        } catch (e: Throwable) {
            Log.e("BookViewModel", "Unexpected error in startLocalBookScan", e)
            com.nightread.app.service.AutoDiscoveryService.isManualScanning = false
        }
    }

    fun startIncrementalBookScan(silent: Boolean = false) {
        if (isScanning) {
            Log.d("BookViewModel", "Incremental scan already in progress")
            return
        }
        
        try {
            val context = try {
                getApplication<Application>().applicationContext
            } catch (e: Throwable) {
                Log.e("BookViewModel", "Failed to get application context", e)
                return
            }
            
            val db = try {
                database
            } catch (e: Throwable) {
                Log.e("BookViewModel", "Failed to get database", e)
                return
            }
            
            val dao = try {
                db.bookDao()
            } catch (e: Throwable) {
                Log.e("BookViewModel", "Failed to obtain BookDao", e)
                return
            }
            
            currentScanJob = viewModelScope.launch(Dispatchers.IO) {
                try {
                    val scanner = LibraryScanner.getInstance(context, dao)
                    scanner.scanBooks(force = false, silent = silent).join()
                    
                    Log.d("BookViewModel", "Incremental book scan completed (silent=$silent)")
                } catch (e: OutOfMemoryError) {
                    Log.e("BookViewModel", "Out of memory during incremental scan", e)
                    System.gc()
                } catch (e: CancellationException) {
                    Log.d("BookViewModel", "Incremental scan cancelled")
                    throw e
                } catch (e: Throwable) {
                    Log.e("BookViewModel", "Error during incremental scan", e)
                }
            }
        } catch (e: Throwable) {
            Log.e("BookViewModel", "Unexpected error in startIncrementalBookScan", e)
        }
    }
}
