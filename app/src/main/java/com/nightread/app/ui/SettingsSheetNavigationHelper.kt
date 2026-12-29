package com.nightread.app.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.fragment.app.DialogFragment
import com.nightread.app.R

internal object SettingsSheetNavigationHelper {

    fun setupAccordionSections(
        fragment: DialogFragment,
        rootView: View,
        getExpandedSectionIndex: () -> Int,
        setExpandedSectionIndex: (Int) -> Unit
    ) {
        val context = fragment.requireContext()
        val scrollSettings = rootView.findViewById<ScrollView>(R.id.scrollSettings)
        val container = rootView.findViewById<LinearLayout>(R.id.layoutAccordionContainer) ?: return
        val mainMenu = rootView.findViewById<View>(R.id.layoutSettingsMainMenu)
        val btnBack = rootView.findViewById<ImageButton>(R.id.btnSettingsBack)
        val tvTitle = rootView.findViewById<TextView>(R.id.tvSettingsTitle)
        val cardQuick = rootView.findViewById<View>(R.id.cardQuickControls)
        val contentColumn = rootView.findViewById<ViewGroup>(R.id.settingsContentColumn)
        val defaultTitle = fragment.getString(R.string.drawer_settings)

        data class SectionViews(
            val title: String,
            val card: CardView?,
            val header: View?,
            val content: View?
        )

        val sections = listOf(
            SectionViews(
                "Вид и свет",
                rootView.findViewById(R.id.cardSectionLight),
                rootView.findViewById(R.id.headerSectionLight),
                rootView.findViewById(R.id.contentSectionLight)
            ),
            SectionViews(
                "Текст и вёрстка",
                rootView.findViewById(R.id.cardSectionText),
                rootView.findViewById(R.id.headerSectionText),
                rootView.findViewById(R.id.contentSectionText)
            ),
            SectionViews(
                "Управление и экран",
                rootView.findViewById(R.id.cardSectionControls),
                rootView.findViewById(R.id.headerSectionControls),
                rootView.findViewById(R.id.contentSectionControls)
            ),
            SectionViews(
                "Озвучка и сон",
                rootView.findViewById(R.id.cardSectionAudio),
                rootView.findViewById(R.id.headerSectionAudio),
                rootView.findViewById(R.id.contentSectionAudio)
            )
        )

        // Consistent dark glass + muted gold border on the 4 main menu tiles
        val density = fragment.resources.displayMetrics.density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val tileStroke = Color.parseColor("#45E5C07B")
        val tileFill = Color.parseColor("#EB182135")
        sections.forEach { s ->
            s.card?.setCardBackgroundColor(tileFill)
            s.card?.foreground = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(Color.TRANSPARENT)
                setStroke(strokePx, tileStroke)
            }
        }
        btnBack?.imageTintList = ColorStateList.valueOf(Color.parseColor("#E5C07B"))

        fun computeDialogWidth(): Int {
            val metrics = fragment.resources.displayMetrics
            val d = metrics.density
            val maxAllowed = (metrics.widthPixels - (24 * d).toInt()).coerceAtLeast(260)
            return (metrics.widthPixels * 0.72)
                .toInt()
                .coerceIn((280 * d).toInt().coerceAtMost(maxAllowed), (360 * d).toInt())
                .coerceAtMost(maxAllowed)
        }

        fun applyExactHeight() {
            val sv = scrollSettings ?: return
            val col = contentColumn ?: return
            val cardRoot = rootView.findViewById<CardView>(R.id.settingsCardRoot) ?: return
            val waveBg = cardRoot.findViewWithTag<View>("liquid_wave_bg")
            if (!fragment.isAdded || fragment.view == null) return

            val metrics = fragment.resources.displayMetrics
            val d = metrics.density
            val dialogWidth = computeDialogWidth()
            val topOffsetPx = (60 * d).toInt()
            val bottomMarginPx = (28 * d).toInt()
            val maxTotalHeight = (metrics.heightPixels - topOffsetPx - bottomMarginPx)
                .coerceAtLeast((300 * d).toInt())

            // Measure fixed top chrome (header + divider + optional quick strip + vertical paddings)
            val innerWidth = (dialogWidth - col.paddingLeft - col.paddingRight).coerceAtLeast(1)
            val widthExact = View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY)
            val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)

            var fixedHeight = col.paddingTop + col.paddingBottom
            for (i in 0 until col.childCount) {
                val child = col.getChildAt(i)
                if (child === sv || child.visibility == View.GONE) continue
                val mlp = child.layoutParams as? ViewGroup.MarginLayoutParams
                val topM = mlp?.topMargin ?: 0
                val botM = mlp?.bottomMargin ?: 0
                child.measure(widthExact, unspecified)
                fixedHeight += child.measuredHeight + topM + botM
            }

            // Measure active ScrollView content directly (never trust stale post-transition heights)
            container.measure(widthExact, unspecified)
            val contentHeight = container.measuredHeight
            val maxScrollHeight = (maxTotalHeight - fixedHeight).coerceAtLeast((180 * d).toInt())
            val scrollHeight = contentHeight.coerceAtMost(maxScrollHeight)

            val svLp = sv.layoutParams
            val targetSvLpHeight = if (contentHeight > maxScrollHeight) maxScrollHeight else ViewGroup.LayoutParams.WRAP_CONTENT
            if (svLp.height != targetSvLpHeight) {
                svLp.height = targetSvLpHeight
                sv.layoutParams = svLp
            }

            val exactTotalHeight = (fixedHeight + scrollHeight).coerceAtMost(maxTotalHeight)

            // Sync waveBg, cardRoot, and floating Dialog window immediately (both grow AND shrink)
            waveBg?.let { bg ->
                val bgLp = bg.layoutParams
                if (bgLp.height != exactTotalHeight) {
                    bgLp.height = exactTotalHeight
                    bg.layoutParams = bgLp
                }
            }
            val rootLp = cardRoot.layoutParams
            if (rootLp != null && rootLp.height != exactTotalHeight) {
                rootLp.height = exactTotalHeight
                cardRoot.layoutParams = rootLp
            }
            fragment.dialog?.window?.setLayout(dialogWidth, exactTotalHeight)
        }

        val pendingResize = Runnable { applyExactHeight() }
        fun fitScrollHeight() {
            val sv = scrollSettings ?: return
            sv.removeCallbacks(pendingResize)
            sv.post(pendingResize)
        }

        fun showScreen(index: Int, animate: Boolean) {
            val wasMain = getExpandedSectionIndex() !in sections.indices
            setExpandedSectionIndex(index)
            val isMain = index !in sections.indices

            btnBack?.visibility = if (isMain) View.GONE else View.VISIBLE
            tvTitle?.text = if (isMain) defaultTitle else sections[index].title
            cardQuick?.visibility = if (isMain) View.VISIBLE else View.GONE
            mainMenu?.visibility = if (isMain) View.VISIBLE else View.GONE
            sections.forEachIndexed { idx, s ->
                s.content?.visibility = if (idx == index) View.VISIBLE else View.GONE
            }
            scrollSettings?.scrollTo(0, 0)
            if (isMain) {
                SettingsSheetThemeHelper.refreshAccordionSummaries(context, rootView)
            }

            // Resize background, card, and floating window synchronously so shrinking never leaves a dark tail
            applyExactHeight()

            if (animate) {
                val incoming = if (isMain) mainMenu else sections[index].content
                val shiftPx = (if (isMain && !wasMain) -18f else 18f) * density
                incoming?.animate()?.cancel()
                incoming?.alpha = 0f
                incoming?.translationX = shiftPx
                incoming?.animate()
                    ?.alpha(1f)
                    ?.translationX(0f)
                    ?.setDuration(180L)
                    ?.start()
            }
        }

        // Start on the compact iOS-style Main Menu
        showScreen(index = -1, animate = false)
        // Re-measure once dialog window has attached so exact pixel dimensions are locked in
        scrollSettings?.post { applyExactHeight() }

        sections.forEachIndexed { idx, s ->
            s.header?.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showScreen(index = idx, animate = true)
            }
        }

        btnBack?.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showScreen(index = -1, animate = true)
        }

        // Pressing system Back inside a sub-screen returns to Main Menu instead of closing the dialog
        fragment.dialog?.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK &&
                event.action == KeyEvent.ACTION_UP &&
                getExpandedSectionIndex() != -1
            ) {
                showScreen(index = -1, animate = true)
                true
            } else {
                false
            }
        }

        // Re-fit exact height whenever internal controls expand/collapse (e.g. Warm Filter / Extra Dim / Sleep Timer)
        container.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) {
                fitScrollHeight()
            }
        }
    }
}
