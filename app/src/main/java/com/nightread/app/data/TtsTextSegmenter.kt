package com.nightread.app.data

import java.util.Locale

internal object TtsTextSegmenter {
    private const val MAX_CHUNK_CHARS = 340

    private val MARKUP_TAG_REGEX = Regex(
        """\[/?(?:CHAPTER|ANNOTATION|PROLOGUE|CITE|SUP|NOTE|TITLE|SUBTITLE|EPIGRAPH|POEM|STANZA|IMG[^\]]*)]|</?CHAPTER>|<[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun parseSegments(
        mainText: String,
        rules: List<TtsPronunciationRule> = emptyList(),
        smartCleanupEnabled: Boolean = true,
        normalizeEagerly: Boolean = false
    ): List<TtsSegment> {
        if (mainText.isBlank()) return emptyList()
        val result = mutableListOf<TtsSegment>()
        var offset = 0
        val length = mainText.length

        while (offset <= length) {
            val nl = mainText.indexOf('\n', offset)
            val isLast = nl == -1
            val lineEnd = if (isLast) length else nl
            val lineStart = offset
            offset = lineEnd + 1

            if (lineEnd <= lineStart) {
                if (isLast) break
                continue
            }

            val rawLine = mainText.substring(lineStart, lineEnd)
            if (rawLine.isBlank()) {
                if (isLast) break
                continue
            }

            val cleaned = cleanLineForSpeech(rawLine)
            if (cleaned.isNotEmpty()) {
                val chunks = splitIntoChunks(cleaned)
                val totalCleanLen = cleaned.length.coerceAtLeast(1)
                val rawSpan = (lineEnd - lineStart).coerceAtLeast(1)
                var cleanCursor = 0
                for (chunk in chunks) {
                    val spoken = if (normalizeEagerly) {
                        TtsPronunciationManager.normalizeForSpeech(
                            displayText = chunk,
                            rules = rules,
                            isSmartCleanupEnabled = smartCleanupEnabled
                        )
                    } else {
                        chunk
                    }
                    val relStart = (cleanCursor.toFloat() / totalCleanLen * rawSpan).toInt()
                    val relEnd = ((cleanCursor + chunk.length).toFloat() / totalCleanLen * rawSpan)
                        .toInt()
                        .coerceAtLeast(relStart + 1)
                    if (spoken.isNotEmpty()) {
                        result.add(
                            TtsSegment(
                                index = result.size,
                                startOffset = (lineStart + relStart).coerceIn(0, length),
                                endOffset = (lineStart + relEnd).coerceIn(0, length),
                                text = chunk,
                                spokenText = spoken
                            )
                        )
                    }
                    cleanCursor += chunk.length + 1
                }
            }
            if (isLast) break
        }
        return result
    }

    private fun cleanLineForSpeech(rawLine: String): String {
        var line = rawLine.trim()
        if (line.equals("[ANNOTATION]", ignoreCase = true)) return "Аннотация."
        if (line.equals("[PROLOGUE]", ignoreCase = true)) return "Пролог."
        line = line
            .replace(MARKUP_TAG_REGEX, " ")
            .replace("&nbsp;", " ")
            .replace("&mdash;", " — ")
            .replace("&ndash;", " – ")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&hellip;", "…")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("\u000C", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return if (line.any { it.isLetterOrDigit() }) line else ""
    }

    private fun splitIntoChunks(text: String): List<String> {
        if (text.length <= MAX_CHUNK_CHARS) return listOf(text)
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val remaining = text.length - start
            if (remaining <= MAX_CHUNK_CHARS) {
                val tail = text.substring(start).trim()
                if (tail.isNotEmpty()) chunks.add(tail)
                break
            }
            val windowEnd = (start + MAX_CHUNK_CHARS).coerceAtMost(text.length)
            var splitAt = -1
            for (i in windowEnd - 1 downTo start + 60) {
                val c = text[i]
                if (c == '.' || c == '!' || c == '?' || c == '…') {
                    val next = text.getOrNull(i + 1)
                    if (next == null || next.isWhitespace() || next == '»' || next == '"' || next == ')') {
                        splitAt = i + 1
                        if (next == '»' || next == '"' || next == ')') splitAt++
                        break
                    }
                }
            }
            if (splitAt <= start) {
                for (i in windowEnd - 1 downTo start + 40) {
                    if (text[i].isWhitespace()) {
                        splitAt = i
                        break
                    }
                }
            }
            if (splitAt <= start) splitAt = windowEnd
            val piece = text.substring(start, splitAt.coerceAtMost(text.length)).trim()
            if (piece.isNotEmpty()) chunks.add(piece)
            start = splitAt
            while (start < text.length && text[start].isWhitespace()) start++
        }
        return chunks
    }

    fun detectLanguageLocale(segments: List<TtsSegment>): Locale {
        var cyrillic = 0
        var latin = 0
        var sampled = 0
        for (seg in segments) {
            for (ch in seg.text) {
                if (!ch.isLetter()) continue
                if (ch in '\u0400'..'\u04FF') cyrillic++
                else if (ch in 'A'..'Z' || ch in 'a'..'z') latin++
                sampled++
                if (sampled >= 1500) break
            }
            if (sampled >= 1500) break
        }
        return if (cyrillic * 3 >= (cyrillic + latin)) {
            Locale("ru", "RU")
        } else {
            Locale.US
        }
    }
}
