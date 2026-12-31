package com.nightread.app.ui.customlayout

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun ReaderWebViewComponent(
    modifier: Modifier = Modifier,
    htmlContent: String,
    initialLoadedStyleKey: String? = null,
    initialLoadedAnimationMode: String? = null,
    fontFamily: String = "Serif",
    fontSize: Float,
    fontWeight: Float,
    lineHeight: Float,
    textColorHex: String = "#000000",
    bgColorHex: String = "#FFFFFF",
    isHyphenationEnabled: Boolean = true,
    textAlignment: String = "justify",
    paragraphIndentDp: Int = 12,
    letterSpacingEm: Float = 0.0f,
    wordSpacingEm: Float = 0.0f,
    pageAnimation: String = "slide",
    topPaddingDp: Int = 0,
    bottomPaddingDp: Int = 20,
    leftPaddingDp: Int = 8,
    rightPaddingDp: Int = 8,
    themeColor: Color,
    bgColor: Color,
    currentPage: Int = 0,
    targetOffset: Int? = null,
    onTargetOffsetHandled: () -> Unit = {},
    noteHighlightsJson: String = "[]",
    onPositionChanged: (Int, Int, Int) -> Unit,
    onWordSelected: (String) -> Unit,
    onNoteClicked: (String) -> Unit,
    onFootnoteClicked: (String, String) -> Unit = { _, _ -> },
    onImageClicked: (String, String) -> Unit = { _, _ -> },
    isFootnotePopupEnabled: Boolean = true,
    isImageZoomEnabled: Boolean = true,
    tapZoneScheme: String = "classic",
    onHighlightNoteClicked: (Int) -> Unit = {},
    onNextPage: () -> Unit = {},
    onPreviousPage: () -> Unit = {},
    onToggleBars: () -> Unit = {},
    onTopLeftTap: () -> Unit = {},
    onTopRightTap: () -> Unit = {},
    onVerticalScroll: (Float, Float) -> Unit = { _, _ -> },
    onWebViewCreated: (WebView) -> Unit = {},
    onWebViewReleased: (WebView) -> Unit = {}
) {
    val latestOnNextPage by rememberUpdatedState(onNextPage)
    val latestOnPreviousPage by rememberUpdatedState(onPreviousPage)
    val latestOnToggleBars by rememberUpdatedState(onToggleBars)
    val latestOnTopLeftTap by rememberUpdatedState(onTopLeftTap)
    val latestOnTopRightTap by rememberUpdatedState(onTopRightTap)
    val latestOnVerticalScroll by rememberUpdatedState(onVerticalScroll)
    val latestOnWordSelected by rememberUpdatedState(onWordSelected)
    val latestOnNoteClicked by rememberUpdatedState(onNoteClicked)
    val latestOnFootnoteClicked by rememberUpdatedState(onFootnoteClicked)
    val latestOnImageClicked by rememberUpdatedState(onImageClicked)
    val latestIsFootnotePopupEnabled by rememberUpdatedState(isFootnotePopupEnabled)
    val latestIsImageZoomEnabled by rememberUpdatedState(isImageZoomEnabled)
    val latestTapZoneScheme by rememberUpdatedState(tapZoneScheme)
    val latestOnHighlightNoteClicked by rememberUpdatedState(onHighlightNoteClicked)
    val selectionResetRef = remember { arrayOf<(() -> Unit)?>(null) }
    val cleanupRef = remember { arrayOf<(() -> Unit)?>(null) }
    val latestOnWebViewCreated by rememberUpdatedState(onWebViewCreated)
    val latestOnWebViewReleased by rememberUpdatedState(onWebViewReleased)
    val latestNoteHighlightsJson by rememberUpdatedState(noteHighlightsJson)

    var lastLoadedHtml by remember { mutableStateOf("") }
    var lastStyleKey by remember { mutableStateOf("") }
    var lastAnimationMode by remember { mutableStateOf(pageAnimation) }
    var lastAppliedHighlightsJson by remember { mutableStateOf("") }
    var lastSentTargetOffset by remember { mutableIntStateOf(Int.MIN_VALUE) }
    var lastValidOffset by remember { mutableIntStateOf(-1) }

    val currentTargetOffset by rememberUpdatedState(targetOffset)
    val currentOnTargetOffsetHandled by rememberUpdatedState(onTargetOffsetHandled)
    val currentCurrentPage by rememberUpdatedState(currentPage)
    val currentOnPositionChanged by rememberUpdatedState(onPositionChanged)

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(
                    AndroidColor.argb(
                        (bgColor.alpha * 255).toInt(),
                        (bgColor.red * 255).toInt(),
                        (bgColor.green * 255).toInt(),
                        (bgColor.blue * 255).toInt()
                    )
                )
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = true
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    setSupportZoom(false)
                    builtInZoomControls = false
                    displayZoomControls = false
                }

                alpha = 0f
                val bridge = ReaderWebViewBridge(
                    onPositionChanged = { offset, page, total ->
                        val target = currentTargetOffset
                        if (offset >= 0) {
                            lastValidOffset = offset
                        }
                        currentOnPositionChanged(offset, page, total)
                        post {
                            alpha = 1f
                        }
                        if (target != null) {
                            lastSentTargetOffset = Int.MIN_VALUE
                            currentOnTargetOffsetHandled()
                        }
                    },
                    onWordSelected = { text ->
                        post { latestOnWordSelected(text) }
                    },
                    onNoteClicked = { noteId ->
                        post {
                            latestOnNoteClicked(noteId)
                            if (latestIsFootnotePopupEnabled) {
                                latestOnFootnoteClicked(noteId, "")
                            }
                        }
                    },
                    onHighlightNoteClicked = { noteId ->
                        post { latestOnHighlightNoteClicked(noteId) }
                    }
                )
                addJavascriptInterface(bridge, "ReaderBridge")

                webViewClient = ReaderWebViewClientFactory.createWebViewClient(
                    getTargetOffset = { currentTargetOffset },
                    getLastValidOffset = { lastValidOffset },
                    getCurrentPage = { currentCurrentPage },
                    getNoteHighlightsJson = { latestNoteHighlightsJson },
                    onHighlightsApplied = { hlJson -> lastAppliedHighlightsJson = hlJson }
                )

                val touchController = ReaderWebViewTouchController(
                    webView = this,
                    onNextPage = { latestOnNextPage() },
                    onPreviousPage = { latestOnPreviousPage() },
                    onToggleBars = { latestOnToggleBars() },
                    onTopLeftTap = { latestOnTopLeftTap() },
                    onTopRightTap = { latestOnTopRightTap() },
                    onVerticalScroll = { startX, stepY -> latestOnVerticalScroll(startX, stepY) },
                    onHighlightNoteClicked = { id -> latestOnHighlightNoteClicked(id) },
                    onFootnoteClicked = { href, label -> latestOnFootnoteClicked(href, label) },
                    onImageClicked = { src, alt -> latestOnImageClicked(src, alt) },
                    getIsFootnotePopupEnabled = { latestIsFootnotePopupEnabled },
                    getIsImageZoomEnabled = { latestIsImageZoomEnabled },
                    getTapZoneScheme = { latestTapZoneScheme },
                    getNoteHighlightsJson = { latestNoteHighlightsJson }
                )
                touchController.attach()
                selectionResetRef[0] = { touchController.resetSelection() }
                cleanupRef[0] = { touchController.cleanup() }

                lastLoadedHtml = htmlContent
                lastStyleKey = initialLoadedStyleKey ?: ReaderWebViewClientFactory.buildStyleKey(
                    fontFamily = fontFamily,
                    fontSize = fontSize,
                    fontWeight = fontWeight,
                    lineHeight = lineHeight,
                    textColorHex = textColorHex,
                    bgColorHex = bgColorHex,
                    isHyphenationEnabled = isHyphenationEnabled,
                    topPaddingDp = topPaddingDp,
                    bottomPaddingDp = bottomPaddingDp,
                    leftPaddingDp = leftPaddingDp,
                    rightPaddingDp = rightPaddingDp,
                    textAlignment = textAlignment,
                    paragraphIndentDp = paragraphIndentDp,
                    letterSpacingEm = letterSpacingEm,
                    wordSpacingEm = wordSpacingEm
                )
                lastAnimationMode = initialLoadedAnimationMode ?: pageAnimation
                val baseUrl = "file://${context.cacheDir.absolutePath}/"
                loadDataWithBaseURL(baseUrl, htmlContent, "text/html", "UTF-8", null)
                latestOnWebViewCreated(this)
            }
        },
        update = { view ->
            val currentStyleKey = ReaderWebViewClientFactory.buildStyleKey(
                fontFamily = fontFamily,
                fontSize = fontSize,
                fontWeight = fontWeight,
                lineHeight = lineHeight,
                textColorHex = textColorHex,
                bgColorHex = bgColorHex,
                isHyphenationEnabled = isHyphenationEnabled,
                topPaddingDp = topPaddingDp,
                bottomPaddingDp = bottomPaddingDp,
                leftPaddingDp = leftPaddingDp,
                rightPaddingDp = rightPaddingDp,
                textAlignment = textAlignment,
                paragraphIndentDp = paragraphIndentDp,
                letterSpacingEm = letterSpacingEm,
                wordSpacingEm = wordSpacingEm
            )

            if (htmlContent != lastLoadedHtml) {
                lastLoadedHtml = htmlContent
                lastStyleKey = currentStyleKey
                lastAnimationMode = pageAnimation
                lastAppliedHighlightsJson = ""
                lastSentTargetOffset = Int.MIN_VALUE
                selectionResetRef[0]?.invoke()
                Log.d("WEBVIEW_ENGINE", "WebView content changed, reloading HTML.")
                view.alpha = 0f
                val baseUrl = "file://${view.context.cacheDir.absolutePath}/"
                view.loadDataWithBaseURL(baseUrl, htmlContent, "text/html", "UTF-8", null)
            } else {
                if (pageAnimation != lastAnimationMode) {
                    lastAnimationMode = pageAnimation
                    val safeAnim = ReaderWebViewClientFactory.escapeJsSingleQuoted(pageAnimation)
                    view.evaluateJavascript("if (window.setPageAnimation) { window.setPageAnimation('$safeAnim'); }", null)
                }
                if (currentStyleKey != lastStyleKey) {
                    lastStyleKey = currentStyleKey
                    selectionResetRef[0]?.invoke()
                    view.evaluateJavascript("if (window.clearTextSelection) { window.clearTextSelection(); }", null)
                    Log.d("WEBVIEW_ENGINE", "Updating WebView styles seamlessly without full reload.")
                    val safeFont = ReaderWebViewClientFactory.escapeJsSingleQuoted(fontFamily)
                    val safeTextColor = ReaderWebViewClientFactory.escapeJsSingleQuoted(textColorHex)
                    val safeBgColor = ReaderWebViewClientFactory.escapeJsSingleQuoted(bgColorHex)
                    val safeAlign = ReaderWebViewClientFactory.escapeJsSingleQuoted(textAlignment)
                    val jsCode = "if (window.updateStyles) { window.updateStyles('$safeFont', $fontSize,$fontWeight, $lineHeight, '$safeTextColor', '$safeBgColor',${if (isHyphenationEnabled) "true" else "false"}, $topPaddingDp,$bottomPaddingDp, $leftPaddingDp,$rightPaddingDp, '$safeAlign', $paragraphIndentDp, $letterSpacingEm, $wordSpacingEm); }"
                    view.evaluateJavascript(jsCode, null)
                    if (targetOffset != null && targetOffset != lastSentTargetOffset) {
                        lastSentTargetOffset = targetOffset
                        Log.d("WEBVIEW_ENGINE", "WebView scrolling to targetOffset after style update: $targetOffset")
                        view.evaluateJavascript("if (window.scrollToOffset) { window.scrollToOffset($targetOffset); }", null)
                    }
                } else if (targetOffset != null && targetOffset != lastSentTargetOffset) {
                    lastSentTargetOffset = targetOffset
                    Log.d("WEBVIEW_ENGINE", "WebView scrolling to targetOffset: $targetOffset")
                    view.evaluateJavascript("if (window.scrollToOffset) { window.scrollToOffset($targetOffset); }", null)
                }
                if (noteHighlightsJson != lastAppliedHighlightsJson) {
                    lastAppliedHighlightsJson = noteHighlightsJson
                    val quoted = JSONObject.quote(noteHighlightsJson)
                    view.evaluateJavascript("if (window.applyNoteHighlights) { window.applyNoteHighlights($quoted); }", null)
                }
            }
        },
        onRelease = { view ->
            cleanupRef[0]?.invoke()
            cleanupRef[0] = null
            selectionResetRef[0] = null
            latestOnWebViewReleased(view)
            runCatching {
                view.setOnTouchListener(null)
                view.handler?.removeCallbacksAndMessages(null)
                view.stopLoading()
                view.removeJavascriptInterface("ReaderBridge")
                view.clearHistory()
                view.loadUrl("about:blank")
                view.onPause()
                (view.parent as? ViewGroup)?.removeView(view)
                view.removeAllViews()
                view.destroy()
            }
        }
    )
}