package com.nightread.app.data

internal object TtsNavigationMath {
    data class ChapterJumpTarget(
        val segmentIndex: Int,
        val isChapterJump: Boolean
    )

    fun findChapterBucketForOffset(chapterEndOffsets: List<Int>, offset: Int): Int {
        if (chapterEndOffsets.isEmpty()) return 0
        for (i in chapterEndOffsets.indices) {
            if (offset < chapterEndOffsets[i]) return i
        }
        return chapterEndOffsets.size
    }

    fun isChapterBoundaryCrossed(
        chapterEndOffsets: List<Int>,
        segments: List<TtsSegment>,
        fromIdx: Int,
        toIdx: Int
    ): Boolean {
        if (chapterEndOffsets.size <= 1) return false
        val fromSeg = segments.getOrNull(fromIdx) ?: return false
        val toSeg = segments.getOrNull(toIdx) ?: return false
        return findChapterBucketForOffset(chapterEndOffsets, fromSeg.startOffset) !=
            findChapterBucketForOffset(chapterEndOffsets, toSeg.startOffset)
    }

    fun findSegmentIndexForOffset(segments: List<TtsSegment>, offset: Int): Int {
        if (segments.isEmpty()) return 0
        val idx = segments.indexOfFirst { it.endOffset > offset }
        return if (idx >= 0) idx else segments.lastIndex
    }

    fun resolveNextChapterOrBlock(
        segments: List<TtsSegment>,
        chapterStartOffsets: List<Int>,
        currentCharOffset: Int,
        currentSegmentIndex: Int
    ): ChapterJumpTarget? {
        if (segments.isEmpty()) return null
        val sortedStarts = chapterStartOffsets.filter { it >= 0 }.distinct().sorted()
        val nextChapterStart = if (sortedStarts.size > 1) {
            sortedStarts.firstOrNull { it > currentCharOffset + 60 }
        } else null
        return if (nextChapterStart != null) {
            ChapterJumpTarget(
                segmentIndex = findSegmentIndexForOffset(segments, nextChapterStart),
                isChapterJump = true
            )
        } else {
            ChapterJumpTarget(
                segmentIndex = (currentSegmentIndex + 10).coerceAtMost(segments.lastIndex),
                isChapterJump = false
            )
        }
    }

    fun resolvePreviousChapterOrBlock(
        segments: List<TtsSegment>,
        chapterStartOffsets: List<Int>,
        currentCharOffset: Int,
        currentSegmentIndex: Int
    ): ChapterJumpTarget? {
        if (segments.isEmpty()) return null
        val sortedStarts = chapterStartOffsets.filter { it >= 0 }.distinct().sorted()
        if (sortedStarts.size > 1) {
            val currentChIdx = sortedStarts.indexOfLast { it <= currentCharOffset + 30 }
            val targetStart = when {
                currentChIdx > 0 && currentCharOffset <= sortedStarts[currentChIdx] + 220 ->
                    sortedStarts[currentChIdx - 1]
                currentChIdx >= 0 -> sortedStarts[currentChIdx]
                else -> sortedStarts.first()
            }
            return ChapterJumpTarget(
                segmentIndex = findSegmentIndexForOffset(segments, targetStart),
                isChapterJump = true
            )
        }
        return ChapterJumpTarget(
            segmentIndex = (currentSegmentIndex - 10).coerceAtLeast(0),
            isChapterJump = false
        )
    }

    fun estimateRemainingMinutes(
        totalBookChars: Int,
        currentCharOffset: Int,
        speechRate: Float
    ): Int {
        if (totalBookChars <= 0) return 0
        val remainingChars = (totalBookChars - currentCharOffset).coerceAtLeast(0)
        if (remainingChars < 200) return 0
        val rate = speechRate.coerceIn(0.75f, 2.0f)
        val charsPerMinute = 950f * rate
        return kotlin.math.ceil((remainingChars / charsPerMinute).toDouble()).toInt().coerceAtLeast(1)
    }
}
