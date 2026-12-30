package com.nightread.app.data

/**
 * Локальный алгоритмический рекомендательный движок NightRead.
 *
 * Строит профиль вкуса без единого вопроса пользователю:
 * - опора на прочитанные книги (вес усиливается заметками, цитатами, долгим чтением и избранным);
 * - анализ авторов, серий, категорий и TF-IDF схожести аннотаций;
 * - автоматический анти-рейтинг «брошенных» (>21 дня без возврата) и долго игнорируемых рекомендаций;
 * - автоподстройка под привычный язык и объём книг.
 */
object BookRecommendationEngine {

    const val TARGET_MIN_RECOMMENDED = 20
    const val TARGET_MAX_RECOMMENDED = 30
    const val LIGHTLY_STARTED_MAX_PERCENT = 15f
    private const val ABANDONED_DAYS_MS = 21L * 24L * 60L * 60L * 1000L
    private const val RECENT_ACTIVITY_GAP_MS = 10L * 24L * 60L * 60L * 1000L

    data class RecommendationSnapshot(
        val drawerRecommendations: List<BookEntity>,
        val matchedOrderBySha1: Map<String, Int>,
        val topExposedSha1s: List<String> = emptyList()
    ) {
        companion object {
            val EMPTY = RecommendationSnapshot(emptyList(), emptyMap(), emptyList())
        }
    }

    data class TasteProfile(
        val authorWeights: Map<String, Float>,
        val authorLastNames: Map<String, Float>,
        val seriesWeights: Map<String, Float>,
        val maxFinishedSeriesIndex: Map<String, Int>,
        val categoryWeights: Map<String, Float>,
        val languageWeights: Map<String, Float>,
        val tasteVector: Map<String, Float>,
        val idfByTerm: Map<String, Float>,
        val medianPreferredChars: Double?,
        val hasStrongAnchors: Boolean,
        val usingColdStartAnchors: Boolean
    )

    data class SeriesContinuationTarget(
        val seriesName: String,
        val nextSeriesIndex: Int?,
        val authorHint: String?,
        val sourceProgressPercent: Float
    )

    data class ResolvedSeriesInfo(
        val normalizedSeries: String,
        val seriesIndex: Int?
    )

    data class SeriesLibraryState(
        val normalizedSeries: String,
        val maxReadOrActiveIndex: Int?,
        val hasAnyReadOrActive: Boolean,
        val minAvailableIndex: Int?,
        val hasFirstVolume: Boolean = false
    )

    fun isEligibleCandidate(book: BookEntity): Boolean {
        if (BookReadingStatus.isFinished(book)) return false
        if (BookReadingStatus.hasStartedReading(book)) return false
        return book.currentProgressChar == 0 && book.currentPageIndex == 0
    }

    fun isAbandonedBook(
        book: BookEntity,
        newestReadTimeMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (BookReadingStatus.isFinished(book)) return false
        if (!BookReadingStatus.hasStartedReading(book)) return false
        if (BookReadingStatus.progressPercentFloat(book) >= LIGHTLY_STARTED_MAX_PERCENT) return false
        if (book.lastReadTime <= 0L) return false
        val ageMs = nowMs - book.lastReadTime
        val userReadOtherMoreRecently = newestReadTimeMs - book.lastReadTime >= RECENT_ACTIVITY_GAP_MS
        return ageMs >= ABANDONED_DAYS_MS && userReadOtherMoreRecently
    }

    fun extractVolumeNumber(text: String): Int? =
        RecommendationSeriesHelper.extractVolumeNumber(text)

    fun resolveSeriesInfo(book: BookEntity): ResolvedSeriesInfo? =
        RecommendationSeriesHelper.resolveSeriesInfo(book)

    fun buildSeriesLibraryStates(allBooks: List<BookEntity>): Map<String, SeriesLibraryState> =
        RecommendationSeriesHelper.buildSeriesLibraryStates(allBooks)

    fun isSeriesProgressionEligible(
        candidate: BookEntity,
        seriesStates: Map<String, SeriesLibraryState>,
        profile: TasteProfile? = null
    ): Boolean = RecommendationSeriesHelper.isSeriesProgressionEligible(candidate, seriesStates, profile)

    fun buildSnapshot(
        allBooks: List<BookEntity>,
        notesCountByBookId: Map<String, Int> = emptyMap(),
        signals: RecommendationSignalStore.SignalSnapshot = RecommendationSignalStore.SignalSnapshot.EMPTY,
        nowMs: Long = System.currentTimeMillis()
    ): RecommendationSnapshot = RecommendationProfileAndScoringHelper.buildSnapshot(
        allBooks = allBooks,
        notesCountByBookId = notesCountByBookId,
        signals = signals,
        nowMs = nowMs
    )

    /**
     * Строит профиль вкуса для фонового подбора книг из OPDS и облака.
     */
    fun buildTasteProfile(
        allBooks: List<BookEntity>,
        notesCountByBookId: Map<String, Int> = emptyMap(),
        signals: RecommendationSignalStore.SignalSnapshot = RecommendationSignalStore.SignalSnapshot.EMPTY,
        nowMs: Long = System.currentTimeMillis()
    ): TasteProfile = RecommendationProfileAndScoringHelper.buildTasteProfile(
        allBooks = allBooks,
        notesCountByBookId = notesCountByBookId,
        signals = signals,
        nowMs = nowMs
    )

    /**
     * Оценивает удалённую книгу (OPDS) по совпадению автора, аннотации и языка без участия пользователя.
     */
    fun scoreExternalCandidate(
        profile: TasteProfile,
        title: String,
        authors: String,
        summary: String
    ): Float = RecommendationProfileAndScoringHelper.scoreExternalCandidate(
        profile = profile,
        title = title,
        authors = authors,
        summary = summary
    )

    /**
     * Определяет серии, где пользователь завершает (≥80%) или уже закончил том,
     * а следующий том отсутствует в локальной библиотеке.
     */
    fun findMissingNextSeriesTargets(allBooks: List<BookEntity>): List<SeriesContinuationTarget> =
        RecommendationSeriesHelper.findMissingNextSeriesTargets(allBooks)

    fun topPreferredAuthors(allBooks: List<BookEntity>, limit: Int = 4): List<String> =
        RecommendationProfileAndScoringHelper.topPreferredAuthors(allBooks, limit)

    /**
     * Перемещает подходящие по рекомендациям книги наверх списка библиотеки без закрепления,
     * сохраняя исходный порядок сортировки для всех остальных книг.
     */
    fun prioritizeLibraryBooks(
        books: List<BookEntity>,
        snapshot: RecommendationSnapshot
    ): List<BookEntity> = RecommendationProfileAndScoringHelper.prioritizeLibraryBooks(books, snapshot)
}
