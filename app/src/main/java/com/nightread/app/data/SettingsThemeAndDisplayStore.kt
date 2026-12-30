package com.nightread.app.data

import android.content.Context

internal object SettingsThemeAndDisplayStore {
    private var cachedTheme: String? = null
    private var cachedPrevTheme: String? = null
    private var cachedBrightness: Float? = null
    private var cachedReadingTheme: String? = null
    private var cachedUserPreferredDayTheme: String? = null
    private var cachedUserPreferredNightTheme: String? = null
    private var cachedAppAutoTheme: Boolean? = null
    private var cachedReaderAutoTheme: Boolean? = null
    private var cachedAutoBrightness: Boolean? = null
    private var cachedAmberFilterEnabled: Boolean? = null
    private var cachedAmberFilterIntensity: Int? = null
    private var cachedExtraDimEnabled: Boolean? = null
    private var cachedExtraDimIntensity: Int? = null
    private var cachedHapticFeedbackEnabled: Boolean? = null
    private var cachedSilentModeEnabled: Boolean? = null
    private var cachedStatusBarEnabled: Boolean? = null
    private var cachedStatusBarShowTimeLeft: Boolean? = null
    private var cachedDistractionFreeEnabled: Boolean? = null
    private var cachedFootnotePopupEnabled: Boolean? = null
    private var cachedImageZoomEnabled: Boolean? = null
    private var cachedTapZoneScheme: String? = null
    private var ambientLux: Float = 100f

    fun applyCachedFromProfile(
        payload: ProfileSettingsSyncPayload,
        validTapScheme: String
    ) {
        cachedTheme = payload.theme
        cachedReadingTheme = payload.readingTheme
        cachedUserPreferredDayTheme = payload.userPreferredDayTheme
        cachedUserPreferredNightTheme = payload.userPreferredNightTheme
        cachedAppAutoTheme = payload.appAutoTheme
        cachedReaderAutoTheme = payload.readerAutoTheme
        cachedAmberFilterEnabled = payload.amberFilterEnabled
        cachedAmberFilterIntensity = payload.amberFilterIntensity
        cachedExtraDimEnabled = payload.extraDimEnabled
        cachedExtraDimIntensity = payload.extraDimIntensity
        cachedHapticFeedbackEnabled = payload.hapticFeedbackEnabled
        cachedSilentModeEnabled = payload.silentModeEnabled
        cachedStatusBarEnabled = payload.statusBarEnabled
        cachedStatusBarShowTimeLeft = payload.statusBarShowTimeLeft
        cachedDistractionFreeEnabled = payload.distractionFreeMode
        cachedFootnotePopupEnabled = payload.footnotePopupEnabled
        cachedImageZoomEnabled = payload.imageZoomEnabled
        cachedTapZoneScheme = validTapScheme
    }

    fun isAppAutoThemeEnabled(context: Context): Boolean {
        cachedAppAutoTheme?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_APP_AUTO_THEME, false)
        cachedAppAutoTheme = loaded
        return loaded
    }

    fun setAppAutoThemeEnabled(context: Context, enabled: Boolean) {
        if (cachedAppAutoTheme == enabled) return
        cachedAppAutoTheme = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_APP_AUTO_THEME, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isReaderAutoThemeEnabled(context: Context): Boolean {
        cachedReaderAutoTheme?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_READER_AUTO_THEME, false)
        cachedReaderAutoTheme = loaded
        return loaded
    }

    fun setReaderAutoThemeEnabled(context: Context, enabled: Boolean) {
        if (cachedReaderAutoTheme == enabled) return
        cachedReaderAutoTheme = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_READER_AUTO_THEME, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isAutoBrightnessEnabled(context: Context): Boolean {
        cachedAutoBrightness?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_AUTO_BRIGHTNESS, false)
        cachedAutoBrightness = loaded
        return loaded
    }

    fun setAutoBrightnessEnabled(context: Context, enabled: Boolean) {
        if (cachedAutoBrightness == enabled) return
        cachedAutoBrightness = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_AUTO_BRIGHTNESS, enabled).apply()
        SettingsManager.notifyChanged()
    }

    fun isAmberFilterEnabled(context: Context): Boolean {
        cachedAmberFilterEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_AMBER_FILTER_ENABLED, false)
        cachedAmberFilterEnabled = loaded
        return loaded
    }

    fun setAmberFilterEnabled(context: Context, enabled: Boolean) {
        if (cachedAmberFilterEnabled == enabled) return
        cachedAmberFilterEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_AMBER_FILTER_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getAmberFilterIntensity(context: Context): Int {
        cachedAmberFilterIntensity?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_AMBER_FILTER_INTENSITY, 30)
        cachedAmberFilterIntensity = loaded
        return loaded
    }

    fun setAmberFilterIntensity(context: Context, intensity: Int) {
        if (cachedAmberFilterIntensity == intensity) return
        cachedAmberFilterIntensity = intensity
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_AMBER_FILTER_INTENSITY, intensity).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isExtraDimEnabled(context: Context): Boolean {
        cachedExtraDimEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_EXTRA_DIM_ENABLED, false)
        cachedExtraDimEnabled = loaded
        return loaded
    }

    fun setExtraDimEnabled(context: Context, enabled: Boolean) {
        if (cachedExtraDimEnabled == enabled) return
        cachedExtraDimEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_EXTRA_DIM_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getExtraDimIntensity(context: Context): Int {
        cachedExtraDimIntensity?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getInt(SettingsManager.KEY_EXTRA_DIM_INTENSITY, 40)
        cachedExtraDimIntensity = loaded
        return loaded
    }

    fun setExtraDimIntensity(context: Context, intensity: Int) {
        if (cachedExtraDimIntensity == intensity) return
        cachedExtraDimIntensity = intensity
        SettingsManager.getPrefsInternal(context).edit().putInt(SettingsManager.KEY_EXTRA_DIM_INTENSITY, intensity).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getTheme(context: Context): String {
        cachedTheme?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_THEME, "dark") ?: "dark"
        cachedTheme = loaded
        return loaded
    }

    fun setTheme(context: Context, theme: String) {
        if (cachedTheme == theme) return
        cachedTheme = theme
        val prefs = SettingsManager.getPrefsInternal(context)
        if (theme != "dark") {
            cachedPrevTheme = theme
            prefs.edit().putString(SettingsManager.KEY_PREVIOUS_THEME, theme).apply()
        }
        prefs.edit().putString(SettingsManager.KEY_THEME, theme).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getPreviousTheme(context: Context): String {
        cachedPrevTheme?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_PREVIOUS_THEME, "light") ?: "light"
        cachedPrevTheme = loaded
        return loaded
    }

    fun getBrightness(context: Context): Float {
        cachedBrightness?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getFloat(SettingsManager.KEY_BRIGHTNESS, -1f)
        cachedBrightness = loaded
        return loaded
    }

    fun setBrightness(context: Context, brightness: Float) {
        if (cachedBrightness == brightness) return
        cachedBrightness = brightness
        SettingsManager.getPrefsInternal(context).edit().putFloat(SettingsManager.KEY_BRIGHTNESS, brightness).apply()
    }

    fun getReadingTheme(context: Context): String {
        cachedReadingTheme?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_READING_THEME, "sepia") ?: "sepia"
        cachedReadingTheme = loaded
        return loaded
    }

    fun isNightTheme(theme: String): Boolean {
        return theme == "dark" || theme == "amoled" || theme == "contrast"
    }

    fun setReadingTheme(context: Context, theme: String) {
        cachedReadingTheme = theme
        cachedReaderAutoTheme = false
        cachedAppAutoTheme = false
        val editor = SettingsManager.getPrefsInternal(context).edit()
            .putString(SettingsManager.KEY_READING_THEME, theme)
            .putBoolean(SettingsManager.KEY_READER_AUTO_THEME, false)
            .putBoolean(SettingsManager.KEY_APP_AUTO_THEME, false)

        if (isNightTheme(theme)) {
            cachedUserPreferredNightTheme = theme
            editor.putString("user_preferred_night_theme", theme)
        } else {
            cachedUserPreferredDayTheme = theme
            editor.putString("user_preferred_day_theme", theme)
        }

        editor.apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getUserPreferredDayTheme(context: Context): String {
        cachedUserPreferredDayTheme?.let { return it }
        val stored = SettingsManager.getPrefsInternal(context).getString("user_preferred_day_theme", null)
        val loaded = stored ?: run {
            val current = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_READING_THEME, "sepia") ?: "sepia"
            if (!isNightTheme(current)) current else "sepia"
        }
        cachedUserPreferredDayTheme = loaded
        return loaded
    }

    fun getUserPreferredNightTheme(context: Context): String {
        cachedUserPreferredNightTheme?.let { return it }
        val stored = SettingsManager.getPrefsInternal(context).getString("user_preferred_night_theme", null)
        val loaded = stored ?: run {
            val current = SettingsManager.getPrefsInternal(context).getString(SettingsManager.KEY_READING_THEME, "dark") ?: "dark"
            if (isNightTheme(current)) current else "dark"
        }
        cachedUserPreferredNightTheme = loaded
        return loaded
    }

    fun setAutoReadingTheme(context: Context, theme: String) {
        if (cachedReadingTheme == theme) return
        cachedReadingTheme = theme
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_READING_THEME, theme).apply()
        SettingsManager.notifyChanged()
    }

    fun getAmbientLux(): Float = ambientLux

    fun setAmbientLux(lux: Float) {
        val oldBand = when {
            ambientLux < 10f -> 0
            ambientLux <= 150f -> 1
            else -> 2
        }
        val newBand = when {
            lux < 10f -> 0
            lux <= 150f -> 1
            else -> 2
        }
        ambientLux = lux
        if (oldBand != newBand) {
            SettingsManager.notifyChanged()
        }
    }

    fun isHapticFeedbackEnabled(context: Context): Boolean {
        cachedHapticFeedbackEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_HAPTIC_FEEDBACK_ENABLED, true)
        cachedHapticFeedbackEnabled = loaded
        return loaded
    }

    fun setHapticFeedbackEnabled(context: Context, enabled: Boolean) {
        if (cachedHapticFeedbackEnabled == enabled) return
        cachedHapticFeedbackEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_HAPTIC_FEEDBACK_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isSilentModeEnabled(context: Context): Boolean {
        cachedSilentModeEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_SILENT_MODE_ENABLED, false)
        cachedSilentModeEnabled = loaded
        return loaded
    }

    fun setSilentModeEnabled(context: Context, enabled: Boolean) {
        if (cachedSilentModeEnabled == enabled) return
        cachedSilentModeEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_SILENT_MODE_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isStatusBarEnabled(context: Context): Boolean {
        cachedStatusBarEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_STATUS_BAR_ENABLED, true)
        cachedStatusBarEnabled = loaded
        return loaded
    }

    fun setStatusBarEnabled(context: Context, enabled: Boolean) {
        if (cachedStatusBarEnabled == enabled) return
        cachedStatusBarEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_STATUS_BAR_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isDistractionFreeEnabled(context: Context): Boolean {
        cachedDistractionFreeEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_DISTRACTION_FREE_MODE, false)
        cachedDistractionFreeEnabled = loaded
        return loaded
    }

    fun setDistractionFreeEnabled(context: Context, enabled: Boolean) {
        if (cachedDistractionFreeEnabled == enabled) return
        cachedDistractionFreeEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_DISTRACTION_FREE_MODE, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isStatusBarShowTimeLeftEnabled(context: Context): Boolean {
        cachedStatusBarShowTimeLeft?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_STATUS_BAR_SHOW_TIME_LEFT, true)
        cachedStatusBarShowTimeLeft = loaded
        return loaded
    }

    fun setStatusBarShowTimeLeftEnabled(context: Context, enabled: Boolean) {
        if (cachedStatusBarShowTimeLeft == enabled) return
        cachedStatusBarShowTimeLeft = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_STATUS_BAR_SHOW_TIME_LEFT, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isFootnotePopupEnabled(context: Context): Boolean {
        cachedFootnotePopupEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_FOOTNOTE_POPUP_ENABLED, true)
        cachedFootnotePopupEnabled = loaded
        return loaded
    }

    fun setFootnotePopupEnabled(context: Context, enabled: Boolean) {
        if (cachedFootnotePopupEnabled == enabled) return
        cachedFootnotePopupEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_FOOTNOTE_POPUP_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun isImageZoomEnabled(context: Context): Boolean {
        cachedImageZoomEnabled?.let { return it }
        val loaded = SettingsManager.getPrefsInternal(context).getBoolean(SettingsManager.KEY_IMAGE_ZOOM_ENABLED, true)
        cachedImageZoomEnabled = loaded
        return loaded
    }

    fun setImageZoomEnabled(context: Context, enabled: Boolean) {
        if (cachedImageZoomEnabled == enabled) return
        cachedImageZoomEnabled = enabled
        SettingsManager.getPrefsInternal(context).edit().putBoolean(SettingsManager.KEY_IMAGE_ZOOM_ENABLED, enabled).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }

    fun getTapZoneScheme(context: Context): String {
        if (cachedTapZoneScheme == null) {
            cachedTapZoneScheme = SettingsManager.getPrefsInternal(context)
                .getString(SettingsManager.KEY_TAP_ZONE_SCHEME, SettingsManager.TAP_ZONE_CLASSIC)
                ?: SettingsManager.TAP_ZONE_CLASSIC
        }
        return cachedTapZoneScheme ?: SettingsManager.TAP_ZONE_CLASSIC
    }

    fun setTapZoneScheme(context: Context, scheme: String) {
        val normalized = when (scheme) {
            SettingsManager.TAP_ZONE_ONE_HAND,
            SettingsManager.TAP_ZONE_NEXT_EVERYWHERE,
            SettingsManager.TAP_ZONE_DISABLED -> scheme
            else -> SettingsManager.TAP_ZONE_CLASSIC
        }
        if (cachedTapZoneScheme == normalized) return
        cachedTapZoneScheme = normalized
        SettingsManager.getPrefsInternal(context).edit().putString(SettingsManager.KEY_TAP_ZONE_SCHEME, normalized).apply()
        SettingsManager.touchProfileModifiedInternal(context)
        SettingsManager.notifyChanged()
    }
}
