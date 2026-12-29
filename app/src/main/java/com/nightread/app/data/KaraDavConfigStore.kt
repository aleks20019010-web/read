package com.nightread.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object KaraDavConfigStore {
    private const val TAG = "KaraDavManager"
    private const val PREFS_NAME = "karadav_prefs"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD_ENC = "password_enc"
    private const val KEY_PASSWORD_PLAIN_FALLBACK = "password_fallback"
    private const val KEY_SYNC_FOLDER = "sync_folder"
    private const val KEY_ALLOW_INSECURE_SSL = "allow_insecure_ssl"
    private const val KEY_LAST_SYNC_TIME = "last_sync_time"
    private const val KEYSTORE_ALIAS = "nightread_karadav_key"

    fun normalizeServerUrl(rawUrl: String): String {
        var trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length - 1)
        }
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        return parsed.toString().trimEnd('/')
    }

    fun normalizePath(path: String): String {
        var p = path.trim().replace('\\', '/')
        if (p.isEmpty()) return "/"
        while (p.contains("//")) {
            p = p.replace("//", "/")
        }
        if (!p.startsWith("/")) p = "/$p"
        while (p.endsWith("/") && p != "/") {
            p = p.substring(0, p.length - 1)
        }
        return p
    }

    fun getConfig(context: Context): KaraDavConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_SERVER_URL, "") ?: ""
        val user = prefs.getString(KEY_USERNAME, "") ?: ""
        val password = decryptPassword(prefs.getString(KEY_PASSWORD_ENC, null))
            ?: prefs.getString(KEY_PASSWORD_PLAIN_FALLBACK, "")
            ?: ""
        val folder = normalizePath(prefs.getString(KEY_SYNC_FOLDER, "/Books") ?: "/Books")
        val insecure = prefs.getBoolean(KEY_ALLOW_INSECURE_SSL, false)
        return KaraDavConfig(
            serverUrl = normalizeServerUrl(url),
            username = user.trim(),
            password = password,
            syncFolder = folder,
            allowInsecureSsl = insecure
        )
    }

    fun saveConfig(context: Context, config: KaraDavConfig) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val normalizedUrl = normalizeServerUrl(config.serverUrl)
        val normalizedFolder = normalizePath(config.syncFolder)
        val encrypted = if (config.password.isNotEmpty()) encryptPassword(config.password) else null

        prefs.edit().apply {
            putString(KEY_SERVER_URL, normalizedUrl)
            putString(KEY_USERNAME, config.username.trim())
            if (config.password.isEmpty()) {
                remove(KEY_PASSWORD_ENC)
                remove(KEY_PASSWORD_PLAIN_FALLBACK)
            } else if (encrypted != null) {
                putString(KEY_PASSWORD_ENC, encrypted)
                remove(KEY_PASSWORD_PLAIN_FALLBACK)
            } else {
                remove(KEY_PASSWORD_ENC)
                putString(KEY_PASSWORD_PLAIN_FALLBACK, config.password)
            }
            putString(KEY_SYNC_FOLDER, normalizedFolder)
            putBoolean(KEY_ALLOW_INSECURE_SSL, config.allowInsecureSsl)
            apply()
        }
        KaraDavHttpClientHelper.invalidateClientCache()
    }

    fun clearConfig(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_SERVER_URL)
            .remove(KEY_USERNAME)
            .remove(KEY_PASSWORD_ENC)
            .remove(KEY_PASSWORD_PLAIN_FALLBACK)
            .remove(KEY_ALLOW_INSECURE_SSL)
            .apply()
        KaraDavHttpClientHelper.invalidateClientCache()
    }

    fun isConfigured(context: Context): Boolean = getConfig(context).isConfigured

    fun getSyncFolder(context: Context): String = getConfig(context).syncFolder

    fun setSyncFolder(context: Context, folder: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_SYNC_FOLDER, normalizePath(folder)).apply()
    }

    fun saveSyncTimestamp(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_LAST_SYNC_TIME, System.currentTimeMillis()).apply()
    }

    fun getLastSyncTimestamp(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_SYNC_TIME, 0L)
    }

    private fun getOrCreateAesKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (e: Exception) {
            Log.w(TAG, "AndroidKeyStore unavailable for KaraDAV credential encryption: ${e.message}")
            null
        }
    }

    private fun encryptPassword(plain: String): String? {
        val key = getOrCreateAesKey() ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "Failed encrypting KaraDAV password", e)
            null
        }
    }

    private fun decryptPassword(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        val key = getOrCreateAesKey() ?: return null
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen <= 0 || 1 + ivLen >= combined.size) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed decrypting KaraDAV password", e)
            null
        }
    }
}
