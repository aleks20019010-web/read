package com.nightread.app.scanner.processors

import android.content.Context
import android.net.Uri
import android.util.Log
import com.nightread.app.data.BookEntity
import com.nightread.app.data.EpubIdentifierHelper
import com.nightread.app.data.SeriesRecognitionEngine
import com.nightread.app.data.getRandomGradientEndColor
import com.nightread.app.data.getRandomGradientStartColor
import com.nightread.app.service.Fb2Parser
import com.nightread.app.service.Fb3Parser
import com.nightread.app.service.MobiParser
import com.nightread.app.service.NewCoverExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

data class BookSource(
    val uri: Uri,
    val name: String,
    val size: Long,
    val modified: Long,
    val mimeType: String? = null,
    val realPath: String? = null,
    val precomputedSha1: String? = null
)

interface BookProcessor {
    suspend fun process(book: BookSource, context: Context): BookEntity?
}

class Fb2Processor : BookProcessor {
    override suspend fun process(book: BookSource, context: Context): BookEntity? {
        return try {
            val sha1 = computeBookSha1(book, context)
            
            val metadata = withContext(Dispatchers.IO) {
                try {
                    openBookInputStream(book, context)?.use { input ->
                        Fb2Parser.parse(input, book.name.substringBeforeLast('.'))
                    }
                } catch (e: Throwable) {
                    Log.e("Fb2Processor", "Parse error: ${book.name}", e)
                    null
                }
            } ?: return null
            
            val coverPath = withContext(Dispatchers.IO) {
                try {
                    openBookInputStream(book, context)?.use { input ->
                        com.nightread.app.service.Fb2CoverExtractor.extract(input, sha1, context)
                    }
                } catch (e: Throwable) {
                    null
                }
            }
            
            SeriesRecognitionEngine.applyAutoSeries(
                BookEntity(
                    sha1 = sha1,
                    title = metadata.title.ifBlank { book.name.substringBeforeLast('.') },
                    author = metadata.author,
                    annotation = metadata.annotation,
                    category = "Local",
                    filePath = resolveBookPath(book, context),
                    fileSize = book.size,
                    coverPath = coverPath,
                    series = metadata.series,
                    seriesIndex = metadata.seriesIndex,
                    language = metadata.language,
                    isNew = true,
                    coverGradientStart = getRandomGradientStartColor(),
                    coverGradientEnd = getRandomGradientEndColor()
                ),
                fallbackFileName = book.name
            )
        } catch (e: Throwable) {
            Log.e("Fb2Processor", "Error: ${book.name}", e)
            null
        }
    }
}

class Fb3Processor : BookProcessor {
    override suspend fun process(book: BookSource, context: Context): BookEntity? {
        return try {
            val sha1 = computeBookSha1(book, context)
            
            val result = withContext(Dispatchers.Default) {
                try {
                    openBookInputStream(book, context)?.use { input ->
                        Fb3Parser.parseFb3(input, book.name.substringBeforeLast('.'), false)
                    }
                } catch (e: Throwable) {
                    null
                }
            } ?: return null
            
            val coverPath = if (result.coverBytes != null && result.coverBytes.isNotEmpty()) {
                try {
                    NewCoverExtractor.saveCoverBytes(result.coverBytes, sha1, context)
                } catch (e: Throwable) {
                    null
                }
            } else null
            
            SeriesRecognitionEngine.applyAutoSeries(
                BookEntity(
                    sha1 = sha1,
                    title = result.title,
                    author = result.author,
                    annotation = result.annotation,
                    category = "Local",
                    filePath = resolveBookPath(book, context),
                    fileSize = book.size,
                    coverPath = coverPath,
                    series = result.series,
                    seriesIndex = result.seriesIndex,
                    language = result.language,
                    isNew = true,
                    coverGradientStart = getRandomGradientStartColor(),
                    coverGradientEnd = getRandomGradientEndColor()
                ),
                fallbackFileName = book.name
            )
        } catch (e: Throwable) {
            Log.e("Fb3Processor", "Error: ${book.name}", e)
            null
        }
    }
}

class EpubProcessor : BookProcessor {
    override suspend fun process(book: BookSource, context: Context): BookEntity? {
        return try {
            val sha1 = computeBookSha1(book, context)
            
            val realFile = book.realPath?.let { File(it) }?.takeIf { it.exists() && it.canRead() }
            val meta = withContext(Dispatchers.IO) {
                try {
                    if (realFile != null) {
                        EpubIdentifierHelper.getEpubMetadata(realFile)
                    } else {
                        EpubIdentifierHelper.getEpubMetadata { openBookInputStream(book, context) }
                    }
                } catch (e: Throwable) {
                    null
                }
            } ?: return null
            
            val savedCover = withContext(Dispatchers.IO) {
                try {
                    if (realFile != null) {
                        EpubIdentifierHelper.extractAndSaveEpubCover(realFile, meta.coverPath, sha1, context)
                    } else {
                        EpubIdentifierHelper.extractAndSaveEpubCover(
                            { openBookInputStream(book, context) },
                            meta.coverPath,
                            sha1,
                            context
                        )
                    }
                } catch (e: Throwable) {
                    null
                }
            }
            
            SeriesRecognitionEngine.applyAutoSeries(
                BookEntity(
                    sha1 = sha1,
                    title = meta.title,
                    author = meta.author,
                    annotation = meta.description,
                    category = "Local",
                    filePath = resolveBookPath(book, context),
                    fileSize = book.size,
                    coverPath = savedCover,
                    language = "unknown",
                    isNew = true,
                    coverGradientStart = getRandomGradientStartColor(),
                    coverGradientEnd = getRandomGradientEndColor()
                ),
                fallbackFileName = book.name
            )
        } catch (e: Throwable) {
            Log.e("EpubProcessor", "Error: ${book.name}", e)
            null
        }
    }
}

class MobiProcessor : BookProcessor {
    override suspend fun process(book: BookSource, context: Context): BookEntity? {
        return try {
            val sha1 = computeBookSha1(book, context)
            
            val bytes = withContext(Dispatchers.IO) {
                try {
                    openBookInputStream(book, context)?.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0L
                        var read = input.read(buffer)
                        while (read != -1 && total < 2 * 1024 * 1024) {
                            total += read
                            output.write(buffer, 0, read)
                            read = input.read(buffer)
                        }
                        output.toByteArray()
                    }
                } catch (e: Throwable) {
                    null
                }
            } ?: return null
            
            val meta = withContext(Dispatchers.Default) {
                try {
                    MobiParser.parseBytes(bytes, book.name.substringBeforeLast('.'))
                } catch (e: Throwable) {
                    null
                }
            } ?: return null
            
            val coverPath = try {
                if (meta.coverBytes != null && meta.coverBytes.isNotEmpty()) {
                    NewCoverExtractor.saveCoverBytes(meta.coverBytes, sha1, context)
                } else null
            } catch (e: Throwable) {
                null
            }
            
            SeriesRecognitionEngine.applyAutoSeries(
                BookEntity(
                    sha1 = sha1,
                    title = meta.title,
                    author = meta.author,
                    annotation = meta.annotation,
                    category = "Local",
                    filePath = resolveBookPath(book, context),
                    fileSize = book.size,
                    coverPath = coverPath,
                    isNew = true,
                    coverGradientStart = getRandomGradientStartColor(),
                    coverGradientEnd = getRandomGradientEndColor()
                ),
                fallbackFileName = book.name
            )
        } catch (e: Throwable) {
            Log.e("MobiProcessor", "Error: ${book.name}", e)
            null
        }
    }
}
