package com.nightread.app.data

import android.content.Context

internal object SettingsTypographyAndLibraryStore {
    private var cachedFontSize: Float? = null
    private var cachedFontFamily: String? = null
    private var cachedFontWeight: String? = null
    private var cachedLineSpacing: Float? = null
    private var cachedLetterSpacing: Float? = null
    private var cachedWordSpacing: Float? = null
    private var cachedParagraphIndent: Int? = null
    private var cachedTextAlignment: String? = null
    private var cachedSideMarginsDp: Int? = null
    private var cachedPageAnimation: String? = null
    private var cachedHyphenationEnabled: Boolean? = null
    private var cachedShowAllFormats: Boolean? = null
    private var cachedLanguage: String? = null
    private var cachedLibraryGroupSeries: Boolean? = null
    private var cachedLibraryGridView: Boolean? = null
    private var cachedReadingCharsPerMinute: Int? = null

    fun applyCachedFromProfile(
        payload: ProfileSettingsSyncPayload,
        clampedFontSize: Float,
        clampedLineSpacing: Float,
        validAlignment: String,
        clampedMargins: Int,
        clampedCpm: Int
    ) {
        cachedFontSize = clampedFontSize
        cachedFontFamily = payload.fontFamily
        cachedFontWeight = payload.fontWeight
        cachedLineSpacing = clampedLineSpacing
        cachedLetterSpacing = payload.letterSpacing
        cachedWordSpacing = payload.wordSpacing
        cachedParagraphIndent = payload.paragraphIndent
        cachedTextAlignment = validAlignment
        cachedSideMarginsDp = clampedMargins
        cachedHyphenationEnabled = payload.hyphenationEnabled
        cachedPageAnimation = payload.pageAnimation
        cachedReadingCharsPerMinute = clampedCpm
        cachedLibraryGroupSeries = payload.libraryGroupSeries
        cachedLibraryGridView = payload.libraryGridView
        cachedShowAllFormats = payload.showAllFormats
    }

    fun getFontSize(context: Context): Float {
        cachedFontSize?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_FONT_SIZE, 18f)
        cachedFontSize = loaded
        return loaded
    }

    fun setFontSize(context: Context, size: Float) {
        if (cachedFontSize == size) return
        cachedFontSize = size
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_FONT_SIZE, size).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getFontFamily(context: Context): String {
        cachedFontFamily?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_FONT_FAMILY, "Roboto") ?: "Roboto"
        cachedFontFamily = loaded
        return loaded
    }

    fun setFontFamily(context: Context, family: String) {
        if (cachedFontFamily == family) return
        cachedFontFamily = family
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_FONT_FAMILY, family).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getFontWeight(context: Context): String {
        cachedFontWeight?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_FONT_WEIGHT, "400") ?: "400"
        cachedFontWeight = loaded
        return loaded
    }

    fun getFontWeightAsInt(context: Context): Int {
        val weightStr = getFontWeight(context)
        return weightStr.toIntOrNull() ?: when (weightStr) {
            "Normal" -> 400
            "Medium" -> 500
            "Bold" -> 700
            "ExtraBold" -> 800
            else -> 400
        }
    }

    fun setFontWeight(context: Context, weight: String) {
        if (cachedFontWeight == weight) return
        cachedFontWeight = weight
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_FONT_WEIGHT, weight).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getLineSpacing(context: Context): Float {
        cachedLineSpacing?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_LINE_SPACING, 1.2f)
        cachedLineSpacing = loaded
        return loaded
    }

    fun setLineSpacing(context: Context, spacing: Float) {
        if (cachedLineSpacing == spacing) return
        cachedLineSpacing = spacing
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_LINE_SPACING, spacing).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getPageAnimation(context: Context): String {
        cachedPageAnimation?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_PAGE_ANIMATION, "slide") ?: "slide"
        cachedPageAnimation = loaded
        return loaded
    }

    fun setPageAnimation(context: Context, mode: String) {
        if (cachedPageAnimation == mode) return
        cachedPageAnimation = mode
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_PAGE_ANIMATION, mode).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isHyphenationEnabled(context: Context): Boolean {
        cachedHyphenationEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_HYPHENATION_ENABLED, true)
        cachedHyphenationEnabled = loaded
        return loaded
    }

    fun setHyphenationEnabled(context: Context, enabled: Boolean) {
        if (cachedHyphenationEnabled == enabled) return
        cachedHyphenationEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_HYPHENATION_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getLastReadBookSha1(context: Context): String? {
        return SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_LAST_READ_BOOK_SHA1, null)
    }

    fun setLastReadBookSha1(context: Context, sha1: String?) {
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_LAST_READ_BOOK_SHA1, sha1).apply()
    }

    fun isShowAllFormatsEnabled(context: Context): Boolean {
        cachedShowAllFormats?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_SHOW_ALL_FORMATS, false)
        cachedShowAllFormats = loaded
        return loaded
    }

    fun setShowAllFormatsEnabled(context: Context, enabled: Boolean) {
        if (cachedShowAllFormats == enabled) return
        cachedShowAllFormats = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_SHOW_ALL_FORMATS, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isCurrentlyReading(context: Context): Boolean {
        return SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_IS_READING, false)
    }

    fun setCurrentlyReading(context: Context, isReading: Boolean) {
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_IS_READING, isReading).apply()
    }

    fun getLetterSpacing(context: Context): Float {
        cachedLetterSpacing?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_LETTER_SPACING, 0.0f)
        cachedLetterSpacing = loaded
        return loaded
    }

    fun setLetterSpacing(context: Context, spacing: Float) {
        if (cachedLetterSpacing == spacing) return
        cachedLetterSpacing = spacing
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_LETTER_SPACING, spacing).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getWordSpacing(context: Context): Float {
        cachedWordSpacing?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_WORD_SPACING, 0.0f)
        cachedWordSpacing = loaded
        return loaded
    }

    fun setWordSpacing(context: Context, spacing: Float) {
        if (cachedWordSpacing == spacing) return
        cachedWordSpacing = spacing
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_WORD_SPACING, spacing).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getParagraphIndent(context: Context): Int {
        cachedParagraphIndent?.let { return it }
        // Default 12dp indent is standard and beautiful for literature reading
        val loaded = SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_PARAGRAPH_INDENT, 12)
        cachedParagraphIndent = loaded
        return loaded
    }

    fun setParagraphIndent(context: Context, indent: Int) {
        if (cachedParagraphIndent == indent) return
        cachedParagraphIndent = indent
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_PARAGRAPH_INDENT, indent).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getLanguage(context: Context): String {
        cachedLanguage?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_LANGUAGE, "ru") ?: "ru"
        cachedLanguage = loaded
        return loaded
    }

    fun setLanguage(context: Context, lang: String) {
        if (cachedLanguage == lang) return
        cachedLanguage = lang
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_LANGUAGE, lang).apply()
        SettingsManager.notifyChanged()
    }

    fun getSortOption(context: Context): String {
        return SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_SORT_OPTION, SettingsManager.SORT_DATE_DESC)
            ?: SettingsManager.SORT_DATE_DESC
    }

    fun setSortOption(context: Context, option: String) {
        val current = getSortOption(context)
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_SORT_OPTION, option).apply()
        if (current != option) {
            SettingsManager.touchProfileModifiedInternal(context)
        }
        SettingsManager.notifyChanged()
    }

    fun isLibrarySeriesGroupingEnabled(context: Context): Boolean {
        cachedLibraryGroupSeries?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_LIBRARY_GROUP_SERIES, false)
        cachedLibraryGroupSeries = loaded
        return loaded
    }

    fun setLibrarySeriesGroupingEnabled(context: Context, enabled: Boolean) {
        if (cachedLibraryGroupSeries == enabled) return
        cachedLibraryGroupSeries = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_LIBRARY_GROUP_SERIES, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isLibraryGridView(context: Context): Boolean {
        cachedLibraryGridView?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_LIBRARY_GRID_VIEW, true)
        cachedLibraryGridView = loaded
        return loaded
    }

    fun setLibraryGridView(context: Context, isGrid: Boolean) {
        if (cachedLibraryGridView == isGrid) return
        cachedLibraryGridView = isGrid
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_LIBRARY_GRID_VIEW, isGrid).apply()
        SettingsManager.touchProfileModifiedInternal(context)
    }

    fun getTextAlignment(context: Context): String {
        cachedTextAlignment?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_TEXT_ALIGNMENT, "justify") ?: "justify"
        cachedTextAlignment = loaded
        return loaded
    }

    fun setTextAlignment(context: Context, alignment: String) {
        val valid = when (alignment) {
            "left", "center", "right" -> alignment
            else -> "justify"
        }
        if (cachedTextAlignment == valid) return
        cachedTextAlignment = valid
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_TEXT_ALIGNMENT, valid).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getSideMarginsDp(context: Context): Int {
        cachedSideMarginsDp?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_SIDE_MARGINS_DP, 12).coerceIn(4, 40)
        cachedSideMarginsDp = loaded
        return loaded
    }

    fun setSideMarginsDp(context: Context, marginsDp: Int) {
        val clamped = marginsDp.coerceIn(4, 40)
        if (cachedSideMarginsDp == clamped) return
        cachedSideMarginsDp = clamped
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_SIDE_MARGINS_DP, clamped).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getReadingCharsPerMinute(context: Context): Int {
        cachedReadingCharsPerMinute?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context)
            .getInt(SettingsManager.KEY_READING_CHARS_PER_MINUTE, ReadingTimeEstimator.DEFAULT_CHARS_PER_MINUTE)
            .coerceIn(ReadingTimeEstimator.MIN_CHARS_PER_MINUTE, ReadingTimeEstimator.MAX_CHARS_PER_MINUTE)
        cachedReadingCharsPerMinute = loaded
        return loaded
    }

    fun setReadingCharsPerMinute(context: Context, cpm: Int) {
        val clamped = cpm.coerceIn(ReadingTimeEstimator.MIN_CHARS_PER_MINUTE, ReadingTimeEstimator.MAX_CHARS_PER_MINUTE)
        if (cachedReadingCharsPerMinute == clamped) return
        cachedReadingCharsPerMinute = clamped
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_READING_CHARS_PER_MINUTE, clamped).apply()
    }

    fun resetReadingCharsPerMinute(context: Context) {
        cachedReadingCharsPerMinute = ReadingTimeEstimator.DEFAULT_CHARS_PER_MINUTE
        SettingsManager.getPrefsInternal(context).edit()
            .putInt(SettingsManager.KEY_READING_CHARS_PER_MINUTE, ReadingTimeEstimator.DEFAULT_CHARS_PER_MINUTE)
            .apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }
}
