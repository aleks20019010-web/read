package com.nightread.app.data

import android.content.Context
import com.nightread.app.data.CloudProfileErrorAndRetryHelper.BOOK_META_STEP_TIMEOUT_MS
import com.nightread.app.data.CloudProfileErrorAndRetryHelper.ensureProfileDirectorySafe
import com.nightread.app.data.CloudProfileErrorAndRetryHelper.runDirtyStep
import com.nightread.app.data.CloudProfileErrorAndRetryHelper.runProfileStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class ProfileSyncTimestamps(
    val profileUpdatedAt: Long = 0L,
    val libraryFlagsUpdatedAt: Long = 0L,
    val ttsDictionaryUpdatedAt: Long = 0L,
    val readingStatsUpdatedAt: Long = 0L,
    val bookMetadataUpdatedAt: Long = 0L
)

internal data class DirtyProfileSyncResult(
    val profileOk: Boolean = true,
    val flagsOk: Boolean = true,
    val bookMetaOk: Boolean = true,
    val ttsOk: Boolean = true,
    val statsOk: Boolean = true,
    val anySucceeded: Boolean = false
) {
    val allOk: Boolean
        get() = profileOk && flagsOk && bookMetaOk && ttsOk && statsOk
}

/**
 * Syncs cross-device reader profile settings, library flags (Favorite / Want-to-Read),
 * book metadata/covers/shelves, TTS pronunciation dictionary, and monotonic reading statistics
 * via Profile JSON files on both Yandex Disk and KaraDAV.
 */
object CloudProfileSyncHelper {

    internal fun isFatalAuthOrHostFailure(error: Throwable): Boolean =
        CloudProfileErrorAndRetryHelper.isFatalAuthOrHostFailure(error)

    internal fun isTransientTransferError(error: Throwable): Boolean =
        CloudProfileErrorAndRetryHelper.isTransientTransferError(error)

    internal fun isConnectivityOrAuthFailure(error: Throwable): Boolean =
        CloudProfileErrorAndRetryHelper.isConnectivityOrAuthFailure(error)

    suspend fun syncAllProfileData(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        knownManifest: SyncManifestPayload? = null,
        onProgress: ((step: Int, total: Int, label: String) -> Unit)? = null
    ): ProfileSyncTimestamps = withContext(Dispatchers.IO) {
        if (!backend.isConfigured(context) || !backend.hasNetworkConnection(context)) {
            return@withContext currentLocalTimestamps(context, knownManifest)
        }
        currentCoroutineContext().ensureActive()
        if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")

        val syncProfileAndTts = SyncSettingsManager.isSyncProfileAndTtsEnabled(context)
        val syncStats = SyncSettingsManager.isSyncReadingStatsEnabled(context)

        val totalSteps = 2 + (if (syncProfileAndTts) 2 else 0) + (if (syncStats) 1 else 0)
        var completedSteps = 0
        val initialLabel = if (syncProfileAndTts) "Настройки читалки" else "Избранное и списки книг"
        onProgress?.invoke(completedSteps, totalSteps, initialLabel)

        val folder = resolvedFolder ?: backend.resolveSyncFolder(context)
        val profileFolder = backend.normalizePath("$folder/Profile")
        var ensuredDir = false
        var backendUnreachable = false

        suspend fun ensureDirIfNeeded(): Boolean {
            if (backendUnreachable) return false
            if (!ensuredDir) {
                ensuredDir = ensureProfileDirectorySafe(context, backend, folder, profileFolder)
                if (!ensuredDir) {
                    backendUnreachable = true
                }
            }
            return ensuredDir
        }

        var outProfileTs = maxOf(
            runCatching { SettingsManager.getProfileModifiedAt(context) }.getOrDefault(0L),
            knownManifest?.profileUpdatedAt ?: 0L
        )
        var outFlagsTs = maxOf(
            runCatching { LibraryFlagsSyncStore.getLastUpdatedAt(context) }.getOrDefault(0L),
            knownManifest?.libraryFlagsUpdatedAt ?: 0L
        )
        var outBookMetaTs = maxOf(
            runCatching { BookMetadataSyncStore.getLastUpdatedAt(context) }.getOrDefault(0L),
            knownManifest?.bookMetadataUpdatedAt ?: 0L
        )
        var outTtsTs = maxOf(
            runCatching { TtsPronunciationManager.getLastUpdatedAt(context) }.getOrDefault(0L),
            knownManifest?.ttsDictionaryUpdatedAt ?: 0L
        )
        var outStatsTs = maxOf(
            runCatching { ReadingStatsManager.getLastUpdatedAt(context) }.getOrDefault(0L),
            knownManifest?.readingStatsUpdatedAt ?: 0L
        )

        if (syncProfileAndTts && !backendUnreachable) {
            onProgress?.invoke(completedSteps, totalSteps, "Настройки читалки")
            outProfileTs = runProfileStep(
                context = context,
                backend = backend,
                stepName = "syncReaderProfile",
                fallbackTs = outProfileTs,
                onAbortRemaining = { backendUnreachable = true }
            ) {
                CloudProfileBundleSyncHelper.syncReaderProfile(
                    context = context,
                    backend = backend,
                    profileFolder = profileFolder,
                    knownRemoteTs = knownManifest?.profileUpdatedAt ?: 0L,
                    onNetworkFailure = { backendUnreachable = true },
                    ensureDir = { ensureDirIfNeeded() }
                )
            }
            completedSteps++
            onProgress?.invoke(completedSteps, totalSteps, "Настройки читалки")
            currentCoroutineContext().ensureActive()
        } else if (syncProfileAndTts) {
            completedSteps++
        }

        if (!backendUnreachable) {
            onProgress?.invoke(completedSteps, totalSteps, "Избранное и списки книг")
            outFlagsTs = runProfileStep(
                context = context,
                backend = backend,
                stepName = "syncLibraryFlags",
                fallbackTs = outFlagsTs,
                onAbortRemaining = { backendUnreachable = true }
            ) {
                CloudProfileBundleSyncHelper.syncLibraryFlags(
                    context = context,
                    backend = backend,
                    profileFolder = profileFolder,
                    knownRemoteTs = knownManifest?.libraryFlagsUpdatedAt ?: 0L,
                    onNetworkFailure = { backendUnreachable = true },
                    ensureDir = { ensureDirIfNeeded() }
                )
            }
            completedSteps++
            onProgress?.invoke(completedSteps, totalSteps, "Избранное и списки книг")
            currentCoroutineContext().ensureActive()
        } else {
            completedSteps++
        }

        if (!backendUnreachable) {
            onProgress?.invoke(completedSteps, totalSteps, "Метаданные, полки и обложки")
            outBookMetaTs = runProfileStep(
                context = context,
                backend = backend,
                stepName = "syncBookMetadata",
                fallbackTs = outBookMetaTs,
                onAbortRemaining = { backendUnreachable = true },
                timeoutMs = BOOK_META_STEP_TIMEOUT_MS
            ) {
                CloudProfileBookMetadataSyncHelper.syncBookMetadata(
                    context = context,
                    backend = backend,
                    profileFolder = profileFolder,
                    knownRemoteTs = knownManifest?.bookMetadataUpdatedAt ?: 0L,
                    onNetworkFailure = { backendUnreachable = true },
                    ensureDir = { ensureDirIfNeeded() }
                )
            }
            completedSteps++
            onProgress?.invoke(completedSteps, totalSteps, "Метаданные, полки и обложки")
            currentCoroutineContext().ensureActive()
        } else {
            completedSteps++
        }

        if (syncProfileAndTts && !backendUnreachable) {
            onProgress?.invoke(completedSteps, totalSteps, "Словарь произношения TTS")
            outTtsTs = runProfileStep(
                context = context,
                backend = backend,
                stepName = "syncTtsDictionary",
                fallbackTs = outTtsTs,
                onAbortRemaining = { backendUnreachable = true }
            ) {
                CloudProfileBundleSyncHelper.syncTtsDictionary(
                    context = context,
                    backend = backend,
                    profileFolder = profileFolder,
                    knownRemoteTs = knownManifest?.ttsDictionaryUpdatedAt ?: 0L,
                    onNetworkFailure = { backendUnreachable = true },
                    ensureDir = { ensureDirIfNeeded() }
                )
            }
            completedSteps++
            onProgress?.invoke(completedSteps, totalSteps, "Словарь произношения TTS")
            currentCoroutineContext().ensureActive()
        } else if (syncProfileAndTts) {
            completedSteps++
        }

        if (syncStats && !backendUnreachable) {
            onProgress?.invoke(completedSteps, totalSteps, "Статистика чтения")
            outStatsTs = runProfileStep(
                context = context,
                backend = backend,
                stepName = "syncReadingStats",
                fallbackTs = outStatsTs,
                onAbortRemaining = { backendUnreachable = true }
            ) {
                CloudProfileBundleSyncHelper.syncReadingStats(
                    context = context,
                    backend = backend,
                    profileFolder = profileFolder,
                    knownRemoteTs = knownManifest?.readingStatsUpdatedAt ?: 0L,
                    onNetworkFailure = { backendUnreachable = true },
                    ensureDir = { ensureDirIfNeeded() }
                )
            }
            completedSteps++
            onProgress?.invoke(completedSteps, totalSteps, "Статистика чтения")
        } else if (syncStats) {
            completedSteps++
            onProgress?.invoke(completedSteps, totalSteps, "Профиль: пропуск (нет ответа)")
        }

        ProfileSyncTimestamps(
            profileUpdatedAt = outProfileTs,
            libraryFlagsUpdatedAt = outFlagsTs,
            ttsDictionaryUpdatedAt = outTtsTs,
            readingStatsUpdatedAt = outStatsTs,
            bookMetadataUpdatedAt = outBookMetaTs
        )
    }

    suspend fun syncDirtyProfileItems(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        forceProfile: Boolean = false,
        forceFlags: Boolean = false,
        forceTts: Boolean = false,
        forceStats: Boolean = false,
        forceBookMetadata: Boolean = false,
        clearDirtyFlags: Boolean = true
    ): Boolean = syncDirtyProfileItemsDetailed(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        forceProfile = forceProfile,
        forceFlags = forceFlags,
        forceTts = forceTts,
        forceStats = forceStats,
        forceBookMetadata = forceBookMetadata,
        clearDirtyFlags = clearDirtyFlags
    ).allOk

    internal suspend fun syncDirtyProfileItemsDetailed(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        forceProfile: Boolean = false,
        forceFlags: Boolean = false,
        forceTts: Boolean = false,
        forceStats: Boolean = false,
        forceBookMetadata: Boolean = false,
        clearDirtyFlags: Boolean = true
    ): DirtyProfileSyncResult = withContext(Dispatchers.IO) {
        val syncProfileAndTts = SyncSettingsManager.isSyncProfileAndTtsEnabled(context)
        val syncStats = SyncSettingsManager.isSyncReadingStatsEnabled(context)
        val now = System.currentTimeMillis()

        if (!syncProfileAndTts) {
            if (SyncOutboxManager.isProfileDirty(context)) SyncOutboxManager.markProfileSynced(context, now)
            if (SyncOutboxManager.isTtsDictionaryDirty(context)) SyncOutboxManager.markTtsDictionarySynced(context, now)
        }
        if (!syncStats && SyncOutboxManager.isReadingStatsDirty(context)) {
            SyncOutboxManager.markReadingStatsSynced(context, now)
        }

        val needProfile = syncProfileAndTts && (forceProfile || SyncOutboxManager.isProfileDirty(context))
        val needFlags = forceFlags || SyncOutboxManager.isLibraryFlagsDirty(context)
        val needBookMetadata = forceBookMetadata || SyncOutboxManager.isBookMetadataDirty(context)
        val needTts = syncProfileAndTts && (forceTts || SyncOutboxManager.isTtsDictionaryDirty(context))
        val needStats = syncStats && (forceStats || SyncOutboxManager.isReadingStatsDirty(context))

        if (!needProfile && !needFlags && !needBookMetadata && !needTts && !needStats) {
            return@withContext DirtyProfileSyncResult()
        }

        if (!backend.isConfigured(context) || !backend.hasNetworkConnection(context)) {
            return@withContext DirtyProfileSyncResult(
                profileOk = !needProfile,
                flagsOk = !needFlags,
                bookMetaOk = !needBookMetadata,
                ttsOk = !needTts,
                statsOk = !needStats,
                anySucceeded = false
            )
        }

        val folder = resolvedFolder ?: backend.resolveSyncFolder(context)
        val profileFolder = backend.normalizePath("$folder/Profile")
        var ensuredDir = false

        suspend fun ensureDirIfNeeded() {
            if (!ensuredDir) {
                ensuredDir = ensureProfileDirectorySafe(context, backend, folder, profileFolder)
            }
        }

        var profileOk = true
        var flagsOk = true
        var bookMetaOk = true
        var ttsOk = true
        var statsOk = true
        var anySucceeded = false

        if (needProfile) {
            profileOk = runDirtyStep(context, backend, "syncReaderProfile") {
                CloudProfileBundleSyncHelper.syncReaderProfile(
                    context, backend, profileFolder, 0L,
                    forceUpload = needProfile,
                    clearDirtyFlags = clearDirtyFlags
                ) { ensureDirIfNeeded() }
            }
            if (profileOk) anySucceeded = true
        }
        if (needFlags) {
            flagsOk = runDirtyStep(context, backend, "syncLibraryFlags") {
                CloudProfileBundleSyncHelper.syncLibraryFlags(
                    context, backend, profileFolder, 0L,
                    forceUpload = needFlags,
                    clearDirtyFlags = clearDirtyFlags
                ) { ensureDirIfNeeded() }
            }
            if (flagsOk) anySucceeded = true
        }
        if (needBookMetadata) {
            bookMetaOk = runDirtyStep(context, backend, "syncBookMetadata", timeoutMs = BOOK_META_STEP_TIMEOUT_MS) {
                CloudProfileBookMetadataSyncHelper.syncBookMetadata(
                    context, backend, profileFolder, 0L,
                    forceUpload = needBookMetadata,
                    clearDirtyFlags = clearDirtyFlags
                ) { ensureDirIfNeeded() }
            }
            if (bookMetaOk) anySucceeded = true
        }
        if (needTts) {
            ttsOk = runDirtyStep(context, backend, "syncTtsDictionary") {
                CloudProfileBundleSyncHelper.syncTtsDictionary(
                    context, backend, profileFolder, 0L,
                    forceUpload = needTts,
                    clearDirtyFlags = clearDirtyFlags
                ) { ensureDirIfNeeded() }
            }
            if (ttsOk) anySucceeded = true
        }
        if (needStats) {
            statsOk = runDirtyStep(context, backend, "syncReadingStats") {
                CloudProfileBundleSyncHelper.syncReadingStats(
                    context, backend, profileFolder, 0L,
                    forceUpload = needStats,
                    clearDirtyFlags = clearDirtyFlags
                ) { ensureDirIfNeeded() }
            }
            if (statsOk) anySucceeded = true
        }
        DirtyProfileSyncResult(
            profileOk = profileOk,
            flagsOk = flagsOk,
            bookMetaOk = bookMetaOk,
            ttsOk = ttsOk,
            statsOk = statsOk,
            anySucceeded = anySucceeded
        )
    }

    private fun currentLocalTimestamps(
        context: Context,
        knownManifest: SyncManifestPayload?
    ): ProfileSyncTimestamps {
        return ProfileSyncTimestamps(
            profileUpdatedAt = maxOf(runCatching { SettingsManager.getProfileModifiedAt(context) }.getOrDefault(0L), knownManifest?.profileUpdatedAt ?: 0L),
            libraryFlagsUpdatedAt = maxOf(runCatching { LibraryFlagsSyncStore.getLastUpdatedAt(context) }.getOrDefault(0L), knownManifest?.libraryFlagsUpdatedAt ?: 0L),
            ttsDictionaryUpdatedAt = maxOf(runCatching { TtsPronunciationManager.getLastUpdatedAt(context) }.getOrDefault(0L), knownManifest?.ttsDictionaryUpdatedAt ?: 0L),
            readingStatsUpdatedAt = maxOf(runCatching { ReadingStatsManager.getLastUpdatedAt(context) }.getOrDefault(0L), knownManifest?.readingStatsUpdatedAt ?: 0L),
            bookMetadataUpdatedAt = maxOf(runCatching { BookMetadataSyncStore.getLastUpdatedAt(context) }.getOrDefault(0L), knownManifest?.bookMetadataUpdatedAt ?: 0L)
        )
    }
}
