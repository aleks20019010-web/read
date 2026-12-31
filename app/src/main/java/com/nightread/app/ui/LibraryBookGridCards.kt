package com.nightread.app.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nightread.app.data.BookEntity
import com.nightread.app.data.CoverUriCache
import com.nightread.app.data.LibraryDisplayItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberVerifiedCoverUri(coverPath: String?): Uri? {
    val cachedInitial = remember(coverPath) { CoverUriCache.peekValidUri(coverPath) }
    val uriState = produceState<Uri?>(initialValue = cachedInitial, key1 = coverPath) {
        if (coverPath.isNullOrBlank()) {
            value = null
            return@produceState
        }
        if (CoverUriCache.hasFreshResult(coverPath)) {
            value = CoverUriCache.peekValidUri(coverPath)
            return@produceState
        }
        val resolved = withContext(Dispatchers.IO) {
            CoverUriCache.resolveOnIo(coverPath)
        }
        value = resolved
    }
    return uriState.value
}


// =========================================================
// 4. СЕТКА КНИГ (3 КОЛОНКИ С ПУЛЬСИРУЮЩИМИ 3D ОБЛОЖКАМИ)
// =========================================================
@Composable
internal fun GlassBookGrid(
    displayItems: List<LibraryDisplayItem>,
    scrollResetKey: String = "",
    isSelectionMode: Boolean = false,
    selectedSha1s: Set<String> = emptySet(),
    onBookClicked: (BookEntity) -> Unit,
    onSeriesClicked: (LibraryDisplayItem.SeriesGroup) -> Unit = {},
    onEnterSelectionMode: (BookEntity) -> Unit = {},
    onToggleSelection: (BookEntity) -> Unit = {},
    onEnterSeriesSelectionMode: (LibraryDisplayItem.SeriesGroup) -> Unit = {},
    onToggleSeriesSelection: (LibraryDisplayItem.SeriesGroup) -> Unit = {}
) {
    val gridState = rememberLazyGridState()
    var lastResetKey by remember { mutableStateOf(scrollResetKey) }
    LaunchedEffect(scrollResetKey) {
        if (scrollResetKey != lastResetKey) {
            lastResetKey = scrollResetKey
            if (displayItems.isNotEmpty() && !isSelectionMode) {
                gridState.scrollToItem(0)
            }
        }
    }

    val pulsePhaseState = rememberCoverPulsePhase()

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(3),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 24.dp, top = 4.dp)
    ) {
        items(
            items = displayItems,
            key = { it.stableKey }
        ) { item ->
            when (item) {
                is LibraryDisplayItem.SingleBook -> {
                    val book = item.book
                    val isSelected = selectedSha1s.contains(book.sha1)
                    GlassBookCard(
                        book = book,
                        pulsePhaseProvider = { pulsePhaseState.value },
                        isSelectionMode = isSelectionMode,
                        isSelected = isSelected,
                        onClicked = {
                            if (isSelectionMode) onToggleSelection(book) else onBookClicked(book)
                        },
                        onLongClicked = {
                            if (isSelectionMode) onToggleSelection(book) else onEnterSelectionMode(book)
                        }
                    )
                }
                is LibraryDisplayItem.SeriesGroup -> {
                    GlassSeriesCard(
                        group = item,
                        pulsePhaseProvider = { pulsePhaseState.value },
                        isSelectionMode = isSelectionMode,
                        selectedSha1s = selectedSha1s,
                        onClicked = {
                            if (isSelectionMode) onToggleSeriesSelection(item) else onSeriesClicked(item)
                        },
                        onLongClicked = {
                            if (isSelectionMode) onToggleSeriesSelection(item) else onEnterSeriesSelectionMode(item)
                        }
                    )
                }
            }
        }
    }
}
