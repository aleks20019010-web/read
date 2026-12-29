package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class SyncRunStats(
    val uploadedCount: Int = 0,
    val downloadedCount: Int = 0
)

/**
 * Оркестратор двусторонней синхронизации с облачным/удалённым провайдером (Яндекс Диск или KaraDAV).
 * Отвечает за координацию шагов: прогресс чтения, список файлов, сопоставление SHA-1, скачивание и загрузку книг.
 */
class SyncOrchestrator(
    private val context: Context,
    private val cloudService: CloudFileService,
    private val sha1Extractor: Sha1Extractor,
    private val cacheManager: SyncCacheManager,
    private val progressTracker: SyncProgressTracker,
    private val backend: SyncBackend = YandexSyncBackend(context)
) {
    private val TAG = "SYNC_ORCHESTRATOR"

    var isCancelled: Boolean
        get() = SyncCancellationManager.isCancelled()
        set(value) { SyncCancellationManager.setCancelled(value) }

    private suspend fun checkCancellation() {
        currentCoroutineContext().ensureActive()
        if (SyncCancellationManager.isCancelled()) {
            throw CancellationException("Синхронизация отменена")
        }
    }

    suspend fun sync() {
        SyncCancellationManager.reset()
        syncInternal(finalizeUiState = true, priorUploaded = 0, priorDownloaded = 0)
    }

    suspend fun syncInternal(
        finalizeUiState: Boolean = true,
        priorUploaded: Int = 0,
        priorDownloaded: Int = 0,
        progressAndNotesOnlyOverride: Boolean? = null
    ): SyncRunStats {
        val providerLabel = backend.displayName
        val progressAdapter = YandexDiskManager.moshi.adapter(BookProgressPayload::class.java)
        val manifestAdapter = YandexDiskManager.moshi.adapter(SyncManifestPayload::class.java)

        try {
            checkCancellation()
            progressTracker.startStage("Подготовка", 0, "Подключение к $providerLabel...")

            if (!backend.hasNetworkConnection(context)) {
                SyncErrorHandler.logError("SyncOrchestrator Network", Exception("No network connection for $providerLabel"), false)
                val errMsg = if (backend.provider == SyncProvider.KARADAV) {
                    "Нет подключения к домашней сети (Wi-Fi / LAN)"
                } else {
                    "Отсутствует подключение к интернету"
                }
                throw Exception(errMsg)
            }

            if (!backend.isConfigured(context)) {
                SyncErrorHandler.logError("SyncOrchestrator Config", Exception("$providerLabel is not configured"), false)
                val errMsg = when (backend.provider) {
                    SyncProvider.KARADAV -> "KaraDAV не настроен: укажите адрес сервера"
                    SyncProvider.YANDEX_DISK -> "Ошибка авторизации Яндекс Диска: отсутствует токен"
                }
                throw Exception(errMsg)
            }

            val syncFolder = try {
                backend.resolveSyncFolder(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SyncErrorHandler.logError("SyncOrchestrator", e, false)
                throw Exception("Не удалось получить путь папки синхронизации ($providerLabel): ${e.localizedMessage}", e)
            }

            Log.d(TAG, "Starting sync for $providerLabel in folder: $syncFolder")

            val progressFolder = backend.normalizePath("$syncFolder/Progress")
            val cloudProgressMap = ConcurrentHashMap<String, BookProgressPayload>()

            checkCancellation()
            progressTracker.startStage("Подготовка", 0, "Проверка папок ($providerLabel)...")
            // Ensure sync and progress directories exist on the remote server
            if (!backend.ensureDirectory(context, syncFolder)) {
                throw IOException("Не удалось проверить или создать папку синхронизации ($providerLabel)")
            }
            checkCancellation()
            if (!backend.ensureDirectory(context, progressFolder)) {
                throw IOException("Не удалось проверить или создать папку прогресса ($providerLabel)")
            }
            checkCancellation()
            val db = AppDatabase.getDatabase(context)
            val bookDao = db.bookDao()
            val progressAndNotesOnly = progressAndNotesOnlyOverride ?: SyncSettingsManager.isSyncProgressAndNotesOnly(context)

            PreSyncLibraryScannerHelper.ensureLocalLibraryScanned(
                context = context,
                bookDao = bookDao,
                progressAndNotesOnly = progressAndNotesOnly,
                onStatus = { statusText ->
                    progressTracker.startStage("Поиск локальных книг", 0, "$statusText ($providerLabel)")
                }
            )
            checkCancellation()

            progressTracker.startStage("Синхронизация прогресса", 0, "Чтение прогресса ($providerLabel)...")
            val manifestPath = backend.normalizePath("$syncFolder/sync_index.json")
            val cloudManifest = try {
                val manifestStr = backend.downloadText(context, manifestPath)
                if (!manifestStr.isNullOrBlank()) manifestAdapter.fromJson(manifestStr) else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            checkCancellation()
            val allLocalBooks = try {
                bookDao.getAllBooksSync().toMutableList()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutableListOf()
            }
            val deletedSha1s = try {
                db.deletedBookDao().getAllDeletedSha1s().toHashSet()
            } catch (_: Exception) {
                emptySet()
            }
            val deletedFileNames = try {
                db.deletedBookDao().getAllDeletedPaths()
                    .mapNotNull { p -> File(p).name.lowercase(Locale.ROOT).takeIf { it.isNotBlank() } }
                    .toHashSet()
            } catch (_: Exception) {
                emptySet()
            }
            val localBooksBySyncKey = HashMap<String, BookEntity>(allLocalBooks.size)
            val localBooksBySha1 = HashMap<String, BookEntity>(allLocalBooks.size)
            val localIndexBySha1 = HashMap<String, Int>(allLocalBooks.size)
            for ((idx, b) in allLocalBooks.withIndex()) {
                val fn = b.filePath?.let { File(it).name } ?: "${b.title}.fb2"
                val syncKey = SyncKeyHelper.getSyncKey(fn, b.sha1)
                if (syncKey.isNotEmpty()) {
                    localBooksBySyncKey[syncKey] = b
                }
                if (b.sha1.isNotEmpty()) {
                    localBooksBySha1[b.sha1] = b
                    localIndexBySha1[b.sha1] = idx
                }
            }
            val localDedupIndex = BookDeduplicationIndex(allLocalBooks)
            val readerPrefs = context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
            val safeProgressManager = SafeProgressManager.getInstance(context)
            val syncDeviceId = SyncSettingsManager.getDeviceId(context)

            val progressSyncResult = SyncProgressStageHelper.syncIncomingProgress(
                context = context,
                backend = backend,
                providerLabel = providerLabel,
                progressFolder = progressFolder,
                cloudManifest = cloudManifest,
                progressAdapter = progressAdapter,
                progressTracker = progressTracker,
                bookDao = bookDao,
                allLocalBooks = allLocalBooks,
                localBooksBySyncKey = localBooksBySyncKey,
                localBooksBySha1 = localBooksBySha1,
                localIndexBySha1 = localIndexBySha1,
                localDedupIndex = localDedupIndex,
                deletedSha1s = deletedSha1s,
                cloudProgressMap = cloudProgressMap,
                readerPrefs = readerPrefs,
                safeProgressManager = safeProgressManager,
                syncDeviceId = syncDeviceId,
                checkCancellation = ::checkCancellation
            )

            checkCancellation()
            var updatedMetaRevisions: Map<String, Long> = cloudManifest?.metaRevisions.orEmpty()
            progressTracker.startStage("Синхронизация заметок и закладок", 0, "Синхронизация заметок и закладок ($providerLabel)...")
            CloudProgressSyncHelper.syncBookMetaWithBackend(
                context = context,
                backend = backend,
                resolvedFolder = syncFolder,
                knownMetaRevisions = cloudManifest?.metaRevisions.orEmpty(),
                onMetaRevisionsUpdated = { updatedMetaRevisions = it },
                onProgress = { done, total, label ->
                    synchronized(progressTracker) {
                        progressTracker.updateProgress(done, total, "$label ($providerLabel): $done из $total")
                    }
                }
            )

            checkCancellation()
            val profileStepTotal = 2 +
                (if (SyncSettingsManager.isSyncProfileAndTtsEnabled(context)) 2 else 0) +
                (if (SyncSettingsManager.isSyncReadingStatsEnabled(context)) 1 else 0)
            progressTracker.startStage("Синхронизация профиля", profileStepTotal, "Синхронизация профиля и статистики ($providerLabel)...")
            val profileSyncStartedAt = System.currentTimeMillis()
            val profileSyncTimestamps = try {
                CloudProfileSyncHelper.syncAllProfileData(
                    context = context,
                    backend = backend,
                    resolvedFolder = syncFolder,
                    knownManifest = cloudManifest,
                    onProgress = { step, total, label ->
                        progressTracker.updateProgress(step, total, "$label ($providerLabel)...")
                    }
                )
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                Log.w(TAG, "[$providerLabel] Profile sync cancelled unexpectedly: ${e.message}")
                fallbackProfileTimestamps(cloudManifest)
            } catch (t: Throwable) {
                Log.w(TAG, "[$providerLabel] Profile sync failed; continuing main sync: ${t.javaClass.simpleName}: ${t.message}", t)
                fallbackProfileTimestamps(cloudManifest)
            }
            Log.d(TAG, "[$providerLabel] Profile sync stage finished in ${System.currentTimeMillis() - profileSyncStartedAt}ms")

            val uploadedCount = AtomicInteger(0)
            val downloadedCount = AtomicInteger(0)

            if (!progressAndNotesOnly) {
                val transferPlan = SyncCloudAnalysisHelper.analyzeAndPlanTransfers(
                    context = context,
                    backend = backend,
                    providerLabel = providerLabel,
                    syncFolder = syncFolder,
                    sha1Extractor = sha1Extractor,
                    cacheManager = cacheManager,
                    progressTracker = progressTracker,
                    allLocalBooks = allLocalBooks,
                    localBooksBySha1 = localBooksBySha1,
                    deletedSha1s = deletedSha1s,
                    deletedFileNames = deletedFileNames,
                    checkCancellation = ::checkCancellation
                )

                SyncFileTransferHelper.executeTransfers(
                    context = context,
                    backend = backend,
                    providerLabel = providerLabel,
                    syncFolder = syncFolder,
                    progressFolder = progressFolder,
                    plan = transferPlan,
                    bookDao = bookDao,
                    cacheManager = cacheManager,
                    progressTracker = progressTracker,
                    localBooksBySha1 = localBooksBySha1,
                    deletedSha1s = deletedSha1s,
                    cloudProgressMap = cloudProgressMap,
                    readerPrefs = readerPrefs,
                    safeProgressManager = safeProgressManager,
                    priorUploaded = priorUploaded,
                    priorDownloaded = priorDownloaded,
                    uploadedCount = uploadedCount,
                    downloadedCount = downloadedCount,
                    checkCancellation = ::checkCancellation
                )
            } else {
                Log.d(TAG, "[$providerLabel] Progress-and-notes-only mode active: skipping full book file transfers")
            }

            SyncProgressStageHelper.uploadChangedProgressAndManifest(
                context = context,
                backend = backend,
                providerLabel = providerLabel,
                progressFolder = progressFolder,
                manifestPath = manifestPath,
                bookDao = bookDao,
                cloudProgressMap = cloudProgressMap,
                failedProgressKeys = progressSyncResult.failedProgressKeys,
                protectedLocalSha1s = progressSyncResult.protectedLocalSha1s,
                deletedSha1s = deletedSha1s,
                syncDeviceId = syncDeviceId,
                progressAdapter = progressAdapter,
                manifestAdapter = manifestAdapter,
                updatedMetaRevisions = updatedMetaRevisions,
                profileSyncTimestamps = profileSyncTimestamps,
                progressTracker = progressTracker,
                checkCancellation = ::checkCancellation
            )

            backend.saveSyncTimestamp(context)

            val totalUploaded = priorUploaded + uploadedCount.get()
            val totalDownloaded = priorDownloaded + downloadedCount.get()

            if (finalizeUiState) {
                val finishMsg = if (progressAndNotesOnly) {
                    "Прогресс чтения и заметки ($providerLabel) синхронизированы!"
                } else {
                    "Синхронизация завершена! Загружено: $totalUploaded, скачано: $totalDownloaded"
                }
                progressTracker.finishStage("Завершено", finishMsg)
                progressTracker.showFinalNotification("Синхронизация завершена", finishMsg, true)

                YandexSyncState.update {
                    it.copy(
                        isRunning = false,
                        stage = YandexSyncState.Stage.COMPLETED,
                        statusText = finishMsg,
                        finished = true,
                        success = true,
                        downloadedCount = totalDownloaded,
                        uploadedCount = totalUploaded,
                        providerTitle = providerLabel
                    )
                }
            }

            return SyncRunStats(uploadedCount = totalUploaded, downloadedCount = totalDownloaded)
        } catch (e: CancellationException) {
            Log.d(TAG, "[$providerLabel] Sync orchestrator cancelled")
            if (finalizeUiState) {
                progressTracker.finishStage("Отмена", "Синхронизация отменена пользователем")
                progressTracker.showFinalNotification("Синхронизация отменена", "Операция была отменена пользователем.", false)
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
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "[$providerLabel] Sync orchestrator fatal failure", t)
            if (finalizeUiState) {
                val errorMsg = SyncErrorHandler.getUserFriendlyMessage(t)
                progressTracker.finishStage("Ошибка", errorMsg)
                progressTracker.showFinalNotification("Синхронизация прервана", errorMsg, false)

                YandexSyncState.update {
                    it.copy(
                        isRunning = false,
                        stage = YandexSyncState.Stage.ERROR,
                        statusText = errorMsg,
                        finished = true,
                        success = false,
                        error = errorMsg
                    )
                }
            }
            throw t
        }
    }

    private fun fallbackProfileTimestamps(cloudManifest: SyncManifestPayload?) = ProfileSyncTimestamps(
        profileUpdatedAt = cloudManifest?.profileUpdatedAt ?: 0L,
        libraryFlagsUpdatedAt = cloudManifest?.libraryFlagsUpdatedAt ?: 0L,
        ttsDictionaryUpdatedAt = cloudManifest?.ttsDictionaryUpdatedAt ?: 0L,
        readingStatsUpdatedAt = cloudManifest?.readingStatsUpdatedAt ?: 0L,
        bookMetadataUpdatedAt = cloudManifest?.bookMetadataUpdatedAt ?: 0L
    )
}
