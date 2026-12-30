package com.nightread.app.data

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

internal object RecommendationTextAndTfIdfHelper {
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val NON_WORD_REGEX = Regex("[^\\p{L}\\d]+")
    private val AUTHOR_SPLIT_REGEX = Regex("[,;/&]|\\s+(?:и|and|&)\\s+", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val RU_STOP_WORDS = setOf(
        "и", "в", "во", "не", "что", "он", "на", "я", "с", "со", "как", "а", "то", "все", "она",
        "так", "его", "но", "да", "ты", "к", "у", "же", "вы", "за", "бы", "по", "только", "ее",
        "мне", "было", "вот", "от", "меня", "еще", "нет", "о", "из", "ему", "теперь", "когда",
        "даже", "ну", "вдруг", "ли", "если", "уже", "или", "ни", "быть", "был", "него", "до",
        "вас", "нибудь", "опять", "уж", "вам", "ведь", "там", "потом", "себя", "ничего", "ей",
        "может", "они", "тут", "где", "есть", "надо", "ней", "для", "мы", "тебя", "их", "чем",
        "была", "сам", "чтоб", "без", "будто", "чего", "раз", "тоже", "себе", "под", "будет",
        "ж", "тогда", "кто", "этот", "того", "потому", "этого", "какой", "совсем", "ним", "здесь",
        "этом", "один", "почти", "мой", "тем", "чтобы", "нее", "сейчас", "были", "куда", "зачем",
        "всех", "никогда", "можно", "при", "наконец", "два", "об", "другой", "хоть", "после",
        "над", "больше", "тот", "через", "эти", "нас", "про", "всего", "них", "какая", "много",
        "разве", "три", "эту", "моя", "впрочем", "хорошо", "свою", "этой", "перед", "иногда",
        "лучше", "чуть", "том", "нельзя", "такой", "им", "более", "всегда", "конечно", "всю",
        "между", "эта", "это", "этими", "который", "которая", "которое", "которые", "которых",
        "свой", "свои", "наш", "ваш", "очень", "лишь", "чтобы", "более", "самый", "самая",
        "книга", "книги", "книге", "книгу", "роман", "романа", "автор", "автора", "читатель",
        "читателей", "произведение", "издание", "перевод", "сборник", "глава", "страница"
    )

    private val EN_STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "you", "are", "was", "were", "have",
        "has", "had", "not", "but", "what", "all", "when", "who", "will", "more", "out", "into",
        "their", "there", "been", "one", "would", "about", "which", "they", "them", "she", "his",
        "her", "its", "also", "only", "very", "just", "over", "such", "than", "some", "could",
        "can", "how", "where", "after", "before", "through", "between", "under", "while", "each",
        "book", "novel", "story", "author", "edition", "reader", "readers", "volume"
    )

    fun buildIdfMap(
        uniqueBooks: List<BookEntity>,
        tokenCacheOut: HashMap<String, Map<String, Int>>
    ): Map<String, Float> {
        val docFreq = HashMap<String, Int>()
        var docsWithText = 0

        for (book in uniqueBooks) {
            val tf = extractDescriptionTermFreq(book)
            tokenCacheOut[book.sha1] = tf
            if (tf.isNotEmpty()) {
                docsWithText++
                for (term in tf.keys) {
                    docFreq[term] = (docFreq[term] ?: 0) + 1
                }
            }
        }

        val idfByTerm = HashMap<String, Float>(docFreq.size)
        if (docsWithText > 0) {
            val totalDocsD = docsWithText.toDouble()
            for ((term, df) in docFreq) {
                idfByTerm[term] = ln(1.0 + totalDocsD / (1.0 + df.toDouble())).toFloat()
            }
        }
        return idfByTerm
    }

    fun computeLengthAdjustment(totalChars: Int, medianPreferredChars: Double?): Float {
        if (medianPreferredChars == null || medianPreferredChars <= 0.0 || totalChars <= 5_000) return 0f
        val logDiff = ln(totalChars.toDouble()) - ln(medianPreferredChars)
        val gaussian = exp(-(logDiff * logDiff) / (2.0 * 0.85 * 0.85)).toFloat()
        return if (gaussian >= 0.55f) {
            0.35f * gaussian
        } else if (abs(logDiff) >= 1.7) {
            -0.30f
        } else {
            0f
        }
    }

    fun resolveBookLanguage(book: BookEntity): String? {
        val raw = book.language?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val normalized = when {
            raw.startsWith("ru") || raw == "rus" -> "ru"
            raw.startsWith("en") || raw == "eng" -> "en"
            raw.startsWith("de") || raw == "deu" || raw == "ger" -> "de"
            raw.startsWith("fr") || raw == "fra" -> "fr"
            raw.startsWith("es") || raw == "spa" -> "es"
            raw.startsWith("uk") || raw == "ukr" -> "uk"
            else -> null
        }
        if (normalized != null) return normalized
        return inferLanguageFromText("${book.title} ${book.annotation.orEmpty()}")
    }

    fun inferLanguageFromText(text: String): String? {
        var cyr = 0
        var lat = 0
        for (ch in text) {
            when {
                ch in 'а'..'я' || ch in 'А'..'Я' || ch == 'ё' || ch == 'Ё' -> cyr++
                ch in 'a'..'z' || ch in 'A'..'Z' -> lat++
            }
        }
        val total = cyr + lat
        if (total < 6) return null
        return when {
            cyr.toFloat() / total > 0.6f -> "ru"
            lat.toFloat() / total > 0.7f -> "en"
            else -> null
        }
    }

    fun normalizeBookIdentity(book: BookEntity): String {
        val normTitle = BookDeduplicator.normalizeTitle(book.title)
        val normAuthor = extractNormalizedAuthors(book.author).sorted().joinToString("|")
        return "$normTitle::$normAuthor"
    }

    fun extractNormalizedAuthors(rawAuthor: String?): Set<String> {
        val cleaned = rawAuthor?.trim().orEmpty()
        if (cleaned.isEmpty() || BookDeduplicator.isUnknownAuthor(cleaned)) return emptySet()

        val result = LinkedHashSet<String>()
        for (part in cleaned.split(AUTHOR_SPLIT_REGEX)) {
            val words = part.lowercase(Locale.ROOT)
                .replace('ё', 'е')
                .replace(NON_WORD_REGEX, " ")
                .trim()
                .split(WHITESPACE_REGEX)
                .filter { it.length >= 2 }
            if (words.isNotEmpty()) {
                result.add(words.sorted().joinToString(" "))
            }
        }
        return result
    }

    fun extractSurnameToken(normalizedAuthor: String): String? {
        val tokens = normalizedAuthor.split(' ').filter { it.length >= 4 }
        return tokens.maxByOrNull { it.length }
    }

    fun extractDescriptionTermFreq(book: BookEntity): Map<String, Int> {
        val combined = buildString {
            if (!book.annotation.isNullOrBlank()) {
                append(book.annotation).append(' ')
            }
            if (!book.summary.isNullOrBlank()) {
                append(book.summary)
            }
        }
        return tokenizePlainText(combined)
    }

    fun tokenizePlainText(rawText: String): Map<String, Int> {
        if (rawText.isBlank()) return emptyMap()

        val plain = rawText
            .replace(HTML_TAG_REGEX, " ")
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&quot;", " ", ignoreCase = true)
            .replace("&laquo;", " ", ignoreCase = true)
            .replace("&raquo;", " ", ignoreCase = true)
            .replace("&mdash;", " ", ignoreCase = true)
            .replace("&ndash;", " ", ignoreCase = true)
            .replace("&amp;", " ", ignoreCase = true)
            .lowercase(Locale.ROOT)
            .replace('ё', 'е')

        val counts = HashMap<String, Int>()
        for (rawToken in plain.split(NON_WORD_REGEX)) {
            if (rawToken.length < 3) continue
            if (rawToken.all { it.isDigit() }) continue
            if (rawToken in RU_STOP_WORDS || rawToken in EN_STOP_WORDS) continue

            val stem = stemToken(rawToken)
            if (stem.length < 3) continue
            if (stem in RU_STOP_WORDS || stem in EN_STOP_WORDS) continue
            counts[stem] = (counts[stem] ?: 0) + 1
        }
        return counts
    }

    private fun stemToken(token: String): String {
        val isCyrillic = token.any { it in 'а'..'я' }
        return if (isCyrillic) stemRussian(token) else stemEnglish(token)
    }

    private fun stemRussian(word: String): String {
        if (word.length <= 4) return word
        val suffixes = arrayOf(
            "иями", "ями", "ами", "иям", "ость", "ение", "ание", "ств",
            "ого", "его", "ому", "ему", "ыми", "ими", "ать", "ять", "ить", "еть",
            "ова", "ева", "ия", "ья", "ов", "ев", "ей", "ам", "ям", "ах", "ях",
            "ый", "ий", "ая", "яя", "ое", "ее", "ые", "ие", "ой", "ом", "ем",
            "у", "ю", "а", "я", "и", "ы", "е", "о"
        )
        for (suffix in suffixes) {
            if (word.endsWith(suffix) && word.length - suffix.length >= 3) {
                return word.substring(0, word.length - suffix.length)
            }
        }
        return word
    }

    private fun stemEnglish(word: String): String {
        if (word.length <= 4) return word
        val suffixes = arrayOf("ation", "ment", "ness", "ing", "ies", "ed", "ly", "es", "s")
        for (suffix in suffixes) {
            if (word.endsWith(suffix) && word.length - suffix.length >= 3) {
                return word.substring(0, word.length - suffix.length)
            }
        }
        return word
    }

    fun buildNormalizedTfIdfVector(
        tf: Map<String, Int>,
        idfByTerm: Map<String, Float>
    ): Map<String, Float> {
        val weighted = HashMap<String, Float>(tf.size)
        for ((term, count) in tf) {
            val idf = idfByTerm[term] ?: continue
            val tfLog = (1.0 + ln(count.toDouble())).toFloat()
            weighted[term] = tfLog * idf
        }
        return normalizeVector(weighted)
    }

    fun normalizeVector(vec: Map<String, Float>): Map<String, Float> {
        if (vec.isEmpty()) return emptyMap()
        var sumSq = 0.0
        for (v in vec.values) {
            sumSq += v.toDouble() * v.toDouble()
        }
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-6f) return emptyMap()
        val out = HashMap<String, Float>(vec.size)
        for ((k, v) in vec) {
            out[k] = v / norm
        }
        return out
    }

    fun cosineSimilarityWithOverlap(
        a: Map<String, Float>,
        b: Map<String, Float>
    ): Pair<Float, Int> {
        if (a.isEmpty() || b.isEmpty()) return 0f to 0
        val (small, large) = if (a.size <= b.size) a to b else b to a
        var dot = 0f
        var overlap = 0
        for ((k, v) in small) {
            val other = large[k]
            if (other != null) {
                dot += v * other
                overlap++
            }
        }
        return dot to overlap
    }
}
