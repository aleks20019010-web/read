package com.nightread.app

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.util.Log
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncSettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal object MainSplashController {

    private const val TAG = "MainActivity"

    suspend fun resolveStartupBookSha1(
        context: Context,
        requestedOpenBookSha1: String?,
        preventAutoOpen: Boolean,
        hasAutoOpenedInSession: Boolean,
        onSelected: () -> Unit
    ): String? {
        if (requestedOpenBookSha1 != null && !preventAutoOpen) {
            return try {
                val db = AppDatabase.getDatabase(context)
                val requestedBook = db.bookDao().getBookBySha1(requestedOpenBookSha1)
                if (requestedBook != null && requestedBook.sha1.isNotEmpty()) {
                    SafeProgressManager.getInstance(context).saveLastOpenedBookId(requestedBook.sha1)
                    SettingsManager.setLastReadBookSha1(context, requestedBook.sha1)
                    SyncSettingsManager.recordLastReadBook(context, requestedBook.sha1)
                    onSelected()
                    requestedBook.sha1
                } else {
                    null
                }
            } catch (e: Exception) {
                Log.w(TAG, "Startup requested-book lookup failed", e)
                null
            }
        }

        if (preventAutoOpen || hasAutoOpenedInSession) {
            return null
        }

        return try {
            val progressMgr = SafeProgressManager.getInstance(context)
            val safeSha1 = progressMgr.getLastOpenedBookId()
            val syncSha1 = SyncSettingsManager.getLastReadBookSha1(context)
            val settingsSha1 = SettingsManager.getLastReadBookSha1(context)
            val db = AppDatabase.getDatabase(context)
            val bookDao = db.bookDao()
            val uniqueSha1s = listOfNotNull(syncSha1, settingsSha1, safeSha1)
                .filter { it.isNotEmpty() }
                .distinct()

            val orderedCandidates = coroutineScope {
                val booksBySha1Deferred = uniqueSha1s.associateWith { id ->
                    async(Dispatchers.IO) { bookDao.getBookBySha1(id) }
                }
                val lastActiveDeferred = async(Dispatchers.IO) { bookDao.getLastActiveReadingBook() }
                val lastReadDeferred = async(Dispatchers.IO) { bookDao.getLastReadBook() }

                val syncBook = syncSha1?.let { booksBySha1Deferred[it]?.await() }
                val settingsBook = settingsSha1?.let { booksBySha1Deferred[it]?.await() }
                val safeBook = safeSha1?.let { booksBySha1Deferred[it]?.await() }
                val dbLastActive = lastActiveDeferred.await()
                val dbLastRead = lastReadDeferred.await()

                // Собираем кандидатов в порядке приоритета источников, отбирая самую свежую активную (недочитанную) книгу
                val ordered = listOfNotNull(
                    syncBook,
                    dbLastActive,
                    dbLastRead,
                    settingsBook,
                    safeBook
                ).distinctBy { it.sha1 }
                ordered to syncBook
            }

            val candidatesList = orderedCandidates.first
            val syncBook = orderedCandidates.second

            val nonFinished = candidatesList.filter {
                !BookReadingStatus.isFinished(it)
            }

            val candidate = when {
                nonFinished.isNotEmpty() -> {
                    // Если есть явно последняя открытая незавершённая книга (syncBook),
                    // но в БД есть книга с более свежим lastReadTime — берём ту, что свежее по времени чтения
                    val topByTime = nonFinished.maxByOrNull { it.lastReadTime }
                    if (syncBook != null && !BookReadingStatus.isFinished(syncBook) &&
                        (topByTime == null || syncBook.lastReadTime >= topByTime.lastReadTime)
                    ) {
                        syncBook
                    } else {
                        topByTime ?: nonFinished.first()
                    }
                }
                else -> candidatesList.maxByOrNull { it.lastReadTime }
            }

            if (candidate != null && candidate.sha1.isNotEmpty()) {
                progressMgr.saveLastOpenedBookId(candidate.sha1)
                SettingsManager.setLastReadBookSha1(context, candidate.sha1)
                SyncSettingsManager.recordLastReadBook(context, candidate.sha1)
                onSelected()
                candidate.sha1
            } else {
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Startup last-book lookup failed", e)
            null
        }
    }

    fun runSplashAnimation(activity: MainActivity) {
        val tvSplashTitle = activity.findViewById<TextView>(R.id.tv_splash_title)
        val tvSplashSubtitle = activity.findViewById<TextView>(R.id.tv_splash_subtitle)
        val cardMood = activity.findViewById<View>(R.id.card_mood)
        val layoutGlowingIcon = activity.findViewById<View>(R.id.layout_glowing_icon)
        val viewIconGlow = activity.findViewById<View>(R.id.view_icon_glow)
        val ivLogo = activity.findViewById<ImageView>(R.id.iv_splash_logo)
        val layoutSplashLoading = activity.findViewById<LinearLayout>(R.id.layout_splash_loading)

        viewIconGlow?.let { glow ->
            val scaleXAnimator = ObjectAnimator.ofFloat(glow, "scaleX", 1.0f, 1.25f).apply {
                duration = 2000
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
            }
            val scaleYAnimator = ObjectAnimator.ofFloat(glow, "scaleY", 1.0f, 1.25f).apply {
                duration = 2000
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
            }
            val alphaAnimator = ObjectAnimator.ofFloat(glow, "alpha", 0.18f, 0.45f).apply {
                duration = 2000
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
            }
            AnimatorSet().apply {
                playTogether(scaleXAnimator, scaleYAnimator, alphaAnimator)
                start()
            }
        }

        layoutGlowingIcon?.let { iconContainer ->
            ObjectAnimator.ofFloat(iconContainer, "translationY", -12f, 12f).apply {
                duration = 2500
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }

        ivLogo?.let { logo ->
            ObjectAnimator.ofFloat(logo, "rotation", 0f, 360f).apply {
                duration = 32000
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
        }

        tvSplashTitle?.alpha = 0f
        tvSplashTitle?.translationY = -30f
        tvSplashSubtitle?.alpha = 0f
        tvSplashSubtitle?.translationY = -30f
        cardMood?.alpha = 0f
        cardMood?.scaleX = 0.88f
        cardMood?.scaleY = 0.88f
        layoutSplashLoading?.alpha = 0f
        layoutSplashLoading?.translationY = 40f

        tvSplashTitle?.animate()?.alpha(1f)?.translationY(0f)?.setDuration(800)?.setInterpolator(DecelerateInterpolator())?.start()
        tvSplashSubtitle?.animate()?.alpha(1f)?.translationY(0f)?.setDuration(800)?.setStartDelay(150)?.setInterpolator(DecelerateInterpolator())?.start()
        cardMood?.animate()?.alpha(1f)?.scaleX(1.0f)?.scaleY(1.0f)?.setDuration(950)?.setStartDelay(300)?.setInterpolator(OvershootInterpolator(1.1f))?.start()
        layoutSplashLoading?.animate()?.alpha(1f)?.translationY(0f)?.setDuration(850)?.setStartDelay(750)?.setInterpolator(OvershootInterpolator(1.2f))?.start()
    }
}
