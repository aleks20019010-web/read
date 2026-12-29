package com.nightread.app.scanner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.nightread.app.data.BookCache
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.scanner.processors.ZipProcessor
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal object LibraryFileDiscoveryHelper {
    private const val TAG = "LibraryScanner"
    private const val MAX_FILES_TO_SCAN = 10000
    private const val MAX_SCAN_DEPTH = 6
    internal const val MAX_FILE_SIZE_BYTES = 100L * 1024 * 1024 // 100 MB

    private val EXCLUDE_PATHS = setOf(
        "android", "data", "obb", "cache", "system",
        "proc", "sys", "root", ".thumbnails",
        "dcim", "pictures", "movies", "music",
        "notifications", "ringtones", "podcasts",
        "alarms", "audiobooks", "backup", "backups"
    )

    private val SKIP_FILE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "svg",
        "mp4", "mkv", "avi", "mov", "webm", "3gp",
        "mp3", "m4a", "wav", "ogg", "flac", "aac", "opus",
        "apk", "xapk", "obb", "so", "dex", "odex",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "txt", "log", "json", "xml", "html", "htm", "css", "js", "db", "db-wal", "db-shm",
        "nomedia", "tmp", "bak", "part", "crdownload"
    )

    fun normalizePathFast(path: String): String {
        var result = if (path.startsWith("file://")) {
            Uri.parse(path).path ?: path.removePrefix("file://")
        } else {
            path
        }
        while (result.contains("//")) {
            result = result.replace("//", "/")
        }
        result = when {
            result.startsWith("/sdcard/") -> "/storage/emulated/0/" + result.removePrefix("/sdcard/")
            result.startsWith("/mnt/sdcard/") -> "/storage/emulated/0/" + result.removePrefix("/mnt/sdcard/")
            result.startsWith("/storage/self/primary/") -> "/storage/emulated/0/" + result.removePrefix("/storage/self/primary/")
            else -> result
        }
        return result
    }

    fun normalizePathKey(path: String): String = normalizePathFast(path).lowercase()

    fun hasSupportedBookExtension(fileName: String): Boolean {
        val dotIdx = fileName.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx == fileName.length - 1) return false
        val ext = fileName.substring(dotIdx + 1).lowercase()
        return ext == "fb2" || ext == "epub" || ext == "fb3" ||
            ext == "mobi" || ext == "azw" || ext == "azw3" ||
            ext == "fbz" || ext == "zip"
    }

    fun isValidBookCandidate(
        file: File,
        nonBookZipCache: MutableSet<String>,
        onZipCacheDirty: () -> Unit
    ): Boolean {
        return try {
            val name = file.name.lowercase()
            val dotIdx = name.lastIndexOf('.')
            if (dotIdx <= 0 || dotIdx == name.length - 1) return false
            val extension = name.substring(dotIdx + 1)

            when (extension) {
                "fb2", "epub", "fb3", "mobi", "azw", "azw3", "fbz" -> {
                    if (!file.isFile || !file.canRead()) return false
                    val len = file.length()
                    len > 0L && len <= MAX_FILE_SIZE_BYTES
                }
                "zip" -> {
                    if (!file.isFile || !file.canRead()) return false
                    val len = file.length()
                    if (len <= 0L || len > MAX_FILE_SIZE_BYTES) return false
                    if (name.endsWith(".fb2.zip") || name.endsWith(".fb3.zip")) return true

                    val cacheKey = "${file.absolutePath}|$len|${file.lastModified()}"
                    if (cacheKey in nonBookZipCache) return false

                    val hasBook = ZipProcessor.hasSupportedBookInside(file)
                    if (!hasBook) {
                        nonBookZipCache.add(cacheKey)
                        onZipCacheDirty()
                    }
                    hasBook
                }
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun scanFilesWithProgress(
        context: Context,
        scanPrefs: ScannerPreferences,
        progressManager: ProgressManager,
        memoryMonitor: MemoryMonitor,
        isScanning: AtomicBoolean,
        fullScan: Boolean,
        silent: Boolean,
        existingPaths: Set<String>,
        bookCacheByPath: Map<String, BookCache> = emptyMap(),
        knownBookDirs: Collection<File> = emptyList()
    ): List<File> {
        val foundByPath = LinkedHashMap<String, File>()
        val nonBookZipCache = scanPrefs.getNonBookZipCache()
        var nonBookZipCacheDirty = false

        if (!silent) {
            progressManager.forceUpdate {
                it.copy(phase = ScanPhase.SCANNING_FILES, overallProgress = 5, currentFile = "Быстрый поиск книг...")
            }
        }

        // Step 1: Ultra-fast MediaStore query across entire device (~50-150ms)
        val mediaStoreCandidates = queryMediaStoreBookFiles(context)
        for (file in mediaStoreCandidates) {
            if (!isScanning.get()) throw CancellationException()
            if (foundByPath.size >= MAX_FILES_TO_SCAN) break
            val normPath = normalizePathFast(file.absolutePath)
            val normKey = normPath.lowercase()
            if (foundByPath.containsKey(normKey)) continue

            // Already indexed in DB: include in total count without any stat/zip checks
            if (normPath in existingPaths || file.absolutePath in existingPaths || normKey in existingPaths) {
                foundByPath[normKey] = file
                continue
            }

            // Already cached as unchanged duplicate/skipped/error: skip expensive zip inspection
            val cached = bookCacheByPath[normKey]
            if (cached != null && file.length() == cached.fileSize && file.lastModified() <= cached.lastScanned) {
                foundByPath[normKey] = file
                continue
            }

            if (isValidBookCandidate(file, nonBookZipCache) { nonBookZipCacheDirty = true }) {
                foundByPath[normKey] = file
            }
        }

        // Step 2: Fast targeted directory scan (catches newly downloaded files not yet indexed by MediaStore,
        // app-internal folders, Telegram, custom Yandex download folder, known book parent dirs, and root on fullScan)
        val rootDirs = getScanDirectories(
            context = context,
            includeRootStorage = fullScan,
            knownBookDirs = knownBookDirs
        )
        Log.d(TAG, "MediaStore found ${foundByPath.size} files; scanning ${rootDirs.size} directories (fullScan=$fullScan)")

        val visitedDirs = HashSet<String>()
        for ((index, rootDir) in rootDirs.withIndex()) {
            if (!isScanning.get()) throw CancellationException()
            if (foundByPath.size >= MAX_FILES_TO_SCAN) {
                Log.w(TAG, "Reached max files limit: $MAX_FILES_TO_SCAN")
                break
            }

            if (!rootDir.exists() || !rootDir.canRead()) continue

            if (!silent) {
                val scanProgress = 5 + ((index.toFloat() / rootDirs.size.coerceAtLeast(1)) * 15).toInt()
                progressManager.update {
                    it.copy(
                        phaseProgress = scanProgress,
                        currentFile = "Поиск: ${rootDir.name} (найдено: ${foundByPath.size})"
                    )
                }
            }

            try {
                scanDirectory(
                    directory = rootDir,
                    isScanning = isScanning,
                    foundByPath = foundByPath,
                    existingPaths = existingPaths,
                    bookCacheByPath = bookCacheByPath,
                    nonBookZipCache = nonBookZipCache,
                    onZipCacheDirty = { nonBookZipCacheDirty = true },
                    depth = 0,
                    visitedPaths = visitedDirs
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                Log.e(TAG, "Security exception scanning: ${rootDir.absolutePath}", e)
            } catch (e: Throwable) {
                Log.e(TAG, "Error scanning: ${rootDir.absolutePath}", e)
            }
        }

        if (nonBookZipCacheDirty) {
            scanPrefs.saveNonBookZipCache(nonBookZipCache)
        }

        val uniqueFiles = foundByPath.values.toList()
        Log.d(TAG, "Found ${uniqueFiles.size} unique book files")

        if (!silent) {
            progressManager.forceUpdate {
                it.copy(
                    phase = ScanPhase.SCANNING_FILES,
                    phaseProgress = 100,
                    overallProgress = 20,
                    booksFound = uniqueFiles.size,
                    currentFile = "Найдено книг: ${uniqueFiles.size}",
                    memoryUsed = memoryMonitor.getMemoryStatus()
                )
            }
        }

        return uniqueFiles
    }

    private fun queryMediaStoreBookFiles(context: Context): List<File> {
        val results = ArrayList<File>()
        try {
            val uri = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(MediaStore.Files.FileColumns.DATA)
            val col = MediaStore.Files.FileColumns.DATA
            val selection = "$col LIKE '%.fb2' OR $col LIKE '%.epub' OR $col LIKE '%.fb3' OR " +
                "$col LIKE '%.mobi' OR $col LIKE '%.azw' OR $col LIKE '%.azw3' OR " +
                "$col LIKE '%.fbz' OR $col LIKE '%.zip'"
            context.contentResolver.query(uri, projection, selection, null, null)?.use { cursor ->
                val dataIdx = cursor.getColumnIndex(col)
                if (dataIdx >= 0) {
                    while (cursor.moveToNext() && results.size < MAX_FILES_TO_SCAN) {
                        val path = cursor.getString(dataIdx) ?: continue
                        if (path.isBlank()) continue
                        val lower = path.lowercase()
                        if (lower.contains("/android/data/") || lower.contains("/android/obb/") || lower.contains("/.thumbnails/")) {
                            continue
                        }
                        if (!hasSupportedBookExtension(path)) continue
                        val file = File(path)
                        if (file.exists()) {
                            results.add(file)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "MediaStore query failed, falling back to directory scan: ${e.message}")
        }
        return results
    }

    private fun scanDirectory(
        directory: File,
        isScanning: AtomicBoolean,
        foundByPath: LinkedHashMap<String, File>,
        existingPaths: Set<String>,
        bookCacheByPath: Map<String, BookCache>,
        nonBookZipCache: MutableSet<String>,
        onZipCacheDirty: () -> Unit,
        depth: Int = 0,
        visitedPaths: MutableSet<String> = mutableSetOf()
    ) {
        if (!isScanning.get() || foundByPath.size >= MAX_FILES_TO_SCAN || depth > MAX_SCAN_DEPTH) return

        try {
            val canonicalPath = try {
                directory.canonicalPath
            } catch (_: Throwable) {
                directory.absolutePath
            }

            if (!visitedPaths.add(canonicalPath)) return
            if (!directory.exists() || !directory.isDirectory || !directory.canRead()) return

            val entries = try {
                directory.listFiles()
            } catch (_: Throwable) {
                null
            } ?: return

            for (entry in entries) {
                if (!isScanning.get() || foundByPath.size >= MAX_FILES_TO_SCAN) break

                try {
                    val name = entry.name
                    if (name.startsWith(".")) continue

                    // Fast string extension check BEFORE expensive FUSE isFile/length/canRead syscalls
                    if (hasSupportedBookExtension(name)) {
                        val normPath = normalizePathFast(entry.absolutePath)
                        val normKey = normPath.lowercase()
                        if (!foundByPath.containsKey(normKey)) {
                            if (normPath in existingPaths || entry.absolutePath in existingPaths || normKey in existingPaths) {
                                foundByPath[normKey] = entry
                            } else {
                                val cached = bookCacheByPath[normKey]
                                if (cached != null && entry.length() == cached.fileSize && entry.lastModified() <= cached.lastScanned) {
                                    foundByPath[normKey] = entry
                                } else if (isValidBookCandidate(entry, nonBookZipCache, onZipCacheDirty)) {
                                    foundByPath[normKey] = entry
                                }
                            }
                        }
                        continue
                    }

                    // Skip obvious non-directory files (names with common non-book extensions) without FUSE stat
                    val dotIdx = name.lastIndexOf('.')
                    if (dotIdx > 0 && dotIdx < name.length - 1) {
                        val ext = name.substring(dotIdx + 1).lowercase()
                        if (ext in SKIP_FILE_EXTENSIONS) continue
                    }

                    if (entry.isDirectory) {
                        val dirLower = name.lowercase()
                        if (!EXCLUDE_PATHS.contains(dirLower)) {
                            scanDirectory(
                                directory = entry,
                                isScanning = isScanning,
                                foundByPath = foundByPath,
                                existingPaths = existingPaths,
                                bookCacheByPath = bookCacheByPath,
                                nonBookZipCache = nonBookZipCache,
                                onZipCacheDirty = onZipCacheDirty,
                                depth = depth + 1,
                                visitedPaths = visitedPaths
                            )
                        }
                    }
                } catch (_: Throwable) {
                    // skip problematic entries
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Security exception: ${directory.absolutePath}", e)
        } catch (e: StackOverflowError) {
            Log.e(TAG, "Stack overflow: ${directory.absolutePath}", e)
        } catch (e: Throwable) {
            Log.e(TAG, "Error scanning: ${directory.absolutePath}", e)
        }
    }

    private fun getScanDirectories(
        context: Context,
        includeRootStorage: Boolean,
        knownBookDirs: Collection<File> = emptyList()
    ): List<File> {
        val dirs = mutableListOf<File>()
        val seenPaths = mutableSetOf<String>()

        fun addDirectory(dir: File) {
            try {
                if (!dir.exists() || !dir.isDirectory) return
                val canonicalPath = dir.canonicalPath
                if (seenPaths.add(canonicalPath)) {
                    val isAccessible = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        dir.canRead() &&
                            !dir.absolutePath.contains("/Android/data") &&
                            !dir.absolutePath.contains("/Android/obb")
                    } else {
                        dir.canRead()
                    }
                    if (isAccessible) {
                        dirs.add(dir)
                    }
                }
            } catch (_: Exception) {
                // skip
            }
        }

        var externalStorageCanonical: String? = null
        try {
            val externalStorage = Environment.getExternalStorageDirectory()
            externalStorageCanonical = runCatching { externalStorage.canonicalPath }.getOrNull()

            // Priority book/download folders first (scanned in both incremental & full scans)
            val bookDirs = listOf(
                "Books", "books", "Книги", "книги",
                "Download", "Downloads", "Загрузки",
                "Documents", "Документы",
                "Ebooks", "eBooks", "Library", "library",
                "FB2", "EPUB", "MOBI", "FictionBook",
                "Read", "Reading", "Чтение",
                "Telegram", "Telegram/Telegram Documents",
                "Download/Telegram"
            )
            for (dirName in bookDirs) {
                addDirectory(File(externalStorage, dirName))
            }

            // Custom sync download folder if configured
            try {
                val customUriStr = SyncSettingsManager.getDownloadFolderUri(context)
                if (customUriStr != null) {
                    val resolved = SyncSettingsManager.resolveUriToPath(context, Uri.parse(customUriStr))
                    if (resolved != null) addDirectory(File(resolved))
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Failed resolving custom download folder URI", e)
            }

            // Known folders where books already live on this device (skipping storage root itself unless includeRootStorage=true)
            for (knownDir in knownBookDirs) {
                val knownCanonical = runCatching { knownDir.canonicalPath }.getOrNull()
                if (knownCanonical != null && knownCanonical != externalStorageCanonical) {
                    addDirectory(knownDir)
                }
            }

            // Only walk the entire storage root during explicit full scans
            if (includeRootStorage) {
                addDirectory(externalStorage)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting external storage", e)
        }

        try {
            val appDirs = context.getExternalFilesDirs(null)
            for (dir in appDirs) {
                if (dir != null) {
                    addDirectory(dir)
                    if (includeRootStorage) {
                        val absPath = dir.absolutePath
                        val androidDataIdx = absPath.indexOf("/Android/data")
                        if (androidDataIdx > 0) {
                            val volumeRoot = File(absPath.substring(0, androidDataIdx))
                            addDirectory(volumeRoot)
                        }
                    }
                }
            }

            if (context.filesDir != null) {
                addDirectory(File(context.filesDir, "books"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting app directories", e)
        }

        return dirs
    }
}
