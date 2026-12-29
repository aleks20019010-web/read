package com.nightread.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.cardview.widget.CardView
import com.nightread.app.R
import com.nightread.app.data.ReaderTtsManager
import com.nightread.app.data.SettingsManager

internal object SettingsSheetThemeHelper {

    fun applyThemeColors(context: Context, rootView: View, themeKey: String) {
        // Unified Modern Dark Glass + Gold palette matching Top/Bottom reader bars
        val cardBgHex = "#F5141B2D"
        val itemBgHex = "#F21C253B"
        val dividerHex = "#33B0BEC5"
        val strokeHex = "#4DE5C07B"
        val textPrimaryHex = "#F1F5F9"
        val textSecondaryHex = "#94A3B8"
        val accentHex = "#E5C07B"

        val density = context.resources.displayMetrics.density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val cardBgColor = Color.parseColor(cardBgHex)
        val itemBgColor = Color.parseColor(itemBgHex)
        val accentColor = Color.parseColor(accentHex)
        val textPrimaryColor = Color.parseColor(textPrimaryHex)
        val textSecondaryColor = Color.parseColor(textSecondaryHex)
        val dividerColor = Color.parseColor(dividerHex)
        val strokeColor = Color.parseColor(strokeHex)

        // 1. Root CardView dense frosted glass background + subtle LiquidWave shimmer
        val cardRoot = rootView.findViewById<CardView>(R.id.settingsCardRoot)
        cardRoot?.setCardBackgroundColor(cardBgColor)
        cardRoot?.cardElevation = 0f
        cardRoot?.foreground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(Color.TRANSPARENT)
            setStroke(strokePx, strokeColor)
        }
        if (cardRoot != null && cardRoot.findViewWithTag<View>("liquid_wave_bg") == null) {
            val waveBg = LiquidWaveBackgroundView(context).apply {
                tag = "liquid_wave_bg"
                alpha = 0.14f
                // Height is driven strictly by applyExactHeight() so waveBg never stretches or lags when collapsing
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0
                )
            }
            cardRoot.addView(waveBg, 0)
        }

        // Quick-access & category cards dense frosted glass morphing
        listOf(
            R.id.cardQuickControls,
            R.id.cardBedtimeMode
        ).forEach { id ->
            rootView.findViewById<CardView>(id)?.apply {
                setCardBackgroundColor(itemBgColor)
                cardElevation = 0f
                getChildAt(0)?.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 12f * density
                    setColor(Color.TRANSPARENT)
                    setStroke(strokePx, strokeColor)
                }
            }
        }
        val quickBtnBg: () -> GradientDrawable = {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8f * density
                setColor(cardBgColor)
                setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
            }
        }
        rootView.findViewById<TextView>(R.id.btnQuickFontMinus)?.apply {
            background = quickBtnBg()
            setTextColor(textPrimaryColor)
        }
        rootView.findViewById<TextView>(R.id.btnQuickFontPlus)?.apply {
            background = quickBtnBg()
            setTextColor(textPrimaryColor)
        }
        rootView.findViewById<TextView>(R.id.tvQuickFontSize)?.setTextColor(accentColor)

        // 2. Primary Titles and Text Values
        listOf(
            R.id.tvSettingsTitle,
            R.id.tvFontSizeValue,
            R.id.tvFontWeightValue,
            R.id.tvBedtimeTitle,
            R.id.tvExtraDimIntensityValue,
            R.id.tvAmberFilterTitle,
            R.id.tvAmberFilterIntensityValue,
            R.id.tvLineSpacingValue,
            R.id.tvSideMarginsValue,
            R.id.tvParagraphIndentValue,
            R.id.tvLetterSpacingValue,
            R.id.tvWordSpacingValue,
            R.id.tvAutoScrollSpeedValue,
            R.id.tvTtsSpeedValue,
            R.id.tvTtsPitchValue,
            R.id.tvSleepTimerValue
        ).forEach { id ->
            rootView.findViewById<TextView>(id)?.setTextColor(textPrimaryColor)
        }
        rootView.findViewById<TextView>(R.id.tvReadingPaceValue)?.setTextColor(accentColor)

        rootView.findViewById<TextView>(R.id.btnResetReadingPace)?.setTextColor(accentColor)
        rootView.findViewById<TextView>(R.id.tvTtsPronunciationDictAction)?.setTextColor(accentColor)

        // 3. Secondary Labels and Descriptions
        listOf(
            R.id.tvFontLabel,
            R.id.tvFontDesc,
            R.id.tvFontSizeLabel,
            R.id.tvFontSizeDesc,
            R.id.tvFontWeightLabel,
            R.id.tvFontWeightDesc,
            R.id.tvThemeLabel,
            R.id.tvThemeDesc,
            R.id.tvAnimationLabel,
            R.id.tvAnimationDesc,
            R.id.tvAlignmentLabel,
            R.id.tvAlignmentDesc,
            R.id.tvAutoBrightnessDesc,
            R.id.tvExtraDimDesc,
            R.id.tvExtraDimIntensityLabel,
            R.id.tvExtraDimIntensityDesc,
            R.id.tvAmberFilterDesc,
            R.id.tvAmberFilterIntensityLabel,
            R.id.tvLineSpacingLabel,
            R.id.tvLineSpacingDesc,
            R.id.tvSideMarginsLabel,
            R.id.tvSideMarginsDesc,
            R.id.tvParagraphIndentLabel,
            R.id.tvParagraphIndentDesc,
            R.id.tvLetterSpacingLabel,
            R.id.tvLetterSpacingDesc,
            R.id.tvWordSpacingLabel,
            R.id.tvWordSpacingDesc,
            R.id.tvHyphenationDesc,
            R.id.tvStatusBarQuickDesc,
            R.id.tvFootnotePopupDesc,
            R.id.tvImageZoomDesc,
            R.id.tvAutoScrollDesc,
            R.id.tvAutoScrollSpeedDesc,
            R.id.tvTtsVoiceDesc,
            R.id.tvTtsSpeedDesc,
            R.id.tvTtsPitchDesc,
            R.id.tvBedtimeDesc,
            R.id.tvTtsHighlightDesc,
            R.id.tvTtsHighlightColorLabel,
            R.id.tvTtsHighlightColorDesc,
            R.id.tvTtsFadeOutDesc,
            R.id.tvTtsStopChapterEndDesc,
            R.id.tvTtsSmartCleanupDesc,
            R.id.tvTtsPronunciationDictDesc,
            R.id.tvSleepTimerDesc,
            R.id.tvSleepTimerDurationDesc,
            R.id.tvShakeToExtendDesc,
            R.id.tvHapticFeedbackDesc,
            R.id.tvSilentModeDesc,
            R.id.tvTapZoneDesc
        ).forEach { id ->
            rootView.findViewById<TextView>(id)?.setTextColor(textSecondaryColor)
        }

        // 4. Close image button tinting
        rootView.findViewById<ImageButton>(R.id.btnClose)?.imageTintList = ColorStateList.valueOf(textPrimaryColor)

        // 6. Preserve custom modern pill SeekBar track & thumb drawables without solid tint overrides
        listOf(
            R.id.seekBarFontSize,
            R.id.seekBarFontWeight,
            R.id.seekBarExtraDimIntensity,
            R.id.seekBarAmberFilterIntensity,
            R.id.seekBarSleepTimer,
            R.id.seekBarLineSpacing,
            R.id.seekBarSideMargins,
            R.id.seekBarParagraphIndent,
            R.id.seekBarLetterSpacing,
            R.id.seekBarWordSpacing,
            R.id.seekBarAutoScrollSpeed,
            R.id.seekBarTtsSpeed,
            R.id.seekBarTtsPitch
        ).forEach { id ->
            rootView.findViewById<SeekBar>(id)?.apply {
                progressTintList = null
                thumbTintList = null
            }
        }

        // 7. SwitchCompat coloring (gold when ON, dark slate when OFF)
        val switchTrackStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accentColor, Color.parseColor("#2E3440"))
        )
        val switchThumbStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.parseColor("#12141A"), Color.parseColor("#CBD2DF"))
        )
        listOf(
            R.id.switchHyphenation,
            R.id.switchAutoScroll,
            R.id.switchAutoBrightness,
            R.id.switchExtraDim,
            R.id.switchAmberFilter,
            R.id.switchSleepTimer,
            R.id.switchShakeToExtend,
            R.id.switchHapticFeedback,
            R.id.switchStatusBarQuick,
            R.id.switchStatusBarTimeLeft,
            R.id.switchSilentMode,
            R.id.switchFootnotePopup,
            R.id.switchImageZoom,
            R.id.switchTtsHighlight,
            R.id.switchTtsFadeOut,
            R.id.switchTtsStopChapterEnd,
            R.id.switchTtsSmartCleanup
        ).forEach { id ->
            rootView.findViewById<SwitchCompat>(id)?.apply {
                trackTintList = switchTrackStates
                thumbTintList = switchThumbStates
            }
        }

        // 8. Custom Theme Circle selection ring highlights & colors
        val ringLight = rootView.findViewById<View>(R.id.ringThemeLight)
        val ringSepia = rootView.findViewById<View>(R.id.ringThemeSepia)
        val ringDark = rootView.findViewById<View>(R.id.ringThemeDark)

        val isLightActive = themeKey == "light" || themeKey == "beige"
        val isSepiaActive = themeKey == "sepia" || themeKey == "sepia_contrast"
        val isDarkActive = themeKey == "dark" || themeKey == "contrast" || themeKey == "amoled"

        ringLight?.visibility = if (isLightActive) View.VISIBLE else View.INVISIBLE
        ringSepia?.visibility = if (isSepiaActive) View.VISIBLE else View.INVISIBLE
        ringDark?.visibility = if (isDarkActive) View.VISIBLE else View.INVISIBLE

        ringLight?.backgroundTintList = ColorStateList.valueOf(accentColor)
        ringSepia?.backgroundTintList = ColorStateList.valueOf(accentColor)
        ringDark?.backgroundTintList = ColorStateList.valueOf(accentColor)

        // 9c. TTS Highlight Color Swatches
        val activeTtsColor = SettingsManager.getTtsHighlightColor(context)
        val swatchStrokePx = (1.2f * density).toInt().coerceAtLeast(1)
        listOf(
            Triple("gold", R.id.ringTtsColorGold to R.id.dotTtsColorGold, "#E5C07B"),
            Triple("blue", R.id.ringTtsColorBlue to R.id.dotTtsColorBlue, "#64B5F6"),
            Triple("green", R.id.ringTtsColorGreen to R.id.dotTtsColorGreen, "#81C784"),
            Triple("purple", R.id.ringTtsColorPurple to R.id.dotTtsColorPurple, "#B388FF")
        ).forEach { (key, viewIds, hex) ->
            val colorInt = Color.parseColor(hex)
            val isSelected = activeTtsColor == key
            rootView.findViewById<View>(viewIds.first)?.apply {
                visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
                backgroundTintList = ColorStateList.valueOf(colorInt)
            }
            rootView.findViewById<View>(viewIds.second)?.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colorInt)
                setStroke(swatchStrokePx, Color.parseColor("#55FFFFFF"))
            }
        }

        // 10. Warmth presets styling
        fun createPresetChipBg(selected: Boolean): GradientDrawable {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 11f * density
                if (selected) {
                    setColor(Color.parseColor("#2EE5C07B"))
                    setStroke(strokePx, accentColor)
                } else {
                    setColor(itemBgColor)
                    setStroke(strokePx, dividerColor)
                }
            }
        }

        val currentWarmth = SettingsManager.getAmberFilterIntensity(context)
        val warmBtnSoft = rootView.findViewById<TextView>(R.id.btnWarmSoft)
        val warmBtnEvening = rootView.findViewById<TextView>(R.id.btnWarmEvening)
        val warmBtnNight = rootView.findViewById<TextView>(R.id.btnWarmNight)
        warmBtnSoft?.background = createPresetChipBg(currentWarmth in 15..35)
        warmBtnSoft?.setTextColor(if (currentWarmth in 15..35) Color.parseColor("#F3D69B") else textSecondaryColor)
        warmBtnEvening?.background = createPresetChipBg(currentWarmth in 36..62)
        warmBtnEvening?.setTextColor(if (currentWarmth in 36..62) Color.parseColor("#F3D69B") else textSecondaryColor)
        warmBtnNight?.background = createPresetChipBg(currentWarmth >= 63)
        warmBtnNight?.setTextColor(if (currentWarmth >= 63) Color.parseColor("#F3D69B") else textSecondaryColor)

        // Keep accordion card subtitles & active rim in sync after theme/font changes
        refreshAccordionSummaries(context, rootView)
    }

    fun refreshAccordionSummaries(context: Context, rootView: View) {
        // 1. Вид и свет
        val themeLabel = when (SettingsManager.getReadingTheme(context)) {
            "light" -> "День"
            "sepia" -> "Сепия"
            "sepia_contrast" -> "Контраст"
            "amoled" -> "AMOLED"
            else -> "Ночь"
        }
        val lightParts = mutableListOf(themeLabel)
        if (SettingsManager.isAmberFilterEnabled(context)) {
            lightParts.add("Тёплый ${SettingsManager.getAmberFilterIntensity(context)}%")
        } else if (SettingsManager.isExtraDimEnabled(context)) {
            lightParts.add("Затемн. ${SettingsManager.getExtraDimIntensity(context)}%")
        } else if (SettingsManager.isAutoBrightnessEnabled(context)) {
            lightParts.add("Автояркость")
        }
        rootView.findViewById<TextView>(R.id.tvSummaryLight)?.text = lightParts.joinToString(" · ")

        // 2. Текст и вёрстка
        val fontLabel = when (SettingsManager.getFontFamily(context).trim().lowercase()) {
            "merriweather" -> "Merriweather"
            "literata" -> "Literata"
            "lora" -> "Lora"
            "eb garamond", "eb_garamond", "garamond" -> "EB Garamond"
            "pt serif", "pt_serif" -> "PT Serif"
            "spectral" -> "Spectral"
            "roboto condensed", "sans-serif-condensed" -> "Condensed"
            "roboto", "sansserif", "sans-serif", "default", "opendyslexic" -> "Roboto"
            "monospace", "jetbrains mono", "jetbrains_mono" -> "JetBrains Mono"
            else -> "Georgia"
        }
        val sizePt = SettingsManager.getFontSize(context).toInt().coerceIn(14, 28)
        val alignLabel = when (SettingsManager.getTextAlignment(context)) {
            "left" -> "По левому"
            "center" -> "По центру"
            "right" -> "По правому"
            else -> "По ширине"
        }
        rootView.findViewById<TextView>(R.id.tvSummaryText)?.text = "$fontLabel · $sizePt sp · $alignLabel"

        // 3. Управление и экран
        val animLabel = when (SettingsManager.getPageAnimation(context)) {
            "curl" -> "3D лист"
            "fade" -> "Плавная"
            "depth" -> "Глубина"
            "zoom" -> "Масштаб"
            "none" -> "Без анимации"
            else -> "Слайд"
        }
        val tapLabel = when (SettingsManager.getTapZoneScheme(context)) {
            "one_hand" -> "Одна рука"
            "next_everywhere" -> "Везде вперёд"
            "disabled" -> "Выкл."
            else -> "Классика"
        }
        val controlParts = mutableListOf(animLabel, tapLabel)
        if (SettingsManager.isAutoScrollEnabled(context)) {
            controlParts.add("Автоскролл")
        }
        rootView.findViewById<TextView>(R.id.tvSummaryControls)?.text = controlParts.joinToString(" · ")

        // 4. Озвучка и сон
        val speedLabel = ReaderTtsManager.formatSpeedLabel(SettingsManager.getTtsSpeechRate(context))
        val sleepLabel = if (SettingsManager.isSleepTimerEnabled(context)) {
            "Таймер ${SettingsManager.getSleepTimerDuration(context)} мин"
        } else {
            "Таймер выкл."
        }
        rootView.findViewById<TextView>(R.id.tvSummaryAudio)?.text = "Скорость $speedLabel · $sleepLabel"
    }
}
