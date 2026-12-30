package com.nightread.app.ui

import android.content.Context
import android.util.Log
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncBackendFactory
import com.nightread.app.data.SyncCancellationManager
import com.nightread.app.data.SyncNetworkChecker
import com.nightread.app.data.SyncProvider
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.data.YandexDiskManager
import com.nightread.app.data.YandexSyncState
import com.nightread.app.service.AutoSyncScheduler
import com.nightread.app.service.SyncWorker
import com.nightread.app.util.AppScopes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object SyncWorkerCoordinator {
    private const val TAG = "YandexSyncFragment"

    fun syncWorkerModeFor(provider: SyncProvider): String = when (provider) {
        SyncProvider.YANDEX_DISK -> SyncWorker.PROVIDER_YANDEX
        SyncProvider.KARADAV -> SyncWorker.PROVIDER_KARADAV
    }

    fun isAnySyncWorkerActive(workManager: WorkManager): Boolean {
        val manualInfos = workManager.getWorkInfosForUniqueWork("YandexSyncUniqueWork").get()
        val yandexAutoInfos = workManager.getWorkInfosForUniqueWork("YandexAutoSyncWork").get()
        val yandexImmInfos = workManager.getWorkInfosForUniqueWork("YandexAutoSyncImmediateWork").get()
        val karaDavAutoInfos = workManager.getWorkInfosForUniqueWork("KaraDavAutoSyncWork").get()
        val karaDavImmInfos = workManager.getWorkInfosForUniqueWork("KaraDavAutoSyncImmediateWork").get()
        return manualInfos.any {
            it.state == WorkInfo.State.RUNNING ||
                it.state == WorkInfo.State.ENQUEUED
        } || yandexAutoInfos.any {
            it.state == WorkInfo.State.RUNNING
        } || yandexImmInfos.any {
            it.state == WorkInfo.State.RUNNING
        } || karaDavAutoInfos.any {
            it.state == WorkInfo.State.RUNNING
        } || karaDavImmInfos.any {
            it.state == WorkInfo.State.RUNNING
        }
    }

    fun resetStaleSyncStateIfIdle(context: Context, workManager: WorkManager) {
        val isWorkerActive = isAnySyncWorkerActive(workManager)
        if (!isWorkerActive) {
            if (SyncSettingsManager.isSyncing(context) || YandexSyncState.state.value.isRunning) {
                Log.w("SYNC_FRAGMENT_ERROR", "Resetting stale sync state on load.")
                SyncSettingsManager.setSyncing(context, false)
                SyncCancellationManager.reset()
                YandexSyncState.reset()
            }
        }
    }

    fun startForegroundSync(
        fragment: Fragment,
        providerMode: String,
        cancelProgressPull: () -> Unit
    ) {
        val ctx = fragment.context ?: return
        val appCtx = ctx.applicationContext
        cancelProgressPull()

        if (YandexSyncState.state.value.isRunning) {
            CustomToast.show(ctx, "Синхронизация уже выполняется!")
            return
        }

        if (SyncSettingsManager.isSyncing(appCtx)) {
            fragment.viewLifecycleOwner.lifecycleScope.launch {
                val isActuallyActive = withContext(Dispatchers.IO) {
                    try {
                        isAnySyncWorkerActive(WorkManager.getInstance(appCtx))
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!fragment.isAdded) return@launch
                if (isActuallyActive) {
                    CustomToast.show(appCtx, "Синхронизация уже выполняется!")
                    return@launch
                }
                SyncSettingsManager.setSyncing(appCtx, false)
                SyncCancellationManager.reset()
                launchForegroundSyncWorker(appCtx, providerMode)
            }
            return
        }

        launchForegroundSyncWorker(appCtx, providerMode)
    }

    private fun launchForegroundSyncWorker(ctx: Context, providerMode: String) {
        try {
            if (YandexSyncState.state.value.isRunning) {
                CustomToast.show(ctx, "Синхронизация уже выполняется!")
                return
            }

            val networkChecker = SyncNetworkChecker(ctx)
            when (providerMode) {
                SyncWorker.PROVIDER_YANDEX -> {
                    if (!YandexDiskManager.isAuthorized(ctx)) {
                        CustomToast.show(ctx, "Ошибка: Авторизуйтесь на Яндекс Диске")
                        return
                    }
                    if (!networkChecker.isConnected()) {
                        CustomToast.show(ctx, "Отсутствует подключение к интернету")
                        return
                    }
                }
                SyncWorker.PROVIDER_KARADAV -> {
                    if (!KaraDavManager.isConfigured(ctx)) {
                        CustomToast.show(ctx, "Настройте подключение к KaraDAV")
                        return
                    }
                    if (!networkChecker.isLocalOrInternetConnected()) {
                        CustomToast.show(ctx, "Нет подключения к домашней сети (Wi-Fi / LAN)")
                        return
                    }
                }
                SyncWorker.PROVIDER_ALL -> {
                    val configured = SyncBackendFactory.getConfiguredBackends(ctx)
                    if (configured.isEmpty()) {
                        CustomToast.show(ctx, "Подключите хотя бы один источник синхронизации")
                        return
                    }
                    if (configured.none { it.hasNetworkConnection(ctx) }) {
                        CustomToast.show(ctx, "Отсутствует подключение к сети")
                        return
                    }
                }
            }

            val titleLabel = when (providerMode) {
                SyncWorker.PROVIDER_KARADAV -> "KaraDAV"
                SyncWorker.PROVIDER_ALL -> "Все облака"
                else -> "Яндекс Диск"
            }

            SyncCancellationManager.reset()
            YandexSyncState.update {
                it.copy(
                    isRunning = true,
                    stage = YandexSyncState.Stage.PREPARING,
                    statusText = "Запуск синхронизации ($titleLabel)...",
                    finished = false,
                    error = null,
                    providerTitle = titleLabel
                )
            }

            val inputData = workDataOf(SyncWorker.KEY_SYNC_PROVIDER to providerMode)
            val workRequest = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(inputData)
                .addTag("YandexSyncWork")
                .build()

            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "YandexSyncUniqueWork",
                ExistingWorkPolicy.REPLACE,
                workRequest
            )
            CustomToast.show(ctx, "Синхронизация ($titleLabel) запущена")
        } catch (e: Throwable) {
            Log.e("SYNC_UI", "Error starting sync", e)
            CustomToast.show(ctx, "Ошибка при запуске синхронизации")
            YandexSyncState.update {
                it.copy(
                    isRunning = false,
                    stage = YandexSyncState.Stage.ERROR,
                    statusText = e.localizedMessage ?: "Ошибка при запуске",
                    finished = true,
                    error = e.localizedMessage
                )
            }
        }
    }

    fun cancelForegroundSync(
        fragment: Fragment,
        cancelProgressPull: () -> Unit
    ) {
        val ctx = fragment.requireContext().applicationContext
        cancelProgressPull()
        SyncCancellationManager.setCancelled(true)
        YandexSyncState.duplicateResolution?.complete(emptyList())
        YandexSyncState.update {
            if (it.isRunning) {
                it.copy(statusText = "Отмена синхронизации...")
            } else {
                it
            }
        }

        val wm = WorkManager.getInstance(ctx)
        wm.cancelUniqueWork("YandexSyncUniqueWork")
        wm.cancelUniqueWork("YandexAutoSyncImmediateWork")
        wm.cancelUniqueWork("KaraDavAutoSyncImmediateWork")
        wm.cancelAllWorkByTag("YandexSyncWork")
        // Re-ensure future scheduled auto-sync jobs remain armed
        if (SettingsManager.isAnyAutoSyncEnabled(ctx)) {
            AutoSyncScheduler.scheduleAutoSync(ctx, forceReplace = false)
        }
        CustomToast.show(ctx, "Запрос на отмену отправлен")

        // Detached supervised IO scope so cleanup completes even if user navigates away immediately
        AppScopes.io.launch {
            var active = true
            repeat(12) {
                delay(250)
                active = try {
                    isAnySyncWorkerActive(wm)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed checking active sync workers during cancel", e)
                    false
                }
                if (!active) return@repeat
            }
            if (!active && (YandexSyncState.state.value.isRunning || SyncSettingsManager.isSyncing(ctx))) {
                SyncSettingsManager.setSyncing(ctx, false)
                SyncCancellationManager.reset()
                YandexSyncState.update {
                    it.copy(
                        isRunning = false,
                        stage = YandexSyncState.Stage.IDLE,
                        statusText = "Синхронизация отменена",
                        finished = true,
                        success = false,
                        error = "Синхронизация отменена"
                    )
                }
            }
        }
    }
}
