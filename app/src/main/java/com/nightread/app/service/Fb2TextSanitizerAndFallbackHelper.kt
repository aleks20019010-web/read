package com.nightread.app.service

import android.util.Log
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset

/**
 * Санитизация XML, декодирование сущностей, автоопределение кодировки и fallback-извлечение текста/сносок FB2.
 */
internal object Fb2TextSanitizerAndFallbackHelper {
    private const val TAG = "Fb2Parser"

    internal val TITLE_REGEX = Regex(
        "<book-title\\b[^>]*>\\s*(.*?)\\s*</book-title>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    internal val WHITESPACE_RUN_REGEX = Regex("\\s+")
    internal val HORIZONTAL_WS_REGEX = Regex("[ \\t\\r]+")
    internal val SPACES_AROUND_NL_REGEX = Regex(" *\\n *")
    internal val MULTI_NL_REGEX = Regex("\\n{3,}")
    internal val ANY_TAG_REGEX = Regex("<[^>]+>")

    private val ENCODING_REGEX = Regex(
        "encoding\\s*=\\s*[\"']([^\"']+)[\"']",
        RegexOption.IGNORE_CASE
    )
    private val CONTROL_CHARS_REGEX = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]")
    private val NOTES_BODY_REGEX = Regex(
        "<body\\b[^>]*name\\s*=\\s*[\"'](?:notes|comments)[\"'][^>]*>(.*?)</body>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val NOTE_SECTION_REGEX = Regex(
        "<section\\b[^>]*\\bid\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</section>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val NOTE_BLOCK_CLOSE_REGEX = Regex("</(?:p|title|subtitle|v)>", RegexOption.IGNORE_CASE)
    private val TITLE_BLOCK_REGEX = Regex(
        "<title\\b[^>]*>(.*?)</title>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val BODY_BLOCK_CLOSE_REGEX = Regex(
        "</(?:p|v|subtitle|section|poem|stanza|epigraph|cite)>",
        RegexOption.IGNORE_CASE
    )
    private val EMPTY_LINE_REGEX = Regex("<empty-line\\s*/?>", RegexOption.IGNORE_CASE)
    private val EMPHASIS_OPEN_REGEX = Regex("<emphasis\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val EMPHASIS_CLOSE_REGEX = Regex("</emphasis>", RegexOption.IGNORE_CASE)
    private val STRONG_OPEN_REGEX = Regex("<strong\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val STRONG_CLOSE_REGEX = Regex("</strong>", RegexOption.IGNORE_CASE)
    private val STRIKE_OPEN_REGEX = Regex("<strikethrough\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val STRIKE_CLOSE_REGEX = Regex("</strikethrough>", RegexOption.IGNORE_CASE)
    private val ALLOWED_STYLE_OPEN_REGEX = Regex("<(u|b|i|s|sup|sub|code)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val STRIP_NON_STYLE_TAG_REGEX = Regex("<(?!/?(?:b|i|u|s|sup|sub|code)\\b)[^>]+>", RegexOption.IGNORE_CASE)
    private val DEC_ENTITY_REGEX = Regex("&#(\\d+);")
    private val HEX_ENTITY_REGEX = Regex("&#x([0-9A-Fa-f]+);")
    private val NAMED_ENTITIES = mapOf(
        "&amp;" to "&",
        "&lt;" to "<",
        "&gt;" to ">",
        "&quot;" to "\"",
        "&apos;" to "'",
        "&nbsp;" to " ",
        "&mdash;" to "—",
        "&ndash;" to "–",
        "&ldquo;" to "\"",
        "&rdquo;" to "\"",
        "&lsquo;" to "'",
        "&rsquo;" to "'",
        "&hellip;" to "…"
    )

    fun extractAttrHref(parser: XmlPullParser): String? {
        for (i in 0 until parser.attributeCount) {
            val attrName = parser.getAttributeName(i)?.lowercase() ?: continue
            if (attrName == "href" || attrName.endsWith(":href")) {
                return parser.getAttributeValue(i)?.trim()
            }
        }
        return null
    }

    fun escapeHtmlAttrValue(value: String): String {
        return value
            .replace("&", "")
            .replace("\"", "")
            .replace("'", "")
            .replace("<", "")
            .replace(">", "")
            .trim()
    }

    fun extractNotesFallback(rawXml: String, notesOut: MutableMap<String, String>) {
        val notesBodyMatch = NOTES_BODY_REGEX.find(rawXml) ?: return
        for (sec in NOTE_SECTION_REGEX.findAll(notesBodyMatch.groupValues[1])) {
            val id = sec.groupValues[1].trim()
            val body = sec.groupValues[2]
                .replace(NOTE_BLOCK_CLOSE_REGEX, "\n")
                .replace(ANY_TAG_REGEX, " ")
                .let { decodeCommonEntities(decodeXmlEntities(it)) }
                .replace(HORIZONTAL_WS_REGEX, " ")
                .replace(SPACES_AROUND_NL_REGEX, "\n")
                .replace(MULTI_NL_REGEX, "\n\n")
                .trim()
            if (id.isNotEmpty() && body.isNotEmpty()) {
                notesOut[id] = body
            }
        }
    }

    fun readFb2TextBeforeBinary(stream: InputStream, charset: Charset): String {
        val maxChars = 16 * 1024 * 1024 // 16M chars cap for safety
        val sb = StringBuilder(65536)
        val reader = BufferedReader(InputStreamReader(stream, charset), 32768)
        val buf = CharArray(16384)
        while (sb.length < maxChars) {
            val n = reader.read(buf)
            if (n <= 0) break
            val prevLen = sb.length
            sb.append(buf, 0, n)
            val searchFrom = (prevLen - 16).coerceAtLeast(0)
            val binIdx = sb.indexOf("<binary", searchFrom, ignoreCase = true)
            if (binIdx != -1) {
                sb.setLength(binIdx)
                break
            }
        }
        return sb.toString()
    }

    fun sanitizeFb2XmlForPullParser(xml: String): String {
        val sb = StringBuilder(xml.length)
        var i = 0
        val len = xml.length
        while (i < len) {
            val c = xml[i]
            if (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                i++
                continue
            }
            if (c == '&') {
                val semi = xml.indexOf(';', i + 1)
                if (semi != -1 && semi - i <= 12) {
                    val entity = xml.substring(i + 1, semi)
                    when (entity.lowercase()) {
                        "lt", "gt", "amp", "quot", "apos" -> {
                            sb.append(xml, i, semi + 1)
                            i = semi + 1
                            continue
                        }
                        "nbsp" -> { sb.append(' '); i = semi + 1; continue }
                        "mdash" -> { sb.append('—'); i = semi + 1; continue }
                        "ndash" -> { sb.append('–'); i = semi + 1; continue }
                        "laquo" -> { sb.append('«'); i = semi + 1; continue }
                        "raquo" -> { sb.append('»'); i = semi + 1; continue }
                        "hellip" -> { sb.append('…'); i = semi + 1; continue }
                        "copy" -> { sb.append('©'); i = semi + 1; continue }
                        "shy" -> { i = semi + 1; continue }
                        "deg" -> { sb.append('°'); i = semi + 1; continue }
                        "times" -> { sb.append('×'); i = semi + 1; continue }
                        else -> {
                            if (entity.startsWith("#")) {
                                sb.append(xml, i, semi + 1)
                                i = semi + 1
                                continue
                            }
                            sb.append("&amp;")
                            i++
                            continue
                        }
                    }
                } else {
                    sb.append("&amp;")
                    i++
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    fun extractBodyTextFallback(rawXml: String): String {
        val bodyStart = rawXml.indexOf("<body", ignoreCase = true)
        if (bodyStart == -1) return ""
        val bodyTagEnd = rawXml.indexOf('>', bodyStart)
        if (bodyTagEnd == -1) return ""

        var bodyEnd = rawXml.indexOf("</body>", bodyTagEnd, ignoreCase = true)
        if (bodyEnd == -1) bodyEnd = rawXml.length
        val bodyChunk = rawXml.substring(bodyTagEnd + 1, bodyEnd)

        val withChapters = bodyChunk
            .replace(TITLE_BLOCK_REGEX) { m ->
                val inner = cleanXmlText(m.groupValues[1])
                if (inner.isNotBlank()) "\n[CHAPTER]$inner[/CHAPTER]\n\n" else ""
            }
            .replace(BODY_BLOCK_CLOSE_REGEX, "\n\n")
            .replace(EMPTY_LINE_REGEX, "\n\n")
            .replace(EMPHASIS_OPEN_REGEX, "<i>")
            .replace(EMPHASIS_CLOSE_REGEX, "</i>")
            .replace(STRONG_OPEN_REGEX, "<b>")
            .replace(STRONG_CLOSE_REGEX, "</b>")
            .replace(STRIKE_OPEN_REGEX, "<s>")
            .replace(STRIKE_CLOSE_REGEX, "</s>")
            .replace(ALLOWED_STYLE_OPEN_REGEX, "<$1>")
            .replace(STRIP_NON_STYLE_TAG_REGEX, "")

        return decodeCommonEntities(withChapters)
            .replace(CONTROL_CHARS_REGEX, "")
            .replace(HORIZONTAL_WS_REGEX, " ")
            .replace(SPACES_AROUND_NL_REGEX, "\n")
            .replace(MULTI_NL_REGEX, "\n\n")
            .trim()
    }

    fun cleanXmlText(text: String): String {
        return decodeXmlEntities(text.replace(ANY_TAG_REGEX, " "))
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
    }

    fun decodeCommonEntities(text: String): String {
        return text
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&hellip;", "…")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }

    fun decodeXmlEntities(text: String): String {
        if (text.isEmpty() || !text.contains('&')) return text
        var result = text
        for ((entity, char) in NAMED_ENTITIES) {
            if (result.contains(entity)) {
                result = result.replace(entity, char)
            }
        }

        if (result.contains("&#")) {
            result = result.replace(DEC_ENTITY_REGEX) {
                val code = it.groupValues[1].toIntOrNull()
                if (code != null && code in 32..0x10FFFF) {
                    String(Character.toChars(code))
                } else {
                    it.value
                }
            }

            result = result.replace(HEX_ENTITY_REGEX) {
                val code = it.groupValues[1].toIntOrNull(16)
                if (code != null && code in 32..0x10FFFF) {
                    String(Character.toChars(code))
                } else {
                    it.value
                }
            }
        }

        return result
    }

    fun detectCharset(bytes: ByteArray, length: Int): Charset {
        try {
            val prefix = String(bytes, 0, minOf(200, length), Charsets.UTF_8)
            ENCODING_REGEX.find(prefix)?.let {
                val encodingName = it.groupValues[1]
                return try {
                    Charset.forName(encodingName)
                } catch (e: Exception) {
                    Log.w(TAG, "Unsupported encoding: $encodingName, falling back to UTF-8")
                    Charsets.UTF_8
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to detect encoding, falling back to UTF-8")
        }
        return Charsets.UTF_8
    }
}
