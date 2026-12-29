package com.nightread.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nightread.app.R
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.LibraryDisplayItem

@Composable
internal fun GlassBookList(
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
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var lastResetKey by remember { mutableStateOf(scrollResetKey) }
    LaunchedEffect(scrollResetKey) {
        if (scrollResetKey != lastResetKey) {
            lastResetKey = scrollResetKey
            if (displayItems.isNotEmpty() && !isSelectionMode) {
                listState.scrollToItem(0)
            }
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp),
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
                    GlassBookRowItem(
                        book = book,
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
                    GlassSeriesRowItem(
                        group = item,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GlassBookRowItem(
    book: BookEntity,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClicked: () -> Unit,
    onLongClicked: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val coverUri = rememberVerifiedCoverUri(book.coverPath)

    val goldAccent = Color(0xFFE5C07B)
    val progress = BookReadingStatus.progressFraction(book)
    val isFinished = BookReadingStatus.isFinished(book)
    val isReading = BookReadingStatus.isReading(book)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(88.dp)
            .shadow(8.dp, RoundedCornerShape(14.dp), spotColor = colorScheme.outlineVariant)
            .clip(RoundedCornerShape(14.dp))
            .background(
                brush = Brush.horizontalGradient(
                    listOf(
                        if (isSelectionMode && isSelected) colorScheme.primary.copy(alpha = 0.25f) else Color(0xFF202A42).copy(alpha = 0.8f),
                        if (isSelectionMode && isSelected) colorScheme.primary.copy(alpha = 0.14f) else Color(0xFF131A2B).copy(alpha = 0.9f)
                    )
                )
            )
            .combinedClickable(
                onClick = { onClicked() },
                onLongClick = { onLongClicked() }
            )
            .border(
                width = when {
                    isSelectionMode && isSelected -> 2.dp
                    isReading -> 1.2.dp
                    else -> 1.dp
                },
                color = when {
                    isSelectionMode && isSelected -> colorScheme.primary
                    isReading -> goldAccent.copy(alpha = 0.60f)
                    isFinished -> goldAccent.copy(alpha = 0.35f)
                    else -> colorScheme.outline.copy(alpha = 0.3f)
                },
                shape = RoundedCornerShape(14.dp)
            )
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(52.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF2E3B55))
            ) {
                if (coverUri != null) {
                    coil.compose.AsyncImage(
                        model = coverUri,
                        contentDescription = book.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Book,
                            contentDescription = null,
                            tint = goldAccent.copy(alpha = 0.78f),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                if (book.isFavorite) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(3.dp)
                            .size(15.dp)
                            .clip(CircleShape)
                            .background(Color(0xBF0F172A))
                            .border(0.7.dp, goldAccent.copy(alpha = 0.65f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = goldAccent,
                            modifier = Modifier.size(9.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = book.title.ifEmpty { "Без названия" },
                    color = colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = book.author?.ifEmpty { "Неизвестный автор" } ?: "Неизвестный автор",
                    color = colorScheme.secondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceVariant
                )
            }

            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) colorScheme.primary
                            else Color(0xFF0F172A).copy(alpha = 0.7f)
                        )
                        .border(
                            width = 1.5.dp,
                            color = if (isSelected) colorScheme.onPrimary else Color.White.copy(alpha = 0.85f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Выбрано",
                            tint = colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            } else if (isFinished) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(goldAccent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = Color(0xFF12141A),
                        modifier = Modifier.size(12.dp)
                    )
                }
            } else if (isReading && progress > 0f) {
                Text(
                    text = "${(progress * 100).toInt().coerceIn(1, 99)}%",
                    color = goldAccent.copy(alpha = 0.92f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GlassSeriesRowItem(
    group: LibraryDisplayItem.SeriesGroup,
    isSelectionMode: Boolean = false,
    selectedSha1s: Set<String> = emptySet(),
    onClicked: () -> Unit,
    onLongClicked: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val goldAccent = Color(0xFFE5C07B)
    val leadBook = group.leadBook
    val coverUri = rememberVerifiedCoverUri(leadBook.coverPath)
    val seriesProgress = remember(group.books) {
        if (group.books.isEmpty()) 0f
        else group.books.map { BookReadingStatus.progressFraction(it) }.average().toFloat().coerceIn(0f, 1f)
    }
    val selectedCount = remember(group.books, selectedSha1s) {
        group.books.count { it.sha1 in selectedSha1s }
    }
    val allSelected = selectedCount == group.books.size && group.books.isNotEmpty()
    val partialSelected = selectedCount in 1 until group.books.size

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .shadow(8.dp, RoundedCornerShape(14.dp), spotColor = colorScheme.outlineVariant)
            .clip(RoundedCornerShape(14.dp))
            .background(
                brush = Brush.horizontalGradient(
                    listOf(
                        if (isSelectionMode && (allSelected || partialSelected)) colorScheme.primary.copy(alpha = 0.24f) else Color(0xFF222D47).copy(alpha = 0.85f),
                        if (isSelectionMode && (allSelected || partialSelected)) colorScheme.primary.copy(alpha = 0.14f) else Color(0xFF131A2B).copy(alpha = 0.92f)
                    )
                )
            )
            .combinedClickable(
                onClick = onClicked,
                onLongClick = onLongClicked
            )
            .border(
                width = if (isSelectionMode && (allSelected || partialSelected)) 2.dp else 1.dp,
                color = when {
                    isSelectionMode && allSelected -> colorScheme.primary
                    isSelectionMode && partialSelected -> goldAccent
                    else -> goldAccent.copy(alpha = 0.35f)
                },
                shape = RoundedCornerShape(14.dp)
            )
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(56.dp)
                    .fillMaxHeight()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 5.dp, bottom = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF33415E))
                        .border(0.8.dp, goldAccent.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = 5.dp, top = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF2E3B55))
                        .border(1.dp, goldAccent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                ) {
                    if (coverUri != null) {
                        AsyncImage(
                            model = coverUri,
                            contentDescription = group.seriesName,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.CollectionsBookmark,
                                contentDescription = null,
                                tint = goldAccent.copy(alpha = 0.8f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = group.seriesName,
                    color = colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = buildString {
                        if (!group.commonAuthor.isNullOrBlank()) {
                            append(group.commonAuthor)
                            append(" • ")
                        }
                        append(
                            stringResource(
                                R.string.library_series_card_subtitle,
                                group.finishedCount,
                                group.books.size
                            )
                        )
                    },
                    color = goldAccent.copy(alpha = 0.9f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { seriesProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = goldAccent,
                    trackColor = colorScheme.surfaceVariant
                )
            }

            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                allSelected -> colorScheme.primary
                                partialSelected -> goldAccent
                                else -> Color(0xFF0F172A).copy(alpha = 0.7f)
                            }
                        )
                        .border(
                            width = 1.5.dp,
                            color = if (allSelected || partialSelected) colorScheme.onPrimary else Color.White.copy(alpha = 0.85f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        allSelected -> Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Выбрано",
                            tint = colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        partialSelected -> Icon(
                            imageVector = Icons.Default.Remove,
                            contentDescription = "Частично выбрано",
                            tint = Color(0xFF0F172A),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}