package com.nightread.app.ui

import android.graphics.Color
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.nightread.app.R
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.CloudProgressSyncHelper
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.PositionHistoryManager
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.data.YandexDiskManager
import com.nightread.app.data.YandexSyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Диалоги очереди outbox, разрешения конфликтов прогресса и удаления дубликатов.
 */
internal object SyncConflictsAndOutboxDialogs {
    private const val TAG = "YandexSyncFragment"

    fun showOutboxQueueDialog(
        fragment: Fragment,
        setActiveDialog: (AlertDialog?) -> Unit,
        dismissActiveDialog: () -> Unit,
        onQueueChanged: () -> Unit
    ) {
        val ctx = fragment.context ?: return
        val density = fragment.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val (summary, titlesBySha1) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val s = com.nightread.app.data.SyncOutboxManager.getOutboxSummary(ctx)
                val map = runCatching {
                    com.nightread.app.data.AppDatabase.getDatabase(ctx).bookDao().getAllBooksSync()
                        .associate { it.sha1 to it.title }
                }.getOrDefault(emptyMap())
                s to map
            }
            if (!fragment.isAdded) return@launch

            val timeFmt = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault())
            val hasItems = summary.totalCount > 0

            val listContainer = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun addQueueRow(title: String, subtitle: String, accentColor: Int) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                        cornerRadius = 10f * density
                        setColor(Color.parseColor("#14FFFFFF"))
                        setStroke(dp(1), Color.parseColor("#22FFFFFF"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(8)
                    }
                }
                val tvTitle = TextView(ctx).apply {
                    text = title
                    setTextColor(accentColor)
                    textSize = 13.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val tvSub = TextView(ctx).apply {
                    text = subtitle
                    setTextColor(GlassDialogHelper.TEXT_SECONDARY)
                    textSize = 11.5f
                    setPadding(0, dp(2), 0, 0)
                }
                row.addView(tvTitle)
                row.addView(tvSub)
                listContainer.addView(row)
            }

            if (summary.notesDirty) {
                val timePart = if (summary.notesDirtyTs > 0L) " · ${timeFmt.format(java.util.Date(summary.notesDirtyTs))}" else ""
                addQueueRow(
                    fragment.getString(R.string.sync_outbox_notes_item),
                    "${fragment.getString(R.string.sync_outbox_dirty_desc)}$timePart",
                    GlassDialogHelper.GOLD
                )
            }
            if (summary.bookmarksDirty) {
                val timePart = if (summary.bookmarksDirtyTs > 0L) " · ${timeFmt.format(java.util.Date(summary.bookmarksDirtyTs))}" else ""
                addQueueRow(
                    fragment.getString(R.string.sync_outbox_bookmarks_item),
                    "${fragment.getString(R.string.sync_outbox_dirty_desc)}$timePart",
                    GlassDialogHelper.GOLD
                )
            }
            if (summary.profileDirty) {
                val timePart = if (summary.profileDirtyTs > 0L) " · ${timeFmt.format(java.util.Date(summary.profileDirtyTs))}" else ""
                addQueueRow(
                    "Профиль и настройки чтения",
                    "${fragment.getString(R.string.sync_outbox_dirty_desc)}$timePart",
                    GlassDialogHelper.GOLD
                )
            }
            if (summary.libraryFlagsDirty) {
                val timePart = if (summary.libraryFlagsDirtyTs > 0L) " · ${timeFmt.format(java.util.Date(summary.libraryFlagsDirtyTs))}" else ""
                addQueueRow(
                    "Избранное и списки книг",
                    "${fragment.getString(R.string.sync_outbox_dirty_desc)}$timePart",
                    GlassDialogHelper.GOLD
                )
            }
            if (summary.ttsDictionaryDirty) {
                val timePart = if (summary.ttsDictionaryDirtyTs > 0L) " · ${timeFmt.format(java.util.Date(summary.ttsDictionaryDirtyTs))}" else ""
                addQueueRow(
                    "Словарь произношения TTS",
                    "${fragment.getString(R.string.sync_outbox_dirty_desc)}$timePart",
                    GlassDialogHelper.GOLD
                )
            }
            if (summary.readingStatsDirty) {
                val timePart = if (summary.readingStatsDirtyTs > 0L) " · ${timeFmt.format(java.util.Date(summary.readingStatsDirtyTs))}" else ""
                addQueueRow(
                    "Статистика чтения",
                    "${fragment.getString(R.string.sync_outbox_dirty_desc)}$timePart",
                    GlassDialogHelper.GOLD
                )
            }
            summary.progressEntries.forEach { entry ->
                val title = titlesBySha1[entry.sha1]?.takeIf { it.isNotBlank() }
                    ?: "Книга (${entry.sha1.take(8)}…)"
                val details = buildString {
                    append("Позиция: ${entry.charOffset} симв.")
                    if (entry.timestamp > 0L) {
                        append(" · ${timeFmt.format(java.util.Date(entry.timestamp))}")
                    }
                    if (entry.attempts > 0) {
                        append("\nПопыток: ${entry.attempts}")
                        if (!entry.lastError.isNullOrBlank()) {
                            append(" · ${entry.lastError}")
                        }
                    }
                }
                addQueueRow(title, details, GlassDialogHelper.TEXT_PRIMARY)
            }

            val contentView: android.view.View? = if (hasItems) {
                androidx.core.widget.NestedScrollView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    addView(listContainer)
                }
            } else null

            dismissActiveDialog()
            setActiveDialog(GlassDialogHelper.showDialog(
                context = ctx,
                title = fragment.getString(R.string.sync_outbox_title),
                message = if (hasItems) null else fragment.getString(R.string.sync_outbox_empty),
                iconRes = R.drawable.ic_cloud_sync,
                iconTint = GlassDialogHelper.GOLD,
                contentView = contentView,
                positiveText = if (hasItems) fragment.getString(R.string.sync_outbox_send_now) else fragment.getString(R.string.sync_outbox_close),
                onPositive = {
                    if (hasItems) {
                        val hasProvider = YandexDiskManager.isAuthorized(ctx) || KaraDavManager.isConfigured(ctx)
                        if (!hasProvider) {
                            CustomToast.show(ctx, fragment.getString(R.string.sync_outbox_no_provider_toast))
                        } else {
                            com.nightread.app.service.ProgressSyncWorker.schedulePendingSync(ctx, delaySeconds = 0L)
                            CustomToast.show(ctx, fragment.getString(R.string.sync_outbox_scheduled_toast))
                        }
                    }
                },
                negativeText = if (hasItems) fragment.getString(R.string.sync_outbox_close) else null,
                neutralText = if (hasItems) fragment.getString(R.string.sync_outbox_clear) else null,
                onNeutral = {
                    GlassDialogHelper.showDialog(
                        context = ctx,
                        title = fragment.getString(R.string.sync_outbox_clear_title),
                        message = fragment.getString(R.string.sync_outbox_clear_message),
                        iconRes = R.drawable.ic_action_delete,
                        iconTint = GlassDialogHelper.DANGER,
                        positiveText = fragment.getString(R.string.sync_outbox_clear),
                        positiveDestructive = true,
                        onPositive = {
                            com.nightread.app.data.SyncOutboxManager.clearAll(ctx)
                            onQueueChanged()
                            CustomToast.show(ctx, fragment.getString(R.string.sync_outbox_cleared_toast))
                        },
                        negativeText = fragment.getString(R.string.sync_outbox_close)
                    )
                }
            ))
        }
    }


    fun openPendingConflictsResolver(
        fragment: Fragment,
        onPendingCountChanged: (Int) -> Unit
    ) {
        val ctx = fragment.context ?: return
        val appCtx = ctx.applicationContext
        fragment.viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val allPending = PositionHistoryManager.getAllPendingCloudConflicts(appCtx)
            if (allPending.isEmpty()) {
                withContext(Dispatchers.Main) {
                    if (fragment.isAdded) {
                        onPendingCountChanged(0)
                        CustomToast.show(ctx, "Нет неразрешённых конфликтов")
                    }
                }
                return@launch
            }
            val queue = ArrayDeque<Pair<com.nightread.app.data.BookEntity, CloudProgressSyncHelper.CloudBookProgressCheck>>()
            for (pending in allPending) {
                val pair = CloudProgressSyncHelper.buildConflictCheckForPending(appCtx, pending)
                if (pair == null) {
                    PositionHistoryManager.clearPendingCloudConflict(appCtx, pending.sha1)
                } else {
                    queue.addLast(pair)
                }
            }
            val remaining = queue.size
            withContext(Dispatchers.Main) {
                if (!fragment.isAdded) return@withContext
                onPendingCountChanged(remaining)
                if (queue.isEmpty()) {
                    CustomToast.show(ctx, "Все устаревшие конфликты очищены")
                } else {
                    showNextPendingConflict(fragment, onPendingCountChanged, queue)
                }
            }
        }
    }

    private fun showNextPendingConflict(
        fragment: Fragment,
        onPendingCountChanged: (Int) -> Unit,
        queue: ArrayDeque<Pair<com.nightread.app.data.BookEntity, CloudProgressSyncHelper.CloudBookProgressCheck>>
    ) {
        if (!fragment.isAdded) return
        val ctx = fragment.context ?: return
        val appCtx = ctx.applicationContext
        val next = queue.removeFirstOrNull()
        if (next == null) {
            onPendingCountChanged(PositionHistoryManager.refreshPendingConflictsCount(appCtx))
            CustomToast.show(ctx, "Все конфликты обработаны")
            return
        }
        val (book, check) = next
        val sha1 = book.sha1

        CloudConflictDialogHelper.showConflictDialog(
            context = ctx,
            sha1 = sha1,
            bookText = "",
            check = check,
            bookTitle = book.title,
            onApplyPosition = { offset, page, totalChars, ts, anchor, pct ->
                fragment.viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    if (check.localOffset > 0) {
                        PositionHistoryManager.recordPoint(
                            context = appCtx,
                            sha1 = sha1,
                            charOffset = check.localOffset,
                            page = check.localPage,
                            totalChars = totalChars,
                            anchorSnippet = check.localAnchorSnippet,
                            reason = "before_cloud",
                            timestamp = check.localTimestamp.takeIf { it > 0L } ?: ts
                        )
                    }
                    PositionHistoryManager.clearPendingCloudConflict(appCtx, sha1)
                    if (anchor.isNotBlank()) {
                        ReadingPositionAnchorHelper.saveLastAnchorSnippet(appCtx, sha1, anchor)
                    }
                    val db = AppDatabase.getDatabase(appCtx)
                    db.bookDao().updateProgressAndPage(
                        sha1 = sha1,
                        charOffset = offset,
                        pageIndex = page,
                        totalChars = totalChars,
                        timestamp = ts
                    )
                    appCtx.getSharedPreferences(SettingsManager.PREFS_NAME, android.content.Context.MODE_PRIVATE).edit()
                        .putInt("book_page_$sha1", page)
                        .putInt(SettingsManager.bookCharOffsetKey(sha1), offset)
                        .putLong("book_last_timestamp_$sha1", ts)
                        .apply()
                    runCatching {
                        SafeProgressManager.getInstance(appCtx).saveProgressWithTimestamp(
                            bookId = sha1,
                            pageIndex = page,
                            totalPages = 0,
                            textOffset = offset,
                            timestamp = ts
                        )
                    }
                    SyncSettingsManager.markProgressPushed(appCtx, sha1, offset, ts)
                    val pushed = runCatching {
                        CloudProgressSyncHelper.pushProgressToConfiguredBackends(
                            context = appCtx,
                            sha1 = sha1,
                            progressChar = offset,
                            respectGlobalCancel = false,
                            forceOverwriteRemote = true
                        )
                    }.getOrDefault(false)
                    withContext(Dispatchers.Main) {
                        if (!fragment.isAdded) return@withContext
                        val suffix = if (pushed) " · отправлено в облака" else ""
                        CustomToast.show(ctx, "«${book.title}»: выбрано $pct%$suffix")
                        showNextPendingConflict(fragment, onPendingCountChanged, queue)
                    }
                }
            },
            onKeepLocal = {
                fragment.viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    PositionHistoryManager.recordPoint(
                        context = appCtx,
                        sha1 = sha1,
                        charOffset = check.cloudOffset,
                        page = check.cloudPage,
                        totalChars = check.cloudTotalChars,
                        anchorSnippet = check.cloudAnchorSnippet,
                        reason = "cloud_skipped",
                        timestamp = check.cloudTimestamp,
                        deviceName = check.deviceName
                    )
                    SyncSettingsManager.recordDismissedCloudConflict(
                        appCtx,
                        sha1,
                        check.cloudTimestamp,
                        check.cloudOffset
                    )
                    for (alt in check.alternateOptions) {
                        PositionHistoryManager.recordPoint(
                            context = appCtx,
                            sha1 = sha1,
                            charOffset = alt.charOffset,
                            page = alt.page,
                            totalChars = alt.totalChars,
                            anchorSnippet = alt.anchorSnippet,
                            reason = "cloud_skipped",
                            timestamp = alt.lastReadTime,
                            deviceName = alt.deviceName
                        )
                        SyncSettingsManager.recordDismissedCloudConflict(
                            appCtx,
                            sha1,
                            alt.lastReadTime,
                            alt.charOffset
                        )
                    }
                    PositionHistoryManager.clearPendingCloudConflict(appCtx, sha1)
                    val localNow = System.currentTimeMillis()
                    val db = AppDatabase.getDatabase(appCtx)
                    db.bookDao().updateProgressAndPage(
                        sha1 = sha1,
                        charOffset = check.localOffset,
                        pageIndex = check.localPage,
                        totalChars = book.totalCharacters.takeIf { it > 0 } ?: check.cloudTotalChars,
                        timestamp = localNow
                    )
                    SyncSettingsManager.markProgressPushed(appCtx, sha1, check.localOffset, localNow)
                    val pushed = runCatching {
                        CloudProgressSyncHelper.pushProgressToConfiguredBackends(
                            context = appCtx,
                            sha1 = sha1,
                            progressChar = check.localOffset,
                            respectGlobalCancel = false,
                            forceOverwriteRemote = true
                        )
                    }.getOrDefault(false)
                    withContext(Dispatchers.Main) {
                        if (!fragment.isAdded) return@withContext
                        val suffix = if (pushed) " · отправлено в облака" else ""
                        CustomToast.show(ctx, "«${book.title}»: оставлено ${check.localPercent}%$suffix")
                        showNextPendingConflict(fragment, onPendingCountChanged, queue)
                    }
                }
            }
        )
    }

    fun showDuplicatesResolutionDialog(
        fragment: Fragment,
        getDuplicatesDialog: () -> AlertDialog?,
        setDuplicatesDialog: (AlertDialog?) -> Unit,
        setDuplicatesDialogShowing: (Boolean) -> Unit,
        groups: List<com.nightread.app.data.DuplicateGroup>
    ) {
        val ctx = fragment.requireContext()
        getDuplicatesDialog()?.dismiss()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        val scrollView = NestedScrollView(ctx).apply {
            addView(container)
        }
        scrollView.post {
            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            if (scrollView.height > maxH) {
                scrollView.layoutParams = scrollView.layoutParams.apply { height = maxH }
            }
        }

        val checkedPaths = mutableMapOf<String, CheckBox>()

        for ((idx, group) in groups.withIndex()) {
            val groupHeader = TextView(ctx).apply {
                text = "Книга: ${group.title}"
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(GlassDialogHelper.GOLD)
                val topMargin = if (idx == 0) 0 else (12 * resources.displayMetrics.density).toInt()
                val bottomMargin = (2 * resources.displayMetrics.density).toInt()
                setPadding(0, topMargin, 0, bottomMargin)
            }
            container.addView(groupHeader)

            val shaText = TextView(ctx).apply {
                text = "SHA-1: ${group.sha1.take(10)}..."
                textSize = 12f
                setTextColor(GlassDialogHelper.TEXT_SECONDARY)
                setPadding(0, 0, 0, (4 * resources.displayMetrics.density).toInt())
            }
            container.addView(shaText)

            for (file in group.files) {
                val checkBox = CheckBox(ctx).apply {
                    val sizeStr = Formatter.formatFileSize(ctx, file.size)
                    val label = if (file.isRecommended) " [Основной]" else " [Дубликат]"
                    val fileName = File(file.filePath).name
                    text = "$fileName ($sizeStr)$label"
                    isChecked = !file.isRecommended
                    if (file.isRecommended) {
                        setTypeface(null, android.graphics.Typeface.ITALIC)
                    }
                }.also { GlassDialogHelper.styleCheckBox(it) }
                checkedPaths[file.filePath] = checkBox
                container.addView(checkBox)
            }
        }

        val d = GlassDialogHelper.showDialog(
            context = ctx,
            title = "Обнаружены дубликаты книг",
            iconRes = R.drawable.ic_action_checklist,
            contentView = scrollView,
            wrapContentInCard = true,
            cancelable = false,
            positiveText = "Удалить выбранные",
            positiveDestructive = true,
            onPositive = {
                val pathsToDelete = checkedPaths.filter { it.value.isChecked }.keys.toList()
                YandexSyncState.duplicateResolution?.complete(pathsToDelete)
                setDuplicatesDialogShowing(false)
            },
            negativeText = "Отмена",
            onNegative = {
                YandexSyncState.duplicateResolution?.complete(emptyList())
                setDuplicatesDialogShowing(false)
            },
            onCancel = {
                YandexSyncState.duplicateResolution?.complete(emptyList())
                setDuplicatesDialogShowing(false)
            }
        )
        setDuplicatesDialog(d)
    }

}
