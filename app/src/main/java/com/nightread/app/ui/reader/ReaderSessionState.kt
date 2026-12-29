package com.nightread.app.ui.reader

import android.app.Activity
import android.content.Context
import android.view.View
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookmarkDatabase
import com.nightread.app.data.BookmarkEntity
import com.nightread.app.data.BookmarkRepository
import com.nightread.app.data.DatabaseProvider
import com.nightread.app.data.NoteEntity
import com.nightread.app.data.NoteManager
import com.nightread.app.data.PositionHistoryManager
import com.nightread.app.data.ReaderTtsManager
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.RoomReadingProgressRepository
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.ThemeHelper
import com.nightread.app.ui.BrightnessHelper
import com.nightread.app.ui.ThemeType
import com.nightread.app.ui.customlayout.ReaderChapter
import com.nightread.app.ui.customlayout.ReaderSearchResult
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import kotlin.math.abs

@Stable
internal class ReaderSessionState(
    val context: Context,
    val view: View,
    val coroutineScope: CoroutineScope,
    val sha1: String,
    bookTitle: String,
    mainText: String,
    notesMap: Map<String, String>,
    val bookmarkRepo: BookmarkRepository,
    val noteManager: NoteManager,
    val database: AppDatabase,
    val progressRepository: RoomReadingProgressRepository
) {
    var bookTitle: String = bookTitle
    var mainText: String = mainText
    var notesMap: Map<String, String> = notesMap
    val fragmentActivity: FragmentActivity? = context as? FragmentActivity
    val activity: Activity? = context as? Activity

    var ttsSettingsVersion by mutableIntStateOf(0)
    var autoScrollSettingsVersion by mutableIntStateOf(0)

    var fontSize by mutableFloatStateOf(SettingsManager.getFontSize(context))
    var lineSpacing by mutableFloatStateOf(SettingsManager.getLineSpacing(context))
    var letterSpacingEm by mutableFloatStateOf(SettingsManager.getLetterSpacing(context))
    var wordSpacingEm by mutableFloatStateOf(SettingsManager.getWordSpacing(context))
    var fontFamilyStr by mutableStateOf(SettingsManager.getFontFamily(context))
    var fontWeightInt by mutableIntStateOf(SettingsManager.getFontWeightAsInt(context))
    var readingThemeStr by mutableStateOf(SettingsManager.getReadingTheme(context))
    var isAutoThemeEnabled by mutableStateOf(SettingsManager.isReaderAutoThemeEnabled(context))
    var isAmberEnabled by mutableStateOf(SettingsManager.isAmberFilterEnabled(context))
    var currentWarmth by mutableIntStateOf(SettingsManager.getAmberFilterIntensity(context))
    var isExtraDimEnabled by mutableStateOf(SettingsManager.isExtraDimEnabled(context))
    var extraDimIntensity by mutableIntStateOf(SettingsManager.getExtraDimIntensity(context))
    var isSilentModeEnabled by mutableStateOf(SettingsManager.isSilentModeEnabled(context))
    var isStatusBarEnabled by mutableStateOf(SettingsManager.isStatusBarEnabled(context))
    var isStatusBarShowTimeLeft by mutableStateOf(SettingsManager.isStatusBarShowTimeLeftEnabled(context))
    var isFootnotePopupEnabled by mutableStateOf(SettingsManager.isFootnotePopupEnabled(context))
    var isImageZoomEnabled by mutableStateOf(SettingsManager.isImageZoomEnabled(context))
    var tapZoneScheme by mutableStateOf(SettingsManager.getTapZoneScheme(context))
    var readingCharsPerMinute by mutableIntStateOf(SettingsManager.getReadingCharsPerMinute(context))
    var isHyphenationEnabled by mutableStateOf(SettingsManager.isHyphenationEnabled(context))
    var textAlignment by mutableStateOf(SettingsManager.getTextAlignment(context))
    var sideMarginsDp by mutableIntStateOf(SettingsManager.getSideMarginsDp(context))
    var paragraphIndentDp by mutableIntStateOf(SettingsManager.getParagraphIndent(context))
    var isSleepTimerEnabled by mutableStateOf(SettingsManager.isSleepTimerEnabled(context))
    var sleepTimerDuration by mutableIntStateOf(SettingsManager.getSleepTimerDuration(context))
    var isShakeToExtendEnabled by mutableStateOf(SettingsManager.isShakeToExtendEnabled(context))
    var pageAnimation by mutableStateOf(SettingsManager.getPageAnimation(context))
    var isDistractionFreeSaved by mutableStateOf(SettingsManager.isDistractionFreeEnabled(context))

    var isTtsHighlightEnabled by mutableStateOf(SettingsManager.isTtsHighlightEnabled(context))
    var ttsHighlightColor by mutableStateOf(SettingsManager.getTtsHighlightColor(context))
    var isTtsFadeOutEnabled by mutableStateOf(SettingsManager.isTtsSleepFadeOutEnabled(context))

    var isAutoScrollEnabled by mutableStateOf(SettingsManager.isAutoScrollEnabled(context))
    var autoScrollSecondsPerPage by mutableIntStateOf(SettingsManager.getAutoScrollSecondsPerPage(context))

    var currentBrightness by mutableFloatStateOf(
        SettingsManager.getBrightness(context).let { b ->
            if (b < 0) (context as? Activity)?.let { BrightnessHelper.getBrightness(it) } ?: 0.5f else b
        }
    )
    var isAutoBrightnessEnabled by mutableStateOf(SettingsManager.isAutoBrightnessEnabled(context))
    var hasProgressToPersist by mutableStateOf(false)

    var isAutoScrollPaused by mutableStateOf(false)
    var autoScrollProgress by mutableFloatStateOf(0f)
    var sleepTimerRemaining by mutableLongStateOf(0L)
    var sleepTimerResetNonce by mutableIntStateOf(0)

    var isDistractionFreeMode by mutableStateOf(isDistractionFreeSaved)
    var isHideBars by mutableStateOf(isDistractionFreeSaved)
    var lastInteractionTime by mutableLongStateOf(System.currentTimeMillis())

    var activeFootnotePopup by mutableStateOf<ReaderFootnotePopupState?>(null)
    var zoomedImageState by mutableStateOf<ReaderImageZoomState?>(null)

    var searchQuery by mutableStateOf("")
    var searchResults by mutableStateOf<List<ReaderSearchResult>>(emptyList())
    var currentSearchIndex by mutableIntStateOf(-1)
    var isSearchMode by mutableStateOf(false)
    var isSearching by mutableStateOf(false)
    var showSearchResultsList by mutableStateOf(true)
    var searchOriginPoint by mutableStateOf<ReaderJumpBackPoint?>(null)

    var pendingTargetOffset by mutableStateOf<Int?>(null)
    var savedTextOffset by mutableIntStateOf(0)
    var showTocSheet by mutableStateOf(false)
    var jumpBackPoint by mutableStateOf<ReaderJumpBackPoint?>(null)
    var showJumpToPageDialog by mutableStateOf(false)

    var gestureIndicatorText by mutableStateOf<String?>(null)
    var gestureIndicatorIcon by mutableStateOf<ImageVector?>(null)
    var showGestureIndicatorTime by mutableLongStateOf(0L)

    var chapters by mutableStateOf<List<ReaderChapter>>(emptyList())
    var isRestoringProgress by mutableStateOf(true)
    var isProgressLoaded by mutableStateOf(sha1.isEmpty())
    var currentWebViewPage by mutableIntStateOf(0)
    var totalWebViewPages by mutableIntStateOf(1)
    var nextSeriesBook by mutableStateOf<BookEntity?>(null)
    var nextSeriesPositionText by mutableStateOf("")
    var isNextSeriesCardDismissed by mutableStateOf(false)

    var webViewRef by mutableStateOf<WebView?>(null)

    lateinit var ttsManager: ReaderTtsManager

    val currentChapter: ReaderChapter?
        get() = chapters.lastOrNull { it.startOffset <= savedTextOffset }

    val themeType: ThemeType
        get() = if (isAutoThemeEnabled) {
            if (ThemeHelper.isNightTime()) ThemeType.NIGHT else ThemeType.DAY
        } else {
            when (readingThemeStr.lowercase()) {
                "day", "light" -> ThemeType.DAY
                "night", "dark", "amoled" -> ThemeType.NIGHT
                "sepia" -> ThemeType.SEPIA
                "sepia_contrast", "sepia-contrast" -> ThemeType.SEPIA_CONTRAST
                "contrast" -> ThemeType.HIGH_CONTRAST
                else -> ThemeType.SEPIA
            }
        }

    val themeColors: Pair<Color, Color>
        get() = when (themeType) {
            ThemeType.DAY -> Color(0xFFFBF9F1) to Color(0xFF1C1C1C)
            ThemeType.NIGHT -> when {
                isAutoThemeEnabled -> Color(0xFF181A20) to Color(0xFFE5E5E5)
                readingThemeStr.equals("amoled", ignoreCase = true) -> Color.Black to Color(0xFFE0E0E0)
                else -> Color(0xFF181A20) to Color(0xFFE5E5E5)
            }
            ThemeType.SEPIA -> Color(0xFFF4ECD8) to Color(0xFF3A3026)
            ThemeType.SEPIA_CONTRAST -> Color(0xFFE5D5B5) to Color(0xFF140E08)
            ThemeType.HIGH_CONTRAST -> Color(0xFFFFFFFF) to Color.Black
        }

    val mappedFontFamily: FontFamily
        get() = when (fontFamilyStr) {
            "Default" -> FontFamily.Default
            "Merriweather", "Serif", "Georgia", "Times New Roman", "Lora", "EB Garamond", "Literata", "PT Serif", "Spectral" -> FontFamily.Serif
            "Roboto", "Roboto Condensed", "SansSerif", "OpenDyslexic" -> FontFamily.SansSerif
            "Monospace", "JetBrains Mono" -> FontFamily.Monospace
            else -> FontFamily.Default
        }

    val mappedFontWeight: FontWeight
        get() = FontWeight(fontWeightInt.coerceIn(100, 900))

    val isFullScreenCleanMode: Boolean
        get() = isHideBars || isDistractionFreeMode

    fun canTurnPageWithVolumeKey(): Boolean {
        if (!isProgressLoaded ||
            isSearchMode ||
            showTocSheet ||
            showJumpToPageDialog ||
            zoomedImageState != null ||
            activeFootnotePopup != null
        ) {
            return false
        }
        if (::ttsManager.isInitialized && ttsManager.state.value.isPlaying) {
            return false
        }
        val hasOpenSheetOrDialog = fragmentActivity?.supportFragmentManager?.fragments?.any { frag ->
            frag is DialogFragment && frag.dialog?.isShowing == true
        } == true
        return !hasOpenSheetOrDialog
    }

    fun reloadGeneralSettings() {
        fontSize = SettingsManager.getFontSize(context)
        lineSpacing = SettingsManager.getLineSpacing(context)
        letterSpacingEm = SettingsManager.getLetterSpacing(context)
        wordSpacingEm = SettingsManager.getWordSpacing(context)
        fontFamilyStr = SettingsManager.getFontFamily(context)
        fontWeightInt = SettingsManager.getFontWeightAsInt(context)
        readingThemeStr = SettingsManager.getReadingTheme(context)
        isAutoThemeEnabled = SettingsManager.isReaderAutoThemeEnabled(context)
        isAmberEnabled = SettingsManager.isAmberFilterEnabled(context)
        currentWarmth = SettingsManager.getAmberFilterIntensity(context)
        isExtraDimEnabled = SettingsManager.isExtraDimEnabled(context)
        extraDimIntensity = SettingsManager.getExtraDimIntensity(context)
        isSilentModeEnabled = SettingsManager.isSilentModeEnabled(context)
        isStatusBarEnabled = SettingsManager.isStatusBarEnabled(context)
        isStatusBarShowTimeLeft = SettingsManager.isStatusBarShowTimeLeftEnabled(context)
        isFootnotePopupEnabled = SettingsManager.isFootnotePopupEnabled(context)
        isImageZoomEnabled = SettingsManager.isImageZoomEnabled(context)
        tapZoneScheme = SettingsManager.getTapZoneScheme(context)
        readingCharsPerMinute = SettingsManager.getReadingCharsPerMinute(context)
        isHyphenationEnabled = SettingsManager.isHyphenationEnabled(context)
        textAlignment = SettingsManager.getTextAlignment(context)
        sideMarginsDp = SettingsManager.getSideMarginsDp(context)
        paragraphIndentDp = SettingsManager.getParagraphIndent(context)
        isSleepTimerEnabled = SettingsManager.isSleepTimerEnabled(context)
        sleepTimerDuration = SettingsManager.getSleepTimerDuration(context)
        isShakeToExtendEnabled = SettingsManager.isShakeToExtendEnabled(context)
        pageAnimation = SettingsManager.getPageAnimation(context)
        isDistractionFreeSaved = SettingsManager.isDistractionFreeEnabled(context)
        isAutoBrightnessEnabled = SettingsManager.isAutoBrightnessEnabled(context)
    }

    fun reloadTtsSettings() {
        isTtsHighlightEnabled = SettingsManager.isTtsHighlightEnabled(context)
        ttsHighlightColor = SettingsManager.getTtsHighlightColor(context)
        isTtsFadeOutEnabled = SettingsManager.isTtsSleepFadeOutEnabled(context)
    }

    fun reloadAutoScrollSettings() {
        isAutoScrollEnabled = SettingsManager.isAutoScrollEnabled(context)
        autoScrollSecondsPerPage = SettingsManager.getAutoScrollSecondsPerPage(context)
    }

    fun showGestureIndicator(text: String, icon: ImageVector) {
        gestureIndicatorText = text
        gestureIndicatorIcon = icon
        showGestureIndicatorTime = System.currentTimeMillis()
    }

    fun makeJumpBackLabel(offset: Int, page: Int): String {
        return if (totalWebViewPages > 1) {
            "стр. ${page + 1}"
        } else {
            val pct = ((offset.toFloat() / mainText.length.coerceAtLeast(1).toFloat()) * 100f).toInt().coerceIn(0, 100)
            "$pct%"
        }
    }

    fun recordJumpOriginIfSignificant(targetOffset: Int, targetPageHint: Int = -1) {
        val diffOffset = abs(targetOffset - savedTextOffset)
        val diffPage = if (targetPageHint >= 0) abs(targetPageHint - currentWebViewPage) else 0
        if (diffOffset > 50 || diffPage > 0) {
            hasProgressToPersist = true
            jumpBackPoint = ReaderJumpBackPoint(
                offset = savedTextOffset,
                page = currentWebViewPage,
                label = makeJumpBackLabel(savedTextOffset, currentWebViewPage)
            )
            if (sha1.isNotEmpty() && savedTextOffset > 0) {
                val anchor = ReadingPositionAnchorHelper.extractSnippet(mainText, savedTextOffset)
                PositionHistoryManager.recordPoint(
                    context = context,
                    sha1 = sha1,
                    charOffset = savedTextOffset,
                    page = currentWebViewPage,
                    totalChars = mainText.length.coerceAtLeast(1),
                    anchorSnippet = anchor,
                    reason = "jump"
                )
            }
        }
    }

    fun jumpToOffset(targetOffset: Int, scrollToZeroPage: Boolean = false) {
        recordJumpOriginIfSignificant(targetOffset)
        if (targetOffset > 0 || savedTextOffset > 0 || currentWebViewPage > 0) {
            hasProgressToPersist = true
        }
        if (scrollToZeroPage && totalWebViewPages > 1) {
            webViewRef?.evaluateJavascript("window.scrollToPage && window.scrollToPage(0);", null)
        } else {
            pendingTargetOffset = targetOffset
        }
    }

    fun jumpBackToPoint(backPoint: ReaderJumpBackPoint) {
        val targetOff = backPoint.offset
        jumpBackPoint = null
        hasProgressToPersist = true
        if (targetOff <= 0 && totalWebViewPages > 1) {
            webViewRef?.evaluateJavascript("window.scrollToPage && window.scrollToPage(0);", null)
        } else {
            pendingTargetOffset = targetOff
        }
    }

    fun jumpToPage(targetPage: Int, approxOffset: Int) {
        recordJumpOriginIfSignificant(approxOffset, targetPageHint = targetPage)
        if (targetPage > 0 || approxOffset > 0 || savedTextOffset > 0 || currentWebViewPage > 0) {
            hasProgressToPersist = true
        }
        webViewRef?.evaluateJavascript("window.scrollToPage && window.scrollToPage($targetPage);", null)
    }

    fun openSearch() {
        searchOriginPoint = ReaderJumpBackPoint(
            offset = savedTextOffset,
            page = currentWebViewPage,
            label = makeJumpBackLabel(savedTextOffset, currentWebViewPage)
        )
        isSearchMode = true
    }

    fun clearSearch() {
        searchQuery = ""
        searchResults = emptyList()
        currentSearchIndex = -1
        webViewRef?.evaluateJavascript("window.clearSearchHighlight && window.clearSearchHighlight();", null)
    }

    fun closeSearch() {
        val origin = searchOriginPoint
        if (origin != null && (abs(origin.offset - savedTextOffset) > 50 || abs(origin.page - currentWebViewPage) > 0)) {
            jumpBackPoint = origin
        }
        searchOriginPoint = null
        isSearchMode = false
        searchQuery = ""
        searchResults = emptyList()
        currentSearchIndex = -1
        webViewRef?.evaluateJavascript("window.clearSearchHighlight && window.clearSearchHighlight();", null)
        isHideBars = false
    }

    fun jumpToSearchMatchAt(index: Int, results: List<ReaderSearchResult> = searchResults) {
        val item = results.getOrNull(index) ?: return
        if (searchOriginPoint == null) {
            searchOriginPoint = ReaderJumpBackPoint(
                offset = savedTextOffset,
                page = currentWebViewPage,
                label = makeJumpBackLabel(savedTextOffset, currentWebViewPage)
            )
        }
        currentSearchIndex = index
        val wv = webViewRef
        val snippet = listOf(item.contextBefore, item.matchedText, item.contextAfter)
            .joinToString("")
            .trim()
        if (wv != null) {
            val qJson = JSONObject.quote(item.matchedText)
            val sJson = JSONObject.quote(snippet)
            wv.evaluateJavascript(
                "window.highlightSearchMatch ? window.highlightSearchMatch($qJson, ${item.sourceStartOffset}, $sJson) : false;"
            ) { raw ->
                if (raw != "true") {
                    pendingTargetOffset = item.sourceStartOffset
                }
            }
        } else {
            pendingTargetOffset = item.sourceStartOffset
        }
    }

    fun triggerVibration(isWakeUp: Boolean) =
        ReaderSessionInteractionHelper.triggerVibration(context, isWakeUp)

    fun toggleBookmarkAtCurrentOffset(bookmarks: List<BookmarkEntity>, showIndicator: Boolean) =
        ReaderSessionInteractionHelper.toggleBookmarkAtCurrentOffset(this, bookmarks, showIndicator)

    fun toggleDistractionFreeMode() {
        val newMode = !(isHideBars || isDistractionFreeMode)
        isDistractionFreeMode = newMode
        isHideBars = newMode
        SettingsManager.setDistractionFreeEnabled(context, newMode)
    }

    fun toggleBarsFromWebView() {
        val nextHidden = !(isHideBars || isDistractionFreeMode)
        isHideBars = nextHidden
        isDistractionFreeMode = nextHidden
        SettingsManager.setDistractionFreeEnabled(context, nextHidden)
        lastInteractionTime = System.currentTimeMillis()
    }

    fun cycleQuickThemeFromTopBar() =
        ReaderSessionInteractionHelper.cycleQuickThemeFromTopBar(this)

    fun toggleDayNightFromCornerTap() =
        ReaderSessionInteractionHelper.toggleDayNightFromCornerTap(this)

    fun handleNoteClicked(noteId: String) =
        ReaderSessionInteractionHelper.handleNoteClicked(this, noteId)

    fun handleFootnoteClicked(href: String, label: String) =
        ReaderSessionInteractionHelper.handleFootnoteClicked(this, href, label)

    fun handleWordSelected(selectedText: String) =
        ReaderSessionInteractionHelper.handleWordSelected(fragmentActivity, selectedText)

    fun handleVerticalScroll(screenWidthPx: Int, startX: Float, dragAmount: Float) =
        ReaderSessionInteractionHelper.handleVerticalScroll(this, screenWidthPx, startX, dragAmount)

    fun openBookmarksSheet() =
        ReaderSessionInteractionHelper.openBookmarksSheet(fragmentActivity, sha1)

    fun openSettingsSheet() =
        ReaderSessionInteractionHelper.openSettingsSheet(fragmentActivity)

    fun openNextSeriesBook(nb: BookEntity) =
        ReaderSessionInteractionHelper.openNextSeriesBook(context, activity, nb)
}

@Composable
internal fun rememberReaderSessionState(
    sha1: String,
    bookTitle: String,
    authorAndChapter: String,
    mainText: String,
    notesMap: Map<String, String>,
    hasLoadError: Boolean,
    initialOffsetExtra: Int
): Triple<ReaderSessionState, List<BookmarkEntity>, Pair<List<NoteEntity>, String>> {
    val context = LocalContext.current
    val view = LocalView.current
    val coroutineScope = rememberCoroutineScope()

    val bookmarkDb = remember(context) { BookmarkDatabase.getDatabase(context) }
    val bookmarkRepo = remember(bookmarkDb) { BookmarkRepository(bookmarkDb.bookmarkDao()) }
    val noteManager = remember(context) { NoteManager(context) }
    val database = remember { DatabaseProvider.getInstance(context) }
    val progressRepository = remember { RoomReadingProgressRepository(database.bookDao()) }

    val state = remember(sha1) {
        ReaderSessionState(
            context = context,
            view = view,
            coroutineScope = coroutineScope,
            sha1 = sha1,
            bookTitle = bookTitle,
            mainText = mainText,
            notesMap = notesMap,
            bookmarkRepo = bookmarkRepo,
            noteManager = noteManager,
            database = database,
            progressRepository = progressRepository
        )
    }
    state.bookTitle = bookTitle
    state.mainText = mainText
    state.notesMap = notesMap

    val bookmarks by bookmarkRepo.getBookmarksForBook(sha1).collectAsState(initial = emptyList())
    val bookNotes by noteManager.getNotesForBook(sha1.ifEmpty { "default_book" }).collectAsState(initial = emptyList())
    val noteHighlightsJson = remember(bookNotes) { buildNoteHighlightsJson(bookNotes) }

    val ttsManager = rememberReaderTtsManager(state)
    val ttsState by ttsManager.state.collectAsState()

    ReaderSettingsAndUiEffects(
        state = state,
        view = view,
        sha1 = sha1,
        bookTitle = bookTitle,
        authorAndChapter = authorAndChapter,
        mainText = mainText,
        hasLoadError = hasLoadError,
        ttsManager = ttsManager,
        ttsState = ttsState
    )

    ReaderAutoScrollAndSleepEffects(
        state = state,
        ttsManager = ttsManager,
        ttsState = ttsState
    )

    ReaderProgressAndPaceEffects(
        state = state,
        sha1 = sha1,
        mainText = mainText,
        hasLoadError = hasLoadError,
        initialOffsetExtra = initialOffsetExtra,
        isTtsPlaying = ttsState.isPlaying
    )

    return Triple(state, bookmarks, bookNotes to noteHighlightsJson)
}
