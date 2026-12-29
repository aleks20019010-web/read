package com.nightread.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import com.nightread.app.MainActivity
import com.nightread.app.R
import com.nightread.app.data.BookEntity
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.opds.OpdsCatalog
import com.nightread.app.data.opds.OpdsCatalogStore
import com.nightread.app.data.opds.OpdsEntry
import com.nightread.app.data.opds.OpdsFeed
import com.nightread.app.data.opds.OpdsRepository
import com.nightread.app.ui.theme.MyApplicationTheme
import kotlinx.coroutines.launch

class OpdsCatalogFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_opds_catalog, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val composeView = view.findViewById<ComposeView>(R.id.composeOpdsView)
        composeView?.setContent {
            MyApplicationTheme {
                OpdsCatalogScreen(
                    onMenuClicked = { (activity as? MainActivity)?.openDrawer() },
                    onOpenBookReader = { book ->
                        val ctx = context ?: return@OpdsCatalogScreen
                        val intent = Intent(ctx, BookReaderActivity::class.java).apply {
                            putExtra("BOOK_SHA1", book.sha1)
                        }
                        startActivity(intent)
                        activity?.overridePendingTransition(R.anim.fade_in_custom, R.anim.fade_out_custom)
                    }
                )
            }
        }
    }
}

private data class OpdsFeedCrumb(
    val title: String,
    val feed: OpdsFeed
)

@Composable
private fun OpdsCatalogScreen(
    onMenuClicked: () -> Unit,
    onOpenBookReader: (BookEntity) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val goldAccent = Color(0xFFE5C07B)
    val glassSurface = Color(0xFF141B2D).copy(alpha = 0.72f)
    val glassBorder = Color.White.copy(alpha = 0.16f)

    var catalogs by remember { mutableStateOf(OpdsCatalogStore.getCatalogs(context)) }
    var activeCatalog by remember { mutableStateOf<OpdsCatalog?>(null) }
    var feedStack by remember { mutableStateOf<List<OpdsFeedCrumb>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var isGridView by remember { mutableStateOf(SettingsManager.isLibraryGridView(context)) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var showEditCatalogDialog by remember { mutableStateOf(false) }
    var editingCatalog by remember { mutableStateOf<OpdsCatalog?>(null) }

    var selectedEntry by remember { mutableStateOf<OpdsEntry?>(null) }
    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var downloadedBook by remember { mutableStateOf<BookEntity?>(null) }
    var downloadStatusMessage by remember { mutableStateOf<String?>(null) }

    val currentCrumb = feedStack.lastOrNull()
    val currentFeed = currentCrumb?.feed

    fun loadCatalogUrl(catalog: OpdsCatalog, url: String, pushCrumbTitle: String? = null, replaceTop: Boolean = false) {
        scope.launch {
            isLoading = true
            errorMessage = null
            try {
                val feed = OpdsRepository.fetchFeed(catalog, url)
                val title = pushCrumbTitle?.takeIf { it.isNotBlank() }
                    ?: feed.title.ifBlank { catalog.name }
                feedStack = when {
                    replaceTop && feedStack.isNotEmpty() -> feedStack.dropLast(1) + OpdsFeedCrumb(title, feed)
                    else -> feedStack + OpdsFeedCrumb(title, feed)
                }
            } catch (t: Throwable) {
                errorMessage = t.localizedMessage ?: context.getString(R.string.opds_load_error)
            } finally {
                isLoading = false
            }
        }
    }

    fun openCatalog(catalog: OpdsCatalog) {
        activeCatalog = catalog
        feedStack = emptyList()
        isSearchOpen = false
        searchQuery = ""
        loadCatalogUrl(catalog, catalog.url, pushCrumbTitle = catalog.name)
    }

    fun navigateUp(): Boolean {
        if (activeCatalog == null) return false
        if (feedStack.size > 1) {
            feedStack = feedStack.dropLast(1)
            errorMessage = null
            return true
        }
        activeCatalog = null
        feedStack = emptyList()
        isSearchOpen = false
        searchQuery = ""
        errorMessage = null
        return true
    }

    BackHandler(enabled = activeCatalog != null) {
        navigateUp()
    }

    // MainActivity уже применяет insets.top / insets.bottom на fragment_container
    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        OpdsTopHeaderBar(
            title = currentCrumb?.title
                ?: activeCatalog?.name
                ?: stringResource(R.string.opds_title),
            subtitle = if (activeCatalog != null && feedStack.size > 1) {
                activeCatalog?.name.orEmpty()
            } else {
                null
            },
            hasActiveCatalog = activeCatalog != null,
            hasSearch = currentFeed?.searchTemplateUrl != null,
            isSearchOpen = isSearchOpen,
            isGridView = isGridView,
            goldAccent = goldAccent,
            onNavClick = {
                if (!navigateUp()) {
                    onMenuClicked()
                }
            },
            onAddCatalogClick = {
                editingCatalog = null
                showEditCatalogDialog = true
            },
            onToggleSearch = { isSearchOpen = !isSearchOpen },
            onToggleGridView = {
                isGridView = !isGridView
                SettingsManager.setLibraryGridView(context, isGridView)
                CustomToast.show(context, if (isGridView) "Вид: Сетка" else "Вид: Список")
            },
            onRefreshClick = {
                val cat = activeCatalog ?: return@OpdsTopHeaderBar
                val url = currentFeed?.feedUrl ?: cat.url
                loadCatalogUrl(cat, url, pushCrumbTitle = currentCrumb?.title, replaceTop = true)
            }
        )

        // Optional OPDS Search Bar
        val searchTemplate = currentFeed?.searchTemplateUrl
        val currentActiveCatalog = activeCatalog
        if (currentActiveCatalog != null && isSearchOpen && !searchTemplate.isNullOrBlank()) {
            val template = searchTemplate
            val cat = currentActiveCatalog
            OpdsSearchBar(
                searchQuery = searchQuery,
                glassSurface = glassSurface,
                glassBorder = glassBorder,
                goldAccent = goldAccent,
                onQueryChange = { searchQuery = it },
                onExecuteSearch = {
                    val q = searchQuery.trim()
                    if (q.isNotEmpty()) {
                        scope.launch {
                            isLoading = true
                            errorMessage = null
                            try {
                                val resFeed = OpdsRepository.searchFeed(cat, template, q)
                                feedStack = feedStack + OpdsFeedCrumb(
                                    title = "${context.getString(R.string.opds_search_results)}: $q",
                                    feed = resFeed
                                )
                            } catch (t: Throwable) {
                                errorMessage = t.localizedMessage ?: context.getString(R.string.opds_load_error)
                            } finally {
                                isLoading = false
                            }
                        }
                    }
                }
            )
        }

        // Content Body
        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            when {
                isLoading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = goldAccent)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.opds_loading),
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 14.sp
                        )
                    }
                }

                errorMessage != null -> {
                    OpdsErrorBanner(
                        errorMessage = errorMessage.orEmpty(),
                        glassSurface = glassSurface,
                        glassBorder = glassBorder,
                        goldAccent = goldAccent,
                        modifier = Modifier.align(Alignment.Center),
                        onBackClick = { navigateUp() },
                        onRetryClick = {
                            val cat = activeCatalog
                            if (cat != null) {
                                val url = currentFeed?.feedUrl ?: cat.url
                                loadCatalogUrl(cat, url, replaceTop = feedStack.isNotEmpty())
                            } else {
                                errorMessage = null
                            }
                        }
                    )
                }

                currentActiveCatalog == null -> {
                    OpdsSavedCatalogsList(
                        catalogs = catalogs,
                        glassSurface = glassSurface,
                        glassBorder = glassBorder,
                        goldAccent = goldAccent,
                        onOpenCatalog = { openCatalog(it) },
                        onEditCatalog = { catalog ->
                            editingCatalog = catalog
                            showEditCatalogDialog = true
                        },
                        onDeleteCatalog = { catalog ->
                            catalogs = OpdsCatalogStore.deleteCatalog(context, catalog.id)
                        },
                        onAddCatalog = {
                            editingCatalog = null
                            showEditCatalogDialog = true
                        }
                    )
                }

                currentFeed != null -> {
                    val entries = currentFeed.entries
                    if (entries.isEmpty()) {
                        Text(
                            text = stringResource(R.string.opds_empty_feed),
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 14.sp,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    } else {
                        val cat = currentActiveCatalog
                        val nextPageUrl = currentFeed.nextPageUrl
                        val openEntryDialog: (OpdsEntry) -> Unit = { entry ->
                            selectedEntry = entry
                            downloadedBook = null
                            downloadStatusMessage = null
                            downloadProgress = 0
                            isDownloading = false
                        }
                        val loadMoreAction: () -> Unit = {
                            if (!nextPageUrl.isNullOrBlank()) {
                                scope.launch {
                                    isLoadingMore = true
                                    try {
                                        val nextFeed = OpdsRepository.fetchFeed(cat, nextPageUrl)
                                        val merged = currentFeed.copy(
                                            nextPageUrl = nextFeed.nextPageUrl,
                                            entries = (currentFeed.entries + nextFeed.entries)
                                                .distinctBy { it.id }
                                        )
                                        feedStack = feedStack.dropLast(1) + OpdsFeedCrumb(
                                            title = currentCrumb?.title.orEmpty(),
                                            feed = merged
                                        )
                                    } catch (t: Throwable) {
                                        CustomToast.show(
                                            context,
                                            t.localizedMessage ?: context.getString(R.string.opds_load_error)
                                        )
                                    } finally {
                                        isLoadingMore = false
                                    }
                                }
                            }
                        }

                        if (isGridView) {
                            val pulsePhaseState = rememberCoverPulsePhase()
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
                            ) {
                                gridItems(
                                    items = entries,
                                    key = { it.id },
                                    contentType = { if (it.isBookEntry) "book" else "nav" },
                                    span = { entry ->
                                        if (entry.isBookEntry) GridItemSpan(1) else GridItemSpan(maxLineSpan)
                                    }
                                ) { entry ->
                                    if (entry.isBookEntry) {
                                        OpdsBookGridCard(
                                            entry = entry,
                                            pulsePhaseProvider = { pulsePhaseState.value },
                                            onClick = { openEntryDialog(entry) }
                                        )
                                    } else {
                                        OpdsNavigationEntryCard(
                                            entry = entry,
                                            glassSurface = glassSurface,
                                            glassBorder = glassBorder,
                                            goldAccent = goldAccent,
                                            onClick = {
                                                val href = entry.navigationHref
                                                if (!href.isNullOrBlank()) {
                                                    loadCatalogUrl(cat, href, pushCrumbTitle = entry.title)
                                                }
                                            }
                                        )
                                    }
                                }

                                if (!nextPageUrl.isNullOrBlank()) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        OpdsLoadMoreFooter(
                                            isLoadingMore = isLoadingMore,
                                            goldAccent = goldAccent,
                                            onLoadMore = loadMoreAction
                                        )
                                    }
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(
                                    items = entries,
                                    key = { it.id },
                                    contentType = { if (it.isBookEntry) "book" else "nav" }
                                ) { entry ->
                                    if (entry.isBookEntry) {
                                        OpdsBookEntryCard(
                                            entry = entry,
                                            goldAccent = goldAccent,
                                            onClick = { openEntryDialog(entry) }
                                        )
                                    } else {
                                        OpdsNavigationEntryCard(
                                            entry = entry,
                                            glassSurface = glassSurface,
                                            glassBorder = glassBorder,
                                            goldAccent = goldAccent,
                                            onClick = {
                                                val href = entry.navigationHref
                                                if (!href.isNullOrBlank()) {
                                                    loadCatalogUrl(cat, href, pushCrumbTitle = entry.title)
                                                }
                                            }
                                        )
                                    }
                                }

                                if (!nextPageUrl.isNullOrBlank()) {
                                    item {
                                        OpdsLoadMoreFooter(
                                            isLoadingMore = isLoadingMore,
                                            goldAccent = goldAccent,
                                            onLoadMore = loadMoreAction
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Add / Edit Catalog Glass Dialog
    if (showEditCatalogDialog) {
        OpdsEditCatalogDialog(
            initial = editingCatalog,
            onDismiss = { showEditCatalogDialog = false },
            onSave = { name, url, user, pass ->
                catalogs = OpdsCatalogStore.upsertCatalog(
                    context = context,
                    id = editingCatalog?.id,
                    name = name,
                    url = url,
                    username = user,
                    password = pass
                )
                showEditCatalogDialog = false
            }
        )
    }

    // Book Detail & Download Glass Dialog
    selectedEntry?.let { entry ->
        val cat = activeCatalog
        if (cat != null) {
            OpdsBookDetailDialog(
                entry = entry,
                isDownloading = isDownloading,
                downloadProgress = downloadProgress,
                downloadedBook = downloadedBook,
                statusMessage = downloadStatusMessage,
                onDismiss = {
                    if (!isDownloading) {
                        selectedEntry = null
                    }
                },
                onDownload = { acq ->
                    scope.launch {
                        isDownloading = true
                        downloadProgress = 0
                        downloadStatusMessage = null
                        val result = OpdsRepository.downloadAndImportBook(
                            context = context,
                            catalog = cat,
                            entry = entry,
                            acquisition = acq,
                            onProgress = { pct -> downloadProgress = pct }
                        )
                        isDownloading = false
                        if (result.success && result.book != null) {
                            downloadedBook = result.book
                            downloadStatusMessage = if (result.alreadyInLibrary) {
                                context.getString(R.string.opds_already_in_library)
                            } else {
                                context.getString(R.string.opds_downloaded_ready)
                            }
                            CustomToast.show(context, downloadStatusMessage.orEmpty())
                        } else {
                            downloadStatusMessage = result.message.ifBlank {
                                context.getString(R.string.opds_download_error)
                            }
                        }
                    }
                },
                onOpenBook = { book ->
                    selectedEntry = null
                    onOpenBookReader(book)
                }
            )
        }
    }
}
