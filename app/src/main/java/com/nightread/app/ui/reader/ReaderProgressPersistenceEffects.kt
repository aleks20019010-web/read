package com.nightread.app.ui.reader

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nightread.app.data.BookDeduplicator
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.PositionHistoryManager
import com.nightread.app.data.ReaderDocumentCache
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.ReadingTimeEstimator
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.service.ProgressSyncWorker
import com.nightread.app.ui.BookReaderActivity
import com.nightread.app.util.LauncherShortcutHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

private val readerPersistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

@Composable
internal fun ReaderProgressAndPaceEffects(
    state: ReaderSessionState,
    sha1: String,
    mainText: String,
    hasLoadError: Boolean,
    initialOffsetExtra: Int,
    isTtsPlaying: Boolean
) {
    val context = state.context
    val database = state.database
    val progressRepository = state.progressRepository

    LaunchedEffect(sha1) {
        if (sha1.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                try {
                    val dao = database.bookDao()
                    val currentBook = dao.getBookBySha1(sha1)
                    val seriesName = currentBook?.series?.trim()
                    if (!seriesName.isNullOrEmpty()) {
                        val targetNorm = BookDeduplicator.normalizeSeries(seriesName)
                        val seriesBooks = if (targetNorm.isNotEmpty()) {
                            dao.getAllBooksSync()
                                .filter { BookDeduplicator.normalizeSeries(it.series) == targetNorm }
                                .sortedWith(
                                    compareBy(
                                        { it.seriesIndex ?: Int.MAX_VALUE },
                                        { it.title.lowercase(Locale.ROOT) }
                                    )
                                )
                        } else {
                            dao.getBooksBySeriesSync(seriesName)
                        }
                        val idx = seriesBooks.indexOfFirst { it.sha1 == sha1 }
                        if (idx != -1 && idx + 1 < seriesBooks.size) {
                            state.nextSeriesBook = seriesBooks[idx + 1]
                            state.nextSeriesPositionText = "${idx + 2} из ${seriesBooks.size}"
                        } else {
                            state.nextSeriesBook = null
                            state.nextSeriesPositionText = ""
                        }
                    } else {
                        state.nextSeriesBook = null
                        state.nextSeriesPositionText = ""
                    }
                } catch (_: Exception) {
                    state.nextSeriesBook = null
                }
            }
        }
    }

    var lastPacePage by remember(sha1) { mutableIntStateOf(-1) }
    var lastPaceTimestamp by remember(sha1) { mutableLongStateOf(0L) }
    LaunchedEffect(state.currentWebViewPage, state.isRestoringProgress, state.isProgressLoaded, isTtsPlaying) {
        if (!state.isProgressLoaded || state.isRestoringProgress || isTtsPlaying) {
            lastPacePage = state.currentWebViewPage
            lastPaceTimestamp = System.currentTimeMillis()
            return@LaunchedEffect
        }
        val now = System.currentTimeMillis()
        if (lastPacePage >= 0 && state.currentWebViewPage == lastPacePage + 1 && lastPaceTimestamp > 0L) {
            val elapsed = now - lastPaceTimestamp
            ReadingTimeEstimator.recordPageRead(
                context = context,
                elapsedMs = elapsed,
                totalChars = mainText.length,
                totalPages = state.totalWebViewPages
            )
            state.readingCharsPerMinute = SettingsManager.getReadingCharsPerMinute(context)
        }
        lastPacePage = state.currentWebViewPage
        lastPaceTimestamp = now
    }

    var loadedBookTotalChars by remember(sha1) { mutableIntStateOf(0) }
    var anchorRefinedOnOpen by remember(sha1) { mutableStateOf(false) }

    LaunchedEffect(sha1, initialOffsetExtra) {
        if (initialOffsetExtra >= 0) {
            state.savedTextOffset = initialOffsetExtra
            state.pendingTargetOffset = initialOffsetExtra
            state.isRestoringProgress = initialOffsetExtra > 0
            state.isProgressLoaded = true
        } else if (sha1.isNotEmpty()) {
            val bookEntity = database.bookDao().getBookBySha1(sha1)
            loadedBookTotalChars = bookEntity?.totalCharacters ?: 0
            val progress = progressRepository.getProgress(sha1)
            val readerPrefs = context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
            val spOffset = readerPrefs.getInt(SettingsManager.bookCharOffsetKey(sha1), 0)
            val spPage = readerPrefs.getInt("book_page_$sha1", 0)
            val spTimestamp = readerPrefs.getLong("book_last_timestamp_$sha1", 0L)
            val safeRecord = SafeProgressManager.getInstance(context).loadProgressRecord(sha1)

            val roomOffset = progress?.sourceOffset ?: 0
            val roomPage = bookEntity?.currentPageIndex ?: 0
            val roomTimestamp = progress?.updatedAt ?: 0L

            class ProgressCandidate(val offset: Int, val page: Int, val timestamp: Long)
            val candidates = listOf(
                ProgressCandidate(roomOffset, roomPage, roomTimestamp),
                ProgressCandidate(spOffset, spPage, spTimestamp),
                ProgressCandidate(safeRecord.textOffset, safeRecord.pageIndex, safeRecord.timestamp)
            )
            val timedCandidates = buildList {
                if (roomTimestamp > 0L && (roomOffset > 0 || roomPage > 0)) {
                    add(ProgressCandidate(roomOffset, roomPage, roomTimestamp))
                }
                if (spTimestamp > 0L) {
                    add(ProgressCandidate(spOffset, spPage, spTimestamp))
                }
                if (safeRecord.timestamp > 0L) {
                    add(ProgressCandidate(safeRecord.textOffset, safeRecord.pageIndex, safeRecord.timestamp))
                }
            }
            val best = if (timedCandidates.isNotEmpty()) {
                timedCandidates.maxBy { it.timestamp }
            } else {
                candidates.maxBy { it.offset }
            }

            val restoredOffset = best.offset
            state.savedTextOffset = restoredOffset
            state.currentWebViewPage = if (best.offset > 0 || best.page > 0 || best.timestamp > 0L) {
                best.page.coerceAtLeast(0)
            } else {
                0
            }
            state.hasProgressToPersist = best.offset > 0 || best.page > 0 || spTimestamp > 0L || safeRecord.timestamp > 0L
            if (safeRecord.totalPages > 0) {
                state.totalWebViewPages = safeRecord.totalPages
            }

            if (restoredOffset > 0) {
                state.pendingTargetOffset = restoredOffset
            } else {
                state.isRestoringProgress = false
            }
            state.isProgressLoaded = true
            Log.d("ReadingProgress", "RESTORE bookId=$sha1 offset=$restoredOffset page=${state.currentWebViewPage}/${state.totalWebViewPages} ts=${best.timestamp}")
        }
    }

    LaunchedEffect(mainText, state.isProgressLoaded, hasLoadError) {
        if (!anchorRefinedOnOpen &&
            initialOffsetExtra < 0 &&
            sha1.isNotEmpty() &&
            state.isProgressLoaded &&
            !hasLoadError &&
            mainText.isNotEmpty() &&
            state.savedTextOffset > 0
        ) {
            anchorRefinedOnOpen = true
            val lengthDiffers = loadedBookTotalChars > 0 && abs(loadedBookTotalChars - mainText.length) > 120
            if (lengthDiffers) {
                val anchor = ReadingPositionAnchorHelper.getLastAnchorSnippet(context, sha1)
                if (anchor.isNotBlank()) {
                    val resolved = ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
                        mainText = mainText,
                        expectedOffset = state.savedTextOffset,
                        totalChars = loadedBookTotalChars,
                        anchorSnippet = anchor
                    )
                    if (abs(resolved - state.savedTextOffset) > 12) {
                        state.savedTextOffset = resolved
                        state.pendingTargetOffset = resolved
                    }
                }
            }
        }
    }

    LaunchedEffect(state.savedTextOffset, sha1, state.currentWebViewPage, state.totalWebViewPages, hasLoadError) {
        if (!state.isRestoringProgress && !hasLoadError && sha1.isNotEmpty() && state.savedTextOffset >= 0) {
            delay(400)

            val totalChars = if (mainText.isNotEmpty()) {
                mainText.length
            } else {
                database.bookDao().getBookBySha1(sha1)?.totalCharacters ?: 0
            }
            val effectiveOffset = BookReadingStatus.computeEffectiveCharOffset(
                rawOffset = state.savedTextOffset,
                pageIndex = state.currentWebViewPage,
                totalPages = state.totalWebViewPages,
                totalChars = totalChars
            )
            if (effectiveOffset <= 0 && state.currentWebViewPage <= 0 && !state.hasProgressToPersist) {
                return@LaunchedEffect
            }

            val now = System.currentTimeMillis()
            val anchorSnippet = if (mainText.isNotEmpty()) {
                ReadingPositionAnchorHelper.extractSnippet(mainText, effectiveOffset)
            } else {
                ""
            }
            if (anchorSnippet.isNotBlank()) {
                ReadingPositionAnchorHelper.saveLastAnchorSnippet(context, sha1, anchorSnippet)
            }
            PositionHistoryManager.recordPoint(
                context = context,
                sha1 = sha1,
                charOffset = effectiveOffset,
                page = state.currentWebViewPage,
                totalChars = totalChars,
                anchorSnippet = anchorSnippet,
                reason = "read",
                timestamp = now
            )

            Log.d("ReadingProgress", "SAVE (debounce) bookId=$sha1 offset=$effectiveOffset (raw=${state.savedTextOffset}) page=${state.currentWebViewPage}/${state.totalWebViewPages} totalChars=$totalChars")
            database.bookDao().updateProgressAndPage(
                sha1 = sha1,
                charOffset = effectiveOffset,
                pageIndex = state.currentWebViewPage,
                totalChars = totalChars,
                timestamp = now
            )
            SafeProgressManager.getInstance(context).saveProgressWithTimestamp(
                bookId = sha1,
                pageIndex = state.currentWebViewPage,
                totalPages = state.totalWebViewPages,
                textOffset = effectiveOffset,
                timestamp = now
            )
            context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt("book_page_$sha1", state.currentWebViewPage)
                .putInt("book_total_pages_$sha1", state.totalWebViewPages)
                .putInt(SettingsManager.bookCharOffsetKey(sha1), effectiveOffset)
                .putLong("book_last_timestamp_$sha1", now)
                .apply()
            SafeProgressManager.getInstance(context).saveLastOpenedBookId(sha1)
            SettingsManager.setLastReadBookSha1(context, sha1)
            SyncSettingsManager.recordLastReadBook(context, sha1)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val latestSavedOffset by rememberUpdatedState(state.savedTextOffset)
    val latestWebViewPage by rememberUpdatedState(state.currentWebViewPage)
    val latestTotalPages by rememberUpdatedState(state.totalWebViewPages)
    val latestMainTextLength by rememberUpdatedState(mainText.length)
    val latestHasLoadError by rememberUpdatedState(hasLoadError)
    val latestHasProgressToPersist by rememberUpdatedState(state.hasProgressToPersist)

    DisposableEffect(lifecycleOwner, sha1) {
        var lastDispatchedOffset = -1
        var lastDispatchedPage = -1
        var lastDispatchedAt = 0L

        fun persistProgressAsync() {
            if (latestHasLoadError) return
            val rawOffsetToSave = latestSavedOffset
            val pageToSave = latestWebViewPage
            val totalToSave = latestTotalPages
            val textLengthSnapshot = latestMainTextLength
            val hadProgressSnapshot = latestHasProgressToPersist
            if (sha1.isNotEmpty() && rawOffsetToSave >= 0) {
                val quickEffectiveOffset = BookReadingStatus.computeEffectiveCharOffset(
                    rawOffset = rawOffsetToSave,
                    pageIndex = pageToSave,
                    totalPages = totalToSave,
                    totalChars = textLengthSnapshot
                )
                if (quickEffectiveOffset <= 0 && pageToSave <= 0 && !hadProgressSnapshot) {
                    return
                }
                val now = System.currentTimeMillis()
                if (quickEffectiveOffset == lastDispatchedOffset &&
                    pageToSave == lastDispatchedPage &&
                    now - lastDispatchedAt < 1500L
                ) {
                    return
                }
                lastDispatchedOffset = quickEffectiveOffset
                lastDispatchedPage = pageToSave
                lastDispatchedAt = now

                val appContext = context.applicationContext
                val suppressLastBook = (context as? BookReaderActivity)?.suppressLastBookRecord == true
                appContext.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putInt("book_page_$sha1", pageToSave)
                    .putInt("book_total_pages_$sha1", totalToSave)
                    .putInt(SettingsManager.bookCharOffsetKey(sha1), quickEffectiveOffset)
                    .putLong("book_last_timestamp_$sha1", now)
                    .apply()
                readerPersistenceScope.launch {
                    withContext(NonCancellable) {
                        runCatching {
                            val totalChars = if (textLengthSnapshot > 0) {
                                textLengthSnapshot
                            } else {
                                database.bookDao().getBookBySha1(sha1)?.totalCharacters ?: 0
                            }
                            val effectiveOffset = BookReadingStatus.computeEffectiveCharOffset(
                                rawOffset = rawOffsetToSave,
                                pageIndex = pageToSave,
                                totalPages = totalToSave,
                                totalChars = totalChars
                            )
                            if (effectiveOffset <= 0 && pageToSave <= 0 && !hadProgressSnapshot) return@runCatching

                            val cachedRaw = ReaderDocumentCache.getRawContent(sha1)
                            val anchorSnippet = if (!cachedRaw.isNullOrBlank()) {
                                ReadingPositionAnchorHelper.extractSnippet(cachedRaw, effectiveOffset)
                            } else {
                                ReadingPositionAnchorHelper.getLastAnchorSnippet(appContext, sha1)
                            }
                            if (anchorSnippet.isNotBlank()) {
                                ReadingPositionAnchorHelper.saveLastAnchorSnippet(appContext, sha1, anchorSnippet)
                            }
                            PositionHistoryManager.recordPoint(
                                context = appContext,
                                sha1 = sha1,
                                charOffset = effectiveOffset,
                                page = pageToSave,
                                totalChars = totalChars,
                                anchorSnippet = anchorSnippet,
                                reason = "read",
                                timestamp = now
                            )

                            database.bookDao().updateProgressAndPage(
                                sha1 = sha1,
                                charOffset = effectiveOffset,
                                pageIndex = pageToSave,
                                totalChars = totalChars,
                                timestamp = now
                            )
                            SafeProgressManager.getInstance(appContext).saveProgressWithTimestamp(
                                bookId = sha1,
                                pageIndex = pageToSave,
                                totalPages = totalToSave,
                                textOffset = effectiveOffset,
                                timestamp = now
                            )
                            appContext.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE).edit()
                                .putInt("book_page_$sha1", pageToSave)
                                .putInt("book_total_pages_$sha1", totalToSave)
                                .putInt(SettingsManager.bookCharOffsetKey(sha1), effectiveOffset)
                                .putLong("book_last_timestamp_$sha1", now)
                                .apply()
                            if (!suppressLastBook) {
                                SafeProgressManager.getInstance(appContext).saveLastOpenedBookIdSync(sha1)
                                SettingsManager.setLastReadBookSha1(appContext, sha1)
                                SyncSettingsManager.recordLastReadBook(appContext, sha1)
                                LauncherShortcutHelper.refresh(appContext)
                            }
                            ProgressSyncWorker.scheduleProgressSync(
                                context = appContext,
                                sha1 = sha1,
                                charOffset = effectiveOffset,
                                timestamp = now
                            )
                        }
                    }
                }
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                persistProgressAsync()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            persistProgressAsync()
        }
    }

    val activity = context as? BookReaderActivity
    DisposableEffect(state.webViewRef) {
        activity?.shouldInterceptVolumeKeys = { state.canTurnPageWithVolumeKey() }
        activity?.onNextPage = {
            state.webViewRef?.evaluateJavascript("window.nextPage();", null)
            if (SettingsManager.isHapticFeedbackEnabled(context)) state.triggerVibration(false)
        }
        activity?.onPrevPage = {
            state.webViewRef?.evaluateJavascript("window.prevPage();", null)
            if (SettingsManager.isHapticFeedbackEnabled(context)) state.triggerVibration(false)
        }
        onDispose {
            activity?.onNextPage = null
            activity?.onPrevPage = null
            activity?.shouldInterceptVolumeKeys = null
        }
    }
}
