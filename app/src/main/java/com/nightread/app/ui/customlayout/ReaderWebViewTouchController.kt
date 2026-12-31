package com.nightread.app.ui.customlayout

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import android.widget.Magnifier
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Управление жестами, зонами тапов, выделением текста, лупой и автопролистыванием у краёв в WebView.
 */
internal class ReaderWebViewTouchController(
    private val webView: WebView,
    private val onNextPage: () -> Unit,
    private val onPreviousPage: () -> Unit,
    private val onToggleBars: () -> Unit,
    private val onTopLeftTap: () -> Unit,
    private val onTopRightTap: () -> Unit,
    private val onVerticalScroll: (Float, Float) -> Unit,
    private val onHighlightNoteClicked: (Int) -> Unit,
    private val onFootnoteClicked: (String, String) -> Unit,
    private val onImageClicked: (String, String) -> Unit,
    private val getIsFootnotePopupEnabled: () -> Boolean,
    private val getIsImageZoomEnabled: () -> Boolean,
    private val getTapZoneScheme: () -> String,
    private val getNoteHighlightsJson: () -> String
) {
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var downTime = 0L
    private var isVerticalDrag = false
    private var isHorizontalSwipe = false
    private var isLongPressTriggered = false
    private var isMultiTouchIgnored = false
    private var lastExtendEvalTime = 0L
    private var lastSwipeDragEvalTime = 0L
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(320L, 550L)

    private var isSelectionActive = false
    private var hasStartHandle = false
    private var hasEndHandle = false
    private var selStartX = 0f
    private var selStartY = 0f
    private var selEndX = 0f
    private var selEndY = 0f
    private val selBarRect = RectF()
    private val selDoneRect = RectF()
    private val selCloseRect = RectF()
    private var draggingHandle: String? = null
    private var handleDragOffsetY = 0f
    private var pendingBarAction: String? = null
    private var wasSelectionActiveOnDown = false
    private var magnifier: Magnifier? = null
    private var activeEdgeTurnDir = 0
    private var lastDragX = 0f
    private var lastDragY = 0f
    private val edgeTurnDwellMs = 450L
    private val edgeTurnRepeatMs = 650L

    private val edgeTurnRunnable = object : Runnable {
        override fun run() {
            val dir = activeEdgeTurnDir
            if (dir == 0 || (draggingHandle == null && !isLongPressTriggered) || webView.width <= 0 || webView.height <= 0) {
                activeEdgeTurnDir = 0
                setEdgeGlow("none")
                return
            }
            val whichArg = draggingHandle?.let { "'$it'" } ?: "null"
            webView.evaluateJavascript(
                "window.turnPagePreservingSelection ? window.turnPagePreservingSelection($dir, $whichArg) : ''"
            ) { raw ->
                applySelectionStateFromJs(raw)
                val turned = try {
                    val jsonStr = raw?.let { JSONTokener(it).nextValue()?.toString() } ?: ""
                    jsonStr.startsWith("{") && JSONObject(jsonStr).optBoolean("turned", false)
                } catch (_: Exception) {
                    false
                }
                if (turned) {
                    webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val loupeY = if (draggingHandle != null) {
                        (lastDragY - handleDragOffsetY).coerceIn(0f, webView.height.toFloat())
                    } else {
                        lastDragY.coerceIn(0f, webView.height.toFloat())
                    }
                    showLoupe(lastDragX, loupeY)
                    if (activeEdgeTurnDir == dir && (draggingHandle != null || isLongPressTriggered)) {
                        webView.postDelayed(this, edgeTurnRepeatMs)
                    }
                } else {
                    activeEdgeTurnDir = 0
                    setEdgeGlow("none")
                }
            }
        }
    }

    private val longPressRunnable = Runnable {
        if (!isVerticalDrag && !isHorizontalSwipe && draggingHandle == null && pendingBarAction == null && webView.width > 0 && webView.height > 0) {
            isLongPressTriggered = true
            val xNorm = (downX / webView.width.toFloat()).coerceIn(0f, 1f)
            val yNorm = (downY / webView.height.toFloat()).coerceIn(0f, 1f)
            webView.evaluateJavascript(
                "window.selectWordAtPoint ? window.selectWordAtPoint($xNorm, $yNorm) : ''"
            ) { raw ->
                applySelectionStateFromJs(raw)
                if (isSelectionActive && isLongPressTriggered) {
                    webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    showLoupe(downX, downY)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        webView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                cancelEdgeTurn()
                dismissLoupe()
            }
        })
        webView.setOnTouchListener { _, event -> handleTouch(event) }
    }

    fun resetSelection() {
        cancelEdgeTurn()
        dismissLoupe()
        resetSelectionState()
    }

    fun cleanup() {
        webView.removeCallbacks(edgeTurnRunnable)
        webView.removeCallbacks(longPressRunnable)
        activeEdgeTurnDir = 0
        dismissLoupe()
        magnifier = null
        resetSelectionState()
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        val densityPx = webView.resources.displayMetrics.density.coerceAtLeast(1f)
        val dragThreshold = 14f * densityPx
        val tapSlop = 16f * densityPx
        val handleHitRadius = 34f * densityPx

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastY = event.y
                downTime = System.currentTimeMillis()
                isVerticalDrag = false
                isHorizontalSwipe = false
                isLongPressTriggered = false
                isMultiTouchIgnored = false
                draggingHandle = null
                pendingBarAction = null
                wasSelectionActiveOnDown = isSelectionActive
                lastExtendEvalTime = 0L
                lastSwipeDragEvalTime = 0L
                webView.removeCallbacks(longPressRunnable)

                if (isSelectionActive && webView.width > 0 && webView.height > 0) {
                    when {
                        normRectContains(selDoneRect, downX, downY, 6f * densityPx) -> {
                            pendingBarAction = "done"
                            return true
                        }
                        normRectContains(selCloseRect, downX, downY, 8f * densityPx) -> {
                            pendingBarAction = "close"
                            return true
                        }
                        else -> {
                            val startDist = if (hasStartHandle) hypot(downX - selStartX * webView.width, downY - selStartY * webView.height) else Float.MAX_VALUE
                            val endDist = if (hasEndHandle) hypot(downX - selEndX * webView.width, downY - selEndY * webView.height) else Float.MAX_VALUE
                            val hitStart = hasStartHandle && startDist <= handleHitRadius
                            val hitEnd = hasEndHandle && endDist <= handleHitRadius
                            if (hitStart || hitEnd) {
                                draggingHandle = when {
                                    hitStart && hitEnd -> if (startDist <= endDist) "start" else "end"
                                    hitStart -> "start"
                                    else -> "end"
                                }
                                // Aim slightly above the teardrop bulb so selection & loupe track the text line
                                handleDragOffsetY = 22f * densityPx
                                webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                val targetY = (downY - handleDragOffsetY).coerceIn(0f, webView.height.toFloat())
                                showLoupe(downX, targetY)
                                val xNorm = (downX / webView.width.toFloat()).coerceIn(0f, 1f)
                                val yNorm = (targetY / webView.height.toFloat()).coerceIn(0f, 1f)
                                webView.evaluateJavascript(
                                    "window.dragSelectionHandle ? window.dragSelectionHandle('$draggingHandle', $xNorm, $yNorm) : ''"
                                ) { raw ->
                                    applySelectionStateFromJs(raw)
                                }
                                return true
                            }
                            if (normRectContains(selBarRect, downX, downY, 4f * densityPx)) {
                                pendingBarAction = "bar"
                                return true
                            }
                        }
                    }
                }

                webView.postDelayed(longPressRunnable, longPressTimeoutMs)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!isMultiTouchIgnored) {
                    isMultiTouchIgnored = true
                    webView.removeCallbacks(longPressRunnable)
                    cancelEdgeTurn()
                    dismissLoupe()
                    if (isHorizontalSwipe) {
                        webView.evaluateJavascript("if(window.snapCurrentPage){window.snapCurrentPage();}", null)
                    }
                    if (draggingHandle != null || isLongPressTriggered) {
                        draggingHandle = null
                        webView.evaluateJavascript(
                            "window.finishSelectionDrag ? window.finishSelectionDrag() : ''"
                        ) { raw ->
                            applySelectionStateFromJs(raw)
                        }
                    }
                    pendingBarAction = null
                    isVerticalDrag = false
                    isHorizontalSwipe = false
                    isLongPressTriggered = false
                    wasSelectionActiveOnDown = false
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isMultiTouchIgnored || event.pointerCount > 1) {
                    return true
                }
                val currentX = event.x
                val currentY = event.y
                val deltaX = currentX - downX
                val deltaY = currentY - downY

                if (pendingBarAction != null) {
                    return true
                }

                val activeHandle = draggingHandle
                if (activeHandle != null && webView.width > 0 && webView.height > 0) {
                    val targetY = (currentY - handleDragOffsetY).coerceIn(0f, webView.height.toFloat())
                    showLoupe(currentX, targetY)
                    updateEdgeTurnZone(currentX, currentY)
                    val now = System.currentTimeMillis()
                    if (now - lastExtendEvalTime >= 30L) {
                        lastExtendEvalTime = now
                        val xNorm = (currentX / webView.width.toFloat()).coerceIn(0f, 1f)
                        val yNorm = (targetY / webView.height.toFloat()).coerceIn(0f, 1f)
                        webView.evaluateJavascript(
                            "window.dragSelectionHandle ? window.dragSelectionHandle('$activeHandle', $xNorm, $yNorm) : ''"
                        ) { raw ->
                            applySelectionStateFromJs(raw)
                        }
                    }
                    return true
                }

                if (isLongPressTriggered) {
                    if (webView.width > 0 && webView.height > 0) {
                        showLoupe(currentX, currentY)
                        updateEdgeTurnZone(currentX, currentY)
                        val now = System.currentTimeMillis()
                        if (now - lastExtendEvalTime >= 30L) {
                            lastExtendEvalTime = now
                            val xNorm = (currentX / webView.width.toFloat()).coerceIn(0f, 1f)
                            val yNorm = (currentY / webView.height.toFloat()).coerceIn(0f, 1f)
                            webView.evaluateJavascript(
                                "window.extendSelectionToPoint ? window.extendSelectionToPoint($xNorm, $yNorm) : ''"
                            ) { raw ->
                                applySelectionStateFromJs(raw)
                            }
                        }
                    }
                    return true
                }

                if (abs(deltaX) > tapSlop || abs(deltaY) > tapSlop) {
                    webView.removeCallbacks(longPressRunnable)
                }

                if (!isVerticalDrag && !isHorizontalSwipe) {
                    if (abs(deltaX) > dragThreshold && abs(deltaX) >= abs(deltaY) * 1.1f) {
                        isHorizontalSwipe = true
                        resetSelectionState()
                        webView.evaluateJavascript("if(window.clearTextSelection){window.clearTextSelection();}", null)
                    } else if (abs(deltaY) > dragThreshold * 1.2f && abs(deltaY) > abs(deltaX) * 1.1f) {
                        isVerticalDrag = true
                        lastY = currentY
                    }
                }

                if (isHorizontalSwipe) {
                    val now = System.currentTimeMillis()
                    if (now - lastSwipeDragEvalTime >= 16L) {
                        lastSwipeDragEvalTime = now
                        val deltaCssPx = deltaX / densityPx
                        webView.evaluateJavascript("if(window.onSwipeDrag){window.onSwipeDrag($deltaCssPx);}", null)
                    }
                } else if (isVerticalDrag) {
                    val stepY = currentY - lastY
                    onVerticalScroll(downX, stepY)
                    lastY = currentY
                }
            }
            MotionEvent.ACTION_UP -> {
                if (isMultiTouchIgnored) {
                    isMultiTouchIgnored = false
                    return true
                }
                webView.removeCallbacks(longPressRunnable)
                cancelEdgeTurn()
                val upX = event.x
                val upY = event.y
                val deltaX = upX - downX
                val deltaY = upY - downY
                val duration = System.currentTimeMillis() - downTime
                val screenWidth = webView.width.coerceAtLeast(1)

                if (pendingBarAction != null) {
                    val action = pendingBarAction
                    pendingBarAction = null
                    when (action) {
                        "done" -> {
                            webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            resetSelectionState()
                            webView.evaluateJavascript("if(window.commitTextSelection){window.commitTextSelection();}", null)
                        }
                        "close" -> {
                            webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            resetSelectionState()
                            webView.evaluateJavascript("if(window.clearTextSelection){window.clearTextSelection();}", null)
                        }
                    }
                } else if (draggingHandle != null) {
                    dismissLoupe()
                    draggingHandle = null
                    webView.evaluateJavascript(
                        "window.finishSelectionDrag ? window.finishSelectionDrag() : ''"
                    ) { raw ->
                        applySelectionStateFromJs(raw)
                    }
                } else if (isLongPressTriggered) {
                    dismissLoupe()
                    webView.evaluateJavascript(
                        "window.finishSelectionDrag ? window.finishSelectionDrag() : ''"
                    ) { raw ->
                        applySelectionStateFromJs(raw)
                    }
                } else if (isHorizontalSwipe) {
                    val swipeCommitDistance = screenWidth * 0.12f
                    val isQuickFlick = abs(deltaX) > 36f * densityPx && duration < 320L
                    if (abs(deltaX) > swipeCommitDistance || isQuickFlick) {
                        if (deltaX > 0f) {
                            webView.evaluateJavascript("if(window.prevPage){window.prevPage();}else{false;}") { raw ->
                                if (raw == "true") onPreviousPage()
                            }
                        } else {
                            webView.evaluateJavascript("if(window.nextPage){window.nextPage();}else{false;}") { raw ->
                                if (raw == "true") onNextPage()
                            }
                        }
                    } else {
                        webView.evaluateJavascript("if(window.snapCurrentPage){window.snapCurrentPage();}", null)
                    }
                } else if (!isVerticalDrag) {
                    if (duration < 400L && abs(deltaX) < tapSlop && abs(deltaY) < tapSlop) {
                        if (wasSelectionActiveOnDown) {
                            resetSelectionState()
                            webView.evaluateJavascript("if(window.clearTextSelection){window.clearTextSelection();}", null)
                            return true
                        }
                        handleTapUp(upX, upY, screenWidth)
                    }
                }
                isVerticalDrag = false
                isHorizontalSwipe = false
                isLongPressTriggered = false
                wasSelectionActiveOnDown = false
            }
            MotionEvent.ACTION_CANCEL -> {
                webView.removeCallbacks(longPressRunnable)
                cancelEdgeTurn()
                dismissLoupe()
                if (isHorizontalSwipe) {
                    webView.evaluateJavascript("if(window.snapCurrentPage){window.snapCurrentPage();}", null)
                }
                if (draggingHandle != null || isLongPressTriggered) {
                    draggingHandle = null
                    webView.evaluateJavascript(
                        "window.finishSelectionDrag ? window.finishSelectionDrag() : ''"
                    ) { raw ->
                        applySelectionStateFromJs(raw)
                    }
                }
                pendingBarAction = null
                isVerticalDrag = false
                isHorizontalSwipe = false
                isLongPressTriggered = false
                isMultiTouchIgnored = false
                wasSelectionActiveOnDown = false
            }
        }
        return true
    }

    private fun handleTapUp(upX: Float, upY: Float, screenWidth: Int) {
        webView.evaluateJavascript("if(window.clearTextSelection){window.clearTextSelection();}", null)
        val screenHeight = webView.height.coerceAtLeast(1)
        val xNorm = (upX / screenWidth.toFloat()).coerceIn(0f, 1f)
        val yNorm = (upY / screenHeight.toFloat()).coerceIn(0f, 1f)
        val hasHighlights = getNoteHighlightsJson().let { it.isNotBlank() && it != "[]" }
        val isFootnotePopupEnabled = getIsFootnotePopupEnabled()
        val isImageZoomEnabled = getIsImageZoomEnabled()

        if (hasHighlights || isFootnotePopupEnabled || isImageZoomEnabled) {
            webView.evaluateJavascript(
                "window.findInteractiveAtPoint ? window.findInteractiveAtPoint($xNorm, $yNorm) : '{\"kind\":\"none\"}'"
            ) { raw ->
                var handled = false
                try {
                    val jsonStr = raw?.let { JSONTokener(it).nextValue()?.toString() } ?: ""
                    if (jsonStr.startsWith("{")) {
                        val obj = JSONObject(jsonStr)
                        when (obj.optString("kind")) {
                            "highlight" -> if (hasHighlights) {
                                val hitId = obj.optInt("id", -1)
                                if (hitId > 0) {
                                    webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    onHighlightNoteClicked(hitId)
                                    handled = true
                                }
                            }
                            "footnote" -> if (isFootnotePopupEnabled) {
                                val href = obj.optString("href", "")
                                val label = obj.optString("label", "")
                                if (href.isNotBlank()) {
                                    webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    onFootnoteClicked(href, label)
                                    handled = true
                                }
                            }
                            "image" -> if (isImageZoomEnabled) {
                                val src = obj.optString("src", "")
                                val alt = obj.optString("alt", "")
                                if (src.isNotBlank()) {
                                    webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    onImageClicked(src, alt)
                                    handled = true
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
                if (!handled) {
                    handleNormalTap(xNorm, yNorm)
                }
            }
        } else {
            handleNormalTap(xNorm, yNorm)
        }
    }

    private fun handleNormalTap(xNorm: Float, yNorm: Float) {
        val goPrev = {
            webView.evaluateJavascript("if(window.prevPage){window.prevPage();}else{false;}") { raw ->
                if (raw == "true") onPreviousPage()
            }
        }
        val goNext = {
            webView.evaluateJavascript("if(window.nextPage){window.nextPage();}else{false;}") { raw ->
                if (raw == "true") onNextPage()
            }
        }
        when (getTapZoneScheme()) {
            "disabled" -> {
                if (xNorm in 0.22f..0.78f && yNorm in 0.20f..0.80f) {
                    onToggleBars()
                }
            }
            "one_hand" -> {
                when {
                    xNorm < 0.22f && yNorm < 0.14f -> onTopLeftTap()
                    xNorm > 0.78f && yNorm < 0.14f -> onTopRightTap()
                    xNorm in 0.28f..0.68f && yNorm in 0.26f..0.64f -> onToggleBars()
                    xNorm < 0.28f && yNorm < 0.68f -> goPrev()
                    else -> goNext()
                }
            }
            "next_everywhere" -> {
                when {
                    xNorm < 0.22f && yNorm < 0.14f -> onTopLeftTap()
                    xNorm > 0.78f && yNorm < 0.14f -> onTopRightTap()
                    xNorm < 0.18f -> goPrev()
                    xNorm in 0.30f..0.70f && yNorm in 0.28f..0.72f -> onToggleBars()
                    else -> goNext()
                }
            }
            else -> { // "classic"
                when {
                    xNorm < 0.22f && yNorm < 0.14f -> onTopLeftTap()
                    xNorm > 0.78f && yNorm < 0.14f -> onTopRightTap()
                    xNorm < 0.25f -> goPrev()
                    xNorm > 0.75f -> goNext()
                    else -> onToggleBars()
                }
            }
        }
    }

    private fun setEdgeGlow(side: String) {
        webView.evaluateJavascript(
            "if(window.setSelectionEdgeGlow){window.setSelectionEdgeGlow('$side');}",
            null
        )
    }

    private fun showLoupe(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !webView.isAttachedToWindow) return
        val m = magnifier ?: createReaderMagnifier(webView).also { magnifier = it }
        runCatching {
            m?.show(
                x.coerceIn(0f, webView.width.toFloat().coerceAtLeast(1f)),
                y.coerceIn(0f, webView.height.toFloat().coerceAtLeast(1f))
            )
        }
    }

    private fun dismissLoupe() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { magnifier?.dismiss() }
        }
    }

    private fun resetSelectionState() {
        isSelectionActive = false
        hasStartHandle = false
        hasEndHandle = false
        draggingHandle = null
        pendingBarAction = null
        activeEdgeTurnDir = 0
        selBarRect.setEmpty()
        selDoneRect.setEmpty()
        selCloseRect.setEmpty()
    }

    private fun updateRectFromJson(target: RectF, obj: JSONObject?) {
        if (obj == null) {
            target.setEmpty()
        } else {
            target.set(
                obj.optDouble("l", 0.0).toFloat(),
                obj.optDouble("t", 0.0).toFloat(),
                obj.optDouble("r", 0.0).toFloat(),
                obj.optDouble("b", 0.0).toFloat()
            )
        }
    }

    private fun applySelectionStateFromJs(raw: String?) {
        try {
            val jsonStr = raw?.let { JSONTokener(it).nextValue()?.toString() } ?: ""
            if (!jsonStr.startsWith("{")) return
            val obj = JSONObject(jsonStr)
            val active = obj.optBoolean("active", false)
            if (!active) {
                resetSelectionState()
                return
            }
            isSelectionActive = true
            val startObj = obj.optJSONObject("start")
            if (startObj != null) {
                hasStartHandle = true
                selStartX = startObj.optDouble("x", 0.0).toFloat()
                selStartY = startObj.optDouble("y", 0.0).toFloat()
            } else {
                hasStartHandle = false
            }
            val endObj = obj.optJSONObject("end")
            if (endObj != null) {
                hasEndHandle = true
                selEndX = endObj.optDouble("x", 0.0).toFloat()
                selEndY = endObj.optDouble("y", 0.0).toFloat()
            } else {
                hasEndHandle = false
            }
            updateRectFromJson(selBarRect, obj.optJSONObject("bar"))
            updateRectFromJson(selDoneRect, obj.optJSONObject("btnDone"))
            updateRectFromJson(selCloseRect, obj.optJSONObject("btnClose"))
        } catch (_: Exception) {
        }
    }

    private fun normRectContains(r: RectF, xPx: Float, yPx: Float, padPx: Float): Boolean {
        if (r.isEmpty || webView.width <= 0 || webView.height <= 0) return false
        return xPx >= r.left * webView.width - padPx &&
            xPx <= r.right * webView.width + padPx &&
            yPx >= r.top * webView.height - padPx &&
            yPx <= r.bottom * webView.height + padPx
    }

    private fun cancelEdgeTurn() {
        if (activeEdgeTurnDir != 0) {
            activeEdgeTurnDir = 0
            setEdgeGlow("none")
        }
        webView.removeCallbacks(edgeTurnRunnable)
    }

    private fun updateEdgeTurnZone(xPx: Float, yPx: Float) {
        if (webView.width <= 0 || webView.height <= 0) return
        lastDragX = xPx
        lastDragY = yPx
        val w = webView.width.toFloat()
        val h = webView.height.toFloat()
        val desiredDir = when {
            xPx < w * 0.12f || yPx < h * 0.08f -> -1
            xPx > w * 0.88f || yPx > h * 0.92f -> 1
            else -> 0
        }
        if (desiredDir != activeEdgeTurnDir) {
            webView.removeCallbacks(edgeTurnRunnable)
            activeEdgeTurnDir = desiredDir
            when (desiredDir) {
                -1 -> {
                    setEdgeGlow("left")
                    webView.postDelayed(edgeTurnRunnable, edgeTurnDwellMs)
                }
                1 -> {
                    setEdgeGlow("right")
                    webView.postDelayed(edgeTurnRunnable, edgeTurnDwellMs)
                }
                else -> setEdgeGlow("none")
            }
        }
    }

    private fun createReaderMagnifier(view: View): Magnifier? {
        return runCatching {
            val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    val widthPx = (192f * density).toInt()
                    val heightPx = (58f * density).toInt()
                    val radiusPx = 29f * density
                    val strokePx = (1.5f * density).toInt().coerceAtLeast(1)
                    val borderOverlay = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = radiusPx
                        setColor(AndroidColor.TRANSPARENT)
                        setStroke(strokePx, 0xCCE5C07B.toInt())
                    }
                    Magnifier.Builder(view)
                        .setSize(widthPx, heightPx)
                        .setCornerRadius(radiusPx)
                        .setInitialZoom(1.65f)
                        .setElevation(10f * density)
                        .setDefaultSourceToMagnifierOffset(0, (-78f * density).toInt())
                        .setClippingEnabled(true)
                        .setOverlay(borderOverlay)
                        .build()
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    @Suppress("DEPRECATION")
                    Magnifier(view)
                }
                else -> null
            }
        }.getOrNull()
    }
}
