package com.nightread.app.data

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nightread.app.service.ReaderTtsMediaService
import com.nightread.app.service.TtsMediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

    private var tts: TextToSpeech? = null
    private var segments: List<TtsSegment> = emptyList()
    private var lastPreparedText: String = ""
    private var prepareGeneration: Long = 0L
    private var preferredLocale: Locale = Locale("ru", "RU")
    private var playbackGeneration: Long = 0L
    private val queuedUtteranceMap = ConcurrentHashMap<String, Pair<Long, Int>>()
    private var highestQueuedSegmentIndex: Int = -1
    private var pendingAutoPlayIndex: Int? = null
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
        if (kotlin.math.abs(sleepFadeVolume - clamped) < 0.02f) return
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
        mainHandler.post {
            if (!isReleased) resume()
        }
    }

    override fun onMediaPause() {
        mainHandler.post {
            if (!isReleased) pause()
        }
    }

    override fun onMediaNext() {
        mainHandler.post {
            if (!isReleased) nextSentence()
        }
    }

    override fun onMediaPrev() {
        mainHandler.post {
            if (!isReleased) previousSentence()
        }
    }

    override fun onMediaStop() {
        mainHandler.post {
            if (!isReleased) stopAndClose()
        }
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
        preferredLocale = TtsTextSegmenter.detectLanguageLocale(parsed)
        val curIdx = _state.value.currentSegmentIndex.coerceIn(0, (parsed.size - 1).coerceAtLeast(0))
        _state.value = _state.value.copy(
            totalSegments = parsed.size,
            currentSegmentIndex = curIdx,
            currentSnippet = parsed.getOrNull(curIdx)?.text.orEmpty()
        )
        if (_state.value.isReady) {
            applyVoiceOrLanguage()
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
                val idx = current.currentSegmentIndex.coerceIn(0, segments.lastIndex)
                playAtIndex(idx)
            }
            else -> startOrResumeFromOffset(fallbackOffset)
        }
    }

    fun pause() {
        audioFocusController.resetTransientAndDuckState()
        invalidateQueue()
        pendingAutoPlayIndex = null
        sleepFadeVolume = 1.0f
        runCatching { tts?.stop() }
        audioFocusController.unregisterBecomingNoisyReceiver()
        audioFocusController.abandonAudioFocus()
        _state.value = _state.value.copy(isPlaying = false, sleepFadeVolume = 1.0f)
        syncMediaNotification()
    }

    private fun pauseForTransientFocusLoss() {
        invalidateQueue()
        pendingAutoPlayIndex = null
        runCatching { tts?.stop() }
        audioFocusController.unregisterBecomingNoisyReceiver()
        _state.value = _state.value.copy(isPlaying = false)
        syncMediaNotification()
    }

    fun resume() {
        if (segments.isEmpty()) return
        audioFocusController.resetTransientAndDuckState()
        val idx = _state.value.currentSegmentIndex.coerceIn(0, segments.lastIndex)
        playAtIndex(idx)
    }

    fun nextSentence() {
        if (segments.isEmpty()) return
        val nextIdx = (_state.value.currentSegmentIndex + 1).coerceAtMost(segments.lastIndex)
        moveToSegment(nextIdx, syncWhenIdle = false)
    }

    fun previousSentence() {
        if (segments.isEmpty()) return
        val prevIdx = (_state.value.currentSegmentIndex - 1).coerceAtLeast(0)
        moveToSegment(prevIdx, syncWhenIdle = false)
    }

    fun cycleSpeed(): Float {
        val current = _state.value.speechRate
        val presets = TtsVoiceCatalogHelper.SPEED_PRESETS
        val idx = presets.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
        val nextSpeed = presets[(idx + 1) % presets.size]
        setSpeechRate(nextSpeed)
        return nextSpeed
    }

    fun setSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.75f, 2.0f)
        SettingsManager.setTtsSpeechRate(appContext, clamped)
        _state.value = _state.value.copy(speechRate = clamped)
        runCatching { tts?.setSpeechRate(clamped) }
        syncMediaNotification()
        if (_state.value.isPlaying) {
            playAtIndex(_state.value.currentSegmentIndex)
        }
    }

    fun setVoiceName(voiceName: String) {
        val normalized = voiceName.trim()
        SettingsManager.setTtsVoiceName(appContext, normalized)
        _state.value = _state.value.copy(voiceName = normalized, errorMessage = null)
        if (tts != null && _state.value.isReady) {
            applyVoiceOrLanguage()
            if (_state.value.isPlaying) {
                playAtIndex(_state.value.currentSegmentIndex)
            }
        }
    }

    fun jumpToSegmentIndex(targetIndex: Int) {
        if (segments.isEmpty()) return
        val safeIdx = targetIndex.coerceIn(0, segments.lastIndex)
        moveToSegment(safeIdx, syncWhenIdle = true)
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
        val voiceOrToneChanged = kotlin.math.abs(prev.speechRate - newRate) > 0.005f ||
            kotlin.math.abs(prev.pitch - newPitch) > 0.005f ||
            prev.voiceName != newVoice
        val pronunciationChanged = smartCleanupEnabled != newSmartCleanup ||
            pronunciationRulesSnapshot != newRules

        if (!voiceOrToneChanged && prev.stopAtChapterEnd == newStopChapterEnd && !pronunciationChanged) {
            return
        }

        if (pronunciationChanged) {
            smartCleanupEnabled = newSmartCleanup
            pronunciationRulesSnapshot = newRules
            refreshPronunciation()
        }

        _state.value = _state.value.copy(
            speechRate = newRate,
            pitch = newPitch,
            voiceName = newVoice,
            stopAtChapterEnd = newStopChapterEnd
        )

        val engine = tts
        if (engine != null && _state.value.isReady) {
            if (voiceOrToneChanged) {
                runCatching { engine.setSpeechRate(newRate) }
                runCatching { engine.setPitch(newPitch) }
                if (prev.voiceName != newVoice) {
                    applyVoiceOrLanguage()
                }
            }
            if (_state.value.isPlaying && (voiceOrToneChanged || pronunciationChanged)) {
                playAtIndex(_state.value.currentSegmentIndex)
            }
        }
    }

    private fun refreshPronunciation() {
        // Spoken text is now normalized lazily right before enqueueing each utterance,
        // so updating pronunciationRulesSnapshot / smartCleanupEnabled takes effect immediately
        // without re-running regexes over the entire book on the main thread.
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
        invalidateQueue()
        pendingAutoPlayIndex = null
        sleepFadeVolume = 1.0f
        runCatching { tts?.stop() }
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
        invalidateQueue()
        pendingAutoPlayIndex = null
        sleepFadeVolume = 1.0f
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        audioFocusController.unregisterBecomingNoisyReceiver()
        audioFocusController.abandonAudioFocus()
        ReaderTtsMediaService.unregisterController(this)
        _state.value = ReaderTtsState(
            speechRate = _state.value.speechRate,
            pitch = _state.value.pitch,
            voiceName = _state.value.voiceName,
            stopAtChapterEnd = _state.value.stopAtChapterEnd
        )
        syncMediaNotification()
    }

    private fun invalidateQueue(): Long {
        playbackGeneration++
        queuedUtteranceMap.clear()
        highestQueuedSegmentIndex = -1
        return playbackGeneration
    }

    private fun buildUtteranceParams(): Bundle {
        val effectiveVolume = (sleepFadeVolume * audioFocusController.duckingVolumeScale).coerceIn(0.08f, 1.0f)
        return Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, effectiveVolume)
        }
    }

    private fun enqueueSegment(index: Int, generation: Long, queueMode: Int): Boolean {
        if (isReleased || generation != playbackGeneration) return false
        val engine = tts ?: return false
        val seg = segments.getOrNull(index) ?: return false
        val spoken = resolveSpokenText(seg)
        if (spoken.isBlank()) return false

        val token = "tts_${generation}_${index}_${UUID.randomUUID()}"
        queuedUtteranceMap[token] = generation to index
        val result = runCatching {
            engine.speak(spoken, queueMode, buildUtteranceParams(), token)
        }.getOrDefault(TextToSpeech.ERROR)
        return if (result == TextToSpeech.SUCCESS) {
            if (index > highestQueuedSegmentIndex) {
                highestQueuedSegmentIndex = index
            }
            true
        } else {
            queuedUtteranceMap.remove(token)
            false
        }
    }

    private fun maybeEnqueueLookahead(activeIdx: Int, generation: Long) {
        if (isReleased || generation != playbackGeneration) return
        val nextIdx = activeIdx + 1
        if (nextIdx >= segments.size) return
        if (highestQueuedSegmentIndex >= nextIdx) return
        if (_state.value.stopAtChapterEnd &&
            TtsNavigationMath.isChapterBoundaryCrossed(chapterEndOffsets, segments, activeIdx, nextIdx)
        ) {
            return
        }
        enqueueSegment(nextIdx, generation, TextToSpeech.QUEUE_ADD)
    }

    private fun playAtIndex(index: Int) {
        if (isReleased || segments.isEmpty()) return
        val safeIdx = index.coerceIn(0, segments.lastIndex)
        val segment = segments[safeIdx]

        if (tts == null) {
            pendingAutoPlayIndex = safeIdx
            initTts()
            return
        }
        if (!_state.value.isReady) {
            pendingAutoPlayIndex = safeIdx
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

        val engine = tts ?: return
        runCatching { engine.setSpeechRate(_state.value.speechRate) }
        runCatching { engine.setPitch(_state.value.pitch) }

        audioFocusController.clearTransientFocusLoss()
        val generation = invalidateQueue()
        audioFocusController.registerBecomingNoisyReceiver()

        val ok = enqueueSegment(safeIdx, generation, TextToSpeech.QUEUE_FLUSH)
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
            maybeEnqueueLookahead(safeIdx, generation)
        } else {
            invalidateQueue()
            audioFocusController.unregisterBecomingNoisyReceiver()
            audioFocusController.abandonAudioFocus()
            _state.value = _state.value.copy(
                isPlaying = false,
                errorMessage = "Ошибка синтеза речи"
            )
            syncMediaNotification()
        }
    }

    private fun initTts() {
        if (_state.value.isInitializing || tts != null) return
        _state.value = _state.value.copy(
            isInitializing = true,
            isReady = false,
            errorMessage = null
        )

        tts = TextToSpeech(appContext) { status ->
            mainHandler.post {
                if (isReleased) return@post
                if (status == TextToSpeech.SUCCESS) {
                    tts?.let { TtsVoiceCatalogHelper.cacheVoicesFromEngine(it) }
                    applyVoiceOrLanguage()
                    tts?.setSpeechRate(_state.value.speechRate)
                    tts?.setPitch(_state.value.pitch)
                    attachUtteranceListener()
                    _state.value = _state.value.copy(
                        isInitializing = false,
                        isReady = true,
                        errorMessage = null
                    )
                    val queuedIdx = pendingAutoPlayIndex
                    pendingAutoPlayIndex = null
                    if (queuedIdx != null && _state.value.isActive) {
                        playAtIndex(queuedIdx)
                    }
                } else {
                    pendingAutoPlayIndex = null
                    _state.value = _state.value.copy(
                        isInitializing = false,
                        isReady = false,
                        isPlaying = false,
                        errorMessage = "Голосовой движок TTS недоступен на устройстве"
                    )
                }
            }
        }
    }

    private fun applyVoiceOrLanguage() {
        val engine = tts ?: return
        val desiredVoice = _state.value.voiceName
        if (desiredVoice.isNotBlank()) {
            val matched = runCatching {
                engine.voices?.firstOrNull { it.name == desiredVoice }
            }.getOrNull()
            if (matched != null) {
                val setOk = runCatching { engine.setVoice(matched) }.getOrDefault(TextToSpeech.ERROR)
                if (setOk == TextToSpeech.SUCCESS) return
            }
        }
        applyPreferredLanguage()
    }

    private fun applyPreferredLanguage() {
        val engine = tts ?: return
        runCatching {
            val availability = engine.isLanguageAvailable(preferredLocale)
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = preferredLocale
            } else {
                val fallbackRu = Locale("ru", "RU")
                val fallbackEn = Locale.US
                when {
                    engine.isLanguageAvailable(fallbackRu) >= TextToSpeech.LANG_AVAILABLE -> engine.language = fallbackRu
                    engine.isLanguageAvailable(fallbackEn) >= TextToSpeech.LANG_AVAILABLE -> engine.language = fallbackEn
                    else -> engine.language = Locale.getDefault()
                }
            }
        }
    }

    private fun attachUtteranceListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                handleUtteranceStart(utteranceId)
            }

            override fun onDone(utteranceId: String?) {
                handleUtteranceDone(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handleUtteranceError(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handleUtteranceError(utteranceId)
            }
        })
    }

    private fun handleUtteranceStart(utteranceId: String?) {
        val entry = utteranceId?.let { queuedUtteranceMap[it] } ?: return
        val (gen, idx) = entry
        if (gen != playbackGeneration) return
        val seg = segments.getOrNull(idx) ?: return
        mainHandler.post {
            if (isReleased || gen != playbackGeneration) return@post
            val prevIdx = _state.value.currentSegmentIndex
            if (_state.value.stopAtChapterEnd && idx > prevIdx &&
                TtsNavigationMath.isChapterBoundaryCrossed(chapterEndOffsets, segments, prevIdx, idx)
            ) {
                // User enabled "Stop at chapter end" right after lookahead was already queued
                invalidateQueue()
                sleepFadeVolume = 1.0f
                runCatching { tts?.stop() }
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
                return@post
            }

            _state.value = _state.value.copy(
                isPlaying = true,
                currentSegmentIndex = idx,
                currentSnippet = seg.text,
                currentCharOffset = seg.startOffset,
                currentEndOffset = seg.endOffset
            )
            syncMediaNotification()
            onOffsetChanged(seg.startOffset)
            maybeEnqueueLookahead(idx, gen)
        }
    }

    private fun handleUtteranceDone(utteranceId: String?) {
        val entry = utteranceId?.let { queuedUtteranceMap.remove(it) } ?: return
        val (gen, idx) = entry
        if (gen != playbackGeneration) return
        mainHandler.post {
            if (isReleased || gen != playbackGeneration) return@post
            val nextIdx = idx + 1
            if (nextIdx < segments.size) {
                val nextSeg = segments.getOrNull(nextIdx)
                val crossedChapter = _state.value.stopAtChapterEnd &&
                    nextSeg != null &&
                    TtsNavigationMath.isChapterBoundaryCrossed(chapterEndOffsets, segments, idx, nextIdx)
                if (crossedChapter && nextSeg != null) {
                    invalidateQueue()
                    sleepFadeVolume = 1.0f
                    audioFocusController.unregisterBecomingNoisyReceiver()
                    audioFocusController.abandonAudioFocus()
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        currentSegmentIndex = nextIdx,
                        currentSnippet = nextSeg.text,
                        currentCharOffset = nextSeg.startOffset,
                        currentEndOffset = nextSeg.endOffset,
                        sleepFadeVolume = 1.0f
                    )
                    syncMediaNotification()
                    onChapterEndStopped()
                } else if (highestQueuedSegmentIndex < nextIdx) {
                    // Fallback enqueue if lookahead wasn't queued yet
                    val ok = enqueueSegment(nextIdx, gen, TextToSpeech.QUEUE_ADD)
                    if (ok) {
                        maybeEnqueueLookahead(nextIdx, gen)
                    } else {
                        invalidateQueue()
                        audioFocusController.unregisterBecomingNoisyReceiver()
                        audioFocusController.abandonAudioFocus()
                        _state.value = _state.value.copy(
                            isPlaying = false,
                            errorMessage = "Ошибка синтеза речи"
                        )
                        syncMediaNotification()
                    }
                } else {
                    // Lookahead segment is already queued in TextToSpeech; keep buffer 1 ahead
                    maybeEnqueueLookahead(nextIdx, gen)
                }
            } else {
                invalidateQueue()
                sleepFadeVolume = 1.0f
                audioFocusController.unregisterBecomingNoisyReceiver()
                audioFocusController.abandonAudioFocus()
                _state.value = _state.value.copy(
                    isPlaying = false,
                    currentSegmentIndex = (segments.size - 1).coerceAtLeast(0),
                    sleepFadeVolume = 1.0f
                )
                syncMediaNotification()
                if (_state.value.stopAtChapterEnd) {
                    onChapterEndStopped()
                }
            }
        }
    }

    private fun handleUtteranceError(utteranceId: String?) {
        if (utteranceId != null) {
            val entry = queuedUtteranceMap.remove(utteranceId)
            if (entry != null && entry.first != playbackGeneration) return
            if (entry == null && utteranceId.startsWith("tts_")) {
                val parsedGen = utteranceId.removePrefix("tts_").substringBefore('_').toLongOrNull()
                if (parsedGen != null && parsedGen != playbackGeneration) return
            }
        }
        mainHandler.post {
            if (isReleased) return@post
            invalidateQueue()
            audioFocusController.unregisterBecomingNoisyReceiver()
            audioFocusController.abandonAudioFocus()
            _state.value = _state.value.copy(
                isPlaying = false,
                errorMessage = "Не удалось воспроизвести фрагмент"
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
