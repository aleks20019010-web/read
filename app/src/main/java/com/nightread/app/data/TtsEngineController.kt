package com.nightread.app.data

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class TtsEngineController(
    private val appContext: Context,
    private val mainHandler: Handler,
    private val isReleased: () -> Boolean,
    private val getState: () -> ReaderTtsState,
    private val getSegments: () -> List<TtsSegment>,
    private val getChapterEndOffsets: () -> List<Int>,
    private val getSleepFadeVolume: () -> Float,
    private val getDuckingVolumeScale: () -> Float,
    private val resolveSpokenText: (TtsSegment) -> String,
    private val onStateUpdate: ((ReaderTtsState) -> ReaderTtsState) -> Unit,
    private val onAutoPlayReady: (Int) -> Unit,
    private val onSegmentStarted: (index: Int, segment: TtsSegment) -> Unit,
    private val onChapterBoundaryStopped: (index: Int, segment: TtsSegment) -> Unit,
    private val onQueueFinished: (lastIndex: Int) -> Unit,
    private val onSynthesisError: (message: String) -> Unit
) {
    private var tts: TextToSpeech? = null
    private var preferredLocale: Locale = Locale("ru", "RU")
    private var playbackGeneration: Long = 0L
    private val queuedUtteranceMap = ConcurrentHashMap<String, Pair<Long, Int>>()
    private var highestQueuedSegmentIndex: Int = -1
    var pendingAutoPlayIndex: Int? = null

    val hasEngine: Boolean
        get() = tts != null

    fun setPreferredLocale(locale: Locale) {
        preferredLocale = locale
    }

    fun stopEngineSafely() {
        runCatching { tts?.stop() }
    }

    fun setSpeechRateSafely(rate: Float) {
        runCatching { tts?.setSpeechRate(rate) }
    }

    fun setPitchSafely(pitch: Float) {
        runCatching { tts?.setPitch(pitch) }
    }

    fun shutdownAndClear() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    fun invalidateQueue(): Long {
        playbackGeneration++
        queuedUtteranceMap.clear()
        highestQueuedSegmentIndex = -1
        return playbackGeneration
    }

    private fun buildUtteranceParams(): Bundle {
        val effectiveVolume = (getSleepFadeVolume() * getDuckingVolumeScale()).coerceIn(0.08f, 1.0f)
        return Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, effectiveVolume)
        }
    }

    fun enqueueSegment(index: Int, generation: Long, queueMode: Int): Boolean {
        if (isReleased() || generation != playbackGeneration) return false
        val engine = tts ?: return false
        val seg = getSegments().getOrNull(index) ?: return false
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

    fun maybeEnqueueLookahead(activeIdx: Int, generation: Long) {
        if (isReleased() || generation != playbackGeneration) return
        val segments = getSegments()
        var nextIdx = activeIdx + 1
        while (nextIdx < segments.size) {
            if (highestQueuedSegmentIndex >= nextIdx) return
            if (getState().stopAtChapterEnd &&
                TtsNavigationMath.isChapterBoundaryCrossed(getChapterEndOffsets(), segments, activeIdx, nextIdx)
            ) {
                return
            }
            val nextSeg = segments.getOrNull(nextIdx) ?: return
            if (resolveSpokenText(nextSeg).isBlank()) {
                nextIdx++
                continue
            }
            enqueueSegment(nextIdx, generation, TextToSpeech.QUEUE_ADD)
            return
        }
    }

    fun initTts() {
        if (getState().isInitializing || tts != null) return
        onStateUpdate {
            it.copy(
                isInitializing = true,
                isReady = false,
                errorMessage = null
            )
        }

        tts = TextToSpeech(appContext) { status ->
            mainHandler.post {
                if (isReleased()) return@post
                if (status == TextToSpeech.SUCCESS) {
                    tts?.let { TtsVoiceCatalogHelper.cacheVoicesFromEngine(it) }
                    applyVoiceOrLanguage()
                    val st = getState()
                    tts?.setSpeechRate(st.speechRate)
                    tts?.setPitch(st.pitch)
                    attachUtteranceListener()
                    onStateUpdate {
                        it.copy(
                            isInitializing = false,
                            isReady = true,
                            errorMessage = null
                        )
                    }
                    val queuedIdx = pendingAutoPlayIndex
                    pendingAutoPlayIndex = null
                    if (queuedIdx != null && getState().isActive) {
                        onAutoPlayReady(queuedIdx)
                    }
                } else {
                    pendingAutoPlayIndex = null
                    onStateUpdate {
                        it.copy(
                            isInitializing = false,
                            isReady = false,
                            isPlaying = false,
                            errorMessage = "Голосовой движок TTS недоступен на устройстве"
                        )
                    }
                }
            }
        }
    }

    fun applyVoiceOrLanguage() {
        val engine = tts ?: return
        val desiredVoice = getState().voiceName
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
        val seg = getSegments().getOrNull(idx) ?: return
        mainHandler.post {
            if (isReleased() || gen != playbackGeneration) return@post
            val st = getState()
            val prevIdx = st.currentSegmentIndex
            if (st.stopAtChapterEnd && idx > prevIdx &&
                TtsNavigationMath.isChapterBoundaryCrossed(getChapterEndOffsets(), getSegments(), prevIdx, idx)
            ) {
                // User enabled "Stop at chapter end" right after lookahead was already queued
                invalidateQueue()
                stopEngineSafely()
                onChapterBoundaryStopped(idx, seg)
                return@post
            }

            onSegmentStarted(idx, seg)
            maybeEnqueueLookahead(idx, gen)
        }
    }

    private fun handleUtteranceDone(utteranceId: String?) {
        val entry = utteranceId?.let { queuedUtteranceMap.remove(it) } ?: return
        val (gen, idx) = entry
        if (gen != playbackGeneration) return
        mainHandler.post {
            if (isReleased() || gen != playbackGeneration) return@post
            val segments = getSegments()
            var nextIdx = idx + 1
            while (nextIdx < segments.size) {
                val candidate = segments.getOrNull(nextIdx) ?: break
                if (resolveSpokenText(candidate).isNotBlank()) break
                nextIdx++
            }
            if (nextIdx < segments.size) {
                val nextSeg = segments.getOrNull(nextIdx)
                val crossedChapter = getState().stopAtChapterEnd &&
                    nextSeg != null &&
                    TtsNavigationMath.isChapterBoundaryCrossed(getChapterEndOffsets(), segments, idx, nextIdx)
                if (crossedChapter && nextSeg != null) {
                    invalidateQueue()
                    onChapterBoundaryStopped(nextIdx, nextSeg)
                } else if (highestQueuedSegmentIndex < nextIdx) {
                    // Fallback enqueue if lookahead wasn't queued yet
                    val ok = enqueueSegment(nextIdx, gen, TextToSpeech.QUEUE_ADD)
                    if (ok) {
                        maybeEnqueueLookahead(nextIdx, gen)
                    } else {
                        invalidateQueue()
                        onSynthesisError("Ошибка синтеза речи")
                    }
                } else {
                    // Lookahead segment is already queued in TextToSpeech; keep buffer 1 ahead
                    maybeEnqueueLookahead(nextIdx, gen)
                }
            } else {
                invalidateQueue()
                onQueueFinished((segments.size - 1).coerceAtLeast(0))
            }
        }
    }

    private fun handleUtteranceError(utteranceId: String?) {
        var expectedGen: Long? = null
        if (utteranceId != null) {
            val entry = queuedUtteranceMap.remove(utteranceId)
            if (entry != null) {
                if (entry.first != playbackGeneration) return
                expectedGen = entry.first
            } else if (utteranceId.startsWith("tts_")) {
                val parsedGen = utteranceId.removePrefix("tts_").substringBefore('_').toLongOrNull()
                if (parsedGen != null && parsedGen != playbackGeneration) return
                expectedGen = parsedGen
            }
        }
        mainHandler.post {
            if (isReleased()) return@post
            if (expectedGen != null && expectedGen != playbackGeneration) return@post
            invalidateQueue()
            onSynthesisError("Не удалось воспроизвести фрагмент")
        }
    }
}
