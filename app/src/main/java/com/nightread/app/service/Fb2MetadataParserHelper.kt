package com.nightread.app.service

import android.util.Log
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream

/**
 * Извлечение метаданных заголовка FB2 через XmlPullParser с откатом на Regex.
 */
internal object Fb2MetadataParserHelper {
    private const val TAG = "Fb2Parser"

    private val AUTHOR_REGEX = Regex(
        "<author\\b[^>]*>\\s*(.*?)\\s*</author>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val FIRST_NAME_REGEX = Regex(
        "<first-name\\b[^>]*>\\s*(.*?)\\s*</first-name>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val MIDDLE_NAME_REGEX = Regex(
        "<middle-name\\b[^>]*>\\s*(.*?)\\s*</middle-name>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val LAST_NAME_REGEX = Regex(
        "<last-name\\b[^>]*>\\s*(.*?)\\s*</last-name>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val SEQUENCE_REGEX = Regex(
        "<sequence\\b[^>]*>",
        RegexOption.IGNORE_CASE
    )
    private val LANG_REGEX = Regex(
        "<lang\\b[^>]*>\\s*([^<]+?)\\s*</lang>",
        RegexOption.IGNORE_CASE
    )
    private val ANNOTATION_REGEX = Regex(
        "<annotation\\b[^>]*>\\s*(.*?)\\s*</annotation>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val SEQ_NAME_ATTR_REGEX = Regex("name\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val SEQ_NUMBER_ATTR_REGEX = Regex("number\\s*=\\s*[\"'](\\d+)[\"']", RegexOption.IGNORE_CASE)
    private val HORIZONTAL_WS_EXT_REGEX = Regex("[ \\t\\x0B\\f\\r]+")
    private val BLANK_LINES_REGEX = Regex("\\n\\s*\\n")

    fun parseWithXmlPullParser(
        parserFactory: XmlPullParserFactory,
        inputStream: InputStream,
        defaultTitle: String
    ): BookMetadata {
        val parser = parserFactory.newPullParser()
        parser.setInput(inputStream, null)

        var title = ""
        var firstName = ""
        var middleName = ""
        var lastName = ""
        var series: String? = null
        var seriesIndex: Int? = null
        var language: String? = null
        var annotation: String? = null
        var parsingDescription = false

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tagName = parser.name

                    when {
                        tagName == "description" -> {
                            parsingDescription = true
                        }
                        parsingDescription -> {
                            when {
                                tagName == "book-title" && title.isEmpty() -> {
                                    title = parser.nextText().trim()
                                }
                                tagName == "first-name" && firstName.isEmpty() -> {
                                    firstName = parser.nextText().trim()
                                }
                                tagName == "middle-name" && middleName.isEmpty() -> {
                                    middleName = parser.nextText().trim()
                                }
                                tagName == "last-name" && lastName.isEmpty() -> {
                                    lastName = parser.nextText().trim()
                                }
                                tagName == "sequence" -> {
                                    series = parser.getAttributeValue(null, "name")?.trim()
                                    parser.getAttributeValue(null, "number")?.toIntOrNull()?.let {
                                        seriesIndex = it
                                    }
                                }
                                tagName == "lang" && language == null -> {
                                    language = parser.nextText().trim()
                                }
                                tagName == "annotation" && annotation == null -> {
                                    annotation = readAnnotationWithXmlParser(parser)
                                }
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "description" && parsingDescription) {
                        break
                    }
                }
            }

            eventType = parser.next()
        }

        return buildMetadata(title, firstName, middleName, lastName, series, seriesIndex, language, annotation, defaultTitle)
    }

    private fun readAnnotationWithXmlParser(parser: XmlPullParser): String? {
        val annotationText = StringBuilder()
        var depth = 1

        try {
            var eventType = parser.next()
            while (eventType != XmlPullParser.END_DOCUMENT && depth > 0) {
                val tagName = parser.name?.lowercase() ?: ""
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        depth++
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text
                        if (txt != null) {
                            annotationText.append(txt)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        depth--
                        if (tagName == "p" || tagName == "v") {
                            annotationText.append("\n")
                        }
                        if ((tagName == "annotation" || tagName == "description") && depth <= 0) {
                            break
                        }
                    }
                }
                if (depth <= 0) break
                eventType = parser.next()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error reading annotation with XmlPullParser", e)
            return null
        }

        return annotationText.toString()
            .replace(HORIZONTAL_WS_EXT_REGEX, " ")
            .replace(BLANK_LINES_REGEX, "\n\n")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    fun parseWithRegex(bytes: ByteArray, length: Int, defaultTitle: String): BookMetadata {
        try {
            if (length <= 0) return createFallbackMetadata(defaultTitle)

            val charset = Fb2TextSanitizerAndFallbackHelper.detectCharset(bytes, length)
            val content = String(bytes, 0, length, charset)

            var title = ""
            var firstName = ""
            var middleName = ""
            var lastName = ""
            var series: String? = null
            var seriesIndex: Int? = null
            var language: String? = null
            var annotation: String? = null

            Fb2TextSanitizerAndFallbackHelper.TITLE_REGEX.find(content)?.let {
                title = Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(it.groupValues[1].trim())
            }

            AUTHOR_REGEX.find(content)?.let { authorMatch ->
                val authorBlock = authorMatch.groupValues[1]
                FIRST_NAME_REGEX.find(authorBlock)?.let {
                    firstName = Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(it.groupValues[1].trim())
                }
                MIDDLE_NAME_REGEX.find(authorBlock)?.let {
                    middleName = Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(it.groupValues[1].trim())
                }
                LAST_NAME_REGEX.find(authorBlock)?.let {
                    lastName = Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(it.groupValues[1].trim())
                }
            }

            SEQUENCE_REGEX.find(content)?.let { seqMatch ->
                val seqContent = seqMatch.value
                val nameMatch = SEQ_NAME_ATTR_REGEX.find(seqContent)
                series = nameMatch?.groupValues?.get(1)?.trim()?.let {
                    Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(it)
                }

                val indexMatch = SEQ_NUMBER_ATTR_REGEX.find(seqContent)
                seriesIndex = indexMatch?.groupValues?.get(1)?.toIntOrNull()
            }

            LANG_REGEX.find(content)?.let {
                language = Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(it.groupValues[1].trim())
            }

            ANNOTATION_REGEX.find(content)?.let { annMatch ->
                annotation = cleanAnnotationWithRegex(annMatch.groupValues[1])
            }

            return buildMetadata(title, firstName, middleName, lastName, series, seriesIndex, language, annotation, defaultTitle)
        } catch (e: Exception) {
            Log.e(TAG, "Regex fallback parsing failed", e)
            return createFallbackMetadata(defaultTitle)
        }
    }

    private fun cleanAnnotationWithRegex(text: String): String? {
        if (text.isBlank()) return null

        try {
            var result = text
                .replace(Fb2TextSanitizerAndFallbackHelper.ANY_TAG_REGEX, " ")
                .replace(Fb2TextSanitizerAndFallbackHelper.WHITESPACE_RUN_REGEX, " ")
                .trim()

            result = Fb2TextSanitizerAndFallbackHelper.decodeXmlEntities(result)

            return result.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "Error cleaning annotation with Regex", e)
            return text.take(500)
        }
    }

    private fun buildMetadata(
        title: String,
        firstName: String,
        middleName: String = "",
        lastName: String,
        series: String?,
        seriesIndex: Int?,
        language: String?,
        annotation: String?,
        defaultTitle: String
    ): BookMetadata {
        val finalTitle = title.ifBlank { defaultTitle }
        val authorList = listOf(firstName, middleName, lastName).filter { it.isNotBlank() }
        val finalAuthor = if (authorList.isNotEmpty()) {
            authorList.joinToString(" ")
        } else {
            "Unknown Author"
        }

        return BookMetadata(
            title = finalTitle,
            author = finalAuthor,
            content = "",
            series = series,
            seriesIndex = seriesIndex,
            language = language,
            annotation = annotation
        )
    }

    fun createFallbackMetadata(defaultTitle: String): BookMetadata {
        return BookMetadata(
            title = defaultTitle,
            author = "Unknown Author",
            content = "",
            series = null,
            seriesIndex = null,
            language = null,
            annotation = null
        )
    }
}
