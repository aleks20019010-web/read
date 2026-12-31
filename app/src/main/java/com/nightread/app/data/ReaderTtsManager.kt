package com.nightread.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.nightread.app.service.ReaderTtsMediaService
import com.nightread.app.service.TtsMediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class TtsVoiceOption(
    val name: String,
    val label: String,
    val localeTag: String,
    val isNetwork: Boolean
)

data class TtsSegment(
    val index: Int,
    val startOffset: Int,
    val endOffset: Int,
    val text: String,
    val spokenText: String = text
)

data class ReaderTtsState(
    val isActive: Boolean = false,
    val isInitializing: Boolean = false,
    val isReady: Boolean = false,
    val isPlaying: Boolean = false,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val voiceName: String = "",
    val currentSegmentIndex: Int = 0,
    val totalSegments: Int = 0,
    val currentSnippet: String = "",
    val currentCharOffset: Int = 0,
    val currentEndOffset: Int = 0,
    val sleepFadeVolume: Float = 1.0f,
    val stopAtChapterEnd: Boolean = false,
    val errorMessage: String? = null
)

class ReaderTtsManager(
    context: Context,
    private val onOffsetChanged: (Int) -> Unit = {},
    private val onChapterEndStopped: () -> Unit = {},
    private val onAudioBecomingNoisy: () -> Unit = {}
) : TtsMediaController {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(
        ReaderTtsState(
            speechRate = SettingsManager.getTtsSpeechRate(appContext),
            pitch = SettingsManager.getTtsPitch(appContext),
            voiceName = SettingsManager.getTtsVoiceName(appContext),
            stopAtChapterEnd = SettingsManager.isTtsStopAtChapterEndEnabled(appContext)
        )
    )
    val state: StateFlow<ReaderTtsState> = _state.asStateFlow()

    private var segments: List<TtsSegment> = emptyList()
    private var lastPreparedText: String = ""
    private var prepareGeneration: Long = 0L
    private var isReleased = false
    private var metaBookSha1: String = ""
    private var metaBookTitle: String = ""
    private var metaBookAuthor: String = ""
    private var chapterEndOffsets: List<Int> = emptyList()
    private var sleepFadeVolume: Float = 1.0f
    private var smartCleanupEnabled: Boolean = SettingsManager.isTtsSmartCleanupEnabled(appContext)
    private var pronunciationRulesSnapshot: List<TtsPronunciationRule> = TtsPronunciationManager.getRules(appContext)

    private val audioFocusController = TtsAudioFocusAndNoisyController(
        appContext = appContext,
        mainHandler = mainHandler,
        isReleased = { isReleased },
        isActive = { _state.value.isActive },
        isPlaying = { _state.value.isPlaying },
        onPause = { pause() },
        onPauseForTransientLoss = { pauseForTransientFocusLoss() },
        onResumeAfterTransientLoss = { resume() },
        onAudioBecomingNoisy = { onAudioBecomingNoisy() },
        onDuckVolumeRestored = { syncMediaNotification() }
    )

    private val engineController = TtsEngineController(
        appContext = appContext,
        mainHandler = mainHandler,
        isReleased = { isReleased },
        getState = { _state.value },
        getSegments = { segments },
        getChapterEndOffsets = { chapterEndOffsets },
        getSleepFadeVolume = { sleepFadeVolume },
        getDuckingVolumeScale = { audioFocusController.duckingVolumeScale },
        resolveSpokenText = { resolveSpokenText(it) },
        onStateUpdate = { updater -> _state.value = updater(_state.value) },
        onAutoPlayReady = { idx -> playAtIndex(idx) },
        onSegmentStarted = { idx, seg ->
            _state.value = _state.value.copy(
                isPlaying = true,
                currentSegmentIndex = idx,
                currentSnippet = seg.text,
                currentCharOffset = seg.startOffset,
                currentEndOffset = seg.endOffset
            )
            syncMediaNotification()
            onOffsetChanged(seg.startOffset)
        },
        onChapterBoundaryStopped = { idx, seg ->
            sleepFadeVolume = 1.0f
            audioFocusController.unregisterBecomingNoisyReceiver()
            audioFocusController.abandonAudioFocus()
            _state.value = _state.value.copy(
                isPlaying = false,
                currentSegmentIndex = idx,
                currentSnippet = seg.text,
                currentCharOffset = seg.startOffset,
                currentEndOffset = seg.endOffset,
                sleepFadeVolume = 1.0f
            )
            syncMediaNotification()
            onOffsetChanged(seg.startOffset)
            onChapterEndStopped()
        },
        onQueueFinished = { lastIdx ->
            sleepFadeVolume = 1.0f
            audioFocusController.unregisterBecomingNoisyReceiver()
            audioFocusController.abandonAudioFocus()
            _state.value = _state.value.copy(
                isPlaying = false,
                currentSegmentIndex = lastIdx,
                sleepFadeVolume = 1.0f
            )
            syncMediaNotification()
            if (_state.value.stopAtChapterEnd) {
                onChapterEndStopped()
            }
        },
        onSynthesisError = { message ->
            audioFocusController.unregisterBecomingNoisyReceiver()
            audioFocusController.abandonAudioFocus()
            _state.value = _state.value.copy(
                isPlaying = false,
                errorMessage = message
            )
            syncMediaNotification()
        }
    )

    fun setBookMetadata(sha1: String, title: String, author: String) {
        metaBookSha1 = sha1
        metaBookTitle = title
        metaBookAuthor = author
        if (_state.value.isActive) {
            syncMediaNotification()
        }
    }

    fun setChapterBoundaries(endOffsets: List<Int>) {
        chapterEndOffsets = endOffsets.filter { it > 0 }.distinct().sorted()
    }

    fun setSleepFadeVolume(volume: Float) {
        val clamped = volume.coerceIn(0.08f, 1.0f)
        if (abs(sleepFadeVolume - clamped) < 0.02f) return
        sleepFadeVolume = clamped
        _state.value = _state.value.copy(sleepFadeVolume = clamped)
    }

    fun toggleStopAtChapterEnd(): Boolean {
        val next = !_state.value.stopAtChapterEnd
        SettingsManager.setTtsStopAtChapterEndEnabled(appContext, next)
        _state.value = _state.value.copy(stopAtChapterEnd = next)
        return next
    }

    override fun onMediaPlay() {
        mainHandler.post { if (!isReleased) resume() }
    }

    override fun onMediaPause() {
        mainHandler.post { if (!isReleased) pause() }
    }

    override fun onMediaNext() {
        mainHandler.post { if (!isReleased) nextSentence() }
    }

    override fun onMediaPrev() {
        mainHandler.post { if (!isReleased) previousSentence() }
    }

    override fun onMediaStop() {
        mainHandler.post { if (!isReleased) stopAndClose() }
    }

    private fun syncMediaNotification() {
        val st = _state.value
        if (st.isActive) {
            ReaderTtsMediaService.registerController(this)
        }
        ReaderTtsMediaService.syncState(
            context = appContext,
            snapshot = ReaderTtsMediaService.TtsNotificationSnapshot(
                bookSha1 = metaBookSha1,
                bookTitle = metaBookTitle,
                bookAuthor = metaBookAuthor,
                snippet = st.currentSnippet,
                isActive = st.isActive,
                isPlaying = st.isPlaying,
                segmentIndex = st.currentSegmentIndex,
                totalSegments = st.totalSegments,
                speechRate = st.speechRate
            )
        )
    }

    fun prepareBook(mainText: String) {
        if (mainText == lastPreparedText && segments.isNotEmpty()) return
        lastPreparedText = mainText
        prepareGeneration++
        smartCleanupEnabled = SettingsManager.isTtsSmartCleanupEnabled(appContext)
        pronunciationRulesSnapshot = TtsPronunciationManager.getRules(appContext)
        val parsed = TtsTextSegmenter.parseSegments(mainText, pronunciationRulesSnapshot, smartCleanupEnabled, normalizeEagerly = false)
        applyPreparedSegments(parsed)
    }

    suspend fun prepareBookAsync(mainText: String) {
        if (mainText == lastPreparedText && segments.isNotEmpty()) return
        val gen = ++prepareGeneration
        val smart = SettingsManager.isTtsSmartCleanupEnabled(appContext)
        val rules = runCatching { TtsPronunciationManager.getRules(appContext) }.getOrDefault(emptyList())
        smartCleanupEnabled = smart
        pronunciationRulesSnapshot = rules
        val parsed = withContext(Dispatchers.Default) {
            TtsTextSegmenter.parseSegments(mainText, rules, smart, normalizeEagerly = false)
        }
        if (isReleased || gen != prepareGeneration) return
        lastPreparedText = mainText
        applyPreparedSegments(parsed)
    }

    private fun applyPreparedSegments(parsed: List<TtsSegment>) {
        segments = parsed
        engineController.setPreferredLocale(TtsTextSegmenter.detectLanguageLocale(parsed))
        val curIdx = _state.value.currentSegmentIndex.coerceIn(0, (parsed.size - 1).coerceAtLeast(0))
        _state.value = _state.value.copy(
            totalSegments = parsed.size,
            currentSegmentIndex = curIdx,
            currentSnippet = parsed.getOrNull(curIdx)?.text.orEmpty()
        )
        if (_state.value.isReady) {
            engineController.applyVoiceOrLanguage()
        }
    }

    fun startOrResumeFromOffset(offset: Int) {
        if (isReleased) return
        if (segments.isEmpty()) {
            _state.value = _state.value.copy(
                isActive = true,
                isPlaying = false,
                errorMessage = "Нет текста для озвучивания"
            )
            return
        }

        val targetIndex = TtsNavigationMath.findSegmentIndexForOffset(segments, offset)
        _state.value = _state.value.copy(
            isActive = true,
            errorMessage = null,
            currentSegmentIndex = targetIndex,
            totalSegments = segments.size,
            currentSnippet = segments[targetIndex].text,
            currentCharOffset = segments[targetIndex].startOffset,
            currentEndOffset = segments[targetIndex].endOffset
        )
        playAtIndex(targetIndex)
    }

    fun togglePlayPause(fallbackOffset: Int) {
        val current = _state.value
        when {
            current.isPlaying -> pause()
            current.isActive && segments.isNotEmpty() -> {
                playAtIndex(current.currentSegmentIndex.coerceIn(0, segments.lastIndex))
            }
            else -> startOrResumeFromOffset(fallbackOffset)
        }
    }

    fun pause() {
        audioFocusController.resetTransientAndDuckState()
        engineController.invalidateQueue()
        engineController.pendingAutoPlayIndex = null
        sleepFadeVolume = 1.0f
        engineController.stopEngineSafely()
        audioFocusController.unregisterBecomingNoisyReceiver()
        audioFocusController.abandonAudioFocus()
        _state.value = _state.value.copy(isPlaying = false, sleepFadeVolume = 1.0f)
        syncMediaNotification()
    }

    private fun pauseForTransientFocusLoss() {
        engineController.invalidateQueue()
        engineController.pendingAutoPlayIndex = null
        engineController.stopEngineSafely()
        audioFocusController.unregisterBecomingNoisyReceiver()
        _state.value = _state.value.copy(isPlaying = false)
        syncMediaNotification()
    }

    fun resume() {
        if (segments.isEmpty()) return
        audioFocusController.resetTransientAndDuckState()
        playAtIndex(_state.value.currentSegmentIndex.coerceIn(0, segments.lastIndex))
    }

    fun nextSentence() {
        if (segments.isEmpty()) return
        moveToSegment(
            (_state.value.currentSegmentIndex + 1).coerceAtMost(segments.lastIndex),
            syncWhenIdle = _state.value.isActive
        )
    }

    fun previousSentence() {
        if (segments.isEmpty()) return
        moveToSegment(
            (_state.value.currentSegmentIndex - 1).coerceAtLeast(0),
            syncWhenIdle = _state.value.isActive
        )
    }

    fun cycleSpeed(): Float {
        val current = _state.value.speechRate
        val presets = TtsVoiceCatalogHelper.SPEED_PRESETS
        val idx = presets.indexOfFirst { abs(it - current) < 0.05f }
        val nextSpeed = presets[(idx + 1) % presets.size]
        setSpeechRate(nextSpeed)
        return nextSpeed
    }

    fun setSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.75f, 2.0f)
        SettingsManager.setTtsSpeechRate(appContext, clamped)
        _state.value = _state.value.copy(speechRate = clamped)
        engineController.setSpeechRateSafely(clamped)
        syncMediaNotification()
        if (_state.value.isPlaying) {
            playAtIndex(_state.value.currentSegmentIndex)
        }
    }

    fun setVoiceName(voiceName: String) {
        val normalized = voiceName.trim()
        SettingsManager.setTtsVoiceName(appContext, normalized)
        _state.value = _state.value.copy(voiceName = normalized, errorMessage = null)
        if (engineController.hasEngine && _state.value.isReady) {
            engineController.applyVoiceOrLanguage()
            if (_state.value.isPlaying) {
                playAtIndex(_state.value.currentSegmentIndex)
            }
        }
    }

    fun jumpToSegmentIndex(targetIndex: Int) {
        if (segments.isEmpty()) return
        moveToSegment(targetIndex.coerceIn(0, segments.lastIndex), syncWhenIdle = true)
    }

    private fun moveToSegment(targetIndex: Int, syncWhenIdle: Boolean) {
        val seg = segments[targetIndex]
        _state.value = _state.value.copy(
            currentSegmentIndex = targetIndex,
            currentSnippet = seg.text,
            currentCharOffset = seg.startOffset,
            currentEndOffset = seg.endOffset,
            errorMessage = null
        )
        onOffsetChanged(seg.startOffset)
        if (_state.value.isPlaying || _state.value.isInitializing) {
            playAtIndex(targetIndex)
        } else if (syncWhenIdle) {
            syncMediaNotification()
        }
    }

    fun nextChapterOrBlock(chapterStartOffsets: List<Int>): Boolean {
        val target = TtsNavigationMath.resolveNextChapterOrBlock(
            segments = segments,
            chapterStartOffsets = chapterStartOffsets,
            currentCharOffset = _state.value.currentCharOffset,
            currentSegmentIndex = _state.value.currentSegmentIndex
        ) ?: return false
        jumpToSegmentIndex(target.segmentIndex)
        return target.isChapterJump
    }

    fun previousChapterOrBlock(chapterStartOffsets: List<Int>): Boolean {
        val target = TtsNavigationMath.resolvePreviousChapterOrBlock(
            segments = segments,
            chapterStartOffsets = chapterStartOffsets,
            currentCharOffset = _state.value.currentCharOffset,
            currentSegmentIndex = _state.value.currentSegmentIndex
        ) ?: return false
        jumpToSegmentIndex(target.segmentIndex)
        return target.isChapterJump
    }

    fun estimateRemainingMinutes(totalBookChars: Int): Int {
        return TtsNavigationMath.estimateRemainingMinutes(
            totalBookChars = totalBookChars,
            currentCharOffset = _state.value.currentCharOffset,
            speechRate = _state.value.speechRate
        )
    }

    fun syncSettingsFromPrefs() {
        val newRate = SettingsManager.getTtsSpeechRate(appContext)
        val newPitch = SettingsManager.getTtsPitch(appContext)
        val newVoice = SettingsManager.getTtsVoiceName(appContext)
        val newStopChapterEnd = SettingsManager.isTtsStopAtChapterEndEnabled(appContext)
        val newSmartCleanup = SettingsManager.isTtsSmartCleanupEnabled(appContext)
        val newRules = TtsPronunciationManager.getRules(appContext)

        val prev = _state.value
        val voiceOrToneChanged = abs(prev.speechRate - newRate) > 0.005f ||
            abs(prev.pitch - newPitch) > 0.005f ||
            prev.voiceName != newVoice
        val pronunciationChanged = smartCleanupEnabled != newSmartCleanup ||
            pronunciationRulesSnapshot != newRules

        if (!voiceOrToneChanged && prev.stopAtChapterEnd == newStopChapterEnd && !pronunciationChanged) {
            return
        }

        if (pronunciationChanged) {
            smartCleanupEnabled = newSmartCleanup
            pronunciationRulesSnapshot = newRules
        }

        _state.value = _state.value.copy(
            speechRate = newRate,
            pitch = newPitch,
            voiceName = newVoice,
            stopAtChapterEnd = newStopChapterEnd
        )

        if (engineController.hasEngine && _state.value.isReady) {
            if (voiceOrToneChanged) {
                engineController.setSpeechRateSafely(newRate)
                engineController.setPitchSafely(newPitch)
                if (prev.voiceName != newVoice) {
                    engineController.applyVoiceOrLanguage()
                }
            }
            if (_state.value.isPlaying && (voiceOrToneChanged || pronunciationChanged)) {
                playAtIndex(_state.value.currentSegmentIndex)
            }
        }
    }

    private fun resolveSpokenText(seg: TtsSegment): String {
        val raw = seg.text
        if (raw.isBlank()) return ""
        return runCatching {
            TtsPronunciationManager.normalizeForSpeech(
                displayText = raw,
                rules = pronunciationRulesSnapshot,
                isSmartCleanupEnabled = smartCleanupEnabled
            )
        }.getOrDefault(raw).ifBlank { raw }
    }

    fun stopAndClose() {
        audioFocusController.resetTransientAndDuckState()
        engineController.invalidateQueue()
        engineController.pendingAutoPlayIndex = null
        sleepFadeVolume = 1.0f
        engineController.stopEngineSafely()
        audioFocusController.unregisterBecomingNoisyReceiver()
        audioFocusController.abandonAudioFocus()
        _state.value = _state.value.copy(
            isActive = false,
            isInitializing = false,
            isPlaying = false,
            sleepFadeVolume = 1.0f,
            errorMessage = null
        )
        syncMediaNotification()
    }

    fun release() {
        isReleased = true
        audioFocusController.resetTransientAndDuckState()
        engineController.invalidateQueue()
        engineController.pendingAutoPlayIndex = null
        sleepFadeVolume = 1.0f
        engineController.shutdownAndClear()
        audioFocusController.unregisterBecomingNoisyReceiver()
        audioFocusController.abandonAudioFocus()
        val wasActiveController = ReaderTtsMediaService.unregisterController(this)
        _state.value = ReaderTtsState(
            speechRate = _state.value.speechRate,
            pitch = _state.value.pitch,
            voiceName = _state.value.voiceName,
            stopAtChapterEnd = _state.value.stopAtChapterEnd
        )
        if (wasActiveController) {
            syncMediaNotification()
        }
    }

    private fun playAtIndex(index: Int) {
        if (isReleased || segments.isEmpty()) return
        val safeIdx = index.coerceIn(0, segments.lastIndex)
        val segment = segments[safeIdx]

        if (!engineController.hasEngine) {
            engineController.pendingAutoPlayIndex = safeIdx
            engineController.initTts()
            return
        }
        if (!_state.value.isReady) {
            engineController.pendingAutoPlayIndex = safeIdx
            _state.value = _state.value.copy(isInitializing = true)
            return
        }

        if (!audioFocusController.requestAudioFocus()) {
            _state.value = _state.value.copy(
                isPlaying = false,
                errorMessage = "Не удалось получить аудиофокус"
            )
            return
        }

        engineController.setSpeechRateSafely(_state.value.speechRate)
        engineController.setPitchSafely(_state.value.pitch)

        audioFocusController.clearTransientFocusLoss()
        val generation = engineController.invalidateQueue()
        audioFocusController.registerBecomingNoisyReceiver()

        val ok = engineController.enqueueSegment(safeIdx, generation, TextToSpeech.QUEUE_FLUSH)
        if (ok) {
            _state.value = _state.value.copy(
                isActive = true,
                isInitializing = false,
                isPlaying = true,
                currentSegmentIndex = safeIdx,
                totalSegments = segments.size,
                currentSnippet = segment.text,
                currentCharOffset = segment.startOffset,
                currentEndOffset = segment.endOffset,
                errorMessage = null
            )
            syncMediaNotification()
            engineController.maybeEnqueueLookahead(safeIdx, generation)
        } else {
            engineController.invalidateQueue()
            audioFocusController.unregisterBecomingNoisyReceiver()
            audioFocusController.abandonAudioFocus()
            _state.value = _state.value.copy(
                isPlaying = false,
                errorMessage = "Ошибка синтеза речи"
            )
            syncMediaNotification()
        }
    }

    companion object {
        fun formatSpeedLabel(rate: Float): String = TtsVoiceCatalogHelper.formatSpeedLabel(rate)

        fun formatPitchLabel(pitch: Float): String = TtsVoiceCatalogHelper.formatPitchLabel(pitch)

        fun getCachedVoices(): List<TtsVoiceOption> = TtsVoiceCatalogHelper.getCachedVoices()

        fun loadAvailableVoices(context: Context, onLoaded: (List<TtsVoiceOption>) -> Unit) {
            TtsVoiceCatalogHelper.loadAvailableVoices(context, onLoaded)
        }

        fun parseSegments(
            mainText: String,
            rules: List<TtsPronunciationRule> = emptyList(),
            smartCleanupEnabled: Boolean = true,
            normalizeEagerly: Boolean = false
        ): List<TtsSegment> = TtsTextSegmenter.parseSegments(
            mainText = mainText,
            rules = rules,
            smartCleanupEnabled = smartCleanupEnabled,
            normalizeEagerly = normalizeEagerly
        )
    }
}
