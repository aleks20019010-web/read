package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Единый helper для отправки и загрузки прогресса чтения на все настроенные провайдеры
 * (Яндекс Диск и/или KaraDAV).
 */
object CloudProgressSyncHelper {
    private const val TAG = "CloudProgressSyncHelper"

    suspend fun pushProgressToConfiguredBackends(
        context: Context,
        sha1: String,
        progressChar: Int,
        respectGlobalCancel: Boolean = true,
        forceOverwriteRemote: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val backends = SyncBackendFactory.getConfiguredBackends(context)
        if (backends.isEmpty()) return@withContext false

        val database = AppDatabase.getDatabase(context)
        val book = database.bookDao().getBookBySha1(sha1) ?: return@withContext false
        val effectiveChar = if (forceOverwriteRemote) {
            progressChar.coerceAtLeast(0)
        } else {
            maxOf(progressChar, book.currentProgressChar)
        }
        if (effectiveChar <= 0 && book.currentPageIndex <= 0) {
            Log.d(TAG, "Skipping progress push for unstarted book $sha1")
            return@withContext false
        }

        val myDeviceId = SyncSettingsManager.getDeviceId(context)
        val neverPushedHere = SyncSettingsManager.getLastPushedOffset(context, sha1) < 0
        val fileName = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
        val syncKey = SyncKeyHelper.getSyncKey(fileName, sha1)
        val anchorSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, sha1).ifBlank {
            ReaderDocumentCache.getRawContent(sha1)
                ?.let { ReadingPositionAnchorHelper.extractSnippet(it, effectiveChar) }
                .orEmpty()
        }
        val history = PositionHistoryManager.getHistoryForBook(context, sha1)
        val effectiveBookForCheck = book.copy(currentProgressChar = effectiveChar)
        val payload = BookReadingStatus.buildCloudPayload(
            book = book,
            syncKey = syncKey,
            overrideCharOffset = effectiveChar,
            anchorSnippet = anchorSnippet,
            deviceId = myDeviceId,
            deviceName = SyncSettingsManager.getDeviceDisplayName(),
            history = history
        )
        val progressAdapter = YandexDiskManager.moshi.adapter(BookProgressPayload::class.java)
        val json = progressAdapter.toJson(payload)

        var anySucceeded = false
        var anyProtected = false
        var lastError: Exception? = null

        for (backend in backends) {
            currentCoroutineContext().ensureActive()
            if (respectGlobalCancel && SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            if (!backend.hasNetworkConnection(context)) {
                Log.d(TAG, "Skipping progress push to ${backend.displayName}: no network")
                continue
            }
            try {
                val folder = backend.resolveSyncFolder(context)
                val progressPath = backend.normalizePath("$folder/Progress/$syncKey.json")

                // Protect existing further cloud progress from being silently overwritten after reinstall / on a new device.
                if (!forceOverwriteRemote) {
                    val existingRemote = try {
                        kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                            val existingJson = backend.downloadText(context, progressPath)
                            if (!existingJson.isNullOrBlank()) progressAdapter.fromJson(existingJson) else null
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (existingRemote != null && BookReadingStatus.isLocalFarBehindCloud(effectiveBookForCheck, existingRemote)) {
                        val isAnotherDevice = existingRemote.deviceId.isBlank() || existingRemote.deviceId != myDeviceId
                        val dismissed = SyncSettingsManager.isCloudConflictDismissed(
                            context,
                            sha1,
                            existingRemote.lastReadTime,
                            existingRemote.charOffset
                        )
                        if ((isAnotherDevice || neverPushedHere) && !dismissed) {
                            Log.w(
                                TAG,
                                "Skipping progress overwrite on ${backend.displayName} for $syncKey: local offset=$effectiveChar page=${book.currentPageIndex} is behind cloud offset=${existingRemote.charOffset} page=${existingRemote.page}"
                            )
                            PositionHistoryManager.savePendingCloudConflict(
                                context = context,
                                sha1 = sha1,
                                backendName = backend.displayName,
                                payload = existingRemote
                            )
                            anyProtected = true
                            continue
                        }
                    }
                }

                if (!backend.uploadJson(context, progressPath, json)) {
                    backend.ensureDirectory(context, folder)
                    backend.ensureDirectory(context, "$folder/Progress")
                    if (backend.uploadJson(context, progressPath, json)) {
                        anySucceeded = true
                        Log.d(TAG, "Pushed progress to ${backend.displayName} for $syncKey (${payload.progress}%)")
                    }
                } else {
                    anySucceeded = true
                    Log.d(TAG, "Pushed progress to ${backend.displayName} for $syncKey (${payload.progress}%)")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed pushing progress to ${backend.displayName}: ${e.message}")
                lastError = e
            }
        }

        if (!anySucceeded && anyProtected) {
            // Avoid infinite WorkManager retries while preserving the pending conflict dialog for the user.
            return@withContext true
        }
        if (!anySucceeded && lastError != null) {
            throw lastError
        }
        anySucceeded
    }

    data class CloudBookProgressCheck(
        val backendName: String,
        val deviceName: String,
        val resolved: BookReadingStatus.ResolvedProgress?,
        val cloudOffset: Int,
        val cloudPage: Int,
        val cloudPercent: Int,
        val cloudTotalChars: Int,
        val cloudTimestamp: Long,
        val cloudAnchorSnippet: String,
        val localOffset: Int,
        val localPage: Int,
        val localPercent: Int,
        val localTimestamp: Long,
        val localAnchorSnippet: String,
        val isRegression: Boolean,
        val autoApply: Boolean,
        val history: List<ProgressHistoryPoint>,
        val alternateOptions: List<PositionHistoryManager.PendingCloudConflictOption> = emptyList()
    )

    private fun computeCloudPercent(localBook: BookEntity, payload: BookProgressPayload, fallbackPercent: Int): Int {
        val effectiveTotalChars = when {
            payload.totalChars > 0 -> payload.totalChars
            localBook.totalCharacters > 0 -> localBook.totalCharacters
            else -> maxOf(payload.charOffset, 1000)
        }
        return when {
            BookReadingStatus.isCloudFinished(payload) -> 100
            payload.progress > 0 -> payload.progress.coerceIn(1, 99)
            effectiveTotalChars > 0 && payload.charOffset > 0 ->
                ((payload.charOffset.toDouble() * 100.0) / effectiveTotalChars.toDouble()).toInt().coerceIn(1, 99)
            else -> fallbackPercent
        }
    }

    /**
     * Converts a stored PendingCloudConflict into a UI-ready BookEntity + CloudBookProgressCheck
     * so the user can resolve conflicts straight from the Sync screen.
     */
    suspend fun buildConflictCheckForPending(
        context: Context,
        pending: PositionHistoryManager.PendingCloudConflict
    ): Pair<BookEntity, CloudBookProgressCheck>? = withContext(Dispatchers.IO) {
        val database = AppDatabase.getDatabase(context)
        val localBook = database.bookDao().getBookBySha1(pending.sha1) ?: return@withContext null
        val localPercent = BookReadingStatus.displayProgressPercent(localBook)
        val localAnchorSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, pending.sha1)
        val payload = BookProgressPayload(
            sha1 = pending.sha1,
            page = pending.page,
            charOffset = pending.charOffset,
            progress = pending.progress,
            lastReadTime = pending.lastReadTime,
            totalChars = pending.totalChars,
            anchorSnippet = pending.anchorSnippet,
            deviceName = pending.deviceName,
            history = pending.history
        )
        val isRegression = BookReadingStatus.isBackwardRegression(localBook, payload)
        val isLocalFarBehind = BookReadingStatus.isLocalFarBehindCloud(localBook, payload)
        val isMeaningful = BookReadingStatus.isMeaningfulDivergence(localBook, payload)
        val cloudPercent = computeCloudPercent(localBook, payload, localPercent)
        val filteredAlternates = pending.alternateOptions.filter { alt ->
            kotlin.math.abs(alt.progress - cloudPercent) >= BookReadingStatus.CONFLICT_THRESHOLD_PERCENT.toInt()
        }
        if (!isRegression && !isLocalFarBehind && !isMeaningful && filteredAlternates.isEmpty()) {
            return@withContext null
        }
        val resolved = if (!isRegression) BookReadingStatus.resolveIncomingCloudProgress(localBook, payload) else null
        val effectiveTotalChars = when {
            payload.totalChars > 0 -> payload.totalChars
            localBook.totalCharacters > 0 -> localBook.totalCharacters
            else -> maxOf(payload.charOffset, 1000)
        }
        localBook to CloudBookProgressCheck(
            backendName = pending.backendName,
            deviceName = pending.deviceName.ifBlank { "Другое устройство" },
            resolved = resolved,
            cloudOffset = pending.charOffset,
            cloudPage = pending.page,
            cloudPercent = cloudPercent,
            cloudTotalChars = effectiveTotalChars,
            cloudTimestamp = pending.lastReadTime,
            cloudAnchorSnippet = pending.anchorSnippet,
            localOffset = localBook.currentProgressChar,
            localPage = localBook.currentPageIndex,
            localPercent = localPercent,
            localTimestamp = localBook.lastReadTime,
            localAnchorSnippet = localAnchorSnippet,
            isRegression = isRegression,
            autoApply = false,
            history = PositionHistoryManager.getHistoryForBook(context, pending.sha1),
            alternateOptions = filteredAlternates
        )
    }

    /**
     * Lightweight single-book check against configured cloud backends (Yandex Disk / KaraDAV)
     * plus unresolved background conflicts. Also merges cloud position history ring buffer.
     */
    suspend fun inspectCloudProgressForBook(
        context: Context,
        sha1: String
    ): CloudBookProgressCheck? = withContext(Dispatchers.IO) {
        if (sha1.isBlank()) return@withContext null
        val database = AppDatabase.getDatabase(context)
        val localBook = database.bookDao().getBookBySha1(sha1) ?: return@withContext null
        val localHasProgress = BookReadingStatus.hasStartedReading(localBook)
        val myDeviceId = SyncSettingsManager.getDeviceId(context)
        val neverPushedHere = SyncSettingsManager.getLastPushedOffset(context, sha1) < 0
        val localAnchorSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, sha1)
        val localPercent = BookReadingStatus.displayProgressPercent(localBook)

        val backends = if (SyncSettingsManager.isSyncing(context)) emptyList()
        else SyncBackendFactory.getConfiguredBackends(context)
        val fileName = localBook.filePath?.let { File(it).name } ?: "${localBook.title}.fb2"
        val syncKey = SyncKeyHelper.getSyncKey(fileName, sha1)
        val progressAdapter = YandexDiskManager.moshi.adapter(BookProgressPayload::class.java)
        val manifestAdapter = YandexDiskManager.moshi.adapter(SyncManifestPayload::class.java)

        val backendCandidates = LinkedHashMap<String, BookProgressPayload>()

        for (backend in backends) {
            currentCoroutineContext().ensureActive()
            if (!backend.hasNetworkConnection(context)) continue
            try {
                val folder = backend.resolveSyncFolder(context)
                val progressPath = backend.normalizePath("$folder/Progress/$syncKey.json")
                val rawJson = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                    backend.downloadText(context, progressPath)
                }
                var payload = if (!rawJson.isNullOrBlank()) {
                    runCatching { progressAdapter.fromJson(rawJson) }.getOrNull()
                } else {
                    null
                }
                if (payload == null) {
                    val manifestPath = backend.normalizePath("$folder/sync_index.json")
                    val manifestJson = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                        backend.downloadText(context, manifestPath)
                    }
                    val manifest = if (!manifestJson.isNullOrBlank()) {
                        runCatching { manifestAdapter.fromJson(manifestJson) }.getOrNull()
                    } else {
                        null
                    }
                    if (manifest != null && manifest.items.isNotEmpty()) {
                        val map = manifest.items.associateBy { it.sha1 }
                        payload = BookReadingStatus.findMatchingCloudProgress(localBook, map)
                    }
                }
                if (payload == null) continue
                if (payload.history.isNotEmpty()) {
                    PositionHistoryManager.mergeWithCloudHistory(context, sha1, payload.history)
                }
                if (!BookReadingStatus.isCloudPayloadNonZero(payload)) continue

                backendCandidates[backend.displayName] = payload
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Quick progress check failed on ${backend.displayName}: ${e.message}")
            }
        }

        val pendingConflict = PositionHistoryManager.getPendingCloudConflict(context, sha1)
        if (pendingConflict != null && pendingConflict.history.isNotEmpty()) {
            PositionHistoryManager.mergeWithCloudHistory(context, sha1, pendingConflict.history)
        }

        if (pendingConflict != null && !backendCandidates.containsKey(pendingConflict.backendName)) {
            backendCandidates[pendingConflict.backendName] = BookProgressPayload(
                sha1 = syncKey,
                page = pendingConflict.page,
                charOffset = pendingConflict.charOffset,
                progress = pendingConflict.progress,
                lastReadTime = pendingConflict.lastReadTime,
                totalChars = pendingConflict.totalChars,
                anchorSnippet = pendingConflict.anchorSnippet,
                deviceName = pendingConflict.deviceName,
                history = pendingConflict.history
            )
        }
        if (pendingConflict != null) {
            for (alt in pendingConflict.alternateOptions) {
                if (!backendCandidates.containsKey(alt.backendName)) {
                    backendCandidates[alt.backendName] = BookProgressPayload(
                        sha1 = syncKey,
                        page = alt.page,
                        charOffset = alt.charOffset,
                        progress = alt.progress,
                        lastReadTime = alt.lastReadTime,
                        totalChars = alt.totalChars,
                        anchorSnippet = alt.anchorSnippet,
                        deviceName = alt.deviceName
                    )
                }
            }
        }

        val sortedCandidates = backendCandidates.entries.sortedWith(
            compareByDescending<Map.Entry<String, BookProgressPayload>> { it.value.lastReadTime }
                .thenByDescending { it.value.charOffset }
        )
        val primaryEntry = sortedCandidates.firstOrNull() ?: return@withContext null
        val backendName = primaryEntry.key
        val candidate = primaryEntry.value

        val alternateOptions = sortedCandidates.drop(1)
            .filter { (_, other) ->
                val otherPct = computeCloudPercent(localBook, other, localPercent)
                val candPct = computeCloudPercent(localBook, candidate, localPercent)
                kotlin.math.abs(otherPct - candPct) >= BookReadingStatus.CONFLICT_THRESHOLD_PERCENT.toInt()
            }
            .map { (altBackend, altPayload) ->
                val altTotalChars = when {
                    altPayload.totalChars > 0 -> altPayload.totalChars
                    localBook.totalCharacters > 0 -> localBook.totalCharacters
                    else -> maxOf(altPayload.charOffset, 1000)
                }
                PositionHistoryManager.PendingCloudConflictOption(
                    backendName = altBackend,
                    charOffset = altPayload.charOffset,
                    page = altPayload.page,
                    progress = computeCloudPercent(localBook, altPayload, localPercent),
                    totalChars = altTotalChars,
                    lastReadTime = altPayload.lastReadTime,
                    anchorSnippet = altPayload.anchorSnippet,
                    deviceName = altPayload.deviceName.ifBlank { "Другое устройство" }
                )
            }

        if (!localHasProgress) {
            val resolved = BookReadingStatus.resolveIncomingCloudProgress(localBook, candidate) ?: return@withContext null
            val cloudPercent = if (BookReadingStatus.isCloudFinished(candidate)) 100
            else candidate.progress.coerceIn(1, 99)
            return@withContext CloudBookProgressCheck(
                backendName = backendName,
                deviceName = candidate.deviceName.ifBlank { "Другое устройство" },
                resolved = resolved,
                cloudOffset = resolved.charOffset,
                cloudPage = resolved.pageIndex,
                cloudPercent = cloudPercent,
                cloudTotalChars = resolved.totalChars,
                cloudTimestamp = resolved.lastReadTime,
                cloudAnchorSnippet = candidate.anchorSnippet,
                localOffset = localBook.currentProgressChar,
                localPage = localBook.currentPageIndex,
                localPercent = localPercent,
                localTimestamp = localBook.lastReadTime,
                localAnchorSnippet = localAnchorSnippet,
                isRegression = false,
                autoApply = alternateOptions.isEmpty(),
                history = PositionHistoryManager.getHistoryForBook(context, sha1),
                alternateOptions = alternateOptions
            )
        }

        if (SyncSettingsManager.isCloudConflictDismissed(context, sha1, candidate.lastReadTime, candidate.charOffset) &&
            alternateOptions.isEmpty()
        ) {
            return@withContext null
        }

        val isRegression = BookReadingStatus.isBackwardRegression(localBook, candidate)
        val isLocalFarBehind = BookReadingStatus.isLocalFarBehindCloud(localBook, candidate)
        val isMeaningful = BookReadingStatus.isMeaningfulDivergence(localBook, candidate)
        if (!isMeaningful && !isRegression && !isLocalFarBehind && alternateOptions.isEmpty()) {
            if (pendingConflict != null) {
                PositionHistoryManager.clearPendingCloudConflict(context, sha1)
            }
            return@withContext null
        }

        val lastPushedTs = SyncSettingsManager.getLastPushedTimestamp(context, sha1)
        val isAnotherDevice = candidate.deviceId.isBlank() || candidate.deviceId != myDeviceId
        val shouldSurfaceConflict = when {
            alternateOptions.isNotEmpty() -> true
            pendingConflict != null && candidate.lastReadTime >= pendingConflict.lastReadTime -> true
            candidate.lastReadTime > localBook.lastReadTime -> true
            isLocalFarBehind && (isAnotherDevice || neverPushedHere) -> true
            isAnotherDevice && candidate.lastReadTime > lastPushedTs && (isRegression || isMeaningful) -> true
            else -> false
        }
        if (!shouldSurfaceConflict) return@withContext null

        val resolved = if (!isRegression) {
            BookReadingStatus.resolveIncomingCloudProgress(localBook, candidate)
        } else {
            null
        }
        val effectiveTotalChars = when {
            candidate.totalChars > 0 -> candidate.totalChars
            localBook.totalCharacters > 0 -> localBook.totalCharacters
            else -> maxOf(candidate.charOffset, 1000)
        }
        val cloudPercent = computeCloudPercent(localBook, candidate, localPercent)

        PositionHistoryManager.savePendingCloudConflict(
            context = context,
            sha1 = sha1,
            backendName = backendName,
            payload = candidate,
            alternateOptions = alternateOptions
        )

        CloudBookProgressCheck(
            backendName = backendName,
            deviceName = candidate.deviceName.ifBlank { "Другое устройство" },
            resolved = resolved,
            cloudOffset = candidate.charOffset,
            cloudPage = candidate.page,
            cloudPercent = cloudPercent,
            cloudTotalChars = effectiveTotalChars,
            cloudTimestamp = candidate.lastReadTime,
            cloudAnchorSnippet = candidate.anchorSnippet,
            localOffset = localBook.currentProgressChar,
            localPage = localBook.currentPageIndex,
            localPercent = localPercent,
            localTimestamp = localBook.lastReadTime,
            localAnchorSnippet = localAnchorSnippet,
            isRegression = isRegression,
            autoApply = false,
            history = PositionHistoryManager.getHistoryForBook(context, sha1),
            alternateOptions = alternateOptions
        )
    }

    suspend fun downloadProgressFromBackend(
        context: Context,
        backend: SyncBackend
    ) = withContext(Dispatchers.IO) {
        if (!backend.isConfigured(context) || !backend.hasNetworkConnection(context)) return@withContext
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val database = AppDatabase.getDatabase(context)
            val syncFolder = backend.resolveSyncFolder(context)
            val progressFolder = "$syncFolder/Progress"

            val progressAdapter = YandexDiskManager.moshi.adapter(BookProgressPayload::class.java)
            val manifestAdapter = YandexDiskManager.moshi.adapter(SyncManifestPayload::class.java)
            val cloudProgressMap = ConcurrentHashMap<String, BookProgressPayload>()

            val cloudManifest = run {
                var parsed: SyncManifestPayload? = null
                for (attempt in 0..1) {
                    currentCoroutineContext().ensureActive()
                    if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                    if (!backend.hasNetworkConnection(context)) break
                    val res = try {
                        kotlinx.coroutines.withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                            backend.downloadTextDetailed(context, backend.normalizePath("$syncFolder/sync_index.json"))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        CloudTextResult.Error(e)
                    }
                    when (res) {
                        null -> if (attempt == 0 && backend.hasNetworkConnection(context)) {
                            kotlinx.coroutines.delay(400L)
                            continue
                        }
                        is CloudTextResult.Found -> {
                            parsed = if (res.text.isNotBlank()) runCatching { manifestAdapter.fromJson(res.text) }.getOrNull() else null
                            break
                        }
                        is CloudTextResult.NotFound -> break
                        is CloudTextResult.Error -> {
                            if (attempt == 0 && !CloudProfileSyncHelper.isFatalAuthOrHostFailure(res.error) &&
                                CloudProfileSyncHelper.isTransientTransferError(res.error) &&
                                backend.hasNetworkConnection(context)
                            ) {
                                kotlinx.coroutines.delay(400L)
                                continue
                            }
                            break
                        }
                    }
                }
                parsed
            }

            val hasManifest = cloudManifest != null && cloudManifest.items.isNotEmpty()
            if (hasManifest && cloudManifest != null) {
                for (entry in cloudManifest.items) {
                    val existing = cloudProgressMap[entry.sha1]
                    if (existing == null || entry.lastReadTime >= existing.lastReadTime) {
                        cloudProgressMap[entry.sha1] = entry
                    }
                }
            }

            val progressItems = run {
                var list: List<ResourceItem>? = null
                for (attempt in 0..1) {
                    currentCoroutineContext().ensureActive()
                    if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                    if (!backend.hasNetworkConnection(context)) break
                    try {
                        val res = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                            backend.listFilesFast(context, progressFolder)
                        }
                        if (res != null) {
                            list = res
                            break
                        }
                        if (attempt == 0 && backend.hasNetworkConnection(context)) {
                            kotlinx.coroutines.delay(400L)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (attempt == 0 && !CloudProfileSyncHelper.isFatalAuthOrHostFailure(e) &&
                            CloudProfileSyncHelper.isTransientTransferError(e) &&
                            backend.hasNetworkConnection(context)
                        ) {
                            kotlinx.coroutines.delay(400L)
                        } else {
                            break
                        }
                    }
                }
                list ?: emptyList()
            }

            val manifestCutoff = if (hasManifest && cloudManifest != null) cloudManifest.lastUpdated - 60_000L else 0L
            val itemsToFetch = progressItems.filter { item ->
                if (!item.name.endsWith(".json", ignoreCase = true)) return@filter false
                if (!hasManifest) return@filter true
                val keyFromName = item.name.removeSuffix(".json")
                val modifiedMs = CloudBookMetaSyncHelper.parseRemoteTimestamp(item.modified)
                !cloudProgressMap.containsKey(keyFromName) || modifiedMs == 0L || modifiedMs > manifestCutoff
            }

            if (itemsToFetch.isNotEmpty()) {
                val semaphore = Semaphore(6)
                val aborted = java.util.concurrent.atomic.AtomicBoolean(false)
                val consecutiveFailures = java.util.concurrent.atomic.AtomicInteger(0)
                coroutineScope {
                    itemsToFetch.map { item ->
                        async {
                            semaphore.withPermit {
                                currentCoroutineContext().ensureActive()
                                if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                                if (aborted.get()) return@withPermit
                                val cleanPath = backend.normalizePath(item.path.ifBlank { "$progressFolder/${item.name}" })
                                for (attempt in 0..1) {
                                    currentCoroutineContext().ensureActive()
                                    if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                                    if (aborted.get() || !backend.hasNetworkConnection(context)) {
                                        if (!backend.hasNetworkConnection(context)) aborted.set(true)
                                        break
                                    }
                                    val res = try {
                                        kotlinx.coroutines.withTimeoutOrNull(CloudBookMetaSyncHelper.META_STEP_TIMEOUT_MS) {
                                            backend.downloadTextDetailed(context, cleanPath)
                                        }
                                    } catch (e: CancellationException) {
                                        currentCoroutineContext().ensureActive()
                                        if (SyncCancellationManager.isCancelled()) throw e
                                        if (attempt == 0 && backend.hasNetworkConnection(context)) {
                                            kotlinx.coroutines.delay(400L)
                                            continue
                                        }
                                        break
                                    } catch (e: Exception) {
                                        CloudTextResult.Error(e)
                                    }
                                    when (res) {
                                        null -> {
                                            if (attempt == 0 && backend.hasNetworkConnection(context)) {
                                                kotlinx.coroutines.delay(400L)
                                                continue
                                            }
                                            if (!backend.hasNetworkConnection(context) || consecutiveFailures.incrementAndGet() >= 6) {
                                                aborted.set(true)
                                            }
                                        }
                                        is CloudTextResult.Found -> {
                                            consecutiveFailures.set(0)
                                            if (res.text.isNotBlank()) {
                                                val cloudProgress = runCatching { progressAdapter.fromJson(res.text) }.getOrNull()
                                                if (cloudProgress != null) {
                                                    cloudProgressMap.merge(cloudProgress.sha1, cloudProgress) { old, incoming ->
                                                        if (incoming.lastReadTime >= old.lastReadTime) incoming else old
                                                    }
                                                }
                                            }
                                            break
                                        }
                                        is CloudTextResult.NotFound -> {
                                            consecutiveFailures.set(0)
                                            break
                                        }
                                        is CloudTextResult.Error -> {
                                            if (CloudProfileSyncHelper.isFatalAuthOrHostFailure(res.error)) {
                                                aborted.set(true)
                                                break
                                            }
                                            if (attempt == 0 && CloudProfileSyncHelper.isTransientTransferError(res.error) && backend.hasNetworkConnection(context)) {
                                                kotlinx.coroutines.delay(400L)
                                                continue
                                            }
                                            Log.w(TAG, "Error downloading progress file ${item.name} from ${backend.displayName}: ${res.error.message}")
                                            if (!backend.hasNetworkConnection(context) || consecutiveFailures.incrementAndGet() >= 6) {
                                                aborted.set(true)
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            }

            if (cloudProgressMap.isEmpty()) return@withContext

            val allBooks = database.bookDao().getAllBooksSync()
            if (allBooks.isEmpty()) return@withContext

            val deletedSha1s = try {
                database.deletedBookDao().getAllDeletedSha1s().toHashSet()
            } catch (_: Exception) {
                emptySet()
            }
            val localBooksList = allBooks.toMutableList()
            val localBooksByKey = HashMap<String, BookEntity>(allBooks.size)
            val localBooksBySha1 = HashMap<String, BookEntity>(allBooks.size)
            val localIndexBySha1 = HashMap<String, Int>(allBooks.size)
            for ((idx, b) in localBooksList.withIndex()) {
                val fn = b.filePath?.let { p -> File(p).name } ?: "${b.title}.fb2"
                val key = SyncKeyHelper.getSyncKey(fn, b.sha1)
                if (key.isNotEmpty()) localBooksByKey[key] = b
                if (b.sha1.isNotEmpty()) {
                    localBooksBySha1[b.sha1] = b
                    localIndexBySha1[b.sha1] = idx
                }
            }
            val dedupIndex = BookDeduplicationIndex(localBooksList)

            val readerPrefs = context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
            val safeProgressManager = SafeProgressManager.getInstance(context)

            val orderedProgress = cloudProgressMap.values.sortedWith(
                compareByDescending<BookProgressPayload> { it.lastReadTime }
                    .thenByDescending { it.charOffset }
            )
            for (cloudProgress in orderedProgress) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                if (cloudProgress.sha1 in deletedSha1s) {
                    try {
                        val fn = "${cloudProgress.title?.takeIf { it.isNotBlank() } ?: "book"}.fb2"
                        val syncKey = SyncKeyHelper.getSyncKey(fn, cloudProgress.sha1)
                        if (syncKey.isNotBlank()) {
                            backend.deleteFile(context, backend.normalizePath("$progressFolder/$syncKey.json"))
                        }
                        if (cloudProgress.sha1.isNotBlank()) {
                            backend.deleteFile(context, backend.normalizePath("$progressFolder/${cloudProgress.sha1}.json"))
                        }
                    } catch (_: Exception) {}
                    continue
                }
                val localBook = BookReadingStatus.findMatchingLocalBook(
                    cloud = cloudProgress,
                    localBooks = localBooksList,
                    bySyncKey = localBooksByKey,
                    bySha1 = localBooksBySha1,
                    dedupIndex = dedupIndex
                )
                if (localBook != null) {
                    if (cloudProgress.history.isNotEmpty()) {
                        PositionHistoryManager.mergeWithCloudHistory(context, localBook.sha1, cloudProgress.history)
                    }
                    val resolved = BookReadingStatus.resolveIncomingCloudProgress(localBook, cloudProgress)
                    if (resolved != null) {
                        database.bookDao().updateProgressAndPage(
                            sha1 = localBook.sha1,
                            charOffset = resolved.charOffset,
                            pageIndex = resolved.pageIndex,
                            totalChars = resolved.totalChars,
                            timestamp = resolved.lastReadTime
                        )
                        if (cloudProgress.anchorSnippet.isNotBlank()) {
                            ReadingPositionAnchorHelper.saveLastAnchorSnippet(
                                context,
                                localBook.sha1,
                                cloudProgress.anchorSnippet
                            )
                        }
                        PositionHistoryManager.clearPendingCloudConflict(context, localBook.sha1)

                        val updatedBook = localBook.copy(
                            currentProgressChar = resolved.charOffset,
                            currentPageIndex = resolved.pageIndex,
                            totalCharacters = resolved.totalChars,
                            lastReadTime = resolved.lastReadTime
                        )
                        if (localBook.sha1.isNotEmpty()) {
                            localBooksBySha1[localBook.sha1] = updatedBook
                            localIndexBySha1[localBook.sha1]?.let { idx -> localBooksList[idx] = updatedBook }
                        }
                        val fn = updatedBook.filePath?.let { p -> File(p).name } ?: "${updatedBook.title}.fb2"
                        val syncKey = SyncKeyHelper.getSyncKey(fn, updatedBook.sha1)
                        if (syncKey.isNotEmpty()) localBooksByKey[syncKey] = updatedBook
                        dedupIndex.addOrUpdate(updatedBook)

                        readerPrefs.edit()
                            .putInt("book_page_${localBook.sha1}", resolved.pageIndex)
                            .putInt(SettingsManager.bookCharOffsetKey(localBook.sha1), resolved.charOffset)
                            .putLong("book_last_timestamp_${localBook.sha1}", resolved.lastReadTime)
                            .apply()
                        safeProgressManager.saveProgressWithTimestamp(
                            bookId = localBook.sha1,
                            pageIndex = resolved.pageIndex,
                            totalPages = 0,
                            textOffset = resolved.charOffset,
                            timestamp = resolved.lastReadTime
                        )
                    } else if (
                        BookReadingStatus.isBackwardRegression(localBook, cloudProgress) &&
                        cloudProgress.lastReadTime > localBook.lastReadTime &&
                        !SyncSettingsManager.isCloudConflictDismissed(
                            context,
                            localBook.sha1,
                            cloudProgress.lastReadTime,
                            cloudProgress.charOffset
                        )
                    ) {
                        PositionHistoryManager.savePendingCloudConflict(
                            context = context,
                            sha1 = localBook.sha1,
                            backendName = backend.displayName,
                            payload = cloudProgress
                        )
                    }
                }
            }
            syncBookMetaWithBackend(context, backend, syncFolder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed downloading progress from ${backend.displayName}: ${e.message}")
        }
    }

    suspend fun syncBookMetaWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null,
        knownMetaRevisions: Map<String, Long> = emptyMap(),
        onMetaRevisionsUpdated: ((Map<String, Long>) -> Unit)? = null,
        onProgress: ((completed: Int, total: Int, label: String) -> Unit)? = null,
        clearDirtyFlags: Boolean = true,
        onHealthResult: ((healthy: Boolean) -> Unit)? = null
    ): Pair<Int, Int> = CloudBookMetaSyncHelper.syncBookMetaWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1,
        knownMetaRevisions = knownMetaRevisions,
        onMetaRevisionsUpdated = onMetaRevisionsUpdated,
        onProgress = onProgress,
        clearDirtyFlags = clearDirtyFlags,
        onHealthResult = onHealthResult
    )

    suspend fun syncNotesWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null
    ): Pair<Int, Int> = CloudBookMetaSyncHelper.syncNotesWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1
    )

    suspend fun syncBookmarksWithBackend(
        context: Context,
        backend: SyncBackend,
        resolvedFolder: String? = null,
        targetBookSha1: String? = null
    ): Pair<Int, Int> = CloudBookMetaSyncHelper.syncBookmarksWithBackend(
        context = context,
        backend = backend,
        resolvedFolder = resolvedFolder,
        targetBookSha1 = targetBookSha1
    )
}
