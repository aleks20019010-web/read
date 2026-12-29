package com.nightread.app.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.AdapterView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.cardview.widget.CardView
import androidx.fragment.app.DialogFragment
import com.nightread.app.R
import com.nightread.app.data.ReadingTimeEstimator
import com.nightread.app.data.SettingsManager

internal object SettingsSheetDisplayAndControlsBinder {

    fun bind(
        fragment: DialogFragment,
        view: View,
        currentTheme: String,
        onThemeChanged: (String) -> Unit,
        onSummaryRefresh: () -> Unit
    ) {
        val context = fragment.requireContext()

        // 5. Theme Selection Spinner
        val themeKeys = listOf("light", "dark", "sepia", "sepia_contrast", "amoled")
        val themeNames = mapOf(
            "light" to "День",
            "dark" to "Ночь",
            "sepia" to "Сепия",
            "sepia_contrast" to "Контраст",
            "amoled" to "AMOLED"
        )
        val themeSwatches = mapOf(
            "light" to Color.parseColor("#FFFFFF"),
            "dark" to Color.parseColor("#181A20"),
            "sepia" to Color.parseColor("#F4ECD8"),
            "sepia_contrast" to Color.parseColor("#E8D8B5"),
            "amoled" to Color.parseColor("#000000")
        )
        val themeLabels = themeKeys.map { themeNames[it] ?: it }
        val spinnerTheme = view.findViewById<Spinner>(R.id.spinnerTheme)
        fun selectThemeSpinner(selectedKey: String) {
            val idx = themeKeys.indexOf(selectedKey).coerceAtLeast(0)
            if (spinnerTheme != null && spinnerTheme.selectedItemPosition != idx) {
                spinnerTheme.setSelection(idx, false)
            }
        }
        var isBindingTheme = true
        spinnerTheme?.let { spinner ->
            GlassSpinnerAdapter.attach(
                spinner = spinner,
                items = themeLabels,
                swatchColorProvider = { idx -> themeSwatches[themeKeys.getOrNull(idx)] }
            )
            spinner.setSelection(themeKeys.indexOf(currentTheme).coerceAtLeast(0), false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, itemView: View?, position: Int, id: Long) {
                    if (isBindingTheme) return
                    val key = themeKeys.getOrNull(position) ?: return
                    if (key != SettingsManager.getReadingTheme(context)) {
                        SettingsManager.setReadingTheme(context, key)
                        onThemeChanged(key)
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        isBindingTheme = false

        // 7c. Auto-Brightness Switch
        val switchAutoBrightness = view.findViewById<SwitchCompat>(R.id.switchAutoBrightness)
        switchAutoBrightness?.isChecked = SettingsManager.isAutoBrightnessEnabled(context)
        switchAutoBrightness?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isAutoBrightnessEnabled(context)) {
                SettingsManager.setAutoBrightnessEnabled(context, isChecked)
                (fragment.activity as? BookReaderActivity)?.onAutoBrightnessSettingChanged(isChecked)
            }
        }

        // 7c_2. Extra Dim Switch & Intensity Hookup
        val switchExtraDim = view.findViewById<SwitchCompat>(R.id.switchExtraDim)
        val layoutExtraDimIntensity = view.findViewById<LinearLayout>(R.id.layoutExtraDimIntensity)
        val tvExtraDimIntensityValue = view.findViewById<TextView>(R.id.tvExtraDimIntensityValue)
        val seekBarExtraDimIntensity = view.findViewById<SeekBar>(R.id.seekBarExtraDimIntensity)

        val initialExtraDimEnabled = SettingsManager.isExtraDimEnabled(context)
        switchExtraDim.isChecked = initialExtraDimEnabled
        layoutExtraDimIntensity.visibility = if (initialExtraDimEnabled) View.VISIBLE else View.GONE

        val initialExtraDimIntensity = SettingsManager.getExtraDimIntensity(context)
        tvExtraDimIntensityValue.text = "$initialExtraDimIntensity%"
        seekBarExtraDimIntensity.progress = initialExtraDimIntensity

        switchExtraDim.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isExtraDimEnabled(context)) {
                SettingsManager.setExtraDimEnabled(context, isChecked)
                layoutExtraDimIntensity.visibility = if (isChecked) View.VISIBLE else View.GONE
            }
        }

        seekBarExtraDimIntensity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvExtraDimIntensityValue.text = "$progress%"
                if (fromUser) {
                    SettingsManager.setExtraDimIntensity(context, progress)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7c_3. Warm Night Filter Switch, Intensity & Presets
        val switchAmberFilter = view.findViewById<SwitchCompat>(R.id.switchAmberFilter)
        val layoutAmberFilterIntensity = view.findViewById<LinearLayout>(R.id.layoutAmberFilterIntensity)
        val tvAmberFilterIntensityValue = view.findViewById<TextView>(R.id.tvAmberFilterIntensityValue)
        val seekBarAmberFilterIntensity = view.findViewById<SeekBar>(R.id.seekBarAmberFilterIntensity)
        val btnWarmSoft = view.findViewById<TextView>(R.id.btnWarmSoft)
        val btnWarmEvening = view.findViewById<TextView>(R.id.btnWarmEvening)
        val btnWarmNight = view.findViewById<TextView>(R.id.btnWarmNight)

        fun updateWarmPresetStyles(intensity: Int) {
            val isDark = SettingsManager.getReadingTheme(context).let { it == "dark" || it == "contrast" || it == "amoled" }
            val isSepia = SettingsManager.getReadingTheme(context).let { it == "sepia" || it == "sepia_contrast" }
            val activeBg = when {
                isDark -> Color.parseColor("#E5C07B")
                isSepia -> Color.parseColor("#B87A2A")
                else -> Color.parseColor("#1D4ED8")
            }
            val activeText = if (isDark) Color.parseColor("#12141A") else Color.WHITE
            val idleBg = when {
                isDark -> Color.parseColor("#1C253B")
                isSepia -> Color.parseColor("#EFE3C8")
                else -> Color.parseColor("#F1F5F9")
            }
            val idleStroke = when {
                isDark -> Color.parseColor("#33FFFFFF")
                isSepia -> Color.parseColor("#335B4636")
                else -> Color.parseColor("#22000000")
            }
            val idleText = when {
                isDark -> Color.parseColor("#CBD2DF")
                isSepia -> Color.parseColor("#5B4636")
                else -> Color.parseColor("#475569")
            }
            fun stylePill(tv: TextView?, active: Boolean) {
                if (tv == null) return
                tv.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 16f
                    setColor(if (active) activeBg else idleBg)
                    if (!active) setStroke(2, idleStroke)
                }
                tv.setTextColor(if (active) activeText else idleText)
            }
            stylePill(btnWarmSoft, intensity in 15..35)
            stylePill(btnWarmEvening, intensity in 36..62)
            stylePill(btnWarmNight, intensity >= 63)
        }

        val initialAmberEnabled = SettingsManager.isAmberFilterEnabled(context)
        val initialAmberIntensity = SettingsManager.getAmberFilterIntensity(context)
        switchAmberFilter?.isChecked = initialAmberEnabled
        layoutAmberFilterIntensity?.visibility = if (initialAmberEnabled) View.VISIBLE else View.GONE
        tvAmberFilterIntensityValue?.text = "$initialAmberIntensity%"
        seekBarAmberFilterIntensity?.progress = initialAmberIntensity
        updateWarmPresetStyles(initialAmberIntensity)

        fun applyWarmPreset(value: Int) {
            SettingsManager.setAmberFilterEnabled(context, true)
            SettingsManager.setAmberFilterIntensity(context, value)
            switchAmberFilter?.isChecked = true
            layoutAmberFilterIntensity?.visibility = View.VISIBLE
            seekBarAmberFilterIntensity?.progress = value
            tvAmberFilterIntensityValue?.text = "$value%"
            updateWarmPresetStyles(value)
        }

        btnWarmSoft?.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            applyWarmPreset(25)
        }
        btnWarmEvening?.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            applyWarmPreset(50)
        }
        btnWarmNight?.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            applyWarmPreset(75)
        }

        switchAmberFilter?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isAmberFilterEnabled(context)) {
                SettingsManager.setAmberFilterEnabled(context, isChecked)
                layoutAmberFilterIntensity?.visibility = if (isChecked) View.VISIBLE else View.GONE
                if (isChecked && SettingsManager.getAmberFilterIntensity(context) <= 0) {
                    applyWarmPreset(30)
                }
            }
        }

        seekBarAmberFilterIntensity?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvAmberFilterIntensityValue?.text = "$progress%"
                updateWarmPresetStyles(progress)
                if (fromUser) {
                    SettingsManager.setAmberFilterIntensity(context, progress)
                    if (progress == 0 && SettingsManager.isAmberFilterEnabled(context)) {
                        SettingsManager.setAmberFilterEnabled(context, false)
                    } else if (progress > 0 && !SettingsManager.isAmberFilterEnabled(context)) {
                        SettingsManager.setAmberFilterEnabled(context, true)
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 7d. Sleep Timer Switches & Seekbar Hookup
        val switchSleepTimer = view.findViewById<SwitchCompat>(R.id.switchSleepTimer)
        val layoutSleepTimerDuration = view.findViewById<LinearLayout>(R.id.layoutSleepTimerDuration)
        val tvSleepTimerValue = view.findViewById<TextView>(R.id.tvSleepTimerValue)
        val seekBarSleepTimer = view.findViewById<SeekBar>(R.id.seekBarSleepTimer)
        val switchShakeToExtend = view.findViewById<SwitchCompat>(R.id.switchShakeToExtend)
        val layoutShakeToExtend = view.findViewById<RelativeLayout>(R.id.layoutShakeToExtend)

        val initialSleepTimerEnabled = SettingsManager.isSleepTimerEnabled(context)
        switchSleepTimer.isChecked = initialSleepTimerEnabled
        layoutSleepTimerDuration.visibility = if (initialSleepTimerEnabled) View.VISIBLE else View.GONE
        layoutShakeToExtend.visibility = if (initialSleepTimerEnabled) View.VISIBLE else View.GONE

        val initialDuration = SettingsManager.getSleepTimerDuration(context).coerceAtLeast(5)
        tvSleepTimerValue.text = "$initialDuration мин"
        seekBarSleepTimer.progress = initialDuration

        switchSleepTimer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isSleepTimerEnabled(context)) {
                SettingsManager.setSleepTimerEnabled(context, isChecked)
                layoutSleepTimerDuration.visibility = if (isChecked) View.VISIBLE else View.GONE
                layoutShakeToExtend.visibility = if (isChecked) View.VISIBLE else View.GONE
            }
        }

        seekBarSleepTimer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val duration = progress.coerceAtLeast(5)
                tvSleepTimerValue.text = "$duration мин"
                if (fromUser) {
                    SettingsManager.setSleepTimerDuration(context, duration)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val initialShake = SettingsManager.isShakeToExtendEnabled(context)
        switchShakeToExtend.isChecked = initialShake
        switchShakeToExtend.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isShakeToExtendEnabled(context)) {
                SettingsManager.setShakeToExtendEnabled(context, isChecked)
            }
        }

        // 7e_5. Smooth Auto-Scroll Switch & Speed SeekBar Hookup (5..90 sec/page)
        val switchAutoScroll = view.findViewById<SwitchCompat>(R.id.switchAutoScroll)
        val layoutAutoScrollSpeed = view.findViewById<LinearLayout>(R.id.layoutAutoScrollSpeed)
        val tvAutoScrollSpeedValue = view.findViewById<TextView>(R.id.tvAutoScrollSpeedValue)
        val seekBarAutoScrollSpeed = view.findViewById<SeekBar>(R.id.seekBarAutoScrollSpeed)

        val initialAutoScroll = SettingsManager.isAutoScrollEnabled(context)
        switchAutoScroll?.isChecked = initialAutoScroll
        layoutAutoScrollSpeed?.visibility = if (initialAutoScroll) View.VISIBLE else View.GONE

        val initialAutoScrollSec = SettingsManager.getAutoScrollSecondsPerPage(context).coerceIn(5, 90)
        tvAutoScrollSpeedValue?.text = "$initialAutoScrollSec с"
        seekBarAutoScrollSpeed?.progress = (initialAutoScrollSec - 5).coerceIn(0, 85)
        var lastAutoScrollProgress = seekBarAutoScrollSpeed?.progress ?: 13

        switchAutoScroll?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isAutoScrollEnabled(context)) {
                SettingsManager.setAutoScrollEnabled(context, isChecked)
                layoutAutoScrollSpeed?.visibility = if (isChecked) View.VISIBLE else View.GONE
            }
        }

        seekBarAutoScrollSpeed?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sec = (progress + 5).coerceIn(5, 90)
                tvAutoScrollSpeedValue?.text = "$sec с"
                if (fromUser) {
                    SettingsManager.setAutoScrollSecondsPerPage(context, sec)
                    if (progress != lastAutoScrollProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastAutoScrollProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 8. Color Scheme Circle Buttons Hookup
        val btnThemeLight = view.findViewById<FrameLayout>(R.id.btnThemeLight)
        val btnThemeSepia = view.findViewById<FrameLayout>(R.id.btnThemeSepia)
        val btnThemeDark = view.findViewById<FrameLayout>(R.id.btnThemeDark)

        btnThemeSepia.visibility = View.VISIBLE

        btnThemeLight.isEnabled = true
        btnThemeLight.alpha = 1.0f
        btnThemeSepia.isEnabled = true
        btnThemeSepia.alpha = 1.0f
        btnThemeDark.isEnabled = true
        btnThemeDark.alpha = 1.0f

        btnThemeLight.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (SettingsManager.getReadingTheme(context) != "light") {
                SettingsManager.setReadingTheme(context, "light")
                onThemeChanged("light")
            }
            selectThemeSpinner("light")
        }

        btnThemeSepia.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (SettingsManager.getReadingTheme(context) != "sepia") {
                SettingsManager.setReadingTheme(context, "sepia")
                onThemeChanged("sepia")
            }
            selectThemeSpinner("sepia")
        }

        btnThemeDark.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (SettingsManager.getReadingTheme(context) != "dark") {
                SettingsManager.setReadingTheme(context, "dark")
                onThemeChanged("dark")
            }
            selectThemeSpinner("dark")
        }

        // 9. Bedtime Mode Quick Preset Card Click Listener
        val cardBedtimeMode = view.findViewById<CardView>(R.id.cardBedtimeMode)
        cardBedtimeMode.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

            // Apply settings values
            SettingsManager.setReadingTheme(context, "dark")
            SettingsManager.setExtraDimEnabled(context, true)
            SettingsManager.setExtraDimIntensity(context, 30)
            SettingsManager.setSleepTimerEnabled(context, true)
            SettingsManager.setSleepTimerDuration(context, 30)

            // Sync local UI controls
            selectThemeSpinner("dark")
            onThemeChanged("dark")

            // Extra Dim Controls
            switchExtraDim.isChecked = true
            layoutExtraDimIntensity.visibility = View.VISIBLE
            tvExtraDimIntensityValue.text = "30%"
            seekBarExtraDimIntensity.progress = 30

            // Warm Night Filter Controls
            SettingsManager.setAmberFilterEnabled(context, true)
            SettingsManager.setAmberFilterIntensity(context, 40)
            switchAmberFilter?.isChecked = true
            layoutAmberFilterIntensity?.visibility = View.VISIBLE
            tvAmberFilterIntensityValue?.text = "40%"
            seekBarAmberFilterIntensity?.progress = 40
            updateWarmPresetStyles(40)

            // Sleep Timer Controls
            switchSleepTimer.isChecked = true
            layoutSleepTimerDuration.visibility = View.VISIBLE
            layoutShakeToExtend.visibility = View.VISIBLE
            tvSleepTimerValue.text = "30 мин"
            seekBarSleepTimer.progress = 30

            // Notify user
            CustomToast.show(
                context,
                context.getString(R.string.bedtime_mode_activated),
                Toast.LENGTH_SHORT
            )
        }

        // 7f. Haptic Feedback control
        val switchHapticFeedback = view.findViewById<SwitchCompat>(R.id.switchHapticFeedback)
        switchHapticFeedback.isChecked = SettingsManager.isHapticFeedbackEnabled(context)
        switchHapticFeedback.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isHapticFeedbackEnabled(context)) {
                SettingsManager.setHapticFeedbackEnabled(context, isChecked)
                if (isChecked) {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
            }
        }

        // 7g. Silent Mode & Status Bar controls (inside Reading Info card)
        val switchStatusBarQuick = view.findViewById<SwitchCompat>(R.id.switchStatusBarQuick)
        val switchStatusBarTimeLeft = view.findViewById<SwitchCompat>(R.id.switchStatusBarTimeLeft)
        val tvReadingPaceValue = view.findViewById<TextView>(R.id.tvReadingPaceValue)
        val btnResetReadingPace = view.findViewById<TextView>(R.id.btnResetReadingPace)

        fun updateReadingPaceLabel() {
            val wpm = ReadingTimeEstimator.charsPerMinuteToWpm(SettingsManager.getReadingCharsPerMinute(context))
            tvReadingPaceValue?.text = context.getString(R.string.reading_pace_format, wpm)
        }
        updateReadingPaceLabel()

        switchStatusBarQuick?.isChecked = SettingsManager.isStatusBarEnabled(context)
        switchStatusBarTimeLeft?.isChecked = SettingsManager.isStatusBarShowTimeLeftEnabled(context)

        switchStatusBarQuick?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isStatusBarEnabled(context)) {
                SettingsManager.setStatusBarEnabled(context, isChecked)
            }
        }
        switchStatusBarTimeLeft?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isStatusBarShowTimeLeftEnabled(context)) {
                SettingsManager.setStatusBarShowTimeLeftEnabled(context, isChecked)
            }
        }
        btnResetReadingPace?.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            SettingsManager.resetReadingCharsPerMinute(context)
            updateReadingPaceLabel()
            CustomToast.show(context, context.getString(R.string.reading_pace_reset_done), Toast.LENGTH_SHORT)
        }
        val switchSilentMode = view.findViewById<SwitchCompat>(R.id.switchSilentMode)
        switchSilentMode.isChecked = SettingsManager.isSilentModeEnabled(context)
        switchSilentMode.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isSilentModeEnabled(context)) {
                SettingsManager.setSilentModeEnabled(context, isChecked)
                if (isChecked) {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
            }
        }

        val switchFootnotePopup = view.findViewById<SwitchCompat>(R.id.switchFootnotePopup)
        switchFootnotePopup?.isChecked = SettingsManager.isFootnotePopupEnabled(context)
        switchFootnotePopup?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isFootnotePopupEnabled(context)) {
                SettingsManager.setFootnotePopupEnabled(context, isChecked)
            }
        }

        val switchImageZoom = view.findViewById<SwitchCompat>(R.id.switchImageZoom)
        switchImageZoom?.isChecked = SettingsManager.isImageZoomEnabled(context)
        switchImageZoom?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isImageZoomEnabled(context)) {
                SettingsManager.setImageZoomEnabled(context, isChecked)
            }
        }

        val tapZoneKeys = listOf(
            SettingsManager.TAP_ZONE_CLASSIC,
            SettingsManager.TAP_ZONE_ONE_HAND,
            SettingsManager.TAP_ZONE_NEXT_EVERYWHERE,
            SettingsManager.TAP_ZONE_DISABLED
        )
        val tapZoneLabels = listOf(
            context.getString(R.string.tap_zone_classic),
            context.getString(R.string.tap_zone_one_hand),
            context.getString(R.string.tap_zone_next_everywhere),
            context.getString(R.string.tap_zone_disabled)
        )
        val tapZoneDescs = listOf(
            context.getString(R.string.tap_zone_classic_desc),
            context.getString(R.string.tap_zone_one_hand_desc),
            context.getString(R.string.tap_zone_next_everywhere_desc),
            context.getString(R.string.tap_zone_disabled_desc)
        )
        val spinnerTapZone = view.findViewById<Spinner>(R.id.spinnerTapZone)
        val tvTapZoneDesc = view.findViewById<TextView>(R.id.tvTapZoneDesc)
        val currentTapZone = SettingsManager.getTapZoneScheme(context)
        val initialTapZoneIdx = tapZoneKeys.indexOf(currentTapZone).coerceAtLeast(0)
        tvTapZoneDesc?.text = tapZoneDescs.getOrElse(initialTapZoneIdx) { "" }
        var isBindingTapZone = true
        spinnerTapZone?.let { spinner ->
            GlassSpinnerAdapter.attach(spinner = spinner, items = tapZoneLabels)
            spinner.setSelection(initialTapZoneIdx, false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, itemView: View?, position: Int, id: Long) {
                    val key = tapZoneKeys.getOrElse(position) { return }
                    tvTapZoneDesc?.text = tapZoneDescs.getOrElse(position) { "" }
                    if (isBindingTapZone) return
                    if (key != SettingsManager.getTapZoneScheme(context)) {
                        SettingsManager.setTapZoneScheme(context, key)
                        onSummaryRefresh()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        isBindingTapZone = false
    }
}
