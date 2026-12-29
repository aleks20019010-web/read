package com.nightread.app.data

import android.content.Context
import android.util.Log
import com.nightread.app.scanner.processors.ZipProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import retrofit2.HttpException
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal data class CloudDeletionItem(
    val path: String,
    val cacheKey: String,
    val sha1: String?,
    val fileName: String
)

internal data class CloudAnalysisPlan(
    val toUploadBooks: List<BookEntity>,
    val toDownloadPaths: List<String>,
    val toDeleteCloudBooks: List<CloudDeletionItem>,
    val cloudFileByPath: Map<String, ResourceItem>
)

internal object SyncCloudAnalysisHelper {
    private const val TAG = "SYNC_ORCHESTRATOR"

    suspend fun analyzeAndPlanTransfers(
        context: Context,
        backend: SyncBackend,
        providerLabel: String,
        syncFolder: String,
        sha1Extractor: Sha1Extractor,
        cacheManager: SyncCacheManager,
        progressTracker: SyncProgressTracker,
        allLocalBooks: List<BookEntity>,
        localBooksBySha1: Map<String, BookEntity>,
        deletedSha1s: Set<String>,
        deletedFileNames: Set<String>,
        checkCancellation: suspend () -> Unit
    ): CloudAnalysisPlan {
        // Stage 1: Получение списка файлов
        checkCancellation()
        progressTracker.startStage("Получение списка файлов", 0, "Получение списка файлов ($providerLabel)...")
        val cloudFiles = try {
            backend.listFiles(context, syncFolder).filter { item ->
                val name = item.name.lowercase()
                BookFormatHelper.isSupported(name) || name.endsWith(".zip")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "[$providerLabel] Stage 1: Failed to retrieve file list from $syncFolder", e)
            throw Exception("Не удалось получить список файлов ($providerLabel): ${e.localizedMessage}", e)
        }
        Log.d(TAG, "[$providerLabel] Found ${cloudFiles.size} candidate files in $syncFolder")

        val filteredCloudFiles = cloudFiles.filter {
            BookFormatHelper.isCloudBookCandidate(it.name, it.size)
        }
        val cloudFileByPath = filteredCloudFiles.associateBy { backend.normalizePath(it.path) }

        if (filteredCloudFiles.isEmpty()) {
            progressTracker.finishStage("Сравнение с библиотекой", "Книг в папке $providerLabel не найдено.")
        }

        // Stage 2: Анализ файлов (вычисление или получение SHA-1 из кэша)
        progressTracker.startStage("Анализ файлов", filteredCloudFiles.size, "Анализ файлов ($providerLabel)...")
        val cloudSha1Map = ConcurrentHashMap<String, String>()
        val cloudSha1ToPath = ConcurrentHashMap<String, String>()
        val nonBookCloudPaths = ConcurrentHashMap.newKeySet<String>()

        val processedCount = AtomicInteger(0)
        val semaphore = Semaphore(8)

        val localBooksMapByName = HashMap<String, String>(allLocalBooks.size * 2)
        for (b in allLocalBooks) {
            val sha = b.sha1
            val fn = b.filePath?.let { File(it).name.lowercase(Locale.ROOT) } ?: ""
            if (fn.isNotEmpty() && sha.isNotEmpty()) {
                localBooksMapByName[fn] = sha
                val fnNoExt = fn.substringBeforeLast(".")
                localBooksMapByName[fnNoExt] = sha
                if (fnNoExt.endsWith(".fb2")) {
                    localBooksMapByName[fnNoExt.substringBeforeLast(".fb2")] = sha
                }
            }
        }

        coroutineScope {
            val jobs = filteredCloudFiles.map { file ->
                async {
                    semaphore.withPermit {
                        checkCancellation()

                        val normalizedPath = backend.normalizePath(file.path)
                        val cacheKey = backend.cachePathKey(normalizedPath)
                        val fileLowerName = file.name.lowercase(Locale.ROOT)
                        val fileBaseName = fileLowerName.substringBeforeLast(".")
                        val fileBaseNoFb2 = if (fileBaseName.endsWith(".fb2")) fileBaseName.substringBeforeLast(".fb2") else fileBaseName

                        try {
                            var sha1: String? = null

                            // 1. Проверяем кэш
                            val cachedEntry = cacheManager.getByPath(cacheKey)
                            val cachedSha = cachedEntry?.sha1 ?: ""
                            val cachedSize = cachedEntry?.size ?: 0L
                            val cloudSize = file.size ?: 0L
                            val sizeMatches = cachedSize == 0L || cloudSize == 0L || cachedSize == cloudSize
                            val modMatches = cachedEntry?.lastModified.isNullOrEmpty() || file.modified.isNullOrEmpty() || cachedEntry?.lastModified == file.modified
                            if (cachedEntry != null && cachedSha == CloudFileCache.NON_BOOK_MARKER && sizeMatches && modMatches) {
                                nonBookCloudPaths.add(normalizedPath)
                                return@withPermit
                            }
                            val isValidSha = cachedSha.isNotEmpty() &&
                                cachedSha != CloudFileCache.NON_BOOK_MARKER &&
                                cachedSha != fileLowerName &&
                                !cachedSha.endsWith(".epub", ignoreCase = true) &&
                                !cachedSha.contains("/")
                            if (cachedEntry != null && isValidSha && sizeMatches && modMatches) {
                                sha1 = cachedEntry.sha1
                            }

                            // 2. Проверяем локальные книги по совпадению имени
                            if (sha1 == null) {
                                val matchedSha1 = localBooksMapByName[fileLowerName]
                                    ?: localBooksMapByName[fileBaseName]
                                    ?: localBooksMapByName[fileBaseNoFb2]

                                if (matchedSha1 != null) {
                                    sha1 = matchedSha1
                                    cacheManager.save(sha1, cacheKey, file.modified ?: "", file.size ?: 0L)
                                    Log.d(TAG, "[$providerLabel] Matched local book by filename for ${file.name}: $sha1")
                                }
                            }

                            // 3. Скачиваем временно для вычисления SHA-1
                            val likelyDeletedByFilename = fileLowerName in deletedFileNames ||
                                deletedFileNames.any { isFb2OrFb3ZipCompatible(file.name, it) }
                            if (sha1 == null && !likelyDeletedByFilename) {
                                Log.d(TAG, "[$providerLabel] Analyzing cloud file SHA-1: ${file.name}")
                                val tempFile = File(context.cacheDir, "temp_sha_${System.currentTimeMillis()}_${UUID.randomUUID()}_${file.name}")
                                try {
                                    val success = backend.downloadFile(context, normalizedPath, tempFile)
                                    if (success) {
                                        val isGenericZip = fileLowerName.endsWith(".zip") &&
                                            !fileLowerName.endsWith(".fb2.zip") &&
                                            !fileLowerName.endsWith(".fb3.zip")
                                        val finalSize = file.size?.takeIf { it > 0L } ?: tempFile.length()
                                        if (isGenericZip && !ZipProcessor.hasSupportedBookInside(tempFile)) {
                                            nonBookCloudPaths.add(normalizedPath)
                                            cacheManager.save(CloudFileCache.NON_BOOK_MARKER, cacheKey, file.modified ?: "", finalSize)
                                        } else {
                                            sha1 = sha1Extractor.extractSha1(tempFile)
                                            if (!sha1.isNullOrEmpty()) {
                                                cacheManager.save(sha1, cacheKey, file.modified ?: "", finalSize)
                                            } else if (isGenericZip) {
                                                nonBookCloudPaths.add(normalizedPath)
                                                cacheManager.save(CloudFileCache.NON_BOOK_MARKER, cacheKey, file.modified ?: "", finalSize)
                                            }
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: HttpException) {
                                    if (e.code() == 401 || e.code() == 403) throw e
                                    Log.e(TAG, "[$providerLabel] HTTP ${e.code()} analyzing SHA-1 for ${file.name}", e)
                                } catch (e: Exception) {
                                    if (e.message?.contains("401") == true) throw e
                                    Log.e(TAG, "[$providerLabel] Error calculating SHA-1 for ${file.name}", e)
                                } finally {
                                    try {
                                        if (tempFile.exists()) tempFile.delete()
                                    } catch (_: Exception) {
                                    }
                                }
                            }

                            if (!sha1.isNullOrEmpty() && sha1 != CloudFileCache.NON_BOOK_MARKER) {
                                cloudSha1Map[normalizedPath] = sha1
                                cloudSha1ToPath[sha1] = normalizedPath
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            SyncErrorHandler.logError("SyncOrchestrator Stage 2 ($providerLabel)", e, true)
                        } finally {
                            val processed = processedCount.incrementAndGet()
                            synchronized(progressTracker) {
                                progressTracker.updateProgress(
                                    processed,
                                    filteredCloudFiles.size,
                                    "Анализ файлов ($providerLabel): $processed из ${filteredCloudFiles.size}"
                                )
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }

        // Stage 3: Сравнение с локальной библиотекой
        checkCancellation()
        progressTracker.startStage("Сравнение с библиотекой", 0, "Сравнение с библиотекой ($providerLabel)...")

        val localBooksByLowerFileName = HashMap<String, BookEntity>(allLocalBooks.size)
        for (b in allLocalBooks) {
            val fn = b.filePath?.let { File(it).name.lowercase(Locale.ROOT) }
            if (!fn.isNullOrEmpty() && !localBooksByLowerFileName.containsKey(fn)) {
                localBooksByLowerFileName[fn] = b
            }
        }
        val toDownloadPaths = mutableListOf<String>()
        val toDeleteCloudBooks = mutableListOf<CloudDeletionItem>()
        val cloudKeysSet = mutableSetOf<String>()
        val matchedLocalSha1s = mutableSetOf<String>()
        val cloudNamesLower = mutableSetOf<String>()
        val cloudNamesRaw = mutableListOf<String>()

        for (cloudFile in filteredCloudFiles) {
            val normalizedPath = backend.normalizePath(cloudFile.path)
            val cacheKey = backend.cachePathKey(normalizedPath)
            if (normalizedPath in nonBookCloudPaths) continue
            val cloudSha1 = cloudSha1Map[normalizedPath]
            if (!cloudSha1.isNullOrEmpty()) cloudKeysSet.add(cloudSha1)

            val cloudName = cloudFile.name
            val cloudNameLower = cloudName.lowercase(Locale.ROOT)
            val isUnverifiedGenericZip = cloudSha1.isNullOrEmpty() &&
                cloudNameLower.endsWith(".zip") &&
                !cloudNameLower.endsWith(".fb2.zip") &&
                !cloudNameLower.endsWith(".fb3.zip")
            if (isUnverifiedGenericZip) continue
            cloudNamesLower.add(cloudNameLower)
            cloudNamesRaw.add(cloudName)

            var matchedBook: BookEntity? = null

            if (!cloudSha1.isNullOrEmpty()) {
                matchedBook = localBooksBySha1[cloudSha1]
            }
            if (matchedBook == null) {
                matchedBook = localBooksByLowerFileName[cloudNameLower]
            }
            if (matchedBook == null) {
                matchedBook = allLocalBooks.firstOrNull { b ->
                    val fn = b.filePath?.let { File(it).name } ?: ""
                    fn.isNotEmpty() && isFb2OrFb3ZipCompatible(cloudName, fn)
                }
            }
            if (matchedBook == null) {
                val cloudStemNorm = BookDeduplicator.normalizeTitle(cloudName)
                if (cloudStemNorm.isNotEmpty() && !BookDeduplicator.isGenericOrNumericTitle(cloudStemNorm)) {
                    matchedBook = allLocalBooks.firstOrNull { b ->
                        val bTitleNorm = BookDeduplicator.normalizeTitle(b.title)
                        bTitleNorm.isNotEmpty() &&
                            !BookDeduplicator.isGenericOrNumericTitle(bTitleNorm) &&
                            bTitleNorm == cloudStemNorm
                    }
                }
            }

            if (matchedBook != null) {
                matchedLocalSha1s.add(matchedBook.sha1)
                if (cloudSha1 != matchedBook.sha1) {
                    try {
                        cacheManager.save(matchedBook.sha1, cacheKey, cloudFile.modified ?: "", cloudFile.size ?: 0L)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error updating cacheManager for matched book $cloudName", e)
                    }
                }
                val rawMatchedPath = matchedBook.filePath.orEmpty()
                val hasLocalFile = rawMatchedPath.startsWith("content://") ||
                    (rawMatchedPath.isNotBlank() && File(rawMatchedPath.removePrefix("file://")).let { it.exists() && it.length() > 0L })
                if (!hasLocalFile) {
                    Log.w(TAG, "[$providerLabel] Matched local book '${matchedBook.title}' is missing physical file ($rawMatchedPath), scheduling cloud re-download")
                    toDownloadPaths.add(normalizedPath)
                }
            } else {
                val deletedBySha1 = !cloudSha1.isNullOrEmpty() && cloudSha1 in deletedSha1s
                val deletedByName = cloudSha1.isNullOrEmpty() && (
                    cloudNameLower in deletedFileNames ||
                        deletedFileNames.any { isFb2OrFb3ZipCompatible(cloudName, it) }
                    )
                if (deletedBySha1 || deletedByName) {
                    Log.d(TAG, "[$providerLabel] Skipping deleted book from cloud download and marking for deletion: $cloudName")
                    toDeleteCloudBooks.add(
                        CloudDeletionItem(
                            path = normalizedPath,
                            cacheKey = cacheKey,
                            sha1 = cloudSha1,
                            fileName = cloudName
                        )
                    )
                } else {
                    toDownloadPaths.add(normalizedPath)
                }
            }
        }

        // Also check if any deletedSha1 has cached paths present in this cloud folder
        try {
            val cachedDeleted = cacheManager.getBySha1s(deletedSha1s.toList())
            for (cached in cachedDeleted) {
                val normCached = backend.normalizePath(cached.path)
                if (cloudFileByPath.containsKey(normCached) && toDeleteCloudBooks.none { it.path == normCached }) {
                    val fileItem = cloudFileByPath[normCached]
                    toDeleteCloudBooks.add(
                        CloudDeletionItem(
                            path = normCached,
                            cacheKey = backend.cachePathKey(normCached),
                            sha1 = cached.sha1,
                            fileName = fileItem?.name ?: File(normCached).name
                        )
                    )
                    Log.d(TAG, "[$providerLabel] Matched deleted book by cache: ${cached.path} (${cached.sha1})")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[$providerLabel] Error checking cached deleted books", e)
        }

        val toUploadBooks = allLocalBooks.filter { book ->
            val path = book.filePath ?: return@filter false
            val localFile = File(path)
            if (!localFile.exists() || !localFile.isFile) return@filter false
            val fnRaw = localFile.name
            val fnLower = fnRaw.lowercase(Locale.ROOT)
            if (fnLower.endsWith(".zip") && !fnLower.endsWith(".fb2.zip") && !fnLower.endsWith(".fb3.zip")) {
                if (!ZipProcessor.hasSupportedBookInside(localFile)) {
                    return@filter false
                }
            }
            val sha = book.sha1
            val alreadyMatched = matchedLocalSha1s.contains(sha) || cloudKeysSet.contains(sha)
            val nameInCloud = fnRaw.isNotEmpty() && (cloudNamesLower.contains(fnLower) || cloudNamesRaw.any { isFb2OrFb3ZipCompatible(it, fnRaw) })
            !alreadyMatched && !nameInCloud
        }

        return CloudAnalysisPlan(
            toUploadBooks = toUploadBooks,
            toDownloadPaths = toDownloadPaths,
            toDeleteCloudBooks = toDeleteCloudBooks,
            cloudFileByPath = cloudFileByPath
        )
    }

    private fun isFb2OrFb3ZipCompatible(cloudName: String, localName: String): Boolean {
        val cLower = cloudName.lowercase(Locale.ROOT)
        val lLower = localName.lowercase(Locale.ROOT)
        if (cLower == lLower) return true

        val cFb2Base = when {
            cLower.endsWith(".fb2.zip") -> cLower.removeSuffix(".fb2.zip")
            cLower.endsWith(".fb2") -> cLower.removeSuffix(".fb2")
            else -> null
        }
        val lFb2Base = when {
            lLower.endsWith(".fb2.zip") -> lLower.removeSuffix(".fb2.zip")
            lLower.endsWith(".fb2") -> lLower.removeSuffix(".fb2")
            else -> null
        }
        if (cFb2Base != null && lFb2Base != null && cFb2Base == lFb2Base) {
            return true
        }

        val cFb3Base = when {
            cLower.endsWith(".fb3.zip") -> cLower.removeSuffix(".fb3.zip")
            cLower.endsWith(".fb3") -> cLower.removeSuffix(".fb3")
            else -> null
        }
        val lFb3Base = when {
            lLower.endsWith(".fb3.zip") -> lLower.removeSuffix(".fb3.zip")
            lLower.endsWith(".fb3") -> lLower.removeSuffix(".fb3")
            else -> null
        }
        if (cFb3Base != null && lFb3Base != null && cFb3Base == lFb3Base) {
            return true
        }

        return false
    }
}
