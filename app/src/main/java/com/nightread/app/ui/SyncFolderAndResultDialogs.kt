package com.nightread.app.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.nightread.app.R
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.KaraDavSyncBackend
import com.nightread.app.data.SyncErrorHandler
import com.nightread.app.data.SyncNetworkChecker
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.data.YandexDiskManager
import com.nightread.app.data.YandexSyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Диалоги выбора облачных папок (Яндекс Диск / KaraDAV) и отчёта о завершении синхронизации.
 */
internal object SyncFolderAndResultDialogs {
    private const val TAG = "YandexSyncFragment"

    fun showSyncCompleteDialog(
        fragment: Fragment,
        getActiveDialog: () -> AlertDialog?,
        setActiveDialog: (AlertDialog?) -> Unit,
        dismissActiveDialog: () -> Unit,
        ctx: android.content.Context,
        state: YandexSyncState
    ) {
        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_sync_complete, null)
        val tvProvider = dialogView.findViewById<TextView>(R.id.tvSyncCompleteProvider)
        val tvNote = dialogView.findViewById<TextView>(R.id.tvSyncCompleteNote)
        val layoutStats = dialogView.findViewById<View>(R.id.layoutSyncCompleteStats)
        val tvDownloaded = dialogView.findViewById<TextView>(R.id.tvDownloadedCount)
        val tvUploaded = dialogView.findViewById<TextView>(R.id.tvUploadedCount)
        val btnOk = dialogView.findViewById<MaterialButton>(R.id.btnSyncCompleteOk)

        tvProvider.text = state.providerTitle.ifBlank { "Яндекс Диск" }

        val progressOnlySummary = SyncSettingsManager.isSyncProgressAndNotesOnly(ctx) &&
            state.downloadedCount == 0 && state.uploadedCount == 0
        if (progressOnlySummary) {
            tvNote.visibility = View.VISIBLE
            layoutStats.visibility = View.GONE
        } else {
            tvNote.visibility = View.GONE
            layoutStats.visibility = View.VISIBLE
            tvDownloaded.text = state.downloadedCount.toString()
            tvUploaded.text = state.uploadedCount.toString()
        }

        dismissActiveDialog()
        val dialog = AlertDialog.Builder(ctx)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        btnOk.setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener {
            if (getActiveDialog() === dialog) {
                setActiveDialog(null)
            }
        }

        dialog.show()
        GlassDialogHelper.applyGlassWindow(dialog)
        setActiveDialog(dialog)
    }

    fun showYandexFolderSelectionDialog(
        fragment: Fragment,
        setActiveDialog: (AlertDialog?) -> Unit,
        dismissActiveDialog: () -> Unit,
        onFolderSelected: () -> Unit
    ) {
        val ctx = fragment.requireContext()
        if (!SyncNetworkChecker(ctx).isConnected()) {
            CustomToast.show(ctx, "Отсутствует подключение к интернету")
            return
        }

        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val pd = GlassDialogHelper.showProgressDialog(ctx, "Загрузка папок...")

            var fetchError: Exception? = null
            val folders = try {
                withContext(Dispatchers.IO) {
                    try {
                        YandexDiskManager.getFolders(ctx, "/", throwOnError = true)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        fetchError = e
                        emptyList()
                    }
                }
            } finally {
                if (pd.isShowing) {
                    runCatching { pd.dismiss() }
                }
            }
            if (!fragment.isAdded) return@launch

            val yandexFetchError = fetchError
            if (yandexFetchError != null) {
                CustomToast.show(ctx, com.nightread.app.data.SyncErrorHandler.getUserFriendlyMessage(yandexFetchError))
                if (!YandexDiskManager.isAuthorized(ctx)) {
                    onFolderSelected()
                }
                return@launch
            }

            val folderNames = folders.map { it.name }.toMutableList()
            folderNames.add(0, "/")

            dismissActiveDialog()
            val d = GlassDialogHelper.showItemsDialog(
                context = ctx,
                title = "Папка на Яндекс Диске",
                items = folderNames,
                iconRes = R.drawable.ic_cloud_sync,
                onSelected = { which ->
                    val selectedPath = if (which == 0) "/" else folders[which - 1].path
                    YandexDiskManager.setSyncFolder(ctx, selectedPath)
                    onFolderSelected()
                }
            )
            setActiveDialog(d)
        }
    }

    fun showKaraDavFolderDialog(
        fragment: Fragment,
        setActiveDialog: (AlertDialog?) -> Unit,
        dismissActiveDialog: () -> Unit,
        onFolderSelected: () -> Unit
    ) {
        val ctx = fragment.requireContext()
        if (!SyncNetworkChecker(ctx).isLocalOrInternetConnected()) {
            CustomToast.show(ctx, "Нет подключения к домашней сети (Wi-Fi / LAN)")
            return
        }

        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val pd = GlassDialogHelper.showProgressDialog(ctx, "Чтение папок KaraDAV...")

            var fetchError: Exception? = null
            val folders = try {
                withContext(Dispatchers.IO) {
                    try {
                        KaraDavSyncBackend(ctx).listFolders(ctx, "/", throwOnError = true)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        fetchError = e
                        emptyList()
                    }
                }
            } finally {
                if (pd.isShowing) {
                    runCatching { pd.dismiss() }
                }
            }
            if (!fragment.isAdded) return@launch

            val karaFetchError = fetchError
            if (karaFetchError != null) {
                CustomToast.show(ctx, com.nightread.app.data.SyncErrorHandler.getUserFriendlyMessage(karaFetchError))
                return@launch
            }

            val folderPaths = folders.map { it.path }.toMutableList()
            if (!folderPaths.contains("/")) folderPaths.add(0, "/")

            dismissActiveDialog()
            val d = GlassDialogHelper.showItemsDialog(
                context = ctx,
                title = "Папка на сервере KaraDAV",
                items = folderPaths,
                iconRes = R.drawable.ic_cloud_sync,
                onSelected = { which ->
                    KaraDavManager.setSyncFolder(ctx, folderPaths[which])
                    onFolderSelected()
                },
                neutralText = "Указать путь вручную",
                onNeutral = {
                    showManualKaraDavFolderInputDialog(fragment, setActiveDialog, dismissActiveDialog, onFolderSelected)
                }
            )
            setActiveDialog(d)
        }
    }

    fun showManualKaraDavFolderInputDialog(
        fragment: Fragment,
        setActiveDialog: (AlertDialog?) -> Unit,
        dismissActiveDialog: () -> Unit,
        onFolderSelected: () -> Unit
    ) {
        val ctx = fragment.requireContext()
        val input = GlassDialogHelper.makeInput(
            context = ctx,
            initialText = KaraDavManager.getSyncFolder(ctx),
            hint = "/Books",
            singleLine = true
        )
        dismissActiveDialog()
        val d = GlassDialogHelper.showDialog(
            context = ctx,
            title = "Путь к папке на KaraDAV",
            iconRes = R.drawable.ic_cloud_sync,
            contentView = input,
            positiveText = "Сохранить",
            onPositive = {
                val raw = input.text.toString().trim().ifEmpty { "/Books" }
                KaraDavManager.setSyncFolder(ctx, raw)
                onFolderSelected()
            },
            negativeText = "Отмена"
        )
        setActiveDialog(d)
    }

}
