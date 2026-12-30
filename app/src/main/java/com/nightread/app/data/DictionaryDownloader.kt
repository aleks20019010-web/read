package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class WordGloss(
    val token: String,
    val lemma: String?,
    val translation: String?
)

enum class DictionaryDirection {
    EN_RU,
    RU_EN,
    UNKNOWN
}

data class DictionaryLookupResult(
    val query: String,
    val normalizedQuery: String,
    val matchedLemma: String?,
    val translation: String?,
    val isPhrase: Boolean = false,
    val wordBreakdown: List<WordGloss> = emptyList(),
    val dictionaryAvailable: Boolean = true,
    val direction: DictionaryDirection = DictionaryDirection.UNKNOWN
)

object DictionaryDownloader {
    private const val TAG = "DictionaryDownloader"
    private const val DICT_URL = "https://raw.githubusercontent.com/danpla/dict/master/en-ru.sqlite"
    const val DICT_DIR = "dictionary"
    const val DICT_FILE_NAME = "en-ru.sqlite"

    fun detectDirection(text: String): DictionaryDirection =
        DictionaryMorphologyHelper.detectDirection(text)

    fun directionLabel(direction: DictionaryDirection): String =
        DictionaryMorphologyHelper.directionLabel(direction)

    fun getDictionaryFile(context: Context): File =
        DictionaryLookupHelper.getDictionaryFile(context)

    fun initDictionaryFromAssets(context: Context) {
        DictionaryLookupHelper.initDictionaryFromAssets(context)
    }

    fun isDictionaryDownloaded(context: Context): Boolean =
        DictionaryLookupHelper.isDictionaryDownloaded(context)

    suspend fun lookupOffline(context: Context, rawText: String): DictionaryLookupResult =
        DictionaryLookupHelper.lookupOffline(context, rawText)

    fun formatLookupSummary(result: DictionaryLookupResult): String =
        DictionaryMorphologyHelper.formatLookupSummary(result)

    suspend fun downloadDictionary(context: Context, onProgress: (Int, String) -> Unit = { _, _ -> }): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                onProgress(10, "Инициализация словаря... 10%")
                val file = getDictionaryFile(context)
                if (file.exists()) {
                    file.delete()
                }
                onProgress(30, "Создание локальной базы... 30%")
                DictionaryLookupHelper.createSeededSqliteDictionary(file)
                onProgress(70, "База данных готова (70%)")

                // Try downloading full dictionary from network in background with percentage/time
                try {
                    var currentUrl = DICT_URL
                    var redirectCount = 0
                    while (redirectCount < 5) {
                        val url = URL(currentUrl)
                        val conn = url.openConnection() as HttpURLConnection
                        try {
                            conn.instanceFollowRedirects = false
                            conn.connectTimeout = 5000
                            conn.readTimeout = 5000
                            conn.connect()
                            val responseCode = conn.responseCode
                            if (responseCode == 301 || responseCode == 302 || responseCode == 307 || responseCode == 308) {
                                val newUrl = conn.getHeaderField("Location")
                                if (newUrl != null) {
                                    currentUrl = newUrl
                                    redirectCount++
                                    continue
                                } else {
                                    break
                                }
                            } else if (responseCode == HttpURLConnection.HTTP_OK) {
                                val fileLength = conn.contentLength
                                val tempFile = File(context.filesDir, "dict_temp.sqlite")
                                conn.inputStream.use { inputStream ->
                                    FileOutputStream(tempFile).use { outputStream ->
                                        val data = ByteArray(8192)
                                        var total: Long = 0
                                        var count: Int
                                        val startTime = System.currentTimeMillis()

                                        while (inputStream.read(data).also { count = it } != -1) {
                                            total += count.toLong()
                                            outputStream.write(data, 0, count)
                                            if (fileLength > 0) {
                                                val progress = 70 + ((total * 25) / fileLength).toInt().coerceIn(0, 25)
                                                val elapsedSec = (System.currentTimeMillis() - startTime) / 1000L
                                                val speed = if (elapsedSec > 0) total / elapsedSec else total
                                                val remainingBytes = fileLength - total
                                                val remainingSec = if (speed > 0) remainingBytes / speed else 0
                                                onProgress(progress, "Скачивание: $progress% (осталось ${remainingSec}с)")
                                            }
                                        }
                                        outputStream.flush()
                                    }
                                }
                                if (tempFile.exists() && tempFile.length() > 0 && DictionaryLookupHelper.isSqliteReadable(tempFile)) {
                                    if (file.exists()) file.delete()
                                    tempFile.renameTo(file)
                                } else if (tempFile.exists()) {
                                    tempFile.delete()
                                }
                                break
                            } else {
                                break
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Network dictionary download skipped/failed, using local fallback", e)
                }

                onProgress(100, "Словарь успешно обновлён (100%)")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Error creating dictionary", e)
                false
            }
        }
    }
}
