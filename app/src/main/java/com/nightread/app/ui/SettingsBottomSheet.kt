package com.nightread.app.ui

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import androidx.fragment.app.DialogFragment
import com.nightread.app.R
import com.nightread.app.data.SettingsManager

class SettingsBottomSheet : DialogFragment() {

    private var expandedSectionIndex: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Use custom style for dialog styling (dimming, floating window, etc.)
        setStyle(STYLE_NORMAL, R.style.SettingsDialogStyle)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // Inflate the compact XML layout
        return inflater.inflate(R.layout.bottom_sheet_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext()

        // Enable closing by tapping outside
        dialog?.setCanceledOnTouchOutside(true)

        // 1. Header Navigation Buttons
        view.findViewById<ImageButton>(R.id.btnClose).setOnClickListener {
            dismiss()
        }

        val currentTheme = SettingsManager.getReadingTheme(context)
        val refreshTheme: (String) -> Unit = { themeKey ->
            SettingsSheetThemeHelper.applyThemeColors(context, view, themeKey)
        }
        val refreshSummaries: () -> Unit = {
            SettingsSheetThemeHelper.refreshAccordionSummaries(context, view)
        }

        SettingsSheetTypographyBinder.bind(
            context = context,
            view = view,
            onThemeRefresh = refreshTheme,
            onSummaryRefresh = refreshSummaries
        )

        SettingsSheetDisplayAndControlsBinder.bind(
            fragment = this,
            view = view,
            currentTheme = currentTheme,
            onThemeChanged = refreshTheme,
            onSummaryRefresh = refreshSummaries
        )

        SettingsSheetTtsBinder.bind(
            fragment = this,
            view = view,
            onThemeRefresh = refreshTheme
        )

        // Apply initial colors based on current theme
        refreshTheme(currentTheme)

        // Wire iOS-style main menu -> sub-screen navigation
        SettingsSheetNavigationHelper.setupAccordionSections(
            fragment = this,
            rootView = view,
            getExpandedSectionIndex = { expandedSectionIndex },
            setExpandedSectionIndex = { expandedSectionIndex = it }
        )
        refreshSummaries()
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            val metrics = resources.displayMetrics
            val density = metrics.density
            val maxAllowed = (metrics.widthPixels - (24 * density).toInt()).coerceAtLeast(260)
            val width = (metrics.widthPixels * 0.72)
                .toInt()
                .coerceIn((280 * density).toInt().coerceAtMost(maxAllowed), (360 * density).toInt())
                .coerceAtMost(maxAllowed)

            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.TOP or Gravity.END)

            // Layout parameter offsets
            val params = window.attributes
            params.x = (12 * density).toInt()
            params.y = (60 * density).toInt()
            window.attributes = params

            // Apply custom enter/exit slide animations from top-right
            window.setWindowAnimations(R.style.SettingsDialogAnimation)
        }
    }
}
