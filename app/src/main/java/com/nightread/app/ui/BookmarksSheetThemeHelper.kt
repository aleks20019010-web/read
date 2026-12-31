package com.nightread.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.cardview.widget.CardView
import com.nightread.app.R

internal object BookmarksSheetThemeHelper {

    fun applyThemeColors(
        context: Context,
        rootView: View,
        llTabSwitcher: LinearLayout,
        tvBookmarksTitle: TextView,
        tvEmptyTitle: TextView,
        tvEmptyMessage: TextView,
        btnClose: ImageButton,
        ivEmptyIcon: ImageView,
        dragHandle: View,
        dividerTop: View,
        etSearchBookmarks: EditText
    ) {
        val density = context.resources.displayMetrics.density
        val accentColor = Color.parseColor("#E5C07B")
        val textPrimaryColor = Color.parseColor("#F1F5F9")
        val textSecondaryColor = Color.parseColor("#94A3B8")
        val strokeSilver = Color.parseColor("#59B0BEC5")
        val strokeGold = Color.parseColor("#66E5C07B")
        val dividerColor = Color.parseColor("#33B0BEC5")
        val handleColor = Color.parseColor("#99E5C07B")
        val cardBgColor = Color.parseColor("#F5141B2D")
        val insetGlass = Color.parseColor("#E60E1526")
        val strokePx = (1f * density).toInt().coerceAtLeast(1)

        val cardRoot = rootView.findViewById<CardView>(R.id.bookmarksCardRoot)
        cardRoot?.setCardBackgroundColor(cardBgColor)
        cardRoot?.cardElevation = 0f
        cardRoot?.foreground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(Color.TRANSPARENT)
            setStroke(strokePx, strokeGold)
        }
        if (cardRoot != null && cardRoot.findViewWithTag<View>("liquid_wave_bg") == null) {
            val waveBg = LiquidWaveBackgroundView(context).apply {
                tag = "liquid_wave_bg"
                alpha = 0.14f
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            cardRoot.addView(waveBg, 0)
        }

        llTabSwitcher.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(insetGlass)
            setStroke(strokePx, strokeSilver)
        }

        tvBookmarksTitle.setTextColor(textPrimaryColor)
        tvEmptyTitle.setTextColor(textPrimaryColor)
        tvEmptyMessage.setTextColor(textSecondaryColor)

        btnClose.imageTintList = ColorStateList.valueOf(textPrimaryColor)
        ivEmptyIcon.imageTintList = ColorStateList.valueOf(accentColor)

        dragHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 4f * density
            setColor(handleColor)
        }
        dividerTop.setBackgroundColor(dividerColor)

        etSearchBookmarks.setTextColor(textPrimaryColor)
        etSearchBookmarks.setHintTextColor(textSecondaryColor)
        etSearchBookmarks.backgroundTintList = null
        etSearchBookmarks.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(insetGlass)
            setStroke(strokePx, strokeSilver)
        }
    }
}
