package com.nightread.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.nightread.app.R
import com.nightread.app.data.opds.OpdsEntry
import kotlin.math.abs

@Composable
internal fun OpdsNavigationEntryCard(
    entry: OpdsEntry,
    glassSurface: Color,
    glassBorder: Color,
    goldAccent: Color,
    onClick: () -> Unit
) {
    Surface(
        color = glassSurface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, glassBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !entry.navigationHref.isNullOrBlank(), onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.FolderOpen,
                contentDescription = null,
                tint = goldAccent,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    color = Color.White,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (entry.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = entry.summary,
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.6f)
            )
        }
    }
}

@Composable
internal fun OpdsLoadMoreFooter(
    isLoadingMore: Boolean,
    goldAccent: Color,
    onLoadMore: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isLoadingMore) {
            CircularProgressIndicator(
                color = goldAccent,
                modifier = Modifier.size(28.dp),
                strokeWidth = 2.5.dp
            )
        } else {
            OutlinedButton(
                onClick = onLoadMore,
                border = BorderStroke(1.dp, goldAccent.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.opds_load_more),
                    color = goldAccent
                )
            }
        }
    }
}

private val OpdsFallbackPalettes = listOf(
    Color(0xFF3A5A8C) to Color(0xFF14213D),
    Color(0xFF2F6F73) to Color(0xFF102A30),
    Color(0xFF5A4A8C) to Color(0xFF1C1635),
    Color(0xFF7A4B63) to Color(0xFF281622),
    Color(0xFF4A6FA5) to Color(0xFF132033),
    Color(0xFF6B5B45) to Color(0xFF231D15)
)

private fun opdsFallbackColors(seed: String): Pair<Color, Color> {
    val idx = abs(seed.hashCode()) % OpdsFallbackPalettes.size
    return OpdsFallbackPalettes[idx]
}

@Composable
internal fun OpdsBookCover3D(
    title: String,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    cornerRadiusDp: Int = 10,
    spineWidthDp: Int = 16,
    rightEdgeDp: Float = 2.5f,
    initialFontSizeSp: Float = 28f,
    pulsePhaseProvider: (() -> Float)? = null,
    formatBadge: String? = null
) {
    val context = LocalContext.current
    val (startColor, endColor) = remember(title) { opdsFallbackColors(title) }
    val fallbackGradient = remember(startColor, endColor) {
        Brush.linearGradient(listOf(startColor, endColor))
    }
    val initialLetter = remember(title) {
        title.trim().firstOrNull()?.uppercase() ?: "К"
    }
    val shape = RoundedCornerShape(cornerRadiusDp.dp)

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (pulsePhaseProvider != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val phase = pulsePhaseProvider()
                        val currentScale = CoverPulseEffect.pulseScale(phase)
                        val currentAlpha = CoverPulseEffect.glowAlpha(phase)
                        scaleX = currentScale * 1.04f
                        scaleY = currentScale * 1.04f
                        alpha = currentAlpha
                    }
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                startColor.copy(alpha = 0.65f),
                                startColor.copy(alpha = 0.15f),
                                Color.Transparent
                            )
                        ),
                        shape = RoundedCornerShape((cornerRadiusDp + 2).dp)
                    )
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (pulsePhaseProvider != null) {
                        Modifier.graphicsLayer {
                            val currentScale = CoverPulseEffect.pulseScale(pulsePhaseProvider())
                            scaleX = currentScale
                            scaleY = currentScale
                        }
                    } else {
                        Modifier
                    }
                )
                .shadow(8.dp, shape, spotColor = Color.Black)
                .clip(shape)
                .background(brush = fallbackGradient)
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.22f),
                    shape = shape
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initialLetter,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = initialFontSizeSp.sp,
                fontWeight = FontWeight.Bold
            )

            if (!imageUrl.isNullOrBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(imageUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Левый корешок (как bg_book_spine / GlassBookCard)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(spineWidthDp.dp)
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

            // Правый срез страниц
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(rightEdgeDp.dp)
                    .align(Alignment.CenterEnd)
                    .background(Color.White.copy(alpha = 0.28f))
            )

            if (pulsePhaseProvider != null) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .drawBehind {
                            val progress = CoverPulseEffect.glintProgress(pulsePhaseProvider())
                            drawCoverPeakGlint(progress)
                        }
                )
            }

            if (!formatBadge.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 5.dp, bottom = 5.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xB80F172A))
                        .border(0.6.dp, Color(0x88E5C07B), RoundedCornerShape(5.dp))
                        .padding(horizontal = 5.dp, vertical = 1.5.dp)
                ) {
                    Text(
                        text = formatBadge,
                        color = Color(0xFFE5C07B),
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun OpdsBookGridCard(
    entry: OpdsEntry,
    pulsePhaseProvider: (() -> Float)? = null,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val imgUrl = entry.thumbnailUrl ?: entry.coverUrl
    val formatBadge = remember(entry.acquisitions) {
        val first = entry.acquisitions.firstOrNull()?.formatLabel?.takeIf { it.isNotBlank() }
        if (first == null) null
        else if (entry.acquisitions.size > 1) "$first +${entry.acquisitions.size - 1}"
        else first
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
            .clickable(onClick = onClick)
            .drawBehind {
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
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            OpdsBookCover3D(
                title = entry.title,
                imageUrl = imgUrl,
                pulsePhaseProvider = pulsePhaseProvider,
                formatBadge = formatBadge,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(195.dp)
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.Top
            ) {
                Text(
                    text = entry.title.ifBlank { "Без названия" },
                    color = colorScheme.onSurface,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    lineHeight = 14.sp
                )

                if (entry.authors.isNotBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = entry.authors,
                        color = colorScheme.secondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OpdsBookEntryCard(
    entry: OpdsEntry,
    goldAccent: Color,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val imgUrl = entry.thumbnailUrl ?: entry.coverUrl

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .shadow(8.dp, RoundedCornerShape(14.dp), spotColor = colorScheme.outlineVariant)
            .clip(RoundedCornerShape(14.dp))
            .background(
                brush = Brush.horizontalGradient(
                    listOf(
                        Color(0xFF202A42).copy(alpha = 0.8f),
                        Color(0xFF131A2B).copy(alpha = 0.9f)
                    )
                )
            )
            .clickable(onClick = onClick)
            .border(
                width = 1.dp,
                color = colorScheme.outline.copy(alpha = 0.3f),
                shape = RoundedCornerShape(14.dp)
            )
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OpdsBookCover3D(
                title = entry.title,
                imageUrl = imgUrl,
                cornerRadiusDp = 8,
                spineWidthDp = 12,
                rightEdgeDp = 2f,
                initialFontSizeSp = 20f,
                modifier = Modifier
                    .width(54.dp)
                    .height(78.dp)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = entry.title.ifBlank { "Без названия" },
                    color = colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 18.sp
                )
                if (entry.authors.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = entry.authors,
                        color = colorScheme.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (entry.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = entry.summary,
                        color = colorScheme.onSurface.copy(alpha = 0.62f),
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 15.sp
                    )
                }
                if (entry.acquisitions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        entry.acquisitions.forEach { acq ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(goldAccent.copy(alpha = 0.16f))
                                    .border(1.dp, goldAccent.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = acq.formatLabel,
                                    color = goldAccent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
