package com.nightread.app.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import com.nightread.app.service.ProgressSyncWorker
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.Locale

object SettingsManager {
    const val PREFS_NAME = "reader_prefs"
    const val KEY_BOOK_CHAR_OFFSET_PREFIX = "book_char_offset_"

    fun bookCharOffsetKey(sha1: String): String = "$KEY_BOOK_CHAR_OFFSET_PREFIX$sha1"

    const val KEY_THEME = "theme"
    const val KEY_PREVIOUS_THEME = "previous_theme"
    const val KEY_FONT_SIZE = "font_size"
    const val KEY_FONT_FAMILY = "font_family"
    const val KEY_FONT_WEIGHT = "font_weight"
    const val KEY_HYPHENATION_ENABLED = "hyphenation_enabled"
    const val KEY_LINE_SPACING = "line_spacing"
    const val KEY_BRIGHTNESS = "brightness"
    const val KEY_PAGE_ANIMATION = "page_animation"
    const val KEY_READING_THEME = "reading_theme"
    const val KEY_APP_AUTO_THEME = "app_auto_theme"
    const val KEY_READER_AUTO_THEME = "reader_auto_theme"
    const val KEY_AUTO_THEME = "auto_theme"
    const val KEY_AUTO_LIGHT_NIGHT = "auto_light_night"
    const val KEY_AUTO_BRIGHTNESS = "auto_brightness"
    const val KEY_AMBER_FILTER_ENABLED = "amber_filter_enabled"
    const val KEY_AMBER_FILTER_INTENSITY = "amber_filter_intensity"
    const val KEY_EXTRA_DIM_ENABLED = "extra_dim_enabled"
    const val KEY_EXTRA_DIM_INTENSITY = "extra_dim_intensity"
    const val KEY_SLEEP_TIMER_ENABLED = "sleep_timer_enabled"
    const val KEY_SLEEP_TIMER_DURATION = "sleep_timer_duration"
    const val KEY_SHAKE_TO_EXTEND_ENABLED = "shake_to_extend_enabled"
    const val KEY_LAST_READ_BOOK_SHA1 = "last_read_book_sha1"
    const val KEY_IS_READING = "is_currently_reading"
    const val KEY_SHOW_ALL_FORMATS = "show_all_formats"
    const val KEY_AUTO_SYNC = "auto_sync"
    const val KEY_AUTO_SYNC_INTERVAL_DAYS = "auto_sync_interval_days"
    const val KEY_AUTO_SYNC_START_TIME = "auto_sync_start_time"
    const val KEY_HAPTIC_FEEDBACK_ENABLED = "haptic_feedback_enabled"
    const val KEY_LETTER_SPACING = "letter_spacing"
    const val KEY_WORD_SPACING = "word_spacing"
    const val KEY_PARAGRAPH_INDENT = "paragraph_indent"
    const val KEY_SILENT_MODE_ENABLED = "silent_mode_enabled"
    const val KEY_STATUS_BAR_ENABLED = "status_bar_enabled"
    const val KEY_DISTRACTION_FREE_MODE = "distraction_free_mode"
    const val KEY_SORT_OPTION = "library_sort_option"
    const val KEY_KARADAV_AUTO_SYNC = "karadav_auto_sync"
    const val KEY_KARADAV_AUTO_SYNC_INTERVAL_DAYS = "karadav_auto_sync_interval_days"
    const val KEY_KARADAV_AUTO_SYNC_START_TIME = "karadav_auto_sync_start_time"
    const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
    const val KEY_TTS_PITCH = "tts_pitch"
    const val KEY_TTS_VOICE_NAME = "tts_voice_name"
    const val KEY_TTS_HIGHLIGHT_ENABLED = "tts_highlight_enabled"
    const val KEY_TTS_HIGHLIGHT_COLOR = "tts_highlight_color"
    const val KEY_TEXT_ALIGNMENT = "saved_font_alignment"
    const val KEY_SIDE_MARGINS_DP = "side_margins_dp"
    const val KEY_AUTO_SCROLL_ENABLED = "auto_scroll_enabled"
    const val KEY_AUTO_SCROLL_SECONDS_PER_PAGE = "auto_scroll_seconds_per_page"
    const val KEY_STATUS_BAR_SHOW_TIME_LEFT = "status_bar_show_time_left"
    const val KEY_READING_CHARS_PER_MINUTE = "reading_chars_per_minute"
    const val KEY_TTS_SLEEP_FADE_OUT_ENABLED = "tts_sleep_fade_out_enabled"
    const val KEY_TTS_STOP_AT_CHAPTER_END = "tts_stop_at_chapter_end"
    const val KEY_TTS_SMART_CLEANUP_ENABLED = "tts_smart_cleanup_enabled"
    const val KEY_FOOTNOTE_POPUP_ENABLED = "footnote_popup_enabled"
    const val KEY_IMAGE_ZOOM_ENABLED = "image_zoom_enabled"
    const val KEY_LIBRARY_GROUP_SERIES = "library_group_series"
    const val KEY_LIBRARY_GRID_VIEW = "library_grid_view"
    const val KEY_TAP_ZONE_SCHEME = "reader_tap_zone_scheme"
    const val KEY_LANGUAGE = "language"

    const val TAP_ZONE_CLASSIC = "classic"
    const val TAP_ZONE_ONE_HAND = "one_hand"
    const val TAP_ZONE_NEXT_EVERYWHERE = "next_everywhere"
    const val TAP_ZONE_DISABLED = "disabled"

    const val SORT_TITLE_ASC = "TITLE_ASC"
    const val SORT_TITLE_DESC = "TITLE_DESC"
    const val SORT_AUTHOR_ASC = "AUTHOR_ASC"
    const val SORT_AUTHOR_DESC = "AUTHOR_DESC"
    const val SORT_DATE_DESC = "DATE_DESC"
    const val SORT_DATE_ASC = "DATE_ASC"
    const val SORT_PROGRESS_DESC = "PROGRESS_DESC"
    const val SORT_PROGRESS_ASC = "PROGRESS_ASC"
    const val SORT_RECOMMENDED = "RECOMMENDED"

    private val _settingsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val settingsChanged: SharedFlow<Unit> = _settingsChanged.asSharedFlow()

    private val _ttsSettingsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val ttsSettingsChanged: SharedFlow<Unit> = _ttsSettingsChanged.asSharedFlow()

    private val _autoScrollSettingsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val autoScrollSettingsChanged: SharedFlow<Unit> = _autoScrollSettingsChanged.asSharedFlow()

    private var prefs: SharedPreferences? = null

    @Volatile
    var isApplyingRemoteSync: Boolean = false

    internal fun getPrefsInternal(context: Context): SharedPreferences {
        prefs?.let { return it }
        val appContext = context.applicationContext ?: context
        val created = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = created
        return created
    }

    internal fun touchProfileModifiedInternal(context: Context) {
        if (isApplyingRemoteSync) return
        val appContext = context.applicationContext ?: context
        val now = System.currentTimeMillis()
        getPrefsInternal(appContext).edit().putLong(SettingsProfileSyncHelper.KEY_PROFILE_MODIFIED_AT, now).apply()
        SyncOutboxManager.markProfileDirty(appContext, now)
        runCatching {
            ProgressSyncWorker.schedulePendingSync(appContext, delaySeconds = 5L)
        }
    }

    fun getProfileModifiedAt(context: Context): Long =
        getPrefsInternal(context).getLong(SettingsProfileSyncHelper.KEY_PROFILE_MODIFIED_AT, 0L)

    fun exportProfileSyncPayload(context: Context, deviceName: String = SyncSettingsManager.getDeviceDisplayName()): ProfileSettingsSyncPayload =
        SettingsProfileSyncHelper.exportProfileSyncPayload(context, deviceName)

    fun applyRemoteProfileSyncPayload(context: Context, payload: ProfileSettingsSyncPayload): Boolean =
        SettingsProfileSyncHelper.applyRemoteProfileSyncPayload(context, payload)

    fun notifyChanged() {
        _settingsChanged.tryEmit(Unit)
    }

    fun notifyTtsChanged() {
        _ttsSettingsChanged.tryEmit(Unit)
    }

    fun notifyAutoScrollChanged() {
        _autoScrollSettingsChanged.tryEmit(Unit)
    }

    // Theme & Display
    fun isAppAutoThemeEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isAppAutoThemeEnabled(context)
    fun setAppAutoThemeEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setAppAutoThemeEnabled(context, enabled)
    fun isReaderAutoThemeEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isReaderAutoThemeEnabled(context)
    fun setReaderAutoThemeEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setReaderAutoThemeEnabled(context, enabled)
    fun isAutoThemeEnabled(context: Context): Boolean = isAppAutoThemeEnabled(context)
    fun setAutoThemeEnabled(context: Context, enabled: Boolean) = setAppAutoThemeEnabled(context, enabled)
    fun isAutoLightNightEnabled(context: Context): Boolean = isReaderAutoThemeEnabled(context)
    fun setAutoLightNightEnabled(context: Context, enabled: Boolean) = setReaderAutoThemeEnabled(context, enabled)
    fun isAutoBrightnessEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isAutoBrightnessEnabled(context)
    fun setAutoBrightnessEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setAutoBrightnessEnabled(context, enabled)
    fun isAmberFilterEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isAmberFilterEnabled(context)
    fun setAmberFilterEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setAmberFilterEnabled(context, enabled)
    fun getAmberFilterIntensity(context: Context): Int = SettingsThemeAndDisplayStore.getAmberFilterIntensity(context)
    fun setAmberFilterIntensity(context: Context, intensity: Int) = SettingsThemeAndDisplayStore.setAmberFilterIntensity(context, intensity)
    fun isExtraDimEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isExtraDimEnabled(context)
    fun setExtraDimEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setExtraDimEnabled(context, enabled)
    fun getExtraDimIntensity(context: Context): Int = SettingsThemeAndDisplayStore.getExtraDimIntensity(context)
    fun setExtraDimIntensity(context: Context, intensity: Int) = SettingsThemeAndDisplayStore.setExtraDimIntensity(context, intensity)
    fun getTheme(context: Context): String = SettingsThemeAndDisplayStore.getTheme(context)
    fun setTheme(context: Context, theme: String) = SettingsThemeAndDisplayStore.setTheme(context, theme)
    fun getPreviousTheme(context: Context): String = SettingsThemeAndDisplayStore.getPreviousTheme(context)
    fun getBrightness(context: Context): Float = SettingsThemeAndDisplayStore.getBrightness(context)
    fun setBrightness(context: Context, brightness: Float) = SettingsThemeAndDisplayStore.setBrightness(context, brightness)
    fun getReadingTheme(context: Context): String = SettingsThemeAndDisplayStore.getReadingTheme(context)
    fun isNightTheme(theme: String): Boolean = SettingsThemeAndDisplayStore.isNightTheme(theme)
    fun setReadingTheme(context: Context, theme: String) = SettingsThemeAndDisplayStore.setReadingTheme(context, theme)
    fun getUserPreferredDayTheme(context: Context): String = SettingsThemeAndDisplayStore.getUserPreferredDayTheme(context)
    fun getUserPreferredNightTheme(context: Context): String = SettingsThemeAndDisplayStore.getUserPreferredNightTheme(context)
    fun setAutoReadingTheme(context: Context, theme: String) = SettingsThemeAndDisplayStore.setAutoReadingTheme(context, theme)
    fun getAmbientLux(): Float = SettingsThemeAndDisplayStore.getAmbientLux()
    fun setAmbientLux(context: Context, lux: Float) = SettingsThemeAndDisplayStore.setAmbientLux(lux)
    fun isHapticFeedbackEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isHapticFeedbackEnabled(context)
    fun setHapticFeedbackEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setHapticFeedbackEnabled(context, enabled)
    fun isSilentModeEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isSilentModeEnabled(context)
    fun setSilentModeEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setSilentModeEnabled(context, enabled)
    fun isStatusBarEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isStatusBarEnabled(context)
    fun setStatusBarEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setStatusBarEnabled(context, enabled)
    fun isDistractionFreeEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isDistractionFreeEnabled(context)
    fun setDistractionFreeEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setDistractionFreeEnabled(context, enabled)
    fun isStatusBarShowTimeLeftEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isStatusBarShowTimeLeftEnabled(context)
    fun setStatusBarShowTimeLeftEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setStatusBarShowTimeLeftEnabled(context, enabled)
    fun isFootnotePopupEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isFootnotePopupEnabled(context)
    fun setFootnotePopupEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setFootnotePopupEnabled(context, enabled)
    fun isImageZoomEnabled(context: Context): Boolean = SettingsThemeAndDisplayStore.isImageZoomEnabled(context)
    fun setImageZoomEnabled(context: Context, enabled: Boolean) = SettingsThemeAndDisplayStore.setImageZoomEnabled(context, enabled)
    fun getTapZoneScheme(context: Context): String = SettingsThemeAndDisplayStore.getTapZoneScheme(context)
    fun setTapZoneScheme(context: Context, scheme: String) = SettingsThemeAndDisplayStore.setTapZoneScheme(context, scheme)

    // Typography, Reading & Library
    fun getFontSize(context: Context): Float = SettingsTypographyAndLibraryStore.getFontSize(context)
    fun setFontSize(context: Context, size: Float) = SettingsTypographyAndLibraryStore.setFontSize(context, size)
    fun getFontFamily(context: Context): String = SettingsTypographyAndLibraryStore.getFontFamily(context)
    fun setFontFamily(context: Context, family: String) = SettingsTypographyAndLibraryStore.setFontFamily(context, family)
    fun getFontWeight(context: Context): String = SettingsTypographyAndLibraryStore.getFontWeight(context)
    fun getFontWeightAsInt(context: Context): Int = SettingsTypographyAndLibraryStore.getFontWeightAsInt(context)
    fun setFontWeight(context: Context, weight: String) = SettingsTypographyAndLibraryStore.setFontWeight(context, weight)
    fun getLineSpacing(context: Context): Float = SettingsTypographyAndLibraryStore.getLineSpacing(context)
    fun setLineSpacing(context: Context, spacing: Float) = SettingsTypographyAndLibraryStore.setLineSpacing(context, spacing)
    fun getPageAnimation(context: Context): String = SettingsTypographyAndLibraryStore.getPageAnimation(context)
    fun setPageAnimation(context: Context, mode: String) = SettingsTypographyAndLibraryStore.setPageAnimation(context, mode)
    fun isHyphenationEnabled(context: Context): Boolean = SettingsTypographyAndLibraryStore.isHyphenationEnabled(context)
    fun setHyphenationEnabled(context: Context, enabled: Boolean) = SettingsTypographyAndLibraryStore.setHyphenationEnabled(context, enabled)
    fun getLastReadBookSha1(context: Context): String? = SettingsTypographyAndLibraryStore.getLastReadBookSha1(context)
    fun setLastReadBookSha1(context: Context, sha1: String?) = SettingsTypographyAndLibraryStore.setLastReadBookSha1(context, sha1)
    fun isShowAllFormatsEnabled(context: Context): Boolean = SettingsTypographyAndLibraryStore.isShowAllFormatsEnabled(context)
    fun setShowAllFormatsEnabled(context: Context, enabled: Boolean) = SettingsTypographyAndLibraryStore.setShowAllFormatsEnabled(context, enabled)
    fun isCurrentlyReading(context: Context): Boolean = SettingsTypographyAndLibraryStore.isCurrentlyReading(context)
    fun setCurrentlyReading(context: Context, isReading: Boolean) = SettingsTypographyAndLibraryStore.setCurrentlyReading(context, isReading)
    fun getLetterSpacing(context: Context): Float = SettingsTypographyAndLibraryStore.getLetterSpacing(context)
    fun setLetterSpacing(context: Context, spacing: Float) = SettingsTypographyAndLibraryStore.setLetterSpacing(context, spacing)
    fun getWordSpacing(context: Context): Float = SettingsTypographyAndLibraryStore.getWordSpacing(context)
    fun setWordSpacing(context: Context, spacing: Float) = SettingsTypographyAndLibraryStore.setWordSpacing(context, spacing)
    fun getParagraphIndent(context: Context): Int = SettingsTypographyAndLibraryStore.getParagraphIndent(context)
    fun setParagraphIndent(context: Context, indent: Int) = SettingsTypographyAndLibraryStore.setParagraphIndent(context, indent)
    fun getLanguage(context: Context): String = SettingsTypographyAndLibraryStore.getLanguage(context)
    fun setLanguage(context: Context, lang: String) = SettingsTypographyAndLibraryStore.setLanguage(context, lang)
    fun getSortOption(context: Context): String = SettingsTypographyAndLibraryStore.getSortOption(context)
    fun setSortOption(context: Context, option: String) = SettingsTypographyAndLibraryStore.setSortOption(context, option)
    fun isLibrarySeriesGroupingEnabled(context: Context): Boolean = SettingsTypographyAndLibraryStore.isLibrarySeriesGroupingEnabled(context)
    fun setLibrarySeriesGroupingEnabled(context: Context, enabled: Boolean) = SettingsTypographyAndLibraryStore.setLibrarySeriesGroupingEnabled(context, enabled)
    fun isLibraryGridView(context: Context): Boolean = SettingsTypographyAndLibraryStore.isLibraryGridView(context)
    fun setLibraryGridView(context: Context, isGrid: Boolean) = SettingsTypographyAndLibraryStore.setLibraryGridView(context, isGrid)
    fun getTextAlignment(context: Context): String = SettingsTypographyAndLibraryStore.getTextAlignment(context)
    fun setTextAlignment(context: Context, alignment: String) = SettingsTypographyAndLibraryStore.setTextAlignment(context, alignment)
    fun getSideMarginsDp(context: Context): Int = SettingsTypographyAndLibraryStore.getSideMarginsDp(context)
    fun setSideMarginsDp(context: Context, marginsDp: Int) = SettingsTypographyAndLibraryStore.setSideMarginsDp(context, marginsDp)
    fun getReadingCharsPerMinute(context: Context): Int = SettingsTypographyAndLibraryStore.getReadingCharsPerMinute(context)
    fun setReadingCharsPerMinute(context: Context, cpm: Int) = SettingsTypographyAndLibraryStore.setReadingCharsPerMinute(context, cpm)
    fun resetReadingCharsPerMinute(context: Context) = SettingsTypographyAndLibraryStore.resetReadingCharsPerMinute(context)

    // Sleep Timer, Auto-Sync, TTS & Auto-Scroll
    fun isSleepTimerEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isSleepTimerEnabled(context)
    fun setSleepTimerEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setSleepTimerEnabled(context, enabled)
    fun getSleepTimerDuration(context: Context): Int = SettingsAudioAndSyncStore.getSleepTimerDuration(context)
    fun setSleepTimerDuration(context: Context, duration: Int) = SettingsAudioAndSyncStore.setSleepTimerDuration(context, duration)
    fun isShakeToExtendEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isShakeToExtendEnabled(context)
    fun setShakeToExtendEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setShakeToExtendEnabled(context, enabled)
    fun isAutoSyncEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isAutoSyncEnabled(context)
    fun setAutoSyncEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setAutoSyncEnabled(context, enabled)
    fun getAutoSyncIntervalDays(context: Context): Int = SettingsAudioAndSyncStore.getAutoSyncIntervalDays(context)
    fun setAutoSyncIntervalDays(context: Context, days: Int) = SettingsAudioAndSyncStore.setAutoSyncIntervalDays(context, days)
    fun getAutoSyncStartTime(context: Context): String = SettingsAudioAndSyncStore.getAutoSyncStartTime(context)
    fun setAutoSyncStartTime(context: Context, time: String) = SettingsAudioAndSyncStore.setAutoSyncStartTime(context, time)
    fun isKaraDavAutoSyncEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isKaraDavAutoSyncEnabled(context)
    fun setKaraDavAutoSyncEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setKaraDavAutoSyncEnabled(context, enabled)
    fun getKaraDavAutoSyncIntervalDays(context: Context): Int = SettingsAudioAndSyncStore.getKaraDavAutoSyncIntervalDays(context)
    fun setKaraDavAutoSyncIntervalDays(context: Context, days: Int) = SettingsAudioAndSyncStore.setKaraDavAutoSyncIntervalDays(context, days)
    fun getKaraDavAutoSyncStartTime(context: Context): String = SettingsAudioAndSyncStore.getKaraDavAutoSyncStartTime(context)
    fun setKaraDavAutoSyncStartTime(context: Context, time: String) = SettingsAudioAndSyncStore.setKaraDavAutoSyncStartTime(context, time)
    fun isAnyAutoSyncEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isAnyAutoSyncEnabled(context)
    fun getTtsSpeechRate(context: Context): Float = SettingsAudioAndSyncStore.getTtsSpeechRate(context)
    fun setTtsSpeechRate(context: Context, rate: Float) = SettingsAudioAndSyncStore.setTtsSpeechRate(context, rate)
    fun getTtsPitch(context: Context): Float = SettingsAudioAndSyncStore.getTtsPitch(context)
    fun setTtsPitch(context: Context, pitch: Float) = SettingsAudioAndSyncStore.setTtsPitch(context, pitch)
    fun getTtsVoiceName(context: Context): String = SettingsAudioAndSyncStore.getTtsVoiceName(context)
    fun setTtsVoiceName(context: Context, voiceName: String) = SettingsAudioAndSyncStore.setTtsVoiceName(context, voiceName)
    fun isTtsHighlightEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isTtsHighlightEnabled(context)
    fun setTtsHighlightEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setTtsHighlightEnabled(context, enabled)
    fun getTtsHighlightColor(context: Context): String = SettingsAudioAndSyncStore.getTtsHighlightColor(context)
    fun setTtsHighlightColor(context: Context, colorKey: String) = SettingsAudioAndSyncStore.setTtsHighlightColor(context, colorKey)
    fun isAutoScrollEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isAutoScrollEnabled(context)
    fun setAutoScrollEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setAutoScrollEnabled(context, enabled)
    fun getAutoScrollSecondsPerPage(context: Context): Int = SettingsAudioAndSyncStore.getAutoScrollSecondsPerPage(context)
    fun setAutoScrollSecondsPerPage(context: Context, seconds: Int) = SettingsAudioAndSyncStore.setAutoScrollSecondsPerPage(context, seconds)
    fun isTtsSleepFadeOutEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isTtsSleepFadeOutEnabled(context)
    fun setTtsSleepFadeOutEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setTtsSleepFadeOutEnabled(context, enabled)
    fun isTtsStopAtChapterEndEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isTtsStopAtChapterEndEnabled(context)
    fun setTtsStopAtChapterEndEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setTtsStopAtChapterEndEnabled(context, enabled)
    fun isTtsSmartCleanupEnabled(context: Context): Boolean = SettingsAudioAndSyncStore.isTtsSmartCleanupEnabled(context)
    fun setTtsSmartCleanupEnabled(context: Context, enabled: Boolean) = SettingsAudioAndSyncStore.setTtsSmartCleanupEnabled(context, enabled)

    fun applyLocale(context: Context): Context {
        val lang = getLanguage(context)
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        if (context is Application) {
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(config, context.resources.displayMetrics)
            return context
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            return context.createConfigurationContext(config)
        } else {
            @Suppress("DEPRECATION")
            config.locale = locale
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(config, context.resources.displayMetrics)
            return context
        }
    }
}
