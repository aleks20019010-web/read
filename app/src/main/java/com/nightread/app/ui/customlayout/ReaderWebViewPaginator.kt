package com.nightread.app.ui.customlayout

import android.content.Context
import android.util.Log
import com.nightread.app.data.ReaderFontCatalog
import java.util.Locale

object ReaderWebViewPaginator {
    private const val TAG = "ReaderWebViewPaginator"
    private const val ASSET_PAGINATOR_CSS = "reader/paginator.css"
    private const val ASSET_PAGINATOR_JS = "reader/paginator.js"

    @Volatile
    private var cachedPaginatorCss: String? = null

    @Volatile
    private var cachedPaginatorJs: String? = null

    /**
     * Preloads static paginator CSS and JS from app assets into memory.
     */
    fun preloadAssets(context: Context) {
        val appContext = context.applicationContext ?: context
        if (cachedPaginatorCss == null) {
            cachedPaginatorCss = readAsset(appContext, ASSET_PAGINATOR_CSS)
        }
        if (cachedPaginatorJs == null) {
            cachedPaginatorJs = readAsset(appContext, ASSET_PAGINATOR_JS)
        }
    }

    private fun readAsset(context: Context?, assetPath: String): String {
        if (context != null) {
            val appContext = context.applicationContext ?: context
            return appContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val classLoader = ReaderWebViewPaginator::class.java.classLoader
        val stream = classLoader?.getResourceAsStream("assets/$assetPath")
            ?: throw IllegalStateException(
                "ReaderWebViewPaginator asset '$assetPath' is not loaded; pass Context or call preloadAssets(context)."
            )
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun getPaginatorCss(context: Context?): String =
        cachedPaginatorCss ?: readAsset(context, ASSET_PAGINATOR_CSS).also { cachedPaginatorCss = it }

    private fun getPaginatorJs(context: Context?): String =
        cachedPaginatorJs ?: readAsset(context, ASSET_PAGINATOR_JS).also { cachedPaginatorJs = it }

    private fun escapeJsString(value: String): String =
        value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("<", "\\u003C")
            .replace(">", "\\u003E")

    fun sanitizeAndWrapHtml(
        rawText: String,
        fontFamily: String,
        fontSize: Float,
        fontWeight: Float,
        lineHeight: Float,
        textColorHex: String,
        bgColorHex: String,
        viewportWidth: Int,
        viewportHeight: Int,
        pageAnimation: String = "slide",
        topPaddingDp: Int = 0,
        bottomPaddingDp: Int = 20,
        leftPaddingDp: Int = 8,
        rightPaddingDp: Int = 8,
        isHyphenationEnabled: Boolean = true,
        initialTargetOffset: Int = 0,
        ttsHighlightColor: String = "gold",
        textAlignment: String = "justify",
        paragraphIndentDp: Int = 12,
        letterSpacingEm: Float = 0.0f,
        wordSpacingEm: Float = 0.0f,
        bookId: String? = null,
        context: Context? = null
    ): String {
        Log.d(
            TAG,
            "Sanitizing and wrapping HTML: length=${rawText.length}, font=$fontFamily, size=$fontSize, " +
                "w=$viewportWidth, h=$viewportHeight, anim=$pageAnimation, hyphens=$isHyphenationEnabled, " +
                "align=$textAlignment, indent=$paragraphIndentDp, ls=$letterSpacingEm, ws=$wordSpacingEm, " +
                "targetOffset=$initialTargetOffset, paddingDp=t:$topPaddingDp, b:$bottomPaddingDp, l:$leftPaddingDp, r:$rightPaddingDp"
        )

        val safeTopPadding = topPaddingDp.coerceAtLeast(0)
        val safeBottomPadding = bottomPaddingDp.coerceAtLeast(0)
        val safeLeftPadding = leftPaddingDp.coerceAtLeast(0)
        val safeRightPadding = rightPaddingDp.coerceAtLeast(0)
        val safeTextAlign = when (textAlignment) {
            "left", "center", "right" -> textAlignment
            else -> "justify"
        }
        val safeIndentPx = if (safeTextAlign == "center") 0 else paragraphIndentDp.coerceIn(0, 48)
        val safeLetterSpacing = letterSpacingEm.coerceIn(-0.05f, 0.25f)
        val safeWordSpacing = wordSpacingEm.coerceIn(-0.10f, 0.60f)
        val safeHyphens = if (isHyphenationEnabled) "auto" else "none"

        val cacheKey = bookId?.takeIf { it.isNotBlank() && it != "default" }
        val processedHtml = if (cacheKey != null) {
            com.nightread.app.data.ReaderDocumentCache.getBodyHtml(cacheKey, rawText)
                ?: processBookMarkupToHtml(rawText).also { built ->
                    com.nightread.app.data.ReaderDocumentCache.putBodyHtml(cacheKey, rawText, built)
                }
        } else {
            processBookMarkupToHtml(rawText)
        }
        val resolvedFontStack = resolveCssFontStack(fontFamily)
        val weightCss = computeFontWeightCss(fontFamily, fontWeight)
        val boldWeightCss = computeBoldWeightCss(fontFamily, fontWeight, important = false)
        val headingWeightCss = computeBoldWeightCss(fontFamily, fontWeight, important = true)
        val isDarkBg = isHexColorDark(bgColorHex)
        val (ttsHighlightBg, ttsHighlightOutline) = resolveTtsHighlightColors(ttsHighlightColor, isDarkBg)
        val footnoteColor = if (isDarkBg) "#E5C07B" else "#B47218"
        val footnoteBg = if (isDarkBg) "rgba(229,192,123,0.12)" else "rgba(180,114,24,0.10)"
        val letterSpacingCss = String.format(Locale.US, "%.3f", safeLetterSpacing) + "em"
        val wordSpacingCss = String.format(Locale.US, "%.3f", safeWordSpacing) + "em"
        val fontFacesCss = ReaderFontCatalog.fontFacesCss(displaySwap = true)
        val paginatorCss = getPaginatorCss(context)
        val paginatorJs = getPaginatorJs(context)
        val fontResolverJs = ReaderFontCatalog.paginatorResolveFontJs(indent = "    ")
        val safePageAnimationJs = escapeJsString(pageAnimation)

        return buildString(processedHtml.length + paginatorCss.length + paginatorJs.length + 2048) {
            append("<!DOCTYPE html>\n")
            append("<html lang=\"ru\">\n")
            append("<head>\n")
            append("    <meta charset=\"UTF-8\">\n")
            append("    <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\">\n")
            append("    <style>\n")
            append(fontFacesCss).append('\n')
            append(":root {\n")
            append("    --nr-bg: ").append(bgColorHex).append(";\n")
            append("    --nr-text: ").append(textColorHex).append(";\n")
            append("    --nr-font-family: ").append(resolvedFontStack).append(";\n")
            append("    --nr-font-size: ").append(fontSize).append("px;\n")
            append("    --nr-line-height: ").append(lineHeight).append(";\n")
            append("    --nr-tts-bg: ").append(ttsHighlightBg).append(";\n")
            append("    --nr-tts-outline: ").append(ttsHighlightOutline).append(";\n")
            append("    --nr-pad-top: ").append(safeTopPadding).append("px;\n")
            append("    --nr-pad-bottom: ").append(safeBottomPadding).append("px;\n")
            append("    --nr-pad-left: ").append(safeLeftPadding).append("px;\n")
            append("    --nr-pad-right: ").append(safeRightPadding).append("px;\n")
            append("    --nr-pad-left-quote: ").append(safeLeftPadding + 8).append("px;\n")
            append("    --nr-pad-x-total: ").append(safeLeftPadding + safeRightPadding).append("px;\n")
            append("    --nr-pad-y-img-total: ").append(safeTopPadding + safeBottomPadding + 28).append("px;\n")
            append("    --nr-text-indent: ").append(safeIndentPx).append("px;\n")
            append("    --nr-text-align: ").append(safeTextAlign).append(";\n")
            append("    --nr-letter-spacing: ").append(letterSpacingCss).append(";\n")
            append("    --nr-word-spacing: ").append(wordSpacingCss).append(";\n")
            append("    --nr-hyphens: ").append(safeHyphens).append(";\n")
            append("    --nr-footnote-color: ").append(footnoteColor).append(";\n")
            append("    --nr-footnote-bg: ").append(footnoteBg).append(";\n")
            append("}\n")
            append(paginatorCss).append('\n')
            append("body { ").append(weightCss).append(" }\n")
            append("b, strong { ").append(boldWeightCss).append(" }\n")
            append("h1, h2, h3, h4, h5, h6, .chapter-title, .prologue-title, .annotation-title { ").append(headingWeightCss).append(" }\n")
            append("    </style>\n")
            append("</head>\n")
            append("<body>\n")
            append("    <div id=\"page-viewport\">\n")
            append("        <div id=\"content-container\">\n")
            append(processedHtml).append('\n')
            append("        </div>\n")
            append("    </div>\n")
            append("    <div id=\"page-turn-fx\"></div>\n")
            append("    <script>\n")
            append("window.__NR_CONFIG__ = { initialTargetOffset: ").append(initialTargetOffset)
            append(", pageAnimation: \"").append(safePageAnimationJs).append("\" };\n")
            append("window.__NR_RESOLVE_FONT_STACK__ = function(fontFamily) {\n")
            append(fontResolverJs).append('\n')
            append("};\n")
            append("    </script>\n")
            append("    <script>\n")
            append(paginatorJs).append('\n')
            append("    </script>\n")
            append("</body>\n")
            append("</html>\n")
        }
    }

    private fun isHexColorDark(hex: String): Boolean {
        val clean = hex.trim().removePrefix("#")
        val normalized = when (clean.length) {
            3 -> "${clean[0]}${clean[0]}${clean[1]}${clean[1]}${clean[2]}${clean[2]}"
            6 -> clean
            else -> return true
        }
        return try {
            val r = normalized.substring(0, 2).toInt(16)
            val g = normalized.substring(2, 4).toInt(16)
            val b = normalized.substring(4, 6).toInt(16)
            (0.299 * r + 0.587 * g + 0.114 * b) < 128.0
        } catch (_: Exception) {
            true
        }
    }

    private fun resolveCssFontStack(fontFamily: String): String =
        ReaderFontCatalog.resolvePaginatorCssFontStack(fontFamily)

    private fun computeFontWeightCss(fontFamily: String, rawWeight: Float): String {
        val w = rawWeight.toInt().coerceIn(100, 900)
        val isVarSans = ReaderFontCatalog.isVariableSans(fontFamily)
        if (isVarSans) {
            return "font-weight: $w; font-variation-settings: \"wght\" $w; -webkit-text-stroke: 0px transparent;"
        }
        return when {
            w <= 400 ->
                "font-weight: $w; font-variation-settings: \"wght\" $w; -webkit-text-stroke: 0px transparent; paint-order: stroke fill;"
            w < 700 -> {
                val strokeEm = String.format(java.util.Locale.US, "%.4f", ((w - 400f) / 300f) * 0.052f)
                "font-weight: 400; font-variation-settings: \"wght\" $w; -webkit-text-stroke: ${strokeEm}em currentColor; paint-order: stroke fill;"
            }
            else -> {
                val strokeDecl = if (w > 700) {
                    val extraEm = String.format(java.util.Locale.US, "%.4f", ((w - 700f) / 200f) * 0.032f)
                    "${extraEm}em currentColor"
                } else {
                    "0px transparent"
                }
                "font-weight: 700; font-variation-settings: \"wght\" $w; -webkit-text-stroke: $strokeDecl; paint-order: stroke fill;"
            }
        }
    }

    private fun computeBoldWeightCss(fontFamily: String, rawWeight: Float, important: Boolean): String {
        val imp = if (important) " !important" else ""
        val w = rawWeight.toInt().coerceIn(100, 900)
        val isVarSans = when (fontFamily.trim().lowercase()) {
            "roboto", "roboto condensed", "sans-serif-condensed", "sansserif", "sans-serif", "default", "monospace", "jetbrains mono", "jetbrains_mono" -> true
            else -> false
        }
        if (isVarSans) {
            val boldW = if (w >= 700) (w + 100).coerceAtMost(900) else 700
            return "font-weight: $boldW$imp; font-variation-settings: \"wght\" $boldW$imp; -webkit-text-stroke: 0px transparent$imp;"
        }
        if (w <= 700) {
            return "font-weight: 700$imp; font-variation-settings: \"wght\" 700$imp; -webkit-text-stroke: 0px transparent$imp; paint-order: stroke fill$imp;"
        }
        val boldWSerif = (w + 100).coerceAtMost(900)
        val boldStrokeEm = String.format(
            java.util.Locale.US,
            "%.4f",
            ((((w - 700f) / 200f) * 0.032f) + 0.016f).coerceAtMost(0.052f)
        )
        return "font-weight: 700$imp; font-variation-settings: \"wght\" $boldWSerif$imp; -webkit-text-stroke: ${boldStrokeEm}em currentColor$imp; paint-order: stroke fill$imp;"
    }

    private val CHAPTER_OPEN_REGEX = Regex("\\[CHAPTER]|<CHAPTER>", RegexOption.IGNORE_CASE)
    private val CHAPTER_CLOSE_REGEX = Regex("\\[/CHAPTER]|</CHAPTER>", RegexOption.IGNORE_CASE)
    private val ANY_MARKUP_TAG_REGEX = Regex(
        "\\[/?(?:CHAPTER|ANNOTATION|PROLOGUE|CITE|SUP|NOTE)]|</?CHAPTER>",
        RegexOption.IGNORE_CASE
    )
    private val HTML_TAG_STRIP_REGEX = Regex("<[^>]*>")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val ANNOTATION_OPEN_REGEX = Regex("\\[ANNOTATION]", RegexOption.IGNORE_CASE)
    private val ANNOTATION_CLOSE_REGEX = Regex("\\[/ANNOTATION]", RegexOption.IGNORE_CASE)
    private val PROLOGUE_OPEN_REGEX = Regex("\\[PROLOGUE]", RegexOption.IGNORE_CASE)
    private val PROLOGUE_CLOSE_REGEX = Regex("\\[/PROLOGUE]", RegexOption.IGNORE_CASE)
    private val CITE_OPEN_REGEX = Regex("\\[CITE]", RegexOption.IGNORE_CASE)
    private val CITE_CLOSE_REGEX = Regex("\\[/CITE]", RegexOption.IGNORE_CASE)
    private val SUP_OPEN_REGEX = Regex("\\[SUP]", RegexOption.IGNORE_CASE)
    private val SUP_CLOSE_REGEX = Regex("\\[/SUP]", RegexOption.IGNORE_CASE)
    private val STARTS_WITH_BLOCK_TAG_REGEX = Regex(
        "^<(?:p|div|blockquote|h[1-6]|ul|ol|table|hr|img|figure)\\b",
        RegexOption.IGNORE_CASE
    )
    private val CHAPTER_EXACT_REGEX = Regex(
        "^(?:глава|chapter|часть|part|эпилог|epilogue|пролог|prologue|аннотация|annotation)[:.]?$",
        RegexOption.IGNORE_CASE
    )
    private val CHAPTER_NUMBERED_REGEX = Regex(
        "^(?:глава|chapter|часть|part|книга|book|раздел)\\s*(?:[0-9]+|[ivxldcm]+)\\b.*",
        RegexOption.IGNORE_CASE
    )
    private val CHAPTER_WORD_NUM_REGEX = Regex(
        "^(?:глава|chapter|часть|part|книга|book|раздел)\\s+(?:первая|вторая|третья|четвертая|пятая|шестая|седьмая|восьмая|девятая|десятая|первый|второй|третий|четвертый|пятый|1-я|2-я|3-я|one|two|three|four|five|first|second|third)\\b.*",
        RegexOption.IGNORE_CASE
    )
    private val CHAPTER_PUNCT_REGEX = Regex(
        """^(?:глава|chapter|часть|part|книга|book|раздел)\s*[:.\-—].*""",
        RegexOption.IGNORE_CASE
    )

    private fun processBookMarkupToHtml(raw: String): String {
        val sb = StringBuilder((raw.length * 5 / 4).coerceAtLeast(1024))
        val rawLen = raw.length
        var pos = 0

        var inAnnotation = false
        var inPrologue = false
        var inChapter = false
        var chapterStartOffset = 0
        val chapterBuffer = StringBuilder()

        fun flushChapterBuffer() {
            var cleanTitle = chapterBuffer.toString().replace(ANY_MARKUP_TAG_REGEX, "")
            if (cleanTitle.contains('<')) {
                cleanTitle = cleanTitle.replace(HTML_TAG_STRIP_REGEX, "")
            }
            cleanTitle = cleanTitle.replace(MULTI_SPACE_REGEX, " ").trim()
            chapterBuffer.clear()
            if (cleanTitle.isNotEmpty()) {
                sb.append("<h1 class=\"chapter-title\" data-offset=\"$chapterStartOffset\">${escapeHtmlPreservingTags(cleanTitle)}</h1>\n")
            }
        }

        while (pos <= rawLen) {
            val lineStartOffset = pos
            val nextNl = raw.indexOf('\n', pos)
            val lineEnd = if (nextNl == -1) rawLen else nextNl
            pos = if (nextNl == -1) rawLen + 1 else nextNl + 1

            var firstNonWs = lineStartOffset
            while (firstNonWs < lineEnd && raw[firstNonWs].isWhitespace()) {
                firstNonWs++
            }
            if (firstNonWs >= lineEnd) {
                continue
            }
            var lastNonWs = lineEnd - 1
            while (lastNonWs > firstNonWs && raw[lastNonWs].isWhitespace()) {
                lastNonWs--
            }

            var processedLine = raw.substring(firstNonWs, lastNonWs + 1)

            if (processedLine.contains('\u000C')) {
                processedLine = processedLine.replace("\u000C", "").trim()
                if (processedLine.isEmpty()) continue
            }

            val mayHaveAngleOrBracket = processedLine.contains('[') || processedLine.contains('<')
            val hasChapterOpen = mayHaveAngleOrBracket && CHAPTER_OPEN_REGEX.containsMatchIn(processedLine)
            val hasChapterClose = mayHaveAngleOrBracket && CHAPTER_CLOSE_REGEX.containsMatchIn(processedLine)

            if (inChapter) {
                val stripped = processedLine
                    .replace(CHAPTER_OPEN_REGEX, "")
                    .replace(CHAPTER_CLOSE_REGEX, "")
                    .trim()
                if (stripped.isNotEmpty()) {
                    if (chapterBuffer.isNotEmpty()) chapterBuffer.append(' ')
                    chapterBuffer.append(stripped)
                }
                if (hasChapterClose) {
                    inChapter = false
                    flushChapterBuffer()
                }
                continue
            }

            if (hasChapterOpen) {
                val stripped = processedLine
                    .replace(CHAPTER_OPEN_REGEX, "")
                    .replace(CHAPTER_CLOSE_REGEX, "")
                    .trim()
                chapterStartOffset = lineStartOffset
                if (hasChapterClose) {
                    chapterBuffer.clear()
                    if (stripped.isNotEmpty()) {
                        chapterBuffer.append(stripped)
                        flushChapterBuffer()
                    }
                } else {
                    inChapter = true
                    chapterBuffer.clear()
                    if (stripped.isNotEmpty()) {
                        chapterBuffer.append(stripped)
                    }
                }
                continue
            }

            if (hasChapterClose) {
                processedLine = processedLine.replace(CHAPTER_CLOSE_REGEX, "").trim()
                if (processedLine.isEmpty()) continue
            }

            if (mayHaveAngleOrBracket && processedLine.contains("[ANNOTATION]", ignoreCase = true)) {
                inAnnotation = true
                processedLine = processedLine.replace(ANNOTATION_OPEN_REGEX, "")
                sb.append("<h1 class=\"annotation-title\" data-offset=\"$lineStartOffset\">Аннотация</h1>\n")
                if (processedLine.contains("[/ANNOTATION]", ignoreCase = true)) {
                    processedLine = processedLine.replace(ANNOTATION_CLOSE_REGEX, "")
                    inAnnotation = false
                }
                val cleanAnn = processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim()
                if (cleanAnn.isNotEmpty()) {
                    sb.append("<p data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanAnn)}</p>\n")
                }
                continue
            } else if (mayHaveAngleOrBracket && processedLine.contains("[/ANNOTATION]", ignoreCase = true)) {
                inAnnotation = false
                val cleanAnn = processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim()
                if (cleanAnn.isNotEmpty()) {
                    sb.append("<p data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanAnn)}</p>\n")
                }
                continue
            } else if (inAnnotation) {
                val cleanAnn = if (mayHaveAngleOrBracket) processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim() else processedLine
                if (cleanAnn.isNotEmpty()) {
                    sb.append("<p data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanAnn)}</p>\n")
                }
                continue
            }

            if (mayHaveAngleOrBracket && processedLine.contains("[PROLOGUE]", ignoreCase = true)) {
                inPrologue = true
                processedLine = processedLine.replace(PROLOGUE_OPEN_REGEX, "")
                sb.append("<h1 class=\"prologue-title\" data-offset=\"$lineStartOffset\">Пролог</h1>\n")
                if (processedLine.contains("[/PROLOGUE]", ignoreCase = true)) {
                    processedLine = processedLine.replace(PROLOGUE_CLOSE_REGEX, "")
                    inPrologue = false
                }
                val cleanProl = processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim()
                if (cleanProl.isNotEmpty()) {
                    sb.append("<p data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanProl)}</p>\n")
                }
                continue
            } else if (mayHaveAngleOrBracket && processedLine.contains("[/PROLOGUE]", ignoreCase = true)) {
                inPrologue = false
                val cleanProl = processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim()
                if (cleanProl.isNotEmpty()) {
                    sb.append("<p data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanProl)}</p>\n")
                }
                continue
            } else if (inPrologue) {
                val cleanProl = if (mayHaveAngleOrBracket) processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim() else processedLine
                if (cleanProl.isNotEmpty()) {
                    sb.append("<p data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanProl)}</p>\n")
                }
                continue
            }

            val isHtmlHeading = processedLine.startsWith('<') && (
                processedLine.startsWith("<title", ignoreCase = true) ||
                    processedLine.startsWith("<h1", ignoreCase = true) ||
                    processedLine.startsWith("<h2", ignoreCase = true)
                )

            if (isHtmlHeading) {
                val cleanChapterContent = processedLine
                    .replace(ANY_MARKUP_TAG_REGEX, "")
                    .replace(HTML_TAG_STRIP_REGEX, "")
                    .trim()
                if (cleanChapterContent.isNotEmpty()) {
                    sb.append("<h1 class=\"chapter-title\" data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanChapterContent)}</h1>\n")
                }
                continue
            }

            if (processedLine.length <= 20) {
                val lower = processedLine.lowercase()
                if (lower == "аннотация" || lower == "аннотация:" || lower == "annotation") {
                    sb.append("<h1 class=\"annotation-title\" data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(processedLine)}</h1>\n")
                    inAnnotation = true
                    continue
                }

                if (lower == "пролог" || lower == "пролог." || lower == "prologue") {
                    sb.append("<h1 class=\"prologue-title\" data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(processedLine)}</h1>\n")
                    inPrologue = true
                    continue
                }
            }

            if (isChapterHeaderLine(processedLine)) {
                var cleanTitle = if (mayHaveAngleOrBracket) processedLine.replace(ANY_MARKUP_TAG_REGEX, "") else processedLine
                if (cleanTitle.contains('<')) {
                    cleanTitle = cleanTitle.replace(HTML_TAG_STRIP_REGEX, "")
                }
                cleanTitle = cleanTitle.trim()
                if (cleanTitle.isNotEmpty()) {
                    sb.append("<h1 class=\"chapter-title\" data-offset=\"$lineStartOffset\">${escapeHtmlPreservingTags(cleanTitle)}</h1>\n")
                }
                continue
            }

            if (mayHaveAngleOrBracket && processedLine.contains("[CITE]", ignoreCase = true)) {
                processedLine = processedLine
                    .replace(CITE_OPEN_REGEX, "<blockquote data-offset=\"$lineStartOffset\">")
                    .replace(CITE_CLOSE_REGEX, "</blockquote>")
                    .replace(ANY_MARKUP_TAG_REGEX, "")
            } else if (mayHaveAngleOrBracket && processedLine.contains("[SUP]", ignoreCase = true)) {
                processedLine = processedLine
                    .replace(SUP_OPEN_REGEX, "<sup>")
                    .replace(SUP_CLOSE_REGEX, "</sup>")
                    .replace(ANY_MARKUP_TAG_REGEX, "")
            } else {
                if (mayHaveAngleOrBracket) {
                    processedLine = processedLine.replace(ANY_MARKUP_TAG_REGEX, "").trim()
                    if (processedLine.isEmpty()) continue
                }
                val startsWithBlockTag = processedLine.startsWith('<') && STARTS_WITH_BLOCK_TAG_REGEX.containsMatchIn(processedLine)
                if (!startsWithBlockTag) {
                    val escaped = escapeHtmlPreservingTags(processedLine)
                    processedLine = "<p data-offset=\"$lineStartOffset\">$escaped</p>"
                } else {
                    if (!processedLine.contains("data-offset=")) {
                        val firstSpace = processedLine.indexOf(' ')
                        if (firstSpace != -1) {
                            processedLine = processedLine.substring(0, firstSpace) + " data-offset=\"$lineStartOffset\"" + processedLine.substring(firstSpace)
                        } else {
                            val closeBracket = processedLine.indexOf('>')
                            if (closeBracket != -1) {
                                processedLine = processedLine.substring(0, closeBracket) + " data-offset=\"$lineStartOffset\"" + processedLine.substring(closeBracket)
                            }
                        }
                    }
                }
            }

            sb.append(processedLine).append("\n")
        }

        if (inChapter) {
            flushChapterBuffer()
        }

        return sb.toString()
    }

    private fun escapeHtmlPreservingTags(text: String): String {
        return text
    }

    private fun isChapterHeaderLine(line: String): Boolean {
        if (line.length > 160 && !line.contains('<')) return false
        var trimmed = if (line.contains('<')) line.replace(HTML_TAG_STRIP_REGEX, "") else line
        if (trimmed.contains('[')) {
            trimmed = trimmed.replace("[CHAPTER]", "").replace("[/CHAPTER]", "")
        }
        trimmed = trimmed.trim()
        if (trimmed.isEmpty() || trimmed.length > 80) return false

        if (CHAPTER_EXACT_REGEX.matches(trimmed)) {
            return true
        }

        if (CHAPTER_NUMBERED_REGEX.matches(trimmed)) {
            return true
        }

        if (CHAPTER_WORD_NUM_REGEX.matches(trimmed)) {
            return true
        }

        if (CHAPTER_PUNCT_REGEX.matches(trimmed)) {
            return true
        }

        return false
    }

    fun resolveTtsHighlightColors(colorKey: String, isDarkBg: Boolean): Pair<String, String> {
        return when (colorKey) {
            "blue" -> if (isDarkBg) {
                "rgba(100, 181, 246, 0.28)" to "rgba(100, 181, 246, 0.24)"
            } else {
                "rgba(100, 181, 246, 0.36)" to "rgba(41, 121, 204, 0.24)"
            }
            "green" -> if (isDarkBg) {
                "rgba(129, 199, 132, 0.28)" to "rgba(129, 199, 132, 0.24)"
            } else {
                "rgba(129, 199, 132, 0.36)" to "rgba(56, 142, 60, 0.24)"
            }
            "purple" -> if (isDarkBg) {
                "rgba(179, 136, 255, 0.28)" to "rgba(179, 136, 255, 0.24)"
            } else {
                "rgba(179, 136, 255, 0.34)" to "rgba(124, 77, 255, 0.24)"
            }
            else -> if (isDarkBg) {
                "rgba(229, 192, 123, 0.28)" to "rgba(229, 192, 123, 0.22)"
            } else {
                "rgba(229, 192, 123, 0.42)" to "rgba(184, 134, 45, 0.26)"
            }
        }
    }
}