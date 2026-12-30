package com.nightread.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.nightread.app.R
import com.nightread.app.data.AutoSyncStatus
import com.nightread.app.data.AutoSyncStatusEvent
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.SyncOutboxManager
import com.nightread.app.data.SyncProvider
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.data.YandexDiskManager
import com.nightread.app.data.YandexSyncState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object SyncProgressAndStatusBinder {

    fun renderProviderTabs(
        ctx: Context,
        selectedProvider: SyncProvider,
        yandexAuthorized: Boolean,
        karaDavConfigured: Boolean,
        btnProviderYandex: MaterialButton,
        btnProviderKaraDav: MaterialButton
    ) {
        val goldColor = Color.parseColor("#E5C07B")
        val darkText = Color.parseColor("#12141A")
        val inactiveBg = ContextCompat.getColor(ctx, R.color.accent_light)
        val inactiveText = ContextCompat.getColor(ctx, R.color.text_secondary)

        fun styleTab(button: MaterialButton, titleRes: Int, configured: Boolean, selected: Boolean) {
            val base = ctx.getString(titleRes)
            button.text = if (configured) "$base ✓" else base
            if (selected) {
                button.backgroundTintList = ColorStateList.valueOf(goldColor)
                button.setTextColor(darkText)
            } else {
                button.backgroundTintList = ColorStateList.valueOf(inactiveBg)
                button.setTextColor(inactiveText)
            }
        }

        styleTab(
            btnProviderYandex,
            R.string.sync_provider_yandex,
            yandexAuthorized,
            selectedProvider == SyncProvider.YANDEX_DISK
        )
        styleTab(
            btnProviderKaraDav,
            R.string.sync_provider_karadav,
            karaDavConfigured,
            selectedProvider == SyncProvider.KARADAV
        )
    }

    fun renderKaraDavCard(
        ctx: Context,
        configured: Boolean,
        karaDavStatusValue: TextView,
        layoutKaraDavInfo: LinearLayout,
        txtKaraDavUrl: TextView,
        txtKaraDavAuth: TextView,
        btnKaraDavConfigure: Button,
        btnKaraDavTest: Button,
        btnKaraDavDisconnect: Button
    ) {
        val config = KaraDavManager.getConfig(ctx)
        if (configured) {
            karaDavStatusValue.text = ctx.getString(R.string.sync_status_connected)
            karaDavStatusValue.setTextColor(Color.parseColor("#E5C07B"))
            layoutKaraDavInfo.visibility = View.VISIBLE
            txtKaraDavUrl.text = ctx.getString(R.string.sync_karadav_server_prefix, config.serverUrl)
            txtKaraDavAuth.text = if (config.username.isNotBlank()) {
                ctx.getString(R.string.sync_karadav_auth_user, config.username)
            } else {
                ctx.getString(R.string.sync_karadav_auth_anonymous)
            }
            btnKaraDavConfigure.text = ctx.getString(R.string.sync_karadav_btn_edit)
            btnKaraDavTest.visibility = View.VISIBLE
            btnKaraDavDisconnect.visibility = View.VISIBLE
        } else {
            karaDavStatusValue.text = ctx.getString(R.string.sync_status_not_configured)
            karaDavStatusValue.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            layoutKaraDavInfo.visibility = View.GONE
            btnKaraDavConfigure.text = ctx.getString(R.string.sync_karadav_btn_configure)
            btnKaraDavTest.visibility = View.GONE
            btnKaraDavDisconnect.visibility = View.GONE
        }
    }

    fun renderLastSyncTime(
        ctx: Context,
        selectedProvider: SyncProvider,
        txtLastSync: TextView
    ) {
        val lastSync = when (selectedProvider) {
            SyncProvider.KARADAV -> KaraDavManager.getLastSyncTimestamp(ctx)
            SyncProvider.YANDEX_DISK -> YandexDiskManager.getLastSyncTimestamp(ctx)
        }
        if (lastSync > 0L) {
            val sdf = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
            txtLastSync.text = ctx.getString(R.string.sync_last_time_format, sdf.format(Date(lastSync)))
        } else {
            txtLastSync.text = ctx.getString(R.string.sync_last_time_never)
        }
    }

    fun renderLocalFolderDisplay(
        ctx: Context,
        txtLocalDownloadFolder: TextView
    ) {
        val displayName = SyncSettingsManager.getDownloadFolderDisplayName(ctx)
        txtLocalDownloadFolder.text = displayName

        if (SyncSettingsManager.getDownloadFolderUri(ctx) != null) {
            if (!SyncSettingsManager.isFolderAccessible(ctx)) {
                txtLocalDownloadFolder.setTextColor(0xFFFF4D4D.toInt())
                CustomToast.show(ctx, "Выбранная папка недоступна. Выберите папку заново.")
            } else {
                txtLocalDownloadFolder.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            }
        } else {
            txtLocalDownloadFolder.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        }
    }

    fun renderAutoSyncStatus(
        ctx: Context,
        event: AutoSyncStatusEvent,
        viewAutoSyncDot: View,
        txtAutoSyncStatus: TextView
    ) {
        val dotColor: Int
        val label: String
        when (event.status) {
            AutoSyncStatus.SYNCING -> {
                dotColor = GlassDialogHelper.GOLD
                label = ctx.getString(R.string.sync_auto_status_syncing)
            }
            AutoSyncStatus.PENDING -> {
                dotColor = GlassDialogHelper.GOLD
                label = ctx.getString(R.string.sync_auto_status_pending)
            }
            AutoSyncStatus.SUCCESS -> {
                dotColor = GlassDialogHelper.SUCCESS
                val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                val timeStr = if (event.timestampMs > 0L) fmt.format(Date(event.timestampMs)) else "--:--"
                label = ctx.getString(R.string.sync_auto_status_success, timeStr)
            }
            AutoSyncStatus.DEFERRED -> {
                dotColor = GlassDialogHelper.WARNING
                label = ctx.getString(R.string.sync_auto_status_deferred)
            }
            AutoSyncStatus.DISABLED -> {
                dotColor = Color.parseColor("#667085")
                label = ctx.getString(R.string.sync_auto_status_disabled)
            }
            AutoSyncStatus.IDLE -> {
                dotColor = Color.parseColor("#667085")
                label = ctx.getString(R.string.sync_auto_status_idle)
            }
        }
        val outboxCount = SyncOutboxManager.getPendingCount(ctx)
        val hasQueueBadge = outboxCount > 0 &&
            event.status != AutoSyncStatus.SYNCING &&
            event.status != AutoSyncStatus.DISABLED
        val displayLabel = if (hasQueueBadge) {
            "$label · ${ctx.getString(R.string.sync_auto_status_outbox, outboxCount)} ›"
        } else {
            label
        }
        viewAutoSyncDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        txtAutoSyncStatus.text = displayLabel
        txtAutoSyncStatus.setTextColor(
            if (hasQueueBadge) GlassDialogHelper.GOLD
            else ContextCompat.getColor(ctx, R.color.text_secondary)
        )
    }

    fun renderRunningProgress(
        ctx: Context,
        state: YandexSyncState,
        txtSyncStatus: TextView,
        progressSync: ProgressBar,
        txtSyncProgressCount: TextView,
        layoutIndividualProgress: LinearLayout,
        txtCurrentFileName: TextView,
        progressIndividual: ProgressBar,
        txtIndividualProgressCount: TextView,
        txtRemainingTime: TextView,
        txtSyncStatsDetail: TextView,
        btnCancelSync: Button
    ) {
        txtSyncStatus.text = state.statusText

        if (state.stage == YandexSyncState.Stage.PREPARING ||
            (state.stage == YandexSyncState.Stage.SCANNING && state.total == 0)
        ) {
            progressSync.isIndeterminate = true
            txtSyncProgressCount.text = ""
        } else {
            progressSync.isIndeterminate = false
            progressSync.max = state.total
            progressSync.progress = state.completed
            txtSyncProgressCount.text = "${state.completed} / ${state.total} (${state.percent}%)"
        }

        if (state.currentFileName != null) {
            layoutIndividualProgress.visibility = View.VISIBLE
            txtCurrentFileName.text = "Файл: ${state.currentFileName}"

            val filePercent = if (state.currentFileTotalBytes > 0) {
                ((state.currentFileBytesTransferred * 100) / state.currentFileTotalBytes).toInt()
            } else {
                0
            }
            progressIndividual.max = 100
            progressIndividual.progress = filePercent

            val transferredStr = Formatter.formatFileSize(ctx, state.currentFileBytesTransferred)
            val totalStr = Formatter.formatFileSize(ctx, state.currentFileTotalBytes)
            txtIndividualProgressCount.text = "$transferredStr из $totalStr ($filePercent%)"
        } else {
            layoutIndividualProgress.visibility = View.GONE
        }

        if (state.remainingTimeSeconds >= 0L) {
            val timeStr = if (state.remainingTimeSeconds < 60L) {
                "Меньше минуты"
            } else {
                val mins = state.remainingTimeSeconds / 60
                val secs = state.remainingTimeSeconds % 60
                if (secs > 0) "${mins} мин ${secs} сек" else "${mins} мин"
            }
            txtRemainingTime.text = "Оставшееся время: $timeStr"
            txtRemainingTime.visibility = View.VISIBLE
        } else {
            txtRemainingTime.text = if (state.stage == YandexSyncState.Stage.PROGRESS_SYNC) {
                "Обмен прогрессом и заметками..."
            } else {
                "Оставшееся время: Расчёт..."
            }
            txtRemainingTime.visibility = View.VISIBLE
        }

        txtSyncStatsDetail.text = if (SyncSettingsManager.isSyncProgressAndNotesOnly(ctx)) {
            "Режим: прогресс чтения и заметки"
        } else {
            "Скачано: ${state.downloadedCount} книг | Загружено: ${state.uploadedCount} книг"
        }
        txtSyncStatsDetail.visibility = View.VISIBLE
        btnCancelSync.visibility = View.VISIBLE
    }
}
