package com.nightread.app.ui

import android.content.Context
import android.graphics.Color
import android.text.format.Formatter
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.nightread.app.R
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.SyncErrorHandler
import com.nightread.app.data.SyncNetworkChecker
import com.nightread.app.data.SyncProvider
import com.nightread.app.data.YandexDiskManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal object SyncYandexCardBinder {

    fun renderYandexCard(
        fragment: Fragment,
        ctx: Context,
        authorized: Boolean,
        statusValue: TextView,
        btnConnect: Button,
        btnDisconnect: Button,
        layoutStorage: LinearLayout,
        txtUsername: TextView,
        txtStorage: TextView,
        progressStorage: ProgressBar,
        currentJob: Job?,
        onJobChanged: (Job?) -> Unit,
        onSessionExpired: () -> Unit
    ) {
        if (authorized) {
            statusValue.text = fragment.getString(R.string.sync_status_connected)
            statusValue.setTextColor(Color.parseColor("#E5C07B"))
            btnConnect.visibility = View.GONE
            btnDisconnect.visibility = View.VISIBLE
            layoutStorage.visibility = View.VISIBLE
            txtUsername.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            txtStorage.visibility = View.VISIBLE
            progressStorage.visibility = View.VISIBLE

            currentJob?.cancel()
            val newJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val info = YandexDiskManager.getDiskInfo(ctx)
                    if (!fragment.isAdded) return@launch
                    statusValue.text = fragment.getString(R.string.sync_status_connected)
                    statusValue.setTextColor(Color.parseColor("#E5C07B"))
                    txtUsername.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    txtStorage.visibility = View.VISIBLE
                    progressStorage.visibility = View.VISIBLE

                    val userName = info.user?.displayName ?: info.user?.login ?: fragment.getString(R.string.unknown_title)
                    txtUsername.text = fragment.getString(R.string.sync_user_prefix, userName)

                    val usedStr = Formatter.formatFileSize(ctx, info.usedSpace)
                    val totalStr = Formatter.formatFileSize(ctx, info.totalSpace)
                    txtStorage.text = fragment.getString(R.string.sync_storage_format, usedStr, totalStr)

                    val percent = if (info.totalSpace > 0) {
                        ((info.usedSpace.toDouble() / info.totalSpace) * 100).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    progressStorage.progress = percent
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SYNC_FRAGMENT_ERROR", "Error loading disk info in updateUi", e)
                    if (!fragment.isAdded) return@launch
                    if (!YandexDiskManager.isAuthorized(ctx)) {
                        CustomToast.show(ctx, "Сессия Яндекс Диска истекла, войдите заново")
                        onSessionExpired()
                        return@launch
                    }
                    statusValue.text = "Нет связи"
                    statusValue.setTextColor(Color.parseColor("#EF5350"))
                    val friendly = SyncErrorHandler.getUserFriendlyMessage(e)
                    val vpnActive = SyncNetworkChecker(ctx).isVpnActive()
                    val vpnSuffix = if (vpnActive && !friendly.contains("VPN", ignoreCase = true)) {
                        "\nВозможно, мешает активный VPN."
                    } else {
                        ""
                    }
                    txtUsername.text = "Ошибка: $friendly$vpnSuffix"
                    txtUsername.setTextColor(Color.parseColor("#EF5350"))
                    txtStorage.visibility = View.GONE
                    progressStorage.visibility = View.GONE
                }
            }
            onJobChanged(newJob)
        } else {
            currentJob?.cancel()
            onJobChanged(null)
            statusValue.text = fragment.getString(R.string.sync_status_not_authorized)
            statusValue.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            btnConnect.visibility = View.VISIBLE
            btnDisconnect.visibility = View.GONE
            layoutStorage.visibility = View.GONE
        }
    }

    fun renderSyncActionCard(
        fragment: Fragment,
        ctx: Context,
        selectedProvider: SyncProvider,
        yandexAuthorized: Boolean,
        karaDavConfigured: Boolean,
        isRunning: Boolean,
        cardSync: View,
        layoutSyncProgress: LinearLayout,
        txtSyncParamsDesc: TextView,
        txtSyncFolder: TextView,
        btnSyncNow: Button,
        btnSyncBoth: Button,
        txtLastSync: TextView,
        onConflictsCountUpdated: () -> Unit
    ) {
        val activeConfigured = when (selectedProvider) {
            SyncProvider.YANDEX_DISK -> yandexAuthorized
            SyncProvider.KARADAV -> karaDavConfigured
        }
        if (activeConfigured || isRunning) {
            cardSync.visibility = View.VISIBLE
            when (selectedProvider) {
                SyncProvider.KARADAV -> {
                    txtSyncParamsDesc.text = fragment.getString(R.string.sync_karadav_params_desc)
                    txtSyncFolder.text = fragment.getString(R.string.sync_folder_prefix, KaraDavManager.getSyncFolder(ctx))
                    if (!isRunning) {
                        btnSyncNow.text = fragment.getString(R.string.sync_btn_sync_karadav)
                    }
                }
                SyncProvider.YANDEX_DISK -> {
                    txtSyncParamsDesc.text = fragment.getString(R.string.sync_params_desc)
                    txtSyncFolder.text = fragment.getString(R.string.sync_folder_prefix, YandexDiskManager.getSyncFolder(ctx))
                    if (!isRunning) {
                        btnSyncNow.text = fragment.getString(R.string.sync_btn_sync_yandex)
                    }
                }
            }

            val configuredCount = listOf(yandexAuthorized, karaDavConfigured).count { it }
            btnSyncBoth.visibility = if (configuredCount >= 2 && !isRunning) {
                View.VISIBLE
            } else {
                View.GONE
            }

            SyncProgressAndStatusBinder.renderLastSyncTime(ctx, selectedProvider, txtLastSync)
            onConflictsCountUpdated()
        } else {
            cardSync.visibility = View.GONE
            layoutSyncProgress.visibility = View.GONE
        }
    }
}
