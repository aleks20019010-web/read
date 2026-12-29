package com.nightread.app.ui

import android.content.Context
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.AdapterView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.res.ResourcesCompat
import com.nightread.app.R
import com.nightread.app.data.SettingsManager
import java.util.Locale
import kotlin.math.round

internal object SettingsSheetTypographyBinder {

    fun bind(
        context: Context,
        view: View,
        onThemeRefresh: (String) -> Unit,
        onSummaryRefresh: () -> Unit
    ) {
        // 2. Font Selection Dropdown — all 10 Cyrillic-supported fonts (9 bundled TTFs + Georgia)
        val fontOptions = listOf(
            "Merriweather",
            "Literata",
            "Lora",
            "EB Garamond",
            "PT Serif",
            "Spectral",
            "Georgia",
            "Roboto",
            "Roboto Condensed",
            "Monospace"
        )
        val fontDisplayLabels = listOf(
            "Merriweather",
            "Literata",
            "Lora",
            "EB Garamond",
            "PT Serif",
            "Spectral",
            "Georgia",
            "Roboto",
            "Roboto Condensed",
            "JetBrains Mono"
        )
        fun normalizeFontOption(raw: String): String {
            return when (raw.trim().lowercase()) {
                "merriweather" -> "Merriweather"
                "literata" -> "Literata"
                "lora" -> "Lora"
                "eb garamond", "eb_garamond", "garamond" -> "EB Garamond"
                "pt serif", "pt_serif" -> "PT Serif"
                "spectral" -> "Spectral"
                "georgia", "serif", "times new roman" -> "Georgia"
                "roboto condensed", "sans-serif-condensed" -> "Roboto Condensed"
                "roboto", "sansserif", "sans-serif", "default", "opendyslexic" -> "Roboto"
                "monospace", "jetbrains mono", "jetbrains_mono" -> "Monospace"
                else -> "Merriweather"
            }
        }
        val fontTypefaceCache = mutableMapOf<String, Typeface>()
        fun resolvePreviewTypeface(fontName: String): Typeface {
            return fontTypefaceCache.getOrPut(fontName) {
                val resId = when (fontName) {
                    "Merriweather" -> R.font.merriweather
                    "Literata" -> R.font.literata
                    "Lora" -> R.font.lora
                    "EB Garamond" -> R.font.eb_garamond
                    "PT Serif" -> R.font.pt_serif
                    "Spectral" -> R.font.spectral
                    "Roboto" -> R.font.roboto
                    "Roboto Condensed" -> R.font.roboto_condensed
                    "Monospace" -> R.font.jetbrains_mono
                    else -> 0
                }
                if (resId != 0) {
                    runCatching {
                        ResourcesCompat.getFont(context, resId)
                    }.getOrNull() ?: if (fontName == "Monospace") Typeface.MONOSPACE else Typeface.SERIF
                } else {
                    Typeface.SERIF
                }
            }
        }
        val spinnerFont = view.findViewById<Spinner>(R.id.spinnerFont)
        val currentFontNormalized = normalizeFontOption(SettingsManager.getFontFamily(context))
        val initialFontIdx = fontOptions.indexOf(currentFontNormalized).coerceAtLeast(0)
        var lastConfirmedFontIdx = initialFontIdx
        spinnerFont?.let { spinner ->
            GlassSpinnerAdapter.attach(
                spinner = spinner,
                items = fontDisplayLabels,
                typefaceProvider = { label ->
                    val idx = fontDisplayLabels.indexOf(label)
                    val key = fontOptions.getOrElse(idx) { "Merriweather" }
                    resolvePreviewTypeface(key)
                }
            )
            spinner.setSelection(initialFontIdx, false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, itemView: View?, position: Int, id: Long) {
                    if (position == lastConfirmedFontIdx) return
                    lastConfirmedFontIdx = position
                    val fontKey = fontOptions.getOrNull(position) ?: return
                    if (normalizeFontOption(SettingsManager.getFontFamily(context)) != fontKey) {
                        SettingsManager.setFontFamily(context, fontKey)
                        onThemeRefresh(SettingsManager.getReadingTheme(context))
                    }
                    onSummaryRefresh()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        // 3. Font Size (SeekBar + Quick Stepper Buttons on main menu)
        val tvFontSizeValue = view.findViewById<TextView>(R.id.tvFontSizeValue)
        val tvQuickFontSize = view.findViewById<TextView>(R.id.tvQuickFontSize)
        val btnQuickFontMinus = view.findViewById<TextView>(R.id.btnQuickFontMinus)
        val btnQuickFontPlus = view.findViewById<TextView>(R.id.btnQuickFontPlus)
        val seekBarFontSize = view.findViewById<SeekBar>(R.id.seekBarFontSize)
        val currentFontSize = SettingsManager.getFontSize(context).toInt().coerceIn(14, 28)
        tvFontSizeValue.text = "$currentFontSize sp"
        tvQuickFontSize?.text = "$currentFontSize"
        seekBarFontSize.progress = (currentFontSize - 14).coerceIn(0, 14)
        var lastFontSizeProgress = seekBarFontSize.progress
        fun applyFontSizeFromQuick(delta: Int, anchor: View) {
            val next = (SettingsManager.getFontSize(context).toInt() + delta).coerceIn(14, 28)
            anchor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            SettingsManager.setFontSize(context, next.toFloat())
            tvFontSizeValue.text = "$next sp"
            tvQuickFontSize?.text = "$next"
            seekBarFontSize.progress = (next - 14).coerceIn(0, 14)
            lastFontSizeProgress = seekBarFontSize.progress
        }
        btnQuickFontMinus?.setOnClickListener { applyFontSizeFromQuick(-1, it) }
        btnQuickFontPlus?.setOnClickListener { applyFontSizeFromQuick(+1, it) }
        seekBarFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val newSize = progress + 14
                tvFontSizeValue.text = "$newSize sp"
                tvQuickFontSize?.text = "$newSize"
                if (fromUser) {
                    SettingsManager.setFontSize(context, newSize.toFloat())
                    if (progress != lastFontSizeProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastFontSizeProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 4. Font Weight (SeekBar)
        val tvFontWeightValue = view.findViewById<TextView>(R.id.tvFontWeightValue)
        val seekBarFontWeight = view.findViewById<SeekBar>(R.id.seekBarFontWeight)

        fun getWeightLabel(weight: Int): String {
            return when (weight) {
                in 100..174 -> "Сверхтонкий ($weight)"
                in 175..249 -> "Тонкий ($weight)"
                in 250..324 -> "Лёгкий ($weight)"
                in 325..374 -> "Книжный ($weight)"
                in 375..424 -> "Обычный ($weight)"
                in 425..474 -> "Литературный ($weight)"
                in 475..524 -> "Средний ($weight)"
                in 525..574 -> "Умеренный ($weight)"
                in 575..649 -> "Полужирный ($weight)"
                in 650..749 -> "Жирный ($weight)"
                in 750..824 -> "Очень жирный ($weight)"
                else -> "Тяжёлый ($weight)"
            }
        }

        val currentWeight = SettingsManager.getFontWeightAsInt(context).coerceIn(100, 900)
        tvFontWeightValue?.text = getWeightLabel(currentWeight)
        seekBarFontWeight?.max = 80
        seekBarFontWeight?.progress = ((currentWeight - 100) / 10).coerceIn(0, 80)
        var lastHapticBucket = (seekBarFontWeight?.progress ?: 30) / 5
        seekBarFontWeight?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val weightValue = (progress * 10) + 100
                tvFontWeightValue?.text = getWeightLabel(weightValue)
                if (fromUser) {
                    SettingsManager.setFontWeight(context, weightValue.toString())
                    val bucket = progress / 5
                    if (bucket != lastHapticBucket) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastHapticBucket = bucket
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 5b. Page Flip Animation Selection Spinner
        val animKeys = listOf("curl", "slide", "fade", "depth", "zoom", "none")
        val animNames = mapOf(
            "curl" to "3D лист",
            "slide" to "Слайд",
            "fade" to "Плавная",
            "depth" to "Глубина",
            "zoom" to "Масштаб",
            "none" to "Нет"
        )
        val animLabels = animKeys.map { animNames[it] ?: it }
        val spinnerAnimation = view.findViewById<Spinner>(R.id.spinnerAnimation)
        val currentAnim = SettingsManager.getPageAnimation(context)
        var isBindingAnimation = true
        spinnerAnimation?.let { spinner ->
            GlassSpinnerAdapter.attach(spinner = spinner, items = animLabels)
            spinner.setSelection(animKeys.indexOf(currentAnim).coerceAtLeast(0), false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, itemView: View?, position: Int, id: Long) {
                    if (isBindingAnimation) return
                    val key = animKeys.getOrNull(position) ?: return
                    if (key != SettingsManager.getPageAnimation(context)) {
                        SettingsManager.setPageAnimation(context, key)
                        onSummaryRefresh()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        isBindingAnimation = false

        // 5c. Text Alignment Selection Spinner
        val alignKeys = listOf("justify", "left", "center", "right")
        val alignNames = mapOf(
            "justify" to "По ширине",
            "left" to "По левому",
            "center" to "По центру",
            "right" to "По правому"
        )
        val alignLabels = alignKeys.map { alignNames[it] ?: it }
        val spinnerAlignment = view.findViewById<Spinner>(R.id.spinnerAlignment)
        val currentAlign = SettingsManager.getTextAlignment(context)
        var isBindingAlignment = true
        spinnerAlignment?.let { spinner ->
            GlassSpinnerAdapter.attach(spinner = spinner, items = alignLabels)
            spinner.setSelection(alignKeys.indexOf(currentAlign).coerceAtLeast(0), false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, itemView: View?, position: Int, id: Long) {
                    if (isBindingAlignment) return
                    val key = alignKeys.getOrNull(position) ?: return
                    if (key != SettingsManager.getTextAlignment(context)) {
                        SettingsManager.setTextAlignment(context, key)
                        onSummaryRefresh()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        isBindingAlignment = false

        // 7e. Line Spacing SeekBar Hookup
        val tvLineSpacingValue = view.findViewById<TextView>(R.id.tvLineSpacingValue)
        val seekBarLineSpacing = view.findViewById<SeekBar>(R.id.seekBarLineSpacing)

        val currentLineSpacing = SettingsManager.getLineSpacing(context)
        tvLineSpacingValue.text = String.format("%.1f", currentLineSpacing)
        seekBarLineSpacing.progress = ((currentLineSpacing - 1.0f) * 10).toInt().coerceIn(0, 10)
        var lastLineSpacingProgress = seekBarLineSpacing.progress

        seekBarLineSpacing.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val newSpacing = 1.0f + (progress / 10f)
                tvLineSpacingValue.text = String.format("%.1f", newSpacing)
                if (fromUser) {
                    SettingsManager.setLineSpacing(context, newSpacing)
                    if (progress != lastLineSpacingProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastLineSpacingProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7e_2. Side Margins SeekBar Hookup (4..40 dp)
        val tvSideMarginsValue = view.findViewById<TextView>(R.id.tvSideMarginsValue)
        val seekBarSideMargins = view.findViewById<SeekBar>(R.id.seekBarSideMargins)
        val currentMargins = SettingsManager.getSideMarginsDp(context)
        tvSideMarginsValue?.text = "$currentMargins dp"
        seekBarSideMargins?.progress = (currentMargins - 4).coerceIn(0, 36)
        var lastMarginsProgress = seekBarSideMargins?.progress ?: 8
        seekBarSideMargins?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val dpVal = (progress + 4).coerceIn(4, 40)
                tvSideMarginsValue?.text = "$dpVal dp"
                if (fromUser) {
                    SettingsManager.setSideMarginsDp(context, dpVal)
                    if (progress != lastMarginsProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastMarginsProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7e_3. Paragraph Indent SeekBar Hookup (0..32 dp)
        val tvParagraphIndentValue = view.findViewById<TextView>(R.id.tvParagraphIndentValue)
        val seekBarParagraphIndent = view.findViewById<SeekBar>(R.id.seekBarParagraphIndent)
        val currentIndent = SettingsManager.getParagraphIndent(context).coerceIn(0, 32)
        tvParagraphIndentValue?.text = if (currentIndent == 0) "Нет" else "$currentIndent dp"
        seekBarParagraphIndent?.progress = currentIndent
        var lastIndentProgress = currentIndent
        seekBarParagraphIndent?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val indentDp = progress.coerceIn(0, 32)
                tvParagraphIndentValue?.text = if (indentDp == 0) "Нет" else "$indentDp dp"
                if (fromUser) {
                    SettingsManager.setParagraphIndent(context, indentDp)
                    if (indentDp != lastIndentProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastIndentProgress = indentDp
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7e_3b. Letter Spacing SeekBar Hookup (-0.05..0.25 em, step 0.01)
        val tvLetterSpacingValue = view.findViewById<TextView>(R.id.tvLetterSpacingValue)
        val seekBarLetterSpacing = view.findViewById<SeekBar>(R.id.seekBarLetterSpacing)
        val currentLetterSpacing = SettingsManager.getLetterSpacing(context).coerceIn(-0.05f, 0.25f)
        tvLetterSpacingValue?.text = String.format(Locale.US, "%.2f em", currentLetterSpacing)
        seekBarLetterSpacing?.progress = round((currentLetterSpacing + 0.05f) * 100f).toInt().coerceIn(0, 30)
        var lastLetterSpacingProgress = seekBarLetterSpacing?.progress ?: 5
        seekBarLetterSpacing?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val emVal = ((-0.05f + progress * 0.01f)).coerceIn(-0.05f, 0.25f)
                val rounded = round(emVal * 100f) / 100f
                tvLetterSpacingValue?.text = String.format(Locale.US, "%.2f em", rounded)
                if (fromUser) {
                    SettingsManager.setLetterSpacing(context, rounded)
                    if (progress != lastLetterSpacingProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastLetterSpacingProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7e_3c. Word Spacing SeekBar Hookup (-0.10..0.60 em, step 0.02)
        val tvWordSpacingValue = view.findViewById<TextView>(R.id.tvWordSpacingValue)
        val seekBarWordSpacing = view.findViewById<SeekBar>(R.id.seekBarWordSpacing)
        val currentWordSpacing = SettingsManager.getWordSpacing(context).coerceIn(-0.10f, 0.60f)
        tvWordSpacingValue?.text = String.format(Locale.US, "%.2f em", currentWordSpacing)
        seekBarWordSpacing?.progress = round((currentWordSpacing + 0.10f) / 0.02f).toInt().coerceIn(0, 35)
        var lastWordSpacingProgress = seekBarWordSpacing?.progress ?: 5
        seekBarWordSpacing?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val emVal = (-0.10f + progress * 0.02f).coerceIn(-0.10f, 0.60f)
                val rounded = round(emVal * 100f) / 100f
                tvWordSpacingValue?.text = String.format(Locale.US, "%.2f em", rounded)
                if (fromUser) {
                    SettingsManager.setWordSpacing(context, rounded)
                    if (progress != lastWordSpacingProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastWordSpacingProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7e_4. Hyphenation Switch Hookup
        val switchHyphenation = view.findViewById<SwitchCompat>(R.id.switchHyphenation)
        switchHyphenation?.isChecked = SettingsManager.isHyphenationEnabled(context)
        switchHyphenation?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isHyphenationEnabled(context)) {
                SettingsManager.setHyphenationEnabled(context, isChecked)
            }
        }
    }
}
