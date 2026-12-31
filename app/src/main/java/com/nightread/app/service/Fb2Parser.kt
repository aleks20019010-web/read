package com.nightread.app.service

import android.util.Log
import com.nightread.app.service.BookParser.ParsedBook
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.io.StringReader
import java.nio.charset.Charset

/**
 * Метаданные книги, извлечённые из FB2 файла.
 */
data class BookMetadata(
    val title: String,
    val author: String,
    val content: String,
    val series: String? = null,
    val seriesIndex: Int? = null,
    val language: String? = null,
    val annotation: String? = null
)

/**
 * Гибридный парсер FB2 файлов.
 *
 * Стратегия:
 * 1. Пробуем XmlPullParser (корректная кодировка, структура XML)
 * 2. При ошибке XML валидации падаем на Regex парсер (устойчивость к повреждённым файлам)
 * 3. Результат объединяет скорость, точность и отказоустойчивость
 */
object Fb2Parser : BookParser {

    private const val TAG = "Fb2Parser"
    private const val HEADER_SIZE = 256 * 1024 // 256KB для считывания заголовка

    // Фабрика XmlPullParser
    private val parserFactory by lazy {
        XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = false
        }
    }

    override fun parse(file: File, defaultTitle: String): ParsedBook {
        return parseFullFb2(file, defaultTitle)
    }

    fun parseFullFb2(file: File, defaultTitle: String): ParsedBook {
        if (!file.exists()) {
            Log.e(TAG, "File does not exist: ${file.absolutePath}")
            return createFallbackBook(defaultTitle)
        }

        return try {
            file.inputStream().buffered().use { stream ->
                parseFullFb2Stream(stream, defaultTitle)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to parse full FB2 file: ${file.name}", e)
            createFallbackBook(defaultTitle)
        }
    }

    /**
     * Parses full FB2 book text from any InputStream (including ZipInputStream),
     * auto-detecting charset, stopping before <binary> to avoid OOM, sanitizing
     * broken HTML entities, and falling back to tag-stripping if XML is malformed.
     */
    fun parseFullFb2Stream(stream: InputStream, defaultTitle: String): ParsedBook {
        return try {
            val headerBytes = ByteArray(2048)
            var headerRead = 0
            while (headerRead < headerBytes.size) {
                val r = stream.read(headerBytes, headerRead, headerBytes.size - headerRead)
                if (r <= 0) break
                headerRead += r
            }
            if (headerRead <= 0) return createFallbackBook(defaultTitle)

            val actualHeader = if (headerRead == headerBytes.size) headerBytes else headerBytes.copyOf(headerRead)
            val detectedCharset = Fb2TextSanitizerAndFallbackHelper.detectCharset(actualHeader, actualHeader.size)
            val combined = SequenceInputStream(ByteArrayInputStream(actualHeader), stream)
            parseFullFb2Stream(combined, detectedCharset, defaultTitle)
        } catch (e: Throwable) {
            Log.e(TAG, "parseFullFb2Stream(auto) failed for $defaultTitle", e)
            createFallbackBook(defaultTitle)
        }
    }

    fun parseFullFb2Stream(stream: InputStream, charset: Charset, defaultTitle: String): ParsedBook {
        val rawXml = Fb2TextSanitizerAndFallbackHelper.readFb2TextBeforeBinary(stream, charset)
        if (rawXml.isBlank()) {
            return createFallbackBook(defaultTitle)
        }

        val sanitizedXml = Fb2TextSanitizerAndFallbackHelper.sanitizeFb2XmlForPullParser(rawXml)

        var title = ""
        var firstName = ""
        var middleName = ""
        var lastName = ""
        val annotationBuilder = StringBuilder()
        val notes = mutableMapOf<String, String>()
        val contentBuilder = StringBuilder(100_000)

        var inDescription = false
        var inAnnotation = false
        var inBody = false
        var isNotesBody = false
        var inTitle = false
        var inParagraph = false
        var currentTag = ""
        val currentSectionTitle = StringBuilder()
        val currentParagraph = StringBuilder()
        val styleTagStack = ArrayDeque<String?>()
        val footnoteLinkStack = ArrayDeque<Boolean>()
        var currentNoteId = ""
        val currentNoteText = StringBuilder()
        var parserFailedEarly = false

        try {
            val parser = parserFactory.newPullParser()
            parser.setInput(StringReader(sanitizedXml))
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        currentTag = parser.name?.lowercase() ?: ""
                        when (currentTag) {
                            "description" -> inDescription = true
                            "annotation" -> if (inDescription) inAnnotation = true
                            "body" -> {
                                inBody = true
                                val bodyName = parser.getAttributeValue(null, "name")?.lowercase() ?: ""
                                isNotesBody = bodyName.contains("notes") || bodyName.contains("comments")
                            }
                            "title" -> {
                                if (inBody) {
                                    inTitle = true
                                    currentSectionTitle.clear()
                                }
                            }
                            "subtitle" -> {
                                if (inBody && !isNotesBody) {
                                    inParagraph = true
                                    currentParagraph.clear()
                                    styleTagStack.clear()
                                    footnoteLinkStack.clear()
                                }
                            }
                            "section" -> {
                                val id = parser.getAttributeValue(null, "id") ?: ""
                                if (isNotesBody && id.isNotEmpty()) {
                                    currentNoteId = id
                                    currentNoteText.clear()
                                }
                            }
                            "p", "v" -> {
                                if (!inTitle && !isNotesBody) {
                                    inParagraph = true
                                    currentParagraph.clear()
                                    styleTagStack.clear()
                                    footnoteLinkStack.clear()
                                }
                            }
                            "a" -> {
                                if (inBody && !isNotesBody && !inTitle) {
                                    val href = Fb2TextSanitizerAndFallbackHelper.extractAttrHref(parser).orEmpty()
                                    val linkType = parser.getAttributeValue(null, "type")?.lowercase().orEmpty()
                                    val isNoteHref = href.startsWith("#") || linkType == "note"
                                    val targetId = href.removePrefix("#").trim()
                                    if (isNoteHref && targetId.isNotEmpty()) {
                                        footnoteLinkStack.addLast(true)
                                        val safeId = Fb2TextSanitizerAndFallbackHelper.escapeHtmlAttrValue(targetId)
                                        currentParagraph.append("<a class=\"footnote-ref\" href=\"#$safeId\">")
                                    } else {
                                        footnoteLinkStack.addLast(false)
                                    }
                                }
                            }
                            "image" -> {
                                if (inBody && !isNotesBody && !inTitle) {
                                    val rawHref = Fb2TextSanitizerAndFallbackHelper.extractAttrHref(parser).orEmpty()
                                    val imgId = rawHref.removePrefix("#").trim()
                                    if (imgId.isNotEmpty()) {
                                        if (inParagraph) {
                                            currentParagraph.append("\n[[NR_IMG:$imgId]]\n")
                                        } else {
                                            contentBuilder.append("[[NR_IMG:$imgId]]\n\n")
                                        }
                                    }
                                }
                            }
                            "emphasis", "em", "i" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<i>")
                            }
                            "strong", "b" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<b>")
                            }
                            "u" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<u>")
                            }
                            "strikethrough", "s", "del" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<s>")
                            }
                            "sup" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<sup>")
                            }
                            "sub" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<sub>")
                            }
                            "code" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("<code>")
                            }
                            "style" -> {
                                if (inBody && !isNotesBody && !inTitle) {
                                    val styleName = parser.getAttributeValue(null, "name")?.lowercase().orEmpty()
                                    val mapped = when {
                                        styleName.contains("underline") || styleName == "u" -> "u"
                                        styleName.contains("italic") || styleName.contains("emphasis") -> "i"
                                        styleName.contains("bold") || styleName.contains("strong") -> "b"
                                        styleName.contains("strike") -> "s"
                                        else -> null
                                    }
                                    styleTagStack.addLast(mapped)
                                    if (mapped != null) currentParagraph.append("<$mapped>")
                                }
                            }
                            "empty-line" -> {
                                if (inBody && !isNotesBody) {
                                    contentBuilder.append("\n")
                                }
                            }
                            "binary" -> break
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = parser.text ?: ""
                        if (inDescription) {
                            when {
                                inAnnotation -> annotationBuilder.append(text)
                                currentTag == "book-title" && title.isEmpty() -> title = text.trim()
                                currentTag == "first-name" && firstName.isEmpty() -> firstName = text.trim()
                                currentTag == "middle-name" && middleName.isEmpty() -> middleName = text.trim()
                                currentTag == "last-name" && lastName.isEmpty() -> lastName = text.trim()
                            }
                        } else if (inBody) {
                            if (isNotesBody) {
                                if (currentNoteId.isNotEmpty()) {
                                    currentNoteText.append(text)
                                }
                            } else if (inTitle) {
                                currentSectionTitle.append(text)
                            } else {
                                currentParagraph.append(
                                    text.replace("&", "&amp;")
                                        .replace("<", "&lt;")
                                        .replace(">", "&gt;")
                                )
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val endTag = parser.name?.lowercase() ?: ""
                        when (endTag) {
                            "description" -> {
                                inDescription = false
                                inAnnotation = false
                            }
                            "annotation" -> inAnnotation = false
                            "body" -> {
                                inBody = false
                                isNotesBody = false
                                inParagraph = false
                            }
                            "title" -> {
                                if (inBody && inTitle) {
                                    inTitle = false
                                    if (isNotesBody) {
                                        if (currentNoteId.isNotEmpty() && currentNoteText.isNotEmpty()) {
                                            currentNoteText.append(" — ")
                                        }
                                    } else {
                                        val t = currentSectionTitle.toString()
                                            .replace(Fb2TextSanitizerAndFallbackHelper.WHITESPACE_RUN_REGEX, " ")
                                            .trim()
                                        if (t.isNotEmpty()) {
                                            contentBuilder.append("[CHAPTER]").append(t).append("[/CHAPTER]\n\n")
                                        }
                                    }
                                }
                            }
                            "subtitle" -> {
                                if (inBody && !isNotesBody) {
                                    inParagraph = false
                                    val s = currentParagraph.toString().trim()
                                    if (s.isNotEmpty()) {
                                        contentBuilder.append(s).append("\n\n")
                                    }
                                    currentParagraph.clear()
                                    styleTagStack.clear()
                                    footnoteLinkStack.clear()
                                }
                            }
                            "a" -> {
                                if (inBody && !isNotesBody && !inTitle && footnoteLinkStack.isNotEmpty()) {
                                    if (footnoteLinkStack.removeLast()) {
                                        currentParagraph.append("</a>")
                                    }
                                }
                            }
                            "emphasis", "em", "i" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</i>")
                            }
                            "strong", "b" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</b>")
                            }
                            "u" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</u>")
                            }
                            "strikethrough", "s", "del" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</s>")
                            }
                            "sup" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</sup>")
                            }
                            "sub" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</sub>")
                            }
                            "code" -> {
                                if (inBody && !isNotesBody && !inTitle) currentParagraph.append("</code>")
                            }
                            "style" -> {
                                if (inBody && !isNotesBody && !inTitle && styleTagStack.isNotEmpty()) {
                                    styleTagStack.removeLast()?.let { currentParagraph.append("</$it>") }
                                }
                            }
                            "p", "v" -> {
                                if (inDescription && inAnnotation) {
                                    annotationBuilder.append("\n")
                                } else if (inBody) {
                                    if (isNotesBody && currentNoteId.isNotEmpty()) {
                                        currentNoteText.append("\n")
                                    } else if (inTitle) {
                                        currentSectionTitle.append(" ")
                                    } else {
                                        inParagraph = false
                                        val p = currentParagraph.toString().trim()
                                        if (p.isNotEmpty()) {
                                            contentBuilder.append(p).append("\n\n")
                                        }
                                        currentParagraph.clear()
                                        styleTagStack.clear()
                                        footnoteLinkStack.clear()
                                    }
                                }
                            }
                            "section" -> {
                                if (isNotesBody && currentNoteId.isNotEmpty()) {
                                    val cleanedNote = currentNoteText.toString()
                                        .replace(Fb2TextSanitizerAndFallbackHelper.HORIZONTAL_WS_REGEX, " ")
                                        .replace(Fb2TextSanitizerAndFallbackHelper.SPACES_AROUND_NL_REGEX, "\n")
                                        .replace(Fb2TextSanitizerAndFallbackHelper.MULTI_NL_REGEX, "\n\n")
                                        .trim()
                                    if (cleanedNote.isNotEmpty()) {
                                        notes[currentNoteId] = cleanedNote
                                    }
                                    currentNoteId = ""
                                }
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
        } catch (e: Throwable) {
            parserFailedEarly = true
            Log.w(TAG, "XmlPullParser stopped early during full FB2 parse: ${e.message}")
        }

        var finalContent = contentBuilder.toString().trim()
        val bodyStartIdx = rawXml.indexOf("<body", ignoreCase = true)
        val estimatedBodySize = if (bodyStartIdx >= 0) (rawXml.length - bodyStartIdx) else rawXml.length
        if (parserFailedEarly || (estimatedBodySize > 2000 && finalContent.length < estimatedBodySize / 8)) {
            val fallbackText = Fb2TextSanitizerAndFallbackHelper.extractBodyTextFallback(rawXml)
            if (fallbackText.length > finalContent.length) {
                finalContent = fallbackText
            }
        }
        if (notes.isEmpty()) {
            Fb2TextSanitizerAndFallbackHelper.extractNotesFallback(rawXml, notes)
        }

        if (title.isBlank()) {
            Fb2TextSanitizerAndFallbackHelper.TITLE_REGEX.find(rawXml.take(65536))?.groupValues?.get(1)?.let {
                title = Fb2TextSanitizerAndFallbackHelper.cleanXmlText(it)
            }
        }

        val authorList = listOf(firstName, middleName, lastName).filter { it.isNotBlank() }
        val author = if (authorList.isNotEmpty()) authorList.joinToString(" ") else "Unknown Author"

        return ParsedBook(
            title = title.ifBlank { defaultTitle },
            author = author,
            content = finalContent,
            notes = notes,
            annotation = annotationBuilder.toString().trim().ifBlank { null }
        )
    }

    fun parse(inputStream: InputStream, defaultTitle: String): BookMetadata {
        return try {
            val buffer = ByteArray(HEADER_SIZE)
            var totalRead = 0
            while (totalRead < HEADER_SIZE) {
                val read = inputStream.read(buffer, totalRead, HEADER_SIZE - totalRead)
                if (read <= 0) break
                totalRead += read
            }

            if (totalRead <= 0) {
                return Fb2MetadataParserHelper.createFallbackMetadata(defaultTitle)
            }

            val headerBytes = if (totalRead == HEADER_SIZE) buffer else buffer.copyOf(totalRead)

            try {
                ByteArrayInputStream(headerBytes).use { stream ->
                    Fb2MetadataParserHelper.parseWithXmlPullParser(parserFactory, stream, defaultTitle)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "XmlPullParser failed, falling back to Regex for header parsing", e)
                Fb2MetadataParserHelper.parseWithRegex(headerBytes, headerBytes.size, defaultTitle)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to parse FB2 InputStream", e)
            Fb2MetadataParserHelper.createFallbackMetadata(defaultTitle)
        }
    }

    fun parse(fb2Content: String, defaultTitle: String): BookMetadata {
        if (fb2Content.isBlank()) return Fb2MetadataParserHelper.createFallbackMetadata(defaultTitle)
        val stream = fb2Content.byteInputStream(Charsets.UTF_8)
        val metadata = parse(stream, defaultTitle)
        return metadata.copy(content = fb2Content)
    }

    fun extractAnnotation(fb2Content: String): String? {
        if (fb2Content.isBlank()) return null
        val metadata = parse(fb2Content, "")
        return metadata.annotation
    }

    private fun createFallbackBook(defaultTitle: String): ParsedBook {
        return ParsedBook(
            title = defaultTitle,
            author = "Unknown Author",
            content = "",
            notes = emptyMap(),
            annotation = null
        )
    }
}