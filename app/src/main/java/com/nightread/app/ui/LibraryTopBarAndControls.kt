package com.nightread.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nightread.app.R

// =========================================================
// 3. ВЕРХНЯЯ СТЕКЛЯННАЯ ПЛАШКА С СЕРЕБРОМ
// =========================================================
@Composable
internal fun GlassmorphicTopBar(
    title: String = "Библиотека",
    bookCount: Int,
    isSelectionMode: Boolean = false,
    selectedCount: Int = 0,
    isSeriesGroupingEnabled: Boolean = false,
    isGridView: Boolean = true,
    onToggleSeriesGrouping: () -> Unit = {},
    onMenuClicked: () -> Unit,
    onScanClicked: () -> Unit,
    onSearchClicked: () -> Unit,
    onViewModeClicked: () -> Unit,
    onManualImportClicked: () -> Unit,
    onSortClicked: () -> Unit,
    onStartSelectionModeClicked: () -> Unit = {},
    onSelectAllClicked: () -> Unit = {},
    onExitSelectionMode: () -> Unit = {},
    onBatchDeleteClicked: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val goldAccent = Color(0xFFE5C07B)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .height(64.dp)
            .shadow(16.dp, RoundedCornerShape(20.dp), spotColor = colorScheme.outlineVariant)
            .clip(RoundedCornerShape(20.dp))
            .background(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFF222B40).copy(alpha = 0.8f),
                        Color(0xFF1A2234).copy(alpha = 0.7f),
                        Color(0xFF25304A).copy(alpha = 0.8f)
                    )
                )
            )
            .drawBehind {
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            goldAccent.copy(alpha = 0.72f),
                            colorScheme.outline.copy(alpha = 0.25f),
                            colorScheme.tertiary.copy(alpha = 0.45f)
                        )
                    ),
                    cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
                    size = Size(size.width - 2f, size.height - 2f),
                    topLeft = Offset(1f, 1f),
                    style = Stroke(width = 1.5f)
                )
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF2A3754).copy(alpha = 0.6f))
                        .clickable {
                            if (isSelectionMode) onExitSelectionMode() else onMenuClicked()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelectionMode) Icons.Default.Close else Icons.Default.Menu,
                        contentDescription = if (isSelectionMode) "Отменить выбор" else "Menu",
                        tint = goldAccent,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Column {
                    Text(
                        text = if (isSelectionMode) "Выбрано: $selectedCount" else title,
                        color = colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isSelectionMode) "из $bookCount книг" else "$bookCount книг",
                        color = goldAccent.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (isSelectionMode) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassActionIcon(
                        imageVector = Icons.Default.DoneAll,
                        description = if (selectedCount >= bookCount && bookCount > 0) "Снять выделение" else "Выбрать все",
                        isActive = selectedCount >= bookCount && bookCount > 0,
                        onClick = onSelectAllClicked
                    )
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(
                                if (selectedCount > 0) Color(0xFFEF4444).copy(alpha = 0.25f)
                                else Color(0xFF222C44).copy(alpha = 0.35f)
                            )
                            .clickable(enabled = selectedCount > 0) { onBatchDeleteClicked() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Удалить выбранные",
                            tint = if (selectedCount > 0) Color(0xFFFF6B6B) else colorScheme.secondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (bookCount > 0) {
                        GlassActionIcon(
                            imageVector = Icons.Default.Checklist,
                            description = "Выбрать книги",
                            onClick = onStartSelectionModeClicked
                        )
                    }
                    GlassActionIcon(
                        imageVector = Icons.Default.CollectionsBookmark,
                        description = stringResource(R.string.library_group_series_toggle),
                        isActive = isSeriesGroupingEnabled,
                        activeTint = goldAccent,
                        onClick = onToggleSeriesGrouping
                    )
                    GlassActionIcon(Icons.Default.Refresh, "Сканировать книги") { onScanClicked() }
                    GlassActionIcon(
                        imageVector = Icons.Default.Search,
                        description = "Поиск книг",
                        idleTint = goldAccent.copy(alpha = 0.92f),
                        onClick = onSearchClicked
                    )
                    GlassActionIcon(
                        imageVector = if (isGridView) Icons.Default.ViewAgenda else Icons.Default.GridView,
                        description = "Смена вида",
                        onClick = onViewModeClicked
                    )
                    GlassActionIcon(Icons.Default.FolderOpen, "Ручной импорт") { onManualImportClicked() }
                    GlassActionIcon(Icons.Default.Sort, "Сортировка") { onSortClicked() }
                }
            }
        }
    }
}

@Composable
private fun GlassActionIcon(
    imageVector: ImageVector,
    description: String,
    isActive: Boolean = false,
    activeTint: Color = Color(0xFFE5C07B),
    idleTint: Color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.9f),
    onClick: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(
                if (isActive) activeTint.copy(alpha = 0.22f)
                else Color(0xFF222C44).copy(alpha = 0.5f)
            )
            .then(
                if (isActive) {
                    Modifier.border(1.dp, activeTint.copy(alpha = 0.75f), CircleShape)
                } else {
                    Modifier
                }
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = description,
            tint = if (isActive) activeTint else idleTint,
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
internal fun SelectionBatchActionsBar(
    selectedCount: Int,
    allSelectedFavorite: Boolean,
    allSelectedWantToRead: Boolean,
    onBatchShelvesClicked: () -> Unit,
    onBatchStatusClicked: () -> Unit,
    onBatchFavoriteClicked: () -> Unit,
    onBatchWantToReadClicked: () -> Unit,
    onBatchDeleteClicked: () -> Unit
) {
    val enabled = selectedCount > 0
    val goldAccent = Color(0xFFE5C07B)
    val dangerAccent = Color(0xFFFF6B6B)

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 14.dp)
    ) {
        item {
            BatchActionPill(
                icon = Icons.Default.Bookmarks,
                label = stringResource(R.string.batch_action_shelves),
                enabled = enabled,
                tint = goldAccent,
                isHighlighted = false,
                onClick = onBatchShelvesClicked
            )
        }
        item {
            BatchActionPill(
                icon = Icons.Default.TaskAlt,
                label = stringResource(R.string.batch_action_status),
                enabled = enabled,
                tint = goldAccent,
                isHighlighted = false,
                onClick = onBatchStatusClicked
            )
        }
        item {
            BatchActionPill(
                icon = if (allSelectedFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                label = stringResource(R.string.shelf_favorite),
                enabled = enabled,
                tint = goldAccent,
                isHighlighted = enabled && allSelectedFavorite,
                onClick = onBatchFavoriteClicked
            )
        }
        item {
            BatchActionPill(
                icon = if (allSelectedWantToRead) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                label = stringResource(R.string.shelf_want_to_read),
                enabled = enabled,
                tint = goldAccent,
                isHighlighted = enabled && allSelectedWantToRead,
                onClick = onBatchWantToReadClicked
            )
        }
        item {
            BatchActionPill(
                icon = Icons.Default.Delete,
                label = stringResource(R.string.batch_action_delete),
                enabled = enabled,
                tint = dangerAccent,
                isHighlighted = false,
                onClick = onBatchDeleteClicked
            )
        }
    }
}

@Composable
private fun BatchActionPill(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color,
    isHighlighted: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val contentAlpha = if (enabled) 1f else 0.42f
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    !enabled -> Color(0xFF1A2234).copy(alpha = 0.45f)
                    isHighlighted -> tint.copy(alpha = 0.22f)
                    else -> Color(0xFF1A2234).copy(alpha = 0.84f)
                }
            )
            .border(
                width = 1.dp,
                color = when {
                    !enabled -> colorScheme.outline.copy(alpha = 0.18f)
                    isHighlighted -> tint.copy(alpha = 0.88f)
                    else -> tint.copy(alpha = 0.36f)
                },
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint.copy(alpha = contentAlpha),
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = label,
            color = (if (isHighlighted || tint == Color(0xFFFF6B6B)) tint else colorScheme.onSurface).copy(alpha = contentAlpha),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}


@Composable
internal fun ShelfFilterBar(
    filters: List<Pair<String, String>>,
    selectedKey: String,
    onFilterSelected: (String) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val goldAccent = Color(0xFFE5C07B)
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 14.dp)
    ) {
        items(
            items = filters,
            key = { it.first }
        ) { (key, label) ->
            val isSelected = key == selectedKey
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        if (isSelected) goldAccent.copy(alpha = 0.20f)
                        else Color(0xFF1A2234).copy(alpha = 0.72f)
                    )
                    .border(
                        width = 1.dp,
                        color = if (isSelected) goldAccent.copy(alpha = 0.85f)
                        else colorScheme.outline.copy(alpha = 0.30f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .clickable { onFilterSelected(key) }
                    .padding(horizontal = 13.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (isSelected) goldAccent else colorScheme.onSurface.copy(alpha = 0.82f),
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// =========================================================
// 5. ПУСТОЙ ЭКРАН В СТИЛЕ СТЕКЛОМОРФИЗМ
// =========================================================
@Composable
internal fun GlassEmptyState(
    isShelfFiltered: Boolean = false,
    onResetShelfFilter: () -> Unit = {},
    onScanClicked: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val goldAccent = Color(0xFFE5C07B)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(90.dp)
                .shadow(16.dp, CircleShape, spotColor = goldAccent)
                .clip(CircleShape)
                .background(Color(0xFF1C2740).copy(alpha = 0.8f))
                .drawBehind {
                    drawCircle(
                        brush = Brush.linearGradient(
                            listOf(goldAccent, colorScheme.outline)
                        ),
                        style = Stroke(width = 2f)
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isShelfFiltered) Icons.Default.FilterList else Icons.Default.FolderOpen,
                contentDescription = null,
                tint = goldAccent,
                modifier = Modifier.size(42.dp)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = if (isShelfFiltered) {
                stringResource(R.string.shelf_empty_title)
            } else {
                "Библиотека пуста"
            },
            color = colorScheme.onSurface,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (isShelfFiltered) {
                stringResource(R.string.shelf_empty_subtitle)
            } else {
                "Начните сканирование устройства или добавьте файлы книг"
            },
            color = colorScheme.secondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(32.dp))

        Button(
            onClick = if (isShelfFiltered) onResetShelfFilter else onScanClicked,
            colors = ButtonDefaults.buttonColors(
                containerColor = colorScheme.primary
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .height(50.dp)
                .width(220.dp)
                .shadow(8.dp, RoundedCornerShape(14.dp), spotColor = goldAccent)
        ) {
            Icon(
                imageVector = if (isShelfFiltered) Icons.Default.DoneAll else Icons.Default.Refresh,
                contentDescription = null,
                tint = colorScheme.onPrimary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = if (isShelfFiltered) {
                    stringResource(R.string.shelf_show_all_button)
                } else {
                    "Сканировать"
                },
                color = colorScheme.onPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
