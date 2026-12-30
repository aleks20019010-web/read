package com.nightread.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.nightread.app.R
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Отображение полок, сводки прогресса и переключение статуса чтения на экране книги.
 */
internal object BookDetailShelvesAndStatusHelper {

    fun formatProgressSummary(book: BookEntity): String {
        val percent = BookReadingStatus.displayProgressPercent(book)
        val isFinished = BookReadingStatus.isFinished(book)
        val isStarted = BookReadingStatus.hasStartedReading(book)
        val formattedDate = if (book.lastReadTime > 0L) {
            val sdf = SimpleDateFormat("d MMMM yyyy г. HH:mm", Locale("ru"))
            sdf.format(Date(book.lastReadTime))
        } else {
            null
        }
        return when {
            isFinished -> if (formattedDate != null) "Прочитано (100%), $formattedDate" else "Прочитано (100%)"
            isStarted && book.currentPageIndex > 0 -> if (formattedDate != null) {
                "Стр. ${book.currentPageIndex + 1} ($percent%), $formattedDate"
            } else {
                "Стр. ${book.currentPageIndex + 1} ($percent%)"
            }
            isStarted -> if (formattedDate != null) "$percent%, $formattedDate" else "$percent%"
            else -> "Не начата (0%)"
        }
    }

    fun renderShelvesAndStatus(
        context: Context,
        book: BookEntity,
        tvStatusUnread: TextView,
        tvStatusReading: TextView,
        tvStatusFinished: TextView,
        tvQuickFavShelf: TextView,
        tvQuickWantShelf: TextView,
        tvAddShelfBtn: TextView,
        llCustomShelvesContainer: LinearLayout,
        tvEmptyShelvesHint: TextView,
        onRemoveShelf: (String) -> Unit
    ) {
        val cat = BookReadingStatus.getCategory(book)
        BookDetailDialogs.stylePill(tvStatusUnread, cat == BookReadingStatus.ReadingCategory.UNREAD)
        BookDetailDialogs.stylePill(tvStatusReading, cat == BookReadingStatus.ReadingCategory.READING)
        BookDetailDialogs.stylePill(tvStatusFinished, cat == BookReadingStatus.ReadingCategory.FINISHED)

        tvQuickFavShelf.text = if (book.isFavorite) {
            "★ ${context.getString(R.string.shelf_favorite)}"
        } else {
            "☆ ${context.getString(R.string.shelf_favorite)}"
        }
        BookDetailDialogs.stylePill(tvQuickFavShelf, book.isFavorite, "#E5C07B")

        tvQuickWantShelf.text = context.getString(R.string.shelf_want_to_read)
        BookDetailDialogs.stylePill(tvQuickWantShelf, book.isWantToRead, "#E5C07B")

        tvAddShelfBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = BookDetailDialogs.dpToPx(context, 12).toFloat()
            setColor(Color.argb(32, 229, 192, 123))
            setStroke(BookDetailDialogs.dpToPx(context, 1), Color.parseColor("#66E5C07B"))
        }

        val shelves = BookShelvesHelper.parseShelves(book.tags)
        llCustomShelvesContainer.removeAllViews()
        if (shelves.isEmpty()) {
            tvEmptyShelvesHint.visibility = View.VISIBLE
        } else {
            tvEmptyShelvesHint.visibility = View.GONE
            renderWrappingShelfRows(context, llCustomShelvesContainer, shelves, onRemoveShelf)
        }
    }

    private fun renderWrappingShelfRows(
        context: Context,
        container: LinearLayout,
        shelves: List<String>,
        onRemoveClick: (String) -> Unit
    ) {
        val availWidthPx = (context.resources.displayMetrics.widthPixels - BookDetailDialogs.dpToPx(context, 68))
            .coerceAtLeast(BookDetailDialogs.dpToPx(context, 180))
        var currentRow: LinearLayout? = null
        var currentRowWidth = 0

        fun newRow(): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = BookDetailDialogs.dpToPx(context, 6)
                }
            }.also { container.addView(it) }
        }

        for (shelf in shelves) {
            val chip = TextView(context).apply {
                text = "$shelf  ×"
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#E5C07B"))
                setPadding(
                    BookDetailDialogs.dpToPx(context, 12),
                    BookDetailDialogs.dpToPx(context, 6),
                    BookDetailDialogs.dpToPx(context, 12),
                    BookDetailDialogs.dpToPx(context, 6)
                )
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = BookDetailDialogs.dpToPx(context, 14).toFloat()
                    setColor(Color.argb(30, 229, 192, 123))
                    setStroke(BookDetailDialogs.dpToPx(context, 1), Color.parseColor("#55E5C07B"))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { onRemoveClick(shelf) }
            }
            chip.measure(
                View.MeasureSpec.makeMeasureSpec(availWidthPx, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val chipWidth = chip.measuredWidth + BookDetailDialogs.dpToPx(context, 8)
            if (currentRow == null || currentRowWidth + chipWidth > availWidthPx) {
                currentRow = newRow()
                currentRowWidth = 0
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = BookDetailDialogs.dpToPx(context, 8)
            }
            currentRow.addView(chip, lp)
            currentRowWidth += chipWidth
        }
    }

    fun removeShelfFromBook(
        activity: AppCompatActivity,
        book: BookEntity,
        shelfName: String,
        onBookUpdated: (BookEntity) -> Unit
    ) {
        val newTags = BookShelvesHelper.removeShelf(book.tags, shelfName)
        val updated = book.copy(tags = newTags)
        val appCtx = activity.applicationContext
        activity.lifecycleScope.launch {
            val db = AppDatabase.getDatabase(activity)
            withContext(Dispatchers.IO) {
                db.bookDao().updateBook(updated)
                BookMetadataSyncStore.recordTagsChange(appCtx, updated.sha1)
            }
            onBookUpdated(updated)
            CustomToast.show(activity, "Убрано с полки «$shelfName»")
        }
    }

    fun applyQuickReadingStatus(
        activity: AppCompatActivity,
        book: BookEntity,
        target: BookReadingStatus.ReadingCategory,
        onStatusUpdated: (BookEntity) -> Unit
    ) {
        val currentCat = BookReadingStatus.getCategory(book)
        if (currentCat == target) return

        val appCtx = activity.applicationContext
        fun persistStatusUpdate(updated: BookEntity, clearPrefs: Boolean, toastMsg: String) {
            activity.lifecycleScope.launch {
                val db = AppDatabase.getDatabase(activity)
                withContext(Dispatchers.IO) {
                    db.bookDao().updateProgressAndPage(
                        sha1 = updated.sha1,
                        charOffset = updated.currentProgressChar,
                        pageIndex = updated.currentPageIndex,
                        totalChars = updated.totalCharacters,
                        timestamp = updated.lastReadTime
                    )
                    val sp = activity.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
                    if (clearPrefs) {
                        sp.edit()
                            .remove("book_page_${updated.sha1}")
                            .remove(SettingsManager.bookCharOffsetKey(updated.sha1))
                            .remove("book_last_timestamp_${updated.sha1}")
                            .apply()
                        runCatching {
                            SafeProgressManager.getInstance(appCtx).clearProgress(updated.sha1)
                        }
                    } else {
                        sp.edit()
                            .putInt("book_page_${updated.sha1}", updated.currentPageIndex)
                            .putInt(SettingsManager.bookCharOffsetKey(updated.sha1), updated.currentProgressChar)
                            .putLong("book_last_timestamp_${updated.sha1}", updated.lastReadTime)
                            .apply()
                        runCatching {
                            SafeProgressManager.getInstance(appCtx).saveProgressWithTimestamp(
                                bookId = updated.sha1,
                                pageIndex = updated.currentPageIndex,
                                totalPages = 0,
                                textOffset = updated.currentProgressChar,
                                timestamp = updated.lastReadTime
                            )
                        }
                    }
                }
                onStatusUpdated(updated)
                CustomToast.show(activity, toastMsg)
            }
        }

        when (target) {
            BookReadingStatus.ReadingCategory.UNREAD -> {
                GlassDialogHelper.showDialog(
                    context = activity,
                    title = activity.getString(R.string.status_reset_title),
                    message = activity.getString(R.string.status_reset_message),
                    iconRes = R.drawable.ic_action_delete,
                    iconTint = GlassDialogHelper.WARNING,
                    positiveText = activity.getString(R.string.status_reset_confirm),
                    positiveDestructive = true,
                    onPositive = {
                        val updated = book.copy(
                            currentProgressChar = 0,
                            currentPageIndex = 0,
                            lastReadTime = 0L
                        )
                        persistStatusUpdate(updated, true, activity.getString(R.string.status_set_unread_toast))
                    },
                    negativeText = activity.getString(R.string.cancel)
                )
            }
            BookReadingStatus.ReadingCategory.READING -> {
                val safeTotal = maxOf(book.totalCharacters, 1000)
                val newChar = if (currentCat == BookReadingStatus.ReadingCategory.FINISHED) {
                    (safeTotal / 2).coerceAtLeast(1)
                } else {
                    maxOf(book.currentProgressChar, 1)
                }
                val updated = book.copy(
                    totalCharacters = safeTotal,
                    currentProgressChar = newChar,
                    lastReadTime = System.currentTimeMillis()
                )
                persistStatusUpdate(updated, false, activity.getString(R.string.status_set_reading_toast))
            }
            BookReadingStatus.ReadingCategory.FINISHED -> {
                val safeTotal = maxOf(book.totalCharacters, 1000)
                val updated = book.copy(
                    totalCharacters = safeTotal,
                    currentProgressChar = safeTotal,
                    lastReadTime = System.currentTimeMillis()
                )
                persistStatusUpdate(updated, false, activity.getString(R.string.status_set_finished_toast))
            }
        }
    }
}
