package com.nightread.app.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nightread.app.MainActivity
import com.nightread.app.R
import com.nightread.app.data.BookmarkDatabase
import com.nightread.app.data.BookmarkEntity
import com.nightread.app.data.NoteColorHelper
import com.nightread.app.data.NoteEntity
import com.nightread.app.data.NoteManager
import com.nightread.app.data.PositionHistoryManager
import com.nightread.app.data.ProgressHistoryPoint
import com.nightread.app.data.ReaderDocumentCache
import com.nightread.app.data.ReadingPositionAnchorHelper
import com.nightread.app.data.SettingsManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class BookmarksListBottomSheet : DialogFragment() {

    private lateinit var rvBookmarks: RecyclerView
    private lateinit var rvNotesSheet: RecyclerView
    private lateinit var rvPositions: RecyclerView
    private lateinit var layoutEmptyState: View
    private lateinit var tvEmptyTitle: TextView
    private lateinit var tvEmptyMessage: TextView
    private lateinit var ivEmptyIcon: ImageView
    private lateinit var dragHandle: View
    private lateinit var tvBookmarksTitle: TextView
    private lateinit var btnClose: ImageButton
    private lateinit var dividerTop: View
    private lateinit var llTabSwitcher: LinearLayout
    private lateinit var tabBookmarks: TextView
    private lateinit var tabNotes: TextView
    private lateinit var tabPositions: TextView
    private lateinit var etSearchBookmarks: EditText
    private lateinit var scrollColorFilters: HorizontalScrollView
    private lateinit var containerColorFilters: LinearLayout

    private lateinit var bookmarkAdapter: BookBookmarkAdapter
    private lateinit var noteAdapter: BookNoteAdapter
    private lateinit var positionAdapter: BookPositionAdapter

    private var allBookmarks: List<BookmarkEntity> = emptyList()
    private var allNotes: List<NoteEntity> = emptyList()
    private var allPositions: List<ProgressHistoryPoint> = emptyList()
    private var selectedTab: Int = TAB_BOOKMARKS
    private var selectedColorFilter: Int? = null
    private var bookSha1: String = ""
    private var activeTheme: String = "dark"

    companion object {
        private const val TAB_BOOKMARKS = 0
        private const val TAB_NOTES = 1
        private const val TAB_POSITIONS = 2

        fun newInstance(bookSha1: String, initialTab: Int = TAB_BOOKMARKS): BookmarksListBottomSheet {
            val fragment = BookmarksListBottomSheet()
            val args = Bundle()
            args.putString("BOOK_SHA1", bookSha1)
            args.putInt("INITIAL_TAB", initialTab)
            fragment.arguments = args
            return fragment
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.SettingsDialogStyle)
        bookSha1 = arguments?.getString("BOOK_SHA1") ?: ""
        selectedTab = arguments?.getInt("INITIAL_TAB", TAB_BOOKMARKS) ?: TAB_BOOKMARKS
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.bottom_sheet_bookmarks_list, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        dialog?.setCanceledOnTouchOutside(true)

        val context = requireContext()
        activeTheme = SettingsManager.getReadingTheme(context)

        rvBookmarks = view.findViewById(R.id.rvBookmarks)
        rvNotesSheet = view.findViewById(R.id.rvNotesSheet)
        rvPositions = view.findViewById(R.id.rvPositions)
        layoutEmptyState = view.findViewById(R.id.layoutEmptyState)
        tvEmptyTitle = view.findViewById(R.id.tvEmptyTitle)
        tvEmptyMessage = view.findViewById(R.id.tvEmptyMessage)
        ivEmptyIcon = view.findViewById(R.id.ivEmptyIcon)
        dragHandle = view.findViewById(R.id.dragHandle)
        tvBookmarksTitle = view.findViewById(R.id.tvBookmarksTitle)
        btnClose = view.findViewById(R.id.btnClose)
        dividerTop = view.findViewById(R.id.dividerTop)
        llTabSwitcher = view.findViewById(R.id.llTabSwitcher)
        tabBookmarks = view.findViewById(R.id.tabBookmarks)
        tabNotes = view.findViewById(R.id.tabNotes)
        tabPositions = view.findViewById(R.id.tabPositions)
        etSearchBookmarks = view.findViewById(R.id.etSearchBookmarks)
        scrollColorFilters = view.findViewById(R.id.scrollColorFilters)
        containerColorFilters = view.findViewById(R.id.containerColorFilters)

        btnClose.setOnClickListener { dismiss() }

        rvBookmarks.layoutManager = LinearLayoutManager(context)
        bookmarkAdapter = BookBookmarkAdapter(
            themeKey = activeTheme,
            onBookmarkClicked = { bookmark ->
                val resolved = resolveOffsetForBook(bookmark.bookSha1, bookmark.charOffset, 0, bookmark.anchorSnippet)
                navigateInReader(bookmark.bookSha1, resolved)
            },
            onBookmarkDeleteClicked = { bookmark ->
                BookmarksItemDialogsHelper.confirmAndDeleteBookmark(requireContext(), lifecycleScope, bookmark)
            },
            onBookmarkLongClicked = { bookmark ->
                BookmarksItemDialogsHelper.confirmAndDeleteBookmark(requireContext(), lifecycleScope, bookmark)
            },
            onBookmarkEditClicked = { bookmark ->
                BookmarksItemDialogsHelper.showEditBookmarkDialog(requireContext(), lifecycleScope, bookmark)
            },
            onBookmarkShareClicked = { bookmark ->
                BookmarksItemDialogsHelper.shareBookmark(requireContext(), bookmark)
            }
        )
        rvBookmarks.adapter = bookmarkAdapter

        rvNotesSheet.layoutManager = LinearLayoutManager(context)
        noteAdapter = BookNoteAdapter(
            themeKey = activeTheme,
            onNoteClicked = { note ->
                val resolved = resolveOffsetForBook(note.bookId, note.charOffset, 0, note.anchorSnippet.ifBlank { note.selectedText })
                navigateInReader(note.bookId, resolved)
            },
            onNoteEditClicked = { note ->
                NoteActionDialogs.showEditNoteDialog(requireContext(), lifecycleScope, note)
            },
            onNoteDeleteClicked = { note ->
                NoteActionDialogs.confirmAndDeleteNote(requireContext(), lifecycleScope, note)
            },
            onNoteShareClicked = { note ->
                NoteActionDialogs.shareNote(requireContext(), note)
            }
        )
        rvNotesSheet.adapter = noteAdapter

        rvPositions.layoutManager = LinearLayoutManager(context)
        positionAdapter = BookPositionAdapter { pt ->
            val resolved = resolveOffsetForBook(bookSha1, pt.charOffset, pt.totalChars, pt.anchorSnippet)
            navigateInReader(bookSha1, resolved)
        }
        rvPositions.adapter = positionAdapter

        tabBookmarks.setOnClickListener {
            if (selectedTab != TAB_BOOKMARKS) {
                selectedTab = TAB_BOOKMARKS
                updateTabUi()
                refreshVisibleList()
            }
        }
        tabNotes.setOnClickListener {
            if (selectedTab != TAB_NOTES) {
                selectedTab = TAB_NOTES
                updateTabUi()
                refreshVisibleList()
            }
        }
        tabPositions.setOnClickListener {
            if (selectedTab != TAB_POSITIONS) {
                selectedTab = TAB_POSITIONS
                allPositions = PositionHistoryManager.getHistoryForBook(context, bookSha1)
                updateTabCounts()
                updateTabUi()
                refreshVisibleList()
            }
        }

        etSearchBookmarks.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshVisibleList()
            }
        })

        // Swipe to delete bookmarks
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val position = vh.adapterPosition
                val bookmark = bookmarkAdapter.getBookmarkAt(position)
                if (bookmark != null) {
                    BookmarksItemDialogsHelper.confirmAndDeleteBookmark(
                        context = requireContext(),
                        scope = lifecycleScope,
                        bookmark = bookmark,
                        onCancelled = { bookmarkAdapter.notifyItemChanged(position) }
                    )
                }
            }
        }).attachToRecyclerView(rvBookmarks)

        // Swipe to delete notes
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val position = vh.adapterPosition
                val note = noteAdapter.getNoteAt(position)
                if (note != null) {
                    NoteActionDialogs.confirmAndDeleteNote(
                        context = requireContext(),
                        scope = lifecycleScope,
                        note = note,
                        onCancelled = { noteAdapter.notifyItemChanged(position) }
                    )
                }
            }
        }).attachToRecyclerView(rvNotesSheet)

        BookmarksSheetThemeHelper.applyThemeColors(
            context = context,
            rootView = view,
            llTabSwitcher = llTabSwitcher,
            tvBookmarksTitle = tvBookmarksTitle,
            tvEmptyTitle = tvEmptyTitle,
            tvEmptyMessage = tvEmptyMessage,
            btnClose = btnClose,
            ivEmptyIcon = ivEmptyIcon,
            dragHandle = dragHandle,
            dividerTop = dividerTop,
            etSearchBookmarks = etSearchBookmarks
        )
        updateTabUi()

        allPositions = PositionHistoryManager.getHistoryForBook(context, bookSha1)
        updateTabCounts()
        refreshVisibleList()

        lifecycleScope.launch {
            val db = BookmarkDatabase.getDatabase(context)
            db.bookmarkDao().getBookmarksForBook(bookSha1).collectLatest { bookmarks ->
                allBookmarks = bookmarks
                updateTabCounts()
                refreshVisibleList()
            }
        }

        lifecycleScope.launch {
            NoteManager(context).getNotesForBook(bookSha1).collectLatest { notes ->
                allNotes = notes
                updateTabCounts()
                refreshVisibleList()
            }
        }
    }

    private fun resolveOffsetForBook(
        targetSha1: String,
        expectedOffset: Int,
        totalChars: Int,
        anchorSnippet: String?
    ): Int {
        if (anchorSnippet.isNullOrBlank()) return expectedOffset
        val raw = ReaderDocumentCache.getRawContent(targetSha1)
            ?.takeIf { it.isNotEmpty() }
            ?: return expectedOffset
        return ReadingPositionAnchorHelper.resolveOffsetWithAnchor(
            mainText = raw,
            expectedOffset = expectedOffset,
            totalChars = totalChars,
            anchorSnippet = anchorSnippet
        )
    }

    private fun navigateInReader(targetBookSha1: String, offset: Int) {
        dismiss()
        val currentActivity = activity
        if (currentActivity is BookReaderActivity) {
            currentActivity.navigateToOffset(offset)
        } else if (currentActivity is MainActivity) {
            val intent = Intent(currentActivity, BookReaderActivity::class.java).apply {
                putExtra("BOOK_SHA1", targetBookSha1)
                putExtra("NAVIGATE_TO_OFFSET", offset)
            }
            currentActivity.startActivity(intent)
        }
    }

    private fun updateTabCounts() {
        tabBookmarks.text = if (allBookmarks.isNotEmpty()) "Закладки (${allBookmarks.size})" else "Закладки"
        tabNotes.text = if (allNotes.isNotEmpty()) "Заметки (${allNotes.size})" else "Заметки"
        tabPositions.text = if (allPositions.isNotEmpty()) "Позиции (${allPositions.size})" else "Позиции"
    }

    private fun updateTabUi() {
        val accentColor = Color.parseColor("#E5C07B")
        val selectedTextColor = Color.parseColor("#12141A")
        val unselectedTextColor = Color.parseColor("#94A3B8")

        val selectedBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * resources.displayMetrics.density
            setColor(accentColor)
        }

        tabBookmarks.background = if (selectedTab == TAB_BOOKMARKS) selectedBg else null
        tabBookmarks.setTextColor(if (selectedTab == TAB_BOOKMARKS) selectedTextColor else unselectedTextColor)

        tabNotes.background = if (selectedTab == TAB_NOTES) selectedBg else null
        tabNotes.setTextColor(if (selectedTab == TAB_NOTES) selectedTextColor else unselectedTextColor)

        tabPositions.background = if (selectedTab == TAB_POSITIONS) selectedBg else null
        tabPositions.setTextColor(if (selectedTab == TAB_POSITIONS) selectedTextColor else unselectedTextColor)

        when (selectedTab) {
            TAB_BOOKMARKS -> {
                etSearchBookmarks.hint = "Поиск по закладкам"
                scrollColorFilters.visibility = View.GONE
            }
            TAB_NOTES -> {
                etSearchBookmarks.hint = "Поиск по заметкам"
                scrollColorFilters.visibility = View.VISIBLE
                setupColorFilters()
            }
            else -> {
                etSearchBookmarks.hint = "Поиск по истории позиций"
                scrollColorFilters.visibility = View.GONE
            }
        }
    }

    private fun setupColorFilters() {
        containerColorFilters.removeAllViews()
        val context = requireContext()
        val density = resources.displayMetrics.density

        val allChip = TextView(context).apply {
            text = "Все цвета"
            textSize = 12f
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(if (selectedColorFilter == null) Color.parseColor("#E5C07B") else Color.parseColor("#202A42"))
            }
            setTextColor(if (selectedColorFilter == null) Color.parseColor("#12141A") else Color.parseColor("#F1F5F9"))
            setOnClickListener {
                selectedColorFilter = null
                setupColorFilters()
                refreshVisibleList()
            }
        }
        containerColorFilters.addView(allChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = (8 * density).toInt()
        })

        NoteColorHelper.PALETTE.forEach { tag ->
            val isSelected = selectedColorFilter == tag.colorInt
            val tagChip = TextView(context).apply {
                text = tag.label
                textSize = 12f
                setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    setColor(if (isSelected) tag.colorInt else Color.parseColor("#202A42"))
                    setStroke((1f * density).toInt(), tag.colorInt)
                }
                setTextColor(if (isSelected) Color.parseColor("#12141A") else Color.parseColor("#F1F5F9"))
                setOnClickListener {
                    selectedColorFilter = tag.colorInt
                    setupColorFilters()
                    refreshVisibleList()
                }
            }
            containerColorFilters.addView(tagChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (8 * density).toInt()
            })
        }
    }

    private fun refreshVisibleList() {
        val query = etSearchBookmarks.text?.toString()?.trim()?.lowercase().orEmpty()
        when (selectedTab) {
            TAB_BOOKMARKS -> {
                rvNotesSheet.visibility = View.GONE
                rvPositions.visibility = View.GONE
                val filtered = allBookmarks.filter {
                    query.isEmpty() ||
                        it.snippet.lowercase().contains(query) ||
                        it.anchorSnippet.lowercase().contains(query) ||
                        "страница ${it.pageIndex + 1}".contains(query)
                }
                bookmarkAdapter.submitList(filtered)
                if (filtered.isEmpty()) {
                    rvBookmarks.visibility = View.GONE
                    layoutEmptyState.visibility = View.VISIBLE
                    tvEmptyTitle.text = "Закладок нет"
                    tvEmptyMessage.text = "Нажмите на иконку закладки во время чтения, чтобы сохранить текущую позицию."
                } else {
                    rvBookmarks.visibility = View.VISIBLE
                    layoutEmptyState.visibility = View.GONE
                }
            }
            TAB_NOTES -> {
                rvBookmarks.visibility = View.GONE
                rvPositions.visibility = View.GONE
                val filtered = allNotes.filter { note ->
                    val matchesColor = (selectedColorFilter == null || note.color == selectedColorFilter)
                    val matchesQuery = query.isEmpty() ||
                        note.selectedText.lowercase().contains(query) ||
                        note.noteText.lowercase().contains(query)
                    matchesColor && matchesQuery
                }
                noteAdapter.submitList(filtered)
                if (filtered.isEmpty()) {
                    rvNotesSheet.visibility = View.GONE
                    layoutEmptyState.visibility = View.VISIBLE
                    tvEmptyTitle.text = "Заметок нет"
                    tvEmptyMessage.text = "Выделите текст во время чтения, чтобы сохранить цитату или заметку."
                } else {
                    rvNotesSheet.visibility = View.VISIBLE
                    layoutEmptyState.visibility = View.GONE
                }
            }
            else -> {
                rvBookmarks.visibility = View.GONE
                rvNotesSheet.visibility = View.GONE
                val filtered = allPositions.filter { pt ->
                    query.isEmpty() ||
                        pt.anchorSnippet.lowercase().contains(query) ||
                        pt.deviceName.lowercase().contains(query) ||
                        "${pt.progress}%".contains(query) ||
                        "стр. ${pt.page + 1}".contains(query)
                }
                positionAdapter.submitList(filtered)
                if (filtered.isEmpty()) {
                    rvPositions.visibility = View.GONE
                    layoutEmptyState.visibility = View.VISIBLE
                    tvEmptyTitle.text = "Истории позиций пока нет"
                    tvEmptyMessage.text = "Переходы по главам, чтение и синхронизация между устройствами сохраняют до 12 точек возврата."
                } else {
                    rvPositions.visibility = View.VISIBLE
                    layoutEmptyState.visibility = View.GONE
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.applyStarryBackground()
        dialog?.window?.let { window ->
            val metrics = resources.displayMetrics
            val isTablet = metrics.widthPixels > metrics.heightPixels && metrics.widthPixels > 1200
            val width = if (isTablet) {
                (metrics.widthPixels * 0.50).toInt()
            } else {
                (metrics.widthPixels * 0.95).toInt()
            }

            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

            val params = window.attributes
            params.y = 24
            window.attributes = params
            window.setWindowAnimations(R.style.NightReadBottomSheetAnimation)
        }
    }
}
