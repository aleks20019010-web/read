package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

internal object YandexDiskProgressSyncHelper {
    private const val TAG = "YandexDiskManager"

    suspend fun pushProgressToCloud(context: Context, sha1: String, progressChar: Int) = withContext(Dispatchers.IO) {
        val syncFolder = YandexDiskManager.getSyncFolder(context)
        val token = YandexDiskManager.getToken(context) ?: return@withContext
        val authHeader = "OAuth $token"
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val database = AppDatabase.getDatabase(context)
            val book = database.bookDao().getBookBySha1(sha1) ?: return@withContext
            val effectiveChar = maxOf(progressChar, book.currentProgressChar)
            if (effectiveChar <= 0 && book.currentPageIndex <= 0) {
                Log.d(TAG, "Skipping pushProgressToCloud for unstarted book $sha1")
                return@withContext
            }
            val fileName = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
            val syncKey = SyncKeyHelper.getSyncKey(fileName, sha1)
            val payload = BookReadingStatus.buildCloudPayload(book, syncKey, overrideCharOffset = effectiveChar)
            val progressAdapter = YandexDiskHttpClientFactory.moshi.adapter(BookProgressPayload::class.java)
            val json = progressAdapter.toJson(payload)
            val cloudProgressName = "$syncKey.json"
            val cleanPath = YandexDiskPathAndFolderHelper.normalizePath("$syncFolder/Progress/$cloudProgressName")
            val link = try {
                YandexDiskHttpClientFactory.api.getUploadLink(authHeader, cleanPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                if (e.code() == 401) {
                    YandexDiskManager.clearToken(context)
                    throw e
                }
                if (e.code() == 404 || e.code() == 409) {
                    Log.d(TAG, "Failed to get upload link (${e.code()}), initializing directories...")
                    YandexDiskPathAndFolderHelper.initDirectories(authHeader, syncFolder)
                    YandexDiskHttpClientFactory.api.getUploadLink(authHeader, cleanPath)
                } else {
                    throw e
                }
            }
            val uploadResp = YandexDiskHttpClientFactory.api.uploadFile(
                link.href,
                json.toByteArray(StandardCharsets.UTF_8).toRequestBody("application/json".toMediaType())
            )
            if (!uploadResp.isSuccessful) {
                if (uploadResp.code() == 401) YandexDiskManager.clearToken(context)
                throw IOException("Failed uploading progress for $sha1: HTTP ${uploadResp.code()}")
            }
            Log.d(TAG, "Direct push progress for book $sha1 (key: $syncKey, pct=${payload.progress}%) successful.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to push single progress to cloud", e)
            throw e
        }
    }

    suspend fun downloadProgressFromCloud(context: Context) = withContext(Dispatchers.IO) {
        val token = YandexDiskManager.getToken(context) ?: return@withContext
        val syncFolder = YandexDiskManager.getSyncFolder(context)
        val authHeader = "OAuth $token"
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val database = AppDatabase.getDatabase(context)
            val progressFolder = "$syncFolder/Progress"
            val progressItems = YandexDiskPathAndFolderHelper.getAllFilesFromFolder(context, authHeader, progressFolder)
            val progressAdapter = YandexDiskHttpClientFactory.moshi.adapter(BookProgressPayload::class.java)
            val allBooks = database.bookDao().getAllBooksSync()
            val localBooksByKey = HashMap<String, BookEntity>(allBooks.size)
            val localBooksBySha1 = HashMap<String, BookEntity>(allBooks.size)
            for (b in allBooks) {
                val fn = b.filePath?.let { p -> File(p).name } ?: "${b.title}.fb2"
                val key = SyncKeyHelper.getSyncKey(fn, b.sha1)
                if (key.isNotEmpty()) localBooksByKey[key] = b
                if (b.sha1.isNotEmpty()) localBooksBySha1[b.sha1] = b
            }
            val dedupIndex = BookDeduplicationIndex(allBooks)

            for (item in progressItems) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                val itemName = item.name ?: ""
                if (itemName.endsWith(".json", ignoreCase = true)) {
                    try {
                        val cleanPath = YandexDiskPathAndFolderHelper.normalizePath(item.path ?: "$progressFolder/$itemName")
                        val linkResponse = YandexDiskHttpClientFactory.api.getDownloadLink(authHeader, cleanPath)
                        val jsonStr = YandexDiskHttpClientFactory.api.downloadFile(linkResponse.href).use { it.string() }
                        if (!jsonStr.isNullOrBlank()) {
                            val cloudProgress = progressAdapter.fromJson(jsonStr)
                            if (cloudProgress != null) {
                                val localBook = BookReadingStatus.findMatchingLocalBook(
                                    cloud = cloudProgress,
                                    localBooks = allBooks,
                                    bySyncKey = localBooksByKey,
                                    bySha1 = localBooksBySha1,
                                    dedupIndex = dedupIndex
                                )
                                if (localBook != null) {
                                    val resolved = BookReadingStatus.resolveIncomingCloudProgress(localBook, cloudProgress)
                                    if (resolved != null) {
                                        database.bookDao().updateProgressAndPage(
                                            sha1 = localBook.sha1,
                                            charOffset = resolved.charOffset,
                                            pageIndex = resolved.pageIndex,
                                            totalChars = resolved.totalChars,
                                            timestamp = resolved.lastReadTime
                                        )
                                        context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
                                            .edit()
                                            .putInt("book_page_${localBook.sha1}", resolved.pageIndex)
                                            .putInt(SettingsManager.bookCharOffsetKey(localBook.sha1), resolved.charOffset)
                                            .putLong("book_last_timestamp_${localBook.sha1}", resolved.lastReadTime)
                                            .apply()
                                        SafeProgressManager.getInstance(context).saveProgressWithTimestamp(
                                            bookId = localBook.sha1,
                                            pageIndex = resolved.pageIndex,
                                            totalPages = 0,
                                            textOffset = resolved.charOffset,
                                            timestamp = resolved.lastReadTime
                                        )
                                        Log.d(TAG, "Downloaded cloud progress for ${localBook.title}: page=${resolved.pageIndex}, offset=${resolved.charOffset}/${resolved.totalChars}")
                                    }
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error downloading individual progress file: $itemName", e)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to download progress from cloud", e)
        }
    }

    suspend fun pushSyncManifestToCloud(
        context: Context,
        existingCloudProgress: Map<String, BookProgressPayload> = emptyMap()
    ): Boolean = withContext(Dispatchers.IO) {
        val syncFolder = YandexDiskManager.getSyncFolder(context)
        val token = YandexDiskManager.getToken(context) ?: return@withContext false
        val authHeader = "OAuth $token"
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val database = AppDatabase.getDatabase(context)
            val books = database.bookDao().getBooksWithProgressSync()
            val mergedMap = LinkedHashMap<String, BookProgressPayload>(existingCloudProgress)
            for (book in books) {
                if (!BookReadingStatus.hasStartedReading(book)) continue
                val fileName = book.filePath?.let { File(it).name } ?: "${book.title}.fb2"
                val syncKey = SyncKeyHelper.getSyncKey(fileName, book.sha1)
                if (syncKey.isEmpty()) continue
                val existing = mergedMap[syncKey]
                if (BookReadingStatus.shouldUploadLocalProgress(book, existing)) {
                    mergedMap[syncKey] = BookReadingStatus.buildCloudPayload(book, syncKey)
                }
            }
            val items = mergedMap.values.toList()
            val manifest = SyncManifestPayload(version = 1, lastUpdated = System.currentTimeMillis(), items = items)
            val adapter = YandexDiskHttpClientFactory.moshi.adapter(SyncManifestPayload::class.java)
            val json = adapter.toJson(manifest)
            val cleanPath = YandexDiskPathAndFolderHelper.normalizePath("$syncFolder/sync_index.json")
            val link = try {
                YandexDiskHttpClientFactory.api.getUploadLink(authHeader, cleanPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                if (e.code() == 401) {
                    YandexDiskManager.clearToken(context)
                    return@withContext false
                }
                if (e.code() == 404 || e.code() == 409) {
                    YandexDiskPathAndFolderHelper.initDirectories(authHeader, syncFolder)
                    YandexDiskHttpClientFactory.api.getUploadLink(authHeader, cleanPath)
                } else {
                    throw e
                }
            }
            val uploadResp = YandexDiskHttpClientFactory.api.uploadFile(
                link.href,
                json.toByteArray(StandardCharsets.UTF_8).toRequestBody("application/json".toMediaType())
            )
            if (!uploadResp.isSuccessful) {
                if (uploadResp.code() == 401) YandexDiskManager.clearToken(context)
                Log.e(TAG, "Failed to push sync manifest: HTTP ${uploadResp.code()}")
                return@withContext false
            }
            Log.d(TAG, "Sync manifest successfully pushed to cloud (${items.size} books).")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to push sync manifest", e)
            false
        }
    }

    suspend fun fetchSyncManifestFromCloud(context: Context): SyncManifestPayload? = withContext(Dispatchers.IO) {
        val syncFolder = YandexDiskManager.getSyncFolder(context)
        val token = YandexDiskManager.getToken(context) ?: return@withContext null
        val authHeader = "OAuth $token"
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            val cleanPath = YandexDiskPathAndFolderHelper.normalizePath("$syncFolder/sync_index.json")
            val linkResponse = YandexDiskHttpClientFactory.api.getDownloadLink(authHeader, cleanPath)
            val jsonStr = YandexDiskHttpClientFactory.api.downloadFile(linkResponse.href).use { it.string() }
            if (!jsonStr.isNullOrBlank()) {
                val adapter = YandexDiskHttpClientFactory.moshi.adapter(SyncManifestPayload::class.java)
                return@withContext adapter.fromJson(jsonStr)
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "No sync manifest found on cloud or failed to fetch: ${e.message}")
            null
        }
    }

    suspend fun pushAllProgressToCloud(context: Context) = withContext(Dispatchers.IO) {
        val token = YandexDiskManager.getToken(context) ?: return@withContext
        try {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            pushSyncManifestToCloud(context)
            val database = AppDatabase.getDatabase(context)
            val books = database.bookDao().getStartedBookOffsets()
            for (book in books) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
                pushProgressToCloud(context, book.sha1, book.currentProgressChar)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to push all progress to cloud", e)
        }
    }
}
