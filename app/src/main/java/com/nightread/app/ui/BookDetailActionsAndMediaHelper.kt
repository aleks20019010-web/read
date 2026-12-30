package com.nightread.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookFileResolver
import com.nightread.app.data.BookReadingStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Вспомогательные действия и форматирование данных файлов на экране карточки книги.
 */
internal object BookDetailActionsAndMediaHelper {
    private const val TAG = "BookDetailActivity"

    fun shareBookFile(activity: AppCompatActivity, book: BookEntity) {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(activity)
            val file = BookFileResolver.resolveBookFile(activity, book, db)
            if (file == null || !file.exists()) {
                withContext(Dispatchers.Main) {
                    CustomToast.show(activity, "Файл книги не найден на устройстве")
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                try {
                    val mimeType = when {
                        file.name.endsWith(".fb2", ignoreCase = true) ||
                            file.name.endsWith(".fb2.zip", ignoreCase = true) ||
                            file.name.endsWith(".fb3", ignoreCase = true) ||
                            file.name.endsWith(".fb3.zip", ignoreCase = true) -> "application/x-fictionbook+xml"
                        file.name.endsWith(".epub", ignoreCase = true) -> "application/epub+zip"
                        file.name.endsWith(".mobi", ignoreCase = true) ||
                            file.name.endsWith(".azw", ignoreCase = true) ||
                            file.name.endsWith(".azw3", ignoreCase = true) -> "application/x-mobipocket-ebook"
                        file.name.endsWith(".html", ignoreCase = true) ||
                            file.name.endsWith(".htm", ignoreCase = true) -> "text/html"
                        else -> "*/*"
                    }
                    val uri: Uri = FileProvider.getUriForFile(
                        activity,
                        "${activity.packageName}.fileprovider",
                        file
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = mimeType
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, book.title)
                        putExtra(
                            Intent.EXTRA_TEXT,
                            "Книга: ${book.title}" + if (!book.author.isNullOrEmpty()) " (${book.author})" else ""
                        )
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(intent, "Поделиться книгой"))
                } catch (e: Exception) {
                    Log.e(TAG, "Sharing failed", e)
                    CustomToast.show(activity, "Не удалось поделиться файлом")
                }
            }
        }
    }

    fun renderFilesList(context: Context, container: LinearLayout, copies: List<BookEntity>) {
        container.removeAllViews()
        val textPrimaryColor = Color.parseColor("#F1F5F9")
        val textSecondaryColor = Color.parseColor("#94A3B8")

        val outValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)

        copies.forEachIndexed { index, copy ->
            val copyLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, BookDetailDialogs.dpToPx(context, 8), 0, BookDetailDialogs.dpToPx(context, 8))
                setBackgroundResource(outValue.resourceId)
                isClickable = true
                isFocusable = true
            }

            val tvFileIndex = TextView(context).apply {
                text = "Файл №${index + 1}"
                textSize = 14f
                setTextColor(textPrimaryColor)
                setTypeface(null, Typeface.BOLD)
            }

            val tvFilePath = TextView(context).apply {
                text = copy.filePath ?: "Встроенный файл"
                textSize = 12f
                setTextColor(textSecondaryColor)
                setPadding(0, BookDetailDialogs.dpToPx(context, 2), 0, 0)
            }

            copyLayout.addView(tvFileIndex)
            copyLayout.addView(tvFilePath)
            container.addView(copyLayout)
        }
    }

    fun resolveDisplayLanguage(language: String?): String {
        val langCode = language ?: "ru"
        return when (langCode.lowercase(Locale.ROOT)) {
            "ru", "rus", "russian" -> "Русский"
            "en", "eng", "english" -> "Английский"
            "de", "deu", "ger", "german" -> "Немецкий"
            else -> langCode
        }
    }

    fun resolveFormatAndSize(book: BookEntity): String {
        val filePath = book.filePath
        var formatName = "FB2"
        var sizeBytes = book.fileSize
        if (!filePath.isNullOrEmpty()) {
            val file = File(filePath)
            formatName = file.extension.uppercase(Locale.ROOT).ifEmpty { "FB2" }
            if (sizeBytes == 0L && file.exists()) {
                sizeBytes = file.length()
            }
        }
        val sizeKb = sizeBytes / 1024
        val sizeText = if (sizeKb > 1024) {
            String.format(Locale.US, "%.1f МБ", sizeKb / 1024.0)
        } else {
            "$sizeKb КБ"
        }
        return "$formatName, $sizeText"
    }

    fun resolveReadButtonText(book: BookEntity): String {
        val pct = BookReadingStatus.displayProgressPercent(book)
        return when {
            BookReadingStatus.isFinished(book) -> "Читать заново"
            BookReadingStatus.hasStartedReading(book) && pct > 0 -> "Продолжить · $pct%"
            else -> "Читать"
        }
    }
}
