package com.nightread.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun BookShelfBatchDeleteDialog(
    selectedCount: Int,
    hasStoragePermission: Boolean,
    deleteFromDeviceChecked: Boolean,
    isDeletingBatch: Boolean,
    onDeleteFromDeviceChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit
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
                    text = "Книги будут удалены из библиотеки вместе с прогрессом чтения и обложками.",
                    color = Color(0xFF94A3B8),
                    fontSize = 13.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isDeletingBatch) {
                            onDeleteFromDeviceChanged(!deleteFromDeviceChecked)
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = deleteFromDeviceChecked,
                        enabled = !isDeletingBatch,
                        onCheckedChange = onDeleteFromDeviceChanged
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Также удалить файлы с устройства",
                        color = Color(0xFFF1F5F9),
                        fontSize = 14.sp
                    )
                }
                if (deleteFromDeviceChecked && !hasStoragePermission) {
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
                enabled = !isDeletingBatch,
                onClick = onConfirmDelete
            ) {
                Text(text = "Удалить", color = Color(0xFFFF6B6B))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isDeletingBatch,
                onClick = onDismiss
            ) {
                Text(text = "Отмена", color = Color(0xFF00BCD4))
            }
        },
        containerColor = Color(0xFF192236),
        titleContentColor = Color(0xFFF1F5F9),
        textContentColor = Color(0xFFF1F5F9)
    )
}
