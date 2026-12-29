package com.nightread.app.ui

import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.AdapterView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.DialogFragment
import com.nightread.app.R
import com.nightread.app.data.ReaderTtsManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.TtsPronunciationManager
import com.nightread.app.data.TtsVoiceOption
import kotlin.math.round

internal object SettingsSheetTtsBinder {

    fun bind(
        fragment: DialogFragment,
        view: View,
        onThemeRefresh: (String) -> Unit
    ) {
        val context = fragment.requireContext()

        // 11. TTS Settings (Voice Spinner, Speed, Pitch, Highlight Toggle & Color)
        val spinnerTtsVoice = view.findViewById<Spinner>(R.id.spinnerTtsVoice)
        fun bindTtsVoiceSpinner(voices: List<TtsVoiceOption>) {
            val spinner = spinnerTtsVoice ?: return
            val savedVoice = SettingsManager.getTtsVoiceName(context)
            val options = mutableListOf("" to "По умолчанию")
            voices.forEach { option -> options.add(option.name to option.label) }
            val labels = options.map { it.second }
            val activeIdx = options.indexOfFirst { it.first == savedVoice }.let { if (it >= 0) it else 0 }
            var lastConfirmedIdx = activeIdx
            GlassSpinnerAdapter.attach(spinner = spinner, items = labels)
            spinner.setSelection(activeIdx, false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, itemView: View?, position: Int, id: Long) {
                    if (position == lastConfirmedIdx) return
                    lastConfirmedIdx = position
                    val voiceName = options.getOrNull(position)?.first ?: return
                    if (voiceName != SettingsManager.getTtsVoiceName(context)) {
                        SettingsManager.setTtsVoiceName(context, voiceName)
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        bindTtsVoiceSpinner(emptyList())

        ReaderTtsManager.loadAvailableVoices(context) { voices: List<TtsVoiceOption> ->
            if (!fragment.isAdded || fragment.view == null) return@loadAvailableVoices
            bindTtsVoiceSpinner(voices)
        }

        val tvTtsSpeedValue = view.findViewById<TextView>(R.id.tvTtsSpeedValue)
        val seekBarTtsSpeed = view.findViewById<SeekBar>(R.id.seekBarTtsSpeed)
        val initialTtsSpeed = SettingsManager.getTtsSpeechRate(context)
        tvTtsSpeedValue?.text = ReaderTtsManager.formatSpeedLabel(initialTtsSpeed)
        seekBarTtsSpeed?.progress = round((initialTtsSpeed - 0.75f) / 0.05f).toInt().coerceIn(0, 25)
        var lastTtsSpeedProgress = seekBarTtsSpeed?.progress ?: 5
        seekBarTtsSpeed?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val rate = (0.75f + progress * 0.05f).coerceIn(0.75f, 2.0f)
                tvTtsSpeedValue?.text = ReaderTtsManager.formatSpeedLabel(rate)
                if (fromUser) {
                    SettingsManager.setTtsSpeechRate(context, rate)
                    if (progress != lastTtsSpeedProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastTtsSpeedProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val tvTtsPitchValue = view.findViewById<TextView>(R.id.tvTtsPitchValue)
        val seekBarTtsPitch = view.findViewById<SeekBar>(R.id.seekBarTtsPitch)
        val initialTtsPitch = SettingsManager.getTtsPitch(context)
        tvTtsPitchValue?.text = ReaderTtsManager.formatPitchLabel(initialTtsPitch)
        seekBarTtsPitch?.progress = round((initialTtsPitch - 0.7f) / 0.05f).toInt().coerceIn(0, 14)
        var lastTtsPitchProgress = seekBarTtsPitch?.progress ?: 6
        seekBarTtsPitch?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pitch = (0.7f + progress * 0.05f).coerceIn(0.7f, 1.4f)
                tvTtsPitchValue?.text = ReaderTtsManager.formatPitchLabel(pitch)
                if (fromUser) {
                    SettingsManager.setTtsPitch(context, pitch)
                    if (progress != lastTtsPitchProgress) {
                        seekBar?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastTtsPitchProgress = progress
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val switchTtsHighlight = view.findViewById<SwitchCompat>(R.id.switchTtsHighlight)
        val layoutTtsHighlightColors = view.findViewById<LinearLayout>(R.id.layoutTtsHighlightColors)
        val initialTtsHighlightEnabled = SettingsManager.isTtsHighlightEnabled(context)
        switchTtsHighlight?.isChecked = initialTtsHighlightEnabled
        layoutTtsHighlightColors?.visibility = if (initialTtsHighlightEnabled) View.VISIBLE else View.GONE
        switchTtsHighlight?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isTtsHighlightEnabled(context)) {
                SettingsManager.setTtsHighlightEnabled(context, isChecked)
                layoutTtsHighlightColors?.visibility = if (isChecked) View.VISIBLE else View.GONE
            }
        }

        val ttsColorButtons = listOf(
            "gold" to Triple(R.id.btnTtsColorGold, R.id.ringTtsColorGold, "#E5C07B"),
            "blue" to Triple(R.id.btnTtsColorBlue, R.id.ringTtsColorBlue, "#64B5F6"),
            "green" to Triple(R.id.btnTtsColorGreen, R.id.ringTtsColorGreen, "#81C784"),
            "purple" to Triple(R.id.btnTtsColorPurple, R.id.ringTtsColorPurple, "#B388FF")
        )
        ttsColorButtons.forEach { (colorKey, triple) ->
            view.findViewById<FrameLayout>(triple.first)?.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (SettingsManager.getTtsHighlightColor(context) != colorKey) {
                    SettingsManager.setTtsHighlightColor(context, colorKey)
                    onThemeRefresh(SettingsManager.getReadingTheme(context))
                }
            }
        }

        // 11b. Smart TTS Sleep Fade-Out & Stop at Chapter End Quick-Access Card
        val switchTtsFadeOut = view.findViewById<SwitchCompat>(R.id.switchTtsFadeOut)
        switchTtsFadeOut?.isChecked = SettingsManager.isTtsSleepFadeOutEnabled(context)
        switchTtsFadeOut?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isTtsSleepFadeOutEnabled(context)) {
                SettingsManager.setTtsSleepFadeOutEnabled(context, isChecked)
            }
        }

        val switchTtsStopChapterEnd = view.findViewById<SwitchCompat>(R.id.switchTtsStopChapterEnd)
        switchTtsStopChapterEnd?.isChecked = SettingsManager.isTtsStopAtChapterEndEnabled(context)
        switchTtsStopChapterEnd?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isTtsStopAtChapterEndEnabled(context)) {
                SettingsManager.setTtsStopAtChapterEndEnabled(context, isChecked)
            }
        }

        val switchTtsSmartCleanup = view.findViewById<SwitchCompat>(R.id.switchTtsSmartCleanup)
        switchTtsSmartCleanup?.isChecked = SettingsManager.isTtsSmartCleanupEnabled(context)
        switchTtsSmartCleanup?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != SettingsManager.isTtsSmartCleanupEnabled(context)) {
                SettingsManager.setTtsSmartCleanupEnabled(context, isChecked)
            }
        }

        val tvTtsPronunciationDictDesc = view.findViewById<TextView>(R.id.tvTtsPronunciationDictDesc)
        fun refreshPronunciationDictCount() {
            val enabledCount = TtsPronunciationManager.getRules(context).count { it.enabled }
            tvTtsPronunciationDictDesc?.text = TtsPronunciationDialogHelper.formatRuleCountLabel(enabledCount)
        }
        refreshPronunciationDictCount()

        view.findViewById<View>(R.id.rowTtsPronunciationDict)?.setOnClickListener {
            TtsPronunciationDialogHelper.showDictionaryDialog(context) {
                refreshPronunciationDictCount()
            }
        }
    }
}
