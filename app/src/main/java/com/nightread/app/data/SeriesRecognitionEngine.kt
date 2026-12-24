package com.nightread.app.data

import java.util.Locale
import java.util.regex.Pattern

object SeriesRecognitionEngine {

    data class SeriesMatch(
        val seriesName: String,
        val seriesIndex: Float?
    )

    private data class SeriesRule(
        val pattern: Pattern,
        val allowRoman: Boolean
    )

    private const val FLAGS = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    private const val NUM_OR_ROMAN = "([0-9]+(?:\\.[0-9]+)?|[IVXL]+)"

    private val SERIES_RULES = listOf(
        // e.g. "Название (Серия #3)", "Название [Серия, кн. 2]", "Название (Серия — Том IV)"
        SeriesRule(
            Pattern.compile(
                "[\\(\\[]\\s*([^\\(\\)\\[\\]]{2,}?)(?:\\s*[,:\\-–—#№]\\s*|\\s+(?:book|volume|vol\\.?|part|no\\.?|том|т\\.?|книга|кн\\.?|часть|ч\\.?|выпуск|вып\\.?|№)\\s*#?\\s*)$NUM_OR_ROMAN\\s*[\\)\\]]$",
                FLAGS
            ),
            allowRoman = true
        ),
        // e.g. "Series Name Book 3", "Серия. Том II", "Серия, кн. 4", "Серия № 2"
        SeriesRule(
            Pattern.compile(
                "^(.*?)\\s*[,.:\\-–—]?\\s+(?:book|volume|vol\\.?|part|no\\.?|том|т\\.?|книга|кн\\.?|часть|ч\\.?|выпуск|вып\\.?|№)\\s*#?\\s*$NUM_OR_ROMAN$",
                FLAGS
            ),
            allowRoman = true
        ),
        // e.g. "Series Name (3)" or "Series Name [кн. 3]"
        SeriesRule(
            Pattern.compile(
                "^(.*?)\\s*[\\(\\[](?:book|volume|vol\\.?|part|no\\.?|том|т\\.?|книга|кн\\.?|часть|ч\\.?|выпуск|вып\\.?|№)?\\s*#?([0-9]+(?:\\.[0-9]+)?)[\\)\\]]$",
                FLAGS
            ),
            allowRoman = false
        ),
        // e.g. "Series Name - 03", "Series Name #3", "Series Name №3"
        SeriesRule(
            Pattern.compile(
                "^(.*?)\\s*(?:[-–—#№])\\s*([0-9]+(?:\\.[0-9]+)?)$",
                FLAGS
            ),
            allowRoman = false
        )
    )

    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCT_REGEX = Regex("[-–—:.,;№#]+$")
    private val VALID_ROMAN_REGEX = Regex("^(?:X{0,3})(?:IX|IV|V?I{0,3})$")

    fun extractSeries(title: String, filename: String? = null): SeriesMatch? {
        val candidates = listOfNotNull(
            title.trim(),
            filename?.substringBeforeLast('.')?.replace('_', ' ')?.trim()
        )
        for (candidate in candidates) {
            if (candidate.isBlank()) continue
            for (rule in SERIES_RULES) {
                val matcher = rule.pattern.matcher(candidate)
                if (matcher.find()) {
                    val rawName = matcher.group(1)?.trim() ?: continue
                    val rawNum = matcher.group(2)?.trim() ?: continue
                    val index = parseIndex(rawNum, rule.allowRoman) ?: continue
                    if (isLikelyYear(index)) continue
                    val cleaned = cleanSeriesName(rawName)
                    if (cleaned.length >= 2) {
                        return SeriesMatch(
                            seriesName = cleaned,
                            seriesIndex = index
                        )
                    }
                }
            }
        }
        return null
    }

    private fun parseIndex(raw: String, allowRoman: Boolean): Float? {
        raw.toFloatOrNull()?.let { value ->
            return if (value >= 0f) value else null
        }
        if (!allowRoman) return null
        val upper = raw.uppercase(Locale.US)
        if (upper.isEmpty() || !VALID_ROMAN_REGEX.matches(upper)) return null
        var total = 0
        var prev = 0
        for (i in upper.length - 1 downTo 0) {
            val v = when (upper[i]) {
                'I' -> 1
                'V' -> 5
                'X' -> 10
                'L' -> 50
                else -> return null
            }
            if (v < prev) total -= v else total += v
            prev = v
        }
        return if (total in 1..49) total.toFloat() else null
    }

    private fun isLikelyYear(index: Float): Boolean {
        val intVal = index.toInt()
        return index == intVal.toFloat() && intVal in 1800..2100
    }

    private fun cleanSeriesName(name: String): String {
        return name
            .replace('_', ' ')
            .replace(MULTI_SPACE_REGEX, " ")
            .replace(TRAILING_PUNCT_REGEX, "")
            .trim()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    fun applyAutoSeries(book: BookEntity, fallbackFileName: String? = null): BookEntity {
        val fileNameCandidate = book.filePath?.substringAfterLast('/')?.substringAfterLast('\\')
        val match = extractSeries(book.title, fileNameCandidate)
            ?: if (!fallbackFileName.isNullOrBlank() && fallbackFileName != fileNameCandidate) {
                extractSeries(book.title, fallbackFileName)
            } else {
                null
            }

        if (book.series.isNullOrBlank()) {
            if (match != null) {
                return book.copy(
                    series = match.seriesName,
                    seriesIndex = match.seriesIndex?.toInt()
                )
            }
            return book
        }

        if (book.seriesIndex == null && match?.seriesIndex != null) {
            val existingNorm = BookDeduplicator.normalizeSeries(book.series)
            val matchedNorm = BookDeduplicator.normalizeSeries(match.seriesName)
            if (existingNorm.isNotEmpty() && existingNorm == matchedNorm) {
                return book.copy(seriesIndex = match.seriesIndex.toInt())
            }
        }
        return book
    }
}
