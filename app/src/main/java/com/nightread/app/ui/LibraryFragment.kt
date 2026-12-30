package com.nightread.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.nightread.app.MainActivity
import com.nightread.app.R
import com.nightread.app.data.BookPreloader
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.data.LibrarySeriesGrouping
import com.nightread.app.data.SettingsManager
import com.nightread.app.service.AutoDiscoveryWorker
import com.nightread.app.ui.theme.MyApplicationTheme
import com.nightread.app.util.StoragePermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LibraryFragment : Fragment() {

    private val viewModel: BookViewModel by activityViewModels()

    private val manualImportLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) {
            val appCtx = context?.applicationContext ?: return@registerForActivityResult
            viewModel.importBooksFromUris(uris, appCtx) { successCount, totalCount ->
                val toastCtx = context ?: appCtx
                if (successCount == totalCount) {
                    CustomToast.show(toastCtx, "Успешно добавлено книг: $successCount")
                } else if (successCount > 0) {
                    CustomToast.show(toastCtx, "Добавлено книг: $successCount из $totalCount")
                } else {
                    CustomToast.show(toastCtx, "Ошибка при импорте выбранных файлов")
                }
            }
        }
    }

    companion object {
        fun newInstance(filter: String): LibraryFragment {
            val fragment = LibraryFragment()
            val args = Bundle()
            args.putString("FILTER_TYPE", filter)
            fragment.arguments = args
            return fragment
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.library_fragment, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val composeView = view.findViewById<ComposeView>(R.id.composeLibraryView)
        composeView?.setContent {
            MyApplicationTheme {
                val filterType = remember { arguments?.getString("FILTER_TYPE") ?: "all" }
                val headerTitle = LibraryFilterAndSortHelper.headerTitleFor(filterType)
                val searchedBooks by viewModel.searchedBooks.collectAsState(initial = emptyList())
                val recommendationSnapshot by viewModel.recommendationSnapshot.collectAsState()
                val sortOption by viewModel.sortOption.collectAsState(initial = SettingsManager.SORT_DATE_DESC)
                val groupBySeries by viewModel.groupBySeries.collectAsState(initial = false)
                var selectedShelfFilter by rememberSaveable { mutableStateOf("__all__") }

                LaunchedEffect(filterType, sortOption, recommendationSnapshot.topExposedSha1s) {
                    if (filterType == "all" &&
                        sortOption == SettingsManager.SORT_RECOMMENDED &&
                        recommendationSnapshot.topExposedSha1s.isNotEmpty()
                    ) {
                        viewModel.recordRecommendationExposure(recommendationSnapshot.topExposedSha1s)
                    }
                }

                val uniqueSearched = remember(searchedBooks) { searchedBooks.distinctBy { it.sha1 } }
                val availableCustomShelves = remember(uniqueSearched) {
                    BookShelvesHelper.collectAllShelves(uniqueSearched)
                }
                val allLabel = stringResource(R.string.shelf_filter_all)
                val shelfFilters = remember(filterType, availableCustomShelves, allLabel) {
                    LibraryFilterAndSortHelper.buildShelfFilters(filterType, availableCustomShelves, allLabel)
                }
                LaunchedEffect(shelfFilters) {
                    if (shelfFilters.isNotEmpty() && shelfFilters.none { it.first == selectedShelfFilter }) {
                        selectedShelfFilter = "__all__"
                    }
                }

                val sortedBooks = remember(
                    uniqueSearched,
                    sortOption,
                    filterType,
                    selectedShelfFilter,
                    recommendationSnapshot
                ) {
                    LibraryFilterAndSortHelper.filterAndSortBooks(
                        viewModel = viewModel,
                        uniqueSearched = uniqueSearched,
                        sortOption = sortOption,
                        filterType = filterType,
                        selectedShelfFilter = selectedShelfFilter,
                        recommendationSnapshot = recommendationSnapshot
                    )
                }

                var displayItems by remember {
                    mutableStateOf(
                        if (!groupBySeries || sortedBooks.isEmpty()) {
                            LibrarySeriesGrouping.buildDisplayItems(sortedBooks, groupBySeries = false)
                        } else {
                            emptyList()
                        }
                    )
                }
                LaunchedEffect(sortedBooks, groupBySeries) {
                    if (!groupBySeries || sortedBooks.isEmpty()) {
                        displayItems = LibrarySeriesGrouping.buildDisplayItems(sortedBooks, groupBySeries = false)
                    } else {
                        val computed = withContext(Dispatchers.IO) {
                            LibrarySeriesGrouping.buildDisplayItems(sortedBooks, groupBySeries = true)
                        }
                        displayItems = computed
                    }
                }

                val scanState by viewModel.scanState.collectAsState()
                val isScanning = scanState.isScanning
                val scanProgressText = scanState.status

                var isGridView by remember { mutableStateOf(SettingsManager.isLibraryGridView(requireContext())) }
                var isSearchActive by remember { mutableStateOf(false) }
                var searchQuery by remember { mutableStateOf("") }
                var showSortDialog by remember { mutableStateOf(false) }
                var isSelectionMode by remember { mutableStateOf(false) }
                var selectedSha1s by remember { mutableStateOf(setOf<String>()) }
                var showBatchDeleteDialog by remember { mutableStateOf(false) }
                var showBatchShelvesDialog by remember { mutableStateOf(false) }
                var showBatchStatusDialog by remember { mutableStateOf(false) }
                var deleteFromDeviceChecked by remember { mutableStateOf(false) }
                var isDeletingBatch by remember { mutableStateOf(false) }

                val selectedBooksList = remember(sortedBooks, selectedSha1s) {
                    if (selectedSha1s.isEmpty()) emptyList()
                    else sortedBooks.filter { it.sha1 in selectedSha1s }
                }
                val allSelectedFavorite = remember(selectedBooksList) {
                    selectedBooksList.isNotEmpty() && selectedBooksList.all { it.isFavorite }
                }
                val allSelectedWantToRead = remember(selectedBooksList) {
                    selectedBooksList.isNotEmpty() && selectedBooksList.all { it.isWantToRead }
                }

                val visibleSha1Set = remember(sortedBooks) { sortedBooks.map { it.sha1 }.toHashSet() }
                LaunchedEffect(visibleSha1Set) {
                    if (selectedSha1s.isNotEmpty()) {
                        val pruned = selectedSha1s.filterTo(LinkedHashSet()) { it in visibleSha1Set }
                        if (pruned.size != selectedSha1s.size) {
                            selectedSha1s = pruned
                        }
                    }
                    if (sortedBooks.isEmpty() && isSelectionMode) {
                        isSelectionMode = false
                        selectedSha1s = emptySet()
                    }
                }

                val backCallback = remember {
                    object : OnBackPressedCallback(false) {
                        override fun handleOnBackPressed() {
                            val mainAct = activity as? MainActivity
                            if (mainAct?.isDrawerOpen() == true) {
                                mainAct.closeDrawer()
                                return
                            }
                            when {
                                isSelectionMode -> {
                                    isSelectionMode = false
                                    selectedSha1s = emptySet()
                                }
                                isSearchActive -> {
                                    isSearchActive = false
                                    searchQuery = ""
                                    viewModel.setSearchQuery("")
                                }
                                filterType == "all" && selectedShelfFilter != "__all__" -> {
                                    selectedShelfFilter = "__all__"
                                }
                            }
                        }
                    }
                }
                DisposableEffect(viewLifecycleOwner) {
                    val dispatcher = requireActivity().onBackPressedDispatcher
                    dispatcher.addCallback(viewLifecycleOwner, backCallback)
                    onDispose { backCallback.remove() }
                }
                SideEffect {
                    backCallback.isEnabled = isSelectionMode || isSearchActive || (filterType == "all" && selectedShelfFilter != "__all__")
                }

                LibraryComposeUI(
                    books = sortedBooks,
                    headerTitle = headerTitle,
                    sortOption = sortOption,
                    isScanning = isScanning,
                    scanProgressText = scanProgressText,
                    isGridView = isGridView,
                    isSearchActive = isSearchActive,
                    searchQuery = searchQuery,
                    isSelectionMode = isSelectionMode,
                    selectedSha1s = selectedSha1s,
                    displayItems = displayItems,
                    isSeriesGroupingEnabled = groupBySeries,
                    onToggleSeriesGrouping = {
                        val enabled = viewModel.toggleGroupBySeries()
                        CustomToast.show(
                            requireContext(),
                            getString(
                                if (enabled) R.string.library_group_series_enabled_toast
                                else R.string.library_group_series_disabled_toast
                            )
                        )
                    },
                    shelfFilters = shelfFilters,
                    selectedShelfFilter = selectedShelfFilter,
                    onShelfFilterSelected = { selectedShelfFilter = it },
                    allSelectedFavorite = allSelectedFavorite,
                    allSelectedWantToRead = allSelectedWantToRead,
                    onBatchShelvesClicked = {
                        if (selectedSha1s.isNotEmpty()) {
                            showBatchShelvesDialog = true
                        }
                    },
                    onBatchStatusClicked = {
                        if (selectedSha1s.isNotEmpty()) {
                            showBatchStatusDialog = true
                        }
                    },
                    onBatchFavoriteClicked = {
                        if (selectedBooksList.isNotEmpty()) {
                            viewModel.batchToggleFavorite(selectedBooksList) { newState, _ ->
                                context?.let { ctx ->
                                    CustomToast.show(
                                        ctx,
                                        ctx.getString(
                                            if (newState) R.string.batch_favorite_added_toast
                                            else R.string.batch_favorite_removed_toast,
                                            selectedBooksList.size
                                        )
                                    )
                                }
                            }
                        }
                    },
                    onBatchWantToReadClicked = {
                        if (selectedBooksList.isNotEmpty()) {
                            viewModel.batchToggleWantToRead(selectedBooksList) { newState, _ ->
                                context?.let { ctx ->
                                    CustomToast.show(
                                        ctx,
                                        ctx.getString(
                                            if (newState) R.string.batch_want_added_toast
                                            else R.string.batch_want_removed_toast,
                                            selectedBooksList.size
                                        )
                                    )
                                }
                            }
                        }
                    },
                    onSearchQueryChanged = { query ->
                        searchQuery = query
                        viewModel.setSearchQuery(query)
                    },
                    onSearchActiveChanged = { active ->
                        isSearchActive = active
                        if (!active) {
                            searchQuery = ""
                            viewModel.setSearchQuery("")
                        }
                    },
                    onGlobalSearchClicked = {
                        GlobalSearchBottomSheet.show(childFragmentManager, searchQuery)
                    },
                    onScanClicked = { checkStoragePermissionAndScan() },
                    onSearchClicked = {
                        isSearchActive = !isSearchActive
                        if (!isSearchActive) {
                            searchQuery = ""
                            viewModel.setSearchQuery("")
                        }
                    },
                    onViewModeClicked = {
                        isGridView = !isGridView
                        SettingsManager.setLibraryGridView(requireContext(), isGridView)
                        CustomToast.show(requireContext(), if (isGridView) "Вид: Сетка" else "Вид: Список")
                    },
                    onManualImportClicked = {
                        try {
                            manualImportLauncher.launch(
                                arrayOf(
                                    "application/epub+zip",
                                    "application/x-fictionbook+xml",
                                    "text/xml",
                                    "application/zip",
                                    "application/x-mobipocket-ebook",
                                    "*/*"
                                )
                            )
                        } catch (e: Exception) {
                            CustomToast.show(requireContext(), "Не удалось открыть выбор файлов: ${e.message}")
                        }
                    },
                    onSortClicked = { showSortDialog = true },
                    onCancelScanClicked = {
                        viewModel.cancelAllScanningTasks()
                        CustomToast.show(requireContext(), "Сканирование остановлено")
                    },
                    onMenuClicked = {
                        (requireActivity() as? MainActivity)?.openDrawer()
                    },
                    onBookClicked = { book ->
                        BookPreloader.preload(requireContext(), book.sha1, book.filePath)
                        viewModel.openBook(book)
                        val intent = Intent(requireContext(), BookDetailActivity::class.java).apply {
                            putExtra("BOOK_SHA1", book.sha1)
                        }
                        startActivity(intent)
                    },
                    onSeriesClicked = { group ->
                        val intent = Intent(requireContext(), SeriesBooksActivity::class.java).apply {
                            putExtra("SERIES_NAME", group.seriesName)
                        }
                        startActivity(intent)
                    },
                    onStartSelectionModeClicked = {
                        isSelectionMode = true
                        selectedSha1s = emptySet()
                    },
                    onEnterSelectionMode = { book ->
                        isSelectionMode = true
                        selectedSha1s = setOf(book.sha1)
                    },
                    onToggleSelection = { book ->
                        val next = selectedSha1s.toMutableSet()
                        if (!next.add(book.sha1)) {
                            next.remove(book.sha1)
                        }
                        if (next.isEmpty()) {
                            isSelectionMode = false
                            selectedSha1s = emptySet()
                        } else {
                            selectedSha1s = next
                        }
                    },
                    onEnterSeriesSelectionMode = { group ->
                        isSelectionMode = true
                        selectedSha1s = group.books.mapTo(LinkedHashSet()) { it.sha1 }
                    },
                    onToggleSeriesSelection = { group ->
                        val groupSha1s = group.books.map { it.sha1 }
                        val allIn = groupSha1s.all { it in selectedSha1s }
                        val next = selectedSha1s.toMutableSet()
                        if (allIn) {
                            next.removeAll(groupSha1s.toSet())
                        } else {
                            next.addAll(groupSha1s)
                        }
                        if (next.isEmpty()) {
                            isSelectionMode = false
                            selectedSha1s = emptySet()
                        } else {
                            selectedSha1s = next
                        }
                    },
                    onSelectAllClicked = {
                        selectedSha1s = if (selectedSha1s.size >= sortedBooks.size && sortedBooks.isNotEmpty()) {
                            emptySet()
                        } else {
                            sortedBooks.mapTo(LinkedHashSet()) { it.sha1 }
                        }
                    },
                    onExitSelectionMode = {
                        isSelectionMode = false
                        selectedSha1s = emptySet()
                    },
                    onBatchDeleteClicked = {
                        if (selectedSha1s.isNotEmpty()) {
                            deleteFromDeviceChecked = false
                            showBatchDeleteDialog = true
                        }
                    }
                )

                if (showBatchShelvesDialog && selectedBooksList.isNotEmpty()) {
                    BatchShelvesGlassDialog(
                        selectedBooks = selectedBooksList,
                        existingShelves = availableCustomShelves,
                        onDismiss = { showBatchShelvesDialog = false },
                        onApply = { shelvesToAdd, shelvesToRemove ->
                            showBatchShelvesDialog = false
                            viewModel.batchApplyShelfUpdates(
                                books = selectedBooksList,
                                shelvesToAdd = shelvesToAdd,
                                shelvesToRemove = shelvesToRemove
                            ) { _ ->
                                isSelectionMode = false
                                selectedSha1s = emptySet()
                                context?.let { ctx ->
                                    CustomToast.show(
                                        ctx,
                                        ctx.getString(R.string.batch_shelves_updated_toast, selectedBooksList.size)
                                    )
                                }
                            }
                        }
                    )
                }

                if (showBatchStatusDialog && selectedBooksList.isNotEmpty()) {
                    BatchReadingStatusGlassDialog(
                        selectedBooks = selectedBooksList,
                        onDismiss = { showBatchStatusDialog = false },
                        onApplyStatus = { target ->
                            showBatchStatusDialog = false
                            viewModel.batchSetReadingStatus(selectedBooksList, target) { _ ->
                                isSelectionMode = false
                                selectedSha1s = emptySet()
                                context?.let { ctx ->
                                    val msgRes = when (target) {
                                        BookReadingStatus.ReadingCategory.UNREAD -> R.string.status_set_unread_toast
                                        BookReadingStatus.ReadingCategory.READING -> R.string.status_set_reading_toast
                                        BookReadingStatus.ReadingCategory.FINISHED -> R.string.status_set_finished_toast
                                    }
                                    CustomToast.show(ctx, ctx.getString(msgRes))
                                }
                            }
                        }
                    )
                }

                if (showBatchDeleteDialog) {
                    val hasPermission = StoragePermissionHelper.hasStoragePermission(requireContext())
                    LibraryBatchDeleteDialog(
                        selectedCount = selectedBooksList.size,
                        hasPermission = hasPermission,
                        deleteFromDeviceChecked = deleteFromDeviceChecked,
                        isDeletingBatch = isDeletingBatch,
                        onDeleteFromDeviceChange = { deleteFromDeviceChecked = it },
                        onDismiss = { showBatchDeleteDialog = false },
                        onConfirm = {
                            val ctx = context ?: return@LibraryBatchDeleteDialog
                            isDeletingBatch = true
                            val deleteFiles = deleteFromDeviceChecked
                            viewModel.deleteBooks(selectedBooksList, deleteFiles, ctx) { result ->
                                isDeletingBatch = false
                                showBatchDeleteDialog = false
                                isSelectionMode = false
                                selectedSha1s = emptySet()
                                val msg = LibraryFilterAndSortHelper.formatBatchDeleteToast(
                                    deleteFiles = deleteFiles,
                                    deletedFromLibrary = result.deletedFromLibrary,
                                    deletedFiles = result.deletedFiles,
                                    failedFiles = result.failedFiles
                                )
                                context?.let { CustomToast.show(it, msg) }
                            }
                        }
                    )
                }

                if (showSortDialog) {
                    LibrarySortDialog(
                        sortOption = sortOption,
                        onSelectOption = { optionKey, optionLabel ->
                            viewModel.setSortOption(optionKey)
                            showSortDialog = false
                            CustomToast.show(requireContext(), "Сортировка: $optionLabel")
                        },
                        onDismiss = { showSortDialog = false }
                    )
                }
            }
        }
    }

    private fun checkStoragePermissionAndScan() {
        val act = activity ?: return
        val ctx = context ?: return
        StoragePermissionHelper.checkAndRequestStoragePermission(act) {
            viewModel.startIncrementalBookScan(silent = false)
            CustomToast.show(ctx, "Поиск новых книг...")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val ctx = context ?: return
        if (StoragePermissionHelper.hasStoragePermission(ctx)) {
            AutoDiscoveryWorker.schedule(ctx)
            AutoDiscoveryWorker.scheduleContentTriggered(ctx)
            viewModel.startIncrementalBookScan(silent = false)
            CustomToast.show(ctx, "Поиск новых книг...")
        } else {
            CustomToast.show(ctx, getString(R.string.storage_permission_denied))
        }
    }
}
