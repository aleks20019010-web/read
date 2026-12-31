package com.nightread.app

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.nightread.app.ui.BookReaderActivity
import com.nightread.app.ui.BookViewModel
import com.nightread.app.ui.CustomToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

internal object MainIntentHandler {

    private const val TAG = "MainActivity"

    fun handleContinueReadingIntent(
        activity: MainActivity,
        intent: Intent?,
        onOpened: () -> Unit
    ) {
        val sha1 = intent?.getStringExtra("OPEN_BOOK_SHA1")?.takeIf { it.isNotBlank() } ?: return
        intent.removeExtra("OPEN_BOOK_SHA1")
        activity.setIntent(intent)
        onOpened()
        val readerIntent = Intent(activity, BookReaderActivity::class.java).apply {
            putExtra("BOOK_SHA1", sha1)
        }
        activity.startActivity(readerIntent)
    }

    fun handleIncomingBookIntent(activity: MainActivity, intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val uri = intent.data
        if (Intent.ACTION_VIEW == action && uri != null) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val rootDir = Environment.getExternalStorageDirectory()
                    var booksDir = File(rootDir, "Books")
                    if (!booksDir.exists()) {
                        val created = booksDir.mkdirs()
                        if (!created) {
                            val extFiles = activity.getExternalFilesDir(null)
                            booksDir = File(extFiles ?: activity.filesDir, "Books").apply {
                                if (!exists()) mkdirs()
                            }
                        }
                    }

                    var fileName = "imported_book"
                    val cursor = activity.contentResolver.query(uri, null, null, null, null)
                    cursor?.use {
                        if (it.moveToFirst()) {
                            val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex != -1) {
                                val name = it.getString(nameIndex)
                                if (!name.isNullOrEmpty()) fileName = name
                            }
                        }
                    }
                    val uriPath = uri.path
                    if (fileName == "imported_book" && uriPath != null) {
                        val pathName = File(uriPath).name
                        if (pathName.isNotBlank()) fileName = pathName
                    }

                    val targetFile = File(booksDir, fileName)
                    activity.contentResolver.openInputStream(uri)?.use { inputStream ->
                        FileOutputStream(targetFile).use { outputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }

                    val fileUri = Uri.fromFile(targetFile)
                    withContext(Dispatchers.Main) {
                        val bookViewModel = ViewModelProvider(activity).get(BookViewModel::class.java)
                        bookViewModel.importBookFromUri(fileUri, activity) { success, message ->
                            if (success) {
                                CustomToast.show(activity, "Книга \"$fileName\" успешно импортирована!", Toast.LENGTH_SHORT)
                            } else {
                                CustomToast.show(activity, message, Toast.LENGTH_SHORT)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error importing book from intent", e)
                    withContext(Dispatchers.Main) {
                        CustomToast.show(activity, "Ошибка импорта книги: ${e.localizedMessage}")
                    }
                }
            }
        }
    }
}
