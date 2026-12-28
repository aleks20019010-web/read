package com.nightread.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingPositionPersistenceAndFontReflowTest {

    @Test
    fun readingPosition_savesAndRestoresAnchorSnippetSuccessfully() {
        val mainText = "Введение в историю книги. Глава первая рассказывает о старинных манускриптах и их удивительных свойствах."
        val charOffset = mainText.indexOf("старинных манускриптах")

        // 1. Extract snippet when exiting reader
        val snippet = ReadingPositionAnchorHelper.extractSnippet(mainText, charOffset, maxLength = 45)
        assertTrue(snippet.isNotBlank())
        assertTrue(snippet.contains("старинных"))

        // 2. Simulate saving to prefs / sync state via helper directly
        val sha1 = "abc123bookhash"
        val map = mutableMapOf<String, String>()
        val snippetKey = "book_anchor_snippet_$sha1"
        map[snippetKey] = snippet.take(80)

        val restoredSnippet = map[snippetKey] ?: ""
        assertEquals(snippet, restoredSnippet)

        // 3. Resolve offset in the main text on reentry
        val resolvedOffset = ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
            mainText = mainText,
            expectedOffset = charOffset,
            totalChars = mainText.length,
            anchorSnippet = restoredSnippet
        )
        assertEquals(charOffset, resolvedOffset)
    }

    @Test
    fun readingPosition_recoversPositionAfterFontOrStyleReflowChange() {
        val originalText = "<p>Первая глава.</p> <p>Главный герой путешествует по бескрайним просторам удивительного мира.</p> <p>Конец книги.</p>"
        val targetCharIndex = originalText.indexOf("путешествует по бескрайним")
        val anchor = ReadingPositionAnchorHelper.extractSnippet(originalText, targetCharIndex)

        // Simulate switching font family / style reflow which slightly shifts text character offsets or pagination wrapper markup
        val reflowedText = "<div><span>Первая глава.</span> <span>Главный герой путешествует по бескрайним просторам удивительного мира.</span> <span>Конец книги.</span></div>"
        val expectedScaledOffset = (targetCharIndex.toLong() * reflowedText.length / originalText.length).toInt()

        val recoveredOffset = ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
            mainText = reflowedText,
            expectedOffset = expectedScaledOffset,
            totalChars = originalText.length,
            anchorSnippet = anchor
        )

        val actualSubstring = reflowedText.substring(recoveredOffset, minOf(recoveredOffset + 25, reflowedText.length))
        assertTrue(actualSubstring.contains("путешествует"))
    }
}
