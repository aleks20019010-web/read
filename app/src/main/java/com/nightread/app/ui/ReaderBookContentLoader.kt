package com.nightread.app.ui

import android.content.Context
import android.util.Log
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookFileResolver
import com.nightread.app.data.BookHtmlCleaner
import com.nightread.app.data.BookMediaHelper
import com.nightread.app.data.EpubIdentifierHelper
import com.nightread.app.data.ReaderDocumentCache
import com.nightread.app.service.EpubParser
import com.nightread.app.service.Fb2Parser
import com.nightread.app.service.Fb3Parser
import com.nightread.app.service.MobiParser
import com.nightread.app.util.AppScopes
import com.nightread.app.util.ArchiveSafetyLimits
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

/**
 * Результат загрузки содержимого книги для BookReaderActivity.
 */
internal sealed class LoadedBookResult {
    data class Success(
        val title: String,
        val author: String,
        val text: String,
        val notes: Map<String, String>
    ) : LoadedBookResult()

    data class Failure(
        val title: String,
        val author: String,
        val errorMessage: String
    ) : LoadedBookResult()

    data class NotFound(
        val toastMessage: String
    ) : LoadedBookResult()
}

/**
 * Загрузка, кэширование, распаковка архивов и декодирование текста книг для экрана чтения.
 */
internal object ReaderBookContentLoader {
    private const val TAG = "BookReaderActivity"

    private data class ZipReadResult(
        val content: String,
        val notes: Map<String, String> = emptyMap()
    )

    suspend fun loadBook(context: Context, sha1: String): LoadedBookResult {
        val appCtx = context.applicationContext
        val cacheDir = appCtx.cacheDir
        return try {
            val db = AppDatabase.getDatabase(appCtx)
            val book = db.bookDao().getBookBySha1(sha1)
                ?: return LoadedBookResult.NotFound("Книга не найдена, открываем библиотеку")

            val bookTitle = book.title ?: "Без названия"
            val authorName = book.author ?: ""

            val memCached = ReaderDocumentCache.getRawContent(sha1)
            if (!memCached.isNullOrEmpty()) {
                val cachedNotes = ReaderDocumentCache.getNotes(sha1)
                    ?: BookMediaHelper.loadNotes(appCtx, sha1)
                if (cachedNotes.isNotEmpty()) {
                    ReaderDocumentCache.putNotes(sha1, cachedNotes)
                }
                return LoadedBookResult.Success(
                    title = bookTitle,
                    author = authorName,
                    text = memCached,
                    notes = cachedNotes
                )
            }

            for (legacySuffix in BookHtmlCleaner.LEGACY_CACHE_SUFFIXES) {
                val legacyContentFile = File(cacheDir, "$sha1$legacySuffix")
                if (legacyContentFile.exists()) {
                    runCatching { legacyContentFile.delete() }
                }
            }
            val contentFile = File(cacheDir, "$sha1${BookHtmlCleaner.RICH_CACHE_SUFFIX}")
            val rawPath = book.filePath
            val quickFile = rawPath?.takeIf { it.isNotEmpty() && !it.startsWith("content://") }
                ?.let { File(it.removePrefix("file://")) }
            val diskFile = if (quickFile != null && quickFile.exists() && quickFile.length() > 0L) {
                quickFile
            } else {
                BookFileResolver.resolveBookFile(appCtx, book, db)
            }

            var cachedContent: String? = null
            if (contentFile.exists()) {
                val cached = try {
                    contentFile.readText()
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed to read cached content for $sha1", e)
                    ""
                }
                val diskLen = diskFile?.takeIf { it.exists() }?.length() ?: 0L
                val looksTruncated = diskLen > 8000L && cached.length < 1500 && !cached.contains("[CHAPTER]")
                val missingParagraphBreaks = cached.length > 2000 && !cached.contains("\n")
                val hasUnresolvedMarkers = cached.contains("[[NR_IMG:")
                if (cached.isBlank() || cached.contains("\ufffd") || cached.startsWith("[sGv") ||
                    looksTruncated || missingParagraphBreaks || hasUnresolvedMarkers
                ) {
                    contentFile.delete()
                } else {
                    cachedContent = cached
                }
            }

            var loadErrorMessage: String? = null
            var parsedText = ""
            var parsedNotesMap: Map<String, String> = emptyMap()
            var pendingCacheText: String? = null
            var pendingNotesToSave: Map<String, String>? = null

            if (cachedContent != null) {
                parsedText = cachedContent
                val diskNotes = BookMediaHelper.loadNotes(appCtx, sha1)
                parsedNotesMap = diskNotes
                if (diskNotes.isNotEmpty()) {
                    ReaderDocumentCache.putNotes(sha1, diskNotes)
                }
            }

            if (parsedText.isBlank()) {
                if (diskFile != null && diskFile.exists()) {
                    val mediaDir = BookMediaHelper.getMediaDir(appCtx, sha1)
                    val ext = diskFile.extension.lowercase()
                    val (rawText, parsedNotes) = when (ext) {
                        "fb3" -> {
                            val parsed = Fb3Parser.parseFb3(
                                file = diskFile,
                                defaultTitle = diskFile.nameWithoutExtension,
                                extractContent = true,
                                mediaDir = mediaDir
                            )
                            parsed.content to parsed.notes
                        }
                        "epub" -> {
                            val parsed = EpubParser.parseForReader(
                                file = diskFile,
                                defaultTitle = diskFile.nameWithoutExtension,
                                mediaDir = mediaDir
                            )
                            parsed.content to parsed.notes
                        }
                        "fb2" -> {
                            val parsed = Fb2Parser.parseFullFb2(diskFile, diskFile.nameWithoutExtension)
                            val imgIds = BookMediaHelper.collectFb2ImageIds(parsed.content)
                            val resolved = if (imgIds.isNotEmpty()) {
                                val idToUri = BookMediaHelper.extractFb2ImagesFromFile(diskFile, mediaDir, imgIds)
                                BookMediaHelper.resolveFb2ImagePlaceholders(parsed.content, idToUri)
                            } else {
                                parsed.content
                            }
                            resolved to parsed.notes
                        }
                        "mobi", "azw", "azw3" -> {
                            val parsed = MobiParser.parse(diskFile, diskFile.nameWithoutExtension)
                            parsed.content to parsed.notes
                        }
                        "zip", "fbz" -> {
                            val zipRes = readZipFile(cacheDir, diskFile, mediaDir)
                            zipRes.content to zipRes.notes
                        }
                        else -> {
                            val bytes = FileInputStream(diskFile).buffered().use { fis ->
                                ArchiveSafetyLimits.readBytesBounded(
                                    fis,
                                    ArchiveSafetyLimits.MAX_PLAIN_FILE_BYTES,
                                    throwOnOverflow = false
                                )
                            }
                            decodeBytesToString(bytes) to emptyMap()
                        }
                    }
                    val cleaned = BookHtmlCleaner.cleanHtmlContent(rawText)
                    if (cleaned.isNotBlank()) {
                        pendingCacheText = cleaned
                    }
                    parsedNotesMap = parsedNotes
                    pendingNotesToSave = parsedNotes
                    if (parsedNotes.isNotEmpty()) {
                        ReaderDocumentCache.putNotes(sha1, parsedNotes)
                    }
                    parsedText = cleaned
                    if (parsedText.isBlank()) {
                        loadErrorMessage = "Не удалось прочитать содержимое книги (файл пуст или повреждён)"
                    }
                } else {
                    loadErrorMessage = "Файл книги не найден на диске"
                }
            }

            if (loadErrorMessage == null && parsedText.isNotBlank()) {
                val dbAnnot = book.annotation
                if (!dbAnnot.isNullOrBlank() &&
                    !parsedText.take(4000).contains("[ANNOTATION]") &&
                    !parsedText.take(300).contains("Аннотация", ignoreCase = true)
                ) {
                    parsedText = "[ANNOTATION]\n$dbAnnot\n[/ANNOTATION]\n\n$parsedText"
                }
                ReaderDocumentCache.putRawContent(sha1, parsedText)
                if (pendingCacheText != null || pendingNotesToSave != null) {
                    val cacheToWrite = pendingCacheText
                    val notesToWrite = pendingNotesToSave
                    AppScopes.io.launch {
                        if (cacheToWrite != null) {
                            try {
                                val tmpFile = File(appCtx.cacheDir, "$sha1${BookHtmlCleaner.RICH_CACHE_SUFFIX}.tmp")
                                tmpFile.writeText(cacheToWrite)
                                if (!tmpFile.renameTo(contentFile)) {
                                    contentFile.writeText(cacheToWrite)
                                    tmpFile.delete()
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to write content cache for $sha1", e)
                            }
                        }
                        if (notesToWrite != null) {
                            try {
                                BookMediaHelper.saveNotes(appCtx, sha1, notesToWrite)
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to save notes cache for $sha1", e)
                            }
                        }
                    }
                }
                LoadedBookResult.Success(
                    title = bookTitle,
                    author = authorName,
                    text = parsedText,
                    notes = parsedNotesMap
                )
            } else {
                LoadedBookResult.Failure(
                    title = bookTitle,
                    author = authorName,
                    errorMessage = loadErrorMessage ?: "Не удалось открыть книгу"
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error loading book", e)
            LoadedBookResult.NotFound("Ошибка открытия книги, возвращаемся в библиотеку")
        }
    }

    private fun readZipFile(cacheDir: File, file: File, mediaDir: File): ZipReadResult {
        if (Fb3Parser.isFb3(file)) {
            val parsed = Fb3Parser.parseFb3(
                file = file,
                defaultTitle = file.nameWithoutExtension,
                extractContent = true,
                mediaDir = mediaDir
            )
            if (parsed.content.isNotBlank()) return ZipReadResult(parsed.content, parsed.notes)
        }
        if (EpubIdentifierHelper.isEpub(file)) {
            val parsed = EpubParser.parseForReader(
                file = file,
                defaultTitle = file.nameWithoutExtension,
                mediaDir = mediaDir
            )
            if (parsed.content.isNotBlank()) return ZipReadResult(parsed.content, parsed.notes)
        }
        try {
            FileInputStream(file).buffered().use { fis ->
                ZipInputStream(fis).use { zis ->
                    var entry = zis.nextEntry
                    var entryCount = 0
                    var fallbackContent: String? = null
                    while (entry != null && entryCount < ArchiveSafetyLimits.MAX_UNZIP_ENTRIES) {
                        entryCount++
                        val entryName = entry.name.replace("\\", "/").lowercase()
                        val fileName = entryName.substringAfterLast("/")
                        if (!entry.isDirectory && !entryName.contains("__macosx/") && !fileName.startsWith("._") && fileName != ".ds_store") {
                            try {
                                when {
                                    entryName.endsWith(".fb3") -> {
                                        val maxBytes = ArchiveSafetyLimits.MAX_INNER_BOOK_BYTES
                                        ArchiveSafetyLimits.checkZipEntryDeclaredSize(entry, maxBytes)
                                        val bytes = ArchiveSafetyLimits.readBytesBounded(
                                            zis,
                                            maxBytes.toInt(),
                                            throwOnOverflow = true
                                        )
                                        val parsed = Fb3Parser.parseBytes(
                                            bytes = bytes,
                                            defaultTitle = fileName.removeSuffix(".fb3"),
                                            extractContent = true,
                                            mediaDir = mediaDir
                                        )
                                        if (parsed.content.isNotBlank()) return ZipReadResult(parsed.content, parsed.notes)
                                    }
                                    entryName.endsWith(".fb2") -> {
                                        val parsed = Fb2Parser.parseFullFb2Stream(zis, fileName.removeSuffix(".fb2"))
                                        if (parsed.content.isNotBlank()) {
                                            val imgIds = BookMediaHelper.collectFb2ImageIds(parsed.content)
                                            val resolved = if (imgIds.isNotEmpty()) {
                                                val idToUri = BookMediaHelper.extractFb2ImagesFromFile(file, mediaDir, imgIds)
                                                BookMediaHelper.resolveFb2ImagePlaceholders(parsed.content, idToUri)
                                            } else {
                                                parsed.content
                                            }
                                            return ZipReadResult(resolved, parsed.notes)
                                        }
                                    }
                                    entryName.endsWith(".epub") -> {
                                        val maxBytes = ArchiveSafetyLimits.MAX_INNER_BOOK_BYTES
                                        ArchiveSafetyLimits.checkZipEntryDeclaredSize(entry, maxBytes)
                                        val tempEpub = File.createTempFile("read_epub_", ".epub", cacheDir)
                                        try {
                                            tempEpub.outputStream().buffered().use { fos ->
                                                ArchiveSafetyLimits.copyBounded(zis, fos, maxBytes)
                                            }
                                            val parsed = EpubParser.parseForReader(
                                                file = tempEpub,
                                                defaultTitle = fileName.removeSuffix(".epub"),
                                                mediaDir = mediaDir
                                            )
                                            if (parsed.content.isNotBlank()) return ZipReadResult(parsed.content, parsed.notes)
                                        } finally {
                                            tempEpub.delete()
                                        }
                                    }
                                    entryName.endsWith(".mobi") || entryName.endsWith(".azw") || entryName.endsWith(".azw3") -> {
                                        val maxBytes = ArchiveSafetyLimits.MAX_INNER_BOOK_BYTES
                                        ArchiveSafetyLimits.checkZipEntryDeclaredSize(entry, maxBytes)
                                        val bytes = ArchiveSafetyLimits.readBytesBounded(
                                            zis,
                                            maxBytes.toInt(),
                                            throwOnOverflow = true
                                        )
                                        val parsed = MobiParser.parseBytes(bytes, fileName.substringBeforeLast("."))
                                        if (parsed.content.isNotBlank()) return ZipReadResult(parsed.content, parsed.notes)
                                    }
                                    entryName.endsWith(".xml") || entryName.endsWith(".html") || entryName.endsWith(".htm") -> {
                                        val bytes = ArchiveSafetyLimits.readBytesBounded(
                                            zis,
                                            ArchiveSafetyLimits.MAX_TEXT_ENTRY_BYTES,
                                            throwOnOverflow = false
                                        )
                                        val decoded = decodeBytesToString(bytes)
                                        if (decoded.isNotBlank()) return ZipReadResult(decoded)
                                    }
                                    fallbackContent == null -> {
                                        val bytes = ArchiveSafetyLimits.readBytesBounded(
                                            zis,
                                            ArchiveSafetyLimits.MAX_TEXT_ENTRY_BYTES,
                                            throwOnOverflow = false
                                        )
                                        fallbackContent = decodeBytesToString(bytes)
                                    }
                                }
                            } catch (entryErr: IOException) {
                                Log.w(TAG, "Skipped oversized/unreadable zip entry ${entry.name}", entryErr)
                            }
                        }
                        entry = zis.nextEntry
                    }
                    fallbackContent?.let {
                        if (it.isNotBlank()) return ZipReadResult(it)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error reading zip file ${file.name}", e)
        }
        return ZipReadResult("")
    }

    private fun decodeBytesToString(bytes: ByteArray): String {
        try {
            val headerSize = if (bytes.size > 1024) 1024 else bytes.size
            val header = String(bytes, 0, headerSize, StandardCharsets.ISO_8859_1)
            val match = """encoding=["']([^"']+)["']""".toRegex(RegexOption.IGNORE_CASE).find(header)
            if (match != null) {
                val encName = match.groupValues[1].trim()
                try {
                    return String(bytes, Charset.forName(encName))
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }

        return try {
            val utf8Decoder = StandardCharsets.UTF_8.newDecoder()
            utf8Decoder.onMalformedInput(CodingErrorAction.REPORT)
            val charBuffer = utf8Decoder.decode(ByteBuffer.wrap(bytes))
            charBuffer.toString()
        } catch (_: Exception) {
            try {
                String(bytes, Charset.forName("Windows-1251"))
            } catch (_: Exception) {
                String(bytes, StandardCharsets.ISO_8859_1)
            }
        }
    }
}
