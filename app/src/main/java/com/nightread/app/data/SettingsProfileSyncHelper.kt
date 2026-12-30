package com.nightread.app.data

import android.content.Context

internal object SettingsProfileSyncHelper {
    const val KEY_PROFILE_MODIFIED_AT = "sync_profile_modified_at"

    fun exportProfileSyncPayload(
        context: Context,
        deviceName: String
    ): ProfileSettingsSyncPayload {
        val updatedAt = SettingsManager.getProfileModifiedAt(context).takeIf { it > 0L } ?: System.currentTimeMillis()
        return ProfileSettingsSyncPayload(
            version = 1,
            updatedAt = updatedAt,
            deviceName = deviceName,
            theme = SettingsManager.getTheme(context),
            readingTheme = SettingsManager.getReadingTheme(context),
            userPreferredDayTheme = SettingsManager.getUserPreferredDayTheme(context),
            userPreferredNightTheme = SettingsManager.getUserPreferredNightTheme(context),
            appAutoTheme = SettingsManager.isAppAutoThemeEnabled(context),
            readerAutoTheme = SettingsManager.isReaderAutoThemeEnabled(context),
            fontSize = SettingsManager.getFontSize(context),
            fontFamily = SettingsManager.getFontFamily(context),
            fontWeight = SettingsManager.getFontWeight(context),
            lineSpacing = SettingsManager.getLineSpacing(context),
            letterSpacing = SettingsManager.getLetterSpacing(context),
            wordSpacing = SettingsManager.getWordSpacing(context),
            paragraphIndent = SettingsManager.getParagraphIndent(context),
            textAlignment = SettingsManager.getTextAlignment(context),
            sideMarginsDp = SettingsManager.getSideMarginsDp(context),
            hyphenationEnabled = SettingsManager.isHyphenationEnabled(context),
            pageAnimation = SettingsManager.getPageAnimation(context),
            amberFilterEnabled = SettingsManager.isAmberFilterEnabled(context),
            amberFilterIntensity = SettingsManager.getAmberFilterIntensity(context),
            extraDimEnabled = SettingsManager.isExtraDimEnabled(context),
            extraDimIntensity = SettingsManager.getExtraDimIntensity(context),
            hapticFeedbackEnabled = SettingsManager.isHapticFeedbackEnabled(context),
            silentModeEnabled = SettingsManager.isSilentModeEnabled(context),
            statusBarEnabled = SettingsManager.isStatusBarEnabled(context),
            statusBarShowTimeLeft = SettingsManager.isStatusBarShowTimeLeftEnabled(context),
            distractionFreeMode = SettingsManager.isDistractionFreeEnabled(context),
            footnotePopupEnabled = SettingsManager.isFootnotePopupEnabled(context),
            imageZoomEnabled = SettingsManager.isImageZoomEnabled(context),
            tapZoneScheme = SettingsManager.getTapZoneScheme(context),
            sleepTimerEnabled = SettingsManager.isSleepTimerEnabled(context),
            sleepTimerDuration = SettingsManager.getSleepTimerDuration(context),
            shakeToExtendEnabled = SettingsManager.isShakeToExtendEnabled(context),
            autoScrollSecondsPerPage = SettingsManager.getAutoScrollSecondsPerPage(context),
            readingCharsPerMinute = SettingsManager.getReadingCharsPerMinute(context),
            ttsSpeechRate = SettingsManager.getTtsSpeechRate(context),
            ttsPitch = SettingsManager.getTtsPitch(context),
            ttsVoiceName = SettingsManager.getTtsVoiceName(context),
            ttsHighlightEnabled = SettingsManager.isTtsHighlightEnabled(context),
            ttsHighlightColor = SettingsManager.getTtsHighlightColor(context),
            ttsSleepFadeOutEnabled = SettingsManager.isTtsSleepFadeOutEnabled(context),
            ttsStopAtChapterEnd = SettingsManager.isTtsStopAtChapterEndEnabled(context),
            ttsSmartCleanupEnabled = SettingsManager.isTtsSmartCleanupEnabled(context),
            librarySortOption = SettingsManager.getSortOption(context),
            libraryGroupSeries = SettingsManager.isLibrarySeriesGroupingEnabled(context),
            libraryGridView = SettingsManager.isLibraryGridView(context),
            showAllFormats = SettingsManager.isShowAllFormatsEnabled(context)
        )
    }

    fun applyRemoteProfileSyncPayload(
        context: Context,
        payload: ProfileSettingsSyncPayload
    ): Boolean {
        val localUpdated = SettingsManager.getProfileModifiedAt(context)
        if (payload.updatedAt <= 0L || payload.updatedAt <= localUpdated) {
            return false
        }
        val appContext = context.applicationContext ?: context
        val validAlignment = when (payload.textAlignment) {
            "left", "center", "right" -> payload.textAlignment
            else -> "justify"
        }
        val validTtsColor = when (payload.ttsHighlightColor) {
            "blue", "green", "purple" -> payload.ttsHighlightColor
            else -> "gold"
        }
        val validTapScheme = when (payload.tapZoneScheme) {
            SettingsManager.TAP_ZONE_ONE_HAND,
            SettingsManager.TAP_ZONE_NEXT_EVERYWHERE,
            SettingsManager.TAP_ZONE_DISABLED -> payload.tapZoneScheme
            else -> SettingsManager.TAP_ZONE_CLASSIC
        }
        val clampedFontSize = payload.fontSize.coerceIn(10f, 40f)
        val clampedLineSpacing = payload.lineSpacing.coerceIn(0.8f, 3.0f)
        val clampedMargins = payload.sideMarginsDp.coerceIn(4, 40)
        val clampedScrollSec = payload.autoScrollSecondsPerPage.coerceIn(5, 90)
        val clampedCpm = payload.readingCharsPerMinute.coerceIn(
            ReadingTimeEstimator.MIN_CHARS_PER_MINUTE,
            ReadingTimeEstimator.MAX_CHARS_PER_MINUTE
        )
        val clampedSpeechRate = payload.ttsSpeechRate.coerceIn(0.75f, 2.0f)
        val clampedPitch = payload.ttsPitch.coerceIn(0.7f, 1.4f)

        SettingsManager.isApplyingRemoteSync = true
        try {
            SettingsThemeAndDisplayStore.applyCachedFromProfile(payload, validTapScheme)
            SettingsTypographyAndLibraryStore.applyCachedFromProfile(
                payload = payload,
                clampedFontSize = clampedFontSize,
                clampedLineSpacing = clampedLineSpacing,
                validAlignment = validAlignment,
                clampedMargins = clampedMargins,
                clampedCpm = clampedCpm
            )
            SettingsAudioAndSyncStore.applyCachedFromProfile(
                payload = payload,
                clampedScrollSec = clampedScrollSec,
                clampedSpeechRate = clampedSpeechRate,
                clampedPitch = clampedPitch,
                validTtsColor = validTtsColor
            )

            SettingsManager.getPrefsInternal(appContext).edit()
                .putString(SettingsManager.KEY_THEME, payload.theme)
                .putString(SettingsManager.KEY_READING_THEME, payload.readingTheme)
                .putString("user_preferred_day_theme", payload.userPreferredDayTheme)
                .putString("user_preferred_night_theme", payload.userPreferredNightTheme)
                .putBoolean(SettingsManager.KEY_APP_AUTO_THEME, payload.appAutoTheme)
                .putBoolean(SettingsManager.KEY_READER_AUTO_THEME, payload.readerAutoTheme)
                .putFloat(SettingsManager.KEY_FONT_SIZE, clampedFontSize)
                .putString(SettingsManager.KEY_FONT_FAMILY, payload.fontFamily)
                .putString(SettingsManager.KEY_FONT_WEIGHT, payload.fontWeight)
                .putFloat(SettingsManager.KEY_LINE_SPACING, clampedLineSpacing)
                .putFloat(SettingsManager.KEY_LETTER_SPACING, payload.letterSpacing)
                .putFloat(SettingsManager.KEY_WORD_SPACING, payload.wordSpacing)
                .putInt(SettingsManager.KEY_PARAGRAPH_INDENT, payload.paragraphIndent)
                .putString(SettingsManager.KEY_TEXT_ALIGNMENT, validAlignment)
                .putInt(SettingsManager.KEY_SIDE_MARGINS_DP, clampedMargins)
                .putBoolean(SettingsManager.KEY_HYPHENATION_ENABLED, payload.hyphenationEnabled)
                .putString(SettingsManager.KEY_PAGE_ANIMATION, payload.pageAnimation)
                .putBoolean(SettingsManager.KEY_AMBER_FILTER_ENABLED, payload.amberFilterEnabled)
                .putInt(SettingsManager.KEY_AMBER_FILTER_INTENSITY, payload.amberFilterIntensity)
                .putBoolean(SettingsManager.KEY_EXTRA_DIM_ENABLED, payload.extraDimEnabled)
                .putInt(SettingsManager.KEY_EXTRA_DIM_INTENSITY, payload.extraDimIntensity)
                .putBoolean(SettingsManager.KEY_HAPTIC_FEEDBACK_ENABLED, payload.hapticFeedbackEnabled)
                .putBoolean(SettingsManager.KEY_SILENT_MODE_ENABLED, payload.silentModeEnabled)
                .putBoolean(SettingsManager.KEY_STATUS_BAR_ENABLED, payload.statusBarEnabled)
                .putBoolean(SettingsManager.KEY_STATUS_BAR_SHOW_TIME_LEFT, payload.statusBarShowTimeLeft)
                .putBoolean(SettingsManager.KEY_DISTRACTION_FREE_MODE, payload.distractionFreeMode)
                .putBoolean(SettingsManager.KEY_FOOTNOTE_POPUP_ENABLED, payload.footnotePopupEnabled)
                .putBoolean(SettingsManager.KEY_IMAGE_ZOOM_ENABLED, payload.imageZoomEnabled)
                .putString(SettingsManager.KEY_TAP_ZONE_SCHEME, validTapScheme)
                .putBoolean(SettingsManager.KEY_SLEEP_TIMER_ENABLED, payload.sleepTimerEnabled)
                .putInt(SettingsManager.KEY_SLEEP_TIMER_DURATION, payload.sleepTimerDuration)
                .putBoolean(SettingsManager.KEY_SHAKE_TO_EXTEND_ENABLED, payload.shakeToExtendEnabled)
                .putInt(SettingsManager.KEY_AUTO_SCROLL_SECONDS_PER_PAGE, clampedScrollSec)
                .putInt(SettingsManager.KEY_READING_CHARS_PER_MINUTE, clampedCpm)
                .putFloat(SettingsManager.KEY_TTS_SPEECH_RATE, clampedSpeechRate)
                .putFloat(SettingsManager.KEY_TTS_PITCH, clampedPitch)
                .putString(SettingsManager.KEY_TTS_VOICE_NAME, payload.ttsVoiceName.trim())
                .putBoolean(SettingsManager.KEY_TTS_HIGHLIGHT_ENABLED, payload.ttsHighlightEnabled)
                .putString(SettingsManager.KEY_TTS_HIGHLIGHT_COLOR, validTtsColor)
                .putBoolean(SettingsManager.KEY_TTS_SLEEP_FADE_OUT_ENABLED, payload.ttsSleepFadeOutEnabled)
                .putBoolean(SettingsManager.KEY_TTS_STOP_AT_CHAPTER_END, payload.ttsStopAtChapterEnd)
                .putBoolean(SettingsManager.KEY_TTS_SMART_CLEANUP_ENABLED, payload.ttsSmartCleanupEnabled)
                .putString(
                    SettingsManager.KEY_SORT_OPTION,
                    when (payload.librarySortOption) {
                        SettingsManager.SORT_TITLE_ASC,
                        SettingsManager.SORT_TITLE_DESC,
                        SettingsManager.SORT_AUTHOR_ASC,
                        SettingsManager.SORT_AUTHOR_DESC,
                        SettingsManager.SORT_DATE_DESC,
                        SettingsManager.SORT_DATE_ASC,
                        SettingsManager.SORT_PROGRESS_DESC,
                        SettingsManager.SORT_PROGRESS_ASC,
                        SettingsManager.SORT_RECOMMENDED -> payload.librarySortOption
                        else -> SettingsManager.SORT_DATE_DESC
                    }
                )
                .putBoolean(SettingsManager.KEY_LIBRARY_GROUP_SERIES, payload.libraryGroupSeries)
                .putBoolean(SettingsManager.KEY_LIBRARY_GRID_VIEW, payload.libraryGridView)
                .putBoolean(SettingsManager.KEY_SHOW_ALL_FORMATS, payload.showAllFormats)
                .putLong(KEY_PROFILE_MODIFIED_AT, payload.updatedAt)
                .apply()
        } finally {
            SettingsManager.isApplyingRemoteSync = false
        }
        SettingsManager.notifyChanged()
        SettingsManager.notifyTtsChanged()
        SettingsManager.notifyAutoScrollChanged()
        return true
    }
}
