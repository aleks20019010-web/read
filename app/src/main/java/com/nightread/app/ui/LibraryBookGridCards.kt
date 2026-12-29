package com.nightread.app.ui

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nightread.app.R
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.CoverUriCache
import com.nightread.app.data.LibraryDisplayItem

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
        val resolved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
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
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GlassBookCard(
    book: BookEntity,
    pulseScale: Float = 1.0f,
    glowAlpha: Float = 0.35f,
    glintProgress: Float = -1f,
    pulsePhaseProvider: (() -> Float)? = null,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClicked: () -> Unit,
    onLongClicked: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val coverUri = rememberVerifiedCoverUri(book.coverPath)

    val glowColor = remember(book.coverGradientStart) {
        try {
            Color(android.graphics.Color.parseColor(book.coverGradientStart))
        } catch (_: Exception) {
            Color(0xFF4A6FA5)
        }
    }

    val fallbackGradient = remember(book.coverGradientStart, book.coverGradientEnd) {
        val start = try {
            Color(android.graphics.Color.parseColor(book.coverGradientStart))
        } catch (_: Exception) {
            Color(0xFF1A233A)
        }
        val end = try {
            Color(android.graphics.Color.parseColor(book.coverGradientEnd))
        } catch (_: Exception) {
            Color(0xFF0D121F)
        }
        Brush.linearGradient(listOf(start, end))
    }

    val goldAccent = Color(0xFFE5C07B)
    val progressFraction = remember(book.currentProgressChar, book.currentPageIndex, book.totalCharacters) {
        BookReadingStatus.progressFraction(book)
    }
    val isFinished = remember(book.currentProgressChar, book.currentPageIndex, book.totalCharacters) {
        BookReadingStatus.isFinished(book)
    }
    val isReading = remember(book.currentProgressChar, book.currentPageIndex, book.totalCharacters) {
        BookReadingStatus.isReading(book)
    }

    val initialLetter = remember(book.title) {
        book.title.trim().firstOrNull()?.uppercase() ?: "К"
    }

    Box(
        modifier = Modifier
            .height(280.dp)
            .shadow(10.dp, RoundedCornerShape(14.dp), spotColor = colorScheme.outlineVariant)
            .clip(RoundedCornerShape(14.dp))
            .background(
                brush = Brush.verticalGradient(
                    listOf(
                        Color(0xFF1E273D).copy(alpha = 0.80f),
                        Color(0xFF111827).copy(alpha = 0.90f)
                    )
                )
            )
            .combinedClickable(
                onClick = { onClicked() },
                onLongClick = { onLongClicked() }
            )
            .drawBehind {
                when {
                    isSelectionMode && isSelected -> {
                        drawRoundRect(
                            color = colorScheme.primary,
                            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                            size = Size(size.width - 4f, size.height - 4f),
                            topLeft = Offset(2f, 2f),
                            style = Stroke(width = 3.dp.toPx())
                        )
                    }
                    isReading -> {
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    goldAccent.copy(alpha = 0.70f),
                                    colorScheme.outline.copy(alpha = 0.20f),
                                    goldAccent.copy(alpha = 0.45f)
                                )
                            ),
                            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                            size = Size(size.width - 2f, size.height - 2f),
                            topLeft = Offset(1f, 1f),
                            style = Stroke(width = 1.6f)
                        )
                    }
                    isFinished -> {
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    goldAccent.copy(alpha = 0.42f),
                                    colorScheme.outline.copy(alpha = 0.16f),
                                    goldAccent.copy(alpha = 0.28f)
                                )
                            ),
                            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                            size = Size(size.width - 2f, size.height - 2f),
                            topLeft = Offset(1f, 1f),
                            style = Stroke(width = 1.3f)
                        )
                    }
                    else -> {
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    colorScheme.tertiary.copy(alpha = 0.45f),
                                    colorScheme.outline.copy(alpha = 0.18f),
                                    colorScheme.tertiary.copy(alpha = 0.35f)
                                )
                            ),
                            cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                            size = Size(size.width - 2f, size.height - 2f),
                            topLeft = Offset(1f, 1f),
                            style = Stroke(width = 1.2f)
                        )
                    }
                }
            }
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(195.dp)
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val phase = pulsePhaseProvider?.invoke()
                            val currentScale = if (phase != null) CoverPulseEffect.pulseScale(phase) else pulseScale
                            val currentAlpha = if (phase != null) CoverPulseEffect.glowAlpha(phase) else glowAlpha
                            scaleX = currentScale * 1.04f
                            scaleY = currentScale * 1.04f
                            alpha = currentAlpha
                        }
                        .background(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    glowColor.copy(alpha = 0.65f),
                                    glowColor.copy(alpha = 0.15f),
                                    Color.Transparent
                                )
                            ),
                            shape = RoundedCornerShape(12.dp)
                        )
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val phase = pulsePhaseProvider?.invoke()
                            val currentScale = if (phase != null) CoverPulseEffect.pulseScale(phase) else pulseScale
                            scaleX = currentScale
                            scaleY = currentScale
                        }
                        .shadow(8.dp, RoundedCornerShape(10.dp), spotColor = Color.Black)
                        .clip(RoundedCornerShape(10.dp))
                        .background(brush = fallbackGradient)
                        .border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(10.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (coverUri != null) {
                        AsyncImage(
                            model = coverUri,
                            contentDescription = book.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            text = initialLetter,
                            color = goldAccent.copy(alpha = 0.92f),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(16.dp)
                            .align(Alignment.CenterStart)
                            .background(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color(0x66000000),
                                        Color(0x22FFFFFF),
                                        Color.Transparent
                                    )
                                )
                            )
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(2.5.dp)
                            .align(Alignment.CenterEnd)
                            .background(
                                if (isReading || isFinished) goldAccent.copy(alpha = 0.28f)
                                else Color.White.copy(alpha = 0.28f)
                            )
                    )

                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .drawBehind {
                                val phase = pulsePhaseProvider?.invoke()
                                val progress = if (phase != null) {
                                    CoverPulseEffect.glintProgress(phase)
                                } else {
                                    glintProgress
                                }
                                drawCoverPeakGlint(
                                    progress = progress,
                                    tint = if (isReading) Color(0xFFFFE7B3) else Color(0xFFFFF6E3)
                                )
                            }
                    )

                    if (book.isFavorite) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(5.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(Color(0xBF0F172A))
                                .border(0.8.dp, goldAccent.copy(alpha = 0.6f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = goldAccent,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }

                    if (isFinished && !isSelectionMode) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(5.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(goldAccent),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = Color(0xFF12141A),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }

                    if (progressFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .align(Alignment.BottomCenter)
                                .background(Color.Black.copy(alpha = 0.45f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(progressFraction)
                                    .background(colorScheme.primary)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.Top
            ) {
                Text(
                    text = book.title.ifBlank { "Без названия" },
                    color = colorScheme.onSurface,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    lineHeight = 14.sp
                )

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = book.author?.takeIf { it.isNotBlank() } ?: "Неизвестный автор",
                    color = colorScheme.secondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start
                )

                if (!book.series.isNullOrBlank()) {
                    Text(
                        text = book.series,
                        color = goldAccent.copy(alpha = 0.85f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start
                    )
                }
            }
        }

        if (isSelectionMode) {
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(colorScheme.primary.copy(alpha = 0.22f))
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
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
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GlassSeriesCard(
    group: LibraryDisplayItem.SeriesGroup,
    pulseScale: Float = 1.0f,
    glowAlpha: Float = 0.35f,
    glintProgress: Float = -1f,
    pulsePhaseProvider: (() -> Float)? = null,
    isSelectionMode: Boolean = false,
    selectedSha1s: Set<String> = emptySet(),
    onClicked: () -> Unit,
    onLongClicked: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val goldAccent = Color(0xFFE5C07B)
    val leadBook = group.leadBook
    val coverUri = rememberVerifiedCoverUri(leadBook.coverPath)
    val secondaryCoverUri = rememberVerifiedCoverUri(group.stackCoverPaths.getOrNull(1))

    val glowColor = remember(leadBook.coverGradientStart) {
        try {
            Color(android.graphics.Color.parseColor(leadBook.coverGradientStart))
        } catch (_: Exception) {
            Color(0xFF4A6FA5)
        }
    }

    val fallbackGradient = remember(leadBook.coverGradientStart, leadBook.coverGradientEnd) {
        val start = try {
            Color(android.graphics.Color.parseColor(leadBook.coverGradientStart))
        } catch (_: Exception) {
            Color(0xFF1A233A)
        }
        val end = try {
            Color(android.graphics.Color.parseColor(leadBook.coverGradientEnd))
        } catch (_: Exception) {
            Color(0xFF0D121F)
        }
        Brush.linearGradient(listOf(start, end))
    }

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
            .height(280.dp)
            .shadow(10.dp, RoundedCornerShape(14.dp), spotColor = colorScheme.outlineVariant)
            .clip(RoundedCornerShape(14.dp))
            .background(
                brush = Brush.verticalGradient(
                    listOf(
                        Color(0xFF212B44).copy(alpha = 0.86f),
                        Color(0xFF12192A).copy(alpha = 0.94f)
                    )
                )
            )
            .combinedClickable(
                onClick = onClicked,
                onLongClick = onLongClicked
            )
            .drawBehind {
                if (isSelectionMode && (allSelected || partialSelected)) {
                    drawRoundRect(
                        color = if (allSelected) colorScheme.primary else goldAccent,
                        cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                        size = Size(size.width - 4f, size.height - 4f),
                        topLeft = Offset(2f, 2f),
                        style = Stroke(width = 3.dp.toPx())
                    )
                } else {
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                goldAccent.copy(alpha = 0.55f),
                                colorScheme.outline.copy(alpha = 0.22f),
                                goldAccent.copy(alpha = 0.35f)
                            )
                        ),
                        cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                        size = Size(size.width - 2f, size.height - 2f),
                        topLeft = Offset(1f, 1f),
                        style = Stroke(width = 1.4f)
                    )
                }
            }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(195.dp)
                    .padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val phase = pulsePhaseProvider?.invoke()
                            val currentScale = if (phase != null) CoverPulseEffect.pulseScale(phase) else pulseScale
                            val currentAlpha = if (phase != null) CoverPulseEffect.glowAlpha(phase) else glowAlpha
                            scaleX = currentScale * 1.03f
                            scaleY = currentScale * 1.03f
                            alpha = currentAlpha
                        }
                        .background(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    glowColor.copy(alpha = 0.6f),
                                    glowColor.copy(alpha = 0.12f),
                                    Color.Transparent
                                )
                            ),
                            shape = RoundedCornerShape(12.dp)
                        )
                )

                // Back stacked card 2
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 7.dp, bottom = 7.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF28344E).copy(alpha = 0.85f))
                        .border(1.dp, goldAccent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                )

                // Back stacked card 1
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 3.dp, end = 3.dp, top = 3.dp, bottom = 3.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1E283F))
                        .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
                ) {
                    if (secondaryCoverUri != null) {
                        AsyncImage(
                            model = secondaryCoverUri,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            alpha = 0.55f
                        )
                    }
                }

                // Front lead cover
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 6.dp, end = 6.dp)
                        .graphicsLayer {
                            val phase = pulsePhaseProvider?.invoke()
                            val currentScale = if (phase != null) CoverPulseEffect.pulseScale(phase) else pulseScale
                            scaleX = currentScale
                            scaleY = currentScale
                        }
                        .shadow(8.dp, RoundedCornerShape(10.dp), spotColor = Color.Black)
                        .clip(RoundedCornerShape(10.dp))
                        .background(brush = fallbackGradient)
                        .border(1.dp, goldAccent.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (coverUri != null) {
                        AsyncImage(
                            model = coverUri,
                            contentDescription = group.seriesName,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            text = group.seriesName.trim().firstOrNull()?.uppercase() ?: "С",
                            color = goldAccent.copy(alpha = 0.9f),
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .drawBehind {
                                val phase = pulsePhaseProvider?.invoke()
                                val progress = if (phase != null) {
                                    CoverPulseEffect.glintProgress(phase)
                                } else {
                                    glintProgress
                                }
                                drawCoverPeakGlint(progress, tint = Color(0xFFFFF6E3))
                            }
                    )

                    if (seriesProgress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .align(Alignment.BottomCenter)
                                .background(Color.Black.copy(alpha = 0.45f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(seriesProgress)
                                    .background(goldAccent)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.Top
            ) {
                Text(
                    text = group.seriesName,
                    color = colorScheme.onSurface,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 14.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                if (!group.commonAuthor.isNullOrBlank()) {
                    Text(
                        text = group.commonAuthor,
                        color = colorScheme.secondary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = stringResource(
                        R.string.library_series_card_subtitle,
                        group.finishedCount,
                        group.books.size
                    ),
                    color = goldAccent.copy(alpha = 0.92f),
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isSelectionMode) {
            if (allSelected || partialSelected) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            (if (allSelected) colorScheme.primary else goldAccent).copy(alpha = 0.20f)
                        )
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            allSelected -> colorScheme.primary
                            partialSelected -> goldAccent
                            else -> Color(0xFF0F172A).copy(alpha = 0.72f)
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

