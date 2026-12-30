package com.nightread.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.nightread.app.MainActivity
import com.nightread.app.R
import com.nightread.app.data.AutoSyncStatusEvent
import com.nightread.app.data.CloudProgressSyncHelper
import com.nightread.app.data.DuplicateGroup
import com.nightread.app.data.KaraDavManager
import com.nightread.app.data.PositionHistoryManager
import com.nightread.app.data.SyncBackendFactory
import com.nightread.app.data.SyncCancellationManager
import com.nightread.app.data.SyncErrorHandler
import com.nightread.app.data.SyncNetworkChecker
import com.nightread.app.data.SyncOutboxManager
import com.nightread.app.data.SyncProvider
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.data.YandexDiskManager
import com.nightread.app.data.YandexSyncState
import com.nightread.app.service.SyncWorker
import com.nightread.app.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Экран синхронизации книг, заметок и прогресса чтения.
 * Поддерживает Яндекс Диск и KaraDAV (WebDAV).
 */
class YandexSyncFragment : Fragment() {

    companion object {
        private const val TAG = "YandexSyncFragment"

        fun newInstance(): YandexSyncFragment = YandexSyncFragment()
    }

    private lateinit var btnMenu: ImageButton
    private lateinit var btnProviderYandex: MaterialButton
    private lateinit var btnProviderKaraDav: MaterialButton

    // Yandex Disk views
    private lateinit var cardConnection: View
    private lateinit var statusValue: TextView
    private lateinit var layoutStorage: LinearLayout
    private lateinit var txtUsername: TextView
    private lateinit var txtStorage: TextView
    private lateinit var progressStorage: ProgressBar
    private lateinit var btnConnect: Button
    private lateinit var btnDisconnect: Button

    // KaraDAV views
    private lateinit var cardKaraDavConnection: View
    private lateinit var karaDavStatusValue: TextView
    private lateinit var layoutKaraDavInfo: LinearLayout
    private lateinit var txtKaraDavUrl: TextView
    private lateinit var txtKaraDavAuth: TextView
    private lateinit var btnKaraDavConfigure: Button
    private lateinit var btnKaraDavTest: Button
    private lateinit var btnKaraDavDisconnect: Button

    // Sync controls views
    private lateinit var cardSync: View
    private lateinit var txtSyncParamsDesc: TextView
    private lateinit var txtSyncFolder: TextView
    private lateinit var btnSelectFolder: Button
    private lateinit var switchProgressAndNotesOnly: SwitchCompat
    private lateinit var switchAutoProgressPush: SwitchCompat
    private lateinit var layoutAutoSyncStatus: View
    private lateinit var viewAutoSyncDot: View
    private lateinit var txtAutoSyncStatus: TextView
    private lateinit var btnSyncNow: Button
    private lateinit var btnSyncBoth: Button

    private lateinit var txtLocalDownloadFolder: TextView
    private lateinit var btnSelectLocalFolder: Button

    // Progress views
    private lateinit var layoutSyncProgress: LinearLayout
    private lateinit var txtSyncStatus: TextView
    private lateinit var progressSync: ProgressBar
    private lateinit var txtSyncProgressCount: TextView
    private lateinit var txtRemainingTime: TextView
    private lateinit var txtSyncStatsDetail: TextView
    private lateinit var btnCancelSync: Button

    private lateinit var layoutIndividualProgress: LinearLayout
    private lateinit var txtCurrentFileName: TextView
    private lateinit var progressIndividual: ProgressBar
    private lateinit var txtIndividualProgressCount: TextView

    private lateinit var composeSyncAnimation: ComposeView
    private lateinit var txtLastSync: TextView

    private var selectedProvider: SyncProvider = SyncProvider.YANDEX_DISK
    private var pendingSyncMode: String = SyncWorker.PROVIDER_YANDEX

    private var duplicatesDialogShowing = false
    private var duplicatesDialog: AlertDialog? = null
    private var activeDialog: AlertDialog? = null
    private var progressPullJob: Job? = null
    private var yandexInfoJob: Job? = null
    private val pendingConflictsCardHelper = SyncPendingConflictsCardHelper()

    private val authLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!isAdded) return@registerForActivityResult
        val ctx = context ?: return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            CustomToast.show(ctx, "Авторизация прошла успешно!")
            updateUi()
        }
    }

    private val selectLocalFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val ctx = requireContext()
            try {
                val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                ctx.contentResolver.takePersistableUriPermission(uri, takeFlags)
                SyncSettingsManager.setDownloadFolderUri(ctx, uri.toString())
                updateLocalFolderDisplay()
                CustomToast.show(ctx, "Локальная папка успешно изменена!")
            } catch (e: Exception) {
                Log.e(TAG, "Error taking persistable permission for uri: $uri", e)
                CustomToast.show(ctx, "Не удалось получить доступ к папке. Попробуйте другую.")
            }
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            context?.let { ctx ->
                CustomToast.show(ctx, "Разрешение отклонено. Синхронизация запустится без уведомлений.")
            }
        }
        startForegroundSync(pendingSyncMode)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_sync, container, false)
        bindViews(view)
        setupComposeAnimation()
        pendingConflictsCardHelper.setup(view.context, txtLastSync) {
            openPendingConflictsResolver()
        }
        selectedProvider = SyncSettingsManager.getSelectedProvider(requireContext())
        setupControls(view)
        return view
    }

    private fun bindViews(view: View) {
        btnMenu = view.findViewById(R.id.header_btn_left)
        view.findViewById<TextView>(R.id.header_title)?.text = getString(R.string.drawer_sync)

        btnProviderYandex = view.findViewById(R.id.btnProviderYandex)
        btnProviderKaraDav = view.findViewById(R.id.btnProviderKaraDav)

        cardConnection = view.findViewById(R.id.cardConnection)
        statusValue = view.findViewById(R.id.statusValue)
        layoutStorage = view.findViewById(R.id.layoutStorage)
        txtUsername = view.findViewById(R.id.txtUsername)
        txtStorage = view.findViewById(R.id.txtStorage)
        progressStorage = view.findViewById(R.id.progressStorage)
        btnConnect = view.findViewById(R.id.btnConnect)
        btnDisconnect = view.findViewById(R.id.btnDisconnect)

        cardKaraDavConnection = view.findViewById(R.id.cardKaraDavConnection)
        karaDavStatusValue = view.findViewById(R.id.karaDavStatusValue)
        layoutKaraDavInfo = view.findViewById(R.id.layoutKaraDavInfo)
        txtKaraDavUrl = view.findViewById(R.id.txtKaraDavUrl)
        txtKaraDavAuth = view.findViewById(R.id.txtKaraDavAuth)
        btnKaraDavConfigure = view.findViewById(R.id.btnKaraDavConfigure)
        btnKaraDavTest = view.findViewById(R.id.btnKaraDavTest)
        btnKaraDavDisconnect = view.findViewById(R.id.btnKaraDavDisconnect)

        cardSync = view.findViewById(R.id.cardSync)
        txtSyncParamsDesc = view.findViewById(R.id.txtSyncParamsDesc)
        switchProgressAndNotesOnly = view.findViewById(R.id.switchProgressAndNotesOnly)
        switchAutoProgressPush = view.findViewById(R.id.switchAutoProgressPush)
        layoutAutoSyncStatus = view.findViewById(R.id.layoutAutoSyncStatus)
        viewAutoSyncDot = view.findViewById(R.id.viewAutoSyncDot)
        txtAutoSyncStatus = view.findViewById(R.id.txtAutoSyncStatus)
        btnSyncNow = view.findViewById(R.id.btnSyncNow)
        btnSyncBoth = view.findViewById(R.id.btnSyncBoth)
        txtSyncFolder = view.findViewById(R.id.txtSyncFolder)
        btnSelectFolder = view.findViewById(R.id.btnSelectFolder)

        txtLocalDownloadFolder = view.findViewById(R.id.txtLocalDownloadFolder)
        btnSelectLocalFolder = view.findViewById(R.id.btnSelectLocalFolder)

        layoutSyncProgress = view.findViewById(R.id.layoutSyncProgress)
        txtSyncStatus = view.findViewById(R.id.txtSyncStatus)
        progressSync = view.findViewById(R.id.progressSync)
        txtSyncProgressCount = view.findViewById(R.id.txtSyncProgressCount)
        txtRemainingTime = view.findViewById(R.id.txtRemainingTime)
        txtSyncStatsDetail = view.findViewById(R.id.txtSyncStatsDetail)
        btnCancelSync = view.findViewById(R.id.btnCancelSync)

        layoutIndividualProgress = view.findViewById(R.id.layoutIndividualProgress)
        txtCurrentFileName = view.findViewById(R.id.txtCurrentFileName)
        progressIndividual = view.findViewById(R.id.progressIndividual)
        txtIndividualProgressCount = view.findViewById(R.id.txtIndividualProgressCount)

        composeSyncAnimation = view.findViewById(R.id.composeSyncAnimation)
        txtLastSync = view.findViewById(R.id.txtLastSync)
    }

    private fun setupComposeAnimation() {
        composeSyncAnimation.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                MyApplicationTheme {
                    val syncState by YandexSyncState.state.collectAsStateWithLifecycle()
                    SyncAnimationScreen(syncState)
                }
            }
        }
    }

    private fun setupControls(view: View) {
        switchProgressAndNotesOnly.isChecked = SyncSettingsManager.isSyncProgressAndNotesOnly(requireContext())
        switchProgressAndNotesOnly.setOnCheckedChangeListener { _, isChecked ->
            SyncSettingsManager.setSyncProgressAndNotesOnly(requireContext(), isChecked)
        }

        val switchSyncProfileAndTts = view.findViewById<SwitchCompat>(R.id.switchSyncProfileAndTts)
        switchSyncProfileAndTts.isChecked = SyncSettingsManager.isSyncProfileAndTtsEnabled(requireContext())
        switchSyncProfileAndTts.setOnCheckedChangeListener { _, isChecked ->
            SyncSettingsManager.setSyncProfileAndTtsEnabled(requireContext(), isChecked)
        }

        val switchSyncReadingStats = view.findViewById<SwitchCompat>(R.id.switchSyncReadingStats)
        switchSyncReadingStats.isChecked = SyncSettingsManager.isSyncReadingStatsEnabled(requireContext())
        switchSyncReadingStats.setOnCheckedChangeListener { _, isChecked ->
            SyncSettingsManager.setSyncReadingStatsEnabled(requireContext(), isChecked)
        }

        switchAutoProgressPush.isChecked = SyncSettingsManager.isAutoProgressPushEnabled(requireContext())
        updateAutoSyncStatusUi(SyncSettingsManager.getAutoSyncStatusEvent(requireContext()))
        switchAutoProgressPush.setOnCheckedChangeListener { _, isChecked ->
            SyncSettingsManager.setAutoProgressPushEnabled(requireContext(), isChecked)
        }
        layoutAutoSyncStatus.setOnClickListener {
            showOutboxQueueDialog()
        }

        btnMenu.setOnClickListener {
            (activity as? MainActivity)?.openDrawer()
        }

        btnProviderYandex.setOnClickListener {
            selectedProvider = SyncProvider.YANDEX_DISK
            SyncSettingsManager.setSelectedProvider(requireContext(), selectedProvider)
            updateUi()
        }

        btnProviderKaraDav.setOnClickListener {
            selectedProvider = SyncProvider.KARADAV
            SyncSettingsManager.setSelectedProvider(requireContext(), selectedProvider)
            updateUi()
        }

        btnConnect.setOnClickListener {
            val intent = Intent(requireContext(), YandexAuthActivity::class.java)
            authLauncher.launch(intent)
        }

        btnDisconnect.setOnClickListener {
            YandexDiskManager.clearToken(requireContext())
            CustomToast.show(requireContext(), "Вы успешно вышли из аккаунта Яндекс")
            updateUi()
        }

        btnKaraDavConfigure.setOnClickListener {
            showKaraDavConfigDialog()
        }

        btnKaraDavTest.setOnClickListener {
            testSavedKaraDavConnection()
        }

        btnKaraDavDisconnect.setOnClickListener {
            KaraDavManager.clearConfig(requireContext())
            CustomToast.show(requireContext(), "Подключение KaraDAV отключено")
            updateUi()
        }

        btnSelectFolder.setOnClickListener {
            when (selectedProvider) {
                SyncProvider.KARADAV -> showKaraDavFolderDialog()
                SyncProvider.YANDEX_DISK -> showYandexFolderSelectionDialog()
            }
        }

        btnSelectLocalFolder.setOnClickListener {
            selectLocalFolderLauncher.launch(null)
        }

        btnSyncNow.setOnClickListener {
            if (YandexSyncState.state.value.isRunning) {
                cancelForegroundSync()
            } else {
                startSyncWithPermissionsCheck(SyncWorkerCoordinator.syncWorkerModeFor(selectedProvider))
            }
        }

        btnSyncBoth.setOnClickListener {
            startSyncWithPermissionsCheck(SyncWorker.PROVIDER_ALL)
        }

        btnCancelSync.setOnClickListener {
            cancelForegroundSync()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext().applicationContext
        val workManager = WorkManager.getInstance(context)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SyncWorkerCoordinator.resetStaleSyncStateIfIdle(context, workManager)
                }
            } catch (e: Exception) {
                Log.e("SYNC_FRAGMENT_ERROR", "Error checking WorkManager state", e)
            }
            observeSyncState()
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            updateUi()
            val ctx = context?.applicationContext ?: return
            if (SyncSettingsManager.isSyncing(ctx) || YandexSyncState.state.value.isRunning) {
                return
            }
            progressPullJob?.cancel()
            progressPullJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                PositionHistoryManager.refreshPendingConflictsCount(ctx)
                if (SyncSettingsManager.isSyncing(ctx) || YandexSyncState.state.value.isRunning) {
                    return@launch
                }
                val isWorkerActive = try {
                    SyncWorkerCoordinator.isAnySyncWorkerActive(WorkManager.getInstance(ctx))
                } catch (_: Exception) {
                    false
                }
                if (isWorkerActive || SyncCancellationManager.isCancelled()) {
                    return@launch
                }
                val activeBackend = SyncBackendFactory.create(ctx, selectedProvider)
                if (activeBackend.isConfigured(ctx)) {
                    CloudProgressSyncHelper.downloadProgressFromBackend(ctx, activeBackend)
                    PositionHistoryManager.refreshPendingConflictsCount(ctx)
                }
            }
        } catch (e: Exception) {
            Log.e("SYNC_FRAGMENT_ERROR", "Error inside onResume updateUi", e)
        }
    }

    override fun onPause() {
        super.onPause()
        progressPullJob?.cancel()
        progressPullJob = null
    }

    private fun updateUi() {
        if (!isAdded) return
        val ctx = context ?: return

        val yandexAuthorized = YandexDiskManager.isAuthorized(ctx)
        val karaDavConfigured = KaraDavManager.isConfigured(ctx)

        SyncProgressAndStatusBinder.renderProviderTabs(
            ctx = ctx,
            selectedProvider = selectedProvider,
            yandexAuthorized = yandexAuthorized,
            karaDavConfigured = karaDavConfigured,
            btnProviderYandex = btnProviderYandex,
            btnProviderKaraDav = btnProviderKaraDav
        )

        cardConnection.visibility = View.GONE
        cardKaraDavConnection.visibility = View.GONE

        when (selectedProvider) {
            SyncProvider.YANDEX_DISK -> {
                cardConnection.visibility = View.VISIBLE
                updateYandexCardUi(ctx, yandexAuthorized)
            }
            SyncProvider.KARADAV -> {
                cardKaraDavConnection.visibility = View.VISIBLE
                SyncProgressAndStatusBinder.renderKaraDavCard(
                    ctx = ctx,
                    configured = karaDavConfigured,
                    karaDavStatusValue = karaDavStatusValue,
                    layoutKaraDavInfo = layoutKaraDavInfo,
                    txtKaraDavUrl = txtKaraDavUrl,
                    txtKaraDavAuth = txtKaraDavAuth,
                    btnKaraDavConfigure = btnKaraDavConfigure,
                    btnKaraDavTest = btnKaraDavTest,
                    btnKaraDavDisconnect = btnKaraDavDisconnect
                )
            }
        }

        val activeConfigured = when (selectedProvider) {
            SyncProvider.YANDEX_DISK -> yandexAuthorized
            SyncProvider.KARADAV -> karaDavConfigured
        }
        val isRunning = YandexSyncState.state.value.isRunning

        if (activeConfigured || isRunning) {
            cardSync.visibility = View.VISIBLE
            when (selectedProvider) {
                SyncProvider.KARADAV -> {
                    txtSyncParamsDesc.text = getString(R.string.sync_karadav_params_desc)
                    txtSyncFolder.text = getString(R.string.sync_folder_prefix, KaraDavManager.getSyncFolder(ctx))
                    if (!isRunning) {
                        btnSyncNow.text = getString(R.string.sync_btn_sync_karadav)
                    }
                }
                SyncProvider.YANDEX_DISK -> {
                    txtSyncParamsDesc.text = getString(R.string.sync_params_desc)
                    txtSyncFolder.text = getString(R.string.sync_folder_prefix, YandexDiskManager.getSyncFolder(ctx))
                    if (!isRunning) {
                        btnSyncNow.text = getString(R.string.sync_btn_sync_yandex)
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
            pendingConflictsCardHelper.updateCount(PositionHistoryManager.refreshPendingConflictsCount(ctx))
        } else {
            cardSync.visibility = View.GONE
            layoutSyncProgress.visibility = View.GONE
        }

        updateLocalFolderDisplay()
    }

    private fun updateYandexCardUi(ctx: Context, authorized: Boolean) {
        if (authorized) {
            statusValue.text = getString(R.string.sync_status_connected)
            statusValue.setTextColor(Color.parseColor("#E5C07B"))
            btnConnect.visibility = View.GONE
            btnDisconnect.visibility = View.VISIBLE
            layoutStorage.visibility = View.VISIBLE
            txtUsername.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            txtStorage.visibility = View.VISIBLE
            progressStorage.visibility = View.VISIBLE

            yandexInfoJob?.cancel()
            yandexInfoJob = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val info = YandexDiskManager.getDiskInfo(ctx)
                    if (!isAdded) return@launch
                    statusValue.text = getString(R.string.sync_status_connected)
                    statusValue.setTextColor(Color.parseColor("#E5C07B"))
                    txtUsername.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    txtStorage.visibility = View.VISIBLE
                    progressStorage.visibility = View.VISIBLE

                    val userName = info.user?.displayName ?: info.user?.login ?: getString(R.string.unknown_title)
                    txtUsername.text = getString(R.string.sync_user_prefix, userName)

                    val usedStr = Formatter.formatFileSize(ctx, info.usedSpace)
                    val totalStr = Formatter.formatFileSize(ctx, info.totalSpace)
                    txtStorage.text = getString(R.string.sync_storage_format, usedStr, totalStr)

                    val percent = if (info.totalSpace > 0) {
                        ((info.usedSpace.toDouble() / info.totalSpace) * 100).toInt()
                    } else {
                        0
                    }
                    progressStorage.progress = percent
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SYNC_FRAGMENT_ERROR", "Error loading disk info in updateUi", e)
                    if (!isAdded) return@launch
                    if (!YandexDiskManager.isAuthorized(ctx)) {
                        CustomToast.show(ctx, "Сессия Яндекс Диска истекла, войдите заново")
                        updateUi()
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
        } else {
            yandexInfoJob?.cancel()
            yandexInfoJob = null
            statusValue.text = getString(R.string.sync_status_not_authorized)
            statusValue.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            btnConnect.visibility = View.VISIBLE
            btnDisconnect.visibility = View.GONE
            layoutStorage.visibility = View.GONE
        }
    }

    private fun showKaraDavConfigDialog() {
        KaraDavConfigDialogHelper.showKaraDavConfigDialog(
            fragment = this,
            onActiveDialogChanged = { activeDialog = it },
            dismissActiveDialog = { activeDialog?.dismiss() },
            onConfigured = { updateUi() }
        )
    }

    private fun testSavedKaraDavConnection() {
        KaraDavConfigDialogHelper.testSavedKaraDavConnection(
            fragment = this,
            btnKaraDavTest = btnKaraDavTest,
            onOpenConfig = { showKaraDavConfigDialog() }
        )
    }

    private fun startSyncWithPermissionsCheck(providerMode: String) {
        pendingSyncMode = providerMode
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    requireContext(),
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                startForegroundSync(providerMode)
            } else {
                requestNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            startForegroundSync(providerMode)
        }
    }

    private fun startForegroundSync(providerMode: String) {
        SyncWorkerCoordinator.startForegroundSync(
            fragment = this,
            providerMode = providerMode,
            cancelProgressPull = {
                progressPullJob?.cancel()
                progressPullJob = null
            }
        )
    }

    private fun cancelForegroundSync() {
        SyncWorkerCoordinator.cancelForegroundSync(
            fragment = this,
            cancelProgressPull = {
                progressPullJob?.cancel()
                progressPullJob = null
            }
        )
    }

    private fun updateAutoSyncStatusUi(event: AutoSyncStatusEvent) {
        if (!isAdded || !::txtAutoSyncStatus.isInitialized || !::viewAutoSyncDot.isInitialized) return
        val ctx = context ?: return
        SyncProgressAndStatusBinder.renderAutoSyncStatus(
            ctx = ctx,
            event = event,
            viewAutoSyncDot = viewAutoSyncDot,
            txtAutoSyncStatus = txtAutoSyncStatus
        )
    }

    private fun showOutboxQueueDialog() {
        SyncConflictsAndOutboxDialogs.showOutboxQueueDialog(
            fragment = this,
            setActiveDialog = { activeDialog = it },
            dismissActiveDialog = { activeDialog?.dismiss() },
            onQueueChanged = { updateAutoSyncStatusUi(SyncSettingsManager.autoSyncStatusFlow.value) }
        )
    }

    private fun setControlsEnabled(enabled: Boolean) {
        btnSelectFolder.isEnabled = enabled
        btnSelectLocalFolder.isEnabled = enabled
        btnProviderYandex.isEnabled = enabled
        btnProviderKaraDav.isEnabled = enabled
        switchProgressAndNotesOnly.isEnabled = enabled
        switchAutoProgressPush.isEnabled = enabled
    }

    private fun observeSyncState() {
        viewLifecycleOwner.lifecycleScope.launch {
            SyncSettingsManager.autoSyncStatusFlow.collectLatest { event ->
                if (!isAdded) return@collectLatest
                updateAutoSyncStatusUi(event)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            SyncOutboxManager.pendingCountFlow.collectLatest {
                if (!isAdded) return@collectLatest
                updateAutoSyncStatusUi(SyncSettingsManager.autoSyncStatusFlow.value)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            PositionHistoryManager.pendingConflictsCountFlow.collectLatest { count ->
                if (!isAdded) return@collectLatest
                pendingConflictsCardHelper.updateCount(count)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            YandexSyncState.state.collectLatest { state ->
                if (!isAdded) return@collectLatest
                val ctx = context ?: return@collectLatest

                if (!state.duplicatesToResolve.isNullOrEmpty()) {
                    if (!duplicatesDialogShowing) {
                        duplicatesDialogShowing = true
                        showDuplicatesResolutionDialog(state.duplicatesToResolve)
                    }
                } else {
                    if (duplicatesDialogShowing) {
                        duplicatesDialog?.dismiss()
                        duplicatesDialogShowing = false
                    }
                }

                if (state.isRunning) {
                    cardSync.visibility = View.VISIBLE
                    layoutSyncProgress.visibility = View.VISIBLE
                    btnSyncNow.visibility = View.GONE
                    btnSyncNow.isEnabled = false
                    btnSyncBoth.visibility = View.GONE
                    setControlsEnabled(false)

                    SyncProgressAndStatusBinder.renderRunningProgress(
                        ctx = ctx,
                        state = state,
                        txtSyncStatus = txtSyncStatus,
                        progressSync = progressSync,
                        txtSyncProgressCount = txtSyncProgressCount,
                        layoutIndividualProgress = layoutIndividualProgress,
                        txtCurrentFileName = txtCurrentFileName,
                        progressIndividual = progressIndividual,
                        txtIndividualProgressCount = txtIndividualProgressCount,
                        txtRemainingTime = txtRemainingTime,
                        txtSyncStatsDetail = txtSyncStatsDetail,
                        btnCancelSync = btnCancelSync
                    )
                } else {
                    if (state.finished) {
                        if (state.success) {
                            showSyncCompleteDialog(ctx, state)
                        } else {
                            val errorMsg = state.error ?: "Неизвестная ошибка во время синхронизации."
                            if (errorMsg != "Синхронизация отменена") {
                                CustomToast.show(ctx, errorMsg)
                            }
                        }
                        YandexSyncState.reset()
                    }

                    btnSyncNow.visibility = View.VISIBLE
                    btnSyncNow.isEnabled = true
                    btnSyncNow.alpha = 1.0f
                    btnSyncNow.setOnClickListener {
                        startSyncWithPermissionsCheck(SyncWorkerCoordinator.syncWorkerModeFor(selectedProvider))
                    }
                    setControlsEnabled(true)
                    layoutSyncProgress.visibility = View.GONE
                    updateUi()
                }
            }
        }
    }

    private fun openPendingConflictsResolver() {
        SyncConflictsAndOutboxDialogs.openPendingConflictsResolver(
            fragment = this,
            onPendingCountChanged = { pendingConflictsCardHelper.updateCount(it) }
        )
    }

    private fun showDuplicatesResolutionDialog(groups: List<DuplicateGroup>) {
        SyncConflictsAndOutboxDialogs.showDuplicatesResolutionDialog(
            fragment = this,
            getDuplicatesDialog = { duplicatesDialog },
            setDuplicatesDialog = { duplicatesDialog = it },
            setDuplicatesDialogShowing = { duplicatesDialogShowing = it },
            groups = groups
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        progressPullJob?.cancel()
        progressPullJob = null
        yandexInfoJob?.cancel()
        yandexInfoJob = null
        duplicatesDialog?.dismiss()
        duplicatesDialog = null
        activeDialog?.dismiss()
        activeDialog = null
    }

    private fun showSyncCompleteDialog(ctx: Context, state: YandexSyncState) {
        SyncFolderAndResultDialogs.showSyncCompleteDialog(
            fragment = this,
            getActiveDialog = { activeDialog },
            setActiveDialog = { activeDialog = it },
            dismissActiveDialog = { activeDialog?.dismiss() },
            ctx = ctx,
            state = state
        )
    }

    private fun showYandexFolderSelectionDialog() {
        SyncFolderAndResultDialogs.showYandexFolderSelectionDialog(
            fragment = this,
            setActiveDialog = { activeDialog = it },
            dismissActiveDialog = { activeDialog?.dismiss() },
            onFolderSelected = { updateUi() }
        )
    }

    private fun showKaraDavFolderDialog() {
        SyncFolderAndResultDialogs.showKaraDavFolderDialog(
            fragment = this,
            setActiveDialog = { activeDialog = it },
            dismissActiveDialog = { activeDialog?.dismiss() },
            onFolderSelected = { updateUi() }
        )
    }

    private fun updateLocalFolderDisplay() {
        if (!isAdded) return
        val ctx = context ?: return
        SyncProgressAndStatusBinder.renderLocalFolderDisplay(ctx, txtLocalDownloadFolder)
    }
}
