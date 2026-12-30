package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import retrofit2.HttpException

internal object YandexDiskPathAndFolderHelper {
    private const val TAG = "YandexDiskManager"

    private enum class PathCheckStatus { EXISTS, NOT_FOUND, ERROR }

    fun normalizePath(path: String): String {
        var p = path.trim()
        if (p.startsWith("disk:")) {
            p = p.substringAfter("disk:")
        }
        if (p.isEmpty()) return "/"
        if (!p.startsWith("/")) {
            p = "/$p"
        }
        while (p.endsWith("/") && p != "/") {
            p = p.substring(0, p.length - 1)
        }
        Log.d(TAG, "normalizePath: input='$path' -> normalized='$p'")
        return p
    }

    suspend fun getFolders(
        context: Context,
        path: String = "/",
        throwOnError: Boolean = false
    ): List<ResourceItem> {
        return withContext(Dispatchers.IO) {
            val token = YandexDiskManager.getToken(context)
                ?: if (throwOnError) throw IllegalStateException("Требуется авторизация Яндекс Диска") else return@withContext emptyList()
            val authHeader = "OAuth $token"
            val cleanPath = normalizePath(path)
            Log.d(TAG, "getFolders: Requesting path='$cleanPath'. Prefix 'disk:' removed.")

            val maskedToken = if (token.length > 8) "${token.take(4)}...${token.takeLast(4)}" else "***"
            Log.d(TAG, "getFolders Auth Header: 'OAuth $maskedToken' (Length: ${token.length})")

            try {
                val response = YandexDiskHttpClientFactory.metadataApi.getResource(authHeader, cleanPath, limit = 500)
                Log.d(TAG, "getFolders API Response: Code 200 (Success) for path='$cleanPath'")
                response.embedded?.items?.filter { it.type == "dir" } ?: emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                val code = e.code()
                val errorBody = e.response()?.errorBody()?.string()
                Log.e(TAG, "getFolders API Error: Code $code, Message: ${e.message()}, Body: $errorBody")
                if (code == 401) {
                    Log.e(TAG, "Token expired/invalid. Clearing token.")
                    YandexDiskManager.clearToken(context)
                }
                if (throwOnError) throw e
                emptyList()
            } catch (e: Exception) {
                Log.e(TAG, "getFolders Connection/Parsing Error: ${e.message}", e)
                if (throwOnError) throw e
                emptyList()
            }
        }
    }

    suspend fun initDirectories(authHeader: String, syncFolder: String) {
        val cleanSyncFolder = normalizePath(syncFolder)
        val progressFolder = normalizePath("$cleanSyncFolder/Progress")
        val segments = progressFolder.split('/').filter { it.isNotEmpty() }
        var current = ""
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            current += "/$segment"
            try {
                val resp = YandexDiskHttpClientFactory.metadataApi.createDirectory(authHeader, current)
                Log.d(TAG, "Directory create status=${resp.code()}: $current")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Directory already exists or could not be created: $current. Error: ${e.message}")
            }
        }
    }

    suspend fun resolveCaseInsensitivePath(context: Context, path: String): String {
        val token = YandexDiskManager.getToken(context) ?: return path
        val authHeader = "OAuth $token"

        val cleanPath = normalizePath(path)
        Log.d(TAG, "resolveCaseInsensitivePath: input='$path' -> cleanPath='$cleanPath'")
        val existsStatus = checkPathExists(context, authHeader, cleanPath)
        if (existsStatus == PathCheckStatus.EXISTS) {
            Log.d(TAG, "resolveCaseInsensitivePath: Path '$cleanPath' exists as-is.")
            return cleanPath
        }
        if (existsStatus == PathCheckStatus.ERROR) {
            Log.w(TAG, "resolveCaseInsensitivePath: Network/auth error checking '$cleanPath', skipping segment walk.")
            return cleanPath
        }

        Log.d(TAG, "resolveCaseInsensitivePath: Path '$cleanPath' does not exist as-is (404). Resolving case-insensitively.")
        val parts = cleanPath.split("/").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "/"

        var currentPath = "/"
        for (part in parts) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            try {
                Log.d(TAG, "resolveCaseInsensitivePath: Resolving part '$part' in currentPath='$currentPath'")
                val response = YandexDiskHttpClientFactory.profileApi.getResource(
                    token = authHeader,
                    path = currentPath,
                    limit = 500,
                    fields = "_embedded.items.name,_embedded.items.type,_embedded.items.path"
                )
                Log.d(TAG, "resolveCaseInsensitivePath API Response: Code 200 (OK)")
                val dirs = response.embedded?.items?.filter { it.type == "dir" } ?: emptyList()
                val matchingDir = dirs.find { it.name.equals(part, ignoreCase = true) }
                if (matchingDir != null) {
                    val rawMatchingPath = matchingDir.path ?: "$currentPath/${matchingDir.name}"
                    currentPath = normalizePath(rawMatchingPath)
                } else {
                    currentPath = if (currentPath == "/") "/$part" else "$currentPath/$part"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                Log.e(TAG, "resolveCaseInsensitivePath API Error: Code ${e.code()}, Body: ${e.response()?.errorBody()?.string()}")
                if (e.code() == 401) {
                    YandexDiskManager.clearToken(context)
                    throw e
                }
                currentPath = if (currentPath == "/") "/$part" else "$currentPath/$part"
            } catch (e: Exception) {
                Log.e(TAG, "resolveCaseInsensitivePath Error resolving path part: $part in $currentPath", e)
                return cleanPath
            }
        }
        val finalPath = normalizePath(currentPath)
        Log.d(TAG, "resolveCaseInsensitivePath: Resolved path from '$path' to '$finalPath'")
        return finalPath
    }

    private suspend fun checkPathExists(context: Context, authHeader: String, path: String): PathCheckStatus {
        val cleanPath = normalizePath(path)
        return try {
            Log.d(TAG, "checkPathExists: Checking cleanPath='$cleanPath'")
            YandexDiskHttpClientFactory.profileApi.getResource(authHeader, cleanPath, limit = 1, fields = "type")
            Log.d(TAG, "checkPathExists: Path '$cleanPath' exists (Code 200)")
            PathCheckStatus.EXISTS
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            Log.d(TAG, "checkPathExists: Path '$cleanPath' HTTP ${e.code()}")
            if (e.code() == 401) {
                YandexDiskManager.clearToken(context)
                throw e
            }
            if (e.code() == 404) PathCheckStatus.NOT_FOUND else PathCheckStatus.ERROR
        } catch (e: Exception) {
            Log.d(TAG, "checkPathExists: Path '$cleanPath' failed: ${e.message}")
            PathCheckStatus.ERROR
        }
    }

    suspend fun getAllFilesFromFolder(
        context: Context?,
        authHeader: String,
        path: String,
        onProgress: ((String) -> Unit)? = null,
        throwOnError: Boolean = false,
        fastMode: Boolean = false
    ): List<ResourceItem> {
        val items = mutableListOf<ResourceItem>()
        var nextUrl: String? = null
        var offset = 0
        val limit = 100 // Safe, standard limit that Yandex definitely supports
        var hasMore = true
        var page = 1
        val maxPages = 2000
        val seenNextUrls = HashSet<String>()
        val seenOffsets = HashSet<Int>()
        val activeApi = if (fastMode) YandexDiskHttpClientFactory.profileApi else YandexDiskHttpClientFactory.metadataApi
        val maxAttempts = if (fastMode) 1 else 3

        val cleanPath = normalizePath(path)
        Log.d(TAG, "getAllFilesFromFolder: Starting listing for path='$cleanPath' (fastMode=$fastMode). Prefix 'disk:' removed.")

        while (hasMore) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            if (page > maxPages) {
                Log.w(TAG, "getAllFilesFromFolder: Reached safety page cap ($maxPages) for '$cleanPath', stopping pagination.")
                break
            }

            val response: ResourceResponse? = try {
                YandexDiskHttpClientFactory.retryWithDelay(maxAttempts = maxAttempts, initialDelayMs = 1500) {
                    val currentNextUrl = nextUrl
                    if (!currentNextUrl.isNullOrBlank()) {
                        Log.d(TAG, "getAllFilesFromFolder: Fetching page $page via _links.next: $currentNextUrl")
                        activeApi.getResourcesByUrl(authHeader, currentNextUrl)
                    } else {
                        Log.d(TAG, "getAllFilesFromFolder: Fetching page $page via path: $cleanPath, limit=$limit, offset=$offset")
                        activeApi.getResource(authHeader, cleanPath, limit = limit, offset = offset)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                val code = e.code()
                val errorBody = e.response()?.errorBody()?.string()
                Log.e(TAG, "getAllFilesFromFolder HTTP Error: Code $code, Body: $errorBody", e)
                if (code == 401 && context != null) {
                    Log.e(TAG, "getAllFilesFromFolder: Token expired/invalid. Clearing token.")
                    YandexDiskManager.clearToken(context)
                }
                if (throwOnError && code != 404) {
                    throw e
                }
                null
            } catch (e: Exception) {
                Log.e(TAG, "getAllFilesFromFolder Error: ${e.message}", e)
                if (throwOnError) {
                    throw e
                }
                null
            }

            if (response == null) {
                Log.e(TAG, "getAllFilesFromFolder: Failed to load page $page after retries. Stopping pagination.")
                hasMore = false
                break
            }

            val embedded = response.embedded
            val pageItems = embedded?.items ?: emptyList()
            Log.d(TAG, "getAllFilesFromFolder: Page $page fetched, received ${pageItems.size} items from API (before filtering).")

            if (pageItems.isEmpty()) {
                Log.d(TAG, "getAllFilesFromFolder: Page $page is empty. Stopping pagination.")
                hasMore = false
            } else {
                val fileItems = pageItems.filter { it.type == "file" }
                items.addAll(fileItems)
                offset += pageItems.size

                val total = embedded?.total ?: 0
                Log.d(TAG, "getAllFilesFromFolder: Added ${fileItems.size} files. Total gathered so far: ${items.size}. Total files in folder: $total")

                if (total > 0) {
                    onProgress?.invoke("Загрузка файлов из облака: получено ${items.size} из $total...")
                } else {
                    onProgress?.invoke("Загрузка файлов из облака: получено ${items.size}...")
                }

                // Retrieve _links.next link if available
                val nextLinkObj = response.links?.get("next") ?: embedded?.links?.get("next")
                val candidateNextUrl = nextLinkObj?.href

                if (!candidateNextUrl.isNullOrBlank() && seenNextUrls.add(candidateNextUrl)) {
                    nextUrl = candidateNextUrl
                    page++
                    hasMore = true
                } else {
                    // Fallback pagination when _links.next is missing or already seen
                    nextUrl = null
                    val returnedLimit = embedded?.limit ?: limit
                    hasMore = if (total > 0) {
                        offset < total
                    } else {
                        pageItems.size >= returnedLimit
                    }
                    if (hasMore && !seenOffsets.add(offset)) {
                        Log.w(TAG, "getAllFilesFromFolder: Detected repeated offset=$offset, stopping pagination.")
                        hasMore = false
                    }
                    if (hasMore) {
                        page++
                    }
                }
            }
        }

        Log.d(TAG, "getAllFilesFromFolder: Completed. Total files found: ${items.size}.")
        return items
    }
}
