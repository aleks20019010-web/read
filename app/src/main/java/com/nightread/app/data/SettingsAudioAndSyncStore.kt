package com.nightread.app.data

import android.content.Context
import kotlin.math.abs

internal object SettingsAudioAndSyncStore {
    private var cachedSleepTimerEnabled: Boolean? = null
    private var cachedSleepTimerDuration: Int? = null
    private var cachedShakeToExtendEnabled: Boolean? = null
    private var cachedTtsSpeechRate: Float? = null
    private var cachedTtsPitch: Float? = null
    private var cachedTtsVoiceName: String? = null
    private var cachedTtsHighlightEnabled: Boolean? = null
    private var cachedTtsHighlightColor: String? = null
    private var cachedTtsSleepFadeOutEnabled: Boolean? = null
    private var cachedTtsStopAtChapterEnd: Boolean? = null
    private var cachedTtsSmartCleanupEnabled: Boolean? = null
    private var cachedAutoScrollEnabled: Boolean? = null
    private var cachedAutoScrollSeconds: Int? = null

    fun applyCachedFromProfile(
        payload: ProfileSettingsSyncPayload,
        clampedScrollSec: Int,
        clampedSpeechRate: Float,
        clampedPitch: Float,
        validTtsColor: String
    ) {
        cachedSleepTimerEnabled = payload.sleepTimerEnabled
        cachedSleepTimerDuration = payload.sleepTimerDuration
        cachedShakeToExtendEnabled = payload.shakeToExtendEnabled
        cachedAutoScrollSeconds = clampedScrollSec
        cachedTtsSpeechRate = clampedSpeechRate
        cachedTtsPitch = clampedPitch
        cachedTtsVoiceName = payload.ttsVoiceName.trim()
        cachedTtsHighlightEnabled = payload.ttsHighlightEnabled
        cachedTtsHighlightColor = validTtsColor
        cachedTtsSleepFadeOutEnabled = payload.ttsSleepFadeOutEnabled
        cachedTtsStopAtChapterEnd = payload.ttsStopAtChapterEnd
        cachedTtsSmartCleanupEnabled = payload.ttsSmartCleanupEnabled
    }

    fun isSleepTimerEnabled(context: Context): Boolean {
        cachedSleepTimerEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_SLEEP_TIMER_ENABLED, false)
        cachedSleepTimerEnabled = loaded
        return loaded
    }

    fun setSleepTimerEnabled(context: Context, enabled: Boolean) {
        if (cachedSleepTimerEnabled == enabled) return
        cachedSleepTimerEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_SLEEP_TIMER_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getSleepTimerDuration(context: Context): Int {
        cachedSleepTimerDuration?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_SLEEP_TIMER_DURATION, 30)
        cachedSleepTimerDuration = loaded
        return loaded
    }

    fun setSleepTimerDuration(context: Context, duration: Int) {
        if (cachedSleepTimerDuration == duration) return
        cachedSleepTimerDuration = duration
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_SLEEP_TIMER_DURATION, duration).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isShakeToExtendEnabled(context: Context): Boolean {
        cachedShakeToExtendEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_SHAKE_TO_EXTEND_ENABLED, true)
        cachedShakeToExtendEnabled = loaded
        return loaded
    }

    fun setShakeToExtendEnabled(context: Context, enabled: Boolean) {
        if (cachedShakeToExtendEnabled == enabled) return
        cachedShakeToExtendEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_SHAKE_TO_EXTEND_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isAutoSyncEnabled(context: Context): Boolean {
        return SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_AUTO_SYNC, false)
    }

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_AUTO_SYNC, enabled).apply()
        SettingsManager.notifyChanged()
    }

    fun getAutoSyncIntervalDays(context: Context): Int {
        return SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_AUTO_SYNC_INTERVAL_DAYS, 1)
    }

    fun setAutoSyncIntervalDays(context: Context, days: Int) {
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_AUTO_SYNC_INTERVAL_DAYS, days).apply()
        SettingsManager.notifyChanged()
    }

    fun getAutoSyncStartTime(context: Context): String {
        return SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_AUTO_SYNC_START_TIME, "03:00") ?: "03:00"
    }

    fun setAutoSyncStartTime(context: Context, time: String) {
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_AUTO_SYNC_START_TIME, time).apply()
        SettingsManager.notifyChanged()
    }

    fun isKaraDavAutoSyncEnabled(context: Context): Boolean {
        return SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_KARADAV_AUTO_SYNC, false)
    }

    fun setKaraDavAutoSyncEnabled(context: Context, enabled: Boolean) {
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_KARADAV_AUTO_SYNC, enabled).apply()
        SettingsManager.notifyChanged()
    }

    fun getKaraDavAutoSyncIntervalDays(context: Context): Int {
        return SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_KARADAV_AUTO_SYNC_INTERVAL_DAYS, 1)
    }

    fun setKaraDavAutoSyncIntervalDays(context: Context, days: Int) {
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_KARADAV_AUTO_SYNC_INTERVAL_DAYS, days).apply()
        SettingsManager.notifyChanged()
    }

    fun getKaraDavAutoSyncStartTime(context: Context): String {
        return SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_KARADAV_AUTO_SYNC_START_TIME, "03:00") ?: "03:00"
    }

    fun setKaraDavAutoSyncStartTime(context: Context, time: String) {
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_KARADAV_AUTO_SYNC_START_TIME, time).apply()
        SettingsManager.notifyChanged()
    }

    fun isAnyAutoSyncEnabled(context: Context): Boolean {
        return isAutoSyncEnabled(context) || isKaraDavAutoSyncEnabled(context)
    }

    fun getTtsSpeechRate(context: Context): Float {
        cachedTtsSpeechRate?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_TTS_SPEECH_RATE, 1.0f).coerceIn(0.75f, 2.0f)
        cachedTtsSpeechRate = loaded
        return loaded
    }

    fun setTtsSpeechRate(context: Context, rate: Float) {
        val clamped = rate.coerceIn(0.75f, 2.0f)
        val current = cachedTtsSpeechRate
        if (current != null && abs(current - clamped) < 0.005f) return
        cachedTtsSpeechRate = clamped
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_TTS_SPEECH_RATE, clamped).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun getTtsPitch(context: Context): Float {
        cachedTtsPitch?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_TTS_PITCH, 1.0f).coerceIn(0.7f, 1.4f)
        cachedTtsPitch = loaded
        return loaded
    }

    fun setTtsPitch(context: Context, pitch: Float) {
        val clamped = pitch.coerceIn(0.7f, 1.4f)
        val current = cachedTtsPitch
        if (current != null && abs(current - clamped) < 0.005f) return
        cachedTtsPitch = clamped
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_TTS_PITCH, clamped).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun getTtsVoiceName(context: Context): String {
        cachedTtsVoiceName?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_TTS_VOICE_NAME, "") ?: ""
        cachedTtsVoiceName = loaded
        return loaded
    }

    fun setTtsVoiceName(context: Context, voiceName: String) {
        val normalized = voiceName.trim()
        if (cachedTtsVoiceName == normalized) return
        cachedTtsVoiceName = normalized
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_TTS_VOICE_NAME, normalized).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun isTtsHighlightEnabled(context: Context): Boolean {
        cachedTtsHighlightEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_TTS_HIGHLIGHT_ENABLED, true)
        cachedTtsHighlightEnabled = loaded
        return loaded
    }

    fun setTtsHighlightEnabled(context: Context, enabled: Boolean) {
        if (cachedTtsHighlightEnabled == enabled) return
        cachedTtsHighlightEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_TTS_HIGHLIGHT_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun getTtsHighlightColor(context: Context): String {
        cachedTtsHighlightColor?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_TTS_HIGHLIGHT_COLOR, "gold") ?: "gold"
        cachedTtsHighlightColor = loaded
        return loaded
    }

    fun setTtsHighlightColor(context: Context, colorKey: String) {
        val valid = when (colorKey) {
            "blue", "green", "purple" -> colorKey
            else -> "gold"
        }
        if (cachedTtsHighlightColor == valid) return
        cachedTtsHighlightColor = valid
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_TTS_HIGHLIGHT_COLOR, valid).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun isAutoScrollEnabled(context: Context): Boolean {
        cachedAutoScrollEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_AUTO_SCROLL_ENABLED, false)
        cachedAutoScrollEnabled = loaded
        return loaded
    }

    fun setAutoScrollEnabled(context: Context, enabled: Boolean) {
        if (cachedAutoScrollEnabled == enabled) return
        cachedAutoScrollEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_AUTO_SCROLL_ENABLED, enabled).apply()
        SettingsManager.notifyAutoScrollChanged()
    }

    fun getAutoScrollSecondsPerPage(context: Context): Int {
        cachedAutoScrollSeconds?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_AUTO_SCROLL_SECONDS_PER_PAGE, 18).coerceIn(5, 90)
        cachedAutoScrollSeconds = loaded
        return loaded
    }

    fun setAutoScrollSecondsPerPage(context: Context, seconds: Int) {
        val clamped = seconds.coerceIn(5, 90)
        if (cachedAutoScrollSeconds == clamped) return
        cachedAutoScrollSeconds = clamped
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_AUTO_SCROLL_SECONDS_PER_PAGE, clamped).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyAutoScrollChanged()
    }

    fun isTtsSleepFadeOutEnabled(context: Context): Boolean {
        cachedTtsSleepFadeOutEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_TTS_SLEEP_FADE_OUT_ENABLED, true)
        cachedTtsSleepFadeOutEnabled = loaded
        return loaded
    }

    fun setTtsSleepFadeOutEnabled(context: Context, enabled: Boolean) {
        if (cachedTtsSleepFadeOutEnabled == enabled) return
        cachedTtsSleepFadeOutEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_TTS_SLEEP_FADE_OUT_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun isTtsStopAtChapterEndEnabled(context: Context): Boolean {
        cachedTtsStopAtChapterEnd?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_TTS_STOP_AT_CHAPTER_END, false)
        cachedTtsStopAtChapterEnd = loaded
        return loaded
    }

    fun setTtsStopAtChapterEndEnabled(context: Context, enabled: Boolean) {
        if (cachedTtsStopAtChapterEnd == enabled) return
        cachedTtsStopAtChapterEnd = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_TTS_STOP_AT_CHAPTER_END, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }

    fun isTtsSmartCleanupEnabled(context: Context): Boolean {
        cachedTtsSmartCleanupEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_TTS_SMART_CLEANUP_ENABLED, true)
        cachedTtsSmartCleanupEnabled = loaded
        return loaded
    }

    fun setTtsSmartCleanupEnabled(context: Context, enabled: Boolean) {
        if (cachedTtsSmartCleanupEnabled == enabled) return
        cachedTtsSmartCleanupEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_TTS_SMART_CLEANUP_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyTtsChanged()
    }
}
