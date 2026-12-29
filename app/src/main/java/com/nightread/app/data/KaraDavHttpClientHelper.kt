package com.nightread.app.data

import android.content.Context
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.SocketException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

internal object KaraDavHttpClientHelper {
    private const val TAG = "KaraDavManager"
    private val clientLock = Any()

    @Volatile
    private var cachedClientSignature: String? = null

    @Volatile
    private var cachedClient: OkHttpClient? = null

    @Volatile
    private var cachedTransferClient: OkHttpClient? = null

    @Volatile
    private var cachedFastClient: OkHttpClient? = null

    @Volatile
    private var cachedLanNetwork: Network? = null

    @Volatile
    private var cachedLanClient: OkHttpClient? = null

    @Volatile
    private var cachedLanTransferClient: OkHttpClient? = null

    @Volatile
    private var cachedLanFastClient: OkHttpClient? = null

    @Volatile
    private var preferLanDirectUrl: String? = null

    fun invalidateClientCache() {
        synchronized(clientLock) {
            cachedClient?.let { runCatching { it.connectionPool.evictAll() } }
            cachedLanClient?.let { runCatching { it.connectionPool.evictAll() } }
            cachedClientSignature = null
            cachedClient = null
            cachedTransferClient = null
            cachedFastClient = null
            cachedLanNetwork = null
            cachedLanClient = null
            cachedLanTransferClient = null
            cachedLanFastClient = null
            KaraDavProtocolHelper.resetDigestState()
            preferLanDirectUrl = null
        }
    }

    fun isPrivateOrLocalHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h.isEmpty()) return false
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home")) {
            return true
        }
        val parts = h.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            if (a == 10 || a == 127) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
            if (a == 169 && b == 254) return true
        }
        return false
    }

    fun buildUrl(config: KaraDavConfig, logicalPath: String, isCollection: Boolean): HttpUrl {
        val baseUrlStr = KaraDavConfigStore.normalizeServerUrl(config.serverUrl)
        val baseUrl = baseUrlStr.toHttpUrlOrNull()
            ?: throw IOException("Некорректный URL сервера KaraDAV: ${config.serverUrl}")
        val builder = baseUrl.newBuilder()
        // Keep baseUrl's existing path segments and append logicalPath segments cleanly
        val cleanLogical = KaraDavConfigStore.normalizePath(logicalPath)
        val segments = cleanLogical.split('/').filter { it.isNotEmpty() }
        for (segment in segments) {
            builder.addPathSegment(segment)
        }
        if (isCollection && !builder.build().encodedPath.endsWith("/")) {
            builder.addPathSegment("")
        }
        return builder.build()
    }

    fun applyConnectionClose(builder: Request.Builder, forceClose: Boolean): Request.Builder {
        if (forceClose) {
            builder.header("Connection", "close")
        }
        return builder
    }

    suspend fun awaitCancellable(call: Call): Response {
        if (SyncCancellationManager.isCancelled()) {
            throw CancellationException("Синхронизация отменена")
        }
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) {
                        cont.resumeWith(Result.failure(e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!cont.isActive) {
                        runCatching { response.close() }
                        return
                    }
                    cont.resume(response) { _, res, _ ->
                        runCatching { res.close() }
                    }
                }
            })
        }
    }

    suspend fun <T> executeDavCall(
        context: Context?,
        config: KaraDavConfig,
        isTransfer: Boolean = false,
        fastMetadata: Boolean = false,
        block: suspend (client: OkHttpClient, forceClose: Boolean) -> T
    ): T {
        if (SyncCancellationManager.isCancelled()) {
            throw CancellationException("Синхронизация отменена")
        }
        currentCoroutineContext().ensureActive()

        val serverHost = KaraDavConfigStore.normalizeServerUrl(config.serverUrl).toHttpUrlOrNull()?.host.orEmpty()
        val checker = context?.let { SyncNetworkChecker(it) }
        val isLanHost = isPrivateOrLocalHost(serverHost)
        val vpnActive = checker?.isVpnActive() == true

        if (isLanHost && vpnActive && preferLanDirectUrl == config.serverUrl) {
            val lanNet = checker?.findLocalLanNetwork()
            if (lanNet != null) {
                try {
                    val lanClient = getOrBuildLanClient(config, lanNet, isTransfer = isTransfer, fastMetadata = fastMetadata)
                    return block(lanClient, true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Log.w(TAG, "Preferred LAN direct call failed for $serverHost: ${e.message}")
                    preferLanDirectUrl = null
                }
            }
        }

        val defaultClient = getOrBuildClient(config, isTransfer = isTransfer, fastMetadata = fastMetadata)
        val firstError: IOException = try {
            return block(defaultClient, false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            e
        }

        var latestError: IOException = firstError
        if (!fastMetadata && isStreamBreakException(firstError)) {
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            currentCoroutineContext().ensureActive()
            runCatching { defaultClient.connectionPool.evictAll() }
            try {
                val freshClient = defaultClient.newBuilder()
                    .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                    .build()
                return block(freshClient, true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                latestError = e
            }
        }

        if (isLanHost && vpnActive && checker != null && latestError !is UnknownHostException) {
            val lanNet = checker.findLocalLanNetwork()
            if (lanNet != null) {
                if (SyncCancellationManager.isCancelled()) {
                    throw CancellationException("Синхронизация отменена")
                }
                currentCoroutineContext().ensureActive()
                try {
                    Log.d(TAG, "Attempting Wi-Fi/LAN direct bypass over active VPN for $serverHost")
                    val lanClient = getOrBuildLanClient(config, lanNet, isTransfer = isTransfer, fastMetadata = fastMetadata)
                    val result = block(lanClient, true)
                    preferLanDirectUrl = config.serverUrl
                    return result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Log.w(TAG, "LAN bypass failed for $serverHost: ${e.message}")
                }
            }
        }

        throw latestError
    }

    private fun clientSignature(config: KaraDavConfig): String =
        "${config.serverUrl}|${config.username}|${config.password.hashCode()}|${config.allowInsecureSsl}"

    private fun getOrBuildClient(
        config: KaraDavConfig,
        isTransfer: Boolean = false,
        fastMetadata: Boolean = false
    ): OkHttpClient {
        synchronized(clientLock) {
            val signature = clientSignature(config)
            val existing = cachedClient
            val baseClient = if (existing != null && cachedClientSignature == signature) {
                existing
            } else {
                invalidateClientCache()
                val created = buildOkHttpClient(config, boundNetwork = null)
                cachedClientSignature = signature
                cachedClient = created
                created
            }
            if (fastMetadata && !isTransfer) {
                return cachedFastClient ?: baseClient.newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(6, TimeUnit.SECONDS)
                    .writeTimeout(6, TimeUnit.SECONDS)
                    .callTimeout(8, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
                    .also { cachedFastClient = it }
            }
            if (!isTransfer) return baseClient
            return cachedTransferClient ?: baseClient.newBuilder()
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.MINUTES)
                .build()
                .also { cachedTransferClient = it }
        }
    }

    private fun getOrBuildLanClient(
        config: KaraDavConfig,
        lanNet: Network,
        isTransfer: Boolean = false,
        fastMetadata: Boolean = false
    ): OkHttpClient {
        synchronized(clientLock) {
            val baseClient = getOrBuildClient(config, isTransfer = false)
            val existingLan = cachedLanClient
            val lanBase = if (existingLan != null && cachedLanNetwork == lanNet) {
                existingLan
            } else {
                existingLan?.let { runCatching { it.connectionPool.evictAll() } }
                val created = baseClient.newBuilder()
                    .connectionPool(ConnectionPool(2, 10, TimeUnit.SECONDS))
                    .socketFactory(lanNet.socketFactory)
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            return try {
                                lanNet.getAllByName(hostname).toList()
                            } catch (_: Exception) {
                                Dns.SYSTEM.lookup(hostname)
                            }
                        }
                    })
                    .build()
                cachedLanNetwork = lanNet
                cachedLanClient = created
                cachedLanTransferClient = null
                cachedLanFastClient = null
                created
            }
            if (fastMetadata && !isTransfer) {
                return cachedLanFastClient ?: lanBase.newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(6, TimeUnit.SECONDS)
                    .writeTimeout(6, TimeUnit.SECONDS)
                    .callTimeout(8, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
                    .also { cachedLanFastClient = it }
            }
            if (!isTransfer) return lanBase
            return cachedLanTransferClient ?: lanBase.newBuilder()
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.MINUTES)
                .build()
                .also { cachedLanTransferClient = it }
        }
    }

    private fun buildOkHttpClient(
        config: KaraDavConfig,
        boundNetwork: Network?,
        isTransfer: Boolean = false
    ): OkHttpClient {
        val hasCredentials = config.username.isNotEmpty() || config.password.isNotEmpty()

        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(
                if (boundNetwork != null) ConnectionPool(0, 1, TimeUnit.MILLISECONDS)
                else ConnectionPool(4, 15, TimeUnit.SECONDS)
            )
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(if (isTransfer) 25L else 15L, TimeUnit.SECONDS)
            .writeTimeout(if (isTransfer) 25L else 15L, TimeUnit.SECONDS)
            .callTimeout(if (isTransfer) 300L else 15L, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .eventListenerFactory(SyncCancellationManager.newOkHttpEventListenerFactory())
            .addInterceptor { chain ->
                if (SyncCancellationManager.isCancelled()) {
                    throw IOException("Синхронизация отменена")
                }
                chain.proceed(chain.request())
            }

        if (boundNetwork != null) {
            builder.socketFactory(boundNetwork.socketFactory)
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return try {
                        boundNetwork.getAllByName(hostname).toList()
                    } catch (_: Exception) {
                        Dns.SYSTEM.lookup(hostname)
                    }
                }
            })
        }

        if (config.allowInsecureSsl) {
            configureInsecureSsl(builder)
        }

        if (hasCredentials) {
            builder.addInterceptor { chain ->
                val original = chain.request()
                if (original.header("Authorization") != null) {
                    return@addInterceptor chain.proceed(original)
                }
                val digest = KaraDavProtocolHelper.cachedDigestChallenge
                val authValue = if (digest != null) {
                    KaraDavProtocolHelper.buildDigestHeader(
                        challenge = digest,
                        method = original.method,
                        uri = original.url.encodedPath + (original.url.encodedQuery?.let { "?$it" } ?: ""),
                        username = config.username,
                        password = config.password
                    )
                } else {
                    Credentials.basic(config.username, config.password, StandardCharsets.UTF_8)
                }
                val authed = original.newBuilder()
                    .header("Authorization", authValue)
                    .build()
                chain.proceed(authed)
            }

            builder.authenticator(object : Authenticator {
                override fun authenticate(route: Route?, response: Response): Request? {
                    if (responseCount(response) >= 2) {
                        return null
                    }
                    val wwwAuthHeaders = response.headers("WWW-Authenticate")
                    val digestHeader = wwwAuthHeaders.firstOrNull {
                        it.trim().startsWith("Digest ", ignoreCase = true)
                    }
                    if (digestHeader != null) {
                        val parsed = KaraDavProtocolHelper.parseDigestChallenge(digestHeader) ?: return null
                        KaraDavProtocolHelper.updateDigestChallenge(parsed)
                        val req = response.request
                        val uri = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
                        val authValue = KaraDavProtocolHelper.buildDigestHeader(
                            challenge = parsed,
                            method = req.method,
                            uri = uri,
                            username = config.username,
                            password = config.password
                        )
                        return req.newBuilder()
                            .header("Authorization", authValue)
                            .build()
                    }

                    val basicHeader = wwwAuthHeaders.firstOrNull {
                        it.trim().startsWith("Basic", ignoreCase = true)
                    }
                    if (basicHeader != null) {
                        val credential = Credentials.basic(config.username, config.password, StandardCharsets.UTF_8)
                        if (response.request.header("Authorization") == credential) {
                            return null
                        }
                        return response.request.newBuilder()
                            .header("Authorization", credential)
                            .build()
                    }
                    return null
                }
            })
        }

        return builder.build()
    }

    private fun isStreamBreakException(e: IOException): Boolean {
        if (e is EOFException || e is ProtocolException || e is SocketException) return true
        val msg = e.message?.lowercase().orEmpty()
        return msg.contains("unexpected end of stream") ||
            msg.contains("stream was reset") ||
            msg.contains("broken pipe") ||
            msg.contains("connection reset") ||
            msg.contains("closed")
    }

    private fun responseCount(response: Response): Int {
        var result = 1
        var current = response.priorResponse
        while (current != null) {
            result++
            current = current.priorResponse
        }
        return result
    }

    private fun configureInsecureSsl(builder: OkHttpClient.Builder) {
        try {
            val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, trustAllCerts, SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as X509TrustManager)
            builder.hostnameVerifier(HostnameVerifier { _, _ -> true })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to configure insecure SSL for KaraDAV", e)
        }
    }
}
