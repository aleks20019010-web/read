package com.nightread.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.TypedValue
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.nightread.app.R
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookDeletionManager
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.util.StoragePermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Диалоги карточки книги: удаление, управление полками и редактирование метаданных/обложки.
 */
internal object BookDetailDialogs {

    fun dpToPx(context: Context, dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    fun stylePill(view: TextView, selected: Boolean, accentHex: String = "#E5C07B") {
        val accent = Color.parseColor(accentHex)
        val ctx = view.context
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(ctx, 12).toFloat()
            if (selected) {
                setColor(Color.argb(44, Color.red(accent), Color.green(accent), Color.blue(accent)))
                setStroke(dpToPx(ctx, 1), accent)
            } else {
                setColor(Color.parseColor("#18FFFFFF"))
                setStroke(dpToPx(ctx, 1), Color.parseColor("#2AFFFFFF"))
            }
        }
        view.background = bg
        view.setTextColor(if (selected) accent else Color.parseColor("#C7CCD8"))
    }

    fun showDeleteConfirmation(
        activity: AppCompatActivity,
        book: BookEntity?,
        onDeleted: () -> Unit
    ) {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val hasPerm = StoragePermissionHelper.hasStoragePermission(activity)
        val cbDeleteFile = CheckBox(activity).apply {
            text = "Также удалить файл с устройства"
            isChecked = false
        }.also { GlassDialogHelper.styleCheckBox(it) }
        container.addView(cbDeleteFile)

        if (!hasPerm) {
            val hintView = TextView(activity).apply {
                text = "Примечание: без разрешения на доступ к файлам на внешнем хранилище файл с устройства может не удалиться."
                textSize = 12f
                setTextColor(GlassDialogHelper.WARNING)
                setPadding(0, dpToPx(activity, 6), 0, 0)
            }
            container.addView(hintView)
        }

        GlassDialogHelper.showDialog(
            context = activity,
            title = "Удалить книгу?",
            message = "Удалить книгу «${book?.title ?: "Без названия"}» из библиотеки?",
            iconRes = R.drawable.ic_action_delete,
            iconTint = GlassDialogHelper.DANGER,
            contentView = container,
            wrapContentInCard = true,
            positiveText = "Удалить",
            positiveDestructive = true,
            onPositive = {
                if (book != null) {
                    deleteBook(
                        activity = activity,
                        book = book,
                        deleteFromDevice = cbDeleteFile.isChecked,
                        onDeleted = onDeleted
                    )
                }
            },
            negativeText = "Отмена"
        )
    }

    private fun deleteBook(
        activity: AppCompatActivity,
        book: BookEntity,
        deleteFromDevice: Boolean,
        onDeleted: () -> Unit
    ) {
        activity.lifecycleScope.launch {
            val result = BookDeletionManager.deleteBooks(
                context = activity,
                books = listOf(book),
                deleteFromDevice = deleteFromDevice,
                recordAsDeleted = true
            )
            val msg = when {
                !deleteFromDevice -> "Книга удалена из библиотеки"
                result.failedFiles > 0 -> "Удалено из библиотеки, но файл с устройства удалить не удалось"
                result.deletedFiles > 0 -> "Книга удалена из библиотеки и с устройства"
                else -> "Книга удалена из библиотеки (файл на устройстве не найден)"
            }
            CustomToast.show(activity, msg)
            onDeleted()
        }
    }

    fun showAddShelfDialog(
        activity: AppCompatActivity,
        book: BookEntity,
        getCurrentBook: () -> BookEntity?,
        onBookUpdated: (BookEntity) -> Unit
    ) {
        activity.lifecycleScope.launch {
            val allBooks = withContext(Dispatchers.IO) {
                AppDatabase.getDatabase(activity).bookDao().getAllBooksSync()
            }
            val existingShelves = BookShelvesHelper.collectAllShelves(allBooks)
            val suggestions = (existingShelves + BookShelvesHelper.DEFAULT_PRESET_SHELVES)
                .distinctBy { it.lowercase(Locale.ROOT) }
            val selected = BookShelvesHelper.parseShelves(book.tags).toMutableList()

            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            val pillsHolder = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun rebuildSuggestionPills() {
                pillsHolder.removeAllViews()
                val availW = (activity.resources.displayMetrics.widthPixels - dpToPx(activity, 108))
                    .coerceAtLeast(dpToPx(activity, 180))
                var row: LinearLayout? = null
                var rowW = 0
                for (name in suggestions) {
                    val isSelected = selected.any { it.equals(name, ignoreCase = true) }
                    val tv = TextView(activity).apply {
                        text = if (isSelected) "✓ $name" else "+ $name"
                        textSize = 13f
                        setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                        setPadding(dpToPx(activity, 12), dpToPx(activity, 7), dpToPx(activity, 12), dpToPx(activity, 7))
                        stylePill(this, isSelected)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener {
                            val idx = selected.indexOfFirst { it.equals(name, ignoreCase = true) }
                            if (idx >= 0) selected.removeAt(idx) else selected.add(name)
                            rebuildSuggestionPills()
                        }
                    }
                    tv.measure(
                        View.MeasureSpec.makeMeasureSpec(availW, View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                    val w = tv.measuredWidth + dpToPx(activity, 8)
                    if (row == null || rowW + w > availW) {
                        row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dpToPx(activity, 8) }
                        }.also { pillsHolder.addView(it) }
                        rowW = 0
                    }
                    row.addView(
                        tv,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dpToPx(activity, 8) }
                    )
                    rowW += w
                }
            }
            rebuildSuggestionPills()
            container.addView(pillsHolder)

            val etNewShelf = GlassDialogHelper.makeInput(
                context = activity,
                hint = activity.getString(R.string.shelf_input_hint)
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dpToPx(activity, 6) }
            }
            container.addView(etNewShelf)

            GlassDialogHelper.showDialog(
                context = activity,
                title = activity.getString(R.string.shelf_dialog_title),
                iconRes = R.drawable.ic_pin,
                contentView = container,
                positiveText = activity.getString(R.string.shelf_save_action),
                onPositive = {
                    val customName = BookShelvesHelper.sanitizeShelfName(etNewShelf.text?.toString().orEmpty())
                    if (customName.isNotEmpty() && selected.none { it.equals(customName, ignoreCase = true) }) {
                        selected.add(customName)
                    }
                    val newTags = BookShelvesHelper.formatShelves(selected)
                    val latest = getCurrentBook() ?: book
                    val updated = latest.copy(tags = newTags)
                    val appCtx = activity.applicationContext
                    activity.lifecycleScope.launch {
                        val db = AppDatabase.getDatabase(activity)
                        withContext(Dispatchers.IO) {
                            db.bookDao().updateBook(updated)
                            BookMetadataSyncStore.recordTagsChange(appCtx, updated.sha1)
                        }
                        onBookUpdated(updated)
                        CustomToast.show(activity, activity.getString(R.string.shelf_updated_toast))
                    }
                },
                negativeText = activity.getString(R.string.cancel)
            )
        }
    }

    fun showEditBookDialog(
        activity: AppCompatActivity,
        book: BookEntity,
        setCoverPickedCallback: (((Uri?) -> Unit)?) -> Unit,
        launchCoverPicker: () -> Unit,
        onSaved: () -> Unit
    ) {
        BookDetailEditDialogHelper.showEditBookDialog(
            activity = activity,
            book = book,
            setCoverPickedCallback = setCoverPickedCallback,
            launchCoverPicker = launchCoverPicker,
            onSaved = onSaved
        )
    }
}
