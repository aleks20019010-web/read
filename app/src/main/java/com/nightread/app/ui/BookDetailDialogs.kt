package com.nightread.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import coil.load
import com.nightread.app.R
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookDeletionManager
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.BookShelvesHelper
import com.nightread.app.data.ReaderDocumentCache
import com.nightread.app.data.SeriesRecognitionEngine
import com.nightread.app.util.LauncherShortcutHelper
import com.nightread.app.util.StoragePermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Диалоги карточки книги: удаление, управление полками и редактирование метаданных/обложки.
 */
internal object BookDetailDialogs {
    private const val TAG = "BookDetailActivity"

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
        var pendingPickedCoverUri: Uri? = null
        var pendingClearCover = false

        fun makeFieldLabel(label: String): TextView {
            return TextView(activity).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(GlassDialogHelper.GOLD)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(activity, 10)
                    bottomMargin = dpToPx(activity, 4)
                }
            }
        }

        val rootContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        // --- Cover Preview & Picker Row ---
        val coverCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(activity, 14).toFloat()
                setColor(Color.parseColor("#18FFFFFF"))
                setStroke(dpToPx(activity, 1), Color.parseColor("#2AFFFFFF"))
            }
            setPadding(dpToPx(activity, 12), dpToPx(activity, 10), dpToPx(activity, 12), dpToPx(activity, 10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(activity, 4)
            }
        }

        val coverFrame = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dpToPx(activity, 64), dpToPx(activity, 92)).apply {
                marginEnd = dpToPx(activity, 12)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(activity, 10).toFloat()
                setColor(Color.parseColor("#CC141B2D"))
                setStroke(dpToPx(activity, 1), Color.parseColor("#55E5C07B"))
            }
            clipToOutline = true
        }
        val ivPreview = ImageView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val tvPreviewLetter = TextView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(GlassDialogHelper.GOLD)
            text = book.title.take(1).uppercase(Locale.ROOT).ifEmpty { "?" }
        }
        coverFrame.addView(ivPreview)
        coverFrame.addView(tvPreviewLetter)

        val coverControls = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvCoverStatus = TextView(activity).apply {
            text = activity.getString(R.string.book_edit_cover_label)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(GlassDialogHelper.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(activity, 8)
            }
        }
        val coverBtnsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val btnPickCover = TextView(activity).apply {
            text = activity.getString(R.string.book_edit_cover_pick)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dpToPx(activity, 10), dpToPx(activity, 7), dpToPx(activity, 10), dpToPx(activity, 7))
            stylePill(this, selected = true)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dpToPx(activity, 8)
            }
        }
        val btnResetCover = TextView(activity).apply {
            text = activity.getString(R.string.book_edit_cover_reset)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dpToPx(activity, 10), dpToPx(activity, 7), dpToPx(activity, 10), dpToPx(activity, 7))
            stylePill(this, selected = false)
            isClickable = true
            isFocusable = true
        }
        coverBtnsRow.addView(btnPickCover)
        coverBtnsRow.addView(btnResetCover)
        coverControls.addView(tvCoverStatus)
        coverControls.addView(coverBtnsRow)
        coverCard.addView(coverFrame)
        coverCard.addView(coverControls)
        rootContainer.addView(coverCard)

        fun refreshCoverPreview() {
            when {
                pendingPickedCoverUri != null -> {
                    tvPreviewLetter.visibility = View.GONE
                    ivPreview.load(pendingPickedCoverUri)
                    tvCoverStatus.text = activity.getString(R.string.book_edit_cover_selected)
                }
                pendingClearCover -> {
                    ivPreview.setImageDrawable(null)
                    tvPreviewLetter.visibility = View.VISIBLE
                    tvCoverStatus.text = activity.getString(R.string.book_edit_cover_reset_hint)
                }
                !book.coverPath.isNullOrBlank() && File(book.coverPath).exists() -> {
                    tvPreviewLetter.visibility = View.GONE
                    ivPreview.load(File(book.coverPath))
                    tvCoverStatus.text = activity.getString(R.string.book_edit_cover_label)
                }
                else -> {
                    ivPreview.setImageDrawable(null)
                    tvPreviewLetter.visibility = View.VISIBLE
                    tvCoverStatus.text = activity.getString(R.string.book_edit_cover_label)
                }
            }
        }
        refreshCoverPreview()

        setCoverPickedCallback { uri ->
            if (uri != null) {
                pendingPickedCoverUri = uri
                pendingClearCover = false
                refreshCoverPreview()
            }
        }
        btnPickCover.setOnClickListener {
            runCatching { launchCoverPicker() }
        }
        btnResetCover.setOnClickListener {
            pendingPickedCoverUri = null
            pendingClearCover = true
            refreshCoverPreview()
        }

        // --- Editable Metadata Inputs ---
        rootContainer.addView(makeFieldLabel(activity.getString(R.string.book_edit_field_title)))
        val etTitle = GlassDialogHelper.makeInput(
            context = activity,
            initialText = book.title,
            hint = activity.getString(R.string.book_edit_field_title),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        )
        rootContainer.addView(etTitle)

        rootContainer.addView(makeFieldLabel(activity.getString(R.string.book_edit_field_author)))
        val etAuthor = GlassDialogHelper.makeInput(
            context = activity,
            initialText = book.author?.takeIf { it.isNotBlank() && it != "Неизвестен" }.orEmpty(),
            hint = activity.getString(R.string.book_edit_field_author),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        )
        rootContainer.addView(etAuthor)

        val seriesLabelRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(activity, 10)
                bottomMargin = dpToPx(activity, 4)
            }
        }
        val tvSeriesLbl = TextView(activity).apply {
            text = activity.getString(R.string.book_edit_field_series)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(GlassDialogHelper.GOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvIndexLbl = TextView(activity).apply {
            text = activity.getString(R.string.book_edit_field_series_index)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(GlassDialogHelper.GOLD)
            layoutParams = LinearLayout.LayoutParams(dpToPx(activity, 86), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        seriesLabelRow.addView(tvSeriesLbl)
        seriesLabelRow.addView(tvIndexLbl)
        rootContainer.addView(seriesLabelRow)

        val seriesInputsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val etSeries = GlassDialogHelper.makeInput(
            context = activity,
            initialText = book.series.orEmpty(),
            hint = activity.getString(R.string.book_edit_field_series),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dpToPx(activity, 8)
            }
        }
        val etSeriesIndex = GlassDialogHelper.makeInput(
            context = activity,
            initialText = book.seriesIndex?.takeIf { it > 0 }?.toString().orEmpty(),
            hint = "№",
            inputTypeFlags = InputType.TYPE_CLASS_NUMBER
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dpToPx(activity, 86), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        seriesInputsRow.addView(etSeries)
        seriesInputsRow.addView(etSeriesIndex)
        rootContainer.addView(seriesInputsRow)

        val btnAutoSeries = TextView(activity).apply {
            text = activity.getString(R.string.book_edit_auto_series)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(dpToPx(activity, 12), dpToPx(activity, 6), dpToPx(activity, 12), dpToPx(activity, 6))
            stylePill(this, selected = true)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(activity, 8)
            }
            setOnClickListener {
                val match = SeriesRecognitionEngine.extractSeries(
                    title = etTitle.text?.toString().orEmpty(),
                    filename = book.filePath?.substringAfterLast('/')
                )
                if (match != null) {
                    etSeries.setText(match.seriesName)
                    match.seriesIndex?.let { idx ->
                        etSeriesIndex.setText(idx.toInt().toString())
                    }
                } else {
                    CustomToast.show(activity, activity.getString(R.string.book_edit_auto_series_not_found))
                }
            }
        }
        rootContainer.addView(btnAutoSeries)

        rootContainer.addView(makeFieldLabel(activity.getString(R.string.book_edit_field_language)))
        val etLanguage = GlassDialogHelper.makeInput(
            context = activity,
            initialText = book.language ?: "ru",
            hint = "ru / en / de",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT
        )
        rootContainer.addView(etLanguage)

        rootContainer.addView(makeFieldLabel(activity.getString(R.string.book_edit_field_annotation)))
        val etAnnotation = GlassDialogHelper.makeInput(
            context = activity,
            initialText = book.annotation?.takeIf { it != "Аннотация отсутствует" }.orEmpty(),
            hint = activity.getString(R.string.book_edit_field_annotation),
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            singleLine = false,
            minLines = 3,
            maxLines = 6
        )
        rootContainer.addView(etAnnotation)

        val scrollView = NestedScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            addView(rootContainer)
            post {
                val maxH = (activity.resources.displayMetrics.heightPixels * 0.56f).toInt()
                if (height > maxH) {
                    layoutParams = layoutParams.apply { height = maxH }
                }
            }
        }

        val dialog = GlassDialogHelper.buildDialog(
            context = activity,
            title = activity.getString(R.string.book_edit_title),
            iconRes = R.drawable.ic_action_edit,
            contentView = scrollView,
            positiveText = activity.getString(R.string.shelf_save_action),
            positiveAutoDismiss = false,
            onPositive = { dlg ->
                val newTitle = etTitle.text?.toString()?.trim().orEmpty()
                if (newTitle.isEmpty()) {
                    CustomToast.show(activity, activity.getString(R.string.book_edit_empty_title_error))
                    return@buildDialog
                }
                val newAuthor = etAuthor.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "Неизвестен"
                val newSeries = etSeries.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val newSeriesIndex = etSeriesIndex.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it > 0 }
                val newLanguage = etLanguage.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "ru"
                val newAnnotation = etAnnotation.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }

                val pickedUri = pendingPickedCoverUri
                val shouldClearCover = pendingClearCover
                val appCtx = activity.applicationContext

                activity.lifecycleScope.launch {
                    val savedOk = withContext(Dispatchers.IO) {
                        runCatching {
                            val db = AppDatabase.getDatabase(activity)
                            val latest = db.bookDao().getBookBySha1(book.sha1) ?: book
                            val resolvedCoverPath = when {
                                pickedUri != null -> saveCustomCoverFromUri(activity, pickedUri, book.sha1) ?: latest.coverPath
                                shouldClearCover -> {
                                    deleteCustomCoversForSha1(activity, book.sha1, latest.coverPath)
                                    null
                                }
                                else -> latest.coverPath
                            }
                            val coverAction = when {
                                pickedUri != null && resolvedCoverPath != null && resolvedCoverPath != latest.coverPath ->
                                    BookMetadataSyncStore.CoverAction.CUSTOM
                                shouldClearCover ->
                                    BookMetadataSyncStore.CoverAction.CLEARED
                                else ->
                                    BookMetadataSyncStore.CoverAction.UNCHANGED
                            }
                            val updated = latest.copy(
                                title = newTitle,
                                author = newAuthor,
                                series = newSeries,
                                seriesIndex = if (newSeries != null) newSeriesIndex else null,
                                language = newLanguage,
                                annotation = newAnnotation,
                                coverPath = resolvedCoverPath
                            )
                            db.bookDao().updateBook(updated)
                            BookMetadataSyncStore.recordMetadataEdit(appCtx, updated, coverAction)
                            ReaderDocumentCache.invalidate(book.sha1)
                            LauncherShortcutHelper.refresh(appCtx)
                        }.isSuccess
                    }
                    if (savedOk) {
                        dlg.dismiss()
                        CustomToast.show(activity, activity.getString(R.string.book_edit_saved_toast))
                        onSaved()
                    } else {
                        CustomToast.show(activity, activity.getString(R.string.book_edit_save_error_toast))
                    }
                }
            },
            negativeText = activity.getString(R.string.cancel)
        )
        dialog.setOnDismissListener {
            setCoverPickedCallback(null)
        }
        dialog.show()
        GlassDialogHelper.applyGlassWindow(dialog)
    }

    private fun deleteCustomCoversForSha1(context: Context, sha1: String, currentCoverPath: String?) {
        val coversDir = File(context.filesDir, "covers")
        if (coversDir.exists()) {
            coversDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("${sha1}_custom_") || file.name == "${sha1}.jpg") {
                    runCatching { file.delete() }
                }
            }
        }
        if (!currentCoverPath.isNullOrBlank()) {
            val f = File(currentCoverPath)
            if (f.exists() && f.parentFile?.absolutePath == coversDir.absolutePath) {
                runCatching { f.delete() }
            }
        }
    }

    private fun saveCustomCoverFromUri(context: Context, uri: Uri, sha1: String): String? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val maxEdge = 1024
            var sampleSize = 1
            while ((boundsOpts.outWidth / sampleSize) > maxEdge * 2 || (boundsOpts.outHeight / sampleSize) > maxEdge * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            val scaled = if (decoded.width > maxEdge || decoded.height > maxEdge) {
                val ratio = minOf(maxEdge.toFloat() / decoded.width, maxEdge.toFloat() / decoded.height)
                val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val coversDir = File(context.filesDir, "covers")
            if (!coversDir.exists()) coversDir.mkdirs()
            coversDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("${sha1}_custom_")) {
                    runCatching { file.delete() }
                }
            }
            val outFile = File(coversDir, "${sha1}_custom_${System.currentTimeMillis()}.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            if (!scaled.isRecycled) scaled.recycle()
            outFile.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save custom cover from uri=$uri", e)
            null
        }
    }
}
