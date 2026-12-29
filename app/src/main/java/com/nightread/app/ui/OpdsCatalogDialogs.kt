package com.nightread.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nightread.app.R
import com.nightread.app.data.BookEntity
import com.nightread.app.data.opds.OpdsAcquisition
import com.nightread.app.data.opds.OpdsCatalog
import com.nightread.app.data.opds.OpdsEntry

@Composable
internal fun OpdsEditCatalogDialog(
    initial: OpdsCatalog?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String) -> Unit
) {
    val goldAccent = Color(0xFFE5C07B)
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var username by remember { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember { mutableStateOf(initial?.password.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141B2D).copy(alpha = 0.94f),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        shape = RoundedCornerShape(22.dp),
        title = {
            Text(
                text = if (initial == null) {
                    stringResource(R.string.opds_add_catalog)
                } else {
                    stringResource(R.string.opds_edit_catalog)
                },
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.opds_field_name)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = goldAccent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                        focusedLabelColor = goldAccent,
                        unfocusedLabelColor = Color.White.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.opds_field_url)) },
                    placeholder = { Text("https://example.org/opds", color = Color.White.copy(alpha = 0.4f)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = goldAccent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                        focusedLabelColor = goldAccent,
                        unfocusedLabelColor = Color.White.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.opds_field_username)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = goldAccent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                        focusedLabelColor = goldAccent,
                        unfocusedLabelColor = Color.White.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.opds_field_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = goldAccent,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                        focusedLabelColor = goldAccent,
                        unfocusedLabelColor = Color.White.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.trim().isNotEmpty() && url.trim().isNotEmpty()) {
                        onSave(name, url, username, password)
                    }
                },
                enabled = name.trim().isNotEmpty() && url.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = goldAccent)
            ) {
                Text(stringResource(R.string.shelf_save_action), color = Color(0xFF12141A))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = Color.White.copy(alpha = 0.78f))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OpdsBookDetailDialog(
    entry: OpdsEntry,
    isDownloading: Boolean,
    downloadProgress: Int,
    downloadedBook: BookEntity?,
    statusMessage: String?,
    onDismiss: () -> Unit,
    onDownload: (OpdsAcquisition) -> Unit,
    onOpenBook: (BookEntity) -> Unit
) {
    val goldAccent = Color(0xFFE5C07B)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141B2D).copy(alpha = 0.94f),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        shape = RoundedCornerShape(22.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OpdsBookCover3D(
                    title = entry.title,
                    imageUrl = entry.coverUrl ?: entry.thumbnailUrl,
                    cornerRadiusDp = 8,
                    spineWidthDp = 12,
                    rightEdgeDp = 2f,
                    initialFontSizeSp = 22f,
                    modifier = Modifier
                        .width(56.dp)
                        .height(82.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (entry.authors.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = entry.authors,
                            color = goldAccent.copy(alpha = 0.9f),
                            fontSize = 12.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (entry.summary.isNotBlank()) {
                    Text(
                        text = entry.summary,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }

                if (isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = {
                                if (downloadProgress > 0) (downloadProgress / 100f).coerceIn(0f, 1f) else 0.15f
                            },
                            color = goldAccent,
                            trackColor = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                        Text(
                            text = if (downloadProgress > 0) {
                                stringResource(R.string.opds_downloading_pct, downloadProgress)
                            } else {
                                stringResource(R.string.opds_downloading)
                            },
                            color = goldAccent,
                            fontSize = 12.sp
                        )
                    }
                }

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage,
                        color = if (downloadedBook != null) Color(0xFF81C784) else Color(0xFFE57373),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (downloadedBook == null && !isDownloading) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        entry.acquisitions.forEach { acq ->
                            Button(
                                onClick = { onDownload(acq) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = goldAccent.copy(alpha = 0.2f),
                                    contentColor = goldAccent
                                ),
                                border = BorderStroke(1.dp, goldAccent.copy(alpha = 0.55f)),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.opds_download_format, acq.formatLabel),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (downloadedBook != null) {
                Button(
                    onClick = { onOpenBook(downloadedBook) },
                    colors = ButtonDefaults.buttonColors(containerColor = goldAccent)
                ) {
                    Text(
                        text = stringResource(R.string.opds_read_now),
                        color = Color(0xFF12141A),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isDownloading
            ) {
                Text(
                    text = stringResource(R.string.cancel),
                    color = Color.White.copy(alpha = 0.8f)
                )
            }
        }
    )
}
