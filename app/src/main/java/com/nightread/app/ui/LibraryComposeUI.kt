package com.nightread.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nightread.app.data.BookEntity
import com.nightread.app.data.LibraryDisplayItem
import kotlinx.coroutines.delay

// =========================================================
// 1. ГЛАВНАЯ ТОЧКА ВХОДА (МАТЕРИАЛ 3 СТЕКЛОМОРФИЗМ)
// =========================================================
@Composable
fun LibraryComposeUI(
    books: List<BookEntity>,
    headerTitle: String = "Библиотека",
    sortOption: String = "",
    isScanning: Boolean = false,
    scanProgressText: String = "",
    isGridView: Boolean = true,
    isSearchActive: Boolean = false,
    searchQuery: String = "",
    isSelectionMode: Boolean = false,
    selectedSha1s: Set<String> = emptySet(),
    displayItems: List<LibraryDisplayItem> = books.map { LibraryDisplayItem.SingleBook(it) },
    isSeriesGroupingEnabled: Boolean = false,
    onToggleSeriesGrouping: () -> Unit = {},
    shelfFilters: List<Pair<String, String>> = emptyList(),
    selectedShelfFilter: String = "__all__",
    onShelfFilterSelected: (String) -> Unit = {},
    allSelectedFavorite: Boolean = false,
    allSelectedWantToRead: Boolean = false,
    onBatchShelvesClicked: () -> Unit = {},
    onBatchStatusClicked: () -> Unit = {},
    onBatchFavoriteClicked: () -> Unit = {},
    onBatchWantToReadClicked: () -> Unit = {},
    onSearchQueryChanged: (String) -> Unit = {},
    onSearchActiveChanged: (Boolean) -> Unit = {},
    onGlobalSearchClicked: () -> Unit = {},
    onScanClicked: () -> Unit,
    onSearchClicked: () -> Unit = {},
    onViewModeClicked: () -> Unit = {},
    onManualImportClicked: () -> Unit = {},
    onSortClicked: () -> Unit = {},
    onCancelScanClicked: () -> Unit = {},
    onMenuClicked: () -> Unit,
    onBookClicked: (BookEntity) -> Unit,
    onSeriesClicked: (LibraryDisplayItem.SeriesGroup) -> Unit = {},
    onStartSelectionModeClicked: () -> Unit = {},
    onEnterSelectionMode: (BookEntity) -> Unit = {},
    onToggleSelection: (BookEntity) -> Unit = {},
    onEnterSeriesSelectionMode: (LibraryDisplayItem.SeriesGroup) -> Unit = {},
    onToggleSeriesSelection: (LibraryDisplayItem.SeriesGroup) -> Unit = {},
    onSelectAllClicked: () -> Unit = {},
    onExitSelectionMode: () -> Unit = {},
    onBatchDeleteClicked: () -> Unit = {}
) {
    var visibleBanner by remember { mutableStateOf(false) }

    LaunchedEffect(isScanning, scanProgressText) {
        if (isScanning) {
            visibleBanner = true
        } else if (scanProgressText.isNotEmpty()) {
            visibleBanner = true
            delay(3000)
            visibleBanner = false
        }
    }

    val colorScheme = MaterialTheme.colorScheme

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            GlassmorphicTopBar(
                title = headerTitle,
                bookCount = books.size,
                isSelectionMode = isSelectionMode,
                selectedCount = selectedSha1s.size,
                isSeriesGroupingEnabled = isSeriesGroupingEnabled,
                isGridView = isGridView,
                onToggleSeriesGrouping = onToggleSeriesGrouping,
                onMenuClicked = onMenuClicked,
                onScanClicked = onScanClicked,
                onSearchClicked = onSearchClicked,
                onViewModeClicked = onViewModeClicked,
                onManualImportClicked = onManualImportClicked,
                onSortClicked = onSortClicked,
                onStartSelectionModeClicked = onStartSelectionModeClicked,
                onSelectAllClicked = onSelectAllClicked,
                onExitSelectionMode = onExitSelectionMode,
                onBatchDeleteClicked = onBatchDeleteClicked
            )

            if (isSearchActive) {
                val focusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    focusRequester.requestFocus()
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .focusRequester(focusRequester),
                    placeholder = { Text("Поиск по названию или автору...", color = colorScheme.secondary) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFFE5C07B)) },
                    trailingIcon = {
                        IconButton(onClick = {
                            onSearchQueryChanged("")
                            onSearchActiveChanged(false)
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Закрыть поиск", tint = colorScheme.tertiary)
                        }
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colorScheme.primary,
                        unfocusedBorderColor = colorScheme.outline,
                        focusedTextColor = colorScheme.onSurface,
                        unfocusedTextColor = colorScheme.onSurface,
                        cursorColor = colorScheme.primary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(colorScheme.surface.copy(alpha = 0.85f))
                            .border(1.dp, Color(0x55E5C07B), RoundedCornerShape(999.dp))
                            .clickable { onGlobalSearchClicked() }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = Color(0xFFE5C07B),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Поиск по всем книгам, заметкам и закладкам",
                            color = colorScheme.onSurface,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            if (visibleBanner && (isScanning || scanProgressText.isNotEmpty())) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colorScheme.surface.copy(alpha = 0.85f))
                        .border(1.dp, Color(0xFFE5C07B).copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = Color(0xFFE5C07B),
                                strokeWidth = 2.5.dp
                            )
                        }
                        Text(
                            text = scanProgressText.ifEmpty { "Сканирование устройства..." },
                            color = colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (isScanning) {
                            TextButton(
                                onClick = onCancelScanClicked,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text(
                                    text = "Отмена",
                                    color = Color(0xFFFF5252),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
            if (isSelectionMode) {
                SelectionBatchActionsBar(
                    selectedCount = selectedSha1s.size,
                    allSelectedFavorite = allSelectedFavorite,
                    allSelectedWantToRead = allSelectedWantToRead,
                    onBatchShelvesClicked = onBatchShelvesClicked,
                    onBatchStatusClicked = onBatchStatusClicked,
                    onBatchFavoriteClicked = onBatchFavoriteClicked,
                    onBatchWantToReadClicked = onBatchWantToReadClicked,
                    onBatchDeleteClicked = onBatchDeleteClicked
                )
            } else if (shelfFilters.size > 1) {
                ShelfFilterBar(
                    filters = shelfFilters,
                    selectedKey = selectedShelfFilter,
                    onFilterSelected = onShelfFilterSelected
                )
            }

            if (displayItems.isEmpty()) {
                val isShelfFiltered = shelfFilters.size > 1 && selectedShelfFilter != "__all__"
                GlassEmptyState(
                    isShelfFiltered = isShelfFiltered,
                    onResetShelfFilter = { onShelfFilterSelected("__all__") },
                    onScanClicked = onScanClicked
                )
            } else {
                val scrollResetKey = "$sortOption|$selectedShelfFilter|$isSeriesGroupingEnabled"
                if (isGridView) {
                    GlassBookGrid(
                        displayItems = displayItems,
                        scrollResetKey = scrollResetKey,
                        isSelectionMode = isSelectionMode,
                        selectedSha1s = selectedSha1s,
                        onBookClicked = onBookClicked,
                        onSeriesClicked = onSeriesClicked,
                        onEnterSelectionMode = onEnterSelectionMode,
                        onToggleSelection = onToggleSelection,
                        onEnterSeriesSelectionMode = onEnterSeriesSelectionMode,
                        onToggleSeriesSelection = onToggleSeriesSelection
                    )
                } else {
                    GlassBookList(
                        displayItems = displayItems,
                        scrollResetKey = scrollResetKey,
                        isSelectionMode = isSelectionMode,
                        selectedSha1s = selectedSha1s,
                        onBookClicked = onBookClicked,
                        onSeriesClicked = onSeriesClicked,
                        onEnterSelectionMode = onEnterSelectionMode,
                        onToggleSelection = onToggleSelection,
                        onEnterSeriesSelectionMode = onEnterSeriesSelectionMode,
                        onToggleSeriesSelection = onToggleSeriesSelection
                    )
                }
            }
        }
    }
}
