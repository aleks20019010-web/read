package com.nightread.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingPositionPersistenceAndFontReflowTest {

    @Test
    fun readingPosition_savesAndRestoresAnchorSnippetSuccessfully() {
        val mainText = "Введение в историю книги. Глава первая рассказывает о старинных манускриптах и их удивительных свойствах."
        val charOffset = mainText.indexOf("старинных манускриптах")

        // 1. Extract snippet when exiting reader
        val snippet = ReadingPositionAnchorHelper.extractSnippet(mainText, charOffset, maxLength = 45)
        assertTrue(snippet.isNotBlank())
        assertTrue(snippet.contains("старинных"))

        // 2. Simulate saving to prefs / sync state
        val sha1 = "abc123bookhash"
        val mockContext = MockPrefsContext()
        ReadingPositionAnchorHelper.saveLastAnchorSnippet(mockContext, sha1, snippet)

        // 3. Simulate re-entering the reader
        val restoredSnippet = ReadingPositionAnchorHelper.getLastAnchorSnippet(mockContext, sha1)
        assertEquals(snippet, restoredSnippet)

        // 4. Resolve offset in the main text on reentry
        val resolvedOffset = ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
            mainText = mainText,
            expectedOffset = charOffset,
            totalChars = mainText.length,
            anchorSnippet = restoredSnippet
        )
        assertEquals(charOffset, resolvedOffset)
    }

    @Test
    fun readingPosition_recoversPositionAfterFontOrStyleReflowChange() {
        val originalText = "<p>Первая глава.</p> <p>Главный герой путешествует по бескрайним просторам удивительного мира.</p> <p>Конец книги.</p>"
        val targetCharIndex = originalText.indexOf("путешествует по бескрайним")
        val anchor = ReadingPositionAnchorHelper.extractSnippet(originalText, targetCharIndex)

        // Simulate switching font family / style reflow which slightly shifts text character offsets or pagination wrapper markup
        val reflowedText = "<div><span>Первая глава.</span> <span>Главный герой путешествует по бескрайним просторам удивительного мира.</span> <span>Конец книги.</span></div>"
        val expectedScaledOffset = (targetCharIndex.toLong() * reflowedText.length / originalText.length).toInt()

        val recoveredOffset = ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
            mainText = reflowedText,
            expectedOffset = expectedScaledOffset,
            totalChars = originalText.length,
            anchorSnippet = anchor
        )

        val actualSubstring = reflowedText.substring(recoveredOffset, minOf(recoveredOffset + 25, reflowedText.length))
        assertTrue(actualSubstring.contains("путешествует"))
    }

    // Helper mock Context for SharedPreferences testing in unit tests
    private class MockPrefsContext : android.content.Context() {
        private val prefsMap = mutableMapOf<String, String>()

        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
            return object : android.content.SharedPreferences {
                private val data = prefsMap
                override fun getAll() = data.toMap() as Map<String, *>
                override fun getString(key: String, defValue: String?) = data[key] ?: defValue
                override fun getStringSet(key: String, defValue: Set<String>?) = throw UnsupportedOperationException()
                override fun getInt(key: String, defValue: Int) = throw UnsupportedOperationException()
                override fun getLong(key: String, defValue: Long) = throw UnsupportedOperationException()
                override fun getFloat(key: String, defValue: Float) = throw UnsupportedOperationException()
                override fun getBoolean(key: String, defValue: Boolean) = throw UnsupportedOperationException()
                override fun contains(key: String) = data.containsKey(key)
                override fun edit(): android.content.SharedPreferences.Editor {
                    return object : android.content.SharedPreferences.Editor {
                        private val batch = mutableMapOf<String, Any?>()
                        override fun putString(key: String, value: String?) = apply { batch[key] = value }
                        override fun putStringSet(key: String, values: Set<String>?) = apply { batch[key] = values }
                        override fun putInt(key: String, value: Int) = apply { batch[key] = value }
                        override fun putLong(key: String, value: Long) = apply { batch[key] = value }
                        override fun putFloat(key: String, value: Float) = apply { batch[key] = value }
                        override fun putBoolean(key: String, value: Boolean) = apply { batch[key] = value }
                        override fun remove(key: String) = apply { batch.remove(key) }
                        override fun clear() = apply { batch.clear() }
                        override fun commit() = apply { data.putAll(batch.filterValues { it != null } as Map<String, String>); true }
                        override fun apply() { commit() }
                    }
                }
                override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {}
                override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {}
            }
        }

        override fun getApplicationContext() = this
        override fun getAssets() = throw UnsupportedOperationException()
        override fun getResources() = throw UnsupportedOperationException()
        override fun getPackageManager() = throw UnsupportedOperationException()
        override fun getContentResolver() = throw UnsupportedOperationException()
        override fun getMainLooper() = throw UnsupportedOperationException()
        override fun getApplicationInfo() = throw UnsupportedOperationException()
        override fun getPackageName() = "com.nightread.app"
        override fun getFilesDir() = throw UnsupportedOperationException()
        override fun getCacheDir() = throw UnsupportedOperationException()
        override fun getDir(name: String, mode: Int) = throw UnsupportedOperationException()
        override fun openFileInput(name: String) = throw UnsupportedOperationException()
        override fun openFileOutput(name: String, mode: Int) = throw UnsupportedOperationException()
        override fun deleteFile(name: String) = throw UnsupportedOperationException()
        override fun getDatabasePath(name: String) = throw UnsupportedOperationException()
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?) = throw UnsupportedOperationException()
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, errorHandler: android.database.DatabaseErrorHandler?) = throw UnsupportedOperationException()
        override fun deleteDatabase(name: String) = throw UnsupportedOperationException()
        override fun getSharedPreferencesPath(name: String) = throw UnsupportedOperationException()
        override fun getFileStreamPath(name: String) = throw UnsupportedOperationException()
        override fun getExternalFilesDir(type: String?) = throw UnsupportedOperationException()
        override fun getExternalFilesDirs(type: String?) = emptyArray()
        override fun getExternalCacheDirs() = emptyArray()
        override fun getExternalMediaDirs() = emptyArray()
        override fun getObbDir() = throw UnsupportedOperationException()
        override fun getObbDirs() = emptyArray()
        override fun startService(service: android.content.Intent?) = throw UnsupportedOperationException()
        override fun stopService(service: android.content.Intent?) = throw UnsupportedOperationException()
        override fun bindService(service: android.content.Intent, conn: android.content.ServiceConnection, flags: Int) = throw UnsupportedOperationException()
        override fun unbindService(conn: android.content.ServiceConnection) = throw UnsupportedOperationException()
        override fun sendBroadcast(intent: android.content.Intent?) = throw UnsupportedOperationException()
        override fun sendBroadcast(intent: android.content.Intent?, receiverPermission: String?) = throw UnsupportedOperationException()
        override fun sendOrderedBroadcast(intent: android.content.Intent?, receiverPermission: String?) = throw UnsupportedOperationException()
        override fun sendOrderedBroadcast(intent: android.content.Intent, receiverPermission: String?, resultReceiver: android.content.BroadcastReceiver?, scheduler: android.os.Handler?, initialCode: Int, initialData: String?, initialExtras: android.os.Bundle?) = throw UnsupportedOperationException()
        override fun broadcastIntent(intent: android.content.Intent?) = throw UnsupportedOperationException()
        override fun checkPermission(permission: String, pid: Int, uid: Int) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun checkCallingPermission(permission: String) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun checkCallingOrSelfPermission(permission: String) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun checkSelfPermission(permission: String) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun enforcePermission(permission: String, pid: Int, uid: Int, portal: String?) {}
        override fun enforceCallingPermission(permission: String, message: String?) {}
        override fun enforceCallingOrSelfPermission(permission: String, message: String?) {}
        override fun grantUriPermission(toanko: String?, uri: android.net.Uri, modeFlags: Int) {}
        override fun revokeUriPermission(uri: android.net.Uri, modeFlags: Int) {}
        override fun checkUriPermission(uri: android.net.Uri, pid: Int, uid: Int, modeFlags: Int) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun checkCallingUriPermission(uri: android.net.Uri, modeFlags: Int) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun checkCallingOrUriPermission(uri: android.net.Uri, modeFlags: Int) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun checkUriPermission(uri: android.net.Uri, pid: Int, uid: Int, modeFlags: Int, callerString: String?) = android.content.pm.PackageManager.PERMISSION_GRANTED
        override fun enforceUriPermission(uri: android.net.Uri, pid: Int, uid: Int, modeFlags: Int, message: String?) {}
        override fun enforceCallingUriPermission(uri: android.net.Uri, modeFlags: Int, message: String?) {}
        override fun enforceCallingOrUriPermission(uri: android.net.Uri, modeFlags: Int, message: String?) {}
        override fun createPackageContext(packageName: String, flags: Int) = this
        override fun createConfigurationContext(overrideConfiguration: android.content.res.Configuration) = this
        override fun createDisplayContext(display: android.view.Display) = this
        override fun createDeviceProtectedStorageContext() = this
        override fun isDeviceProtectedStorage() = true
    }
}
