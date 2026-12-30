package com.nightread.app.data

import java.util.Locale
import kotlin.math.min

internal object RecommendationProfileAndScoringHelper {
    private const val MIN_MATCH_SCORE_FOR_BUBBLE = 0.65f

    private val GENERIC_CATEGORIES = setOf(
        "", "классика", "разное", "прочее", "книги", "без категории", "other", "general", "fiction"
    )

    private data class ScoredCandidate(
        val book: BookEntity,
        val score: Float,
        val matchedTaste: Boolean,
        val normalizedAuthors: Set<String>,
        val normalizedSeries: String?
    )

    fun buildSnapshot(
        allBooks: List<BookEntity>,
        notesCountByBookId: Map<String, Int> = emptyMap(),
        signals: RecommendationSignalStore.SignalSnapshot = RecommendationSignalStore.SignalSnapshot.EMPTY,
        nowMs: Long = System.currentTimeMillis()
    ): BookRecommendationEngine.RecommendationSnapshot {
        val uniqueBooks = allBooks.distinctBy { it.sha1 }
        if (uniqueBooks.isEmpty()) return BookRecommendationEngine.RecommendationSnapshot.EMPTY

        val tokenCache = HashMap<String, Map<String, Int>>(uniqueBooks.size)
        val idfByTerm = RecommendationTextAndTfIdfHelper.buildIdfMap(uniqueBooks, tokenCache)
        val newestReadTimeMs = uniqueBooks.maxOfOrNull { it.lastReadTime } ?: 0L

        val finishedBooks = uniqueBooks.filter { BookReadingStatus.isFinished(it) }
        val usingColdStartAnchors = finishedBooks.isEmpty()

        val anchors: List<Pair<BookEntity, Float>> = if (!usingColdStartAnchors) {
            val maxFinishTime = finishedBooks.maxOfOrNull { it.lastReadTime } ?: 0L
            val minFinishTime = finishedBooks.minOfOrNull { it.lastReadTime } ?: 0L
            val timeSpan = (maxFinishTime - minFinishTime).coerceAtLeast(1L)

            finishedBooks.map { book ->
                val favBoost = if (book.isFavorite) 1.45f else 1.0f
                val recencyBoost = if (book.lastReadTime > 0L && maxFinishTime > minFinishTime) {
                    0.90f + 0.30f * ((book.lastReadTime - minFinishTime).toFloat() / timeSpan.toFloat())
                } else {
                    1.0f
                }
                val notesCount = notesCountByBookId[book.sha1] ?: 0
                val notesBoost = min(0.45f, notesCount * 0.12f)

                val durationSec = signals.durationSecBySha1[book.sha1] ?: 0
                val durationFactor = when {
                    durationSec >= 300 -> 1.0f + min(0.40f, (durationSec / 60f) / 150f * 0.40f)
                    durationSec in 1..45 && book.totalCharacters > 60_000 -> 0.78f
                    else -> 1.0f
                }
                book to ((favBoost * recencyBoost * durationFactor) + notesBoost)
            }
        } else {
            uniqueBooks
                .filter {
                    !BookReadingStatus.isFinished(it) &&
                        (it.isFavorite || BookReadingStatus.progressPercentFloat(it) >= BookRecommendationEngine.LIGHTLY_STARTED_MAX_PERCENT)
                }
                .map { book ->
                    val notesCount = notesCountByBookId[book.sha1] ?: 0
                    val durationSec = signals.durationSecBySha1[book.sha1] ?: 0
                    val base = when {
                        book.isFavorite && BookReadingStatus.progressPercentFloat(book) >= BookRecommendationEngine.LIGHTLY_STARTED_MAX_PERCENT -> 0.85f
                        book.isFavorite -> 0.70f
                        else -> 0.55f
                    }
                    val depthBonus = min(0.25f, notesCount * 0.08f) +
                        if (durationSec >= 600) 0.15f else 0f
                    book to (base + depthBonus)
                }
        }

        // Неявные негативные якоря — книги, начатые и брошенные без возврата > 21 дня
        val abandonedAnchors = uniqueBooks.filter { BookRecommendationEngine.isAbandonedBook(it, newestReadTimeMs, nowMs) }
        val abandonedSha1s = abandonedAnchors.mapTo(HashSet()) { it.sha1 }

        val profile = buildTasteProfileInternal(
            anchors = anchors,
            abandonedAnchors = abandonedAnchors,
            tokenCache = tokenCache,
            idfByTerm = idfByTerm,
            usingColdStartAnchors = usingColdStartAnchors
        )

        val anchorSha1s = anchors.mapTo(HashSet()) { it.first.sha1 }
        val anchorDedupKeys = anchors.mapTo(HashSet()) { RecommendationTextAndTfIdfHelper.normalizeBookIdentity(it.first) }

        val seriesStates = RecommendationSeriesHelper.buildSeriesLibraryStates(uniqueBooks)

        val candidates = uniqueBooks.filter { book ->
            BookRecommendationEngine.isEligibleCandidate(book) &&
                book.sha1 !in anchorSha1s &&
                RecommendationTextAndTfIdfHelper.normalizeBookIdentity(book) !in anchorDedupKeys &&
                RecommendationSeriesHelper.isSeriesProgressionEligible(book, seriesStates, profile)
        }
        if (candidates.isEmpty()) return BookRecommendationEngine.RecommendationSnapshot.EMPTY

        val newestAdded = candidates.maxOfOrNull { it.dateAdded } ?: 0L
        val oldestAdded = candidates.minOfOrNull { it.dateAdded } ?: 0L
        val addedSpan = (newestAdded - oldestAdded).coerceAtLeast(1L)

        val scoredCandidates = candidates.map { candidate ->
            scoreLocalCandidate(
                candidate = candidate,
                profile = profile,
                seriesStates = seriesStates,
                tokenCache = tokenCache,
                idfByTerm = idfByTerm,
                abandonedSha1s = abandonedSha1s,
                signals = signals,
                usingColdStartAnchors = usingColdStartAnchors,
                newestAdded = newestAdded,
                oldestAdded = oldestAdded,
                addedSpan = addedSpan
            )
        }

        val sortedAll = scoredCandidates.sortedWith(
            compareByDescending<ScoredCandidate> { it.matchedTaste }
                .thenByDescending { it.score }
                .thenByDescending { it.book.dateAdded }
                .thenBy { it.book.title.lowercase(Locale.ROOT) }
        )

        val targetCount = min(BookRecommendationEngine.TARGET_MAX_RECOMMENDED, sortedAll.size)
        val drawerPicks = selectDiversifiedTop(sortedAll, targetCount)

        val matchedOrderBySha1 = LinkedHashMap<String, Int>()
        drawerPicks.forEachIndexed { index, book ->
            matchedOrderBySha1[book.sha1] = index
        }

        val topExposed = drawerPicks
            .asSequence()
            .filter { !BookReadingStatus.hasStartedReading(it) }
            .take(10)
            .map { it.sha1 }
            .toList()

        return BookRecommendationEngine.RecommendationSnapshot(
            drawerRecommendations = drawerPicks,
            matchedOrderBySha1 = matchedOrderBySha1,
            topExposedSha1s = topExposed
        )
    }

    private fun scoreLocalCandidate(
        candidate: BookEntity,
        profile: BookRecommendationEngine.TasteProfile,
        seriesStates: Map<String, BookRecommendationEngine.SeriesLibraryState>,
        tokenCache: Map<String, Map<String, Int>>,
        idfByTerm: Map<String, Float>,
        abandonedSha1s: Set<String>,
        signals: RecommendationSignalStore.SignalSnapshot,
        usingColdStartAnchors: Boolean,
        newestAdded: Long,
        oldestAdded: Long,
        addedSpan: Long
    ): ScoredCandidate {
        val candAuthors = RecommendationTextAndTfIdfHelper.extractNormalizedAuthors(candidate.author)
        val candSeriesInfo = RecommendationSeriesHelper.resolveSeriesInfo(candidate)
        val candSeries = candSeriesInfo?.normalizedSeries
        val candSeriesIdx = candSeriesInfo?.seriesIndex
        val candCategory = candidate.category.trim().lowercase(Locale.ROOT)
        val candLang = RecommendationTextAndTfIdfHelper.resolveBookLanguage(candidate)

        var authorScore = 0f
        for (normAuthor in candAuthors) {
            val exactWeight = profile.authorWeights[normAuthor] ?: 0f
            if (exactWeight > 0f) {
                authorScore = maxOf(authorScore, 2.8f + min(1.4f, exactWeight * 0.55f))
            } else if (exactWeight < 0f) {
                authorScore = minOf(authorScore, maxOf(-1.6f, exactWeight * 1.4f))
            } else {
                val surname = RecommendationTextAndTfIdfHelper.extractSurnameToken(normAuthor)
                val surnameWeight = if (surname != null) profile.authorLastNames[surname] ?: 0f else 0f
                if (surnameWeight > 0f) {
                    authorScore = maxOf(authorScore, 1.5f + min(0.8f, surnameWeight * 0.4f))
                }
            }
        }

        var annotationScore = 0f
        if (profile.tasteVector.isNotEmpty()) {
            val candTf = tokenCache[candidate.sha1].orEmpty()
            if (candTf.isNotEmpty()) {
                val candVec = RecommendationTextAndTfIdfHelper.buildNormalizedTfIdfVector(candTf, idfByTerm)
                val (cos, overlapCount) = RecommendationTextAndTfIdfHelper.cosineSimilarityWithOverlap(profile.tasteVector, candVec)
                if (overlapCount >= 2 || cos >= 0.08f) {
                    annotationScore = cos * 4.8f
                }
            }
        }

        var seriesScore = 0f
        if (candSeries != null) {
            val state = seriesStates[candSeries]
            if (state == null || !state.hasAnyReadOrActive) {
                // Первая книга новой серии любимого автора
                if (candSeriesIdx == null || candSeriesIdx <= 1) {
                    if (profile.authorWeights.any { it.value > 0f }) {
                        seriesScore = 1.8f
                    }
                }
            }
        }

        val categoryScore = if (candCategory !in GENERIC_CATEGORIES && profile.categoryWeights.containsKey(candCategory)) {
            0.45f
        } else {
            0f
        }

        // Язык и привычный объём книги
        val languageAdj = when {
            profile.languageWeights.isEmpty() || candLang == null -> 0f
            profile.languageWeights.containsKey(candLang) -> 0.45f
            profile.languageWeights.values.sum() >= 2.0f -> -1.35f
            else -> -0.35f
        }

        val lengthAdj = RecommendationTextAndTfIdfHelper.computeLengthAdjustment(
            candidate.totalCharacters,
            profile.medianPreferredChars
        )

        val matchScore = authorScore + annotationScore + seriesScore + categoryScore + languageAdj + lengthAdj
        val signalScale = if (usingColdStartAnchors) 0.72f else 1.0f
        val scaledMatchScore = matchScore * signalScale

        // Автоматические штрафы: брошенная книга или долго игнорируемая рекомендация
        val abandonedPenalty = if (candidate.sha1 in abandonedSha1s) -2.6f else 0f
        val staleIgnoredPenalty = -(signals.stalePenaltyBySha1[candidate.sha1] ?: 0f)

        val hasRichDesc = (tokenCache[candidate.sha1]?.size ?: 0) >= 5
        val qualityTieBreaker =
            (if (hasRichDesc) 0.14f else 0f) +
                (if (!candidate.coverPath.isNullOrBlank()) 0.06f else 0f) +
                (if (candidate.isFavorite) 0.18f else 0f) +
                (if (candidate.isWantToRead) 0.12f else 0f) +
                (if (newestAdded > oldestAdded) {
                    0.08f * ((candidate.dateAdded - oldestAdded).toFloat() / addedSpan.toFloat())
                } else 0f)

        val netMatch = scaledMatchScore + abandonedPenalty + staleIgnoredPenalty
        val matchedTaste = profile.hasStrongAnchors && netMatch >= MIN_MATCH_SCORE_FOR_BUBBLE
        val totalScore = netMatch + qualityTieBreaker

        return ScoredCandidate(
            book = candidate,
            score = totalScore,
            matchedTaste = matchedTaste,
            normalizedAuthors = candAuthors,
            normalizedSeries = candSeries
        )
    }

    fun buildTasteProfile(
        allBooks: List<BookEntity>,
        notesCountByBookId: Map<String, Int> = emptyMap(),
        signals: RecommendationSignalStore.SignalSnapshot = RecommendationSignalStore.SignalSnapshot.EMPTY,
        nowMs: Long = System.currentTimeMillis()
    ): BookRecommendationEngine.TasteProfile {
        val uniqueBooks = allBooks.distinctBy { it.sha1 }
        val tokenCache = HashMap<String, Map<String, Int>>(uniqueBooks.size)
        val idfByTerm = RecommendationTextAndTfIdfHelper.buildIdfMap(uniqueBooks, tokenCache)
        val newestReadTimeMs = uniqueBooks.maxOfOrNull { it.lastReadTime } ?: 0L
        val finishedBooks = uniqueBooks.filter { BookReadingStatus.isFinished(it) }
        val usingColdStart = finishedBooks.isEmpty()

        val anchors = if (!usingColdStart) {
            finishedBooks.map { book ->
                val fav = if (book.isFavorite) 1.45f else 1.0f
                val notes = min(0.45f, (notesCountByBookId[book.sha1] ?: 0) * 0.12f)
                val sec = signals.durationSecBySha1[book.sha1] ?: 0
                val dur = if (sec >= 300) 1.0f + min(0.40f, (sec / 60f) / 150f * 0.40f) else 1.0f
                book to (fav * dur + notes)
            }
        } else {
            uniqueBooks
                .filter {
                    !BookReadingStatus.isFinished(it) &&
                        (it.isFavorite || BookReadingStatus.progressPercentFloat(it) >= BookRecommendationEngine.LIGHTLY_STARTED_MAX_PERCENT)
                }
                .map { it to if (it.isFavorite) 0.75f else 0.55f }
        }
        val abandoned = uniqueBooks.filter { BookRecommendationEngine.isAbandonedBook(it, newestReadTimeMs, nowMs) }
        return buildTasteProfileInternal(anchors, abandoned, tokenCache, idfByTerm, usingColdStart)
    }

    private fun buildTasteProfileInternal(
        anchors: List<Pair<BookEntity, Float>>,
        abandonedAnchors: List<BookEntity>,
        tokenCache: Map<String, Map<String, Int>>,
        idfByTerm: Map<String, Float>,
        usingColdStartAnchors: Boolean
    ): BookRecommendationEngine.TasteProfile {
        val authorWeights = HashMap<String, Float>()
        val authorLastNames = HashMap<String, Float>()
        val seriesWeights = HashMap<String, Float>()
        val maxFinishedSeriesIndex = HashMap<String, Int>()
        val categoryWeights = HashMap<String, Float>()
        val languageWeights = HashMap<String, Float>()
        val tasteVectorRaw = HashMap<String, Float>()
        val charLengths = ArrayList<Double>()

        for ((anchor, weight) in anchors) {
            for (normAuthor in RecommendationTextAndTfIdfHelper.extractNormalizedAuthors(anchor.author)) {
                authorWeights[normAuthor] = (authorWeights[normAuthor] ?: 0f) + weight
                RecommendationTextAndTfIdfHelper.extractSurnameToken(normAuthor)?.let { surname ->
                    authorLastNames[surname] = maxOf(authorLastNames[surname] ?: 0f, weight * 0.72f)
                }
            }

            val seriesInfo = RecommendationSeriesHelper.resolveSeriesInfo(anchor)
            if (seriesInfo != null) {
                val normSeries = seriesInfo.normalizedSeries
                seriesWeights[normSeries] = (seriesWeights[normSeries] ?: 0f) + weight
                seriesInfo.seriesIndex?.let { idx ->
                    maxFinishedSeriesIndex[normSeries] = maxOf(maxFinishedSeriesIndex[normSeries] ?: 0, idx)
                }
            }

            val normCategory = anchor.category.trim().lowercase(Locale.ROOT)
            if (normCategory !in GENERIC_CATEGORIES) {
                categoryWeights[normCategory] = (categoryWeights[normCategory] ?: 0f) + weight
            }

            RecommendationTextAndTfIdfHelper.resolveBookLanguage(anchor)?.let { lang ->
                languageWeights[lang] = (languageWeights[lang] ?: 0f) + weight
            }

            if (anchor.totalCharacters > 10_000) {
                charLengths.add(anchor.totalCharacters.toDouble())
            }

            val tf = tokenCache[anchor.sha1].orEmpty()
            if (tf.isNotEmpty()) {
                val anchorVec = RecommendationTextAndTfIdfHelper.buildNormalizedTfIdfVector(tf, idfByTerm)
                for ((term, value) in anchorVec) {
                    tasteVectorRaw[term] = (tasteVectorRaw[term] ?: 0f) + value * weight
                }
            }
        }

        // Ослабляем вкус по брошенным книгам, если автор/темы не защищены прочитанными книгами
        for (abandoned in abandonedAnchors) {
            for (normAuthor in RecommendationTextAndTfIdfHelper.extractNormalizedAuthors(abandoned.author)) {
                val current = authorWeights[normAuthor] ?: 0f
                if (current <= 0f) {
                    authorWeights[normAuthor] = current - 0.75f
                }
            }
            val tf = tokenCache[abandoned.sha1].orEmpty()
            if (tf.isNotEmpty()) {
                val vec = RecommendationTextAndTfIdfHelper.buildNormalizedTfIdfVector(tf, idfByTerm)
                for ((term, value) in vec) {
                    val prev = tasteVectorRaw[term] ?: 0f
                    tasteVectorRaw[term] = prev - value * 0.35f
                }
            }
        }

        // Обнуляем отрицательные веса в векторе аннотации, сохраняя положительное ядро вкуса
        val positiveTasteRaw = tasteVectorRaw.filterValues { it > 0f }
        val tasteVector = RecommendationTextAndTfIdfHelper.normalizeVector(positiveTasteRaw)

        val medianChars = if (charLengths.size >= 2) {
            val sorted = charLengths.sorted()
            sorted[sorted.size / 2]
        } else null

        return BookRecommendationEngine.TasteProfile(
            authorWeights = authorWeights,
            authorLastNames = authorLastNames,
            seriesWeights = seriesWeights,
            maxFinishedSeriesIndex = maxFinishedSeriesIndex,
            categoryWeights = categoryWeights,
            languageWeights = languageWeights,
            tasteVector = tasteVector,
            idfByTerm = idfByTerm,
            medianPreferredChars = medianChars,
            hasStrongAnchors = anchors.isNotEmpty(),
            usingColdStartAnchors = usingColdStartAnchors
        )
    }

    fun scoreExternalCandidate(
        profile: BookRecommendationEngine.TasteProfile,
        title: String,
        authors: String,
        summary: String
    ): Float {
        if (!profile.hasStrongAnchors) return 0f

        // Строгая проверка серий:
        // 1. Не предлагать то, что пользователь и так читает (серии, которые начаты или прочитаны)
        // 2. Строго первая книга новой серии (том 1 или 0)
        val extractedSeries = SeriesRecognitionEngine.extractSeries(title)
        val volNum = RecommendationSeriesHelper.extractVolumeNumber(title) ?: extractedSeries?.seriesIndex?.toInt()
        val seriesName = extractedSeries?.seriesName?.lowercase(Locale.ROOT)?.replace('ё', 'е')?.trim()

        if (seriesName != null) {
            // Если серия уже начата или прочитана — строго исключаем
            if (profile.maxFinishedSeriesIndex.containsKey(seriesName) || profile.seriesWeights.containsKey(seriesName)) {
                return 0f
            }
            // Для новой серии — строго только том 1 или 0
            if (volNum != null && volNum > 1) {
                return 0f
            }
        } else {
            // Если серия не определена, но в названии книги указан том > 1 (например, "Том 6")
            if (volNum != null && volNum > 1) {
                return 0f
            }
        }

        var score = 0f

        for (normAuthor in RecommendationTextAndTfIdfHelper.extractNormalizedAuthors(authors)) {
            val exactWeight = profile.authorWeights[normAuthor] ?: 0f
            if (exactWeight > 0f) {
                score = maxOf(score, 2.8f + min(1.4f, exactWeight * 0.55f))
            } else if (exactWeight < 0f) {
                score = minOf(score, maxOf(-1.6f, exactWeight * 1.4f))
            } else {
                val surname = RecommendationTextAndTfIdfHelper.extractSurnameToken(normAuthor)
                val surnameWeight = if (surname != null) profile.authorLastNames[surname] ?: 0f else 0f
                if (surnameWeight > 0f) {
                    score = maxOf(score, 1.4f + min(0.7f, surnameWeight * 0.35f))
                }
            }
        }

        val combinedText = "$title $summary"
        if (profile.tasteVector.isNotEmpty() && summary.isNotBlank()) {
            val tf = RecommendationTextAndTfIdfHelper.tokenizePlainText(combinedText)
            if (tf.isNotEmpty()) {
                val vec = RecommendationTextAndTfIdfHelper.buildNormalizedTfIdfVector(tf, profile.idfByTerm)
                val (cos, overlap) = RecommendationTextAndTfIdfHelper.cosineSimilarityWithOverlap(profile.tasteVector, vec)
                if (overlap >= 2 || cos >= 0.08f) {
                    score += cos * 4.5f
                }
            }
        }

        val extLang = RecommendationTextAndTfIdfHelper.inferLanguageFromText("$title $summary")
        if (extLang != null && profile.languageWeights.isNotEmpty()) {
            if (profile.languageWeights.containsKey(extLang)) {
                score += 0.35f
            } else if (profile.languageWeights.values.sum() >= 2.0f) {
                score -= 1.35f
            }
        }

        return if (profile.usingColdStartAnchors) score * 0.72f else score
    }

    fun topPreferredAuthors(allBooks: List<BookEntity>, limit: Int = 4): List<String> {
        val scores = HashMap<String, Float>()
        val display = HashMap<String, String>()
        for (book in allBooks) {
            if (!BookReadingStatus.isFinished(book) && !book.isFavorite) continue
            val raw = book.author?.trim().orEmpty()
            if (raw.isEmpty() || BookDeduplicator.isUnknownAuthor(raw)) continue
            val key = raw.lowercase(Locale.ROOT)
            val w = if (BookReadingStatus.isFinished(book)) 1.0f else 0.6f
            val fav = if (book.isFavorite) 1.5f else 1.0f
            scores[key] = (scores[key] ?: 0f) + w * fav
            display.putIfAbsent(key, raw)
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .mapNotNull { display[it.key] }
    }

    fun prioritizeLibraryBooks(
        books: List<BookEntity>,
        snapshot: BookRecommendationEngine.RecommendationSnapshot
    ): List<BookEntity> {
        if (books.size <= 1 || snapshot.matchedOrderBySha1.isEmpty()) return books

        val matched = ArrayList<Pair<Int, BookEntity>>()
        val rest = ArrayList<BookEntity>(books.size)

        for (book in books) {
            val rank = snapshot.matchedOrderBySha1[book.sha1]
            if (rank != null && BookRecommendationEngine.isEligibleCandidate(book)) {
                matched.add(rank to book)
            } else {
                rest.add(book)
            }
        }

        if (matched.isEmpty()) return books
        matched.sortBy { it.first }

        val result = ArrayList<BookEntity>(books.size)
        for (pair in matched) {
            result.add(pair.second)
        }
        result.addAll(rest)
        return result
    }

    private fun selectDiversifiedTop(
        sortedCandidates: List<ScoredCandidate>,
        limit: Int
    ): List<BookEntity> {
        val targetLimit = min(BookRecommendationEngine.TARGET_MAX_RECOMMENDED, limit)
        if (sortedCandidates.size <= targetLimit) {
            return sortedCandidates.map { it.book }
        }

        val picked = ArrayList<BookEntity>(targetLimit)
        val pickedSha1 = HashSet<String>(targetLimit)
        val authorCounts = HashMap<String, Int>()
        val seriesCounts = HashMap<String, Int>()
        val deferred = ArrayList<ScoredCandidate>()

        // Pass 1: Strict author diversity (max 2 per author in top 15, max 3 in total top 30)
        // and STRICT series diversity: max 1 book per series!
        for (item in sortedCandidates) {
            if (picked.size >= targetLimit) break
            val currentMaxPerAuthor = if (picked.size < 15) 2 else 3
            val authorExceeded = item.normalizedAuthors.any { (authorCounts[it] ?: 0) >= currentMaxPerAuthor }
            val seriesExceeded = item.normalizedSeries != null && (seriesCounts[item.normalizedSeries] ?: 0) >= 1

            if (!authorExceeded && !seriesExceeded) {
                picked.add(item.book)
                pickedSha1.add(item.book.sha1)
                item.normalizedAuthors.forEach { a -> authorCounts[a] = (authorCounts[a] ?: 0) + 1 }
                item.normalizedSeries?.let { s -> seriesCounts[s] = (seriesCounts[s] ?: 0) + 1 }
            } else {
                deferred.add(item)
            }
        }

        // Pass 2: Fill remaining slots from deferred if needed (relaxed author constraint max 4, series max 1)
        if (picked.size < targetLimit) {
            for (item in deferred) {
                if (picked.size >= targetLimit) break
                val authorExceeded = item.normalizedAuthors.any { (authorCounts[it] ?: 0) >= 4 }
                val seriesExceeded = item.normalizedSeries != null && (seriesCounts[item.normalizedSeries] ?: 0) >= 1
                if (!authorExceeded && !seriesExceeded && pickedSha1.add(item.book.sha1)) {
                    picked.add(item.book)
                    item.normalizedAuthors.forEach { a -> authorCounts[a] = (authorCounts[a] ?: 0) + 1 }
                    item.normalizedSeries?.let { s -> seriesCounts[s] = (seriesCounts[s] ?: 0) + 1 }
                }
            }
        }

        // Pass 3: Ultimate fallback to ensure exactly targetLimit (e.g. 30) if pool is large enough
        if (picked.size < targetLimit) {
            for (item in sortedCandidates) {
                if (picked.size >= targetLimit) break
                if (pickedSha1.add(item.book.sha1)) {
                    picked.add(item.book)
                }
            }
        }

        return picked.take(targetLimit)
    }
}
