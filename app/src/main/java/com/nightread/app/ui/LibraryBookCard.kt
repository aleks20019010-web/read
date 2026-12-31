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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookReadingStatus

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
