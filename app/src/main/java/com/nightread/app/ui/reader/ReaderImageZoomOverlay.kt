package com.nightread.app.ui.reader

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.util.Locale

@Composable
internal fun ReaderImageZoomOverlayContainer(
    zoomedImageState: ReaderImageZoomState?,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(
        visible = zoomedImageState != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150)),
        modifier = Modifier.fillMaxSize()
    ) {
        zoomedImageState?.let { imgState ->
            ReaderImageZoomOverlay(
                imageState = imgState,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun ReaderImageZoomOverlay(
    imageState: ReaderImageZoomState,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var scale by remember(imageState.src) { mutableFloatStateOf(1f) }
    var offset by remember(imageState.src) { mutableStateOf(Offset.Zero) }

    val dataUriBitmap = remember(imageState.src) {
        if (imageState.src.startsWith("data:image/", ignoreCase = true)) {
            val comma = imageState.src.indexOf(',')
            if (comma != -1 && comma + 1 < imageState.src.length) {
                try {
                    val b64 = imageState.src.substring(comma + 1)
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sampleSize = 1
                    val maxEdge = maxOf(bounds.outWidth, bounds.outHeight)
                    while (maxEdge / sampleSize > 2048) {
                        sampleSize *= 2
                    }
                    val decodeOpts = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
                } catch (e: Throwable) {
                    Log.w("ReaderComposeScreen", "Failed decoding inline illustration", e)
                    null
                }
            } else null
        } else null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.94f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(imageState.src) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                        onTap = {
                            if (scale <= 1.05f) {
                                onDismiss()
                            }
                        }
                    )
                }
                .pointerInput(imageState.src) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale <= 1.02f) Offset.Zero else offset + pan
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val zoomModifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 72.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }

            if (dataUriBitmap != null) {
                Image(
                    bitmap = dataUriBitmap,
                    contentDescription = imageState.alt.ifBlank { "Иллюстрация" },
                    contentScale = ContentScale.Fit,
                    modifier = zoomModifier
                )
            } else {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(imageState.src)
                        .crossfade(true)
                        .build(),
                    contentDescription = imageState.alt.ifBlank { "Иллюстрация" },
                    contentScale = ContentScale.Fit,
                    modifier = zoomModifier
                )
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (scale > 1.05f) {
                Surface(
                    onClick = {
                        scale = 1f
                        offset = Offset.Zero
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF141B2D).copy(alpha = 0.86f),
                    border = BorderStroke(1.dp, Color(0xFFE5C07B).copy(alpha = 0.55f))
                ) {
                    Text(
                        text = "${String.format(Locale.US, "%.1f", scale)}× • Сброс",
                        color = Color(0xFFE5C07B),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = Color(0xFF141B2D).copy(alpha = 0.86f),
                border = BorderStroke(1.dp, Color(0xFFE5C07B).copy(alpha = 0.45f)),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Закрыть",
                        tint = Color(0xFFF4F5F7),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        val bottomText = imageState.alt.ifBlank { "Двойное касание или сведение пальцев для масштаба" }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF141B2D).copy(alpha = 0.84f),
            border = BorderStroke(0.8.dp, Color(0x52E5C07B)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Text(
                text = bottomText,
                color = Color(0xFFF4F5F7).copy(alpha = if (imageState.alt.isNotBlank()) 0.94f else 0.72f),
                fontSize = 12.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}
