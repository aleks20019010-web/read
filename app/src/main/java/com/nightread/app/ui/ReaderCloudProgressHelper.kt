package com.nightread.app.ui

import android.content.Context
import android.util.Log
import androidx.lifecycle.lifecycleScope
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.CloudProgressSyncHelper
import com.nightread.app.data.PositionHistoryManager
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.service.ProgressSyncWorker
import com.nightread.app.service.SilentBookPrefetchWorker
import com.nightread.app.util.LauncherShortcutHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Проверка облачного прогресса при открытии книги, разрешение конфликтов и сохранение прогресса на onPause.
 */
internal object ReaderCloudProgressHelper {
    private const val TAG = "BookReaderActivity"

    fun checkCloudProgressOnOpen(
        activity: BookReaderActivity,
        sha1: String,
        getOpenedBookText: () -> String,
        onPositionApplied: (Int) -> Unit
    ) {
        val appCtx = activity.applicationContext
        activity.lifecycleScope.launch {
            delay(300L)
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val check = try {
                withTimeoutOrNull(10_000L) {
                    CloudProgressSyncHelper.inspectCloudProgressForBook(appCtx, sha1)
                }
            } catch (_: Exception) {
                null
            } ?: return@launch

            if (activity.isFinishing || activity.isDestroyed) return@launch

            fun applyCloudPosition(
                targetOffset: Int,
                targetPage: Int,
                totalChars: Int,
                timestamp: Long,
                anchorSnippet: String,
                toastMessage: String,
                pushToClouds: Boolean = false
            ) {
                activity.lifecycleScope.launch(Dispatchers.IO) {
                    val bookText = getOpenedBookText()
                    if (check.localOffset > 0) {
                        val localAnchor = check.localAnchorSnippet.ifBlank {
                            ReadingPositionAnchorHelper.extractSnippet(bookText, check.localOffset)
                        }
                        PositionHistoryManager.recordPoint(
                            context = appCtx,
                            sha1 = sha1,
                            charOffset = check.localOffset,
                            page = check.localPage,
                            totalChars = totalChars,
                            anchorSnippet = localAnchor,
                            reason = "before_cloud",
                            timestamp = check.localTimestamp.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                    }
                    PositionHistoryManager.clearPendingCloudConflict(appCtx, sha1)
                    if (anchorSnippet.isNotBlank()) {
                        ReadingPositionAnchorHelper.saveLastAnchorSnippet(appCtx, sha1, anchorSnippet)
                    }
                    val db = AppDatabase.getDatabase(appCtx)
                    db.bookDao().updateProgressAndPage(
                        sha1 = sha1,
                        charOffset = targetOffset,
                        pageIndex = targetPage,
                        totalChars = totalChars,
                        timestamp = timestamp
                    )
                    activity.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putInt("book_page_$sha1", targetPage)
                        .putInt(SettingsManager.bookCharOffsetKey(sha1), targetOffset)
                        .putLong("book_last_timestamp_$sha1", timestamp)
                        .apply()
                    runCatching {
                        SafeProgressManager.getInstance(appCtx).saveProgressWithTimestamp(
                            bookId = sha1,
                            pageIndex = targetPage,
                            totalPages = 0,
                            textOffset = targetOffset,
                            timestamp = timestamp
                        )
                    }
                    SyncSettingsManager.markProgressPushed(appCtx, sha1, targetOffset, timestamp)
                    withContext(Dispatchers.Main) {
                        onPositionApplied(targetOffset)
                        CustomToast.show(activity, toastMessage)
                    }
                    if (pushToClouds) {
                        runCatching {
                            CloudProgressSyncHelper.pushProgressToConfiguredBackends(
                                context = appCtx,
                                sha1 = sha1,
                                progressChar = targetOffset,
                                respectGlobalCancel = false,
                                forceOverwriteRemote = true
                            )
                        }
                    }
                }
            }

            if (check.autoApply && check.resolved != null) {
                val resolved = check.resolved
                val bookText = getOpenedBookText()
                val anchoredOffset = ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
                    mainText = bookText,
                    expectedOffset = resolved.charOffset,
                    totalChars = resolved.totalChars,
                    anchorSnippet = check.cloudAnchorSnippet
                )
                val finalTotal = bookText.length.takeIf { it > 0 } ?: resolved.totalChars
                applyCloudPosition(
                    targetOffset = anchoredOffset,
                    targetPage = resolved.pageIndex,
                    totalChars = finalTotal,
                    timestamp = resolved.lastReadTime,
                    anchorSnippet = check.cloudAnchorSnippet,
                    toastMessage = "Восстановлен прогресс из облака: ${check.cloudPercent}%"
                )
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext
                runCatching {
                    CloudConflictDialogHelper.showConflictDialog(
                        context = activity,
                        sha1 = sha1,
                        bookText = getOpenedBookText(),
                        check = check,
                        onApplyPosition = { offset, page, totalChars, ts, anchor, pct ->
                            applyCloudPosition(
                                targetOffset = offset,
                                targetPage = page,
                                totalChars = totalChars,
                                timestamp = ts,
                                anchorSnippet = anchor,
                                toastMessage = "Переход к позиции $pct%",
                                pushToClouds = true
                            )
                        },
                        onKeepLocal = {
                            PositionHistoryManager.recordPoint(
                                context = appCtx,
                                sha1 = sha1,
                                charOffset = check.cloudOffset,
                                page = check.cloudPage,
                                totalChars = check.cloudTotalChars,
                                anchorSnippet = check.cloudAnchorSnippet,
                                reason = "cloud_skipped",
                                timestamp = check.cloudTimestamp,
                                deviceName = check.deviceName
                            )
                            SyncSettingsManager.recordDismissedCloudConflict(
                                appCtx,
                                sha1,
                                check.cloudTimestamp,
                                check.cloudOffset
                            )
                            for (alt in check.alternateOptions) {
                                PositionHistoryManager.recordPoint(
                                    context = appCtx,
                                    sha1 = sha1,
                                    charOffset = alt.charOffset,
                                    page = alt.page,
                                    totalChars = alt.totalChars,
                                    anchorSnippet = alt.anchorSnippet,
                                    reason = "cloud_skipped",
                                    timestamp = alt.lastReadTime,
                                    deviceName = alt.deviceName
                                )
                                SyncSettingsManager.recordDismissedCloudConflict(
                                    appCtx,
                                    sha1,
                                    alt.lastReadTime,
                                    alt.charOffset
                                )
                            }
                            PositionHistoryManager.clearPendingCloudConflict(appCtx, sha1)
                            val localNow = System.currentTimeMillis()
                            activity.lifecycleScope.launch(Dispatchers.IO) {
                                val db = AppDatabase.getDatabase(appCtx)
                                db.bookDao().updateProgressAndPage(
                                    sha1 = sha1,
                                    charOffset = check.localOffset,
                                    pageIndex = check.localPage,
                                    totalChars = getOpenedBookText().length.takeIf { it > 0 } ?: check.cloudTotalChars,
                                    timestamp = localNow
                                )
                                SyncSettingsManager.markProgressPushed(
                                    appCtx,
                                    sha1,
                                    check.localOffset,
                                    localNow
                                )
                                val pushed = runCatching {
                                    CloudProgressSyncHelper.pushProgressToConfiguredBackends(
                                        context = appCtx,
                                        sha1 = sha1,
                                        progressChar = check.localOffset,
                                        respectGlobalCancel = false,
                                        forceOverwriteRemote = true
                                    )
                                }.getOrDefault(false)
                                if (pushed) {
                                    withContext(Dispatchers.Main) {
                                        if (!activity.isFinishing && !activity.isDestroyed) {
                                            CustomToast.show(
                                                activity,
                                                "Локальная позиция (${check.localPercent}%) отправлена в облака"
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    fun flushProgressOnPause(
        activity: BookReaderActivity,
        sha1: String,
        hasBookLoadError: Boolean,
        hasCurrentCharOffsetUpdate: Boolean,
        currentCharOffset: Int,
        currentPageIndex: Int,
        suppressLastBookRecord: Boolean
    ) {
        if (sha1.isEmpty() || hasBookLoadError) return
        val appCtx = activity.applicationContext
        val sp = activity.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        val savedOffset = sp.getInt(SettingsManager.bookCharOffsetKey(sha1), -1)
        val savedPage = sp.getInt("book_page_$sha1", 0)
        val offset = if (hasCurrentCharOffsetUpdate) currentCharOffset else savedOffset
        val page = if (hasCurrentCharOffsetUpdate) currentPageIndex else savedPage
        val totalPages = sp.getInt("book_total_pages_$sha1", 0)
        val existingTs = sp.getLong("book_last_timestamp_$sha1", 0L)
        val hadSavedProgress = savedOffset > 0 || savedPage > 0 || existingTs > 0L
        if (offset > 0 || page > 0 || (hasCurrentCharOffsetUpdate && hadSavedProgress)) {
            val safeOffset = offset.coerceAtLeast(0)
            val safePage = page.coerceAtLeast(0)
            val offsetChanged = safeOffset != savedOffset.coerceAtLeast(0) || safePage != savedPage.coerceAtLeast(0)
            val ts = if (!offsetChanged && existingTs > 0L) existingTs else System.currentTimeMillis()
            sp.edit()
                .putInt(SettingsManager.bookCharOffsetKey(sha1), safeOffset)
                .putInt("book_page_$sha1", safePage)
                .putLong("book_last_timestamp_$sha1", ts)
                .apply()

            try {
                SafeProgressManager.getInstance(activity).saveProgressWithTimestamp(
                    bookId = sha1,
                    pageIndex = safePage,
                    totalPages = totalPages,
                    textOffset = safeOffset,
                    timestamp = ts
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to flush progress onPause", e)
            }

            if (!suppressLastBookRecord) {
                SyncSettingsManager.recordLastReadBook(activity, sha1)
                SettingsManager.setLastReadBookSha1(activity, sha1)
                SafeProgressManager.getInstance(activity).saveLastOpenedBookId(sha1)
                LauncherShortcutHelper.refresh(appCtx)
            }
            ProgressSyncWorker.scheduleProgressSync(
                context = appCtx,
                sha1 = sha1,
                charOffset = safeOffset,
                timestamp = ts,
                delaySeconds = 2L
            )
            if (totalPages > 0 && ((safePage + 1).toFloat() / totalPages.toFloat()) >= 0.80f) {
                SilentBookPrefetchWorker.scheduleNextSeriesVolumePrefetch(appCtx)
            }
        }
    }
}
