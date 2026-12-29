package com.nightread.app.ui

import android.util.Log
import com.nightread.app.data.EpubIdentifierHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Извлечение аннотации из файлов книг (EPUB, FB2 и FB2 внутри ZIP).
 */
internal object BookAnnotationExtractor {
    private const val TAG = "BookDetail"

    suspend fun readAnnotationFromFile(filePath: String): String? = withContext(Dispatchers.IO) {
        val pathLower = filePath.lowercase(Locale.ROOT)
        if (pathLower.endsWith(".epub")) {
            val file = File(filePath)
            if (file.exists()) {
                val desc = EpubIdentifierHelper.getEpubMetadata(file)?.description
                if (!desc.isNullOrBlank()) {
                    return@withContext desc
                }
            }
        }
        val bytes = readFirstBytesOfFb2(filePath)
        if (bytes == null || bytes.isEmpty()) return@withContext null

        val detectedEncoding = parseEncodingFromProlog(bytes)
        val charsetsToTry = mutableListOf<String>()

        if (detectedEncoding != null) {
            charsetsToTry.add(detectedEncoding)
        }

        val fallbacks = listOf("UTF-8", "windows-1251", "KOI8-R", "ISO-8859-1")
        for (fallback in fallbacks) {
            if (!charsetsToTry.contains(fallback)) {
                charsetsToTry.add(fallback)
            }
        }

        for (charset in charsetsToTry) {
            try {
                if (!Charset.isSupported(charset)) continue
                val bais = ByteArrayInputStream(bytes)
                val annotation = extractAnnotationFromStream(bais, charset)
                if (!annotation.isNullOrEmpty()) {
                    return@withContext annotation
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing annotation with charset $charset", e)
            }
        }
        null
    }

    private fun readFirstBytesOfFb2(filePath: String, limit: Int = 256 * 1024): ByteArray? {
        val file = File(filePath)
        if (!file.exists()) return null

        val ext = file.extension.lowercase(Locale.ROOT)
        if (ext == "zip") {
            try {
                FileInputStream(file).use { fis ->
                    ZipInputStream(fis).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val entryName = entry.name.lowercase(Locale.ROOT)
                            if (!entry.isDirectory && (entryName.endsWith(".fb2") || entryName.endsWith(".fb2.xml"))) {
                                val bos = ByteArrayOutputStream()
                                val buffer = ByteArray(4096)
                                var totalRead = 0
                                var read = 0
                                while (totalRead < limit && zis.read(buffer).also { read = it } != -1) {
                                    val toWrite = minOf(read, limit - totalRead)
                                    bos.write(buffer, 0, toWrite)
                                    totalRead += toWrite
                                }
                                return bos.toByteArray()
                            }
                            entry = zis.nextEntry
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error reading ZIP file: $filePath", e)
            }
        } else {
            try {
                FileInputStream(file).use { fis ->
                    val bos = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    var totalRead = 0
                    var read = 0
                    while (totalRead < limit && fis.read(buffer).also { read = it } != -1) {
                        val toWrite = minOf(read, limit - totalRead)
                        bos.write(buffer, 0, toWrite)
                        totalRead += toWrite
                    }
                    return bos.toByteArray()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error reading FB2 file: $filePath", e)
            }
        }
        return null
    }

    private fun parseEncodingFromProlog(bytes: ByteArray): String? {
        try {
            val size = minOf(bytes.size, 1024)
            val header = String(bytes, 0, size, StandardCharsets.ISO_8859_1)
            val match = """<\?xml[^>]*encoding=["']([^"']+)["']""".toRegex(RegexOption.IGNORE_CASE).find(header)
            if (match != null) {
                return match.groupValues[1].trim()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing XML prolog encoding", e)
        }
        return null
    }

    private fun extractAnnotationFromStream(inputStream: InputStream, charsetName: String): String? {
        try {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            val reader = InputStreamReader(inputStream, charsetName)
            parser.setInput(reader)

            var eventType = parser.eventType
            var inAnnotation = false
            val annotationText = StringBuilder()

            while (eventType != XmlPullParser.END_DOCUMENT) {
                val tagName = parser.name?.lowercase(Locale.ROOT)
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        if (tagName == "annotation" || tagName == "description") {
                            inAnnotation = true
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inAnnotation) {
                            val txt = parser.text
                            if (txt != null) {
                                annotationText.append(txt)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (tagName == "p" && inAnnotation) {
                            annotationText.append("\n")
                        } else if (tagName == "annotation" || tagName == "description") {
                            inAnnotation = false
                            break
                        }
                    }
                }
                eventType = parser.next()
            }

            val result = annotationText.toString().trim()
            return if (result.isNotEmpty()) result else null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse XML using charset $charsetName", e)
        }
        return null
    }
}
