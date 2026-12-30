package com.nightread.app.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.transition.TransitionManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.tabs.TabLayout
import com.nightread.app.R
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.BookEntity
import com.nightread.app.data.BookFileResolver
import com.nightread.app.data.BookReadingStatus
import com.nightread.app.data.LibraryFlagsSyncStore
import com.nightread.app.data.NoteEntity
import com.nightread.app.data.NoteExportHelper
import com.nightread.app.data.NoteManager
import com.nightread.app.data.ThemeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookDetailActivity : BaseActivity() {

    private lateinit var tvTitle: TextView
    private lateinit var tvAuthor: TextView
    private lateinit var tvSeries: TextView
    private lateinit var tvSeriesBanner: TextView
    private lateinit var tvAnnotation: TextView
    private lateinit var tvLanguage: TextView
    private lateinit var tvProgress: TextView
    private lateinit var tvFormatSize: TextView
    private lateinit var tvSha1: TextView
    private lateinit var tvReadMore: TextView

    private lateinit var ivCover: ImageView
    private lateinit var tvCoverLetter: TextView

    private lateinit var btnReadToolbar: TextView
    private lateinit var ivFavorite: ImageView
    private lateinit var ivWantToRead: ImageView
    private lateinit var ivShare: ImageView
    private lateinit var ivEditBook: ImageView
    private lateinit var ivDelete: ImageView

    private lateinit var tvStatusUnread: TextView
    private lateinit var tvStatusReading: TextView
    private lateinit var tvStatusFinished: TextView
    private lateinit var tvQuickFavShelf: TextView
    private lateinit var tvQuickWantShelf: TextView
    private lateinit var tvAddShelfBtn: TextView
    private lateinit var llCustomShelvesContainer: LinearLayout
    private lateinit var tvEmptyShelvesHint: TextView

    private lateinit var llFilesContainer: LinearLayout
    private lateinit var llAuthorContainer: LinearLayout
    private lateinit var llSeriesContainer: LinearLayout

    private lateinit var tabLayoutDetail: TabLayout
    private lateinit var layoutInfoContainer: LinearLayout
    private lateinit var layoutNotesContainer: LinearLayout
    private lateinit var rvNotes: RecyclerView
    private lateinit var tvNoNotes: TextView
    private var btnExportBookNotes: View? = null
    private lateinit var noteAdapter: BookNoteAdapter
    private var currentBookNotes: List<NoteEntity> = emptyList()

    private var bookSha1: String? = null
    private var currentBook: BookEntity? = null
    private var isAnnotationExpanded = false
    private var hasAnimatedCover = false

    private var onCoverPickedCallback: ((Uri?) -> Unit)? = null
    private val pickCoverLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        onCoverPickedCallback?.invoke(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_book_detail)
        ThemeHelper.applyTheme(this)

        findViewById<StarryNightView>(R.id.starryOverlay)?.transparentBackground = true

        WindowCompat.setDecorFitsSystemWindows(window, false)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        val appBarLayout = findViewById<AppBarLayout>(R.id.appBarLayout)
        appBarLayout?.isLiftOnScroll = false
        appBarLayout?.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        appBarLayout?.setBackgroundColor(Color.TRANSPARENT)
        appBarLayout?.elevation = 0f

        toolbar.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        toolbar.setBackgroundColor(Color.TRANSPARENT)

        val nestedScrollView = findViewById<View>(R.id.nestedScrollView)

        val rootView = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            rootView.setPadding(0, 0, 0, insets.bottom)
            appBarLayout?.setPadding(0, insets.top, 0, 0)

            nestedScrollView?.setPadding(0, insets.top + dpToPx(14), 0, 0)
            windowInsets
        }

        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        toolbar.setNavigationOnClickListener { supportFinishAfterTransition() }

        tvTitle = findViewById(R.id.tvTitle)
        tvAuthor = findViewById(R.id.tvAuthor)
        tvSeries = findViewById(R.id.tvSeries)
        tvSeriesBanner = findViewById(R.id.tvSeriesBanner)
        tvAnnotation = findViewById(R.id.tvAnnotation)
        tvReadMore = findViewById(R.id.tvReadMore)

        tvLanguage = findViewById(R.id.tvLanguage)
        tvProgress = findViewById(R.id.tvProgress)
        tvFormatSize = findViewById(R.id.tvFormatSize)
        tvSha1 = findViewById(R.id.tvSha1)

        ivCover = findViewById(R.id.ivCover)
        tvCoverLetter = findViewById(R.id.tvCoverLetter)

        btnReadToolbar = findViewById(R.id.btnReadToolbar)
        ivFavorite = findViewById(R.id.ivFavorite)
        ivWantToRead = findViewById(R.id.ivWantToRead)
        ivShare = findViewById(R.id.ivShare)
        ivEditBook = findViewById(R.id.ivEditBook)
        ivDelete = findViewById(R.id.ivDelete)

        tvStatusUnread = findViewById(R.id.tvStatusUnread)
        tvStatusReading = findViewById(R.id.tvStatusReading)
        tvStatusFinished = findViewById(R.id.tvStatusFinished)
        tvQuickFavShelf = findViewById(R.id.tvQuickFavShelf)
        tvQuickWantShelf = findViewById(R.id.tvQuickWantShelf)
        tvAddShelfBtn = findViewById(R.id.tvAddShelfBtn)
        llCustomShelvesContainer = findViewById(R.id.llCustomShelvesContainer)
        tvEmptyShelvesHint = findViewById(R.id.tvEmptyShelvesHint)

        llFilesContainer = findViewById(R.id.llFilesContainer)
        llAuthorContainer = findViewById(R.id.llAuthorContainer)
        llSeriesContainer = findViewById(R.id.llSeriesContainer)

        tabLayoutDetail = findViewById(R.id.tabLayoutDetail)
        layoutInfoContainer = findViewById(R.id.layoutInfoContainer)
        layoutNotesContainer = findViewById(R.id.layoutNotesContainer)
        rvNotes = findViewById(R.id.rvNotes)
        tvNoNotes = findViewById(R.id.tvNoNotes)

        btnReadToolbar.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#E5C07B"))
        btnReadToolbar.setTextColor(Color.parseColor("#12141A"))

        val sha1 = intent.getStringExtra("BOOK_SHA1")
        bookSha1 = sha1
        Log.d("BookDetailActivity", "onCreate: Opened BookDetailActivity with BOOK_SHA1 = $sha1")

        if (sha1.isNullOrEmpty()) {
            Log.e("BookDetailActivity", "onCreate: BOOK_SHA1 is null or empty! Finishing activity.")
            finish()
            return
        }

        ViewCompat.setTransitionName(ivCover, "cover_$sha1")
        supportPostponeEnterTransition()

        tvReadMore.setOnClickListener {
            toggleAnnotation()
        }

        setupNotesTab(sha1)
        setupClickListeners()
    }

    private fun setupNotesTab(sha1: String) {
        tabLayoutDetail.visibility = View.VISIBLE
        rvNotes.layoutManager = LinearLayoutManager(this)
        noteAdapter = BookNoteAdapter(
            themeKey = "dark",
            onNoteClicked = { note ->
                val intent = Intent(this, BookReaderActivity::class.java).apply {
                    putExtra("BOOK_SHA1", sha1)
                    putExtra("NAVIGATE_TO_OFFSET", note.charOffset)
                }
                startActivity(intent)
                overridePendingTransition(R.anim.fade_in_custom, R.anim.fade_out_custom)
            },
            onNoteEditClicked = { note ->
                NoteActionDialogs.showEditNoteDialog(this, lifecycleScope, note)
            },
            onNoteDeleteClicked = { note ->
                NoteActionDialogs.confirmAndDeleteNote(this, lifecycleScope, note)
            },
            onNoteShareClicked = { note ->
                NoteActionDialogs.shareNote(this, note)
            }
        )
        rvNotes.adapter = noteAdapter

        tabLayoutDetail.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                val showNotes = tab?.position == 1
                layoutInfoContainer.visibility = if (showNotes) View.GONE else View.VISIBLE
                layoutNotesContainer.visibility = if (showNotes) View.VISIBLE else View.GONE
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        btnExportBookNotes = findViewById(R.id.btnExportBookNotes)
        btnExportBookNotes?.setOnClickListener {
            val title = currentBook?.title?.takeIf { it.isNotBlank() } ?: "Книга"
            NoteExportHelper.showExportDialog(
                context = this,
                scope = lifecycleScope,
                title = title,
                fileNameBase = title,
                notes = currentBookNotes,
                includeBookTitlePerNote = false
            )
        }

        lifecycleScope.launch {
            NoteManager(this@BookDetailActivity).getNotesForBook(sha1).collectLatest { notes ->
                currentBookNotes = notes
                noteAdapter.submitList(notes)
                val notesTab = tabLayoutDetail.getTabAt(1)
                notesTab?.text = if (notes.isNotEmpty()) {
                    "${getString(R.string.tab_notes)} (${notes.size})"
                } else {
                    getString(R.string.tab_notes)
                }
                if (notes.isEmpty()) {
                    rvNotes.visibility = View.GONE
                    btnExportBookNotes?.visibility = View.GONE
                    tvNoNotes.visibility = View.VISIBLE
                } else {
                    rvNotes.visibility = View.VISIBLE
                    btnExportBookNotes?.visibility = View.VISIBLE
                    tvNoNotes.visibility = View.GONE
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadBookData()
    }

    private fun setupClickListeners() {
        btnReadToolbar.setOnClickListener {
            val intent = Intent(this, BookReaderActivity::class.java).apply {
                putExtra("BOOK_SHA1", bookSha1)
            }
            startActivity(intent)
            overridePendingTransition(R.anim.fade_in_custom, R.anim.fade_out_custom)
        }

        ivFavorite.setOnClickListener { toggleFavorite() }
        ivWantToRead.setOnClickListener { toggleWantToRead() }
        ivShare.setOnClickListener { shareBookFile() }
        ivEditBook.setOnClickListener { showEditBookDialog() }
        ivDelete.setOnClickListener { showDeleteConfirmation() }

        tvStatusUnread.setOnClickListener {
            applyQuickReadingStatus(BookReadingStatus.ReadingCategory.UNREAD)
        }
        tvStatusReading.setOnClickListener {
            applyQuickReadingStatus(BookReadingStatus.ReadingCategory.READING)
        }
        tvStatusFinished.setOnClickListener {
            applyQuickReadingStatus(BookReadingStatus.ReadingCategory.FINISHED)
        }
        tvQuickFavShelf.setOnClickListener { toggleFavorite() }
        tvQuickWantShelf.setOnClickListener { toggleWantToRead() }
        tvAddShelfBtn.setOnClickListener { showAddShelfDialog() }
    }

    private fun toggleFavorite() {
        val book = currentBook ?: return
        val updated = book.copy(isFavorite = !book.isFavorite)
        BookDetailCoverAndPaletteHelper.animateFavoriteIcon(ivFavorite)
        lifecycleScope.launch {
            val db = AppDatabase.getDatabase(this@BookDetailActivity)
            withContext(Dispatchers.IO) {
                db.bookDao().updateBook(updated)
                LibraryFlagsSyncStore.recordFlagChange(this@BookDetailActivity, updated.sha1)
            }
            currentBook = updated
            updateFavoriteIcon(updated.isFavorite)
            renderShelvesAndStatus(updated)
        }
    }

    private fun toggleWantToRead() {
        val book = currentBook ?: return
        val updated = book.copy(isWantToRead = !book.isWantToRead)
        lifecycleScope.launch {
            val db = AppDatabase.getDatabase(this@BookDetailActivity)
            withContext(Dispatchers.IO) {
                db.bookDao().updateBook(updated)
                LibraryFlagsSyncStore.recordFlagChange(this@BookDetailActivity, updated.sha1)
            }
            currentBook = updated
            updateWantToReadIcon(updated.isWantToRead)
            renderShelvesAndStatus(updated)
        }
    }

    private fun updateFavoriteIcon(isFav: Boolean) {
        if (isFav) {
            ivFavorite.setImageResource(R.drawable.ic_star_filled)
            ivFavorite.setColorFilter(Color.parseColor("#E5C07B"))
        } else {
            ivFavorite.setImageResource(R.drawable.ic_star_outline)
            ivFavorite.setColorFilter(Color.parseColor("#94A3B8"))
        }
    }

    private fun updateWantToReadIcon(isWantToRead: Boolean) {
        if (isWantToRead) {
            ivWantToRead.setImageResource(R.drawable.ic_pin_filled)
            ivWantToRead.setColorFilter(Color.parseColor("#E5C07B"))
        } else {
            ivWantToRead.setImageResource(R.drawable.ic_pin)
            ivWantToRead.setColorFilter(Color.parseColor("#94A3B8"))
        }
    }

    private fun shareBookFile() {
        val book = currentBook ?: return
        BookDetailActionsAndMediaHelper.shareBookFile(this, book)
    }

    private fun showDeleteConfirmation() {
        BookDetailDialogs.showDeleteConfirmation(
            activity = this,
            book = currentBook,
            onDeleted = { finish() }
        )
    }

    private fun loadBookData() {
        val sha1 = bookSha1 ?: return
        lifecycleScope.launch {
            val db = AppDatabase.getDatabase(this@BookDetailActivity)

            val book = withContext(Dispatchers.IO) {
                db.bookDao().getBookBySha1(sha1)
            }
            val copies = withContext(Dispatchers.IO) {
                db.bookDao().getBooksBySha1(sha1)
            }

            if (book != null) {
                currentBook = book
                tvTitle.text = book.title

                val authorName = book.author?.takeIf { it.isNotBlank() } ?: "Неизвестен"
                tvAuthor.text = authorName
                llAuthorContainer.setOnClickListener {
                    val intent = Intent(this@BookDetailActivity, AuthorBooksActivity::class.java).apply {
                        putExtra("AUTHOR_NAME", authorName)
                    }
                    startActivity(intent)
                    overridePendingTransition(R.anim.fade_in_custom, R.anim.fade_out_custom)
                }

                // Скрываем дублирующий баннер, оставляя только один блок серии
                tvSeriesBanner.visibility = View.GONE
                if (!book.series.isNullOrEmpty()) {
                    llSeriesContainer.visibility = View.VISIBLE
                    val indexText = if (book.seriesIndex != null && book.seriesIndex > 0) " №${book.seriesIndex}" else ""
                    tvSeries.text = "${book.series}$indexText"
                    llSeriesContainer.setOnClickListener {
                        val intent = Intent(this@BookDetailActivity, SeriesBooksActivity::class.java).apply {
                            putExtra("SERIES_NAME", book.series)
                        }
                        startActivity(intent)
                        overridePendingTransition(R.anim.fade_in_custom, R.anim.fade_out_custom)
                    }
                } else {
                    llSeriesContainer.visibility = View.GONE
                }

                setupAnnotation(book, db)
                tvAnnotation.setOnClickListener { toggleAnnotation() }

                tvLanguage.text = BookDetailActionsAndMediaHelper.resolveDisplayLanguage(book.language)
                tvProgress.text = BookDetailShelvesAndStatusHelper.formatProgressSummary(book)
                tvFormatSize.text = BookDetailActionsAndMediaHelper.resolveFormatAndSize(book)
                tvSha1.text = "SHA-1: ${book.sha1}"

                updateFavoriteIcon(book.isFavorite)
                updateWantToReadIcon(book.isWantToRead)
                renderShelvesAndStatus(book)

                btnReadToolbar.text = BookDetailActionsAndMediaHelper.resolveReadButtonText(book)

                BookDetailCoverAndPaletteHelper.loadAndBindCover(
                    activity = this@BookDetailActivity,
                    book = book,
                    db = db,
                    ivCover = ivCover,
                    tvCoverLetter = tvCoverLetter,
                    coordinatorLayout = findViewById<CoordinatorLayout>(R.id.coordinatorLayout),
                    flCoverContainer = findViewById(R.id.flCoverContainer),
                    btnReadToolbar = btnReadToolbar,
                    onTransitionReady = { supportStartPostponedEnterTransition() }
                )

                BookDetailActionsAndMediaHelper.renderFilesList(
                    context = this@BookDetailActivity,
                    container = llFilesContainer,
                    copies = copies
                )

                ivCover.post {
                    if (!hasAnimatedCover) {
                        hasAnimatedCover = true
                        BookDetailCoverAndPaletteHelper.animateCoverIntro(ivCover)
                    }
                }
            } else {
                supportStartPostponedEnterTransition()
                finish()
            }
        }
    }

    private fun setupAnnotation(book: BookEntity, db: AppDatabase) {
        val dbAnnotation = book.annotation

        if (!dbAnnotation.isNullOrEmpty() && dbAnnotation != "Аннотация отсутствует") {
            tvAnnotation.text = dbAnnotation
            checkAnnotationLength()
        } else if (!book.filePath.isNullOrEmpty()) {
            tvAnnotation.text = "Загрузка аннотации..."
            lifecycleScope.launch(Dispatchers.IO) {
                val resolvedFile = BookFileResolver.resolveBookFile(this@BookDetailActivity, book, db)
                val fileAnnotation = if (resolvedFile != null && resolvedFile.exists()) {
                    BookAnnotationExtractor.readAnnotationFromFile(resolvedFile.absolutePath)
                } else {
                    null
                }
                withContext(Dispatchers.Main) {
                    if (!fileAnnotation.isNullOrEmpty()) {
                        tvAnnotation.text = fileAnnotation
                        checkAnnotationLength()
                        currentBook = currentBook?.copy(annotation = fileAnnotation)
                        launch(Dispatchers.IO) {
                            db.bookDao().updateBook(book.copy(annotation = fileAnnotation))
                        }
                    } else {
                        tvAnnotation.text = "Аннотация отсутствует"
                        tvReadMore.visibility = View.GONE
                    }
                }
            }
        } else {
            tvAnnotation.text = "Аннотация отсутствует"
            tvReadMore.visibility = View.GONE
        }
    }

    private fun checkAnnotationLength() {
        tvAnnotation.post {
            if (tvAnnotation.layout != null && tvAnnotation.layout.lineCount > 5) {
                tvReadMore.visibility = View.VISIBLE
                tvAnnotation.maxLines = 5
                isAnnotationExpanded = false
            } else {
                tvReadMore.visibility = View.GONE
            }
        }
    }

    private fun toggleAnnotation() {
        val parentLayout = findViewById<ViewGroup>(R.id.llAnnotationContainer) ?: tvAnnotation.parent as? ViewGroup
        if (parentLayout != null) {
            TransitionManager.beginDelayedTransition(parentLayout)
        }
        if (isAnnotationExpanded) {
            tvAnnotation.maxLines = 5
            tvReadMore.text = "...читать далее"
        } else {
            tvAnnotation.maxLines = Integer.MAX_VALUE
            tvReadMore.text = "Свернуть"
        }
        isAnnotationExpanded = !isAnnotationExpanded
    }

    private fun dpToPx(dp: Int): Int = BookDetailDialogs.dpToPx(this, dp)

    private fun renderShelvesAndStatus(book: BookEntity) {
        BookDetailShelvesAndStatusHelper.renderShelvesAndStatus(
            context = this,
            book = book,
            tvStatusUnread = tvStatusUnread,
            tvStatusReading = tvStatusReading,
            tvStatusFinished = tvStatusFinished,
            tvQuickFavShelf = tvQuickFavShelf,
            tvQuickWantShelf = tvQuickWantShelf,
            tvAddShelfBtn = tvAddShelfBtn,
            llCustomShelvesContainer = llCustomShelvesContainer,
            tvEmptyShelvesHint = tvEmptyShelvesHint,
            onRemoveShelf = { clickedShelf -> removeShelfFromBook(clickedShelf) }
        )
    }

    private fun removeShelfFromBook(shelfName: String) {
        val book = currentBook ?: return
        BookDetailShelvesAndStatusHelper.removeShelfFromBook(
            activity = this,
            book = book,
            shelfName = shelfName,
            onBookUpdated = { updated ->
                currentBook = updated
                renderShelvesAndStatus(updated)
            }
        )
    }

    private fun showAddShelfDialog() {
        val book = currentBook ?: return
        BookDetailDialogs.showAddShelfDialog(
            activity = this,
            book = book,
            getCurrentBook = { currentBook },
            onBookUpdated = { updated ->
                currentBook = updated
                renderShelvesAndStatus(updated)
            }
        )
    }

    private fun applyQuickReadingStatus(target: BookReadingStatus.ReadingCategory) {
        val book = currentBook ?: return
        BookDetailShelvesAndStatusHelper.applyQuickReadingStatus(
            activity = this,
            book = book,
            target = target,
            onStatusUpdated = { updated ->
                currentBook = updated
                tvProgress.text = BookDetailShelvesAndStatusHelper.formatProgressSummary(updated)
                renderShelvesAndStatus(updated)
            }
        )
    }

    private fun showEditBookDialog() {
        val book = currentBook ?: return
        BookDetailDialogs.showEditBookDialog(
            activity = this,
            book = book,
            setCoverPickedCallback = { cb -> onCoverPickedCallback = cb },
            launchCoverPicker = { pickCoverLauncher.launch("image/*") },
            onSaved = { loadBookData() }
        )
    }
}