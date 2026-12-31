package com.nightread.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nightread.app.R
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.LibraryDisplayItem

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
