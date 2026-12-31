package com.nightread.app.scanner.processors

import android.content.Context
import android.net.Uri
import android.util.Log
import com.nightread.app.data.BookEntity
import com.nightread.app.data.SeriesRecognitionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class ZipProcessor : BookProcessor {
    data class ExtractedInnerBook(
        val tempFile: File?,
        val innerName: String?,
        val innerExt: String?,
        val isDirectEpub: Boolean,
        val isDirectFb3: Boolean,
        val streamedInnerSha1: String?
    )

    companion object {
        private val SUPPORTED_INNER_EXTS = setOf("fb2", "epub", "fb3", "mobi", "azw", "azw3")
        private val NON_BOOK_ARCHIVE_EXTS = setOf(
            "apk", "xapk", "dex", "so", "exe", "dll", "msi", "dmg",
            "kt", "java", "gradle", "class", "jar", "aar", "cpp", "c", "h", "py", "ts", "tsx", "js", "jsx"
        )
        private val NON_BOOK_ARCHIVE_FILENAMES = setOf(
            "androidmanifest.xml", "classes.dex", "build.gradle", "build.gradle.kts",
            "settings.gradle", "settings.gradle.kts", "package.json", "pom.xml", "cmakelists.txt"
        )
        private const val MAX_INNER_EXTRACT_BYTES = 60L * 1024 * 1024 // 60 MB so large FB2s keep <binary> covers

        private fun isIgnoredZipEntry(entryName: String): Boolean {
            val lower = entryName.replace("\\", "/").lowercase()
            val fileName = lower.substringAfterLast("/")
            return lower.contains("__macosx/") || fileName.startsWith("._") || fileName == ".ds_store"
        }

        private fun isSupportedInnerBook(entryName: String): Boolean {
            if (isIgnoredZipEntry(entryName)) return false
            val ext = entryName.substringAfterLast('.', "").lowercase()
            return ext in SUPPORTED_INNER_EXTS
        }

        private fun isSoftwareOrCodeEntry(normEntryPath: String): Boolean {
            val fileName = normEntryPath.substringAfterLast("/")
            if (fileName in NON_BOOK_ARCHIVE_FILENAMES) return true
            val ext = fileName.substringAfterLast('.', "")
            return ext in NON_BOOK_ARCHIVE_EXTS
        }

        /**
         * Fast check (reads only ZIP central directory via ZipFile when possible, with CP866 fallback)
         * to verify whether a .zip file contains an actual supported e-book (or is itself an EPUB/FB3 container).
         * Rejects .txt-only zips as well as APK/source-code/software archives.
         */
        fun hasSupportedBookInside(file: File): Boolean {
            if (!file.exists() || !file.isFile || !file.canRead() || file.length() < 22L) return false
            val lowerFileName = file.name.lowercase()
            val isExplicitBookZip = lowerFileName.endsWith(".fb2.zip") || lowerFileName.endsWith(".fb3.zip")
            val charsets = listOf(Charsets.UTF_8, Charset.forName("CP866"))

            for (charset in charsets) {
                try {
                    ZipFile(file, charset).use { zf ->
                        val entries = zf.entries()
                        var hasBook = false
                        var checked = 0
                        while (entries.hasMoreElements() && checked < 500) {
                            val entry = entries.nextElement()
                            checked++
                            if (entry.isDirectory) continue
                            val norm = entry.name.replace("\\", "/").lowercase()
                            if (!isExplicitBookZip && isSoftwareOrCodeEntry(norm)) {
                                return false
                            }
                            if (isSupportedInnerBook(norm) ||
                                norm == "meta-inf/container.xml" ||
                                norm == "fb3/description.xml"
                            ) {
                                hasBook = true
                                if (isExplicitBookZip) return true
                            }
                        }
                        return hasBook
                    }
                } catch (_: Throwable) {
                    // try next charset
                }
            }

            // Fallback to ZipInputStream if ZipFile cannot parse central directory
            return try {
                file.inputStream().buffered().use { fis ->
                    ZipInputStream(fis).use { zis ->
                        var entry = zis.nextEntry
                        var hasBook = false
                        var checked = 0
                        while (entry != null && checked < 500) {
                            checked++
                            if (!entry.isDirectory) {
                                val norm = entry.name.replace("\\", "/").lowercase()
                                if (!isExplicitBookZip && isSoftwareOrCodeEntry(norm)) {
                                    return false
                                }
                                if (isSupportedInnerBook(norm) ||
                                    norm == "meta-inf/container.xml" ||
                                    norm == "fb3/description.xml"
                                ) {
                                    hasBook = true
                                    if (isExplicitBookZip) return true
                                }
                            }
                            entry = zis.nextEntry
                        }
                        hasBook
                    }
                }
            } catch (_: Throwable) {
                false
            }
        }

        /**
         * Извлекает первую поддерживаемую книгу (.fb2/.epub/.fb3/.mobi/.azw/.azw3) из ZIP-архива
         * с поддержкой UTF-8 и CP866 (для старых русскоязычных архивов), либо определяет прямой EPUB/FB3 контейнер.
         */
        fun extractInnerBookToTemp(file: File, cacheDir: File): ExtractedInnerBook? {
            if (!hasSupportedBookInside(file)) return null

            val charsets = listOf(Charsets.UTF_8, Charset.forName("CP866"))
            for (charset in charsets) {
                try {
                    ZipFile(file, charset).use { zf ->
                        var isDirectEpub = false
                        var isDirectFb3 = false
                        var targetEntry: ZipEntry? = null
                        var targetExt: String? = null

                        val entries = zf.entries()
                        while (entries.hasMoreElements()) {
                            val entry = entries.nextElement()
                            if (entry.isDirectory) continue
                            val norm = entry.name.replace("\\", "/").lowercase()
                            if (norm == "meta-inf/container.xml" || norm.endsWith(".opf")) {
                                isDirectEpub = true
                            } else if (norm == "fb3/description.xml") {
                                isDirectFb3 = true
                            } else if (targetEntry == null && isSupportedInnerBook(norm)) {
                                targetEntry = entry
                                targetExt = norm.substringAfterLast('.', "")
                            }
                        }

                        if (targetEntry != null && targetExt != null) {
                            val tFile = File.createTempFile("inner_book_", ".$targetExt", cacheDir)
                            val digest = MessageDigest.getInstance("SHA-1")
                            var hitLimit = false
                            zf.getInputStream(targetEntry).buffered().use { zis ->
                                tFile.outputStream().buffered().use { fos ->
                                    val buffer = ByteArray(16384)
                                    var count = zis.read(buffer)
                                    var written = 0L
                                    while (count != -1 && written < MAX_INNER_EXTRACT_BYTES) {
                                        fos.write(buffer, 0, count)
                                        digest.update(buffer, 0, count)
                                        written += count
                                        count = zis.read(buffer)
                                    }
                                    if (count != -1) hitLimit = true
                                }
                            }
                            val streamedSha1 = if (!hitLimit && (targetExt == "fb2" || targetExt == "fb3")) {
                                digest.digest().joinToString("") { "%02x".format(it) }
                            } else null

                            return ExtractedInnerBook(
                                tempFile = tFile,
                                innerName = targetEntry.name,
                                innerExt = targetExt,
                                isDirectEpub = false,
                                isDirectFb3 = false,
                                streamedInnerSha1 = streamedSha1
                            )
                        }

                        if (isDirectEpub || isDirectFb3) {
                            return ExtractedInnerBook(
                                tempFile = null,
                                innerName = null,
                                innerExt = null,
                                isDirectEpub = isDirectEpub,
                                isDirectFb3 = isDirectFb3,
                                streamedInnerSha1 = null
                            )
                        }
                        return null
                    }
                } catch (_: Throwable) {
                    // try next charset
                }
            }

            // Fallback via ZipInputStream
            return try {
                var innerName: String? = null
                var innerExt: String? = null
                var isDirectEpub = false
                var isDirectFb3 = false
                var streamedInnerSha1: String? = null
                var tempFile: File? = null

                file.inputStream().buffered().use { fis ->
                    ZipInputStream(fis).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val norm = entry.name.replace("\\", "/").lowercase()
                                if (norm == "meta-inf/container.xml" || norm.endsWith(".opf")) {
                                    isDirectEpub = true
                                } else if (norm == "fb3/description.xml") {
                                    isDirectFb3 = true
                                } else if (isSupportedInnerBook(norm)) {
                                    innerName = entry.name
                                    innerExt = norm.substringAfterLast('.', "")
                                    val tFile = File.createTempFile("inner_book_", ".$innerExt", cacheDir)
                                    tempFile = tFile
                                    val digest = MessageDigest.getInstance("SHA-1")
                                    var hitLimit = false
                                    tFile.outputStream().buffered().use { fos ->
                                        val buffer = ByteArray(16384)
                                        var count = zis.read(buffer)
                                        var written = 0L
                                        while (count != -1 && written < MAX_INNER_EXTRACT_BYTES) {
                                            fos.write(buffer, 0, count)
                                            digest.update(buffer, 0, count)
                                            written += count
                                            count = zis.read(buffer)
                                        }
                                        if (count != -1) hitLimit = true
                                    }
                                    if (!hitLimit && (innerExt == "fb2" || innerExt == "fb3")) {
                                        streamedInnerSha1 = digest.digest().joinToString("") { "%02x".format(it) }
                                    }
                                    break
                                }
                            }
                            entry = zis.nextEntry
                        }
                    }
                }

                if (tempFile != null || isDirectEpub || isDirectFb3) {
                    ExtractedInnerBook(
                        tempFile = tempFile,
                        innerName = innerName,
                        innerExt = innerExt,
                        isDirectEpub = isDirectEpub,
                        isDirectFb3 = isDirectFb3,
                        streamedInnerSha1 = streamedInnerSha1
                    )
                } else {
                    null
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    override suspend fun process(book: BookSource, context: Context): BookEntity? {
        var tempFile: File? = null
        return try {
            var innerName: String? = null
            var innerExt: String? = null
            var isDirectEpub = false
            var isDirectFb3 = false
            var streamedInnerSha1: String? = null

            withContext(Dispatchers.IO) {
                val realFile = book.realPath?.let { File(it) }?.takeIf { it.exists() && it.canRead() }
                if (realFile != null) {
                    val extracted = extractInnerBookToTemp(realFile, context.cacheDir)
                    if (extracted != null) {
                        tempFile = extracted.tempFile
                        innerName = extracted.innerName
                        innerExt = extracted.innerExt
                        isDirectEpub = extracted.isDirectEpub
                        isDirectFb3 = extracted.isDirectFb3
                        streamedInnerSha1 = extracted.streamedInnerSha1
                    }
                } else {
                    try {
                        openBookInputStream(book, context)?.use { input ->
                            ZipInputStream(input.buffered()).use { zis ->
                                var entry = zis.nextEntry
                                while (entry != null) {
                                    if (!entry.isDirectory) {
                                        val norm = entry.name.replace("\\", "/").lowercase()
                                        if (norm == "meta-inf/container.xml" || norm.endsWith(".opf")) {
                                            isDirectEpub = true
                                        } else if (norm == "fb3/description.xml") {
                                            isDirectFb3 = true
                                        } else if (isSupportedInnerBook(norm)) {
                                            innerName = entry.name
                                            innerExt = norm.substringAfterLast('.', "")
                                            val tFile = File.createTempFile("inner_book_", ".$innerExt", context.cacheDir)
                                            tempFile = tFile
                                            val digest = MessageDigest.getInstance("SHA-1")
                                            var hitLimit = false
                                            tFile.outputStream().buffered().use { fos ->
                                                val buffer = ByteArray(16384)
                                                var count = zis.read(buffer)
                                                var written = 0L
                                                while (count != -1 && written < MAX_INNER_EXTRACT_BYTES) {
                                                    fos.write(buffer, 0, count)
                                                    digest.update(buffer, 0, count)
                                                    written += count
                                                    count = zis.read(buffer)
                                                }
                                                if (count != -1) hitLimit = true
                                            }
                                            if (!hitLimit && (innerExt == "fb2" || innerExt == "fb3")) {
                                                streamedInnerSha1 = digest.digest().joinToString("") { "%02x".format(it) }
                                            }
                                            break
                                        }
                                    }
                                    entry = zis.nextEntry
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        Log.w("ZipProcessor", "ZIP read error for ${book.name}: ${e.message}")
                    }
                }
            }

            // If the .zip itself is actually a renamed EPUB or FB3 container
            val safeInnerName = innerName
            if (safeInnerName == null) {
                return when {
                    isDirectEpub -> EpubProcessor().process(book, context)
                    isDirectFb3 -> Fb3Processor().process(book, context)
                    else -> null // Archive contains no supported e-books — do NOT add to library
                }
            }

            val validTempFile = tempFile
            if (validTempFile == null || !validTempFile.exists() || validTempFile.length() == 0L) {
                return null
            }

            val sha1 = streamedInnerSha1 ?: computeBookSha1(book, context)

            val innerBookSource = BookSource(
                uri = Uri.fromFile(validTempFile),
                name = safeInnerName,
                size = validTempFile.length(),
                modified = book.modified,
                realPath = validTempFile.absolutePath,
                precomputedSha1 = sha1
            )

            val processor = when (innerExt) {
                "fb2" -> Fb2Processor()
                "epub" -> EpubProcessor()
                "fb3" -> Fb3Processor()
                "mobi", "azw", "azw3" -> MobiProcessor()
                else -> null
            }

            val entity = processor?.process(innerBookSource, context)

            if (entity != null) {
                SeriesRecognitionEngine.applyAutoSeries(
                    entity.copy(
                        sha1 = sha1,
                        filePath = resolveBookPath(book, context),
                        fileSize = book.size
                    ),
                    fallbackFileName = book.name
                )
            } else {
                null
            }
        } catch (e: Throwable) {
            Log.e("ZipProcessor", "Error: ${book.name}", e)
            null
        } finally {
            try {
                tempFile?.delete()
            } catch (_: Throwable) {}
        }
    }
}
