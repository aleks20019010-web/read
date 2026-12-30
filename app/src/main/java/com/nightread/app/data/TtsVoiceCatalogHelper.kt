package com.nightread.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal object TtsVoiceCatalogHelper {
    val SPEED_PRESETS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.75f)

    @Volatile
    private var cachedVoices: List<TtsVoiceOption>? = null

    fun formatSpeedLabel(rate: Float): String {
        return when {
            kotlin.math.abs(rate - 0.8f) < 0.03f -> "0.8×"
            kotlin.math.abs(rate - 1.0f) < 0.03f -> "1×"
            kotlin.math.abs(rate - 1.25f) < 0.03f -> "1.25×"
            kotlin.math.abs(rate - 1.5f) < 0.03f -> "1.5×"
            kotlin.math.abs(rate - 1.75f) < 0.03f -> "1.75×"
            else -> String.format(Locale.US, "%.2f×", rate).trimEnd('0').trimEnd('.')
                .let { if (it.endsWith("×")) it else "${it}×" }
        }
    }

    fun formatPitchLabel(pitch: Float): String {
        return when {
            kotlin.math.abs(pitch - 1.0f) < 0.03f -> "1.0×"
            else -> String.format(Locale.US, "%.2f×", pitch).trimEnd('0').trimEnd('.')
                .let { if (it.endsWith("×")) it else "${it}×" }
        }
    }

    fun getCachedVoices(): List<TtsVoiceOption> = cachedVoices.orEmpty()

    fun loadAvailableVoices(context: Context, onLoaded: (List<TtsVoiceOption>) -> Unit) {
        val mainHandler = Handler(Looper.getMainLooper())
        val cached = cachedVoices
        if (!cached.isNullOrEmpty()) {
            mainHandler.post { onLoaded(cached) }
            return
        }
        val appCtx = context.applicationContext ?: context
        val completed = AtomicBoolean(false)
        var tempEngine: TextToSpeech? = null
        val timeoutRunnable = Runnable {
            if (completed.compareAndSet(false, true)) {
                runCatching { tempEngine?.shutdown() }
                tempEngine = null
                onLoaded(emptyList())
            }
        }
        mainHandler.postDelayed(timeoutRunnable, 8_000L)

        val created = runCatching {
            TextToSpeech(appCtx) { status ->
                mainHandler.post {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (!completed.compareAndSet(false, true)) {
                        runCatching { tempEngine?.shutdown() }
                        tempEngine = null
                        return@post
                    }
                    val engine = tempEngine
                    val list = if (status == TextToSpeech.SUCCESS && engine != null) {
                        cacheVoicesFromEngine(engine)
                    } else {
                        emptyList()
                    }
                    runCatching { engine?.shutdown() }
                    tempEngine = null
                    onLoaded(list)
                }
            }
        }
        tempEngine = created.getOrNull()
        if (created.isFailure) {
            mainHandler.removeCallbacks(timeoutRunnable)
            if (completed.compareAndSet(false, true)) {
                mainHandler.post { onLoaded(emptyList()) }
            }
        }
    }

    fun cacheVoicesFromEngine(engine: TextToSpeech): List<TtsVoiceOption> {
        val rawVoices: Set<Voice> = runCatching { engine.voices }.getOrNull() ?: emptySet()
        val mapped = rawVoices
            .filter { it.name.isNotBlank() }
            .sortedWith(
                compareBy<Voice>(
                    {
                        when (it.locale?.language?.lowercase(Locale.US)) {
                            "ru" -> 0
                            "en" -> 1
                            else -> 2
                        }
                    },
                    { if (it.isNetworkConnectionRequired) 1 else 0 },
                    { it.locale?.toLanguageTag().orEmpty() },
                    { it.name }
                )
            )
            .map { voice ->
                val loc = voice.locale
                val localeTag = loc?.toLanguageTag().orEmpty()
                val langDisplay = loc?.getDisplayLanguage(Locale("ru"))
                    ?.replaceFirstChar { ch -> ch.titlecase(Locale("ru")) }
                    .orEmpty()
                    .ifBlank { localeTag }
                val shortCode = buildShortVoiceCode(voice.name)
                val netSuffix = if (voice.isNetworkConnectionRequired) " • онлайн" else ""
                val label = "$langDisplay ($localeTag) • $shortCode$netSuffix"
                TtsVoiceOption(
                    name = voice.name,
                    label = label,
                    localeTag = localeTag,
                    isNetwork = voice.isNetworkConnectionRequired
                )
            }
        if (mapped.isNotEmpty()) {
            cachedVoices = mapped
        }
        return mapped
    }

    private fun buildShortVoiceCode(rawName: String): String {
        val cleaned = rawName
            .substringBefore("-local")
            .substringBefore("-network")
            .replace(Regex("^[a-z]{2}-[a-zA-Z]{2}-x-"), "")
            .replace(Regex("^[a-z]{2}_[A-Z]{2}_"), "")
            .trim('-', '_', ' ')
        return if (cleaned.isNotBlank()) {
            if (cleaned.length > 14) cleaned.take(14) else cleaned
        } else {
            rawName.take(12)
        }
    }
}
