package com.nightread.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.nightread.app.MainActivity
import com.nightread.app.R
import com.nightread.app.data.CloudProgressSyncHelper
import com.nightread.app.data.DictionaryDownloader
import com.nightread.app.data.NoteColorHelper
import com.nightread.app.data.NoteManager
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.ReadingStatsManager
import com.nightread.app.data.RecommendationSignalStore
import com.nightread.app.data.SafeProgressManager
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncBackendFactory
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.service.ProgressSyncWorker
import com.nightread.app.util.LauncherShortcutHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookReaderActivity : FragmentActivity() {

    private var openedBookTitle: String = ""
    private var openedBookSha1: String = ""
    private var openedBookText: String = ""
    private var hasBookLoadError: Boolean = false
    private var cloudCheckDone: Boolean = false
    private var readingSessionStartMs: Long = 0L
    var currentCharOffset: Int = 0
    var currentPageIndex: Int = 0
    var hasCurrentCharOffsetUpdate: Boolean = false
    var suppressLastBookRecord: Boolean = false
    var onNextPage: (() -> Unit)? = null
    var onPrevPage: (() -> Unit)? = null
    var shouldInterceptVolumeKeys: (() -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if ((event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) &&
            shouldInterceptVolumeKeys?.invoke() == true
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_VOLUME_DOWN -> onNextPage?.invoke()
                    KeyEvent.KEYCODE_VOLUME_UP -> onPrevPage?.invoke()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.hide(WindowInsetsCompat.Type.statusBars())
        insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val sha1 = intent.getStringExtra("BOOK_SHA1") ?: ""
        val initialNavigateOffset = intent.getIntExtra("NAVIGATE_TO_OFFSET", -1)
        openedBookSha1 = sha1
        if (sha1.isNotEmpty()) {
            SyncSettingsManager.recordLastReadBook(this, sha1)
            SettingsManager.setLastReadBookSha1(this, sha1)
            SafeProgressManager.getInstance(applicationContext).saveLastOpenedBookId(sha1)
            LauncherShortcutHelper.refresh(applicationContext)
        }

        setContent {
            var bookTitle by remember { mutableStateOf("Загрузка книги...") }
            var authorName by remember { mutableStateOf("") }
            var bookText by remember { mutableStateOf("") }
            var bookNotesMap by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
            var isLoading by remember { mutableStateOf(true) }
            var hasLoadError by remember { mutableStateOf(false) }

            LaunchedEffect(sha1) {
                if (sha1.isNotEmpty()) {
                    val result = withContext(Dispatchers.IO) {
                        ReaderBookContentLoader.loadBook(applicationContext, sha1)
                    }
                    when (result) {
                        is LoadedBookResult.Success -> {
                            bookTitle = result.title
                            authorName = result.author
                            openedBookTitle = result.title
                            bookText = result.text
                            bookNotesMap = result.notes
                            hasLoadError = false
                            hasBookLoadError = false
                            openedBookText = result.text
                            checkCloudProgressOnOpen(sha1)
                        }
                        is LoadedBookResult.Failure -> {
                            bookTitle = result.title
                            authorName = result.author
                            openedBookTitle = result.title
                            hasLoadError = true
                            hasBookLoadError = true
                            bookText = result.errorMessage
                            openedBookText = ""
                        }
                        is LoadedBookResult.NotFound -> {
                            CustomToast.show(this@BookReaderActivity, result.toastMessage)
                            startActivity(Intent(this@BookReaderActivity, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            })
                            finish()
                        }
                    }
                    isLoading = false
                } else {
                    hasLoadError = true
                    hasBookLoadError = true
                    bookTitle = "Ошибка"
                    bookText = "Не указан идентификатор книги"
                    openedBookText = ""
                    isLoading = false
                }
            }

            ReaderComposeScreen(
                sha1 = sha1,
                bookTitle = bookTitle,
                authorAndChapter = if (authorName.isNotEmpty()) authorName else "Чтение",
                mainText = bookText,
                notesMap = bookNotesMap,
                isLoading = isLoading,
                hasLoadError = hasLoadError,
                initialOffsetExtra = initialNavigateOffset,
                onBackClick = { finish() }
            )
        }
    }

    fun navigateToParagraph(paragraphIndex: Int) {
        CustomToast.show(this, "Переход к абзацу ${paragraphIndex + 1}", Toast.LENGTH_SHORT)
    }

    fun loadPage(pageIndex: Int) {
        CustomToast.show(this, "Переход к странице ${pageIndex + 1}", Toast.LENGTH_SHORT)
    }

    val navigationEvents = MutableSharedFlow<Int>(extraBufferCapacity = 1)

    fun navigateToOffset(offset: Int) {
        navigationEvents.tryEmit(offset)
    }

    private fun checkCloudProgressOnOpen(sha1: String) {
        if (cloudCheckDone || sha1.isBlank()) return
        cloudCheckDone = true
        ReaderCloudProgressHelper.checkCloudProgressOnOpen(
            activity = this,
            sha1 = sha1,
            getOpenedBookText = { openedBookText },
            onPositionApplied = { targetOffset ->
                currentCharOffset = targetOffset
                navigateToOffset(targetOffset)
            }
        )
    }

    fun fetchAndShowFreeDictionary(word: String) {
        if (word.isBlank()) return
        lifecycleScope.launch {
            val result = DictionaryDownloader.lookupOffline(this@BookReaderActivity, word)
            val message = DictionaryDownloader.formatLookupSummary(result)
            val translation = result.translation?.takeIf { it.isNotBlank() }
            GlassDialogHelper.showDialog(
                context = this@BookReaderActivity,
                title = "Словарь: ${word.trim()}",
                message = message,
                iconRes = R.drawable.ic_word_translate,
                positiveText = "Понятно",
                neutralText = if (translation != null) "Сохранить в заметки" else null,
                onNeutral = if (translation != null) {
                    {
                        saveNoteForBook(word.trim(), translation)
                    }
                } else null
            )
        }
    }

    fun onReaderAutoThemeSettingChanged() {
        SettingsManager.setAutoThemeEnabled(this, true)
    }

    fun onAutoBrightnessSettingChanged(enabled: Boolean) {
        SettingsManager.setAutoBrightnessEnabled(this, enabled)
        if (enabled) {
            SettingsManager.setBrightness(this, -1f)
            window.attributes = window.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }

    fun getOpenedBookTitle(): String = openedBookTitle

    fun performSmartSearch(query: String) {
        if (query.isBlank() || openedBookText.isBlank()) return
        val matches = openedBookText.windowed(query.length, 1).count { it.equals(query, ignoreCase = true) }
        GlassDialogHelper.showDialog(
            context = this,
            title = "Поиск: «$query»",
            message = if (matches > 0) "Найдено совпадений: $matches" else "Совпадений не найдено",
            iconRes = R.drawable.ic_action_search,
            positiveText = "ОК"
        )
    }

    fun saveNoteForBook(
        word: String,
        note: String,
        color: Int = NoteColorHelper.DEFAULT_COLOR
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bookId = openedBookSha1.ifEmpty { "default_book" }
                val safeOffset = currentCharOffset.coerceAtLeast(0)
                val anchorSnippet = ReadingPositionAnchorHelper.extractSnippet(
                    openedBookText,
                    safeOffset
                )
                NoteManager(this@BookReaderActivity).addNote(
                    bookId = bookId,
                    bookTitle = openedBookTitle.ifEmpty { "Книга" },
                    selectedText = word,
                    noteText = note,
                    charOffset = safeOffset,
                    color = color,
                    anchorSnippet = anchorSnippet
                )
                withContext(Dispatchers.Main) {
                    CustomToast.show(this@BookReaderActivity, "Заметка сохранена", Toast.LENGTH_SHORT)
                }
                val backends = SyncBackendFactory.getConfiguredBackends(applicationContext)
                for (backend in backends) {
                    if (backend.hasNetworkConnection(applicationContext)) {
                        runCatching {
                            CloudProgressSyncHelper.syncNotesWithBackend(
                                applicationContext,
                                backend,
                                targetBookSha1 = bookId
                            )
                        }
                    }
                }
                ProgressSyncWorker.schedulePendingSync(applicationContext)
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    CustomToast.show(this@BookReaderActivity, "Ошибка сохранения заметки", Toast.LENGTH_SHORT)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        readingSessionStartMs = SystemClock.elapsedRealtime()
        if (openedBookSha1.isNotEmpty()) {
            RecommendationSignalStore.recordBookOpened(applicationContext, openedBookSha1)
        }
    }

    override fun onPause() {
        super.onPause()
        if (readingSessionStartMs > 0L) {
            val elapsedMs = SystemClock.elapsedRealtime() - readingSessionStartMs
            readingSessionStartMs = 0L
            ReadingStatsManager.recordReadingSession(applicationContext, elapsedMs)
            if (openedBookSha1.isNotEmpty()) {
                RecommendationSignalStore.recordBookReadingTime(
                    applicationContext,
                    openedBookSha1,
                    elapsedMs
                )
            }
        }
        ReaderCloudProgressHelper.flushProgressOnPause(
            activity = this,
            sha1 = openedBookSha1,
            hasBookLoadError = hasBookLoadError,
            hasCurrentCharOffsetUpdate = hasCurrentCharOffsetUpdate,
            currentCharOffset = currentCharOffset,
            currentPageIndex = currentPageIndex,
            suppressLastBookRecord = suppressLastBookRecord
        )
    }

    override fun onStop() {
        super.onStop()
        ProgressSyncWorker.schedulePendingSync(
            context = applicationContext,
            delaySeconds = 2L
        )
    }
}