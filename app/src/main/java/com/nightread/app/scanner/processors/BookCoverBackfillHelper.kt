package com.nightread.app.scanner.processors

import android.content.Context
import android.util.Log
import com.nightread.app.data.EpubIdentifierHelper
import com.nightread.app.service.Fb2CoverExtractor
import com.nightread.app.service.Fb3Parser
import com.nightread.app.service.MobiParser
import com.nightread.app.service.NewCoverExtractor
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

object BookCoverBackfillHelper {
    private const val TAG = "BookCoverBackfill"

    /**
     * Re-extracts a persistent cover for an existing book file on disk (FB2, EPUB, FB3, MOBI/AZW, ZIP/FBZ).
     */
    fun extractCoverForFile(file: File, sha1: String, context: Context): String? {
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        val lower = file.name.lowercase()
        return try {
            when {
                lower.endsWith(".fb2") -> {
                    Fb2CoverExtractor.extractFromFile(file, sha1, context)
                }
                lower.endsWith(".epub") -> {
                    val meta = EpubIdentifierHelper.getEpubMetadata(file)
                    EpubIdentifierHelper.extractAndSaveEpubCover(file, meta?.coverPath, sha1, context)
                }
                lower.endsWith(".fb3") || lower.endsWith(".fb3.zip") -> {
                    file.inputStream().buffered().use { input ->
                        val res = Fb3Parser.parseFb3(input, file.nameWithoutExtension, false)
                        if (res?.coverBytes != null && res.coverBytes.isNotEmpty()) {
                            NewCoverExtractor.saveCoverBytes(res.coverBytes, sha1, context)
                        } else null
                    }
                }
                lower.endsWith(".mobi") || lower.endsWith(".azw") || lower.endsWith(".azw3") -> {
                    val bytes = file.inputStream().buffered().use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0L
                        var read = input.read(buffer)
                        while (read != -1 && total < 4L * 1024 * 1024) {
                            total += read
                            output.write(buffer, 0, read)
                            read = input.read(buffer)
                        }
                        output.toByteArray()
                    }
                    val meta = MobiParser.parseBytes(bytes, file.nameWithoutExtension)
                    if (meta?.coverBytes != null && meta.coverBytes.isNotEmpty()) {
                        NewCoverExtractor.saveCoverBytes(meta.coverBytes, sha1, context)
                    } else null
                }
                lower.endsWith(".zip") || lower.endsWith(".fbz") -> {
                    extractCoverFromZip(file, sha1, context)
                }
                else -> null
            }
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "OOM extracting cover for ${file.name}")
            System.gc()
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to extract cover for ${file.name}: ${e.message}")
            null
        }
    }

    private fun extractCoverFromZip(zipFile: File, sha1: String, context: Context): String? {
        var tempFile: File? = null
        return try {
            var foundExt: String? = null
            var isDirectEpub = false
            var isDirectFb3 = false

            zipFile.inputStream().buffered().use { fis ->
                ZipInputStream(fis).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val norm = entry.name.replace("\\", "/").lowercase()
                            val fileName = norm.substringAfterLast("/")
                            if (!norm.contains("__macosx/") && !fileName.startsWith("._")) {
                                when {
                                    norm == "meta-inf/container.xml" || norm.endsWith(".opf") -> isDirectEpub = true
                                    norm == "fb3/description.xml" -> isDirectFb3 = true
                                    norm.endsWith(".fb2") -> {
                                        // Stream FB2 cover directly out of ZipInputStream without even writing a temp file!
                                        return Fb2CoverExtractor.extract(zis, sha1, context)
                                    }
                                    norm.endsWith(".epub") || norm.endsWith(".fb3") ||
                                        norm.endsWith(".mobi") || norm.endsWith(".azw") || norm.endsWith(".azw3") -> {
                                        foundExt = norm.substringAfterLast('.')
                                        val tFile = File.createTempFile("cover_zip_", ".$foundExt", context.cacheDir)
                                        tempFile = tFile
                                        tFile.outputStream().buffered().use { fos ->
                                            val buffer = ByteArray(16384)
                                            var count = zis.read(buffer)
                                            var written = 0L
                                            while (count != -1 && written < 60L * 1024 * 1024) {
                                                fos.write(buffer, 0, count)
                                                written += count
                                                count = zis.read(buffer)
                                            }
                                        }
                                        break
                                    }
                                }
                            }
                        }
                        entry = zis.nextEntry
                    }
                }
            }

            val validTemp = tempFile
            if (validTemp != null && validTemp.exists() && validTemp.length() > 0L) {
                return extractCoverForFile(validTemp, sha1, context)
            }
            if (isDirectEpub) {
                val meta = EpubIdentifierHelper.getEpubMetadata(zipFile)
                return EpubIdentifierHelper.extractAndSaveEpubCover(zipFile, meta?.coverPath, sha1, context)
            }
            if (isDirectFb3) {
                return zipFile.inputStream().buffered().use { input ->
                    val res = Fb3Parser.parseFb3(input, zipFile.nameWithoutExtension, false)
                    if (res?.coverBytes != null && res.coverBytes.isNotEmpty()) {
                        NewCoverExtractor.saveCoverBytes(res.coverBytes, sha1, context)
                    } else null
                }
            }
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to extract ZIP cover for ${zipFile.name}: ${e.message}")
            null
        } finally {
            try { tempFile?.delete() } catch (_: Throwable) {}
        }
    }
}
