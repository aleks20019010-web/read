package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs

internal object CloudProgressConflictInspector {
    private const val TAG = "CloudProgressSyncHelper"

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
    ): Pair<BookEntity, CloudProgressSyncHelper.CloudBookProgressCheck>? = withContext(Dispatchers.IO) {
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
            abs(alt.progress - cloudPercent) >= BookReadingStatus.CONFLICT_THRESHOLD_PERCENT.toInt()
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
        localBook to CloudProgressSyncHelper.CloudBookProgressCheck(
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
    ): CloudProgressSyncHelper.CloudBookProgressCheck? = withContext(Dispatchers.IO) {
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
                val rawJson = withTimeoutOrNull(8_000L) {
                    backend.downloadText(context, progressPath)
                }
                var payload = if (!rawJson.isNullOrBlank()) {
                    runCatching { progressAdapter.fromJson(rawJson) }.getOrNull()
                } else {
                    null
                }
                if (payload == null) {
                    val manifestPath = backend.normalizePath("$folder/sync_index.json")
                    val manifestJson = withTimeoutOrNull(8_000L) {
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
                abs(otherPct - candPct) >= BookReadingStatus.CONFLICT_THRESHOLD_PERCENT.toInt()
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
            return@withContext CloudProgressSyncHelper.CloudBookProgressCheck(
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

        CloudProgressSyncHelper.CloudBookProgressCheck(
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
}
