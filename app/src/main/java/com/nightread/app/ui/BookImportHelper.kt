package com.nightread.app.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookDeduplicationIndex
import com.nightread.app.data.BookDeduplicator
import com.nightread.app.scanner.LibraryScanner
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

internal object BookImportHelper {
    private const val TAG = "BookViewModel"

    private fun sanitizeBookExtension(displayName: String): String {
        val lower = displayName.trim().lowercase()
        return when {
            lower.endsWith(".fb2.zip") -> "fb2.zip"
            lower.endsWith(".fb3.zip") -> "fb3.zip"
            lower.contains(".") -> {
                val raw = lower.substringAfterLast(".").replace(Regex("[^a-z0-9]"), "")
                if (raw.isNotEmpty() && raw.length <= 8) raw else "fb2"
            }
            else -> "fb2"
        }
    }

    private fun cleanBookTitleFromName(displayName: String): String {
        val trimmed = displayName.trim()
        return when {
            trimmed.lowercase().endsWith(".fb2.zip") -> trimmed.dropLast(8)
            trimmed.lowercase().endsWith(".fb3.zip") -> trimmed.dropLast(8)
            trimmed.contains(".") -> trimmed.substringBeforeLast(".")
            else -> trimmed
        }.ifBlank { "Импортированная книга" }
    }

    private fun resolveDisplayName(contentResolver: ContentResolver, uri: Uri): String {
        var displayName = "imported_book"
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) {
                        val name = cursor.getString(nameIdx)
                        if (!name.isNullOrBlank()) {
                            displayName = name
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Could not get display name from URI", e)
        }
        return displayName
    }

    suspend fun importBooksFromUris(
        appContext: Context,
        database: AppDatabase,
        uris: List<Uri>
    ): Pair<Int, Int> {
        val bookDao = database.bookDao()
        var successCount = 0
        val total = uris.size
        val contentResolver = appContext.contentResolver
        val booksDir = File(appContext.filesDir, "books").apply { if (!exists()) mkdirs() }
        val scanner = LibraryScanner.getInstance(appContext, bookDao)
        val dedupIndex = BookDeduplicationIndex(
            try { bookDao.getAllBooksSync() } catch (_: Throwable) { emptyList() }
        )

        for (uri in uris) {
            var tempFile: File? = null
            try {
                val displayName = resolveDisplayName(contentResolver, uri)

                val ext = sanitizeBookExtension(displayName)
                if (ext == "txt") {
                    Log.d(TAG, "Skipping unsupported .txt file: $displayName")
                    continue
                }

                tempFile = File.createTempFile("import_", ".$ext", appContext.cacheDir)
                val inputStream = contentResolver.openInputStream(uri)
                if (inputStream != null) {
                    inputStream.use { input ->
                        tempFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                } else {
                    tempFile.delete()
                    continue
                }

                val parsedBook = scanner.processSingleFile(tempFile)
                if (parsedBook == null) {
                    Log.w(TAG, "Skipping unsupported or bookless file: $displayName")
                    tempFile.delete()
                    tempFile = null
                    continue
                }

                val bookTitle = if (parsedBook.title.isBlank() || parsedBook.title.startsWith("import_")) {
                    cleanBookTitleFromName(displayName)
                } else {
                    parsedBook.title
                }

                val candidateBook = parsedBook.copy(
                    title = bookTitle,
                    filePath = displayName
                )
                val duplicateMatch = dedupIndex.findDuplicate(candidateBook)
                if (duplicateMatch != null) {
                    val existingPath = duplicateMatch.existing.filePath
                    val existingFileExists = !existingPath.isNullOrBlank() && File(existingPath).exists()
                    if (existingFileExists) {
                        val merged = BookDeduplicator.mergeDuplicate(
                            duplicateMatch.existing,
                            candidateBook.copy(filePath = existingPath)
                        )
                        if (merged != duplicateMatch.existing) {
                            bookDao.updateBook(merged)
                            dedupIndex.addOrUpdate(merged)
                        }
                        tempFile.delete()
                        tempFile = null
                        Log.d(TAG, "Skipped duplicate URI import (${duplicateMatch.reason}): $bookTitle")
                        continue
                    }
                }

                val permanentFile = File(booksDir, "${parsedBook.sha1}.$ext")
                try {
                    tempFile.copyTo(permanentFile, overwrite = true)
                    tempFile.delete()
                } catch (e: Throwable) {
                    tempFile.renameTo(permanentFile)
                }
                tempFile = null

                val finalBook = parsedBook.copy(
                    filePath = permanentFile.absolutePath,
                    title = bookTitle
                )
                runCatching { database.deletedBookDao().deleteBySha1s(listOf(finalBook.sha1)) }
                if (duplicateMatch != null) {
                    val merged = BookDeduplicator.mergeDuplicate(duplicateMatch.existing, finalBook)
                    bookDao.updateBook(merged)
                    dedupIndex.addOrUpdate(merged)
                    successCount++
                } else {
                    bookDao.insertBook(finalBook)
                    dedupIndex.addOrUpdate(finalBook)
                    successCount++
                }
            } catch (e: CancellationException) {
                try { tempFile?.delete() } catch (_: Throwable) {}
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Error importing single URI: $uri", e)
                try { tempFile?.delete() } catch (_: Throwable) {}
            }
        }
        return successCount to total
    }

    suspend fun importBookFromUri(
        appContext: Context,
        database: AppDatabase,
        uri: Uri
    ): Pair<Boolean, String> {
        val bookDao = database.bookDao()
        var tempFile: File? = null
        return try {
            val contentResolver = appContext.contentResolver
            val booksDir = File(appContext.filesDir, "books").apply { if (!exists()) mkdirs() }

            val displayName = resolveDisplayName(contentResolver, uri)

            val ext = sanitizeBookExtension(displayName)
            if (ext == "txt") {
                return false to "Формат TXT не поддерживается библиотекой"
            }

            tempFile = File.createTempFile("import_", ".$ext", appContext.cacheDir)
            contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: throw IOException("Cannot open input stream for URI: $uri")

            val scanner = LibraryScanner.getInstance(appContext, bookDao)
            val parsedBook = scanner.processSingleFile(tempFile)
            if (parsedBook == null) {
                tempFile.delete()
                tempFile = null
                return false to "Файл не содержит поддерживаемую книгу (FB2, EPUB, FB3, MOBI)"
            }

            val bookTitle = if (parsedBook.title.isBlank() || parsedBook.title.startsWith("import_")) {
                cleanBookTitleFromName(displayName)
            } else {
                parsedBook.title
            }

            val candidateBook = parsedBook.copy(
                title = bookTitle,
                filePath = displayName
            )
            val existingBooks = try { bookDao.getAllBooksSync() } catch (_: Throwable) { emptyList() }
            val duplicateMatch = BookDeduplicator.findDuplicate(candidateBook, existingBooks)
            if (duplicateMatch != null) {
                val existingPath = duplicateMatch.existing.filePath
                val existingFileExists = !existingPath.isNullOrBlank() && File(existingPath).exists()
                if (existingFileExists) {
                    val merged = BookDeduplicator.mergeDuplicate(
                        duplicateMatch.existing,
                        candidateBook.copy(filePath = existingPath)
                    )
                    if (merged != duplicateMatch.existing) {
                        bookDao.updateBook(merged)
                    }
                    tempFile.delete()
                    tempFile = null
                    return false to "Книга уже есть в библиотеке"
                }
            }

            val permanentFile = File(booksDir, "${parsedBook.sha1}.$ext")
            try {
                tempFile.copyTo(permanentFile, overwrite = true)
                tempFile.delete()
            } catch (e: Throwable) {
                tempFile.renameTo(permanentFile)
            }
            tempFile = null

            val finalBook = parsedBook.copy(
                filePath = permanentFile.absolutePath,
                title = bookTitle
            )
            runCatching { database.deletedBookDao().deleteBySha1s(listOf(finalBook.sha1)) }
            val isNew = bookDao.importOrUpdateBookReturningIsNew(finalBook)
            if (isNew) {
                true to "Книга успешно добавлена"
            } else {
                true to "Книга обновлена в библиотеке"
            }
        } catch (e: CancellationException) {
            try { tempFile?.delete() } catch (_: Throwable) {}
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Error importing book from URI", e)
            try { tempFile?.delete() } catch (_: Throwable) {}
            false to (e.localizedMessage ?: "Ошибка импорта")
        }
    }
}
