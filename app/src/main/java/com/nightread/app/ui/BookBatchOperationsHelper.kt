package com.nightread.app.ui

import android.content.Context
import com.nightread.app.data.BookDao
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.data.LibraryFlagsSyncStore
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager

internal object BookBatchOperationsHelper {

    suspend fun applyShelfUpdates(
        appContext: Context,
        bookDao: BookDao,
        books: List<BookEntity>,
        shelvesToAdd: Set<String>,
        shelvesToRemove: Set<String>,
        favoriteOverride: Boolean?,
        wantToReadOverride: Boolean?
    ): Int {
        val updatedList = ArrayList<BookEntity>(books.size)
        val tagsChangedSha1s = ArrayList<String>(books.size)
        for (book in books.distinctBy { it.sha1 }) {
            var nextTags = book.tags
            for (shelf in shelvesToRemove) {
                nextTags = BookShelvesHelper.removeShelf(nextTags, shelf)
            }
            for (shelf in shelvesToAdd) {
                nextTags = BookShelvesHelper.addShelf(nextTags, shelf)
            }
            val nextFav = favoriteOverride ?: book.isFavorite
            val nextWant = wantToReadOverride ?: book.isWantToRead
            if (nextTags != book.tags) {
                tagsChangedSha1s.add(book.sha1)
            }
            if (nextTags != book.tags || nextFav != book.isFavorite || nextWant != book.isWantToRead) {
                updatedList.add(
                    book.copy(
                        tags = nextTags,
                        isFavorite = nextFav,
                        isWantToRead = nextWant
                    )
                )
            }
        }
        if (updatedList.isNotEmpty()) {
            updatedList.chunked(200).forEach { chunk ->
                bookDao.updateBooks(chunk)
            }
            if (favoriteOverride != null || wantToReadOverride != null) {
                LibraryFlagsSyncStore.recordBatchFlagChanges(
                    appContext,
                    updatedList.map { it.sha1 }
                )
            }
            if (tagsChangedSha1s.isNotEmpty()) {
                BookMetadataSyncStore.recordBatchTagsChanges(
                    appContext,
                    tagsChangedSha1s
                )
            }
        }
        return updatedList.size
    }

    suspend fun toggleFavorite(
        appContext: Context,
        bookDao: BookDao,
        unique: List<BookEntity>,
        targetState: Boolean
    ): Int {
        val changed = unique.filter { it.isFavorite != targetState }
            .map { it.copy(isFavorite = targetState) }
        if (changed.isNotEmpty()) {
            changed.chunked(200).forEach { bookDao.updateBooks(it) }
            LibraryFlagsSyncStore.recordBatchFlagChanges(
                appContext,
                changed.map { it.sha1 }
            )
        }
        return changed.size
    }

    suspend fun toggleWantToRead(
        appContext: Context,
        bookDao: BookDao,
        unique: List<BookEntity>,
        targetState: Boolean
    ): Int {
        val changed = unique.filter { it.isWantToRead != targetState }
            .map { it.copy(isWantToRead = targetState) }
        if (changed.isNotEmpty()) {
            changed.chunked(200).forEach { bookDao.updateBooks(it) }
            LibraryFlagsSyncStore.recordBatchFlagChanges(
                appContext,
                changed.map { it.sha1 }
            )
        }
        return changed.size
    }

    suspend fun setReadingStatus(
        appContext: Context,
        bookDao: BookDao,
        unique: List<BookEntity>,
        target: BookReadingStatus.ReadingCategory
    ): Int {
        val now = System.currentTimeMillis()
        val spEditor = appContext.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE).edit()
        val safeMgr = runCatching { SafeProgressManager.getInstance(appContext) }.getOrNull()
        val updatedList = ArrayList<BookEntity>(unique.size)

        for (book in unique) {
            val currentCat = BookReadingStatus.getCategory(book)
            if (currentCat == target) continue
            val updated = when (target) {
                BookReadingStatus.ReadingCategory.UNREAD -> {
                    spEditor
                        .remove("book_page_${book.sha1}")
                        .remove(SettingsManager.bookCharOffsetKey(book.sha1))
                        .remove("book_last_timestamp_${book.sha1}")
                    runCatching { safeMgr?.clearProgress(book.sha1) }
                    book.copy(
                        currentProgressChar = 0,
                        currentPageIndex = 0,
                        lastReadTime = 0L
                    )
                }
                BookReadingStatus.ReadingCategory.READING -> {
                    val safeTotal = maxOf(book.totalCharacters, 1000)
                    val newChar = if (currentCat == BookReadingStatus.ReadingCategory.FINISHED) {
                        (safeTotal / 2).coerceAtLeast(1)
                    } else {
                        maxOf(book.currentProgressChar, 1)
                    }
                    spEditor
                        .putInt("book_page_${book.sha1}", book.currentPageIndex)
                        .putInt(SettingsManager.bookCharOffsetKey(book.sha1), newChar)
                        .putLong("book_last_timestamp_${book.sha1}", now)
                    runCatching {
                        safeMgr?.saveProgressWithTimestamp(
                            bookId = book.sha1,
                            pageIndex = book.currentPageIndex,
                            totalPages = 0,
                            textOffset = newChar,
                            timestamp = now
                        )
                    }
                    book.copy(
                        totalCharacters = safeTotal,
                        currentProgressChar = newChar,
                        lastReadTime = now
                    )
                }
                BookReadingStatus.ReadingCategory.FINISHED -> {
                    val safeTotal = maxOf(book.totalCharacters, 1000)
                    spEditor
                        .putInt("book_page_${book.sha1}", book.currentPageIndex)
                        .putInt(SettingsManager.bookCharOffsetKey(book.sha1), safeTotal)
                        .putLong("book_last_timestamp_${book.sha1}", now)
                    runCatching {
                        safeMgr?.saveProgressWithTimestamp(
                            bookId = book.sha1,
                            pageIndex = book.currentPageIndex,
                            totalPages = 0,
                            textOffset = safeTotal,
                            timestamp = now
                        )
                    }
                    book.copy(
                        totalCharacters = safeTotal,
                        currentProgressChar = safeTotal,
                        lastReadTime = now
                    )
                }
            }
            updatedList.add(updated)
        }
        spEditor.apply()
        if (updatedList.isNotEmpty()) {
            updatedList.chunked(200).forEach { bookDao.updateBooks(it) }
        }
        return updatedList.size
    }
}
