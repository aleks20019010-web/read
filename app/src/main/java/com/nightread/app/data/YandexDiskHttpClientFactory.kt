package com.nightread.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object YandexDiskHttpClientFactory {
    private const val TAG = "YandexDiskManager"
    private const val BASE_URL = "https://cloud-api.yandex.net/"
    private const val DNS_CACHE_TTL_MS = 60L * 60L * 1000L

    private data class CachedDnsEntry(
        val addresses: List<InetAddress>,
        val resolvedAtMs: Long
    )

    val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    @Volatile
    private var appContextRef: Context? = null

    private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()

    fun setAppContext(context: Context) {
        appContextRef = context.applicationContext
    }

    private val resilientDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val now = System.currentTimeMillis()
            // 1. Standard system DNS lookup
            try {
                val resolved = Dns.SYSTEM.lookup(hostname)
                if (resolved.isNotEmpty()) {
                    dnsCache[hostname] = CachedDnsEntry(resolved, now)
                    return resolved
                }
            } catch (firstErr: UnknownHostException) {
                Log.w(TAG, "Primary DNS lookup failed for $hostname: ${firstErr.message}")
            }

            // 2. Explicit lookup via ConnectivityManager active network immediately (helps on VPN/Android 12+ standby)
            val ctx = appContextRef
            if (ctx != null) {
                try {
                    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    val activeNet = cm?.activeNetwork
                    if (activeNet != null) {
                        val viaActive = activeNet.getAllByName(hostname).toList()
                        if (viaActive.isNotEmpty()) {
                            dnsCache[hostname] = CachedDnsEntry(viaActive, now)
                            Log.d(TAG, "DNS resolved $hostname via activeNetwork fallback")
                            return viaActive
                        }
                    }
                } catch (netErr: Exception) {
                    Log.w(TAG, "Active network DNS lookup failed for $hostname: ${netErr.message}")
                }
            }

            // 3. Last-known good cached address (up to 60 min) to survive temporary DNS stalls without blocking
            val cached = dnsCache[hostname]
            if (cached != null && cached.addresses.isNotEmpty() && (now - cached.resolvedAtMs) <= DNS_CACHE_TTL_MS) {
                Log.w(TAG, "Using cached DNS entry for $hostname (age=${(now - cached.resolvedAtMs) / 1000}s)")
                return cached.addresses
            }

            // 4. Single brief retry when no cache entry is available (e.g., cold radio wakeup)
            try {
                Thread.sleep(200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            try {
                val retried = Dns.SYSTEM.lookup(hostname)
                if (retried.isNotEmpty()) {
                    dnsCache[hostname] = CachedDnsEntry(retried, System.currentTimeMillis())
                    return retried
                }
            } catch (retryErr: UnknownHostException) {
                Log.w(TAG, "Retry DNS lookup failed for $hostname: ${retryErr.message}")
            }

            throw UnknownHostException("Unable to resolve host \"$hostname\"")
        }
    }

    private val fastDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val now = System.currentTimeMillis()
            try {
                val resolved = Dns.SYSTEM.lookup(hostname)
                if (resolved.isNotEmpty()) {
                    dnsCache[hostname] = CachedDnsEntry(resolved, now)
                    return resolved
                }
            } catch (firstErr: UnknownHostException) {
                Log.w(TAG, "Fast DNS lookup failed for $hostname: ${firstErr.message}")
            }

            val ctx = appContextRef
            if (ctx != null) {
                try {
                    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    val activeNet = cm?.activeNetwork
                    if (activeNet != null) {
                        val viaActive = activeNet.getAllByName(hostname).toList()
                        if (viaActive.isNotEmpty()) {
                            dnsCache[hostname] = CachedDnsEntry(viaActive, now)
                            return viaActive
                        }
                    }
                } catch (netErr: Exception) {
                    Log.w(TAG, "Fast DNS activeNetwork lookup failed for $hostname: ${netErr.message}")
                }
            }

            val cached = dnsCache[hostname]
            if (cached != null && cached.addresses.isNotEmpty() && (now - cached.resolvedAtMs) <= DNS_CACHE_TTL_MS) {
                return cached.addresses
            }

            throw UnknownHostException("Unable to resolve host \"$hostname\"")
        }
    }

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .dns(resilientDns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .eventListenerFactory(SyncCancellationManager.newOkHttpEventListenerFactory())
        .addInterceptor { chain ->
            if (SyncCancellationManager.isCancelled()) {
                throw IOException("Синхронизация отменена")
            }
            chain.proceed(chain.request())
        }
        .build()

    private val metadataOkHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val profileOkHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .dns(fastDns)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    val api: YandexDiskApi by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(YandexDiskApi::class.java)
    }

    val profileApi: YandexDiskApi by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(profileOkHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(YandexDiskApi::class.java)
    }

    val metadataApi: YandexDiskApi by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(metadataOkHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(YandexDiskApi::class.java)
    }

    suspend fun <T> retryWithDelay(
        maxAttempts: Int = 3,
        initialDelayMs: Long = 1000,
        backoffFactor: Double = 2.0,
        block: suspend () -> T
    ): T {
        var currentDelay = initialDelayMs
        var lastException: Throwable? = null
        for (attempt in 1..maxAttempts) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) throw CancellationException("Синхронизация отменена")
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                if (e.code() == 401 || e.code() == 403 || e.code() == 404) {
                    throw e
                }
                lastException = e
                Log.w(TAG, "Attempt $attempt failed (HTTP ${e.code()}): ${e.message}. Retrying in ${currentDelay}ms...")
                if (attempt < maxAttempts) {
                    delay(currentDelay)
                    currentDelay = (currentDelay * backoffFactor).toLong()
                }
            } catch (e: Exception) {
                lastException = e
                Log.w(TAG, "Attempt $attempt failed: ${e.message}. Retrying in ${currentDelay}ms...")
                if (attempt < maxAttempts) {
                    delay(currentDelay)
                    currentDelay = (currentDelay * backoffFactor).toLong()
                }
            }
        }
        throw lastException ?: Exception("Unknown error in retry")
    }
}
