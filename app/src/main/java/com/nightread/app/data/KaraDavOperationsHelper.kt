package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLException

internal object KaraDavOperationsHelper {
    private const val TAG = "KaraDavManager"

    suspend fun testConnection(config: KaraDavConfig, context: Context? = null): KaraDavTestResult = withContext(Dispatchers.IO) {
        val normalized = config.copy(
            serverUrl = KaraDavConfigStore.normalizeServerUrl(config.serverUrl),
            syncFolder = KaraDavConfigStore.normalizePath(config.syncFolder)
        )
        val parsedUrl = normalized.serverUrl.toHttpUrlOrNull()
        if (normalized.serverUrl.isBlank() || parsedUrl == null) {
            return@withContext KaraDavTestResult(
                success = false,
                message = "Укажите корректный адрес сервера (например, http://192.168.1.100:8080)"
            )
        }

        // Reset digest cache while testing explicit credentials
        KaraDavHttpClientHelper.invalidateClientCache()

        val vpnActive = context?.let { SyncNetworkChecker(it).isVpnActive() } == true
        val isLanHost = KaraDavHttpClientHelper.isPrivateOrLocalHost(parsedUrl.host)

        try {
            val rootUrl = KaraDavHttpClientHelper.buildUrl(normalized, "/", isCollection = true)
            val rootError: KaraDavTestResult? = KaraDavHttpClientHelper.executeDavCall(context, normalized) { client, forceClose ->
                val rootReqBuilder = Request.Builder()
                    .url(rootUrl)
                    .method("PROPFIND", KaraDavProtocolHelper.PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                    .header("Depth", "0")
                KaraDavHttpClientHelper.applyConnectionClose(rootReqBuilder, forceClose)

                KaraDavHttpClientHelper.awaitCancellable(client.newCall(rootReqBuilder.build())).use { resp ->
                    when (resp.code) {
                        401 -> KaraDavTestResult(
                            success = false,
                            message = "Ошибка авторизации (401): неверный логин или пароль"
                        )
                        403 -> KaraDavTestResult(
                            success = false,
                            message = "Доступ запрещён (403)"
                        )
                        !in 200..299 -> KaraDavTestResult(
                            success = false,
                            message = "Сервер ответил ошибкой HTTP ${resp.code}"
                        )
                        else -> null
                    }
                }
            }
            if (rootError != null) {
                return@withContext rootError
            }

            // Now inspect target sync folder
            val folderUrl = KaraDavHttpClientHelper.buildUrl(normalized, normalized.syncFolder, isCollection = true)
            return@withContext KaraDavHttpClientHelper.executeDavCall(context, normalized) { client, forceClose ->
                val folderReqBuilder = Request.Builder()
                    .url(folderUrl)
                    .method("PROPFIND", KaraDavProtocolHelper.PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                    .header("Depth", "1")
                KaraDavHttpClientHelper.applyConnectionClose(folderReqBuilder, forceClose)

                KaraDavHttpClientHelper.awaitCancellable(client.newCall(folderReqBuilder.build())).use { resp ->
                    if (resp.code == 404) {
                        return@executeDavCall KaraDavTestResult(
                            success = true,
                            message = "Сервер доступен! Папка ${normalized.syncFolder} будет создана при синхронизации.",
                            folderExists = false,
                            fileCount = 0
                        )
                    }
                    if (!resp.isSuccessful && resp.code != 207) {
                        return@executeDavCall KaraDavTestResult(
                            success = true,
                            message = "Сервер доступен (код ${resp.code} для папки ${normalized.syncFolder}).",
                            folderExists = false
                        )
                    }
                    val xml = resp.body?.string().orEmpty()
                    val items = KaraDavProtocolHelper.parsePropfindResponse(xml, normalized, normalized.syncFolder)
                    val filesCount = items.count { it.type == "file" }
                    KaraDavTestResult(
                        success = true,
                        message = "Подключено! Папка ${normalized.syncFolder} найдена (файлов: $filesCount).",
                        folderExists = true,
                        fileCount = filesCount
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SSLException) {
            KaraDavTestResult(
                success = false,
                message = "Ошибка SSL. Если используется локальный сертификат, включите «Самоподписанный HTTPS»."
            )
        } catch (e: ConnectException) {
            val hint = if (vpnActive && isLanHost) {
                " На телефоне включён VPN — отключите его или разрешите доступ к локальной сети (${parsedUrl.host})."
            } else {
                " Проверьте, запущен ли KaraDAV и совпадает ли сеть Wi-Fi."
            }
            KaraDavTestResult(
                success = false,
                message = "Не удалось подключиться к ${normalized.serverUrl}.$hint"
            )
        } catch (e: SocketTimeoutException) {
            val hint = if (vpnActive && isLanHost) {
                " На телефоне активен VPN — он может перехватывать локальный адрес ${parsedUrl.host}."
            } else {
                ""
            }
            KaraDavTestResult(
                success = false,
                message = "Превышено время ожидания ответа от ПК.$hint"
            )
        } catch (e: UnknownHostException) {
            KaraDavTestResult(
                success = false,
                message = "Адрес сервера не найден."
            )
        } catch (e: Exception) {
            val isEof = e is EOFException || e is ProtocolException ||
                e.message?.contains("unexpected end of stream", ignoreCase = true) == true
            val msg = if (isEof && vpnActive && isLanHost) {
                "Соединение разорвано (unexpected end of stream). На телефоне включён VPN — отключите его или добавьте локальную сеть (${parsedUrl.host}) в исключения VPN."
            } else if (isEof) {
                "Сервер разорвал соединение (unexpected end of stream). Проверьте URL, логин/пароль и работу KaraDAV на ПК."
            } else {
                "Ошибка подключения: ${e.localizedMessage ?: e.javaClass.simpleName}"
            }
            KaraDavTestResult(
                success = false,
                message = msg
            )
        }
    }

    suspend fun listResources(
        context: Context,
        folderPath: String,
        configOverride: KaraDavConfig? = null,
        fastMetadata: Boolean = false
    ): List<ResourceItem> = withContext(Dispatchers.IO) {
        val config = configOverride ?: KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) return@withContext emptyList()
        val cleanFolder = KaraDavConfigStore.normalizePath(folderPath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanFolder, isCollection = true)

        KaraDavHttpClientHelper.executeDavCall(context, config, fastMetadata = fastMetadata) { client, forceClose ->
            val reqBuilder = Request.Builder()
                .url(url)
                .method("PROPFIND", KaraDavProtocolHelper.PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .header("Depth", "1")
            KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)

            KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { resp ->
                if (resp.code == 404) {
                    return@executeDavCall emptyList()
                }
                if (resp.code == 401) {
                    throw IOException("HTTP 401: Неверный логин или пароль KaraDAV")
                }
                if (!resp.isSuccessful && resp.code != 207) {
                    throw IOException("KaraDAV PROPFIND failed: HTTP ${resp.code}")
                }
                val xml = resp.body?.string().orEmpty()
                KaraDavProtocolHelper.parsePropfindResponse(xml, config, cleanFolder)
            }
        }
    }

    suspend fun listFiles(
        context: Context,
        folderPath: String,
        fastMetadata: Boolean = false
    ): List<ResourceItem> {
        return listResources(context, folderPath, fastMetadata = fastMetadata).filter { it.type == "file" }
    }

    suspend fun listFolders(
        context: Context,
        folderPath: String = "/",
        throwOnError: Boolean = false
    ): List<ResourceItem> {
        return try {
            listResources(context, folderPath).filter { it.type == "dir" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error listing folders for $folderPath", e)
            if (throwOnError) throw e
            emptyList()
        }
    }

    suspend fun getFileMetadata(context: Context, remotePath: String): ResourceItem? = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) return@withContext null
        val cleanPath = KaraDavConfigStore.normalizePath(remotePath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanPath, isCollection = false)

        try {
            KaraDavHttpClientHelper.executeDavCall(context, config, fastMetadata = true) { client, forceClose ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .method("PROPFIND", KaraDavProtocolHelper.PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                    .header("Depth", "0")
                KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)

                KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { resp ->
                    if (!resp.isSuccessful && resp.code != 207) return@executeDavCall null
                    val xml = resp.body?.string().orEmpty()
                    KaraDavProtocolHelper.parsePropfindResponse(xml, config, requestedFolder = null).firstOrNull()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to get metadata for $cleanPath: ${e.message}")
            null
        }
    }

    suspend fun ensureDirectory(context: Context, folderPath: String): Boolean = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) {
            throw IOException("KaraDAV не настроен: укажите адрес сервера")
        }
        val cleanPath = KaraDavConfigStore.normalizePath(folderPath)
        if (cleanPath == "/") return@withContext true

        val segments = cleanPath.split('/').filter { it.isNotEmpty() }
        var current = ""
        for (segment in segments) {
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            currentCoroutineContext().ensureActive()
            current += "/$segment"
            if (directoryExists(context, config, current)) continue
            val url = KaraDavHttpClientHelper.buildUrl(config, current, isCollection = true)
            KaraDavHttpClientHelper.executeDavCall(context, config, fastMetadata = true) { client, forceClose ->
                val mkcolReqBuilder = Request.Builder()
                    .url(url)
                    .method("MKCOL", ByteArray(0).toRequestBody(null))
                KaraDavHttpClientHelper.applyConnectionClose(mkcolReqBuilder, forceClose)
                KaraDavHttpClientHelper.awaitCancellable(client.newCall(mkcolReqBuilder.build())).use { resp ->
                    val ok = resp.code in listOf(200, 201, 204, 301, 302, 405)
                    if (!ok) {
                        if (resp.code == 401) throw IOException("HTTP 401: Ошибка авторизации KaraDAV")
                        throw IOException("Не удалось создать папку $current на KaraDAV (HTTP ${resp.code})")
                    }
                    true
                }
            }
        }
        true
    }

    private suspend fun directoryExists(context: Context?, config: KaraDavConfig, folderPath: String): Boolean {
        val url = KaraDavHttpClientHelper.buildUrl(config, folderPath, isCollection = true)
        return KaraDavHttpClientHelper.executeDavCall(context, config, fastMetadata = true) { client, forceClose ->
            val reqBuilder = Request.Builder()
                .url(url)
                .method("PROPFIND", KaraDavProtocolHelper.PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .header("Depth", "0")
            KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)
            KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { resp ->
                if (resp.code == 401) throw IOException("HTTP 401: Ошибка авторизации KaraDAV")
                resp.isSuccessful || resp.code == 207
            }
        }
    }

    suspend fun downloadFile(context: Context, remotePath: String, destinationFile: File): Boolean = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) {
            throw IOException("KaraDAV не настроен: укажите адрес сервера")
        }
        val cleanPath = KaraDavConfigStore.normalizePath(remotePath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanPath, isCollection = false)

        try {
            KaraDavHttpClientHelper.executeDavCall(context, config, isTransfer = true) { client, forceClose ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .get()
                KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)
                KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code == 401) throw IOException("HTTP 401: Неверный логин или пароль KaraDAV")
                        throw IOException("Ошибка скачивания $cleanPath: HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IOException("Пустой ответ сервера при скачивании $cleanPath")
                    destinationFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                    destinationFile.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                if (SyncCancellationManager.isCancelled()) {
                                    throw CancellationException("Синхронизация отменена")
                                }
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    true
                }
            }
        } catch (e: CancellationException) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { if (destinationFile.exists()) destinationFile.delete() }
            Log.e(TAG, "Download error ($cleanPath)", e)
            throw e
        }
    }

    suspend fun downloadTextDetailed(context: Context, remotePath: String): CloudTextResult = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) {
            return@withContext CloudTextResult.Error(IOException("KaraDAV не настроен: укажите адрес сервера"))
        }
        val cleanPath = KaraDavConfigStore.normalizePath(remotePath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanPath, isCollection = false)

        return@withContext try {
            KaraDavHttpClientHelper.executeDavCall(context, config, fastMetadata = true) { client, forceClose ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .get()
                KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)
                KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { resp ->
                    if (resp.code == 404) return@executeDavCall CloudTextResult.NotFound
                    if (resp.code == 401) throw IOException("HTTP 401: Неверный логин или пароль KaraDAV")
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "downloadText ($cleanPath) HTTP ${resp.code}")
                        return@executeDavCall CloudTextResult.Error(IOException("HTTP ${resp.code} downloading $cleanPath"))
                    }
                    CloudTextResult.Found(resp.body?.string().orEmpty())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "downloadText failed for $cleanPath: ${e.message}")
            CloudTextResult.Error(e)
        }
    }

    suspend fun downloadText(context: Context, remotePath: String): String? {
        return when (val res = downloadTextDetailed(context, remotePath)) {
            is CloudTextResult.Found -> res.text
            else -> null
        }
    }

    suspend fun uploadFile(
        context: Context,
        localFile: File,
        remotePath: String,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) {
            throw IOException("KaraDAV не настроен: укажите адрес сервера")
        }
        if (!localFile.exists()) {
            throw IOException("Локальный файл не найден: ${localFile.name}")
        }
        val cleanPath = KaraDavConfigStore.normalizePath(remotePath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanPath, isCollection = false)

        val baseBody = localFile.asRequestBody("application/octet-stream".toMediaType())
        val requestBody: RequestBody = if (onProgress != null) {
            val totalSize = localFile.length()
            var lastUpdateBytes = 0L
            val threshold = 50L * 1024L
            ProgressRequestBody(baseBody) { bytesWritten, total ->
                val effectiveTotal = if (total > 0) total else totalSize
                if (bytesWritten < lastUpdateBytes) {
                    lastUpdateBytes = 0L
                }
                if (bytesWritten - lastUpdateBytes >= threshold || bytesWritten >= effectiveTotal) {
                    lastUpdateBytes = bytesWritten
                    onProgress(bytesWritten, effectiveTotal)
                }
            }
        } else {
            baseBody
        }

        suspend fun putOnce(): Int {
            return KaraDavHttpClientHelper.executeDavCall(context, config, isTransfer = true) { client, forceClose ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .put(requestBody)
                    .header("Overwrite", "T")
                KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)
                KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { it.code }
            }
        }

        try {
            var code = putOnce()
            if (code == 404 || code == 409) {
                val parent = cleanPath.substringBeforeLast("/", "")
                if (parent.isNotEmpty()) {
                    ensureDirectory(context, parent)
                    code = putOnce()
                }
            }
            if (code in 200..299) {
                true
            } else if (code == 401) {
                throw IOException("HTTP 401: Неверный логин или пароль KaraDAV")
            } else {
                Log.e(TAG, "Upload failed ($cleanPath): HTTP $code")
                throw IOException("Ошибка загрузки $cleanPath: HTTP $code")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Upload error ($cleanPath)", e)
            throw e
        }
    }

    suspend fun uploadJson(context: Context, remotePath: String, json: String): Boolean = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) return@withContext false
        val cleanPath = KaraDavConfigStore.normalizePath(remotePath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanPath, isCollection = false)
        val mediaType = "application/json; charset=utf-8".toMediaType()

        suspend fun putOnce(): Int {
            return KaraDavHttpClientHelper.executeDavCall(context, config, fastMetadata = true) { client, forceClose ->
                val body = json.toByteArray(StandardCharsets.UTF_8).toRequestBody(mediaType)
                val reqBuilder = Request.Builder()
                    .url(url)
                    .put(body)
                    .header("Overwrite", "T")
                KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)
                KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { it.code }
            }
        }

        try {
            var code = putOnce()
            if (code == 404 || code == 409) {
                val parent = cleanPath.substringBeforeLast("/", "")
                if (parent.isNotEmpty()) {
                    ensureDirectory(context, parent)
                    code = putOnce()
                }
            }
            if (code in 200..299) {
                true
            } else {
                Log.e(TAG, "uploadJson failed ($cleanPath): HTTP $code")
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "uploadJson error ($cleanPath)", e)
            false
        }
    }

    suspend fun deleteFile(context: Context, remotePath: String): Boolean = withContext(Dispatchers.IO) {
        val config = KaraDavConfigStore.getConfig(context)
        if (!config.isConfigured) return@withContext false
        val cleanPath = KaraDavConfigStore.normalizePath(remotePath)
        val url = KaraDavHttpClientHelper.buildUrl(config, cleanPath, isCollection = false)

        try {
            KaraDavHttpClientHelper.executeDavCall(context, config) { client, forceClose ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .delete()
                KaraDavHttpClientHelper.applyConnectionClose(reqBuilder, forceClose)
                KaraDavHttpClientHelper.awaitCancellable(client.newCall(reqBuilder.build())).use { resp ->
                    resp.code in listOf(200, 202, 204, 404)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Delete error ($cleanPath)", e)
            false
        }
    }
}
