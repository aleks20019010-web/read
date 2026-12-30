package com.nightread.app.data

import java.util.Locale
import java.util.regex.Pattern

internal object RecommendationSeriesHelper {

    fun extractVolumeNumber(text: String): Int? {
        if (text.isBlank()) return null
        val m1 = Pattern.compile(
            "(?:^|[\\s\\[\\(#—–-])(?:том|книга|часть|vol|volume|book|#)[\\s.:#-]*([0-9]{1,3})(?:[\\s\\]\\)#—–-]|\\.|:|$)",
            Pattern.CASE_INSENSITIVE
        ).matcher(text)
        if (m1.find()) {
            m1.group(1)?.toIntOrNull()?.let { return it }
        }

        val m2 = Pattern.compile("[\\(\\[]\\s*#?([0-9]{1,3})\\s*[\\)\\]]").matcher(text)
        if (m2.find()) {
            m2.group(1)?.toIntOrNull()?.let { return it }
        }

        val m3 = Pattern.compile("(?:[-—–#]\\s*|\\s+)([0-9]{1,3})(?:\\s*[:—–-]|$|\\s)").matcher(text)
        if (m3.find()) {
            m3.group(1)?.toIntOrNull()?.let { return it }
        }

        return null
    }

    fun resolveSeriesInfo(book: BookEntity): BookRecommendationEngine.ResolvedSeriesInfo? {
        val rawSeries = book.series?.trim()?.takeIf { it.isNotEmpty() }
        val explicitIndex = book.seriesIndex

        if (rawSeries != null) {
            val norm = rawSeries.lowercase(Locale.ROOT).replace('ё', 'е').trim()
            val idx = explicitIndex
                ?: extractVolumeNumber(book.title)
                ?: book.filePath?.substringAfterLast('/')?.let { extractVolumeNumber(it) }
                ?: SeriesRecognitionEngine.extractSeries(book.title)?.seriesIndex?.toInt()
            return BookRecommendationEngine.ResolvedSeriesInfo(norm, idx)
        }

        val extracted = SeriesRecognitionEngine.extractSeries(book.title, book.filePath?.substringAfterLast('/'))
        if (extracted != null && extracted.seriesName.isNotBlank()) {
            val norm = extracted.seriesName.lowercase(Locale.ROOT).replace('ё', 'е').trim()
            val idx = explicitIndex ?: extracted.seriesIndex?.toInt() ?: extractVolumeNumber(book.title)
            return BookRecommendationEngine.ResolvedSeriesInfo(norm, idx)
        }

        return null
    }

    fun buildSeriesLibraryStates(
        allBooks: List<BookEntity>
    ): Map<String, BookRecommendationEngine.SeriesLibraryState> {
        val bySeries = LinkedHashMap<String, MutableList<BookEntity>>()
        for (book in allBooks) {
            val seriesInfo = resolveSeriesInfo(book) ?: continue
            bySeries.getOrPut(seriesInfo.normalizedSeries) { ArrayList() }.add(book)
        }

        val result = HashMap<String, BookRecommendationEngine.SeriesLibraryState>(bySeries.size)
        for ((normSeries, books) in bySeries) {
            val allIndices = books.mapNotNull { resolveSeriesInfo(it)?.seriesIndex }
            val minIndex = allIndices.minOrNull()
            val hasFirst = allIndices.any { it <= 1 }

            val readOrActive = books.filter {
                BookReadingStatus.isFinished(it) || BookReadingStatus.hasStartedReading(it)
            }
            val readIndices = readOrActive.mapNotNull { resolveSeriesInfo(it)?.seriesIndex }
            val maxRead = readIndices.maxOrNull()

            result[normSeries] = BookRecommendationEngine.SeriesLibraryState(
                normalizedSeries = normSeries,
                maxReadOrActiveIndex = maxRead,
                hasAnyReadOrActive = readOrActive.isNotEmpty(),
                minAvailableIndex = minIndex,
                hasFirstVolume = hasFirst
            )
        }
        return result
    }

    /**
     * Строго контролирует рекомендации книг из серий по правилам пользователя:
     * 1. Не предлагать то, что пользователь и так читает (если серия начата или прочитана — исключаем всю серию).
     * 2. Для новых серий предлагать СТРОГО первую книгу серии (том 1 или том 0/приквел).
     *    Категорически запрещено предлагать тома > 1 (например, тома 2, 6, 25), если первая книга не прочитана!
     * 3. Если книга не принадлежит распознанной серии, но в её названии или файле явно указан том > 1,
     *    она также исключается.
     */
    fun isSeriesProgressionEligible(
        candidate: BookEntity,
        seriesStates: Map<String, BookRecommendationEngine.SeriesLibraryState>,
        profile: BookRecommendationEngine.TasteProfile? = null
    ): Boolean {
        val seriesInfo = resolveSeriesInfo(candidate)
        if (seriesInfo != null) {
            val normSeries = seriesInfo.normalizedSeries
            val state = seriesStates[normSeries]
            val candIndex = seriesInfo.seriesIndex

            // Если серия уже начата, читается или прочитана пользователем — СТРОГО НЕ ПРЕДЛАГАТЬ
            if (state?.hasAnyReadOrActive == true) {
                return false
            }
            if (profile != null && profile.maxFinishedSeriesIndex.containsKey(normSeries)) {
                return false
            }

            // Для новой не начатой серии: строго разрешён только 1-й том (или 0 как приквел)
            if (candIndex != null) {
                return candIndex <= 1
            }

            // Если номер тома у кандидата не определён:
            // Если в библиотеке уже есть явно определённый том 1 для этой серии — предлагаем его, а не нераспознанный
            if (state != null && state.hasFirstVolume) {
                return false
            }

            // Если минимальный известный номер тома в библиотеке > 1 (например, есть только тома 2, 6),
            // разрешаем нераспознанный том только если название книги совпадает с серией (типичный 1-й том)
            if (state != null && state.minAvailableIndex != null && state.minAvailableIndex > 1) {
                val titleClean = candidate.title.trim().lowercase(Locale.ROOT).replace('ё', 'е')
                val isMainTitle = titleClean == normSeries || titleClean.startsWith(normSeries)
                if (!isMainTitle) {
                    return false
                }
            }
            return true
        }

        // Если серия не распознана, но в названии или пути файла явно указан номер тома > 1 (например, "Том 6")
        val explicitIndex = candidate.seriesIndex
        if (explicitIndex != null && explicitIndex > 1) {
            return false
        }
        val volNum = extractVolumeNumber(candidate.title)
            ?: candidate.filePath?.substringAfterLast('/')?.let { extractVolumeNumber(it) }
        if (volNum != null && volNum > 1) {
            return false
        }

        return true
    }

    /**
     * Определяет серии, где пользователь завершает (≥80%) или уже закончил том,
     * а следующий том отсутствует в локальной библиотеке.
     */
    fun findMissingNextSeriesTargets(
        allBooks: List<BookEntity>
    ): List<BookRecommendationEngine.SeriesContinuationTarget> {
        val uniqueBooks = allBooks.distinctBy { it.sha1 }
        if (uniqueBooks.isEmpty()) return emptyList()

        val bySeries = LinkedHashMap<String, MutableList<BookEntity>>()
        for (book in uniqueBooks) {
            val s = book.series?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            bySeries.getOrPut(s.lowercase(Locale.ROOT)) { ArrayList() }.add(book)
        }

        val targets = ArrayList<BookRecommendationEngine.SeriesContinuationTarget>()
        for ((_, group) in bySeries) {
            val canonicalSeries = group.firstNotNullOfOrNull { it.series?.trim()?.takeIf { s -> s.isNotEmpty() } } ?: continue
            val existingIndices = group.mapNotNull { it.seriesIndex }.toHashSet()

            // Ищем книги серии, которые дочитываются (≥80%) или уже прочитаны недавно
            val highProgress = group
                .map { it to (if (BookReadingStatus.isFinished(it)) 100f else BookReadingStatus.progressPercentFloat(it)) }
                .filter { it.second >= 80f }
                .sortedByDescending { it.first.lastReadTime }

            if (highProgress.isEmpty()) continue
            val hasUnreadInSeries = group.any { !BookReadingStatus.isFinished(it) && BookReadingStatus.progressPercentFloat(it) < 80f }

            val topAnchor = highProgress.maxByOrNull { it.first.seriesIndex ?: 0 } ?: continue
            val anchorBook = topAnchor.first
            val nextIdx = anchorBook.seriesIndex?.let { it + 1 }

            // Если следующий номер уже есть локально — пропускаем
            if (nextIdx != null && nextIdx in existingIndices) continue
            // Если номер тома неизвестен, но уже лежит недочитанная книга серии — пропускаем
            if (nextIdx == null && hasUnreadInSeries) continue

            val authorHint = group
                .mapNotNull { it.author?.trim()?.takeIf { a -> a.isNotEmpty() && !BookDeduplicator.isUnknownAuthor(a) } }
                .firstOrNull()

            targets.add(
                BookRecommendationEngine.SeriesContinuationTarget(
                    seriesName = canonicalSeries,
                    nextSeriesIndex = nextIdx,
                    authorHint = authorHint,
                    sourceProgressPercent = topAnchor.second
                )
            )
        }

        return targets.sortedByDescending { it.sourceProgressPercent }
    }
}
