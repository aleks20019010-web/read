package com.nightread.app.data

import java.util.Locale

internal object DictionaryMorphologyHelper {
    val CLEAN_EDGE_PUNCTUATION = Regex("^[\\p{Punct}«»„“”‘’—–…]+|[\\p{Punct}«»„“”‘’—–…]+$")
    val PAREN_NOTE_REGEX = Regex("\\([^)]*\\)")
    val SPLIT_TRANSLATION_REGEX = Regex("[,;/]+")
    val CYRILLIC_WORD_REGEX = Regex("[\\p{IsCyrillic}]+")

    fun isCyrillicChar(ch: Char): Boolean {
        return ch in '\u0400'..'\u04FF' || ch in '\u0500'..'\u052F'
    }

    fun isLatinChar(ch: Char): Boolean {
        return ch in 'a'..'z' || ch in 'A'..'Z'
    }

    fun detectDirection(text: String): DictionaryDirection {
        var cyrillic = 0
        var latin = 0
        for (ch in text) {
            when {
                isCyrillicChar(ch) -> cyrillic++
                isLatinChar(ch) -> latin++
            }
        }
        return when {
            cyrillic > 0 && cyrillic >= latin -> DictionaryDirection.RU_EN
            latin > 0 -> DictionaryDirection.EN_RU
            else -> DictionaryDirection.UNKNOWN
        }
    }

    fun directionLabel(direction: DictionaryDirection): String {
        return when (direction) {
            DictionaryDirection.EN_RU -> "EN → RU"
            DictionaryDirection.RU_EN -> "RU → EN"
            DictionaryDirection.UNKNOWN -> "EN ↔ RU"
        }
    }

    fun normalizeToken(raw: String): String {
        return raw.trim()
            .replace(CLEAN_EDGE_PUNCTUATION, "")
            .replace('’', '\'')
            .lowercase(Locale.ROOT)
    }

    fun formatLookupSummary(result: DictionaryLookupResult): String {
        val sb = StringBuilder()
        if (result.direction != DictionaryDirection.UNKNOWN) {
            sb.append("Направление: ").append(directionLabel(result.direction)).append("\n")
        }
        if (!result.translation.isNullOrBlank()) {
            if (!result.matchedLemma.isNullOrBlank() && !result.matchedLemma.equals(result.normalizedQuery, ignoreCase = true)) {
                sb.append("Базовая форма: ").append(result.matchedLemma).append("\n\n")
            } else if (sb.isNotEmpty()) {
                sb.append("\n")
            }
            if (result.isPhrase && result.wordBreakdown.isNotEmpty()) {
                sb.append("Пословный перевод:\n").append(result.translation).append("\n\n")
                result.wordBreakdown
                    .filter { !it.translation.isNullOrBlank() }
                    .distinctBy { it.token }
                    .forEach { entry ->
                        val lemmaNote = if (!entry.lemma.isNullOrBlank() && entry.lemma != entry.token) {
                            " (${entry.lemma})"
                        } else {
                            ""
                        }
                        sb.append("• ").append(entry.token).append(lemmaNote).append(" — ").append(entry.translation).append("\n")
                    }
            } else {
                sb.append(result.translation)
            }
        } else {
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append("Слово «").append(result.query.trim()).append("» не найдено в локальном словаре.")
        }
        return sb.toString().trim()
    }

    fun generateEnglishLemmaCandidates(word: String): List<String> {
        val out = LinkedHashSet<String>()
        val w = word.lowercase(Locale.ROOT)
        out.add(w)

        // Strip English possessive
        if (w.endsWith("'s") && w.length > 2) out.add(w.dropLast(2))
        if (w.endsWith("s'") && w.length > 2) out.add(w.dropLast(1))

        DictionaryLexiconData.IRREGULAR_FORMS[w]?.let { out.add(it) }

        val baseList = out.toList()
        for (b in baseList) {
            if (b.length <= 2) continue
            if (b.endsWith("ies") && b.length > 4) out.add(b.dropLast(3) + "y")
            if (b.endsWith("ves") && b.length > 4) {
                out.add(b.dropLast(3) + "f")
                out.add(b.dropLast(3) + "fe")
            }
            if (b.endsWith("es") && b.length > 3) {
                out.add(b.dropLast(2))
                out.add(b.dropLast(1))
            }
            if (b.endsWith("s") && !b.endsWith("ss") && b.length > 3) {
                out.add(b.dropLast(1))
            }
            if (b.endsWith("ied") && b.length > 4) out.add(b.dropLast(3) + "y")
            if (b.endsWith("ed") && b.length > 3) {
                val stem = b.dropLast(2)
                out.add(stem)
                out.add(stem + "e")
                if (stem.length >= 3 && stem[stem.length - 1] == stem[stem.length - 2]) {
                    out.add(stem.dropLast(1))
                }
            }
            if (b.endsWith("ying") && b.length > 4) out.add(b.dropLast(4) + "ie")
            if (b.endsWith("ing") && b.length > 4) {
                val stem = b.dropLast(3)
                out.add(stem)
                out.add(stem + "e")
                if (stem.length >= 3 && stem[stem.length - 1] == stem[stem.length - 2]) {
                    out.add(stem.dropLast(1))
                }
            }
            if (b.endsWith("ier") && b.length > 4) out.add(b.dropLast(3) + "y")
            if (b.endsWith("iest") && b.length > 5) out.add(b.dropLast(4) + "y")
            if (b.endsWith("er") && b.length > 3) {
                out.add(b.dropLast(2))
                out.add(b.dropLast(1))
            }
            if (b.endsWith("est") && b.length > 4) {
                out.add(b.dropLast(3))
                out.add(b.dropLast(2))
            }
            if (b.endsWith("ily") && b.length > 4) out.add(b.dropLast(3) + "y")
            if (b.endsWith("bly") && b.length > 4) out.add(b.dropLast(1) + "e")
            if (b.endsWith("ly") && b.length > 3) out.add(b.dropLast(2))
        }
        return out.toList()
    }

    fun generateRussianLemmaCandidates(word: String): List<String> {
        val out = LinkedHashSet<String>()
        val w = word.lowercase(Locale.ROOT)
        out.add(w)
        val noYo = w.replace('ё', 'е')
        if (noYo != w) out.add(noYo)

        val ruSuffixes = listOf(
            "оваться", "иваться", "ться", "тся",
            "иями", "ями", "ами", "ого", "его", "ому", "ему", "ыми", "ими",
            "иях", "ах", "ях", "ой", "ей", "ом", "ем", "ую", "юю",
            "ая", "яя", "ое", "ее", "ые", "ие", "ый", "ий",
            "ил", "ила", "или", "ило", "ал", "ала", "али", "ало",
            "ешь", "ишь", "ет", "ит", "ут", "ют", "ат", "ят", "ем", "им",
            "ов", "ев", "ам", "ям", "а", "я", "у", "ю", "е", "о", "и", "ы", "ь"
        )

        val baseList = out.toList()
        for (b in baseList) {
            if (b.length <= 2) continue
            for (suf in ruSuffixes) {
                if (b.endsWith(suf) && b.length - suf.length >= 2) {
                    val stem = b.dropLast(suf.length)
                    out.add(stem)
                    if (stem.length >= 3) {
                        out.add(stem + "а")
                        out.add(stem + "я")
                        out.add(stem + "ь")
                        out.add(stem + "ть")
                        out.add(stem + "ый")
                        out.add(stem + "ий")
                        out.add(stem + "о")
                    }
                }
            }
        }
        return out.toList()
    }

    fun scoreRussianReverseMatch(
        candidate: String,
        candidateNoYo: String,
        enWord: String,
        rawTranslation: String
    ): Int {
        val cleaned = rawTranslation.replace(PAREN_NOTE_REGEX, " ").lowercase(Locale.ROOT).trim()
        val cleanedNoYo = cleaned.replace('ё', 'е')
        val parts = cleaned.split(SPLIT_TRANSLATION_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
        val tokens = CYRILLIC_WORD_REGEX.findAll(cleaned).map { it.value }.toList()
        val tokensNoYo = tokens.map { it.replace('ё', 'е') }

        var score = 0
        when {
            cleaned == candidate || cleanedNoYo == candidateNoYo -> score += 120
            parts.any { it == candidate || it.replace('ё', 'е') == candidateNoYo } -> score += 80
            tokens.contains(candidate) || tokensNoYo.contains(candidateNoYo) -> score += 35
            else -> return 0
        }

        // Prefer single English words and concise dictionary entries
        if (!enWord.contains(' ')) score += 12
        score -= (rawTranslation.length / 20).coerceAtMost(20)
        return score.coerceAtLeast(1)
    }
}
