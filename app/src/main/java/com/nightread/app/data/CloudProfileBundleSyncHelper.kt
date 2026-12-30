package com.nightread.app.data

import android.content.Context
import android.util.Log
import com.nightread.app.data.CloudProfileErrorAndRetryHelper.TransientProfileUploadException

internal object CloudProfileBundleSyncHelper {
    private const val TAG = "CloudProfileSyncHelper"

    suspend fun syncReaderProfile(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        knownRemoteTs: Long,
        forceUpload: Boolean = false,
        clearDirtyFlags: Boolean = true,
        onNetworkFailure: (() -> Unit)? = null,
        ensureDir: suspend () -> Unit
    ): Long {
        val syncStartedAt = System.currentTimeMillis()
        val localTs = SettingsManager.getProfileModifiedAt(context)
        val isDirty = forceUpload || SyncOutboxManager.isProfileDirty(context)

        // Always fetch reader_settings.json (small JSON): ProgressSyncWorker uploads it
        // without refreshing sync_index.json, so knownRemoteTs can be stale.
        val adapter = YandexDiskManager.moshi.adapter(ProfileSettingsSyncPayload::class.java)
        val remotePath = backend.normalizePath("$profileFolder/reader_settings.json")
        return when (val res = backend.downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> {
                val remote = runCatching { adapter.fromJson(res.text) }.getOrNull()
                if (remote == null) {
                    if (localTs > 0L || isDirty) {
                        ensureDir()
                        val payload = SettingsManager.exportProfileSyncPayload(context)
                        if (backend.uploadJson(context, remotePath, adapter.toJson(payload))) {
                            if (clearDirtyFlags) SyncOutboxManager.markProfileSynced(context, syncStartedAt)
                            return payload.updatedAt
                        }
                        throw TransientProfileUploadException("Failed uploading reader_settings.json to ${backend.displayName}")
                    }
                    return localTs
                }
                when {
                    remote.updatedAt > localTs -> {
                        SettingsManager.applyRemoteProfileSyncPayload(context, remote)
                        if (clearDirtyFlags) SyncOutboxManager.markProfileSynced(context, syncStartedAt)
                        remote.updatedAt
                    }
                    localTs > remote.updatedAt || isDirty -> {
                        ensureDir()
                        val payload = SettingsManager.exportProfileSyncPayload(context)
                        if (backend.uploadJson(context, remotePath, adapter.toJson(payload))) {
                            if (clearDirtyFlags) SyncOutboxManager.markProfileSynced(context, syncStartedAt)
                            payload.updatedAt
                        } else {
                            throw TransientProfileUploadException("Failed uploading reader_settings.json to ${backend.displayName}")
                        }
                    }
                    else -> {
                        if (clearDirtyFlags) SyncOutboxManager.markProfileSynced(context, syncStartedAt)
                        remote.updatedAt
                    }
                }
            }
            is CloudTextResult.NotFound -> {
                ensureDir()
                val payload = SettingsManager.exportProfileSyncPayload(context)
                if (backend.uploadJson(context, remotePath, adapter.toJson(payload))) {
                    if (clearDirtyFlags) SyncOutboxManager.markProfileSynced(context, syncStartedAt)
                    payload.updatedAt
                } else {
                    throw TransientProfileUploadException("Failed creating reader_settings.json on ${backend.displayName}")
                }
            }
            is CloudTextResult.Error -> {
                Log.w(TAG, "[${backend.displayName}] Profile download failed: ${res.error.message}")
                if (CloudProfileErrorAndRetryHelper.isFatalAuthOrHostFailure(res.error)) onNetworkFailure?.invoke()
                throw res.error
            }
        }
    }

    suspend fun syncLibraryFlags(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        knownRemoteTs: Long,
        forceUpload: Boolean = false,
        clearDirtyFlags: Boolean = true,
        onNetworkFailure: (() -> Unit)? = null,
        ensureDir: suspend () -> Unit
    ): Long {
        val syncStartedAt = System.currentTimeMillis()
        val localTs = LibraryFlagsSyncStore.getLastUpdatedAt(context)
        val isDirty = forceUpload || SyncOutboxManager.isLibraryFlagsDirty(context)

        // Always fetch library_flags.json (small JSON file): ProgressSyncWorker uploads it
        // without refreshing sync_index.json, so knownRemoteTs can be stale and hide remote updates.
        val bookDao = AppDatabase.getDatabase(context).bookDao()
        val adapter = YandexDiskManager.moshi.adapter(SyncLibraryFlagsBundlePayload::class.java)
        val remotePath = backend.normalizePath("$profileFolder/library_flags.json")

        return when (val res = backend.downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> {
                val remote = runCatching { adapter.fromJson(res.text) }.getOrNull()
                if (remote == null) {
                    val books = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
                    val bundle = LibraryFlagsSyncStore.exportSyncBundle(context, books)
                    if (bundle.items.isNotEmpty() || isDirty) {
                        ensureDir()
                        if (backend.uploadJson(context, remotePath, adapter.toJson(bundle))) {
                            if (clearDirtyFlags) SyncOutboxManager.markLibraryFlagsSynced(context, syncStartedAt)
                            return bundle.lastUpdated
                        }
                        throw TransientProfileUploadException("Failed uploading library_flags.json to ${backend.displayName}")
                    }
                    return localTs
                }
                val (_, remoteNeedsUpload) = LibraryFlagsSyncStore.mergeRemoteBundle(context, remote, bookDao)
                if (remoteNeedsUpload || isDirty) {
                    ensureDir()
                    val books = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
                    val bundle = LibraryFlagsSyncStore.exportSyncBundle(context, books)
                    if (backend.uploadJson(context, remotePath, adapter.toJson(bundle))) {
                        if (clearDirtyFlags) SyncOutboxManager.markLibraryFlagsSynced(context, syncStartedAt)
                        maxOf(LibraryFlagsSyncStore.getLastUpdatedAt(context), bundle.lastUpdated, remote.lastUpdated)
                    } else {
                        throw TransientProfileUploadException("Failed uploading library_flags.json to ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markLibraryFlagsSynced(context, syncStartedAt)
                    maxOf(LibraryFlagsSyncStore.getLastUpdatedAt(context), remote.lastUpdated)
                }
            }
            is CloudTextResult.NotFound -> {
                val books = runCatching { bookDao.getAllBooksSync() }.getOrDefault(emptyList())
                val bundle = LibraryFlagsSyncStore.exportSyncBundle(context, books)
                if (bundle.items.isNotEmpty() || isDirty) {
                    ensureDir()
                    if (backend.uploadJson(context, remotePath, adapter.toJson(bundle))) {
                        if (clearDirtyFlags) SyncOutboxManager.markLibraryFlagsSynced(context, syncStartedAt)
                        bundle.lastUpdated
                    } else {
                        throw TransientProfileUploadException("Failed creating library_flags.json on ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markLibraryFlagsSynced(context, syncStartedAt)
                    localTs
                }
            }
            is CloudTextResult.Error -> {
                Log.w(TAG, "[${backend.displayName}] Library flags download failed: ${res.error.message}")
                if (CloudProfileErrorAndRetryHelper.isFatalAuthOrHostFailure(res.error)) onNetworkFailure?.invoke()
                throw res.error
            }
        }
    }

    suspend fun syncTtsDictionary(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        knownRemoteTs: Long,
        forceUpload: Boolean = false,
        clearDirtyFlags: Boolean = true,
        onNetworkFailure: (() -> Unit)? = null,
        ensureDir: suspend () -> Unit
    ): Long {
        val syncStartedAt = System.currentTimeMillis()
        val localTs = TtsPronunciationManager.getLastUpdatedAt(context)
        val isDirty = forceUpload || SyncOutboxManager.isTtsDictionaryDirty(context)

        // Always fetch tts_dictionary.json (small JSON): ProgressSyncWorker uploads it
        // without refreshing sync_index.json, so knownRemoteTs can be stale.
        val adapter = YandexDiskManager.moshi.adapter(SyncTtsDictionaryBundlePayload::class.java)
        val remotePath = backend.normalizePath("$profileFolder/tts_dictionary.json")

        return when (val res = backend.downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> {
                val remote = runCatching { adapter.fromJson(res.text) }.getOrNull()
                if (remote == null) {
                    val bundle = TtsPronunciationManager.exportSyncBundle(context)
                    if (bundle.rules.isNotEmpty() || isDirty) {
                        ensureDir()
                        if (backend.uploadJson(context, remotePath, adapter.toJson(bundle))) {
                            if (clearDirtyFlags) SyncOutboxManager.markTtsDictionarySynced(context, syncStartedAt)
                            return bundle.lastUpdated
                        }
                        throw TransientProfileUploadException("Failed uploading tts_dictionary.json to ${backend.displayName}")
                    }
                    return localTs
                }
                val (_, remoteNeedsUpload) = TtsPronunciationManager.mergeRemoteBundle(context, remote)
                if (remoteNeedsUpload || isDirty) {
                    ensureDir()
                    val bundle = TtsPronunciationManager.exportSyncBundle(context)
                    if (backend.uploadJson(context, remotePath, adapter.toJson(bundle))) {
                        if (clearDirtyFlags) SyncOutboxManager.markTtsDictionarySynced(context, syncStartedAt)
                        maxOf(TtsPronunciationManager.getLastUpdatedAt(context), bundle.lastUpdated, remote.lastUpdated)
                    } else {
                        throw TransientProfileUploadException("Failed uploading tts_dictionary.json to ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markTtsDictionarySynced(context, syncStartedAt)
                    maxOf(TtsPronunciationManager.getLastUpdatedAt(context), remote.lastUpdated)
                }
            }
            is CloudTextResult.NotFound -> {
                val bundle = TtsPronunciationManager.exportSyncBundle(context)
                if (bundle.rules.isNotEmpty() || isDirty) {
                    ensureDir()
                    if (backend.uploadJson(context, remotePath, adapter.toJson(bundle))) {
                        if (clearDirtyFlags) SyncOutboxManager.markTtsDictionarySynced(context, syncStartedAt)
                        bundle.lastUpdated
                    } else {
                        throw TransientProfileUploadException("Failed creating tts_dictionary.json on ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markTtsDictionarySynced(context, syncStartedAt)
                    localTs
                }
            }
            is CloudTextResult.Error -> {
                Log.w(TAG, "[${backend.displayName}] TTS dictionary download failed: ${res.error.message}")
                if (CloudProfileErrorAndRetryHelper.isFatalAuthOrHostFailure(res.error)) onNetworkFailure?.invoke()
                throw res.error
            }
        }
    }

    suspend fun syncReadingStats(
        context: Context,
        backend: SyncBackend,
        profileFolder: String,
        knownRemoteTs: Long,
        forceUpload: Boolean = false,
        clearDirtyFlags: Boolean = true,
        onNetworkFailure: (() -> Unit)? = null,
        ensureDir: suspend () -> Unit
    ): Long {
        val syncStartedAt = System.currentTimeMillis()
        val localTs = ReadingStatsManager.getLastUpdatedAt(context)
        val isDirty = forceUpload || SyncOutboxManager.isReadingStatsDirty(context)

        // Always fetch reading_stats.json (small JSON): ProgressSyncWorker uploads it
        // without refreshing sync_index.json, so knownRemoteTs can be stale.
        val adapter = YandexDiskManager.moshi.adapter(SyncReadingStatsPayload::class.java)
        val remotePath = backend.normalizePath("$profileFolder/reading_stats.json")

        return when (val res = backend.downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> {
                val remote = runCatching { adapter.fromJson(res.text) }.getOrNull()
                if (remote == null) {
                    val payload = ReadingStatsManager.exportSyncPayload(context)
                    if (payload.daySeconds.isNotEmpty() || payload.activeDays.isNotEmpty() || isDirty) {
                        ensureDir()
                        if (backend.uploadJson(context, remotePath, adapter.toJson(payload))) {
                            if (clearDirtyFlags) SyncOutboxManager.markReadingStatsSynced(context, syncStartedAt)
                            return payload.lastUpdated
                        }
                        throw TransientProfileUploadException("Failed uploading reading_stats.json to ${backend.displayName}")
                    }
                    return localTs
                }
                val (_, remoteNeedsUpload) = ReadingStatsManager.mergeRemotePayload(context, remote)
                if (remoteNeedsUpload || isDirty) {
                    ensureDir()
                    val payload = ReadingStatsManager.exportSyncPayload(context)
                    if (backend.uploadJson(context, remotePath, adapter.toJson(payload))) {
                        if (clearDirtyFlags) SyncOutboxManager.markReadingStatsSynced(context, syncStartedAt)
                        maxOf(ReadingStatsManager.getLastUpdatedAt(context), payload.lastUpdated, remote.lastUpdated)
                    } else {
                        throw TransientProfileUploadException("Failed uploading reading_stats.json to ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markReadingStatsSynced(context, syncStartedAt)
                    maxOf(ReadingStatsManager.getLastUpdatedAt(context), remote.lastUpdated)
                }
            }
            is CloudTextResult.NotFound -> {
                val payload = ReadingStatsManager.exportSyncPayload(context)
                if (payload.daySeconds.isNotEmpty() || payload.activeDays.isNotEmpty() || payload.lastUpdated > 0L || isDirty) {
                    ensureDir()
                    if (backend.uploadJson(context, remotePath, adapter.toJson(payload))) {
                        if (clearDirtyFlags) SyncOutboxManager.markReadingStatsSynced(context, syncStartedAt)
                        payload.lastUpdated
                    } else {
                        throw TransientProfileUploadException("Failed creating reading_stats.json on ${backend.displayName}")
                    }
                } else {
                    if (clearDirtyFlags) SyncOutboxManager.markReadingStatsSynced(context, syncStartedAt)
                    localTs
                }
            }
            is CloudTextResult.Error -> {
                Log.w(TAG, "[${backend.displayName}] Reading stats download failed: ${res.error.message}")
                if (CloudProfileErrorAndRetryHelper.isFatalAuthOrHostFailure(res.error)) onNetworkFailure?.invoke()
                throw res.error
            }
        }
    }
}
