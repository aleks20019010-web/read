package com.nightread.app.ui

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.palette.graphics.Palette
import coil.load
import com.nightread.app.R
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookFileResolver
import com.nightread.app.data.BookFormatHelper
import com.nightread.app.data.BookMetadataSyncStore
import com.nightread.app.data.EpubIdentifierHelper
import com.nightread.app.service.MobiParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Загрузка/извлечение обложки, палитра фона и анимации карточки книги.
 */
internal object BookDetailCoverAndPaletteHelper {

    fun loadAndBindCover(
        activity: AppCompatActivity,
        book: BookEntity,
        db: AppDatabase,
        ivCover: ImageView,
        tvCoverLetter: TextView,
        coordinatorLayout: CoordinatorLayout?,
        flCoverContainer: View?,
        btnReadToolbar: TextView,
        onTransitionReady: () -> Unit
    ) {
        val existingCoverFile = if (!book.coverPath.isNullOrEmpty()) File(book.coverPath) else null
        if (existingCoverFile != null && existingCoverFile.exists()) {
            ivCover.load(existingCoverFile) {
                listener(
                    onSuccess = { _, result ->
                        val bitmapDrawable = result.drawable as? BitmapDrawable
                        val bitmap = bitmapDrawable?.bitmap
                        if (bitmap != null) {
                            Palette.from(bitmap).generate { palette ->
                                if (palette != null) {
                                    applyPaletteColors(
                                        activity = activity,
                                        palette = palette,
                                        coordinatorLayout = coordinatorLayout,
                                        flCoverContainer = flCoverContainer,
                                        btnReadToolbar = btnReadToolbar
                                    )
                                }
                            }
                        }
                        onTransitionReady()
                    },
                    onError = { _, _ ->
                        onTransitionReady()
                    }
                )
            }
            tvCoverLetter.visibility = View.GONE
        } else if (!book.filePath.isNullOrEmpty() &&
            BookFormatHelper.isWebViewBook(book.filePath) &&
            !BookMetadataSyncStore.isCoverExplicitlyCleared(activity, book.sha1)
        ) {
            ivCover.setImageDrawable(null)
            tvCoverLetter.visibility = View.VISIBLE
            tvCoverLetter.text = if (book.title.isNotEmpty()) book.title.take(1).uppercase(Locale.ROOT) else "?"
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val bookFile = BookFileResolver.resolveBookFile(activity, book, db)
                if (bookFile != null && bookFile.exists()) {
                    val extractedCover = extractFallbackWebViewCover(activity, book, bookFile)
                    if (!extractedCover.isNullOrEmpty() && File(extractedCover).exists()) {
                        db.bookDao().updateBook(book.copy(coverPath = extractedCover))
                        withContext(Dispatchers.Main) {
                            tvCoverLetter.visibility = View.GONE
                            ivCover.load(File(extractedCover))
                        }
                    }
                }
            }
            onTransitionReady()
        } else {
            ivCover.setImageDrawable(null)
            tvCoverLetter.visibility = View.VISIBLE
            tvCoverLetter.text = if (book.title.isNotEmpty()) book.title.take(1).uppercase(Locale.ROOT) else "?"
            onTransitionReady()
        }
    }

    private fun extractFallbackWebViewCover(
        activity: AppCompatActivity,
        book: BookEntity,
        bookFile: File
    ): String? {
        val resolvedPath = bookFile.absolutePath
        return if (resolvedPath.endsWith(".epub", ignoreCase = true)) {
            val metadata = EpubIdentifierHelper.getEpubMetadata(bookFile)
            EpubIdentifierHelper.extractAndSaveEpubCover(bookFile, metadata?.coverPath, book.sha1, activity)
        } else if (
            resolvedPath.endsWith(".html", ignoreCase = true) ||
            resolvedPath.endsWith(".htm", ignoreCase = true) ||
            resolvedPath.endsWith(".md", ignoreCase = true) ||
            resolvedPath.endsWith(".docx", ignoreCase = true) ||
            resolvedPath.endsWith(".doc", ignoreCase = true)
        ) {
            null
        } else {
            val parsed = MobiParser.parse(bookFile, book.title)
            if (parsed.coverBytes != null && parsed.coverBytes.isNotEmpty()) {
                try {
                    val coversDir = File(activity.filesDir, "covers")
                    if (!coversDir.exists()) coversDir.mkdirs()
                    val coverFile = File(coversDir, "${book.sha1}.jpg")
                    coverFile.writeBytes(parsed.coverBytes)
                    coverFile.absolutePath
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        }
    }

    fun applyPaletteColors(
        activity: AppCompatActivity,
        palette: Palette,
        coordinatorLayout: CoordinatorLayout?,
        flCoverContainer: View?,
        btnReadToolbar: TextView
    ) {
        val defaultAccent = ContextCompat.getColor(activity, R.color.accent)
        val vibrantColor = palette.getVibrantColor(palette.getLightVibrantColor(palette.getDominantColor(defaultAccent)))
        val darkMutedColor = palette.getDarkMutedColor(palette.getDarkVibrantColor(0xFF140C26.toInt()))

        if (coordinatorLayout != null) {
            val bgGradient = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    adjustAlpha(vibrantColor, 0.28f),
                    adjustAlpha(darkMutedColor, 0.12f),
                    0x00000000
                )
            )
            coordinatorLayout.background = bgGradient
        }

        if (flCoverContainer != null) {
            val coverGlow = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setStroke(0, 0)
                colors = intArrayOf(
                    adjustAlpha(vibrantColor, 0.36f),
                    0x00000000
                )
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    175f,
                    activity.resources.displayMetrics
                )
            }
            flCoverContainer.background = coverGlow
        }

        btnReadToolbar.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#E5C07B"))
        btnReadToolbar.setTextColor(Color.parseColor("#12141A"))
    }

    fun animateFavoriteIcon(ivFavorite: ImageView) {
        val scaleXUp = ObjectAnimator.ofFloat(ivFavorite, View.SCALE_X, 1.0f, 1.3f).setDuration(150)
        val scaleYUp = ObjectAnimator.ofFloat(ivFavorite, View.SCALE_Y, 1.0f, 1.3f).setDuration(150)
        val scaleXDown = ObjectAnimator.ofFloat(ivFavorite, View.SCALE_X, 1.3f, 1.0f).setDuration(150)
        val scaleYDown = ObjectAnimator.ofFloat(ivFavorite, View.SCALE_Y, 1.3f, 1.0f).setDuration(150)

        val zoomUp = AnimatorSet().apply {
            playTogether(scaleXUp, scaleYUp)
        }
        val zoomDown = AnimatorSet().apply {
            playTogether(scaleXDown, scaleYDown)
        }

        val pulseSet = AnimatorSet().apply {
            playSequentially(zoomUp, zoomDown)
        }
        pulseSet.start()
    }

    fun animateCoverIntro(ivCover: ImageView) {
        ivCover.scaleX = 0.85f
        ivCover.scaleY = 0.85f
        ivCover.alpha = 0f

        ivCover.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .alpha(1.0f)
            .setDuration(350)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun adjustAlpha(color: Int, factor: Float): Int {
        val alpha = Math.round(Color.alpha(color) * factor)
        val red = Color.red(color)
        val green = Color.green(color)
        val blue = Color.blue(color)
        return Color.argb(alpha, red, green, blue)
    }
}
