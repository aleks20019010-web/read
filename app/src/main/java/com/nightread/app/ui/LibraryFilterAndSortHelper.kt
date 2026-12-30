package com.nightread.app.ui

import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.BookRecommendationEngine
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.data.SettingsManager

/**
 * Чистые помощники фильтрации, сортировки и форматирования сообщений библиотеки.
 */
internal object LibraryFilterAndSortHelper {

    fun headerTitleFor(filterType: String): String {
        return when (filterType) {
            "reading" -> "Читаю"
            "read" -> "Прочитано"
            else -> "Библиотека"
        }
    }

    fun buildShelfFilters(
        filterType: String,
        availableCustomShelves: List<String>,
        allLabel: String
    ): List<Pair<String, String>> {
        if (filterType != "all") {
            return emptyList()
        }
        return buildList {
            add("__all__" to allLabel)
            availableCustomShelves.forEach { shelf ->
                add("shelf:$shelf" to shelf)
            }
        }
    }

    fun filterAndSortBooks(
        viewModel: BookViewModel,
        uniqueSearched: List<BookEntity>,
        sortOption: String,
        filterType: String,
        selectedShelfFilter: String,
        recommendationSnapshot: BookRecommendationEngine.RecommendationSnapshot
    ): List<BookEntity> {
        return when (filterType) {
            "reading" -> {
                val filtered = uniqueSearched.filter { BookReadingStatus.isReading(it) }
                if (sortOption == SettingsManager.SORT_RECOMMENDED) {
                    filtered.sortedWith(
                        compareByDescending<BookEntity> { it.lastReadTime }
                            .thenByDescending { it.dateAdded }
                            .thenBy { it.sha1 }
                    )
                } else {
                    viewModel.sortBooks(filtered, sortOption)
                }
            }
            "read" -> {
                val filtered = uniqueSearched.filter { BookReadingStatus.isFinished(it) }
                if (sortOption == SettingsManager.SORT_RECOMMENDED) {
                    filtered.sortedWith(
                        compareByDescending<BookEntity> { it.lastReadTime }
                            .thenByDescending { it.dateAdded }
                            .thenBy { it.sha1 }
                    )
                } else {
                    viewModel.sortBooks(filtered, sortOption)
                }
            }
            else -> {
                val shelfFiltered = when {
                    selectedShelfFilter.startsWith("shelf:") -> {
                        val shelfName = selectedShelfFilter.removePrefix("shelf:")
                        uniqueSearched.filter { BookShelvesHelper.hasShelf(it, shelfName) }
                    }
                    else -> uniqueSearched
                }
                val baseSorted = viewModel.sortBooks(shelfFiltered, sortOption)
                if (sortOption == SettingsManager.SORT_RECOMMENDED) {
                    BookRecommendationEngine.prioritizeLibraryBooks(baseSorted, recommendationSnapshot)
                } else {
                    baseSorted
                }
            }
        }
    }

    fun formatBatchDeleteToast(
        deleteFiles: Boolean,
        deletedFromLibrary: Int,
        deletedFiles: Int,
        failedFiles: Int
    ): String {
        return if (deleteFiles) {
            buildString {
                append("Удалено из библиотеки: $deletedFromLibrary")
                append(", файлов с устройства: $deletedFiles")
                if (failedFiles > 0) {
                    append(" (не удалось удалить файлов: $failedFiles)")
                }
            }
        } else {
            "Удалено из библиотеки: $deletedFromLibrary"
        }
    }
}
