package com.nightread.app.service

import android.util.Log
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.util.ArrayDeque

internal class Fb2SaxHtmlHandler : DefaultHandler() {
    companion object {
        private const val TAG = "Fb2Converter"
        private const val MAX_BINARY_SIZE_CHARS = 5_000_000 // Limit ~3.7MB binary (~5MB base64) to prevent OOM
    }

    private val html = StringBuilder(1024 * 1024)
    private val binaryMap = mutableMapOf<String, String>()
    private val currentText = StringBuilder()
    private var paragraphCounter = 0
    private var noteCounter = 0
    private var sectionDepth = 0

    private var insideBody = false
    private var insideBinary = false
    private var insidePoem = false
    private var insideEpigraph = false
    private var currentBinaryId = ""
    private val currentBinaryContent = StringBuilder()
    private val tagStack = ArrayDeque<String>()

    private fun escapeAndAppendText(text: String) {
        for (i in 0 until text.length) {
            when (val c = text[i]) {
                '<' -> html.append("&lt;")
                '>' -> html.append("&gt;")
                '&' -> html.append("&amp;")
                '"' -> html.append("&quot;")
                '\'' -> html.append("&apos;")
                '\u00A0' -> html.append("&nbsp;")
                else -> {
                    if (c.code < 32 && c != '\n' && c != '\r' && c != '\t') {
                        continue
                    }
                    html.append(c)
                }
            }
        }
    }

    private fun flushText() {
        if (currentText.isEmpty()) return
        val text = currentText.toString()
        currentText.setLength(0)
        escapeAndAppendText(text)
    }

    private fun processAndStoreBinary() {
        if (currentBinaryId.isEmpty()) return
        val content = currentBinaryContent.toString().trim()
        currentBinaryContent.setLength(0)

        if (content.length > MAX_BINARY_SIZE_CHARS) {
            Log.w(TAG, "Binary image '$currentBinaryId' too large (${content.length} chars), skipping")
            return
        }

        val cleanBase64 = content.replace("\n", "").replace("\r", "").replace(" ", "")
        if (cleanBase64.isNotEmpty()) {
            binaryMap[currentBinaryId] = cleanBase64
        }
    }

    fun getHtml(): String {
        flushText()
        var rawHtml = html.toString()
        // Replace image placeholders with actual base64 data
        for ((id, base64) in binaryMap) {
            rawHtml = rawHtml.replace("IMAGE_ID:$id", "data:image/jpeg;base64,$base64")
        }
        return rawHtml
    }

    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
        val element = qName?.lowercase() ?: ""

        if (element == "body") {
            insideBody = true
            return
        }
        if (element == "binary") {
            insideBinary = true
            currentBinaryId = attributes?.getValue("id") ?: ""
            currentBinaryContent.setLength(0)
            return
        }

        if (!insideBody) return

        flushText()

        when (element) {
            "section" -> {
                sectionDepth++
                html.append("<section class='fb2-section chapter-section'>")
                tagStack.push("section")
            }
            "p" -> {
                html.append("<p id=\"p_$paragraphCounter\">")
                paragraphCounter++
                tagStack.push("p")
            }
            "title" -> {
                val hTag = when {
                    insidePoem -> "div class='poem-title'"
                    insideEpigraph -> "div class='epigraph-title'"
                    sectionDepth > 1 -> "h2 id=\"p_$paragraphCounter\""
                    else -> "h1 id=\"p_$paragraphCounter\""
                }
                if (hTag.startsWith("h") || hTag.contains("id=")) paragraphCounter++
                html.append("<$hTag>")
                tagStack.push("title")
            }
            "subtitle" -> {
                html.append("<h3 id=\"p_$paragraphCounter\">")
                paragraphCounter++
                tagStack.push("subtitle")
            }
            "poem" -> {
                insidePoem = true
                html.append("<div class='poem'>")
                tagStack.push("poem")
            }
            "stanza" -> {
                html.append("<div class='stanza'>")
                tagStack.push("stanza")
            }
            "v" -> {
                html.append("<div class='verse'>")
                tagStack.push("v")
            }
            "epigraph" -> {
                insideEpigraph = true
                html.append("<div class='epigraph'>")
                tagStack.push("epigraph")
            }
            "cite" -> {
                html.append("<blockquote class='cite'>")
                tagStack.push("cite")
            }
            "annotation" -> {
                html.append("<div class='annotation'>")
                tagStack.push("annotation")
            }
            "strong", "b" -> {
                html.append("<strong>")
                tagStack.push("strong")
            }
            "emphasis", "i" -> {
                html.append("<em>")
                tagStack.push("em")
            }
            "style" -> {
                html.append("<span class='style'>")
                tagStack.push("style")
            }
            "sub" -> {
                html.append("<sub>")
                tagStack.push("sub")
            }
            "sup" -> {
                html.append("<sup>")
                tagStack.push("sup")
            }
            "code" -> {
                html.append("<code>")
                tagStack.push("code")
            }
            "strikethrough" -> {
                html.append("<del>")
                tagStack.push("del")
            }
            "empty-line" -> {
                html.append("<br/>")
            }
            "a" -> {
                var href = attributes?.getValue("l:href") ?: attributes?.getValue("href") ?: ""
                val type = attributes?.getValue("type") ?: ""
                if (href.startsWith("#")) href = href.substring(1)
                if (type == "note" || href.isNotEmpty()) {
                    html.append("<a href=\"#$href\" class=\"footnote-ref\">")
                    tagStack.push("a")
                }
            }
            "note" -> {
                noteCounter++
                html.append("<div class='footnote' id='note_$noteCounter'>")
                tagStack.push("note")
            }
            "image", "img" -> {
                var href = attributes?.getValue("l:href") ?: attributes?.getValue("href") ?: ""
                if (href.startsWith("#")) {
                    href = href.substring(1)
                }
                if (href.isNotEmpty()) {
                    html.append("<img src=\"IMAGE_ID:$href\" alt=\"image\" />")
                }
            }
            "table" -> {
                html.append("<table class='fb2-table'>")
                tagStack.push("table")
            }
            "tr" -> {
                html.append("<tr>")
                tagStack.push("tr")
            }
            "td" -> {
                html.append("<td>")
                tagStack.push("td")
            }
            "th" -> {
                html.append("<th>")
                tagStack.push("th")
            }
        }
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
        val element = qName?.lowercase() ?: ""

        if (element == "body") {
            flushText()
            insideBody = false
            return
        }
        if (element == "binary") {
            insideBinary = false
            processAndStoreBinary()
            return
        }

        if (!insideBody) return

        flushText()

        when (element) {
            "section" -> {
                if (sectionDepth > 0) sectionDepth--
                html.append("</section>")
                popTag("section")
            }
            "p" -> {
                html.append("</p>")
                popTag("p")
            }
            "title" -> {
                val hTag = when {
                    insidePoem -> "div"
                    insideEpigraph -> "div"
                    sectionDepth > 1 -> "h2"
                    else -> "h1"
                }
                html.append("</$hTag>")
                popTag("title")
            }
            "subtitle" -> {
                html.append("</h3>")
                popTag("subtitle")
            }
            "poem" -> {
                insidePoem = false
                html.append("</div>")
                popTag("poem")
            }
            "stanza" -> {
                html.append("</div>")
                popTag("stanza")
            }
            "v" -> {
                html.append("</div>")
                popTag("v")
            }
            "epigraph" -> {
                insideEpigraph = false
                html.append("</div>")
                popTag("epigraph")
            }
            "cite" -> {
                html.append("</blockquote>")
                popTag("cite")
            }
            "annotation" -> {
                html.append("</div>")
                popTag("annotation")
            }
            "strong", "b" -> {
                html.append("</strong>")
                popTag("strong")
            }
            "emphasis", "i" -> {
                html.append("</em>")
                popTag("em")
            }
            "style" -> {
                html.append("</span>")
                popTag("style")
            }
            "sub" -> {
                html.append("</sub>")
                popTag("sub")
            }
            "sup" -> {
                html.append("</sup>")
                popTag("sup")
            }
            "code" -> {
                html.append("</code>")
                popTag("code")
            }
            "strikethrough" -> {
                html.append("</del>")
                popTag("del")
            }
            "a" -> {
                html.append("</a>")
                popTag("a")
            }
            "note" -> {
                html.append("</div>")
                popTag("note")
            }
            "table" -> {
                html.append("</table>")
                popTag("table")
            }
            "tr" -> {
                html.append("</tr>")
                popTag("tr")
            }
            "td" -> {
                html.append("</td>")
                popTag("td")
            }
            "th" -> {
                html.append("</th>")
                popTag("th")
            }
        }
    }

    private fun popTag(expectedTag: String) {
        if (tagStack.isNotEmpty()) {
            tagStack.pop()
        }
    }

    override fun characters(ch: CharArray?, start: Int, length: Int) {
        if (ch == null || length <= 0) return
        if (insideBinary) {
            currentBinaryContent.append(ch, start, length)
        } else if (insideBody) {
            currentText.append(ch, start, length)
        }
    }
}
