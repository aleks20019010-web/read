package com.nightread.app.ui.reader

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.View
import android.view.WindowManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Timer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nightread.app.data.NoteColorHelper
import com.nightread.app.data.NoteEntity
import com.nightread.app.data.ReaderDocumentCache
import com.nightread.app.data.ReaderTtsManager
import com.nightread.app.data.ReaderTtsState
import com.nightread.app.data.SettingsManager
import com.nightread.app.ui.BookReaderActivity
import com.nightread.app.ui.BrightnessHelper
import com.nightread.app.ui.ThemeType
import com.nightread.app.ui.customlayout.ReaderChapterExtractor
import com.nightread.app.ui.customlayout.ReaderSearchEngine
import com.nightread.app.ui.customlayout.ReaderWebViewPaginator
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

internal fun buildNoteHighlightsJson(bookNotes: List<NoteEntity>): String {
    val arr = JSONArray()
    bookNotes.forEach { note ->
        val q = note.selectedText.trim()
        if (q.length >= 2) {
            val c = NoteColorHelper.normalizeColor(note.color)
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            arr.put(
                JSONObject().apply {
                    put("id", note.id)
                    put("offset", note.charOffset)
                    put("text", q)
                    put("bg", "rgba($r,$g,$b,0.24)")
                    put("border", "rgba($r,$g,$b,0.72)")
                }
            )
        }
    }
    return arr.toString()
}

@Composable
internal fun rememberReaderTtsManager(state: ReaderSessionState): ReaderTtsManager {
    val context = state.context
    val ttsManager = remember(context) {
        ReaderTtsManager(
            context = context,
            onOffsetChanged = { newOffset ->
                if (newOffset >= 0) {
                    state.savedTextOffset = newOffset
                    (context as? BookReaderActivity)?.currentCharOffset = newOffset
                }
            },
            onChapterEndStopped = {
                state.showGestureIndicator("Озвучка остановлена в конце главы", Icons.Filled.Headphones)
            },
            onAudioBecomingNoisy = {
                state.showGestureIndicator("Наушники отключены — пауза", Icons.Filled.Headphones)
            }
        )
    }
    state.ttsManager = ttsManager
    return ttsManager
}

@Composable
internal fun ReaderSettingsAndUiEffects(
    state: ReaderSessionState,
    view: View,
    sha1: String,
    bookTitle: String,
    authorAndChapter: String,
    mainText: String,
    hasLoadError: Boolean,
    ttsManager: ReaderTtsManager,
    ttsState: ReaderTtsState
) {
    val context = state.context
    val searchEngine = remember(mainText) { ReaderSearchEngine(mainText) }

    LaunchedEffect(Unit) {
        SettingsManager.settingsChanged.collect {
            state.reloadGeneralSettings()
        }
    }
    LaunchedEffect(Unit) {
        SettingsManager.ttsSettingsChanged.collect {
            state.reloadTtsSettings()
            state.ttsSettingsVersion++
        }
    }
    LaunchedEffect(Unit) {
        SettingsManager.autoScrollSettingsChanged.collect {
            state.reloadAutoScrollSettings()
            state.autoScrollSettingsVersion++
        }
    }

    LaunchedEffect(state.isAutoScrollEnabled) {
        if (state.isAutoScrollEnabled) {
            state.isAutoScrollPaused = false
            state.autoScrollProgress = 0f
        } else {
            state.autoScrollProgress = 0f
        }
    }

    LaunchedEffect(state.isDistractionFreeSaved) {
        if (state.isDistractionFreeMode != state.isDistractionFreeSaved) {
            state.isDistractionFreeMode = state.isDistractionFreeSaved
            if (state.isDistractionFreeSaved) {
                state.isHideBars = true
            }
        }
    }

    LaunchedEffect(state.showGestureIndicatorTime) {
        if (state.showGestureIndicatorTime > 0L) {
            delay(1500L)
            state.gestureIndicatorText = null
        }
    }

    LaunchedEffect(mainText) {
        ttsManager.prepareBookAsync(mainText)
    }
    LaunchedEffect(sha1, bookTitle, authorAndChapter) {
        ttsManager.setBookMetadata(sha1 = sha1, title = bookTitle, author = authorAndChapter)
    }
    LaunchedEffect(state.ttsSettingsVersion, ttsManager) {
        ttsManager.syncSettingsFromPrefs()
    }
    DisposableEffect(ttsManager) {
        onDispose {
            ttsManager.release()
        }
    }

    val fragmentActivity = state.fragmentActivity
    LaunchedEffect(fragmentActivity) {
        if (fragmentActivity is BookReaderActivity) {
            fragmentActivity.navigationEvents.collect { offset ->
                state.recordJumpOriginIfSignificant(offset)
                state.pendingTargetOffset = offset
            }
        }
    }

    LaunchedEffect(state.currentBrightness, state.isAutoBrightnessEnabled) {
        (context as? Activity)?.let { act ->
            if (state.isAutoBrightnessEnabled) {
                act.window.attributes = act.window.attributes.apply {
                    screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            } else {
                BrightnessHelper.setBrightness(act, state.currentBrightness)
            }
        }
    }

    val window = (context as? Activity)?.window
    val themeType = state.themeType
    val isFullScreenCleanMode = state.isFullScreenCleanMode
    DisposableEffect(window, themeType, isFullScreenCleanMode) {
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val insetsController = WindowCompat.getInsetsController(window, view)
            val isDarkTheme = themeType == ThemeType.NIGHT
            insetsController.isAppearanceLightStatusBars = !isDarkTheme
            insetsController.isAppearanceLightNavigationBars = !isDarkTheme
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            if (isFullScreenCleanMode) {
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
                insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (window != null) {
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(mainText, sha1, hasLoadError) {
        if (mainText.isNotEmpty() && !hasLoadError) {
            val cachedChapters = ReaderDocumentCache.getChapters(sha1)
            if (cachedChapters != null) {
                state.chapters = cachedChapters
            } else {
                val parsed = ReaderChapterExtractor.parseChapters(mainText)
                if (sha1.isNotEmpty()) {
                    ReaderDocumentCache.putChapters(sha1, parsed)
                }
                state.chapters = parsed
            }
        } else {
            state.chapters = emptyList()
        }
    }

    LaunchedEffect(state.chapters) {
        ttsManager.setChapterBoundaries(state.chapters.map { it.endOffset })
    }

    LaunchedEffect(state.isSearchMode, state.searchQuery, mainText) {
        if (!state.isSearchMode) {
            state.isSearching = false
            state.webViewRef?.evaluateJavascript("window.clearSearchHighlight && window.clearSearchHighlight();", null)
            return@LaunchedEffect
        }
        val trimmed = state.searchQuery.trim()
        if (trimmed.isEmpty()) {
            state.searchResults = emptyList()
            state.currentSearchIndex = -1
            state.isSearching = false
            state.webViewRef?.evaluateJavascript("window.clearSearchHighlight && window.clearSearchHighlight();", null)
            return@LaunchedEffect
        }
        state.isSearching = true
        delay(180L)
        val results = searchEngine.search(trimmed)
        state.searchResults = results
        state.isSearching = false
        if (results.isNotEmpty()) {
            val currentOffset = state.savedTextOffset
            var nearestIndex = 0
            for (i in results.indices) {
                if (results[i].sourceStartOffset >= currentOffset) {
                    nearestIndex = i
                    break
                }
            }
            state.jumpToSearchMatchAt(nearestIndex, results)
        } else {
            state.currentSearchIndex = -1
            state.webViewRef?.evaluateJavascript("window.clearSearchHighlight && window.clearSearchHighlight();", null)
        }
    }

    LaunchedEffect(state.isSilentModeEnabled, state.webViewRef) {
        try {
            view.isSoundEffectsEnabled = !state.isSilentModeEnabled
            state.webViewRef?.isSoundEffectsEnabled = !state.isSilentModeEnabled
        } catch (_: Exception) {
        }
    }

    LaunchedEffect(state.webViewRef, state.isProgressLoaded, state.ttsHighlightColor, state.themeType) {
        val wv = state.webViewRef ?: return@LaunchedEffect
        if (!state.isProgressLoaded) return@LaunchedEffect
        val isDarkNow = state.themeType == ThemeType.NIGHT
        val (bgRgba, outlineRgba) = ReaderWebViewPaginator.resolveTtsHighlightColors(state.ttsHighlightColor, isDarkNow)
        val escapedBg = JSONObject.quote(bgRgba)
        val escapedOutline = JSONObject.quote(outlineRgba)
        wv.evaluateJavascript(
            "window.setTtsHighlightStyle && window.setTtsHighlightStyle($escapedBg, $escapedOutline);",
            null
        )
    }

    LaunchedEffect(
        state.webViewRef,
        state.isProgressLoaded,
        state.isTtsHighlightEnabled,
        ttsState.isActive,
        ttsState.currentSegmentIndex,
        ttsState.currentCharOffset,
        ttsState.currentSnippet
    ) {
        val wv = state.webViewRef ?: return@LaunchedEffect
        if (!state.isProgressLoaded) return@LaunchedEffect
        if (ttsState.isActive && state.isTtsHighlightEnabled && ttsState.currentSnippet.isNotBlank()) {
            val escapedSnippet = JSONObject.quote(ttsState.currentSnippet)
            val targetOffset = ttsState.currentCharOffset
            wv.evaluateJavascript(
                "window.highlightTtsSegment ? window.highlightTtsSegment($escapedSnippet, $targetOffset) : false;"
            ) { result ->
                if (result == "false" || result == "null") {
                    state.pendingTargetOffset = targetOffset
                }
            }
        } else {
            wv.evaluateJavascript("window.clearTtsHighlight && window.clearTtsHighlight();", null)
        }
    }

    DisposableEffect(state.webViewRef) {
        onDispose {
            state.webViewRef?.evaluateJavascript("window.clearTtsHighlight && window.clearTtsHighlight();", null)
        }
    }
}

@Composable
internal fun ReaderAutoScrollAndSleepEffects(
    state: ReaderSessionState,
    ttsManager: ReaderTtsManager,
    ttsState: ReaderTtsState
) {
    val context = state.context

    LaunchedEffect(ttsState.isPlaying) {
        if (ttsState.isPlaying && state.isAutoScrollEnabled && !state.isAutoScrollPaused) {
            state.isAutoScrollPaused = true
        }
    }

    LaunchedEffect(
        state.isAutoScrollEnabled,
        state.isAutoScrollPaused,
        state.autoScrollSecondsPerPage,
        state.currentWebViewPage,
        state.totalWebViewPages,
        ttsState.isPlaying,
        ttsState.isActive,
        state.isSearchMode,
        state.isProgressLoaded
    ) {
        val shouldRun = state.isAutoScrollEnabled &&
            !state.isAutoScrollPaused &&
            !ttsState.isPlaying &&
            !ttsState.isActive &&
            !state.isSearchMode &&
            state.isProgressLoaded &&
            state.totalWebViewPages > 1

        if (!shouldRun) {
            if (state.isAutoScrollEnabled && state.totalWebViewPages > 1 && state.currentWebViewPage >= state.totalWebViewPages - 1) {
                state.autoScrollProgress = 1f
            } else if (!state.isAutoScrollEnabled) {
                state.autoScrollProgress = 0f
            }
            return@LaunchedEffect
        }

        if (state.currentWebViewPage >= state.totalWebViewPages - 1) {
            state.isAutoScrollPaused = true
            state.autoScrollProgress = 1f
            return@LaunchedEffect
        }

        state.autoScrollProgress = 0f
        val durationMs = (state.autoScrollSecondsPerPage.coerceIn(5, 90) * 1000L)
        val tickMs = 50L
        var elapsedMs = 0L
        while (elapsedMs < durationMs) {
            delay(tickMs)
            elapsedMs += tickMs
            state.autoScrollProgress = (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        }
        state.autoScrollProgress = 0f
        state.webViewRef?.evaluateJavascript("if (window.nextPage) { window.nextPage(); }", null)
    }

    val awakeLifecycleOwner = LocalLifecycleOwner.current
    var isReaderResumed by remember(awakeLifecycleOwner) {
        mutableStateOf(awakeLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(awakeLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isReaderResumed = true
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY -> isReaderResumed = false
                else -> Unit
            }
        }
        awakeLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            awakeLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(
        isReaderResumed,
        state.isSilentModeEnabled,
        state.isAutoScrollEnabled,
        state.isAutoScrollPaused,
        state.currentWebViewPage,
        ttsState.isPlaying
    ) {
        val act = context as? Activity
        if (!isReaderResumed) {
            try {
                act?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } catch (_: Exception) {}
            return@LaunchedEffect
        }
        val keepAwake = state.isSilentModeEnabled || (state.isAutoScrollEnabled && !state.isAutoScrollPaused)
        if (!keepAwake) {
            try {
                act?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } catch (_: Exception) {}
            return@LaunchedEffect
        }
        try {
            act?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {}
        if (!state.isSilentModeEnabled || ttsState.isPlaying) {
            return@LaunchedEffect
        }
        delay(4 * 60 * 1000L)
        if (!awakeLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return@LaunchedEffect
        }
        state.triggerVibration(true)
        while (true) {
            delay(60 * 1000L)
            if (!awakeLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                return@LaunchedEffect
            }
            state.triggerVibration(true)
        }
    }

    LaunchedEffect(state.isSleepTimerEnabled, state.sleepTimerDuration, state.sleepTimerResetNonce) {
        if (state.isSleepTimerEnabled) {
            state.sleepTimerRemaining = state.sleepTimerDuration * 60 * 1000L
            while (state.sleepTimerRemaining > 0 && state.isSleepTimerEnabled) {
                delay(1000L)
                state.sleepTimerRemaining = (state.sleepTimerRemaining - 1000L).coerceAtLeast(0L)
            }
            if (state.isSleepTimerEnabled && state.sleepTimerRemaining <= 0) {
                val wasTtsPlaying = ttsManager.state.value.isPlaying
                val wasAutoScrolling = state.isAutoScrollEnabled && !state.isAutoScrollPaused
                ttsManager.pause()
                ttsManager.setSleepFadeVolume(1.0f)
                if (state.isAutoScrollEnabled) {
                    state.isAutoScrollPaused = true
                }
                SettingsManager.setSleepTimerEnabled(context, false)
                state.isSleepTimerEnabled = false
                val msg = when {
                    wasTtsPlaying -> "Таймер сна: озвучка на паузе"
                    wasAutoScrolling -> "Таймер сна: автолистание на паузе"
                    else -> "Таймер сна завершён"
                }
                state.showGestureIndicator(msg, Icons.Filled.Timer)
            }
        } else {
            state.sleepTimerRemaining = 0L
            ttsManager.setSleepFadeVolume(1.0f)
        }
    }

    LaunchedEffect(
        state.isSleepTimerEnabled,
        state.isTtsFadeOutEnabled,
        state.sleepTimerRemaining,
        state.sleepTimerDuration,
        ttsState.isPlaying
    ) {
        if (!state.isSleepTimerEnabled || !state.isTtsFadeOutEnabled || !ttsState.isPlaying || state.sleepTimerRemaining <= 0L) {
            ttsManager.setSleepFadeVolume(1.0f)
            return@LaunchedEffect
        }
        val totalMs = (state.sleepTimerDuration.coerceAtLeast(1) * 60_000L)
        val fadeWindowMs = minOf(60_000L, (totalMs * 0.25f).toLong().coerceAtLeast(10_000L))
        if (state.sleepTimerRemaining <= fadeWindowMs) {
            val scale = (state.sleepTimerRemaining.toFloat() / fadeWindowMs.toFloat()).coerceIn(0.08f, 1.0f)
            ttsManager.setSleepFadeVolume(scale)
        } else {
            ttsManager.setSleepFadeVolume(1.0f)
        }
    }

    DisposableEffect(state.isSleepTimerEnabled, state.isShakeToExtendEnabled) {
        if (!state.isSleepTimerEnabled || !state.isShakeToExtendEnabled) {
            onDispose { }
        } else {
            val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            var lastShakeAt = 0L
            val shakeListener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    if (event == null || event.values.size < 3 || state.sleepTimerRemaining <= 0L) return
                    val gx = event.values[0] / SensorManager.GRAVITY_EARTH
                    val gy = event.values[1] / SensorManager.GRAVITY_EARTH
                    val gz = event.values[2] / SensorManager.GRAVITY_EARTH
                    val gForce = sqrt(gx * gx + gy * gy + gz * gz)
                    val now = System.currentTimeMillis()
                    if (gForce > 2.35f && now - lastShakeAt > 3000L) {
                        lastShakeAt = now
                        state.sleepTimerRemaining += 10 * 60 * 1000L
                        state.triggerVibration(false)
                        state.showGestureIndicator("Таймер продлён: +10 мин", Icons.Filled.Timer)
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            if (accelerometer != null) {
                sensorManager.registerListener(shakeListener, accelerometer, SensorManager.SENSOR_DELAY_UI)
            }
            onDispose {
                sensorManager?.unregisterListener(shakeListener)
            }
        }
    }
}
