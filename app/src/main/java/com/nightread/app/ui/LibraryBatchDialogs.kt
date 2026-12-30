package com.nightread.app.ui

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nightread.app.R
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.data.SettingsManager
import java.util.Locale

private enum class BatchShelfTriState {
    NONE,
    PARTIAL,
    ALL
}

@Composable
internal fun LibraryBatchDeleteDialog(
    selectedCount: Int,
    hasPermission: Boolean,
    deleteFromDeviceChecked: Boolean,
    isDeletingBatch: Boolean,
    onDeleteFromDeviceChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isDeletingBatch) onDismiss() },
        title = {
            Text(
                text = "Удалить выбранные книги ($selectedCount)?",
                color = Color(0xFFF1F5F9)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Книги будут удалены из библиотеки, вместе с прогрессом чтения и обложками.",
                    color = Color(0xFF94A3B8),
                    fontSize = 13.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isDeletingBatch) {
                            onDeleteFromDeviceChange(!deleteFromDeviceChecked)
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = deleteFromDeviceChecked,
                        enabled = !isDeletingBatch,
                        onCheckedChange = onDeleteFromDeviceChange
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Также удалить файлы с устройства",
                        color = Color(0xFFF1F5F9),
                        fontSize = 14.sp
                    )
                }
                if (deleteFromDeviceChecked && !hasPermission) {
                    Text(
                        text = "Нет полного доступа к памяти устройства: файлы из общих папок могут не удалиться без разрешения в настройках.",
                        color = Color(0xFFF59E0B),
                        fontSize = 12.sp
                    )
                }
                if (isDeletingBatch) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = "Удаление...",
                            color = Color(0xFF94A3B8),
                            fontSize = 13.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isDeletingBatch && selectedCount > 0,
                onClick = onConfirm
            ) {
                Text(
                    text = "Удалить",
                    color = Color(0xFFFF6B6B)
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isDeletingBatch,
                onClick = onDismiss
            ) {
                Text("Отмена", color = Color(0xFF00BCD4))
            }
        },
        containerColor = Color(0xFF192236),
        titleContentColor = Color(0xFFF1F5F9),
        textContentColor = Color(0xFFF1F5F9)
    )
}

@Composable
internal fun LibrarySortDialog(
    sortOption: String,
    onSelectOption: (optionKey: String, optionLabel: String) -> Unit,
    onDismiss: () -> Unit
) {
    val options = remember {
        listOf(
            SettingsManager.SORT_DATE_DESC to "Сначала новые",
            SettingsManager.SORT_DATE_ASC to "Сначала старые",
            SettingsManager.SORT_TITLE_ASC to "По названию (А–Я)",
            SettingsManager.SORT_TITLE_DESC to "По названию (Я–А)",
            SettingsManager.SORT_AUTHOR_ASC to "По автору (А–Я)",
            SettingsManager.SORT_AUTHOR_DESC to "По автору (Я–А)",
            SettingsManager.SORT_PROGRESS_DESC to "По прогрессу чтения",
            SettingsManager.SORT_RECOMMENDED to "Сначала рекомендуемые"
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сортировка книг", color = Color(0xFFF1F5F9)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { (optionKey, optionLabel) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectOption(optionKey, optionLabel) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = sortOption == optionKey,
                            onClick = { onSelectOption(optionKey, optionLabel) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = optionLabel,
                            color = Color(0xFFF1F5F9),
                            fontSize = 14.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Закрыть", color = Color(0xFF00BCD4))
            }
        },
        containerColor = Color(0xFF192236),
        titleContentColor = Color(0xFFF1F5F9),
        textContentColor = Color(0xFFF1F5F9)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchShelvesGlassDialog(
    selectedBooks: List<BookEntity>,
    existingShelves: List<String>,
    onDismiss: () -> Unit,
    onApply: (shelvesToAdd: Set<String>, shelvesToRemove: Set<String>) -> Unit
) {
    val goldAccent = Color(0xFFE5C07B)
    val candidates = remember(selectedBooks, existingShelves) {
        val fromSelected = BookShelvesHelper.collectAllShelves(selectedBooks)
        (existingShelves + fromSelected + BookShelvesHelper.DEFAULT_PRESET_SHELVES)
            .distinctBy { it.lowercase(Locale.ROOT) }
    }
    val initialStates = remember(selectedBooks, candidates) {
        candidates.associateWith { shelf ->
            val count = selectedBooks.count { BookShelvesHelper.hasShelf(it, shelf) }
            when {
                count == 0 -> BatchShelfTriState.NONE
                count == selectedBooks.size -> BatchShelfTriState.ALL
                else -> BatchShelfTriState.PARTIAL
            }
        }
    }
    val statesMap = remember(initialStates) {
        mutableStateMapOf<String, BatchShelfTriState>().apply { putAll(initialStates) }
    }
    var newShelfInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF192236),
        titleContentColor = Color(0xFFF1F5F9),
        textContentColor = Color(0xFFF1F5F9),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Bookmarks,
                    contentDescription = null,
                    tint = goldAccent,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.batch_shelves_dialog_title, selectedBooks.size),
                        color = Color(0xFFF1F5F9),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.batch_shelves_dialog_hint),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    candidates.forEach { shelf ->
                        val st = statesMap[shelf] ?: BatchShelfTriState.NONE
                        val prefix = when (st) {
                            BatchShelfTriState.ALL -> "✓ "
                            BatchShelfTriState.PARTIAL -> "~ "
                            BatchShelfTriState.NONE -> "+ "
                        }
                        val bg = when (st) {
                            BatchShelfTriState.ALL -> goldAccent.copy(alpha = 0.24f)
                            BatchShelfTriState.PARTIAL -> Color(0xFF33415E).copy(alpha = 0.72f)
                            BatchShelfTriState.NONE -> Color(0xFF101726).copy(alpha = 0.8f)
                        }
                        val border = when (st) {
                            BatchShelfTriState.ALL -> goldAccent.copy(alpha = 0.9f)
                            BatchShelfTriState.PARTIAL -> goldAccent.copy(alpha = 0.5f)
                            BatchShelfTriState.NONE -> Color(0xFF33415E)
                        }
                        val textColor = when (st) {
                            BatchShelfTriState.ALL -> goldAccent
                            BatchShelfTriState.PARTIAL -> Color(0xFFF1F5F9)
                            BatchShelfTriState.NONE -> Color(0xFFCBD5E1)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(bg)
                                .border(1.dp, border, RoundedCornerShape(14.dp))
                                .clickable {
                                    statesMap[shelf] = if (st == BatchShelfTriState.ALL) {
                                        BatchShelfTriState.NONE
                                    } else {
                                        BatchShelfTriState.ALL
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "$prefix$shelf",
                                color = textColor,
                                fontSize = 13.sp,
                                fontWeight = if (st == BatchShelfTriState.ALL) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = newShelfInput,
                    onValueChange = { newShelfInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.shelf_input_hint),
                            color = Color(0xFF64748B),
                            fontSize = 13.sp
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = goldAccent,
                        unfocusedBorderColor = Color(0xFF33415E),
                        focusedTextColor = Color(0xFFF1F5F9),
                        unfocusedTextColor = Color(0xFFF1F5F9),
                        cursorColor = goldAccent
                    )
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val toAdd = LinkedHashSet<String>()
                    val toRemove = LinkedHashSet<String>()
                    for ((shelf, st) in statesMap) {
                        val init = initialStates[shelf] ?: BatchShelfTriState.NONE
                        if (st != init) {
                            when (st) {
                                BatchShelfTriState.ALL -> toAdd.add(shelf)
                                BatchShelfTriState.NONE -> toRemove.add(shelf)
                                BatchShelfTriState.PARTIAL -> Unit
                            }
                        }
                    }
                    val custom = BookShelvesHelper.sanitizeShelfName(newShelfInput)
                    if (custom.isNotEmpty()) {
                        toAdd.add(custom)
                        toRemove.removeAll { it.equals(custom, ignoreCase = true) }
                    }
                    onApply(toAdd, toRemove)
                }
            ) {
                Text(
                    text = stringResource(R.string.shelf_save_action),
                    color = goldAccent,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.cancel),
                    color = Color(0xFF94A3B8)
                )
            }
        }
    )
}

@Composable
internal fun BatchReadingStatusGlassDialog(
    selectedBooks: List<BookEntity>,
    onDismiss: () -> Unit,
    onApplyStatus: (BookReadingStatus.ReadingCategory) -> Unit
) {
    val goldAccent = Color(0xFFE5C07B)
    val anyStarted = remember(selectedBooks) { selectedBooks.any { BookReadingStatus.hasStartedReading(it) } }
    var confirmResetUnread by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF192236),
        titleContentColor = Color(0xFFF1F5F9),
        textContentColor = Color(0xFFF1F5F9),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.TaskAlt,
                    contentDescription = null,
                    tint = goldAccent,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = if (confirmResetUnread) {
                        stringResource(R.string.status_reset_title)
                    } else {
                        stringResource(R.string.batch_status_dialog_title, selectedBooks.size)
                    },
                    color = Color(0xFFF1F5F9),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            if (confirmResetUnread) {
                Text(
                    text = stringResource(R.string.batch_status_reset_warning, selectedBooks.size),
                    color = Color(0xFFCBD5E1),
                    fontSize = 13.5.sp
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BatchStatusOptionCard(
                        icon = Icons.Default.MenuBook,
                        title = stringResource(R.string.status_reading),
                        subtitle = stringResource(R.string.batch_status_reading_desc),
                        accent = goldAccent,
                        onClick = { onApplyStatus(BookReadingStatus.ReadingCategory.READING) }
                    )
                    BatchStatusOptionCard(
                        icon = Icons.Default.CheckCircle,
                        title = stringResource(R.string.status_finished),
                        subtitle = stringResource(R.string.batch_status_finished_desc),
                        accent = goldAccent,
                        onClick = { onApplyStatus(BookReadingStatus.ReadingCategory.FINISHED) }
                    )
                    BatchStatusOptionCard(
                        icon = Icons.Default.RadioButtonUnchecked,
                        title = stringResource(R.string.status_unread),
                        subtitle = stringResource(R.string.batch_status_unread_desc),
                        accent = Color(0xFFFF8A65),
                        onClick = {
                            if (anyStarted) {
                                confirmResetUnread = true
                            } else {
                                onApplyStatus(BookReadingStatus.ReadingCategory.UNREAD)
                            }
                        }
                    )
                }
            }
        },
        confirmButton = {
            if (confirmResetUnread) {
                TextButton(
                    onClick = { onApplyStatus(BookReadingStatus.ReadingCategory.UNREAD) }
                ) {
                    Text(
                        text = stringResource(R.string.status_reset_confirm),
                        color = Color(0xFFFF6B6B),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (confirmResetUnread) confirmResetUnread = false else onDismiss()
                }
            ) {
                Text(
                    text = stringResource(R.string.cancel),
                    color = Color(0xFF94A3B8)
                )
            }
        }
    )
}

@Composable
private fun BatchStatusOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF101726).copy(alpha = 0.8f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color(0xFFF1F5F9),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                color = Color(0xFF94A3B8),
                fontSize = 11.5.sp
            )
        }
    }
}
