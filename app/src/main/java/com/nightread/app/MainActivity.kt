package com.nightread.app

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.navigation.NavigationView
import com.nightread.app.data.AppDatabase
import com.nightread.app.data.SettingsManager
import com.nightread.app.data.SyncSettingsManager
import com.nightread.app.data.ThemeHelper
import com.nightread.app.scanner.LibraryScanner
import com.nightread.app.service.AutoDiscoveryWorker
import com.nightread.app.service.AutoSyncScheduler
import com.nightread.app.service.ProgressSyncWorker
import com.nightread.app.service.ReminderWorker
import com.nightread.app.service.SilentBookPrefetchWorker
import com.nightread.app.ui.BaseActivity
import com.nightread.app.ui.BookDetailActivity
import com.nightread.app.ui.BookReaderActivity
import com.nightread.app.ui.BookViewModel
import com.nightread.app.ui.CustomToast
import com.nightread.app.ui.FavoriteBooksFragment
import com.nightread.app.ui.GalaxyBgHelper
import com.nightread.app.ui.LibraryFragment
import com.nightread.app.ui.NewBooksFragment
import com.nightread.app.ui.OpdsCatalogFragment
import com.nightread.app.ui.QuotesFragment
import com.nightread.app.ui.ReadingStatsFragment
import com.nightread.app.ui.RecommendedBooksFragment
import com.nightread.app.ui.SettingsFragment
import com.nightread.app.ui.StarryNightView
import com.nightread.app.ui.SunbeamParticlesView
import com.nightread.app.ui.WantToReadFragment
import com.nightread.app.ui.YandexSyncFragment
import com.nightread.app.util.StartupCrashGuard
import com.nightread.app.util.StoragePermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : BaseActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var navView: NavigationView

    private var isMainUiInitialized = false
    private var lastResumeDiscoveryMs = 0L

    override fun shouldApplyGalaxyBackground(): Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (StartupCrashGuard.shouldShowRecovery(this)) {
            inCrashRecoveryMode = true
            super.onCreate(null)
            StartupCrashGuard.showRecoveryScreen(this)
            return
        }
        runCatching { ThemeHelper.applyTheme(this) }
        super.onCreate(savedInstanceState)
        StartupCrashGuard.scheduleHealthyCheck(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashScreenView ->
                splashScreenView.remove()
            }
        }

        val nightMode = AppCompatDelegate.getDefaultNightMode()
        val isNightMode = when (nightMode) {
            AppCompatDelegate.MODE_NIGHT_YES -> true
            AppCompatDelegate.MODE_NIGHT_NO -> false
            else -> ThemeHelper.shouldBeNightMode(this)
        }

        val shouldSkipSplash = hasShownSplash || savedInstanceState != null
        if (shouldSkipSplash) {
            hasShownSplash = true
            isSplashActive = false
            hasAutoOpenedInSession = true
            window.statusBarColor = Color.TRANSPARENT
            setContentView(R.layout.activity_main)
            initMainUI(savedInstanceState, handleLaunchIntent = (savedInstanceState == null))
        } else {
            window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#0F1523")))
            window.statusBarColor = Color.parseColor("#0F1523")
            setContentView(R.layout.activity_splash)
            hasShownSplash = true
            isSplashActive = true
            runSplashAndLoadData(savedInstanceState, isNightMode)
        }
    }

    private fun runSplashAndLoadData(savedInstanceState: Bundle?, isNightMode: Boolean) {
        val starryBg = findViewById<StarryNightView>(R.id.splash_starry_view)
        starryBg?.visibility = View.VISIBLE
        starryBg?.setFireflyThemeColor(Color.parseColor("#FFE3A8"))

        MainSplashController.runSplashAnimation(this)

        val preventAutoOpen = intent.getBooleanExtra("PREVENT_AUTO_OPEN", false)
        val requestedOpenBookSha1 = intent.getStringExtra("OPEN_BOOK_SHA1")?.takeIf { it.isNotBlank() }
        if (requestedOpenBookSha1 != null) {
            intent.removeExtra("OPEN_BOOK_SHA1")
            setIntent(intent)
        }
        var lastReadBookSha1: String? = null
        var shouldAutoOpen = false

        lifecycleScope.launch {
            val startTime = System.currentTimeMillis()

            val taskLoadBooks = async(Dispatchers.IO) {
                val resolved = MainSplashController.resolveStartupBookSha1(
                    context = this@MainActivity,
                    requestedOpenBookSha1 = requestedOpenBookSha1,
                    preventAutoOpen = preventAutoOpen,
                    hasAutoOpenedInSession = hasAutoOpenedInSession,
                    onSelected = {
                        shouldAutoOpen = true
                        hasAutoOpenedInSession = true
                    }
                )
                if (resolved != null) {
                    lastReadBookSha1 = resolved
                }
            }

            try {
                withTimeoutOrNull(1500L) {
                    taskLoadBooks.await()
                }
            } catch (e: Exception) {
                Log.w("MainActivity", "Startup splash wait interrupted", e)
            }

            val elapsed = System.currentTimeMillis() - startTime
            if (elapsed < 250L) {
                delay(250L - elapsed)
            }

            if (isFinishing || isDestroyed) return@launch

            if (shouldAutoOpen && lastReadBookSha1 != null) {
                isSplashActive = false
                val openIntent = Intent(this@MainActivity, BookReaderActivity::class.java).apply {
                    putExtra("BOOK_SHA1", lastReadBookSha1)
                    putExtra("FROM_SPLASH", true)
                }
                startActivity(openIntent)
                overridePendingTransition(0, 0)
            } else {
                isSplashActive = false
                window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
                window.statusBarColor = Color.TRANSPARENT
                setContentView(R.layout.activity_main)
                val mainRoot = findViewById<View>(R.id.drawer_layout) ?: findViewById<View>(R.id.fragment_container)
                mainRoot?.alpha = 1f
                initMainUI(savedInstanceState, handleLaunchIntent = (savedInstanceState == null))
            }

            launch(Dispatchers.IO) {
                try {
                    if (hasStoragePermission()) {
                        AutoDiscoveryWorker.schedule(this@MainActivity)
                        AutoDiscoveryWorker.scheduleContentTriggered(this@MainActivity)
                        withContext(Dispatchers.Main) {
                            val bookViewModel = ViewModelProvider(this@MainActivity).get(BookViewModel::class.java)
                            bookViewModel.startIncrementalBookScan(silent = true)
                        }
                    }
                    if (SettingsManager.isAnyAutoSyncEnabled(this@MainActivity)) {
                        AutoSyncScheduler.scheduleAutoSync(this@MainActivity, forceReplace = false)
                    }
                } catch (_: Exception) {
                    // Ignore background sync errors
                }
            }
        }
    }

    private fun initMainUI(savedInstanceState: Bundle?, handleLaunchIntent: Boolean = false) {
        if (isMainUiInitialized) return
        isMainUiInitialized = true

        findViewById<View>(R.id.starry_bg)?.let {
            GalaxyBgHelper.applyBackground(it)
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getDatabase(this@MainActivity)
                LibraryScanner.getInstance(this@MainActivity, db.bookDao())
                    .quickCleanupInvalidEntries()
            } catch (_: Throwable) {
                // Ignore startup cleanup errors
            }
        }

        drawerLayout = findViewById(R.id.drawer_layout)
        navView = findViewById(R.id.nav_view)
        navView.itemIconTintList = null

        refreshDrawerHeader()

        val starryBg = findViewById<View>(R.id.starry_bg)?.findViewById<StarryNightView>(R.id.starryOverlay)
        val sunbeamBg = findViewById<View>(R.id.starry_bg)?.findViewById<SunbeamParticlesView>(R.id.sunbeamOverlay)
        drawerLayout.addDrawerListener(object : DrawerLayout.DrawerListener {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                starryBg?.setDrawerSlideOffset(slideOffset)
                sunbeamBg?.setDrawerSlideOffset(slideOffset)
                drawerView.alpha = 0.2f + 0.8f * slideOffset
                val innerLayout = drawerView.findViewById<View>(R.id.nav_view)?.parent as? View
                innerLayout?.alpha = slideOffset
                innerLayout?.translationX = -40f * (1f - slideOffset)
            }
            override fun onDrawerOpened(drawerView: View) {
                drawerView.alpha = 1f
                val innerLayout = drawerView.findViewById<View>(R.id.nav_view)?.parent as? View
                innerLayout?.alpha = 1f
                innerLayout?.translationX = 0f
                refreshDrawerHeader()
            }
            override fun onDrawerClosed(drawerView: View) {
                drawerView.alpha = 0.2f
            }
            override fun onDrawerStateChanged(newState: Int) {}
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    drawerLayout.closeDrawer(GravityCompat.START)
                } else {
                    val currentFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
                    if (currentFragment !is LibraryFragment) {
                        openLibraryFragment("all")
                        navView.setCheckedItem(R.id.nav_library)
                    } else {
                        finish()
                    }
                }
            }
        })

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val fragmentContainer = findViewById<FrameLayout>(R.id.fragment_container)
        val drawerLayoutContainer = findViewById<FrameLayout>(R.id.drawer_layout_container)
        ViewCompat.setOnApplyWindowInsetsListener(drawerLayout) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            fragmentContainer.setPadding(0, insets.top, 0, insets.bottom)
            drawerLayoutContainer?.setPadding(0, insets.top, 0, insets.bottom)
            windowInsets
        }

        findViewById<View>(R.id.btn_searchfloor)?.setOnClickListener {
            try {
                val urlIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://searchfloor.org"))
                startActivity(urlIntent)
            } catch (_: Exception) {
                CustomToast.show(this, "Не удалось открыть браузер", Toast.LENGTH_SHORT)
            }
            drawerLayout.closeDrawer(GravityCompat.START)
        }

        navView.setNavigationItemSelectedListener { menuItem ->
            when (menuItem.itemId) {
                R.id.nav_recommended -> openRecommendedFragment()
                R.id.nav_quotes -> openQuotesFragment()
                R.id.nav_stats -> openStatsFragment()
                R.id.nav_opds -> openOpdsFragment()
                R.id.nav_sync -> openSyncFragment()
                R.id.nav_favorites -> openFavoritesFragment()
                R.id.nav_new_books -> openNewBooksFragment()
                R.id.nav_want_to_read -> openWantToReadFragment()
                R.id.nav_settings -> openSettingsFragment()
                else -> {
                    val filter = when (menuItem.itemId) {
                        R.id.nav_reading -> "reading"
                        R.id.nav_read -> "read"
                        else -> "all"
                    }
                    getSharedPreferences("nav_prefs", MODE_PRIVATE).edit()
                        .putString("last_selected_filter", filter)
                        .apply()
                    openLibraryFragment(filter)
                }
            }
            drawerLayout.closeDrawer(GravityCompat.START)
            true
        }

        if (savedInstanceState == null || supportFragmentManager.findFragmentById(R.id.fragment_container) == null) {
            val lastFilter = getSharedPreferences("nav_prefs", MODE_PRIVATE)
                .getString("last_selected_filter", "all") ?: "all"

            val menuId = when (lastFilter) {
                "reading" -> R.id.nav_reading
                "read" -> R.id.nav_read
                else -> R.id.nav_library
            }
            navView.setCheckedItem(menuId)

            if (intent.getBooleanExtra("OPEN_SYNC", false)) {
                openSyncFragment()
                navView.setCheckedItem(R.id.nav_sync)
            } else {
                openLibraryFragment(lastFilter)
            }
        }

        if (SyncSettingsManager.wasInterrupted(this)) {
            SyncSettingsManager.setInterruptedFlag(this, false)
            CustomToast.show(this, "Предыдущая фоновая синхронизация была прервана")
        }

        if (handleLaunchIntent) {
            MainIntentHandler.handleIncomingBookIntent(this, intent)
            MainIntentHandler.handleContinueReadingIntent(this, intent) {
                isSplashActive = false
                hasAutoOpenedInSession = true
            }
        }
    }

    private fun refreshDrawerHeader() {
        val header = navView.getHeaderView(0) ?: return
        val tvStat = header.findViewById<TextView>(R.id.tvDrawerReadingStat)
        val cardCurrent = header.findViewById<View>(R.id.cardDrawerCurrentBook)
        val tvCurrentTitle = header.findViewById<TextView>(R.id.tvDrawerCurrentBook)
        val tvCurrentProgress = header.findViewById<TextView>(R.id.tvDrawerCurrentProgress)

        lifecycleScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(this@MainActivity)
            val totalBooks = runCatching { db.bookDao().getBooksCount() }.getOrDefault(0)
            val activeBook = runCatching {
                db.bookDao().getLastActiveReadingBook() ?: db.bookDao().getLastReadBook()
            }.getOrNull()

            withContext(Dispatchers.Main) {
                if (isDestroyed || isFinishing) return@withContext
                tvStat?.text = if (totalBooks > 0) {
                    val word = when {
                        totalBooks % 100 in 11..14 -> "книг"
                        totalBooks % 10 == 1 -> "книга"
                        totalBooks % 10 in 2..4 -> "книги"
                        else -> "книг"
                    }
                    "В библиотеке · $totalBooks $word"
                } else {
                    "Космическая библиотека"
                }

                if (activeBook != null && activeBook.title.isNotBlank()) {
                    val pct = if (activeBook.totalCharacters > 0) {
                        ((activeBook.currentProgressChar.toDouble() / activeBook.totalCharacters) * 100)
                            .toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    tvCurrentTitle?.text = activeBook.title
                    tvCurrentProgress?.text = if (pct > 0) "$pct%" else "Открыть"
                    cardCurrent?.visibility = View.VISIBLE
                    cardCurrent?.setOnClickListener {
                        drawerLayout.closeDrawer(GravityCompat.START)
                        val detailIntent = Intent(this@MainActivity, BookDetailActivity::class.java).apply {
                            putExtra("BOOK_SHA1", activeBook.sha1)
                        }
                        startActivity(detailIntent)
                    }
                } else {
                    cardCurrent?.visibility = View.GONE
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (inCrashRecoveryMode) return
        if (!isSplashActive && !isMainUiInitialized) {
            window.statusBarColor = Color.TRANSPARENT
            setContentView(R.layout.activity_main)
            initMainUI(null, handleLaunchIntent = false)
        } else if (!isSplashActive) {
            findViewById<View>(R.id.starry_bg)?.let {
                GalaxyBgHelper.applyBackground(it)
            }
        }
        ReminderWorker.updateLastOpenTime(this)
        ReminderWorker.schedule(this)
        SilentBookPrefetchWorker.schedulePeriodic(this)

        if (!isSplashActive && hasStoragePermission()) {
            val now = System.currentTimeMillis()
            if (now - lastResumeDiscoveryMs >= 5 * 60 * 1000L) {
                lastResumeDiscoveryMs = now
                val bookViewModel = ViewModelProvider(this).get(BookViewModel::class.java)
                bookViewModel.startIncrementalBookScan(silent = true)
            }
        }
    }

    override fun onPause() {
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (inCrashRecoveryMode) return
        ProgressSyncWorker.schedulePendingSync(
            context = applicationContext,
            delaySeconds = 3L
        )
    }

    fun openLibraryFragment(filterType: String = "all") {
        val fragment = LibraryFragment().apply {
            arguments = Bundle().apply {
                putString("FILTER_TYPE", filterType)
            }
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, fragment)
            .commit()
    }

    fun openRecommendedFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, RecommendedBooksFragment())
            .commit()
    }

    fun openQuotesFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, QuotesFragment())
            .commit()
    }

    fun openStatsFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, ReadingStatsFragment())
            .commit()
    }

    fun openOpdsFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, OpdsCatalogFragment())
            .commit()
    }

    fun openSyncFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, YandexSyncFragment())
            .commit()
    }

    fun openFavoritesFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, FavoriteBooksFragment())
            .commit()
    }

    fun openNewBooksFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, NewBooksFragment())
            .commit()
    }

    fun openWantToReadFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, WantToReadFragment())
            .commit()
    }

    fun openSettingsFragment() {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, SettingsFragment())
            .commit()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (inCrashRecoveryMode) return
        setIntent(intent)
        if (::drawerLayout.isInitialized && intent.getBooleanExtra("OPEN_DRAWER", false)) {
            drawerLayout.openDrawer(GravityCompat.START)
        }
        MainIntentHandler.handleIncomingBookIntent(this, intent)
        MainIntentHandler.handleContinueReadingIntent(this, intent) {
            isSplashActive = false
            hasAutoOpenedInSession = true
        }
    }

    fun openDrawer() {
        if (::drawerLayout.isInitialized) {
            drawerLayout.openDrawer(GravityCompat.START)
        }
    }

    fun isDrawerOpen(): Boolean {
        return ::drawerLayout.isInitialized && drawerLayout.isDrawerOpen(GravityCompat.START)
    }

    fun closeDrawer() {
        if (::drawerLayout.isInitialized) {
            drawerLayout.closeDrawer(GravityCompat.START)
        }
    }

    fun hasStoragePermission(): Boolean {
        return StoragePermissionHelper.hasStoragePermission(this)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == StoragePermissionHelper.REQUEST_CODE_ALL_FILES) {
            handleStoragePermissionResult()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == StoragePermissionHelper.REQUEST_CODE_LEGACY_STORAGE) {
            handleStoragePermissionResult()
        }
    }

    private fun handleStoragePermissionResult() {
        if (hasStoragePermission()) {
            AutoDiscoveryWorker.schedule(this)
            AutoDiscoveryWorker.scheduleContentTriggered(this)
            val bookViewModel = ViewModelProvider(this).get(BookViewModel::class.java)
            bookViewModel.startLocalBookScan()
            CustomToast.show(this, "Разрешение получено. Запуск сканирования...")
        } else {
            CustomToast.show(this, getString(R.string.storage_permission_denied))
        }
    }

    companion object {
        var isSplashActive = true
        var hasShownSplash = false
        var hasAutoOpenedInSession = false
    }
}