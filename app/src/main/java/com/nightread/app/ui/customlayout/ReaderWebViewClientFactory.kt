package com.nightread.app.ui.customlayout

import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nightread.app.R
import org.json.JSONObject

/**
 * Создание WebViewClient, перехват локальных шрифтов и утилиты JS-ключей для WebView-читалки.
 */
internal object ReaderWebViewClientFactory {

    fun escapeJsSingleQuoted(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "")

    fun buildStyleKey(
        fontFamily: String,
        fontSize: Float,
        fontWeight: Float,
        lineHeight: Float,
        textColorHex: String,
        bgColorHex: String,
        isHyphenationEnabled: Boolean,
        topPaddingDp: Int,
        bottomPaddingDp: Int,
        leftPaddingDp: Int,
        rightPaddingDp: Int,
        textAlignment: String,
        paragraphIndentDp: Int,
        letterSpacingEm: Float,
        wordSpacingEm: Float
    ): String =
        "$fontFamily-$fontSize-$fontWeight-$lineHeight-$textColorHex-$bgColorHex-$isHyphenationEnabled-$topPaddingDp-$bottomPaddingDp-$leftPaddingDp-$rightPaddingDp-$textAlignment-$paragraphIndentDp-$letterSpacingEm-$wordSpacingEm"

    fun createWebViewClient(
        getTargetOffset: () -> Int?,
        getLastValidOffset: () -> Int,
        getCurrentPage: () -> Int,
        getNoteHighlightsJson: () -> String,
        onHighlightsApplied: (String) -> Unit
    ): WebViewClient = object : WebViewClient() {

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            val url = request?.url ?: return super.shouldInterceptRequest(view, request)
            if (url.host.equals("nightread.fonts", ignoreCase = true) && view != null) {
                val fontResId = when (url.lastPathSegment?.lowercase()) {
                    "merriweather.ttf" -> R.font.merriweather
                    "literata.ttf" -> R.font.literata
                    "lora.ttf" -> R.font.lora
                    "eb_garamond.ttf" -> R.font.eb_garamond
                    "pt_serif.ttf" -> R.font.pt_serif
                    "spectral.ttf" -> R.font.spectral
                    "roboto.ttf" -> R.font.roboto
                    "roboto_condensed.ttf" -> R.font.roboto_condensed
                    "jetbrains_mono.ttf" -> R.font.jetbrains_mono
                    else -> 0
                }
                if (fontResId != 0) {
                    return runCatching {
                        WebResourceResponse(
                            "font/ttf",
                            "UTF-8",
                            200,
                            "OK",
                            mapOf(
                                "Access-Control-Allow-Origin" to "*",
                                "Cache-Control" to "public, max-age=31536000, immutable"
                            ),
                            view.context.resources.openRawResource(fontResId)
                        )
                    }.getOrNull()
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            val target = getTargetOffset()
            val lastValid = getLastValidOffset()
            val page = getCurrentPage()
            val offsetToScroll = when {
                target != null && target >= 0 -> target
                lastValid > 0 -> lastValid
                else -> null
            }
            Log.d(
                "WEBVIEW_ENGINE",
                "onPageFinished: offsetToScroll=$offsetToScroll, target=$target, lastValid=$lastValid, page=$page"
            )
            if (offsetToScroll != null) {
                view?.evaluateJavascript(
                    "if (window.scrollToOffset) { window.scrollToOffset($offsetToScroll); }",
                    null
                )
            } else {
                view?.evaluateJavascript(
                    "if (window.scrollToPage) { window.scrollToPage($page); }",
                    null
                )
            }

            val hlJson = getNoteHighlightsJson()
            if (hlJson.isNotBlank() && hlJson != "[]") {
                val quoted = JSONObject.quote(hlJson)
                view?.postDelayed({
                    onHighlightsApplied(hlJson)
                    view.evaluateJavascript(
                        "if (window.applyNoteHighlights) { window.applyNoteHighlights($quoted); }",
                        null
                    )
                }, 180L)
            }

            view?.postDelayed({
                if (view.isAttachedToWindow && view.alpha < 1f) {
                    view.alpha = 1f
                }
            }, 350L)
        }
    }
}
