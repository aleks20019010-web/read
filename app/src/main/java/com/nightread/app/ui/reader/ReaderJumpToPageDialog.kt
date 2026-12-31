package com.nightread.app.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nightread.app.ui.customlayout.ReaderChapter
import java.util.Locale

@Composable
internal fun ReaderJumpToPageDialog(
    visible: Boolean,
    mainTextLength: Int,
    savedTextOffset: Int,
    currentWebViewPage: Int,
    totalWebViewPages: Int,
    chapters: List<ReaderChapter>,
    onDismiss: () -> Unit,
    onJumpToPage: (targetPage: Int, approxOffset: Int) -> Unit,
    onJumpToOffset: (targetOffset: Int, scrollToZeroPage: Boolean) -> Unit
) {
    if (visible) {
        val accentGold = ReaderChromeTokens.AccentGold
        val dialogText = ReaderChromeTokens.PanelTextColor
        val hasMultiPages = totalWebViewPages > 1
        var jumpByPage by remember(visible, hasMultiPages) { mutableStateOf(hasMultiPages) }
        val currentPctInit = if (hasMultiPages) {
            ((currentWebViewPage + 1).toFloat() / totalWebViewPages * 100f).coerceIn(0f, 100f)
        } else {
            (savedTextOffset.toFloat() / mainTextLength.coerceAtLeast(1) * 100f).coerceIn(0f, 100f)
        }
        var inputText by remember(visible, jumpByPage) {
            mutableStateOf(
                if (jumpByPage) (currentWebViewPage + 1).toString()
                else String.format(Locale.US, "%.0f", currentPctInit)
            )
        }
        val parsedNumber = inputText.replace(',', '.').toFloatOrNull()
        val totalCharsSafe = mainTextLength.coerceAtLeast(1)
        val previewFraction = when {
            parsedNumber == null -> null
            jumpByPage && hasMultiPages -> {
                val p = parsedNumber.toInt().coerceIn(1, totalWebViewPages)
                (p.toFloat() / totalWebViewPages.toFloat()).coerceIn(0f, 1f)
            }
            else -> (parsedNumber / 100f).coerceIn(0f, 1f)
        }
        val previewChapter = remember(previewFraction, chapters) {
            if (previewFraction == null) ""
            else {
                val off = (previewFraction * totalCharsSafe).toInt().coerceIn(0, totalCharsSafe)
                chapters.lastOrNull { it.startOffset <= off }?.title?.trim().orEmpty()
            }
        }

        fun performJumpFromInput() {
            val rawVal = inputText.replace(',', '.').toFloatOrNull() ?: return
            if (jumpByPage && hasMultiPages) {
                val targetPage = (rawVal.toInt().coerceIn(1, totalWebViewPages)) - 1
                val approxOffset = ((targetPage.toFloat() / totalWebViewPages.toFloat()) * totalCharsSafe).toInt()
                onJumpToPage(targetPage, approxOffset)
            } else {
                val clampedPct = rawVal.coerceIn(0f, 100f)
                val targetOffset = ((clampedPct / 100f) * totalCharsSafe).toInt().coerceIn(0, totalCharsSafe)
                onJumpToOffset(targetOffset, clampedPct <= 0.1f && hasMultiPages)
            }
            onDismiss()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() }
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF141B2D).copy(alpha = 0.94f),
                border = BorderStroke(1.dp, accentGold.copy(alpha = 0.45f)),
                shadowElevation = 20.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Быстрый переход",
                            color = dialogText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Закрыть",
                                tint = dialogText.copy(alpha = 0.6f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (hasMultiPages) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(true to "По странице", false to "По проценту").forEach { (isPageMode, label) ->
                                val selected = jumpByPage == isPageMode
                                Surface(
                                    onClick = { jumpByPage = isPageMode },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) accentGold.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) accentGold else Color.White.copy(alpha = 0.14f)
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) accentGold else dialogText.copy(alpha = 0.78f),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 9.dp)
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { raw ->
                            inputText = raw.filter { it.isDigit() || (!jumpByPage && (it == '.' || it == ',')) }
                        },
                        label = {
                            Text(
                                text = if (jumpByPage && hasMultiPages) "Страница (1–$totalWebViewPages)" else "Процент чтения (0–100%)",
                                color = dialogText.copy(alpha = 0.7f)
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (jumpByPage) KeyboardType.Number else KeyboardType.Decimal,
                            imeAction = ImeAction.Go
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { performJumpFromInput() }
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = dialogText,
                            unfocusedTextColor = dialogText,
                            focusedBorderColor = accentGold,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.24f),
                            cursorColor = accentGold
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (previewFraction != null) {
                        val estPage = if (hasMultiPages) {
                            if (jumpByPage && parsedNumber != null) parsedNumber.toInt().coerceIn(1, totalWebViewPages)
                            else (previewFraction * totalWebViewPages).toInt().coerceIn(1, totalWebViewPages)
                        } else 1
                        val estPct = previewFraction * 100f
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (hasMultiPages) {
                                    "Будет открыта стр. $estPage из $totalWebViewPages (${String.format(Locale.US, "%.1f%%", estPct)})"
                                } else {
                                    String.format(Locale.US, "Позиция: %.1f%%", estPct)
                                },
                                color = dialogText.copy(alpha = 0.75f),
                                fontSize = 12.sp
                            )
                            if (previewChapter.isNotEmpty()) {
                                Text(
                                    text = previewChapter,
                                    color = accentGold,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "0%" to 0f,
                            "25%" to 25f,
                            "50%" to 50f,
                            "75%" to 75f,
                            "100%" to 100f
                        ).forEach { (label, pctVal) ->
                            Surface(
                                onClick = {
                                    inputText = if (jumpByPage && hasMultiPages) {
                                        when (pctVal) {
                                            0f -> "1"
                                            100f -> totalWebViewPages.toString()
                                            else -> ((pctVal / 100f) * totalWebViewPages).toInt().coerceIn(1, totalWebViewPages).toString()
                                        }
                                    } else {
                                        pctVal.toInt().toString()
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White.copy(alpha = 0.08f),
                                border = BorderStroke(0.6.dp, Color.White.copy(alpha = 0.14f)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = label,
                                    color = dialogText.copy(alpha = 0.9f),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.10f),
                                contentColor = dialogText
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                        ) {
                            Text("Отмена", fontWeight = FontWeight.Medium)
                        }
                        Button(
                            onClick = { performJumpFromInput() },
                            enabled = parsedNumber != null,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accentGold,
                                contentColor = ReaderChromeTokens.DarkInkColor
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                        ) {
                            Text("Перейти", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
