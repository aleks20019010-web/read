package com.nightread.app.ui.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.webkit.WebView
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WbSunny
import androidx.fragment.app.FragmentActivity
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookMediaHelper
import com.nightread.app.data.BookmarkDatabase
import com.nightread.app.data.BookmarkEntity
import com.nightread.app.data.BookmarkSyncManager
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncOutboxManager
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.service.ProgressSyncWorker
import com.nightread.app.ui.BookReaderActivity
import com.nightread.app.ui.BookmarksListBottomSheet
import com.nightread.app.ui.BrightnessHelper
import com.nightread.app.ui.SelectionBottomSheet
import com.nightread.app.ui.SettingsBottomSheet
import kotlinx.coroutines.launch
import org.json.JSONTokener
import java.util.UUID
import kotlin.math.abs

internal object ReaderSessionInteractionHelper {

    fun triggerVibration(context: Context, isWakeUp: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                if (isWakeUp) {
                    val timings = longArrayOf(0L, 400L, 150L, 400L, 150L, 500L)
                    val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val attrs = VibrationAttributes.Builder()
                            .setUsage(VibrationAttributes.USAGE_ALARM)
                            .build()
                        vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1), attrs)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val attrs = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1), attrs)
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(timings, -1)
                    }
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val attrs = VibrationAttributes.Builder()
                            .setUsage(VibrationAttributes.USAGE_ALARM)
                            .build()
                        vibrator.vibrate(VibrationEffect.createOneShot(35L, 255), attrs)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val attrs = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(VibrationEffect.createOneShot(35L, 255), attrs)
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(35L)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun toggleBookmarkAtCurrentOffset(
        state: ReaderSessionState,
        bookmarks: List<BookmarkEntity>,
        showIndicator: Boolean
    ) {
        val context = state.context
        val currentOffset = state.savedTextOffset
        val isBookmarked = bookmarks.any { abs(it.charOffset - currentOffset) < 50 }
        val snippetAnchor = ReadingPositionAnchorHelper.extractSnippet(state.mainText, currentOffset)
        state.coroutineScope.launch {
            if (isBookmarked) {
                val target = bookmarks.firstOrNull { abs(it.charOffset - currentOffset) < 50 }
                if (target != null) {
                    val now = System.currentTimeMillis()
                    BookmarkSyncManager.markDeletedKey(
                        context,
                        BookmarkSyncManager.buildSyncKey(target.bookTitle, target.charOffset, target.snippet)
                    )
                    if (target.syncUuid.isBlank()) {
                        val ensuredUuid = BookmarkSyncManager.deterministicLegacyUuid(
                            target.bookTitle,
                            target.charOffset,
                            target.snippet
                        )
                        BookmarkDatabase.getDatabase(context).bookmarkDao().updateSyncMetadata(target.id, ensuredUuid, now)
                    }
                    state.bookmarkRepo.deleteBookmarkAtOffset(state.sha1, target.charOffset)
                    SyncOutboxManager.markBookmarksDirty(context, now, state.sha1)
                    ProgressSyncWorker.schedulePendingSync(context)
                }
            } else {
                val now = System.currentTimeMillis()
                val snippet = "Стр. ${state.currentWebViewPage + 1}"
                val uuid = UUID.randomUUID().toString()
                BookmarkSyncManager.unmarkDeletedKey(
                    context,
                    BookmarkSyncManager.buildSyncKey(state.bookTitle, currentOffset, snippet)
                )
                state.bookmarkRepo.insertBookmark(
                    BookmarkEntity(
                        bookSha1 = state.sha1,
                        bookTitle = state.bookTitle,
                        charOffset = currentOffset,
                        pageIndex = state.currentWebViewPage,
                        snippet = snippet,
                        timestamp = now,
                        syncUuid = uuid,
                        updatedAt = now,
                        isDeleted = false,
                        anchorSnippet = snippetAnchor
                    )
                )
                SyncOutboxManager.markBookmarksDirty(context, now, state.sha1)
                ProgressSyncWorker.schedulePendingSync(context)
            }
        }
        if (showIndicator) {
            if (SettingsManager.isHapticFeedbackEnabled(context)) state.triggerVibration(false)
            state.showGestureIndicator(
                if (isBookmarked) "Закладка удалена" else "Закладка добавлена",
                if (isBookmarked) Icons.Filled.BookmarkBorder else Icons.Filled.Bookmark
            )
        }
    }

    fun cycleQuickThemeFromTopBar(state: ReaderSessionState) {
        val themes = listOf("light", "sepia", "sepia_contrast", "dark", "amoled")
        val normalized = when (state.readingThemeStr.lowercase()) {
            "day" -> "light"
            "night" -> "dark"
            "sepia-contrast" -> "sepia_contrast"
            else -> state.readingThemeStr.lowercase()
        }
        val currentIdx = themes.indexOf(normalized).coerceAtLeast(0)
        val nextTheme = themes[(currentIdx + 1) % themes.size]
        SettingsManager.setReadingTheme(state.context, nextTheme)
    }

    fun toggleDayNightFromCornerTap(state: ReaderSessionState) {
        val context = state.context
        val currentTheme = SettingsManager.getReadingTheme(context).lowercase()
        val isCurrentlyNight = SettingsManager.isNightTheme(currentTheme) || currentTheme == "amoled"
        val prefs = context.getSharedPreferences(SettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        if (isCurrentlyNight) {
            val savedDayTheme = prefs.getString("user_preferred_day_theme", null)
                ?.takeIf {
                    it.isNotBlank() &&
                        !SettingsManager.isNightTheme(it.lowercase()) &&
                        it.lowercase() != "amoled"
                }
                ?: SettingsManager.getUserPreferredDayTheme(context)
            SettingsManager.setReadingTheme(context, savedDayTheme)
            state.readingThemeStr = savedDayTheme
            val labelName = when (savedDayTheme.lowercase()) {
                "light", "day" -> "День"
                "sepia_contrast", "sepia-contrast" -> "Сепия контраст"
                "sepia" -> "Сепия"
                else -> savedDayTheme
            }
            state.showGestureIndicator("Тема: $labelName", Icons.Filled.WbSunny)
        } else {
            prefs.edit().putString("user_preferred_day_theme", currentTheme).apply()
            SettingsManager.setReadingTheme(context, "amoled")
            state.readingThemeStr = "amoled"
            state.showGestureIndicator("Тема: Ночь", Icons.Filled.WbSunny)
        }
    }

    private fun lookupDomElementText(wv: WebView?, cleanId: String, onDecoded: (String?) -> Unit) {
        if (wv != null && cleanId.isNotEmpty()) {
            val js = "(function(){ var el = document.getElementById('$cleanId') || document.querySelector('[name=\"$cleanId\"]'); return el ? (el.innerText || el.textContent || '') : ''; })()"
            wv.evaluateJavascript(js) { raw ->
                val decoded = raw?.let {
                    try { JSONTokener(it).nextValue()?.toString() } catch (_: Exception) { null }
                }?.trim()
                onDecoded(decoded)
            }
        } else {
            onDecoded(null)
        }
    }

    fun handleNoteClicked(state: ReaderSessionState, noteId: String) {
        if (state.isFootnotePopupEnabled) {
            val cleanId = noteId.trim().removePrefix("#").replace("'", "\\'")
            val wv = state.webViewRef
            if (wv != null && cleanId.isNotEmpty()) {
                lookupDomElementText(wv, cleanId) { decoded ->
                    val body = decoded?.takeIf { it.isNotBlank() && it != "null" }
                        ?: BookMediaHelper.lookupNote(state.notesMap, noteId)
                        ?: "Текст сноски не найден ($cleanId)"
                    state.activeFootnotePopup = ReaderFootnotePopupState(
                        label = cleanId,
                        href = noteId,
                        body = body
                    )
                }
            } else {
                val body = BookMediaHelper.lookupNote(state.notesMap, noteId)
                    ?: "Текст сноски не найден"
                state.activeFootnotePopup = ReaderFootnotePopupState(
                    label = cleanId,
                    href = noteId,
                    body = body
                )
            }
        } else {
            state.jumpBackPoint = ReaderJumpBackPoint(
                offset = state.savedTextOffset,
                page = state.currentWebViewPage,
                label = state.makeJumpBackLabel(state.savedTextOffset, state.currentWebViewPage)
            )
        }
    }

    fun handleFootnoteClicked(state: ReaderSessionState, href: String, label: String) {
        if (state.isFootnotePopupEnabled) {
            val cleanId = href.trim().removePrefix("#").replace("'", "\\'")
            val displayLabel = label.trim().ifEmpty { cleanId }
            lookupDomElementText(state.webViewRef, cleanId) { domText ->
                val body = domText?.takeIf { it.isNotBlank() && it != "null" }
                    ?: BookMediaHelper.lookupNote(state.notesMap, href)
                    ?: "Текст сноски не найден (${cleanId.ifEmpty { href }})"
                state.activeFootnotePopup = ReaderFootnotePopupState(
                    label = displayLabel,
                    href = href,
                    body = body
                )
            }
        } else {
            state.jumpBackPoint = ReaderJumpBackPoint(
                offset = state.savedTextOffset,
                page = state.currentWebViewPage,
                label = state.makeJumpBackLabel(state.savedTextOffset, state.currentWebViewPage)
            )
        }
    }

    fun handleWordSelected(fragmentActivity: FragmentActivity?, selectedText: String) {
        if (selectedText.isNotBlank()) {
            fragmentActivity?.supportFragmentManager?.let { fm ->
                if (!fm.isStateSaved) {
                    (fm.findFragmentByTag("SelectionBottomSheet") as? SelectionBottomSheet)
                        ?.dismissAllowingStateLoss()
                    val sheet = SelectionBottomSheet.newInstance(selectedText)
                    sheet.show(fm, "SelectionBottomSheet")
                }
            }
        }
    }

    fun handleVerticalScroll(
        state: ReaderSessionState,
        screenWidthPx: Int,
        startX: Float,
        dragAmount: Float
    ) {
        if (abs(dragAmount) > 1.5f) {
            state.lastInteractionTime = System.currentTimeMillis()
            if (startX < screenWidthPx / 2f) {
                if (state.isAutoBrightnessEnabled) {
                    state.isAutoBrightnessEnabled = false
                    SettingsManager.setAutoBrightnessEnabled(state.context, false)
                }
                state.currentBrightness = (state.currentBrightness - dragAmount / 600f).coerceIn(0.02f, 1f)
                val act = state.activity
                if (act != null) {
                    BrightnessHelper.setBrightness(act, state.currentBrightness)
                }
                SettingsManager.setBrightness(state.context, state.currentBrightness)
                state.showGestureIndicator("Яркость: ${(state.currentBrightness * 100).toInt()}%", Icons.Filled.WbSunny)
            } else {
                state.currentWarmth = (state.currentWarmth - dragAmount / 5f).toInt().coerceIn(0, 100)
                val warmOn = state.currentWarmth > 0
                state.isAmberEnabled = warmOn
                SettingsManager.setAmberFilterIntensity(state.context, state.currentWarmth)
                SettingsManager.setAmberFilterEnabled(state.context, warmOn)
                state.showGestureIndicator(
                    "Теплота: ${state.currentWarmth}%",
                    Icons.Filled.Thermostat
                )
            }
        }
    }

    fun openBookmarksSheet(fragmentActivity: FragmentActivity?, sha1: String) {
        fragmentActivity?.supportFragmentManager?.let { fm ->
            if (!fm.isStateSaved && fm.findFragmentByTag("BookmarksList") == null) {
                BookmarksListBottomSheet.newInstance(sha1).show(fm, "BookmarksList")
            }
        }
    }

    fun openSettingsSheet(fragmentActivity: FragmentActivity?) {
        fragmentActivity?.supportFragmentManager?.let { fm ->
            if (!fm.isStateSaved && fm.findFragmentByTag("SettingsBottomSheet") == null) {
                SettingsBottomSheet().show(fm, "SettingsBottomSheet")
            }
        }
    }

    fun openNextSeriesBook(context: Context, activity: Activity?, nb: BookEntity) {
        (context as? BookReaderActivity)?.suppressLastBookRecord = true
        SafeProgressManager.getInstance(context).saveLastOpenedBookIdSync(nb.sha1)
        SettingsManager.setLastReadBookSha1(context, nb.sha1)
        SyncSettingsManager.recordLastReadBook(context, nb.sha1)
        val openNext = Intent(context, BookReaderActivity::class.java).apply {
            putExtra("BOOK_SHA1", nb.sha1)
        }
        context.startActivity(openNext)
        activity?.finish()
    }
}
