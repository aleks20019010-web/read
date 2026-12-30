package com.nightread.app.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal object CloudProfileErrorAndRetryHelper {
    private const val TAG = "CloudProfileSyncHelper"
    const val PROFILE_STEP_TIMEOUT_MS = 12_000L
    const val BOOK_META_STEP_TIMEOUT_MS = 30_000L
    private const val PROFILE_RETRY_DELAY_MS = 500L

    class TransientProfileUploadException(message: String) : IOException(message)

    private fun unwrapCause(error: Throwable): Throwable {
        var cur: Throwable = error
        var depth = 0
        while (depth < 12) {
            if (cur is ConnectException ||
                cur is SSLException ||
                cur is UnknownHostException ||
                cur is SocketTimeoutException ||
                cur is InterruptedIOException ||
                cur is EOFException ||
                cur is ProtocolException ||
                cur is SocketException ||
                cur is HttpException
            ) {
                return cur
            }
            val next = cur.cause ?: break
            if (next === cur) break
            cur = next
            depth++
        }
        return cur
    }

    fun isFatalAuthOrHostFailure(error: Throwable): Boolean {
        val root = unwrapCause(error)
        return root is ConnectException ||
            root is UnknownHostException ||
            root is SSLException ||
            (root is HttpException && (root.code() == 401 || root.code() == 403)) ||
            root.message?.contains("HTTP 401", ignoreCase = true) == true ||
            root.message?.contains("HTTP 403", ignoreCase = true) == true ||
            error.message?.contains("HTTP 401", ignoreCase = true) == true ||
            error.message?.contains("HTTP 403", ignoreCase = true) == true
    }

    fun isTransientTransferError(error: Throwable): Boolean {
        val root = unwrapCause(error)
        return root is TransientProfileUploadException ||
            root is SocketTimeoutException ||
            root is InterruptedIOException ||
            root is EOFException ||
            root is ProtocolException ||
            root is SocketException ||
            (root is HttpException && root.code() in listOf(408, 429, 500, 502, 503, 504)) ||
            root.message?.contains("unexpected end of stream", ignoreCase = true) == true ||
            root.message?.contains("timeout", ignoreCase = true) == true ||
            error.message?.contains("unexpected end of stream", ignoreCase = true) == true
    }

    fun isConnectivityOrAuthFailure(error: Throwable): Boolean {
        return isFatalAuthOrHostFailure(error) || isTransientTransferError(error)
    }

    suspend fun runProfileStep(
        context: Context,
        backend: SyncBackend,
        stepName: String,
        fallbackTs: Long,
        onAbortRemaining: () -> Unit,
        timeoutMs: Long = PROFILE_STEP_TIMEOUT_MS,
        block: suspend () -> Long
    ): Long {
        val backendName = backend.displayName
        val started = System.currentTimeMillis()
        Log.d(TAG, "[$backendName] Starting $stepName")
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            if (!backend.hasNetworkConnection(context)) {
                Log.w(TAG, "[$backendName] $stepName skipped: network unavailable")
                onAbortRemaining()
                return fallbackTs
            }
            try {
                val result = withTimeoutOrNull(timeoutMs) {
                    block()
                }
                val elapsed = System.currentTimeMillis() - started
                if (result != null) {
                    Log.d(TAG, "[$backendName] Finished $stepName in ${elapsed}ms")
                    return result
                }
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[$backendName] $stepName timed out after ${elapsed}ms; retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[$backendName] $stepName timed out after ${elapsed}ms; continuing other profile steps")
                if (!backend.hasNetworkConnection(context)) {
                    onAbortRemaining()
                }
                return fallbackTs
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[$backendName] $stepName cancelled unexpectedly (${e.message}); retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[$backendName] $stepName cancelled unexpectedly: ${e.message}")
                return fallbackTs
            } catch (t: Throwable) {
                if (isFatalAuthOrHostFailure(t)) {
                    Log.w(TAG, "[$backendName] $stepName fatal auth/host error: ${t.javaClass.simpleName}: ${t.message}", t)
                    onAbortRemaining()
                    return fallbackTs
                }
                if (attempt == 0 && isTransientTransferError(t) && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[$backendName] $stepName transient error (${t.javaClass.simpleName}: ${t.message}); retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[$backendName] $stepName failed: ${t.javaClass.simpleName}: ${t.message}", t)
                if (!backend.hasNetworkConnection(context)) {
                    onAbortRemaining()
                }
                return fallbackTs
            }
        }
        return fallbackTs
    }

    suspend fun ensureProfileDirectorySafe(
        context: Context,
        backend: SyncBackend,
        folder: String,
        profileFolder: String
    ): Boolean {
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            if (!backend.hasNetworkConnection(context)) return false
            try {
                val ok = withTimeoutOrNull(PROFILE_STEP_TIMEOUT_MS) {
                    backend.ensureDirectory(context, folder)
                    backend.ensureDirectory(context, profileFolder)
                    true
                }
                if (ok == true) return true
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[${backend.displayName}] ensureDirectory($profileFolder) timed out; retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[${backend.displayName}] ensureDirectory($profileFolder) timed out after ${PROFILE_STEP_TIMEOUT_MS}ms")
                return false
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                Log.w(TAG, "[${backend.displayName}] ensureDirectory cancelled unexpectedly: ${e.message}")
                return false
            } catch (e: Exception) {
                if (attempt == 0 && !isFatalAuthOrHostFailure(e) && isTransientTransferError(e) && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[${backend.displayName}] ensureDirectory transient error (${e.message}); retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[${backend.displayName}] ensureDirectory failed for $profileFolder: ${e.message}")
                return false
            }
        }
        return false
    }

    suspend fun runDirtyStep(
        context: Context,
        backend: SyncBackend,
        stepName: String,
        timeoutMs: Long = PROFILE_STEP_TIMEOUT_MS,
        block: suspend () -> Long
    ): Boolean {
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            if (SyncCancellationManager.isCancelled()) {
                throw CancellationException("Синхронизация отменена")
            }
            if (!backend.hasNetworkConnection(context)) return false
            try {
                val res = withTimeoutOrNull(timeoutMs) { block() }
                if (res != null) return true
                if (attempt == 0 && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[${backend.displayName}] $stepName (dirty) timed out; retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[${backend.displayName}] $stepName (dirty) timed out after ${timeoutMs}ms")
                return false
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (SyncCancellationManager.isCancelled()) throw e
                Log.w(TAG, "[${backend.displayName}] $stepName (dirty) cancelled unexpectedly: ${e.message}")
                return false
            } catch (t: Throwable) {
                if (attempt == 0 && !isFatalAuthOrHostFailure(t) && isTransientTransferError(t) && backend.hasNetworkConnection(context)) {
                    Log.w(TAG, "[${backend.displayName}] $stepName (dirty) transient error (${t.message}); retrying once")
                    delay(PROFILE_RETRY_DELAY_MS)
                    continue
                }
                Log.w(TAG, "[${backend.displayName}] $stepName (dirty) failed: ${t.javaClass.simpleName}: ${t.message}", t)
                return false
            }
        }
        return false
    }
}
