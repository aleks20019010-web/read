package com.nightread.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.nightread.app.data.PositionHistoryManager

internal class SyncPendingConflictsCardHelper {
    private var pendingConflictsCard: LinearLayout? = null
    private var txtPendingConflictsTitle: TextView? = null

    fun setup(
        ctx: Context,
        anchorBelow: TextView,
        onResolveClicked: () -> Unit
    ) {
        val parent = anchorBelow.parent as? LinearLayout ?: return
        val index = parent.indexOfChild(anchorBelow)
        if (index < 0) return
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(Color.parseColor("#2A221C12"))
                setStroke(dp(1), Color.parseColor("#88E5C07B"))
            }

            val titleTv = TextView(ctx).apply {
                text = "Конфликты прогресса: 0"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(GlassDialogHelper.GOLD)
            }
            txtPendingConflictsTitle = titleTv
            addView(titleTv)

            val descTv = TextView(ctx).apply {
                text = "Есть расхождения позиций между устройствами или облаками"
                textSize = 12f
                setTextColor(GlassDialogHelper.TEXT_SECONDARY)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(3)
                }
            }
            addView(descTv)

            val btnResolve = MaterialButton(ctx).apply {
                text = "Выбрать позиции"
                isAllCaps = false
                textSize = 13f
                setTextColor(Color.parseColor("#12141A"))
                backgroundTintList = ColorStateList.valueOf(GlassDialogHelper.GOLD)
                cornerRadius = dp(10)
                setOnClickListener { onResolveClicked() }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10)
                }
            }
            addView(btnResolve)
        }

        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(10)
            bottomMargin = dp(12)
        }
        parent.addView(card, index, params)
        pendingConflictsCard = card
        updateCount(PositionHistoryManager.refreshPendingConflictsCount(ctx))
    }

    fun updateCount(count: Int) {
        val card = pendingConflictsCard ?: return
        if (count > 0) {
            card.visibility = View.VISIBLE
            txtPendingConflictsTitle?.text = "Конфликты прогресса: $count"
        } else {
            card.visibility = View.GONE
        }
    }
}
