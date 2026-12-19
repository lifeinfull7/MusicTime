package com.musictime.player

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.C
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    companion object {
        const val TAB_SONGS = 0
        const val TAB_PLAYLISTS = 1
        const val TAB_FOLDERS = 2
        const val TAB_ARTISTS = 3
        const val TAB_ALBUMS = 4

        const val SMART_RECENT = "__SMART_RECENT__"
        const val SMART_MOST = "__SMART_MOST__"
        const val SMART_LYRIC = "__SMART_LYRIC__"
    }

    private val tabKeys = listOf("SONGS", "PLAYLISTS", "FOLDERS", "ARTISTS", "ALBUMS")

    private lateinit var store: LocalStore
    private var musicService: MusicPlaybackService? = null
    private var serviceBound = false

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val allTracks = mutableListOf<Track>()
    private var isScanning = false

    private var currentTrack: Track? = null
    private var currentLyrics: List<LyricLine> = emptyList()
    private var currentActiveLyricIndex = -1
    private var lastManualLyricScrollMs = 0L

    private var currentSort = SortMode.AZ
    private var currentTabIndex = TAB_FOLDERS
    private var searchQuery = ""
    private var isSearchVisible = false
    private var isNowPlayingOpen = false
    private var isLyricsPageOpen = false
    private var isSettingsOpen = false
    private var isLyricEditorOpen = false
    private var userSeekingProgress = false

    // Per-tab drill-down states (kept independently so ViewPager2 swiping ALWAYS works!)
    private var selectedPlaylistId: String? = null
    private var selectedPlaylistIsCustom = false
    private var selectedFolderPath: String? = null // In Tree mode: "美丽新世界/风景系"; in Flat mode: leaf folderName
    private var selectedArtist: String? = null
    private var selectedAlbum: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null

    // Root views
    private lateinit var rootFrame: FrameLayout
    private lateinit var libraryScreen: LinearLayout
    private lateinit var libraryTopBar: LinearLayout
    private lateinit var searchBarContainer: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var pillTabRow: LinearLayout
    private val pillTabViews = mutableListOf<TextView>()

    private lateinit var viewPager: ViewPager2
    private val pageHolders = arrayOfNulls<TabPageHolder>(5)
    private lateinit var searchRecycler: RecyclerView
    private lateinit var searchAdapter: LibraryAdapter
    private var searchRenderedQueue: List<Track> = emptyList()
    private lateinit var indexSidebar: LinearLayout
    private lateinit var indexBubble: TextView

    // Mini player
    private lateinit var miniBar: LinearLayout
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlayBtn: ImageView
    private lateinit var miniNextBtn: ImageView

    // Full-screen Now Playing page (Art mode + Full-screen Lyrics mode)
    private lateinit var playerScreen: FrameLayout
    private lateinit var npArtMode: LinearLayout
    private lateinit var npCoverCard: FrameLayout
    private lateinit var npCoverImg: ImageView
    private lateinit var npTitle: TextView
    private lateinit var npArtist: TextView
    private lateinit var npHeartTopBtn: ImageView
    private lateinit var npMoodRow: LinearLayout
    private val npMoodButtons = mutableMapOf<PlaylistTag, LinearLayout>()
    private lateinit var npSeekBar: SeekBar
    private lateinit var npElapsed: TextView
    private lateinit var npTotal: TextView
    private lateinit var npPlayBtn: ImageView
    private lateinit var npVolumeLabel: TextView
    private lateinit var npVolumeSeek: SeekBar
    private lateinit var npModeBtn: ImageView
    private lateinit var npLyricPillBtn: TextView
    private lateinit var npDesktopLyricBtn: TextView

    // Full-screen Scrollable Lyrics mode
    private lateinit var npLyricsMode: LinearLayout
    private lateinit var lyrMiniCover: ImageView
    private lateinit var lyrMiniTitle: TextView
    private lateinit var lyrMiniArtist: TextView
    private lateinit var lyrMiniPlayBtn: ImageView
    private lateinit var lyrMiniProgress: ProgressBar
    private lateinit var lyrCardSurface: LinearLayout
    private lateinit var lyrHeaderTitle: TextView
    private lateinit var lyrEditBtn: ImageView
    private lateinit var lyrMoreBtn: ImageView
    private lateinit var lyrRecycler: RecyclerView
    private lateinit var lyrLayoutManager: LinearLayoutManager
    private lateinit var lyrAdapter: LyricListAdapter
    private lateinit var lyrEmptyBox: LinearLayout

    // Full-screen Smooth-Scrolling Lyric Editor page
    private lateinit var lyricEditorScreen: LinearLayout
    private lateinit var lyricEditorTitle: TextView
    private lateinit var lyricEditorInput: EditText
    private var lyricEditorTrack: Track? = null

    // Full-screen Clean Settings page
    private lateinit var settingsScreen: LinearLayout
    private lateinit var settingsContent: LinearLayout
    private var settingsStatsPlayTv: TextView? = null
    private var settingsStatsOpenTv: TextView? = null

    private var lyricImportTargetTrack: Track? = null

    inner class TabPageHolder(val tabIndex: Int) {
        val root = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val subBackBar = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(6))
            visibility = View.GONE
        }
        val subBackBtn = ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.ic_back)
            setPadding(dp(6), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { stepBackInTab(tabIndex) }
        }
        val subBackTitle = TextView(this@MainActivity).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(16f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        var renderedQueue: List<Track> = emptyList()
        val adapter = LibraryAdapter(
            context = this@MainActivity,
            onFolderClick = { card ->
                selectedFolderPath = card.key
                renderTab(TAB_FOLDERS)
            },
            onPlaylistClick = { card ->
                if (card.isCreateAction) {
                    showCreateOrEditPlaylistDialog(null)
                } else {
                    selectedPlaylistId = card.id
                    selectedPlaylistIsCustom = card.isCustom
                    renderTab(TAB_PLAYLISTS)
                }
            },
            onPlaylistMenuClick = { card -> showCustomPlaylistMenu(card) },
            onArtistClick = { artist ->
                selectedArtist = artist
                renderTab(TAB_ARTISTS)
            },
            onAlbumClick = { album ->
                selectedAlbum = album
                renderTab(TAB_ALBUMS)
            },
            onTrackClick = { track, queueIdx ->
                if (renderedQueue.isNotEmpty() && queueIdx in renderedQueue.indices) {
                    musicService?.playQueue(renderedQueue, queueIdx)
                    syncCurrentTrackUi(track)
                    renderAllTabs()
                }
            },
            onTrackMenuClick = { track -> showTrackQuickTagDialog(track) }
        )
        val gridManager = GridLayoutManager(this@MainActivity, 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return if (adapter.isTwoColumnItem(position)) 1 else 2
                }
            }
        }
        val recycler = RecyclerView(this@MainActivity).apply {
            layoutManager = gridManager
            adapter = this@TabPageHolder.adapter
            setPadding(dp(10), dp(2), dp(4), dp(12))
            clipToPadding = false
            itemAnimator = null
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        init {
            subBackBar.addView(subBackBtn)
            subBackBar.addView(subBackTitle)
            root.addView(subBackBar)
            root.addView(recycler)
        }
    }

    private inner class TabPagerAdapter : RecyclerView.Adapter<TabPagerAdapter.PageVH>() {
        override fun getItemCount(): Int = tabKeys.size
        override fun getItemViewType(position: Int): Int = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val holder = pageHolders[viewType] ?: TabPageHolder(viewType).also { pageHolders[viewType] = it }
            (holder.root.parent as? ViewGroup)?.removeView(holder.root)
            return PageVH(holder.root)
        }
        override fun onBindViewHolder(holder: PageVH, position: Int) {
            renderTab(position)
        }
        inner class PageVH(view: View) : RecyclerView.ViewHolder(view)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicPlaybackService.LocalBinder
            musicService = binder.getService()
            serviceBound = true
            musicService?.setIndependentVolume(store.volumePercent)
            musicService?.setAntiDuckMode(store.antiDuckEnabled)
            musicService?.setBassStrength(store.bassBoostStrength)
            musicService?.onTrackChangedListener = { track ->
                runOnUiThread {
                    syncCurrentTrackUi(track)
                    renderAllTabs()
                }
            }
            musicService?.onPlaylistChangedListener = { _, _, _ ->
                runOnUiThread {
                    refreshMoodButtonsUi()
                    renderTab(TAB_PLAYLISTS)
                }
            }
            musicService?.onPlayStateChangedListener = { isPlaying ->
                runOnUiThread { updatePlayPauseIcons(isPlaying) }
            }
            musicService?.currentTrack?.let { syncCurrentTrackUi(it) }
            updatePlayPauseIcons(musicService?.player?.isPlaying == true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            musicService = null
        }
    }

    private val pickFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                .onFailure {
                    runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                }
            store.addFolderUri(uri.toString())
            selectedFolderPath = null
            Toast.makeText(this, getString(R.string.scanning_folder), Toast.LENGTH_SHORT).show()
            reloadLibraryAsync(notifyOnDone = true)
            if (isSettingsOpen) renderSettingsContent()
        }
    }

    private val importLrcLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = lyricImportTargetTrack ?: currentTrack
        if (uri != null && target != null) {
            val text = LyricEngine.readUriText(this, uri)
            if (text.isNotBlank()) {
                store.saveLyric(target.id, text)
                if (isLyricEditorOpen && lyricEditorTrack?.id == target.id) {
                    lyricEditorInput.setText(text)
                }
                if (currentTrack?.id == target.id) {
                    applyLyricsToUi(text)
                }
                renderAllTabs()
                Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.restore_fail), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val exportBackupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) {
            val ok = LocalBackupManager.writeBackup(this, uri, store.exportAllToJson())
            Toast.makeText(this, getString(if (ok) R.string.backup_ok else R.string.backup_fail), Toast.LENGTH_SHORT).show()
        }
    }

    private val importBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val json = LocalBackupManager.readBackup(this, uri)
            if (!json.isNullOrBlank()) {
                runCatching {
                    store.importAllFromJson(json)
                    applyTheme()
                    musicService?.setIndependentVolume(store.volumePercent)
                    musicService?.setAntiDuckMode(store.antiDuckEnabled)
                    musicService?.setBassStrength(store.bassBoostStrength)
                    musicService?.applyPlayMode(store.playMode)
                    reloadLibraryAsync()
                    if (isSettingsOpen) renderSettingsContent()
                    Toast.makeText(this, getString(R.string.restore_ok), Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, getString(R.string.restore_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Fast 200ms UI lyric & progress sync
    private val fastSyncRunnable = object : Runnable {
        override fun run() {
            val player = musicService?.player
            if (player != null) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = if (player.duration > 0 && player.duration != C.TIME_UNSET) {
                    player.duration
                } else {
                    currentTrack?.durationMs ?: 0L
                }
                if (player.isPlaying && currentLyrics.isNotEmpty()) {
                    val idx = LyricEngine.findActiveIndex(currentLyrics, pos)
                    if (idx != currentActiveLyricIndex && idx in currentLyrics.indices) {
                        currentActiveLyricIndex = idx
                        lyrAdapter.updateActive(idx)
                        if (isLyricsPageOpen && System.currentTimeMillis() - lastManualLyricScrollMs > 3000L) {
                            centerLyricLine(idx, smooth = true)
                        }
                        val lineText = currentLyrics[idx].text
                        if (LyricOverlayService.isShowing && lineText.isNotEmpty()) {
                            runCatching {
                                startService(Intent(this@MainActivity, LyricOverlayService::class.java).apply {
                                    action = LyricOverlayService.ACTION_UPDATE_TEXT
                                    putExtra(LyricOverlayService.EXTRA_TEXT, lineText)
                                })
                            }
                        }
                    }
                }
                if (!userSeekingProgress && dur > 0L) {
                    npSeekBar.max = dur.toInt()
                    npSeekBar.progress = pos.coerceAtMost(dur).toInt()
                    npElapsed.text = formatTimeMs(pos)
                    npTotal.text = formatTimeMs(dur)
                    lyrMiniProgress.max = dur.toInt()
                    lyrMiniProgress.progress = pos.coerceAtMost(dur).toInt()
                }
            }
            handler.postDelayed(this, 200L)
        }
    }

    // 1-second listening stats ticker
    private val statsTickRunnable = object : Runnable {
        override fun run() {
            store.appOpenSeconds += 1
            if (musicService?.player?.isPlaying == true) {
                store.totalPlaySeconds += 1
            }
            if (isSettingsOpen) {
                settingsStatsPlayTv?.text = formatSeconds(store.totalPlaySeconds)
                settingsStatsOpenTv?.text = formatSeconds(store.appOpenSeconds)
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LocalStore(this)
        buildRootUi()
        applyTheme()
        requestNeededPermissions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isLyricEditorOpen -> closeLyricEditor()
                    isSettingsOpen -> closeSettingsPage()
                    isNowPlayingOpen && isLyricsPageOpen -> closeLyricsMode()
                    isNowPlayingOpen -> closeNowPlaying()
                    isSearchVisible && searchQuery.isNotEmpty() -> searchInput.setText("")
                    isSearchVisible -> {
                        isSearchVisible = false
                        searchBarContainer.visibility = View.GONE
                        searchRecycler.visibility = View.GONE
                        viewPager.visibility = View.VISIBLE
                    }
                    hasSubStateInTab(currentTabIndex) -> stepBackInTab(currentTabIndex)
                    else -> finish()
                }
            }
        })

        val svcIntent = Intent(this, MusicPlaybackService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svcIntent) else startService(svcIntent)
        bindService(svcIntent, serviceConnection, BIND_AUTO_CREATE)

        reloadLibraryAsync()
        handler.post(fastSyncRunnable)
        handler.post(statsTickRunnable)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) reloadLibraryAsync()
    }

    private fun theme(): ThemePreset = MusicThemes.PRESETS.getOrElse(store.themeIndex) { MusicThemes.PRESETS.first() }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun scaledSp(base: Float): Float = when (store.sizeScaleMode) {
        0 -> base * 0.90f
        2 -> base * 1.15f
        else -> base
    }

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeWidthDp: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0 && strokeWidthDp > 0) setStroke(dp(strokeWidthDp), strokeColor)
        }
    }

    private fun topRoundedBg(color: Int, radiusDp: Int): GradientDrawable {
        val r = dp(radiusDp).toFloat()
        return GradientDrawable().apply {
            setColor(color)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    private fun buildRootUi() {
        rootFrame = FrameLayout(this)

        buildLibraryScreen()
        buildNowPlayingScreen()
        buildLyricEditorScreen()
        buildSettingsScreen()

        indexBubble = TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            visibility = View.GONE
            elevation = dp(8).toFloat()
        }

        rootFrame.addView(libraryScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootFrame.addView(playerScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootFrame.addView(lyricEditorScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootFrame.addView(settingsScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootFrame.addView(indexBubble, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))

        playerScreen.visibility = View.GONE
        lyricEditorScreen.visibility = View.GONE
        settingsScreen.visibility = View.GONE
        setContentView(rootFrame)
    }

    private fun buildLibraryScreen() {
        libraryScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top Bar
        libraryTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(8))
        }
        val logoIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) }
            clipToOutline = true
            background = roundedBg(Color.TRANSPARENT, 10)
        }
        val appTitle = TextView(this).apply {
            text = getString(R.string.app_name)
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(19f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchIcon = topIconBtn(R.drawable.ic_search) {
            isSearchVisible = !isSearchVisible
            searchBarContainer.visibility = if (isSearchVisible) View.VISIBLE else View.GONE
            if (!isSearchVisible) {
                searchInput.setText("")
                searchRecycler.visibility = View.GONE
                viewPager.visibility = View.VISIBLE
            } else {
                searchInput.requestFocus()
            }
        }
        val sortIcon = topIconBtn(R.drawable.ic_sort) { showSortDialog() }
        val settingsIcon = topIconBtn(R.drawable.ic_settings) { openSettingsPage() }

        libraryTopBar.addView(logoIcon)
        libraryTopBar.addView(appTitle)
        libraryTopBar.addView(searchIcon)
        libraryTopBar.addView(sortIcon)
        libraryTopBar.addView(settingsIcon)
        libraryScreen.addView(libraryTopBar)

        // Expandable Search Bar
        searchBarContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(2), dp(16), dp(8))
            visibility = View.GONE
        }
        searchInput = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    updateSearchOverlay()
                }
            })
        }
        searchBarContainer.addView(searchInput)
        libraryScreen.addView(searchBarContainer)

        // Horizontal 5-Pill Tab Bar (歌曲 | 歌单 | 文件夹 | 艺术家 | 专辑)
        tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(12), dp(4), dp(12), dp(6))
        }
        pillTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabScroll.addView(pillTabRow)
        libraryScreen.addView(tabScroll)

        // Middle Area: ViewPager2 (real finger-following horizontal scrolling!) + Search Overlay + A-Z Sidebar
        val midRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val pagerContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        for (i in tabKeys.indices) {
            pageHolders[i] = TabPageHolder(i)
        }

        viewPager = ViewPager2(this).apply {
            orientation = ViewPager2.ORIENTATION_HORIZONTAL
            offscreenPageLimit = 4
            adapter = TabPagerAdapter()
            setCurrentItem(currentTabIndex, false)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    currentTabIndex = position
                    updateTabPillsVisual()
                    scrollTabIntoView(position)
                }
            })
        }

        searchAdapter = LibraryAdapter(
            context = this,
            onFolderClick = {},
            onPlaylistClick = {},
            onPlaylistMenuClick = {},
            onArtistClick = {},
            onAlbumClick = {},
            onTrackClick = { track, queueIdx ->
                if (searchRenderedQueue.isNotEmpty() && queueIdx in searchRenderedQueue.indices) {
                    musicService?.playQueue(searchRenderedQueue, queueIdx)
                    syncCurrentTrackUi(track)
                    updateSearchOverlay()
                }
            },
            onTrackMenuClick = { track -> showTrackQuickTagDialog(track) }
        )
        searchRecycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = searchAdapter
            setPadding(dp(10), dp(2), dp(4), dp(12))
            clipToPadding = false
            itemAnimator = null
            visibility = View.GONE
        }

        pagerContainer.addView(viewPager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pagerContainer.addView(searchRecycler, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Draggable Right-Side A-Z Index Bar
        indexSidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(6), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        PinyinIndexer.LETTERS.forEach { ch ->
            indexSidebar.addView(TextView(this).apply {
                text = ch
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            })
        }
        setupDraggableIndexBar()

        midRow.addView(pagerContainer)
        midRow.addView(indexSidebar)
        libraryScreen.addView(midRow)

        // Floating Bottom Mini-Player Bar
        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(68)).apply {
                setMargins(dp(10), dp(4), dp(10), dp(10))
            }
            elevation = dp(4).toFloat()
            setOnClickListener { openNowPlaying() }
        }
        miniCover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) }
            clipToOutline = true
            background = roundedBg(Color.GRAY, 10)
        }
        val miniTextBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        miniTitle = TextView(this).apply {
            text = getString(R.string.ready_to_play)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
        }
        miniArtist = TextView(this).apply {
            text = getString(R.string.app_name)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
        }
        miniTextBox.addView(miniTitle)
        miniTextBox.addView(miniArtist)

        miniPlayBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_play_arrow)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { togglePlayPauseAction() }
        }
        miniNextBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_skip_next)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener {
                if (musicService?.queue?.isNotEmpty() == true) {
                    musicService?.player?.seekToNextMediaItem()
                }
            }
        }

        miniBar.addView(miniCover)
        miniBar.addView(miniTextBox)
        miniBar.addView(miniPlayBtn)
        miniBar.addView(miniNextBtn)
        libraryScreen.addView(miniBar)
    }

    private fun setupDraggableIndexBar() {
        var lastLetter = ""
        indexSidebar.setOnTouchListener { v, event ->
            val h = v.height
            if (h <= 0) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    val ratio = (event.y / h.toFloat()).coerceIn(0f, 0.9999f)
                    val idx = (ratio * PinyinIndexer.LETTERS.size).toInt().coerceIn(0, PinyinIndexer.LETTERS.lastIndex)
                    val letter = PinyinIndexer.LETTERS[idx]
                    indexBubble.text = letter
                    indexBubble.background = roundedBg(theme().accent, 32)
                    indexBubble.visibility = View.VISIBLE
                    if (letter != lastLetter) {
                        lastLetter = letter
                        if (searchQuery.isNotEmpty()) {
                            val target = searchAdapter.findPositionForLetter(letter)
                            if (target >= 0) (searchRecycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
                        } else {
                            val page = pageHolders[currentTabIndex]
                            if (page != null) {
                                val target = page.adapter.findPositionForLetter(letter)
                                if (target >= 0) page.gridManager.scrollToPositionWithOffset(target, 0)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lastLetter = ""
                    indexBubble.visibility = View.GONE
                    true
                }
                else -> false
            }
        }
    }

    private fun hasSubStateInTab(tabIndex: Int): Boolean = when (tabIndex) {
        TAB_PLAYLISTS -> selectedPlaylistId != null
        TAB_FOLDERS -> !selectedFolderPath.isNullOrEmpty()
        TAB_ARTISTS -> selectedArtist != null
        TAB_ALBUMS -> selectedAlbum != null
        else -> false
    }

    private fun stepBackInTab(tabIndex: Int) {
        when (tabIndex) {
            TAB_PLAYLISTS -> {
                selectedPlaylistId = null
                selectedPlaylistIsCustom = false
                renderTab(TAB_PLAYLISTS)
            }
            TAB_FOLDERS -> {
                val cur = selectedFolderPath
                if (store.folderViewMode == 0 && cur != null && cur.contains('/')) {
                    selectedFolderPath = cur.substringBeforeLast('/')
                } else {
                    selectedFolderPath = null
                }
                renderTab(TAB_FOLDERS)
            }
            TAB_ARTISTS -> {
                selectedArtist = null
                renderTab(TAB_ARTISTS)
            }
            TAB_ALBUMS -> {
                selectedAlbum = null
                renderTab(TAB_ALBUMS)
            }
        }
    }

    private fun buildNowPlayingScreen() {
        playerScreen = FrameLayout(this)

        // --- Mode 1: Cover Art Now Playing ---
        npArtMode = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(22))
        }

        val topNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        }
        val downBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { closeNowPlaying() }
        }
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        npLyricPillBtn = TextView(this).apply {
            text = getString(R.string.btn_lyric)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { openLyricsMode() }
        }
        npDesktopLyricBtn = TextView(this).apply {
            text = "🎵 ${getString(R.string.tile_label)}"
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
            setOnClickListener { toggleDesktopLyric() }
        }
        val moreBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { showNowPlayingMoreMenu() }
        }
        topNav.addView(downBtn)
        topNav.addView(spacer)
        topNav.addView(npLyricPillBtn)
        topNav.addView(npDesktopLyricBtn)
        topNav.addView(moreBtn)
        npArtMode.addView(topNav)

        npCoverCard = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                setMargins(dp(10), dp(10), dp(10), dp(14))
            }
            clipToOutline = true
            background = roundedBg(0xFF0A3264.toInt(), 24)
            setOnClickListener { openLyricsMode() }
        }
        npCoverImg = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        npCoverCard.addView(npCoverImg)
        npArtMode.addView(npCoverCard)

        val infoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        npTitle = TextView(this).apply {
            text = getString(R.string.ready_to_play)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(22f))
        }
        npArtist = TextView(this).apply {
            text = getString(R.string.app_name)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(npTitle)
        titleCol.addView(npArtist)

        npHeartTopBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_heart_outline)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener { handleTagClick(PlaylistTag.LIKE) }
        }
        infoRow.addView(titleCol)
        infoRow.addView(npHeartTopBtn)
        npArtMode.addView(infoRow)

        npMoodRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(10))
        }
        npMoodButtons.clear()
        PlaylistTag.values().forEach { tag ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                }
                addView(TextView(this@MainActivity).apply {
                    text = tag.icon
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    gravity = Gravity.CENTER
                })
                setOnClickListener { handleTagClick(tag) }
            }
            npMoodButtons[tag] = chip
            npMoodRow.addView(chip)
        }
        npArtMode.addView(npMoodRow)

        npSeekBar = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) npElapsed.text = formatTimeMs(progress.toLong())
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) { userSeekingProgress = true }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    userSeekingProgress = false
                    musicService?.player?.seekTo((seekBar?.progress ?: 0).toLong())
                }
            })
        }
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), dp(12))
        }
        npElapsed = TextView(this).apply {
            text = "0:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        npTotal = TextView(this).apply {
            text = "0:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            gravity = Gravity.END
        }
        timeRow.addView(npElapsed)
        timeRow.addView(npTotal)
        npArtMode.addView(npSeekBar)
        npArtMode.addView(timeRow)

        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(18))
        }
        val prevBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_skip_prev)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(18) }
            setOnClickListener {
                if (musicService?.queue?.isNotEmpty() == true) musicService?.player?.seekToPreviousMediaItem()
            }
        }
        npPlayBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_play_arrow)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(76))
            setOnClickListener { togglePlayPauseAction() }
        }
        val nextBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_skip_next)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginStart = dp(18) }
            setOnClickListener {
                if (musicService?.queue?.isNotEmpty() == true) musicService?.player?.seekToNextMediaItem()
            }
        }
        ctrlRow.addView(prevBtn)
        ctrlRow.addView(npPlayBtn)
        ctrlRow.addView(nextBtn)
        npArtMode.addView(ctrlRow)

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val eqBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_eq)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener { showEqualizerDialog() }
        }
        val volPill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(8), 0, dp(8), 0)
            }
            tag = "VOL_PILL"
        }
        npVolumeLabel = TextView(this).apply {
            text = getString(R.string.volume_format, store.volumePercent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(11f))
            gravity = Gravity.CENTER
        }
        npVolumeSeek = SeekBar(this).apply {
            max = 200
            progress = store.volumePercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    store.volumePercent = progress
                    npVolumeLabel.text = getString(R.string.volume_format, progress)
                    musicService?.setIndependentVolume(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        volPill.addView(npVolumeLabel)
        volPill.addView(npVolumeSeek)

        npModeBtn = ImageView(this).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener {
                val nextMode = (store.playMode + 1) % 3
                musicService?.applyPlayMode(nextMode)
                updatePlayModeIcon()
                val label = when (nextMode) {
                    1 -> getString(R.string.mode_repeat_one)
                    2 -> getString(R.string.mode_shuffle)
                    else -> getString(R.string.mode_repeat_all)
                }
                Toast.makeText(this@MainActivity, label, Toast.LENGTH_SHORT).show()
            }
        }
        updatePlayModeIcon()

        bottomRow.addView(eqBtn)
        bottomRow.addView(volPill)
        bottomRow.addView(npModeBtn)
        npArtMode.addView(bottomRow)

        // --- Mode 2: Full-Screen Scrollable Lyrics Page ---
        npLyricsMode = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val lyrTopMini = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            setOnClickListener { closeLyricsMode() }
        }
        lyrMiniCover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(14) }
            background = roundedBg(Color.GRAY, 12)
        }
        val lyrInfoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        lyrMiniTitle = TextView(this).apply {
            text = getString(R.string.ready_to_play)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(16.5f))
        }
        lyrMiniArtist = TextView(this).apply {
            text = getString(R.string.app_name)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
            setPadding(0, dp(2), 0, dp(6))
        }
        lyrMiniProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4))
        }
        lyrInfoCol.addView(lyrMiniTitle)
        lyrInfoCol.addView(lyrMiniArtist)
        lyrInfoCol.addView(lyrMiniProgress)

        lyrMiniPlayBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_play_arrow)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(8) }
            setOnClickListener { togglePlayPauseAction() }
        }
        lyrTopMini.addView(lyrMiniCover)
        lyrTopMini.addView(lyrInfoCol)
        lyrTopMini.addView(lyrMiniPlayBtn)
        npLyricsMode.addView(lyrTopMini)

        lyrCardSurface = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val lyrChevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(26)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setOnClickListener { closeLyricsMode() }
        }
        val lyrHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(8))
        }
        lyrHeaderTitle = TextView(this).apply {
            text = getString(R.string.btn_lyric)
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(21f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        lyrEditBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_edit)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener {
                currentTrack?.let { openLyricEditor(it) }
                    ?: Toast.makeText(this@MainActivity, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            }
        }
        lyrMoreBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { showLyricsMoreMenu() }
        }
        lyrHeaderRow.addView(lyrHeaderTitle)
        lyrHeaderRow.addView(lyrEditBtn)
        lyrHeaderRow.addView(lyrMoreBtn)

        // Instant click-to-center & seek (0ms delay!)
        lyrAdapter = LyricListAdapter(this) { idx, line ->
            lastManualLyricScrollMs = 0L
            currentActiveLyricIndex = idx
            lyrAdapter.updateActive(idx)
            centerLyricLine(idx, smooth = true)
            if (line.timeMs >= 0L) {
                musicService?.player?.seekTo(line.timeMs)
                npSeekBar.progress = line.timeMs.toInt().coerceAtMost(npSeekBar.max)
                npElapsed.text = formatTimeMs(line.timeMs)
                lyrMiniProgress.progress = line.timeMs.toInt().coerceAtMost(lyrMiniProgress.max)
            }
            if (LyricOverlayService.isShowing && line.text.isNotEmpty()) {
                runCatching {
                    startService(Intent(this@MainActivity, LyricOverlayService::class.java).apply {
                        action = LyricOverlayService.ACTION_UPDATE_TEXT
                        putExtra(LyricOverlayService.EXTRA_TEXT, line.text)
                    })
                }
            }
        }
        lyrLayoutManager = LinearLayoutManager(this)
        lyrRecycler = RecyclerView(this).apply {
            layoutManager = lyrLayoutManager
            adapter = lyrAdapter
            clipToPadding = false
            itemAnimator = null
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val newH = bottom - top
                val oldH = oldBottom - oldTop
                if (newH > 0 && newH != oldH) {
                    val pad = (newH * 0.38f).toInt()
                    if (v.paddingTop != pad) {
                        v.setPadding(0, pad, 0, pad)
                    }
                }
            }
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        lastManualLyricScrollMs = System.currentTimeMillis()
                    }
                }
            })
        }

        lyrEmptyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        lyrCardSurface.addView(lyrChevron)
        lyrCardSurface.addView(lyrHeaderRow)
        lyrCardSurface.addView(lyrRecycler)
        lyrCardSurface.addView(lyrEmptyBox)
        npLyricsMode.addView(lyrCardSurface)

        playerScreen.addView(npArtMode, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playerScreen.addView(npLyricsMode, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun centerLyricLine(index: Int, smooth: Boolean) {
        if (index !in currentLyrics.indices) return
        val h = lyrRecycler.height
        if (h <= 0) {
            lyrRecycler.post { centerLyricLine(index, smooth = false) }
            return
        }
        if (!smooth) {
            val targetOffset = (h / 2) - lyrRecycler.paddingTop - dp(26)
            lyrLayoutManager.scrollToPositionWithOffset(index, targetOffset)
            return
        }
        val scroller = object : LinearSmoothScroller(this) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                boxStart: Int,
                boxEnd: Int,
                snapPreference: Int
            ): Int {
                return (boxStart + (boxEnd - boxStart) / 2) - (viewStart + (viewEnd - viewStart) / 2)
            }

            override fun calculateSpeedPerPixel(displayMetrics: DisplayMetrics): Float {
                return 32f / displayMetrics.densityDpi
            }
        }
        scroller.targetPosition = index
        lyrLayoutManager.startSmoothScroll(scroller)
    }

    // Dedicated Full-Screen Scrollable Lyric Editor (fixes non-scrolling AlertDialog EditText!)
    private fun buildLyricEditorScreen() {
        lyricEditorScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(12), dp(10))
            tag = "LYRIC_EDITOR_TOP"
        }
        val backBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { closeLyricEditor() }
        }
        lyricEditorTitle = TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(16.5f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(6)
            }
        }
        val importBtn = TextView(this).apply {
            text = getString(R.string.import_lrc_btn)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
            tag = "LYRIC_EDITOR_IMPORT"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                lyricImportTargetTrack = lyricEditorTrack
                importLrcLauncher.launch(arrayOf("*/*"))
            }
        }
        val saveBtn = TextView(this).apply {
            text = getString(R.string.save)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
            tag = "LYRIC_EDITOR_SAVE"
            setOnClickListener {
                val tr = lyricEditorTrack ?: return@setOnClickListener
                val raw = lyricEditorInput.text.toString()
                store.saveLyric(tr.id, raw)
                if (currentTrack?.id == tr.id) {
                    applyLyricsToUi(raw)
                }
                renderAllTabs()
                Toast.makeText(this@MainActivity, getString(R.string.saved), Toast.LENGTH_SHORT).show()
                closeLyricEditor()
            }
        }
        topBar.addView(backBtn)
        topBar.addView(lyricEditorTitle)
        topBar.addView(importBtn)
        topBar.addView(saveBtn)
        lyricEditorScreen.addView(topBar)

        val editorScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(16), dp(6), dp(16), dp(24))
            clipToPadding = false
        }
        lyricEditorInput = EditText(this).apply {
            hint = "[00:00.00] LRC..."
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            isVerticalScrollBarEnabled = false
            setLineSpacing(dp(4).toFloat(), 1.0f)
            setPadding(dp(14), dp(14), dp(14), dp(48))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(15f))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        editorScroll.addView(lyricEditorInput)
        lyricEditorScreen.addView(editorScroll)
    }

    private fun openLyricEditor(track: Track) {
        val t = theme()
        lyricEditorTrack = track
        isLyricEditorOpen = true
        lyricEditorScreen.setBackgroundColor(t.pageBg)
        val topBar = lyricEditorScreen.findViewWithTag<LinearLayout>("LYRIC_EDITOR_TOP")
        (topBar?.getChildAt(0) as? ImageView)?.setColorFilter(t.textPrimary)
        lyricEditorTitle.text = track.title
        lyricEditorTitle.setTextColor(t.textPrimary)
        val importBtn = lyricEditorScreen.findViewWithTag<TextView>("LYRIC_EDITOR_IMPORT")
        importBtn?.setTextColor(t.textPrimary)
        importBtn?.background = roundedBg(if (t.isDark) 0x33FFFFFF else 0xFFFFFFFF.toInt(), 16)
        val saveBtn = lyricEditorScreen.findViewWithTag<TextView>("LYRIC_EDITOR_SAVE")
        saveBtn?.background = roundedBg(t.accent, 16)

        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        lyricEditorInput.background = roundedBg(cardBg, 16)
        lyricEditorInput.setTextColor(t.textPrimary)
        lyricEditorInput.setHintTextColor(t.textSecondary)
        lyricEditorInput.setText(store.getLyric(track.id))

        lyricEditorScreen.visibility = View.VISIBLE
        playerScreen.visibility = View.GONE
        libraryScreen.visibility = View.GONE
        settingsScreen.visibility = View.GONE
    }

    private fun closeLyricEditor() {
        isLyricEditorOpen = false
        lyricEditorScreen.visibility = View.GONE
        if (isNowPlayingOpen) {
            playerScreen.visibility = View.VISIBLE
        } else {
            libraryScreen.visibility = View.VISIBLE
        }
    }

    private fun buildSettingsScreen() {
        settingsScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(16), dp(10))
            tag = "SETTINGS_TOP_BAR"
        }
        val backBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { closeSettingsPage() }
        }
        val titleTv = TextView(this).apply {
            text = getString(R.string.settings_title)
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(20f))
            setPadding(dp(8), 0, 0, 0)
        }
        topBar.addView(backBtn)
        topBar.addView(titleTv)
        settingsScreen.addView(topBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        settingsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(32))
        }
        scroll.addView(settingsContent)
        settingsScreen.addView(scroll)
    }

    private fun openSettingsPage() {
        isSettingsOpen = true
        renderSettingsContent()
        settingsScreen.visibility = View.VISIBLE
        libraryScreen.visibility = View.GONE
        playerScreen.visibility = View.GONE
        lyricEditorScreen.visibility = View.GONE
    }

    private fun closeSettingsPage() {
        isSettingsOpen = false
        settingsScreen.visibility = View.GONE
        if (isNowPlayingOpen) {
            playerScreen.visibility = View.VISIBLE
        } else {
            libraryScreen.visibility = View.VISIBLE
        }
    }

    private fun renderSettingsContent() {
        val t = theme()
        settingsScreen.setBackgroundColor(t.pageBg)
        val topBar = settingsScreen.findViewWithTag<LinearLayout>("SETTINGS_TOP_BAR")
        if (topBar != null) {
            (topBar.getChildAt(0) as? ImageView)?.setColorFilter(t.textPrimary)
            (topBar.getChildAt(1) as? TextView)?.setTextColor(t.textPrimary)
        }
        settingsContent.removeAllViews()
        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        val dividerColor = if (t.isDark) 0x22FFFFFF else 0x14000000

        // Card 1: Listening Stats
        val statsCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = roundedBg(cardBg, 18)
            elevation = dp(1).toFloat()
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }
        fun statCol(label: String, value: String): Pair<LinearLayout, TextView> {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valTv = TextView(this).apply {
                text = value
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(t.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(19f))
            }
            val lblTv = TextView(this).apply {
                text = label
                setTextColor(t.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
                setPadding(0, dp(3), 0, 0)
            }
            col.addView(valTv)
            col.addView(lblTv)
            return col to valTv
        }
        val (c1, v1) = statCol(getString(R.string.stat_play_label), formatSeconds(store.totalPlaySeconds))
        val (c2, v2) = statCol(getString(R.string.stat_open_label), formatSeconds(store.appOpenSeconds))
        settingsStatsPlayTv = v1
        settingsStatsOpenTv = v2
        statsCard.addView(c1)
        statsCard.addView(View(this).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(36)).apply { gravity = Gravity.CENTER_VERTICAL }
        })
        statsCard.addView(c2)
        settingsContent.addView(statsCard)

        fun sectionTitle(text: String) {
            settingsContent.addView(TextView(this).apply {
                this.text = text
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(t.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
                setPadding(dp(6), dp(6), dp(6), dp(6))
            })
        }

        fun makeCard(): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(cardBg, 18)
                elevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(14)
                }
            }
        }

        fun addDivider(card: LinearLayout) {
            card.addView(View(this).apply {
                setBackgroundColor(dividerColor)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    setMargins(dp(16), 0, dp(16), 0)
                }
            })
        }

        fun addSwitchRow(card: LinearLayout, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(13), dp(14), dp(13))
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
            }
            col.addView(TextView(this).apply {
                text = title
                setTextColor(t.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
            })
            col.addView(TextView(this).apply {
                text = subtitle
                setTextColor(t.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(11.5f))
                setPadding(0, dp(2), 0, 0)
            })
            val sw = Switch(this).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
            }
            row.addView(col)
            row.addView(sw)
            row.setOnClickListener { sw.toggle() }
            card.addView(row)
        }

        fun addClickRow(card: LinearLayout, title: String, subtitle: String, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(13), dp(12), dp(13))
                setOnClickListener { onClick() }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = title
                setTextColor(t.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
            })
            col.addView(TextView(this).apply {
                text = subtitle
                setTextColor(t.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(11.5f))
                setPadding(0, dp(2), 0, 0)
            })
            val arrow = ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(t.textSecondary)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            }
            row.addView(col)
            row.addView(arrow)
            card.addView(row)
        }

        // Section: Playback & Audio
        sectionTitle(getString(R.string.sec_playback))
        val playbackCard = makeCard()
        addSwitchRow(
            playbackCard,
            getString(R.string.anti_duck_label),
            getString(R.string.anti_duck_sub),
            store.antiDuckEnabled
        ) { checked ->
            store.antiDuckEnabled = checked
            musicService?.setAntiDuckMode(checked)
        }
        addDivider(playbackCard)
        addClickRow(playbackCard, getString(R.string.btn_eq), getString(R.string.eq_sub)) { showEqualizerDialog() }
        addDivider(playbackCard)
        addClickRow(playbackCard, getString(R.string.btn_timer), getString(R.string.timer_sub)) { showSleepTimerDialog() }
        settingsContent.addView(playbackCard)

        // Section: Library & Scan
        sectionTitle(getString(R.string.sec_library))
        val libCard = makeCard()
        addSwitchRow(
            libCard,
            getString(R.string.auto_scan_label),
            getString(R.string.auto_scan_sub),
            store.autoScanEnabled
        ) { checked ->
            store.autoScanEnabled = checked
            selectedFolderPath = null
            reloadLibraryAsync()
        }
        addDivider(libCard)
        val folderCnt = store.getImportedFolders().size
        addClickRow(
            libCard,
            getString(R.string.manage_folders),
            getString(R.string.imported_folders_count, folderCnt)
        ) { showManageFoldersDialog() }
        addDivider(libCard)
        val modeDesc = getString(if (store.folderViewMode == 0) R.string.folder_mode_tree else R.string.folder_mode_flat)
        addClickRow(
            libCard,
            getString(R.string.folder_view_mode_label),
            modeDesc
        ) {
            toggleFolderViewMode()
            renderSettingsContent()
        }
        settingsContent.addView(libCard)

        // Section: Appearance & Shortcuts
        sectionTitle(getString(R.string.sec_appearance))
        val uiCard = makeCard()
        addClickRow(uiCard, getString(R.string.tile_label), getString(R.string.desktop_lyric_sub)) { toggleDesktopLyric() }
        addDivider(uiCard)
        addClickRow(uiCard, getString(R.string.add_qs_tile), getString(R.string.qs_tile_sub)) { requestAddQuickSettingsTile() }
        addDivider(uiCard)
        addClickRow(uiCard, getString(R.string.btn_theme), getString(t.nameResId)) { showThemeDialog() }
        addDivider(uiCard)
        addClickRow(uiCard, getString(R.string.btn_language), getString(R.string.language_sub)) { showLanguageDialog() }
        settingsContent.addView(uiCard)

        // Section: Data & Backup
        sectionTitle(getString(R.string.sec_data))
        val dataCard = makeCard()
        addClickRow(dataCard, getString(R.string.btn_backup), getString(R.string.backup_sub)) { showBackupDialog() }
        settingsContent.addView(dataCard)
    }

    private fun showManageFoldersDialog() {
        val folders = store.getImportedFolders()
        val items = mutableListOf("+ ${getString(R.string.btn_import_folder)}")
        folders.forEach { u ->
            val label = extractTreeDisplayPath(Uri.parse(u))
            items.add("🗑 $label")
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.manage_folders))
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    pickFolderLauncher.launch(null)
                } else {
                    val target = folders[which - 1]
                    store.removeFolderUri(target)
                    selectedFolderPath = null
                    reloadLibraryAsync()
                    if (isSettingsOpen) renderSettingsContent()
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun toggleFolderViewMode() {
        store.folderViewMode = if (store.folderViewMode == 0) 1 else 0
        selectedFolderPath = null
        renderTab(TAB_FOLDERS)
        val msg = getString(if (store.folderViewMode == 0) R.string.folder_mode_tree else R.string.folder_mode_flat)
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun topIconBtn(resId: Int, onClick: () -> Unit): ImageView {
        return ImageView(this).apply {
            setImageResource(resId)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { onClick() }
        }
    }

    private fun togglePlayPauseAction() {
        val p = musicService?.player ?: return
        if (p.isPlaying) {
            p.pause()
        } else if (currentTrack != null) {
            p.play()
        } else {
            Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleTagClick(tag: PlaylistTag) {
        val svc = musicService
        if (svc?.currentTrack == null) {
            Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            return
        }
        svc.toggleTagFromService(tag)
        refreshMoodButtonsUi()
    }

    private fun refreshMoodButtonsUi() {
        val t = theme()
        val trackId = currentTrack?.id
        val liked = trackId != null && store.isInPlaylist(PlaylistTag.LIKE, trackId)
        npHeartTopBtn.setImageResource(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        if (!liked) npHeartTopBtn.setColorFilter(t.textPrimary) else npHeartTopBtn.clearColorFilter()

        npMoodButtons.forEach { (tag, chip) ->
            val active = trackId != null && store.isInPlaylist(tag, trackId)
            if (active) {
                chip.background = roundedBg(t.accent, 18)
                chip.alpha = 1.0f
            } else {
                val inactiveBg = if (t.isDark) 0x26FFFFFF else 0x55FFFFFF
                chip.background = roundedBg(inactiveBg, 18, 0x33000000, 1)
                chip.alpha = 0.78f
            }
        }
    }

    private fun openNowPlaying() {
        isNowPlayingOpen = true
        isLyricsPageOpen = false
        npArtMode.visibility = View.VISIBLE
        npLyricsMode.visibility = View.GONE
        playerScreen.visibility = View.VISIBLE
        libraryScreen.visibility = View.GONE
        settingsScreen.visibility = View.GONE
        lyricEditorScreen.visibility = View.GONE
        refreshMoodButtonsUi()
    }

    private fun closeNowPlaying() {
        isNowPlayingOpen = false
        isLyricsPageOpen = false
        playerScreen.visibility = View.GONE
        libraryScreen.visibility = View.VISIBLE
    }

    private fun openLyricsMode() {
        isLyricsPageOpen = true
        npArtMode.visibility = View.GONE
        npLyricsMode.visibility = View.VISIBLE
        currentTrack?.let { resolveAndApplyLyricsAsync(it) }
        renderLyricsEmptyBox()
        if (currentActiveLyricIndex in currentLyrics.indices) {
            lyrRecycler.post { centerLyricLine(currentActiveLyricIndex, smooth = false) }
        }
    }

    private fun closeLyricsMode() {
        isLyricsPageOpen = false
        npLyricsMode.visibility = View.GONE
        npArtMode.visibility = View.VISIBLE
    }

    private fun syncCurrentTrackUi(track: Track) {
        currentTrack = track
        miniTitle.text = track.title
        miniArtist.text = track.artist
        npTitle.text = track.title
        npArtist.text = track.artist
        lyrMiniTitle.text = track.title
        lyrMiniArtist.text = track.artist

        if (track.durationMs > 0L) {
            npTotal.text = formatTimeMs(track.durationMs)
            npSeekBar.max = track.durationMs.toInt()
            lyrMiniProgress.max = track.durationMs.toInt()
        } else {
            bgExecutor.execute {
                val dur = AlbumArtLoader.getDurationMs(this, track.uriString)
                if (dur > 0L) {
                    runOnUiThread {
                        if (currentTrack?.id == track.id) {
                            npTotal.text = formatTimeMs(dur)
                            npSeekBar.max = dur.toInt()
                            lyrMiniProgress.max = dur.toInt()
                        }
                    }
                }
            }
        }

        AlbumArtLoader.loadAsync(this, track.uriString, theme()) { bmp ->
            if (currentTrack?.id == track.id) {
                miniCover.setImageBitmap(bmp)
                npCoverImg.setImageBitmap(bmp)
                lyrMiniCover.setImageBitmap(bmp)
            }
        }

        resolveAndApplyLyricsAsync(track)
        refreshMoodButtonsUi()
    }

    private fun resolveAndApplyLyricsAsync(track: Track) {
        val quick = store.getLyric(track.id)
        if (quick.isNotBlank()) {
            applyLyricsToUi(quick)
            return
        }
        applyLyricsToUi("")
        bgExecutor.execute {
            val found = LyricEngine.resolveLyrics(this, track, store)
            if (found.isNotBlank()) {
                runOnUiThread {
                    if (currentTrack?.id == track.id) {
                        applyLyricsToUi(found)
                        renderTab(TAB_PLAYLISTS)
                    }
                }
            }
        }
    }

    private fun applyLyricsToUi(raw: String) {
        currentLyrics = LyricEngine.parseDisplayLines(raw)
        val pos = musicService?.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        currentActiveLyricIndex = LyricEngine.findActiveIndex(currentLyrics, pos)
        lyrAdapter.submit(currentLyrics, currentActiveLyricIndex, theme(), store.sizeScaleMode)
        if (currentLyrics.isEmpty()) {
            lyrRecycler.visibility = View.GONE
            lyrEmptyBox.visibility = View.VISIBLE
            renderLyricsEmptyBox()
        } else {
            lyrRecycler.visibility = View.VISIBLE
            lyrEmptyBox.visibility = View.GONE
            if (isLyricsPageOpen && currentActiveLyricIndex in currentLyrics.indices) {
                lyrRecycler.post { centerLyricLine(currentActiveLyricIndex, smooth = false) }
            }
        }
    }

    private fun renderLyricsEmptyBox() {
        val t = theme()
        lyrEmptyBox.removeAllViews()
        lyrEmptyBox.addView(TextView(this).apply {
            text = getString(R.string.no_lyric_hint)
            setTextColor(t.textSecondary)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(15f))
            setPadding(dp(16), 0, dp(16), dp(20))
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val editPill = TextView(this).apply {
            text = "✏️ ${getString(R.string.edit_lyric_btn)}"
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(t.accent, 20)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
            setOnClickListener { currentTrack?.let { openLyricEditor(it) } }
        }
        val importPill = TextView(this).apply {
            text = "📂 ${getString(R.string.import_lrc_btn)}"
            setTextColor(t.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(if (t.isDark) 0x33FFFFFF else 0xFFFFFFFF.toInt(), 20)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener {
                lyricImportTargetTrack = currentTrack
                importLrcLauncher.launch(arrayOf("*/*"))
            }
        }
        btnRow.addView(editPill)
        btnRow.addView(importPill)
        lyrEmptyBox.addView(btnRow)
    }

    private fun showLyricsMoreMenu() {
        val track = currentTrack ?: return
        val items = arrayOf(
            "✏️ ${getString(R.string.edit_lyric_btn)}",
            "📂 ${getString(R.string.import_lrc_btn)}",
            "🎵 ${getString(R.string.tile_label)}"
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openLyricEditor(track)
                    1 -> {
                        lyricImportTargetTrack = track
                        importLrcLauncher.launch(arrayOf("*/*"))
                    }
                    2 -> toggleDesktopLyric()
                }
            }
            .show()
    }

    private fun updatePlayPauseIcons(isPlaying: Boolean) {
        val res = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
        miniPlayBtn.setImageResource(res)
        npPlayBtn.setImageResource(res)
        lyrMiniPlayBtn.setImageResource(res)
    }

    private fun updatePlayModeIcon() {
        val res = when (store.playMode) {
            1 -> R.drawable.ic_repeat_one
            2 -> R.drawable.ic_shuffle
            else -> R.drawable.ic_repeat
        }
        npModeBtn.setImageResource(res)
        npModeBtn.setColorFilter(theme().textPrimary)
    }

    private fun applyTheme() {
        val t = theme()
        libraryScreen.setBackgroundColor(t.pageBg)

        val npBg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(t.playerBgTop, t.playerBgBottom)
        )
        playerScreen.background = npBg

        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        searchInput.background = roundedBg(cardBg, 22)
        searchInput.setTextColor(t.textPrimary)
        searchInput.setHintTextColor(t.textSecondary)

        for (i in 0 until libraryTopBar.childCount) {
            val child = libraryTopBar.getChildAt(i)
            if (child is TextView) child.setTextColor(t.textPrimary)
            if (child is ImageView && i >= 2) child.setColorFilter(t.textPrimary)
        }

        for (i in 0 until indexSidebar.childCount) {
            (indexSidebar.getChildAt(i) as? TextView)?.setTextColor(t.textSecondary)
        }

        miniBar.background = roundedBg(t.miniBarBg, 22)
        miniTitle.setTextColor(t.textPrimary)
        miniArtist.setTextColor(t.textSecondary)
        miniPlayBtn.setColorFilter(t.textPrimary)
        miniNextBtn.setColorFilter(t.textPrimary)

        npTitle.setTextColor(t.textPrimary)
        npArtist.setTextColor(t.textSecondary)
        npElapsed.setTextColor(t.textSecondary)
        npTotal.setTextColor(t.textSecondary)
        npVolumeLabel.setTextColor(t.textPrimary)
        val pillBgColor = if (t.isDark) 0x33FFFFFF else 0x66FFFFFF
        npLyricPillBtn.setTextColor(t.textPrimary)
        npLyricPillBtn.background = roundedBg(pillBgColor, 16)
        npDesktopLyricBtn.setTextColor(t.textPrimary)
        npDesktopLyricBtn.background = roundedBg(pillBgColor, 16)

        val volPill = playerScreen.findViewWithTag<View>("VOL_PILL")
        volPill?.background = roundedBg(pillBgColor, 22)

        lyrMiniTitle.setTextColor(t.textPrimary)
        lyrMiniArtist.setTextColor(t.textSecondary)
        lyrMiniPlayBtn.setColorFilter(t.textPrimary)
        val sheetBg = if (t.isDark) 0xCC1C2433.toInt() else 0x99FFFFFF.toInt()
        lyrCardSurface.background = topRoundedBg(sheetBg, 26)
        lyrHeaderTitle.setTextColor(t.textPrimary)
        lyrEditBtn.setColorFilter(t.textPrimary)
        lyrMoreBtn.setColorFilter(t.textPrimary)
        (lyrCardSurface.getChildAt(0) as? ImageView)?.setColorFilter(t.textSecondary)

        tintChromeIcons(npArtMode, t.textPrimary)
        updatePlayModeIcon()
        refreshMoodButtonsUi()

        val art = currentTrack?.let { AlbumArtLoader.getCachedOrNull(it.uriString) } ?: AlbumArtLoader.makePlaceholder(this, t)
        miniCover.setImageBitmap(art)
        npCoverImg.setImageBitmap(art)
        lyrMiniCover.setImageBitmap(art)

        lyrAdapter.submit(currentLyrics, currentActiveLyricIndex, t, store.sizeScaleMode)
        if (currentLyrics.isEmpty()) renderLyricsEmptyBox()

        buildTabPills()
        renderAllTabs()
        if (searchQuery.isNotEmpty()) updateSearchOverlay()
        if (isSettingsOpen) renderSettingsContent()

        if (LyricOverlayService.isShowing) {
            runCatching {
                startService(Intent(this, LyricOverlayService::class.java).apply {
                    action = LyricOverlayService.ACTION_UPDATE_STYLE
                })
            }
        }
    }

    private fun tintChromeIcons(group: ViewGroup, color: Int) {
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            if (v is ImageView && v !== npCoverImg && v !== npHeartTopBtn) {
                v.setColorFilter(color)
            } else if (v is ViewGroup && v !== npMoodRow && v !== npCoverCard) {
                tintChromeIcons(v, color)
            }
        }
    }

    private fun tabLabelOf(index: Int): String = when (index) {
        TAB_SONGS -> getString(R.string.tab_songs)
        TAB_PLAYLISTS -> getString(R.string.tab_playlists)
        TAB_FOLDERS -> getString(R.string.tab_folders)
        TAB_ARTISTS -> getString(R.string.tab_artists)
        TAB_ALBUMS -> getString(R.string.tab_albums)
        else -> ""
    }

    private fun buildTabPills() {
        pillTabRow.removeAllViews()
        pillTabViews.clear()
        tabKeys.indices.forEach { idx ->
            val pill = TextView(this).apply {
                text = tabLabelOf(idx)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                setPadding(dp(18), dp(8), dp(18), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    currentTabIndex = idx
                    viewPager.setCurrentItem(idx, true)
                    updateTabPillsVisual()
                    scrollTabIntoView(idx)
                }
            }
            pillTabViews.add(pill)
            pillTabRow.addView(pill)
        }
        updateTabPillsVisual()
        scrollTabIntoView(currentTabIndex)
    }

    private fun updateTabPillsVisual() {
        val t = theme()
        pillTabViews.forEachIndexed { idx, pill ->
            val active = idx == currentTabIndex
            pill.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            pill.setTextColor(if (active) Color.WHITE else t.textPrimary)
            pill.background = roundedBg(
                if (active) t.accent else (if (t.isDark) 0xFF282A33.toInt() else 0xFFFFFFFF.toInt()),
                20
            )
        }
    }

    private fun scrollTabIntoView(index: Int) {
        val v = pillTabViews.getOrNull(index) ?: return
        tabScroll.post {
            val targetX = (v.left - (tabScroll.width - v.width) / 2).coerceAtLeast(0)
            tabScroll.smoothScrollTo(targetX, 0)
        }
    }

    // --- Library Scanning (Fast DocumentsContract + Accurate MediaStore/ID3 Metadata + Folder Hierarchy) ---
    private fun normalizeArtist(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.equals("<unknown>", true) || s.equals("unknown", true)) {
            return getString(R.string.unknown_artist)
        }
        return s
    }

    private fun normalizeAlbum(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.equals("<unknown>", true) || s.equals("unknown", true)) {
            return getString(R.string.unknown_album)
        }
        return s
    }

    private fun isTrashedOrHidden(name: String?): Boolean {
        if (name.isNullOrBlank()) return true
        val n = name.trim()
        return n.startsWith(".trashed-", ignoreCase = true) || n.startsWith(".")
    }

    private fun relativeFolderPathFromFilePath(filePath: String, fallbackFolder: String): String {
        if (filePath.isBlank()) return fallbackFolder
        val parent = File(filePath).parent ?: return fallbackFolder
        val cleaned = parent
            .replace(Regex("^/storage/emulated/[0-9]+/?"), "")
            .replace(Regex("^/storage/[^/]+/?"), "")
            .replace(Regex("^/sdcard/?"), "")
            .trim('/')
        return cleaned.ifEmpty { fallbackFolder }
    }

    private fun extractTreeDisplayPath(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (!docId.isNullOrBlank()) {
            val afterColon = docId.substringAfter(':', docId).trim('/')
            if (afterColon.isNotEmpty()) return afterColon
        }
        return runCatching { DocumentFile.fromTreeUri(this, treeUri)?.name }.getOrNull()
            ?: getString(R.string.imported_folder_default)
    }

    private data class MediaStoreMeta(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val filePath: String,
        val folderName: String,
        val folderPath: String,
        val contentUri: String
    )

    private fun queryMediaStoreDictionary(): Pair<List<MediaStoreMeta>, Map<String, MediaStoreMeta>> {
        val list = mutableListOf<MediaStoreMeta>()
        val byKey = HashMap<String, MediaStoreMeta>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        runCatching {
            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val displayCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext()) {
                    val mime = cursor.getString(mimeCol) ?: ""
                    if (mime.startsWith("video/")) continue
                    val displayName = if (displayCol >= 0) (cursor.getString(displayCol) ?: "") else ""
                    val rawTitle = cursor.getString(titleCol) ?: ""
                    if (isTrashedOrHidden(displayName.ifBlank { rawTitle })) continue
                    val filePath = if (dataCol >= 0) (cursor.getString(dataCol) ?: "") else ""
                    if (filePath.contains("/.trashed-", true) || filePath.contains("/.Trash", true)) continue

                    val id = cursor.getLong(idCol)
                    val contentUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()).toString()
                    val baseFromFile = displayName.substringBeforeLast('.').ifBlank { File(filePath).nameWithoutExtension }
                    val title = rawTitle.takeIf { it.isNotBlank() && !isTrashedOrHidden(it) } ?: baseFromFile.ifBlank { "Unknown" }
                    val folder = cursor.getString(bucketCol)?.takeIf { it.isNotBlank() }
                        ?: File(filePath).parentFile?.name
                        ?: getString(R.string.local_music_default)
                    val folderPath = relativeFolderPathFromFilePath(filePath, folder)
                    val artist = normalizeArtist(cursor.getString(artistCol))
                    val album = normalizeAlbum(cursor.getString(albumCol))
                    val dur = cursor.getLong(durCol)

                    val meta = MediaStoreMeta(id, title, artist, album, dur, filePath, folder, folderPath, contentUri)
                    list.add(meta)

                    if (filePath.isNotBlank()) {
                        byKey["p:${filePath.lowercase(Locale.ROOT)}"] = meta
                        val rel = filePath
                            .replace(Regex("^/storage/emulated/[0-9]+/?"), "")
                            .replace(Regex("^/storage/[^/]+/?"), "")
                            .trim('/')
                            .lowercase(Locale.ROOT)
                        byKey["r:$rel"] = meta
                    }
                    if (baseFromFile.isNotBlank()) {
                        byKey["fn:${folder.lowercase(Locale.ROOT)}||${baseFromFile.lowercase(Locale.ROOT)}"] = meta
                    }
                }
            }
        }
        return list to byKey
    }

    private fun reloadLibraryAsync(notifyOnDone: Boolean = false) {
        isScanning = true
        renderAllTabs()
        bgExecutor.execute {
            val loaded = mutableListOf<Track>()
            val seenUris = mutableSetOf<String>()
            val seenPathKeys = mutableSetOf<String>()

            // Always build MediaStore metadata dictionary first (instant, accurate ID3 tags!)
            val (msList, msDict) = queryMediaStoreDictionary()

            // 1. Auto-scan tracks (only when autoScanEnabled is ON)
            if (store.autoScanEnabled) {
                for (m in msList) {
                    if (!seenUris.add(m.contentUri)) continue
                    val pKey = "${m.folderPath.lowercase(Locale.ROOT)}||${m.title.lowercase(Locale.ROOT)}"
                    if (!seenPathKeys.add(pKey)) continue
                    val trackId = "ms_${m.id}"
                    if (!store.hasLyric(trackId) && m.filePath.isNotBlank()) {
                        val sib = LyricEngine.findSiblingLrcFast(m.filePath, m.title)
                        if (sib.isNotBlank()) store.saveLyric(trackId, sib)
                    }
                    loaded.add(
                        Track(
                            id = trackId,
                            title = m.title,
                            artist = m.artist,
                            album = m.album,
                            folderName = m.folderName,
                            uriString = m.contentUri,
                            durationMs = m.durationMs,
                            filePath = m.filePath,
                            folderPath = m.folderPath
                        )
                    )
                }
            }

            // 2. Manually imported SAF folders (fast DocumentsContract traversal + accurate metadata!)
            store.getImportedFolders().forEach { folderUriStr ->
                runCatching {
                    val treeUri = Uri.parse(folderUriStr)
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    val rootDisplayPath = extractTreeDisplayPath(treeUri)
                    val rootFolderName = rootDisplayPath.substringAfterLast('/').ifBlank {
                        getString(R.string.imported_folder_default)
                    }
                    scanSafDirectoryFast(
                        treeUri = treeUri,
                        parentDocId = rootDocId,
                        currentPath = rootDisplayPath,
                        currentFolderName = rootFolderName,
                        msDict = msDict,
                        seenUris = seenUris,
                        seenKeys = seenPathKeys,
                        out = loaded
                    )
                }
            }

            runOnUiThread {
                isScanning = false
                allTracks.clear()
                allTracks.addAll(loaded)
                renderAllTabs()
                if (searchQuery.isNotEmpty()) updateSearchOverlay()
                if (notifyOnDone) {
                    Toast.makeText(
                        this,
                        getString(R.string.scan_done_count, loaded.size),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun scanSafDirectoryFast(
        treeUri: Uri,
        parentDocId: String,
        currentPath: String,
        currentFolderName: String,
        msDict: Map<String, MediaStoreMeta>,
        seenUris: MutableSet<String>,
        seenKeys: MutableSet<String>,
        out: MutableList<Track>
    ) {
        val blockedExt = setOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "3gp", "ts", "m4v")
        val audioExt = setOf("mp3", "flac", "wav", "ogg", "m4a", "opus", "ape", "aac", "wma", "amr", "alac", "aiff", "dsf")

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )

        val subDirs = mutableListOf<Pair<String, String>>()
        val audioFiles = mutableListOf<Triple<String, String, Long>>() // docId, name, size
        val lrcMap = mutableMapOf<String, Uri>()

        val queried = runCatching {
            contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                if (idIdx < 0 || nameIdx < 0) return@use false

                while (cursor.moveToNext()) {
                    val docId = cursor.getString(idIdx) ?: continue
                    val name = cursor.getString(nameIdx) ?: continue
                    if (isTrashedOrHidden(name)) continue
                    val mime = if (mimeIdx >= 0) (cursor.getString(mimeIdx) ?: "") else ""
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        subDirs.add(docId to name)
                    } else if (name.endsWith(".lrc", ignoreCase = true)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        lrcMap[name.substringBeforeLast('.').lowercase(Locale.ROOT)] = docUri
                    } else {
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext in blockedExt || mime.startsWith("video/")) continue
                        if (mime.startsWith("audio/") || ext in audioExt) {
                            audioFiles.add(Triple(docId, name, size))
                        }
                    }
                }
                true
            } ?: false
        }.getOrDefault(false)

        if (!queried) return

        for ((docId, name, size) in audioFiles) {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val uriStr = docUri.toString()
            if (!seenUris.add(uriStr)) continue

            val baseName = name.substringBeforeLast('.')
            val relFileKey = "$currentPath/$name".trim('/').lowercase(Locale.ROOT)
            val fnKey = "${currentFolderName.lowercase(Locale.ROOT)}||${baseName.lowercase(Locale.ROOT)}"
            val msHit = msDict["r:$relFileKey"] ?: msDict["fn:$fnKey"]

            val finalTitle: String
            val finalArtist: String
            val finalAlbum: String
            val finalDur: Long
            val finalFilePath: String

            if (msHit != null) {
                finalTitle = msHit.title
                finalArtist = msHit.artist
                finalAlbum = msHit.album
                finalDur = msHit.durationMs
                finalFilePath = msHit.filePath
            } else {
                val cacheKey = "m_${uriStr.hashCode()}_$size"
                val cached = store.getCachedMeta(cacheKey) ?: AlbumArtLoader.extractMeta(this, uriStr)?.also {
                    store.saveCachedMeta(cacheKey, it)
                }
                finalTitle = cached?.title?.takeIf { it.isNotBlank() } ?: baseName
                finalArtist = normalizeArtist(cached?.artist)
                finalAlbum = normalizeAlbum(cached?.album)
                finalDur = cached?.durationMs ?: 0L
                finalFilePath = ""
            }

            val dedupKey = "${currentPath.lowercase(Locale.ROOT)}||${finalTitle.lowercase(Locale.ROOT)}"
            if (!seenKeys.add(dedupKey)) continue

            val trackId = "doc_${uriStr.hashCode()}"
            if (!store.hasLyric(trackId)) {
                val lrcUri = lrcMap[baseName.lowercase(Locale.ROOT)]
                if (lrcUri != null) {
                    val text = LyricEngine.readUriText(this, lrcUri)
                    if (text.isNotBlank()) store.saveLyric(trackId, text)
                } else if (finalFilePath.isNotBlank()) {
                    val sib = LyricEngine.findSiblingLrcFast(finalFilePath, finalTitle)
                    if (sib.isNotBlank()) store.saveLyric(trackId, sib)
                }
            }

            out.add(
                Track(
                    id = trackId,
                    title = finalTitle,
                    artist = finalArtist,
                    album = finalAlbum,
                    folderName = currentFolderName,
                    uriString = uriStr,
                    durationMs = finalDur,
                    filePath = finalFilePath,
                    folderPath = currentPath
                )
            )
        }

        for ((subId, subName) in subDirs) {
            val childPath = if (currentPath.isEmpty()) subName else "$currentPath/$subName"
            scanSafDirectoryFast(
                treeUri = treeUri,
                parentDocId = subId,
                currentPath = childPath,
                currentFolderName = subName,
                msDict = msDict,
                seenUris = seenUris,
                seenKeys = seenKeys,
                out = out
            )
        }
    }

    private fun sortTracks(list: List<Track>): List<Track> {
        return when (currentSort) {
            SortMode.AZ, SortMode.TITLE -> list.sortedWith(
                compareBy<Track> { PinyinIndexer.initialLetter(it.title) }
                    .thenBy { it.title.lowercase(Locale.ROOT) }
            )
            SortMode.PLAY_COUNT -> list.sortedByDescending { store.getPlayCount(it.id) }
            SortMode.DURATION -> list.sortedByDescending { it.durationMs }
            SortMode.ARTIST -> list.sortedWith(
                compareBy<Track> { PinyinIndexer.initialLetter(it.artist) }
                    .thenBy { it.artist.lowercase(Locale.ROOT) }
            )
        }
    }

    private fun updateSearchOverlay() {
        val t = theme()
        if (searchQuery.isEmpty()) {
            searchRecycler.visibility = View.GONE
            viewPager.visibility = View.VISIBLE
            return
        }
        viewPager.visibility = View.GONE
        searchRecycler.visibility = View.VISIBLE

        val q = searchQuery
        // Strict accurate search: matches ONLY title, artist, album (NEVER folderName!)
        val hits = allTracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }.sortedWith(
            compareByDescending<Track> { it.title.startsWith(q, ignoreCase = true) }
                .thenByDescending { it.title.contains(q, ignoreCase = true) }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
        searchRenderedQueue = hits
        val items = mutableListOf<LibraryItem>(LibraryItem.Header(getString(R.string.search_results, hits.size)))
        if (hits.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(R.string.empty_search)))
        } else {
            hits.forEachIndexed { idx, tr ->
                items.add(
                    LibraryItem.TrackRow(
                        track = tr,
                        queueIndex = idx,
                        playCount = store.getPlayCount(tr.id),
                        hasLyric = store.hasLyric(tr.id),
                        isCurrent = currentTrack?.id == tr.id,
                        indexLetter = PinyinIndexer.initialLetter(tr.title)
                    )
                )
            }
        }
        searchAdapter.submit(items, t, store.sizeScaleMode)
    }

    private fun renderAllTabs() {
        for (i in tabKeys.indices) renderTab(i)
    }

    private fun renderTab(tabIndex: Int) {
        val page = pageHolders[tabIndex] ?: return
        val t = theme()
        page.subBackBtn.setColorFilter(t.textPrimary)
        page.subBackTitle.setTextColor(t.textPrimary)

        when (tabIndex) {
            TAB_SONGS -> renderSongsTab(page, t)
            TAB_PLAYLISTS -> renderPlaylistsTab(page, t)
            TAB_FOLDERS -> renderFoldersTab(page, t)
            TAB_ARTISTS -> renderArtistsTab(page, t)
            TAB_ALBUMS -> renderAlbumsTab(page, t)
        }
    }

    private fun renderSongsTab(page: TabPageHolder, t: ThemePreset) {
        page.subBackBar.visibility = View.GONE
        val sorted = sortTracks(allTracks)
        page.renderedQueue = sorted
        val items = mutableListOf<LibraryItem>(LibraryItem.Header("${getString(R.string.tab_songs)} (${sorted.size})"))
        if (sorted.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_library)))
        } else {
            sorted.forEachIndexed { idx, tr ->
                items.add(
                    LibraryItem.TrackRow(
                        track = tr,
                        queueIndex = idx,
                        playCount = store.getPlayCount(tr.id),
                        hasLyric = store.hasLyric(tr.id),
                        isCurrent = currentTrack?.id == tr.id,
                        indexLetter = PinyinIndexer.initialLetter(tr.title)
                    )
                )
            }
        }
        page.adapter.submit(items, t, store.sizeScaleMode)
    }

    private fun tracksForPlaylistId(id: String, isCustom: Boolean): List<Track> {
        return when {
            id == SMART_RECENT -> {
                val order = store.getRecentIds()
                allTracks.filter { it.id in order }.sortedBy { order.indexOf(it.id) }
            }
            id == SMART_MOST -> allTracks.filter { store.getPlayCount(it.id) > 0 }
                .sortedByDescending { store.getPlayCount(it.id) }
            id == SMART_LYRIC -> sortTracks(allTracks.filter { store.hasLyric(it.id) })
            isCustom -> {
                val ids = store.getCustomPlaylistTrackIds(id)
                sortTracks(allTracks.filter { it.id in ids })
            }
            else -> {
                val tag = PlaylistTag.values().firstOrNull { it.key == id }
                if (tag != null) sortTracks(allTracks.filter { it.id in store.getPlaylistIds(tag) }) else emptyList()
            }
        }
    }

    private fun renderPlaylistsTab(page: TabPageHolder, t: ThemePreset) {
        val selId = selectedPlaylistId
        if (selId != null) {
            val tracks = tracksForPlaylistId(selId, selectedPlaylistIsCustom)
            val title = when {
                selId == SMART_RECENT -> "🕒 ${getString(R.string.tab_recent)}"
                selId == SMART_MOST -> "🔥 ${getString(R.string.tab_most)}"
                selId == SMART_LYRIC -> "💬 ${getString(R.string.tab_has_lyric)}"
                selectedPlaylistIsCustom -> {
                    val cp = store.getCustomPlaylists().firstOrNull { it.id == selId }
                    if (cp != null) "${cp.icon} ${cp.name}" else selId
                }
                else -> {
                    val tag = PlaylistTag.values().firstOrNull { it.key == selId }
                    if (tag != null) "${tag.icon} ${getString(tag.labelResId)}" else selId
                }
            }
            page.subBackBar.visibility = View.VISIBLE
            page.subBackTitle.text = "$title (${tracks.size})"
            page.renderedQueue = tracks
            val items = mutableListOf<LibraryItem>()
            if (tracks.isEmpty()) {
                items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
            } else {
                tracks.forEachIndexed { idx, tr ->
                    items.add(
                        LibraryItem.TrackRow(
                            track = tr,
                            queueIndex = idx,
                            playCount = store.getPlayCount(tr.id),
                            hasLyric = store.hasLyric(tr.id),
                            isCurrent = currentTrack?.id == tr.id,
                            indexLetter = PinyinIndexer.initialLetter(tr.title)
                        )
                    )
                }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        page.subBackBar.visibility = View.GONE
        val items = mutableListOf<LibraryItem>()

        fun makeCard(id: String, icon: String, title: String, list: List<Track>, isCustom: Boolean, isSmart: Boolean): LibraryItem.PlaylistCard {
            return LibraryItem.PlaylistCard(
                id = id,
                icon = icon,
                title = title,
                count = list.size,
                preview1 = list.getOrNull(0)?.title,
                preview2 = list.getOrNull(1)?.title,
                sampleUris = list.take(4).map { it.uriString },
                isCustom = isCustom,
                isSmart = isSmart
            )
        }

        // Top 4 core cards matching Lark style: 我喜欢, 最近播放, 最多播放, 含有歌词
        val likeTag = PlaylistTag.LIKE
        items.add(makeCard(likeTag.key, likeTag.icon, getString(likeTag.labelResId), tracksForPlaylistId(likeTag.key, false), false, false))
        items.add(makeCard(SMART_RECENT, "🕒", getString(R.string.tab_recent), tracksForPlaylistId(SMART_RECENT, false), false, true))
        items.add(makeCard(SMART_MOST, "🔥", getString(R.string.tab_most), tracksForPlaylistId(SMART_MOST, false), false, true))
        items.add(makeCard(SMART_LYRIC, "💬", getString(R.string.tab_has_lyric), tracksForPlaylistId(SMART_LYRIC, false), false, true))

        // Other built-in mood playlists
        listOf(PlaylistTag.STAR, PlaylistTag.NIGHT, PlaylistTag.PIANO, PlaylistTag.JOY).forEach { tag ->
            items.add(makeCard(tag.key, tag.icon, getString(tag.labelResId), tracksForPlaylistId(tag.key, false), false, false))
        }

        // Custom user playlists
        store.getCustomPlaylists().forEach { cp ->
            items.add(makeCard(cp.id, cp.icon, cp.name, tracksForPlaylistId(cp.id, true), true, false))
        }

        // Create new playlist card
        items.add(
            LibraryItem.PlaylistCard(
                id = "__CREATE__",
                icon = "➕",
                title = getString(R.string.create_playlist),
                count = 0,
                preview1 = null,
                preview2 = null,
                sampleUris = emptyList(),
                isCustom = false,
                isCreateAction = true
            )
        )

        page.adapter.submit(items, t, store.sizeScaleMode)
    }

    private fun renderFoldersTab(page: TabPageHolder, t: ThemePreset) {
        val isTreeMode = store.folderViewMode == 0
        val toggleLabel = getString(if (isTreeMode) R.string.toggle_tree_label else R.string.toggle_flat_label)
        val curPath = selectedFolderPath

        if (!isTreeMode) {
            // Mode 2: Flat leaf folders directly showing song-containing folders
            if (!curPath.isNullOrEmpty()) {
                val tracks = sortTracks(allTracks.filter { it.folderPath == curPath || it.folderName == curPath })
                page.subBackBar.visibility = View.VISIBLE
                page.subBackTitle.text = "${curPath.substringAfterLast('/')} (${tracks.size})"
                page.renderedQueue = tracks
                val items = mutableListOf<LibraryItem>()
                if (tracks.isEmpty()) {
                    items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
                } else {
                    tracks.forEachIndexed { idx, tr ->
                        items.add(
                            LibraryItem.TrackRow(
                                track = tr,
                                queueIndex = idx,
                                playCount = store.getPlayCount(tr.id),
                                hasLyric = store.hasLyric(tr.id),
                                isCurrent = currentTrack?.id == tr.id,
                                indexLetter = PinyinIndexer.initialLetter(tr.title)
                            )
                        )
                    }
                }
                page.adapter.submit(items, t, store.sizeScaleMode)
                return
            }

            page.subBackBar.visibility = View.GONE
            val items = mutableListOf<LibraryItem>(
                LibraryItem.Header(
                    title = getString(R.string.internal_storage),
                    secondaryActionText = toggleLabel,
                    onSecondaryAction = { toggleFolderViewMode() },
                    actionText = "+ ${getString(R.string.btn_import_folder)}",
                    onAction = { pickFolderLauncher.launch(null) }
                )
            )
            if (allTracks.isEmpty()) {
                items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_library)))
            } else {
                val grouped = allTracks.groupBy { it.folderPath.ifBlank { it.folderName } }.entries.sortedWith(
                    compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.initialLetter(it.key.substringAfterLast('/')) }
                        .thenBy { it.key.substringAfterLast('/').lowercase(Locale.ROOT) }
                )
                grouped.forEach { (fullPath, list) ->
                    val leafName = fullPath.substringAfterLast('/')
                    items.add(
                        LibraryItem.FolderCard(
                            key = fullPath,
                            displayName = leafName,
                            isTreeNode = false,
                            count = list.size,
                            preview1 = list.getOrNull(0)?.let { "♪ ${it.title}" },
                            preview2 = list.getOrNull(1)?.let { "♪ ${it.title}" },
                            indexLetter = PinyinIndexer.initialLetter(leafName)
                        )
                    )
                }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        // Mode 1: Hierarchy / Root-Path-Only Tree Mode (总路径文件夹模式)
        val prefix = curPath?.trim('/').orEmpty()
        val items = mutableListOf<LibraryItem>()

        if (prefix.isEmpty()) {
            page.subBackBar.visibility = View.GONE
            items.add(
                LibraryItem.Header(
                    title = getString(R.string.internal_storage),
                    secondaryActionText = toggleLabel,
                    onSecondaryAction = { toggleFolderViewMode() },
                    actionText = "+ ${getString(R.string.btn_import_folder)}",
                    onAction = { pickFolderLauncher.launch(null) }
                )
            )
        } else {
            page.subBackBar.visibility = View.VISIBLE
            page.subBackTitle.text = prefix.replace("/", " / ")
        }

        if (allTracks.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_library)))
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        val childFoldersMap = linkedMapOf<String, MutableList<Track>>() // childFullPath -> tracks under it
        val directTracks = mutableListOf<Track>()

        for (tr in allTracks) {
            val fp = tr.folderPath.ifBlank { tr.folderName }.trim('/')
            if (prefix.isEmpty()) {
                val rootSeg = fp.substringBefore('/')
                childFoldersMap.getOrPut(rootSeg) { mutableListOf() }.add(tr)
            } else if (fp == prefix) {
                directTracks.add(tr)
            } else if (fp.startsWith("$prefix/")) {
                val rest = fp.removePrefix("$prefix/")
                val nextSeg = rest.substringBefore('/')
                val childPath = "$prefix/$nextSeg"
                childFoldersMap.getOrPut(childPath) { mutableListOf() }.add(tr)
            }
        }

        val sortedChildFolders = childFoldersMap.entries.sortedWith(
            compareBy<Map.Entry<String, MutableList<Track>>> { PinyinIndexer.initialLetter(it.key.substringAfterLast('/')) }
                .thenBy { it.key.substringAfterLast('/').lowercase(Locale.ROOT) }
        )

        sortedChildFolders.forEach { (childFullPath, subtreeTracks) ->
            val displayName = childFullPath.substringAfterLast('/')
            val subNames = subtreeTracks.mapNotNull { tr ->
                val fp = tr.folderPath.trim('/')
                if (fp.startsWith("$childFullPath/")) fp.removePrefix("$childFullPath/").substringBefore('/') else null
            }.distinct().sorted()
            val p1 = if (subNames.isNotEmpty()) "📁 ${subNames[0]}" else subtreeTracks.getOrNull(0)?.let { "♪ ${it.title}" }
            val p2 = when {
                subNames.size >= 2 -> "📁 ${subNames[1]}"
                subNames.size == 1 -> getString(R.string.tracks_count, subtreeTracks.size)
                else -> subtreeTracks.getOrNull(1)?.let { "♪ ${it.title}" }
            }
            items.add(
                LibraryItem.FolderCard(
                    key = childFullPath,
                    displayName = displayName,
                    isTreeNode = true,
                    count = subtreeTracks.size,
                    preview1 = p1,
                    preview2 = p2,
                    indexLetter = PinyinIndexer.initialLetter(displayName)
                )
            )
        }

        val sortedDirect = sortTracks(directTracks)
        page.renderedQueue = sortedDirect
        sortedDirect.forEachIndexed { idx, tr ->
            items.add(
                LibraryItem.TrackRow(
                    track = tr,
                    queueIndex = idx,
                    playCount = store.getPlayCount(tr.id),
                    hasLyric = store.hasLyric(tr.id),
                    isCurrent = currentTrack?.id == tr.id,
                    indexLetter = PinyinIndexer.initialLetter(tr.title)
                )
            )
        }

        if (sortedChildFolders.isEmpty() && sortedDirect.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
        }
        page.adapter.submit(items, t, store.sizeScaleMode)
    }

    private fun renderArtistsTab(page: TabPageHolder, t: ThemePreset) {
        val sel = selectedArtist
        if (sel != null) {
            val tracks = sortTracks(allTracks.filter { it.artist == sel })
            page.subBackBar.visibility = View.VISIBLE
            page.subBackTitle.text = "$sel (${tracks.size})"
            page.renderedQueue = tracks
            val items = mutableListOf<LibraryItem>()
            if (tracks.isEmpty()) {
                items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
            } else {
                tracks.forEachIndexed { idx, tr ->
                    items.add(
                        LibraryItem.TrackRow(
                            track = tr,
                            queueIndex = idx,
                            playCount = store.getPlayCount(tr.id),
                            hasLyric = store.hasLyric(tr.id),
                            isCurrent = currentTrack?.id == tr.id,
                            indexLetter = PinyinIndexer.initialLetter(tr.title)
                        )
                    )
                }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        page.subBackBar.visibility = View.GONE
        val grouped = allTracks.groupBy { it.artist }.entries.sortedWith(
            compareByDescending<Map.Entry<String, List<Track>>> { it.value.size }
                .thenBy { PinyinIndexer.initialLetter(it.key) }
                .thenBy { it.key.lowercase(Locale.ROOT) }
        )
        val items = mutableListOf<LibraryItem>()
        if (grouped.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_list)))
        } else {
            grouped.forEach { (artistName, list) ->
                items.add(
                    LibraryItem.ArtistCard(
                        artistName = artistName,
                        count = list.size,
                        preview1 = list.getOrNull(0)?.title,
                        preview2 = list.getOrNull(1)?.title,
                        sampleUris = list.take(4).map { it.uriString },
                        indexLetter = PinyinIndexer.initialLetter(artistName)
                    )
                )
            }
        }
        page.adapter.submit(items, t, store.sizeScaleMode)
    }

    private fun renderAlbumsTab(page: TabPageHolder, t: ThemePreset) {
        val sel = selectedAlbum
        if (sel != null) {
            val tracks = sortTracks(allTracks.filter { it.album == sel })
            page.subBackBar.visibility = View.VISIBLE
            page.subBackTitle.text = "$sel (${tracks.size})"
            page.renderedQueue = tracks
            val items = mutableListOf<LibraryItem>()
            if (tracks.isEmpty()) {
                items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
            } else {
                tracks.forEachIndexed { idx, tr ->
                    items.add(
                        LibraryItem.TrackRow(
                            track = tr,
                            queueIndex = idx,
                            playCount = store.getPlayCount(tr.id),
                            hasLyric = store.hasLyric(tr.id),
                            isCurrent = currentTrack?.id == tr.id,
                            indexLetter = PinyinIndexer.initialLetter(tr.title)
                        )
                    )
                }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        page.subBackBar.visibility = View.GONE
        val grouped = allTracks.groupBy { it.album }.entries.sortedWith(
            compareByDescending<Map.Entry<String, List<Track>>> { it.value.size }
                .thenBy { PinyinIndexer.initialLetter(it.key) }
                .thenBy { it.key.lowercase(Locale.ROOT) }
        )
        val items = mutableListOf<LibraryItem>()
        if (grouped.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_list)))
        } else {
            grouped.forEachIndexed { idx, (albumName, list) ->
                items.add(
                    LibraryItem.AlbumCard(
                        albumName = albumName,
                        count = list.size,
                        preview1 = list.getOrNull(0)?.title,
                        preview2 = list.getOrNull(1)?.title,
                        sampleUris = list.take(4).map { it.uriString },
                        colorSeed = idx,
                        indexLetter = PinyinIndexer.initialLetter(albumName)
                    )
                )
            }
        }
        page.adapter.submit(items, t, store.sizeScaleMode)
    }

    private fun showCreateOrEditPlaylistDialog(existing: CustomPlaylist?) {
        val emojis = listOf("🎵", "🎧", "🎸", "🎻", "🌧️", "🌸", "🔥", "🚗", "☕", "💤", "✨", "🌊")
        var chosenIcon = existing?.icon ?: emojis.first()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val nameInput = EditText(this).apply {
            hint = getString(R.string.playlist_name_hint)
            setText(existing?.name ?: "")
            setSingleLine(true)
        }
        val iconHint = TextView(this).apply {
            text = "${getString(R.string.choose_icon_label)}: $chosenIcon"
            setPadding(0, dp(12), 0, dp(6))
        }
        val emojiRowScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val emojiRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        emojis.forEach { em ->
            emojiRow.addView(TextView(this).apply {
                text = em
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    chosenIcon = em
                    iconHint.text = "${getString(R.string.choose_icon_label)}: $chosenIcon"
                }
            })
        }
        emojiRowScroll.addView(emojiRow)
        box.addView(nameInput)
        box.addView(iconHint)
        box.addView(emojiRowScroll)

        AlertDialog.Builder(this)
            .setTitle(getString(if (existing == null) R.string.create_playlist else R.string.rename_playlist))
            .setView(box)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                if (existing == null) {
                    store.createCustomPlaylist(name, chosenIcon)
                } else {
                    store.renameCustomPlaylist(existing.id, name, chosenIcon)
                }
                renderTab(TAB_PLAYLISTS)
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showCustomPlaylistMenu(card: LibraryItem.PlaylistCard) {
        val cp = store.getCustomPlaylists().firstOrNull { it.id == card.id } ?: return
        AlertDialog.Builder(this)
            .setTitle("${cp.icon} ${cp.name}")
            .setItems(arrayOf(getString(R.string.rename_playlist), getString(R.string.delete_playlist))) { _, which ->
                if (which == 0) {
                    showCreateOrEditPlaylistDialog(cp)
                } else {
                    store.deleteCustomPlaylist(cp.id)
                    renderTab(TAB_PLAYLISTS)
                }
            }
            .show()
    }

    private fun showTrackQuickTagDialog(track: Track) {
        val builtIns = PlaylistTag.values()
        val customs = store.getCustomPlaylists()
        val items = mutableListOf<String>()
        builtIns.forEach { tag ->
            val mark = if (store.isInPlaylist(tag, track.id)) "✓ " else ""
            items.add("$mark${tag.icon} ${getString(tag.labelResId)}")
        }
        customs.forEach { cp ->
            val mark = if (store.isInCustomPlaylist(cp.id, track.id)) "✓ " else ""
            items.add("$mark${cp.icon} ${cp.name}")
        }
        items.add("📝 ${getString(R.string.edit_lyric_btn)}")
        items.add("📂 ${getString(R.string.import_lrc_btn)}")

        AlertDialog.Builder(this)
            .setTitle(track.title)
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which < builtIns.size -> {
                        val tag = builtIns[which]
                        val added = store.togglePlaylistTag(tag, track.id)
                        val msg = if (added) getString(R.string.added_to, tag.icon, getString(tag.labelResId))
                        else getString(R.string.removed_from, tag.icon, getString(tag.labelResId))
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        refreshMoodButtonsUi()
                        musicService?.refreshNotification()
                        renderTab(TAB_PLAYLISTS)
                    }
                    which < builtIns.size + customs.size -> {
                        val cp = customs[which - builtIns.size]
                        val added = store.toggleCustomPlaylistTrack(cp.id, track.id)
                        val msg = if (added) getString(R.string.added_to, cp.icon, cp.name)
                        else getString(R.string.removed_from, cp.icon, cp.name)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        renderTab(TAB_PLAYLISTS)
                    }
                    which == builtIns.size + customs.size -> openLyricEditor(track)
                    else -> {
                        lyricImportTargetTrack = track
                        importLrcLauncher.launch(arrayOf("*/*"))
                    }
                }
            }
            .show()
    }

    private fun showNowPlayingMoreMenu() {
        val track = currentTrack
        val items = arrayOf(
            "➕ ${getString(R.string.add_to_playlist)}",
            "📝 ${getString(R.string.edit_lyric_btn)}",
            "📂 ${getString(R.string.import_lrc_btn)}",
            "⏱ ${getString(R.string.btn_timer)}",
            "🎨 ${getString(R.string.btn_theme)}",
            "⚙️ ${getString(R.string.settings_title)}"
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> if (track != null) showTrackQuickTagDialog(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    1 -> if (track != null) openLyricEditor(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    2 -> if (track != null) {
                        lyricImportTargetTrack = track
                        importLrcLauncher.launch(arrayOf("*/*"))
                    } else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    3 -> showSleepTimerDialog()
                    4 -> showThemeDialog()
                    5 -> openSettingsPage()
                }
            }
            .show()
    }

    private fun requestAddQuickSettingsTile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sbm = getSystemService(StatusBarManager::class.java)
            if (sbm != null) {
                sbm.requestAddTileService(
                    ComponentName(this, MusicTileService::class.java),
                    getString(R.string.app_name),
                    Icon.createWithResource(this, R.drawable.ic_music_note),
                    mainExecutor
                ) { resultCode ->
                    val msg = when (resultCode) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> getString(R.string.qs_tile_added)
                        else -> getString(R.string.qs_tile_manual_hint)
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
                return
            }
        }
        Toast.makeText(this, getString(R.string.qs_tile_manual_hint), Toast.LENGTH_LONG).show()
    }

    private fun toggleDesktopLyric() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            Toast.makeText(this, getString(R.string.grant_overlay_permission), Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            startService(Intent(this, LyricOverlayService::class.java).apply {
                action = LyricOverlayService.ACTION_TOGGLE
            })
        }
    }

    private fun showEqualizerDialog() {
        val eq = musicService?.equalizer
        if (eq == null) {
            Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        val bassLabel = TextView(this).apply { text = "${getString(R.string.bass_boost)}: ${store.bassBoostStrength / 10}%" }
        val bassBar = SeekBar(this).apply {
            max = 1000
            progress = store.bassBoostStrength
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    store.bassBoostStrength = progress
                    bassLabel.text = "${getString(R.string.bass_boost)}: ${progress / 10}%"
                    musicService?.setBassStrength(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        box.addView(bassLabel)
        box.addView(bassBar)

        val bands = eq.numberOfBands
        val minLv = eq.bandLevelRange[0]
        val maxLv = eq.bandLevelRange[1]
        for (i in 0 until bands) {
            val band = i.toShort()
            val freqHz = eq.getCenterFreq(band) / 1000
            box.addView(TextView(this).apply { text = "$freqHz Hz" })
            box.addView(SeekBar(this).apply {
                max = maxLv - minLv
                progress = eq.getBandLevel(band) - minLv
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        runCatching { eq.setBandLevel(band, (progress + minLv).toShort()) }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            })
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.btn_eq))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(getString(R.string.ok), null)
            .show()
    }

    private fun showSortDialog() {
        val modes = SortMode.values()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.btn_sort))
            .setItems(modes.map { getString(it.labelResId) }.toTypedArray()) { _, which ->
                currentSort = modes[which]
                renderAllTabs()
            }
            .show()
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf(
            "10m", "30m", "1h", "3h", "5h", "8h", "12h", "16h", "24h", "48h",
            getString(R.string.timer_custom),
            getString(R.string.timer_cancel)
        )
        val mins = intArrayOf(10, 30, 60, 180, 300, 480, 720, 960, 1440, 2880)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.btn_timer))
            .setItems(options) { _, which ->
                sleepRunnable?.let { handler.removeCallbacks(it) }
                when {
                    which < mins.size -> scheduleSleep(mins[which])
                    which == mins.size -> {
                        val input = EditText(this).apply {
                            hint = getString(R.string.timer_custom_hint)
                            inputType = InputType.TYPE_CLASS_NUMBER
                        }
                        AlertDialog.Builder(this)
                            .setTitle(getString(R.string.timer_custom))
                            .setView(input)
                            .setPositiveButton(getString(R.string.ok)) { _, _ ->
                                val m = input.text.toString().toIntOrNull() ?: 0
                                if (m > 0) scheduleSleep(m)
                            }
                            .show()
                    }
                    else -> Toast.makeText(this, getString(R.string.timer_canceled), Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun scheduleSleep(minutes: Int) {
        val r = Runnable {
            musicService?.player?.pause()
            Toast.makeText(this, getString(R.string.timer_done), Toast.LENGTH_SHORT).show()
        }
        sleepRunnable = r
        handler.postDelayed(r, minutes * 60_000L)
        Toast.makeText(this, getString(R.string.timer_set, minutes), Toast.LENGTH_SHORT).show()
    }

    private fun showThemeDialog() {
        val names = MusicThemes.PRESETS.map { getString(it.nameResId) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.btn_theme))
            .setItems(names) { _, which ->
                store.themeIndex = which
                applyTheme()
            }
            .setNeutralButton(getString(R.string.font_size_label)) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.font_size_label))
                    .setItems(arrayOf(getString(R.string.size_small), getString(R.string.size_medium), getString(R.string.size_large))) { _, idx ->
                        store.sizeScaleMode = idx
                        recreate()
                    }
                    .show()
            }
            .show()
    }

    private fun showBackupDialog() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.btn_backup))
            .setItems(arrayOf(getString(R.string.backup_export), getString(R.string.backup_import))) { _, which ->
                if (which == 0) exportBackupLauncher.launch("musictime_backup.json")
                else importBackupLauncher.launch(arrayOf("application/json", "text/plain"))
            }
            .show()
    }

    private fun showLanguageDialog() {
        val labels = arrayOf(
            "简体中文", "繁體中文", "English", "한국어", "日本語",
            "Bahasa Melayu", "Tiếng Việt", "ภาษาไทย", "Bahasa Indonesia", "فارسی"
        )
        val tags = arrayOf("zh-CN", "zh-TW", "en", "ko", "ja", "ms", "vi", "th", "id", "fa")
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.btn_language))
            .setItems(labels) { _, which ->
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags[which]))
            }
            .show()
    }

    private fun requestNeededPermissions() {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                list.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                list.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        if (list.isNotEmpty()) requestPermissions(list.toTypedArray(), 101)
    }

    private fun formatTimeMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    private fun formatSeconds(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) "${h}h${m}m" else "${m}m${s}s"
    }

    override fun onDestroy() {
        handler.removeCallbacks(fastSyncRunnable)
        handler.removeCallbacks(statsTickRunnable)
        sleepRunnable?.let { handler.removeCallbacks(it) }
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        super.onDestroy()
    }
}
