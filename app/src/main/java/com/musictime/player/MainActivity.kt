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
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private val tabKeys = listOf("SONGS", "PLAYLISTS", "FOLDERS", "ARTISTS", "ALBUMS", "RECENT", "MOST", "HAS_LYRIC")

    private lateinit var store: LocalStore
    private var musicService: MusicPlaybackService? = null
    private var serviceBound = false

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val allTracks = mutableListOf<Track>()
    private var currentRenderedQueue: List<Track> = emptyList()
    private var currentTrack: Track? = null
    private var currentLyrics: List<LyricLine> = emptyList()
    private var currentActiveLyricIndex = -1
    private var lastManualLyricScrollMs = 0L

    private var currentSort = SortMode.AZ
    private var currentTab = "FOLDERS"
    private var selectedSubGroup: String? = null
    private var selectedSubIsCustomPlaylist = false
    private var searchQuery = ""
    private var isSearchVisible = false
    private var isNowPlayingOpen = false
    private var isLyricsPageOpen = false
    private var isSettingsOpen = false
    private var userSeekingProgress = false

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
    private val pillTabViews = mutableMapOf<String, TextView>()
    private lateinit var subBackBar: LinearLayout
    private lateinit var subBackTitle: TextView
    private lateinit var libraryRecycler: RecyclerView
    private lateinit var libraryGridManager: GridLayoutManager
    private lateinit var libraryAdapter: LibraryAdapter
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

    // Full-screen Scrollable Lyrics mode (Lark-style)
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
    private lateinit var lyrAdapter: LyricListAdapter
    private lateinit var lyrEmptyBox: LinearLayout

    // Full-screen Clean Settings page
    private lateinit var settingsScreen: LinearLayout
    private lateinit var settingsContent: LinearLayout
    private var settingsStatsPlayTv: TextView? = null
    private var settingsStatsOpenTv: TextView? = null

    private var lyricImportTargetTrack: Track? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicPlaybackService.LocalBinder
            musicService = binder.getService()
            serviceBound = true
            musicService?.setIndependentVolume(store.volumePercent)
            musicService?.setAntiDuckMode(store.antiDuckEnabled)
            musicService?.setBassStrength(store.bassBoostStrength)
            musicService?.onTrackChangedListener = { track ->
                runOnUiThread { syncCurrentTrackUi(track) }
            }
            musicService?.onPlaylistChangedListener = { _, _, _ ->
                runOnUiThread {
                    refreshMoodButtonsUi()
                    if (currentTab == "PLAYLISTS") renderContent()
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
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            store.addFolderUri(uri.toString())
            reloadLibraryAsync()
            Toast.makeText(this, getString(R.string.folder_imported), Toast.LENGTH_SHORT).show()
            if (isSettingsOpen) renderSettingsContent()
        }
    }

    private val importLrcLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = lyricImportTargetTrack ?: currentTrack
        if (uri != null && target != null) {
            val text = LyricEngine.readUriText(this, uri)
            if (text.isNotBlank()) {
                store.saveLyric(target.id, text)
                if (currentTrack?.id == target.id) {
                    applyLyricsToUi(text)
                }
                renderContent()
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
                    renderContent()
                    if (isSettingsOpen) renderSettingsContent()
                    Toast.makeText(this, getString(R.string.restore_ok), Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, getString(R.string.restore_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            store.appOpenSeconds += 1
            val player = musicService?.player
            if (player != null) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = if (player.duration > 0 && player.duration != C.TIME_UNSET) {
                    player.duration
                } else {
                    currentTrack?.durationMs ?: 0L
                }
                if (player.isPlaying) {
                    store.totalPlaySeconds += 1
                    val idx = LyricEngine.findActiveIndex(currentLyrics, pos)
                    if (idx != currentActiveLyricIndex && idx in currentLyrics.indices) {
                        currentActiveLyricIndex = idx
                        lyrAdapter.updateActive(idx)
                        if (isLyricsPageOpen && System.currentTimeMillis() - lastManualLyricScrollMs > 4000L) {
                            (lyrRecycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(
                                idx,
                                (lyrRecycler.height / 4).coerceAtLeast(dp(40))
                            )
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
                    isSettingsOpen -> closeSettingsPage()
                    isNowPlayingOpen && isLyricsPageOpen -> closeLyricsMode()
                    isNowPlayingOpen -> closeNowPlaying()
                    selectedSubGroup != null -> {
                        selectedSubGroup = null
                        selectedSubIsCustomPlaylist = false
                        renderContent()
                    }
                    isSearchVisible -> {
                        isSearchVisible = false
                        searchBarContainer.visibility = View.GONE
                        searchInput.setText("")
                    }
                    else -> finish()
                }
            }
        })

        val svcIntent = Intent(this, MusicPlaybackService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svcIntent) else startService(svcIntent)
        bindService(svcIntent, serviceConnection, BIND_AUTO_CREATE)

        reloadLibraryAsync()
        handler.post(tickRunnable)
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
        rootFrame.addView(settingsScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootFrame.addView(indexBubble, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))

        playerScreen.visibility = View.GONE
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
            if (!isSearchVisible) searchInput.setText("") else searchInput.requestFocus()
        }
        val sortIcon = topIconBtn(R.drawable.ic_sort) { showSortDialog() }
        val settingsIcon = topIconBtn(R.drawable.ic_settings) { openSettingsPage() }

        libraryTopBar.addView(logoIcon)
        libraryTopBar.addView(appTitle)
        libraryTopBar.addView(searchIcon)
        libraryTopBar.addView(sortIcon)
        libraryTopBar.addView(settingsIcon)
        libraryScreen.addView(libraryTopBar)

        // Expandable search bar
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
                    renderContent()
                }
            })
        }
        searchBarContainer.addView(searchInput)
        libraryScreen.addView(searchBarContainer)

        // Horizontal Pill Tabs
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

        // Subgroup back bar (hidden at top level)
        subBackBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(6))
            visibility = View.GONE
        }
        val subBackBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setPadding(dp(6), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener {
                selectedSubGroup = null
                selectedSubIsCustomPlaylist = false
                renderContent()
            }
        }
        subBackTitle = TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(16.5f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        subBackBar.addView(subBackBtn)
        subBackBar.addView(subBackTitle)
        libraryScreen.addView(subBackBar)

        // Middle area: Swipeable RecyclerView + Draggable A-Z Sidebar
        val midRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        libraryAdapter = LibraryAdapter(
            context = this,
            onFolderClick = { folder ->
                selectedSubGroup = folder
                selectedSubIsCustomPlaylist = false
                renderContent()
            },
            onPlaylistClick = { card ->
                if (card.isCreateAction) {
                    showCreateOrEditPlaylistDialog(null)
                } else {
                    selectedSubGroup = card.id
                    selectedSubIsCustomPlaylist = card.isCustom
                    renderContent()
                }
            },
            onPlaylistMenuClick = { card ->
                showCustomPlaylistMenu(card)
            },
            onGroupClick = { key ->
                selectedSubGroup = key
                selectedSubIsCustomPlaylist = false
                renderContent()
            },
            onTrackClick = { track, queueIdx ->
                if (currentRenderedQueue.isNotEmpty() && queueIdx in currentRenderedQueue.indices) {
                    musicService?.playQueue(currentRenderedQueue, queueIdx)
                    syncCurrentTrackUi(track)
                    renderContent()
                }
            },
            onTrackMenuClick = { track ->
                showTrackQuickTagDialog(track)
            }
        )

        libraryGridManager = GridLayoutManager(this, 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return when (libraryAdapter.getItemViewType(position)) {
                        LibraryAdapter.TYPE_FOLDER, LibraryAdapter.TYPE_PLAYLIST -> 1
                        else -> 2
                    }
                }
            }
        }

        libraryRecycler = RecyclerView(this).apply {
            layoutManager = libraryGridManager
            adapter = libraryAdapter
            setPadding(dp(12), dp(2), dp(4), dp(12))
            clipToPadding = false
            itemAnimator = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        attachHorizontalTabSwipe(libraryRecycler)

        // Draggable Right-Side A-Z Index Bar
        indexSidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(6), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        PinyinIndexer.LETTERS.forEach { ch ->
            val tv = TextView(this).apply {
                text = ch
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            indexSidebar.addView(tv)
        }
        setupDraggableIndexBar()

        midRow.addView(libraryRecycler)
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

    private fun attachHorizontalTabSwipe(rv: RecyclerView) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val minSwipePx = dp(52)
        var downX = 0f
        var downY = 0f
        var tracking = false

        rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x
                        downY = e.y
                        tracking = true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!tracking) return false
                        val dx = e.x - downX
                        val dy = e.y - downY
                        if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                            tracking = false
                        } else if (abs(dx) > minSwipePx && abs(dx) > abs(dy) * 1.5f) {
                            tracking = false
                            handleHorizontalSwipe(dx < 0)
                            return true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        tracking = false
                    }
                }
                return false
            }
        })
    }

    private fun handleHorizontalSwipe(swipeLeft: Boolean) {
        if (searchQuery.isNotEmpty()) return
        if (selectedSubGroup != null) {
            if (!swipeLeft) {
                selectedSubGroup = null
                selectedSubIsCustomPlaylist = false
                renderContent()
            }
            return
        }
        val curIdx = tabKeys.indexOf(currentTab)
        if (curIdx < 0) return
        val nextIdx = if (swipeLeft) (curIdx + 1).coerceAtMost(tabKeys.lastIndex) else (curIdx - 1).coerceAtLeast(0)
        if (nextIdx != curIdx) {
            currentTab = tabKeys[nextIdx]
            renderTabs()
            scrollTabIntoView(currentTab)
            renderContent()
        }
    }

    private fun scrollTabIntoView(tabKey: String) {
        val v = pillTabViews[tabKey] ?: return
        tabScroll.post {
            val targetX = (v.left - (tabScroll.width - v.width) / 2).coerceAtLeast(0)
            tabScroll.smoothScrollTo(targetX, 0)
        }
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
                        val targetPos = libraryAdapter.findPositionForLetter(letter)
                        if (targetPos >= 0) {
                            libraryGridManager.scrollToPositionWithOffset(targetPos, 0)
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

        // Cover Art Card (Tap to open Full-Screen Scrollable Lyrics!)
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

        // Title + Artist + Heart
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

        // 5 Quick Playlist Mood Buttons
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

        // Progress SeekBar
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

        // Playback controls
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

        // Bottom Bar: EQ | 0%~200% Volume Pill | PlayMode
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

        // --- Mode 2: Full-Screen Scrollable Lyrics Page (Lark-style) ---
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
            setPadding(dp(20), dp(8), dp(20), dp(16))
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
            setPadding(0, dp(6), 0, dp(10))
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
                currentTrack?.let { showLyricEditorDialog(it) }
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

        lyrAdapter = LyricListAdapter(this) { line ->
            if (line.timeMs >= 0L) {
                musicService?.player?.seekTo(line.timeMs)
            }
        }
        lyrRecycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = lyrAdapter
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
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
            reloadLibraryAsync()
        }
        addDivider(libCard)
        val folderCnt = store.getImportedFolders().size
        addClickRow(
            libCard,
            getString(R.string.btn_import_folder),
            getString(R.string.imported_folders_count, folderCnt)
        ) { pickFolderLauncher.launch(null) }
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
            lyrRecycler.post {
                (lyrRecycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(
                    currentActiveLyricIndex,
                    (lyrRecycler.height / 4).coerceAtLeast(dp(40))
                )
            }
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
            setOnClickListener {
                currentTrack?.let { showLyricEditorDialog(it) }
            }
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
                    0 -> showLyricEditorDialog(track)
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
        (subBackBar.getChildAt(0) as? ImageView)?.setColorFilter(t.textPrimary)
        subBackTitle.setTextColor(t.textPrimary)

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

        // Lyrics screen styling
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

        renderTabs()
        renderContent()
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

    private fun tabLabelOf(key: String): String = when (key) {
        "SONGS" -> getString(R.string.tab_songs)
        "PLAYLISTS" -> getString(R.string.tab_playlists)
        "FOLDERS" -> getString(R.string.tab_folders)
        "ARTISTS" -> getString(R.string.tab_artists)
        "ALBUMS" -> getString(R.string.tab_albums)
        "RECENT" -> getString(R.string.tab_recent)
        "MOST" -> getString(R.string.tab_most)
        "HAS_LYRIC" -> getString(R.string.tab_has_lyric)
        else -> key
    }

    private fun renderTabs() {
        val t = theme()
        pillTabRow.removeAllViews()
        pillTabViews.clear()
        tabKeys.forEach { key ->
            val active = currentTab == key
            val pill = TextView(this).apply {
                text = tabLabelOf(key)
                typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (active) Color.WHITE else t.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = roundedBg(
                    if (active) t.accent else (if (t.isDark) 0xFF282A33.toInt() else 0xFFFFFFFF.toInt()),
                    20
                )
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    currentTab = key
                    selectedSubGroup = null
                    selectedSubIsCustomPlaylist = false
                    renderTabs()
                    scrollTabIntoView(key)
                    renderContent()
                }
            }
            pillTabViews[key] = pill
            pillTabRow.addView(pill)
        }
    }

    private fun reloadLibraryAsync() {
        bgExecutor.execute {
            val loaded = mutableListOf<Track>()
            val seenUris = mutableSetOf<String>()
            val seenFolderTitleKeys = mutableSetOf<String>()

            // 1. Imported folders (SAF)
            store.getImportedFolders().forEach { folderUriStr ->
                val tree = DocumentFile.fromTreeUri(this, Uri.parse(folderUriStr)) ?: return@forEach
                val folderName = tree.name ?: getString(R.string.imported_folder_default)
                scanDocumentTree(tree, folderName, seenUris, seenFolderTitleKeys, loaded)
            }

            // 2. Auto-scan pure audio (skip videos, read DATA path for sibling .lrc)
            if (store.autoScanEnabled) {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
                    MediaStore.Audio.Media.MIME_TYPE,
                    MediaStore.Audio.Media.DATA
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

                        while (cursor.moveToNext()) {
                            val mime = cursor.getString(mimeCol) ?: ""
                            if (mime.startsWith("video/")) continue
                            val id = cursor.getLong(idCol)
                            val contentUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()).toString()
                            if (!seenUris.add(contentUri)) continue
                            val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown"
                            val folder = cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: getString(R.string.local_music_default)
                            val dedupKey = "${folder.lowercase(Locale.ROOT)}||${title.lowercase(Locale.ROOT)}"
                            if (!seenFolderTitleKeys.add(dedupKey)) continue
                            val filePath = if (dataCol >= 0) (cursor.getString(dataCol) ?: "") else ""
                            val trackId = "ms_$id"
                            if (!store.hasLyric(trackId) && filePath.isNotBlank()) {
                                val sib = LyricEngine.findSiblingLrcFast(filePath, title)
                                if (sib.isNotBlank()) store.saveLyric(trackId, sib)
                            }
                            loaded.add(
                                Track(
                                    id = trackId,
                                    title = title,
                                    artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() } ?: "Unknown",
                                    album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() } ?: folder,
                                    folderName = folder,
                                    uriString = contentUri,
                                    durationMs = cursor.getLong(durCol),
                                    filePath = filePath
                                )
                            )
                        }
                    }
                }
            }

            runOnUiThread {
                allTracks.clear()
                allTracks.addAll(loaded)
                renderContent()
            }
        }
    }

    private fun scanDocumentTree(
        dir: DocumentFile,
        folderName: String,
        seenUris: MutableSet<String>,
        seenKeys: MutableSet<String>,
        out: MutableList<Track>
    ) {
        val blockedExt = setOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "3gp", "ts", "m4v")
        val audioExt = setOf("mp3", "flac", "wav", "ogg", "m4a", "opus", "ape", "aac", "wma", "amr", "alac", "aiff", "dsf")
        val children = dir.listFiles()
        val lrcMap = mutableMapOf<String, Uri>()
        for (file in children) {
            if (file.isFile) {
                val n = file.name ?: continue
                if (n.endsWith(".lrc", ignoreCase = true)) {
                    lrcMap[n.substringBeforeLast('.').lowercase(Locale.ROOT)] = file.uri
                }
            }
        }
        for (file in children) {
            if (file.isDirectory) {
                scanDocumentTree(file, file.name ?: folderName, seenUris, seenKeys, out)
            } else if (file.isFile) {
                val name = file.name ?: continue
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in blockedExt) continue
                val mime = file.type ?: ""
                if (!mime.startsWith("audio/") && ext !in audioExt) continue
                val uriStr = file.uri.toString()
                if (!seenUris.add(uriStr)) continue
                val baseName = name.substringBeforeLast('.')
                val dedupKey = "${folderName.lowercase(Locale.ROOT)}||${baseName.lowercase(Locale.ROOT)}"
                if (!seenKeys.add(dedupKey)) continue
                val trackId = "doc_${uriStr.hashCode()}"
                if (!store.hasLyric(trackId)) {
                    lrcMap[baseName.lowercase(Locale.ROOT)]?.let { lrcUri ->
                        val text = LyricEngine.readUriText(this, lrcUri)
                        if (text.isNotBlank()) store.saveLyric(trackId, text)
                    }
                }
                out.add(
                    Track(
                        id = trackId,
                        title = baseName,
                        artist = folderName,
                        album = folderName,
                        folderName = folderName,
                        uriString = uriStr,
                        durationMs = 0L
                    )
                )
            }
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

    private fun renderContent() {
        val t = theme()
        val items = mutableListOf<LibraryItem>()

        // Strict accurate search: matches ONLY title, artist, album (NEVER folderName!)
        if (searchQuery.isNotEmpty()) {
            subBackBar.visibility = View.GONE
            val q = searchQuery
            val hits = allTracks.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.artist.contains(q, ignoreCase = true) ||
                    it.album.contains(q, ignoreCase = true)
            }.sortedWith(
                compareByDescending<Track> { it.title.startsWith(q, ignoreCase = true) }
                    .thenByDescending { it.title.contains(q, ignoreCase = true) }
                    .thenBy { it.title.lowercase(Locale.ROOT) }
            )
            currentRenderedQueue = hits
            items.add(LibraryItem.Header(getString(R.string.search_results, hits.size)))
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
            libraryAdapter.submit(items, t, store.sizeScaleMode)
            return
        }

        // Subgroup detail view
        if (selectedSubGroup != null) {
            val subKey = selectedSubGroup!!
            val groupTracks = when (currentTab) {
                "FOLDERS" -> allTracks.filter { it.folderName == subKey }
                "ARTISTS" -> allTracks.filter { it.artist == subKey }
                "ALBUMS" -> allTracks.filter { it.album == subKey }
                "PLAYLISTS" -> {
                    if (selectedSubIsCustomPlaylist) {
                        val ids = store.getCustomPlaylistTrackIds(subKey)
                        allTracks.filter { it.id in ids }
                    } else {
                        val tag = PlaylistTag.values().firstOrNull { it.key == subKey }
                        if (tag != null) allTracks.filter { it.id in store.getPlaylistIds(tag) } else emptyList()
                    }
                }
                else -> emptyList()
            }
            val labelText = if (currentTab == "PLAYLISTS") {
                if (selectedSubIsCustomPlaylist) {
                    val cp = store.getCustomPlaylists().firstOrNull { it.id == subKey }
                    if (cp != null) "${cp.icon} ${cp.name}" else subKey
                } else {
                    val tag = PlaylistTag.values().firstOrNull { it.key == subKey }
                    if (tag != null) "${tag.icon} ${getString(tag.labelResId)}" else subKey
                }
            } else {
                subKey
            }
            subBackBar.visibility = View.VISIBLE
            subBackTitle.text = "$labelText (${groupTracks.size})"

            val sorted = sortTracks(groupTracks)
            currentRenderedQueue = sorted
            if (sorted.isEmpty()) {
                items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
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
            libraryAdapter.submit(items, t, store.sizeScaleMode)
            libraryRecycler.scrollToPosition(0)
            return
        }

        subBackBar.visibility = View.GONE
        when (currentTab) {
            "FOLDERS" -> {
                items.add(
                    LibraryItem.Header(
                        title = getString(R.string.internal_storage),
                        actionText = "+ ${getString(R.string.btn_import_folder)}",
                        onAction = { pickFolderLauncher.launch(null) }
                    )
                )
                if (allTracks.isEmpty()) {
                    items.add(LibraryItem.EmptyHint(getString(R.string.empty_library)))
                } else {
                    val grouped = allTracks.groupBy { it.folderName }.entries.sortedWith(
                        compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.initialLetter(it.key) }
                            .thenBy { it.key.lowercase(Locale.ROOT) }
                    )
                    grouped.forEach { (folder, list) ->
                        items.add(
                            LibraryItem.FolderCard(
                                folderName = folder,
                                count = list.size,
                                preview1 = list.getOrNull(0)?.title,
                                preview2 = list.getOrNull(1)?.title,
                                indexLetter = PinyinIndexer.initialLetter(folder)
                            )
                        )
                    }
                }
            }
            "PLAYLISTS" -> {
                PlaylistTag.values().forEach { tag ->
                    items.add(
                        LibraryItem.PlaylistCard(
                            id = tag.key,
                            icon = tag.icon,
                            title = getString(tag.labelResId),
                            count = store.getPlaylistIds(tag).size,
                            isCustom = false
                        )
                    )
                }
                store.getCustomPlaylists().forEach { cp ->
                    items.add(
                        LibraryItem.PlaylistCard(
                            id = cp.id,
                            icon = cp.icon,
                            title = cp.name,
                            count = store.getCustomPlaylistTrackIds(cp.id).size,
                            isCustom = true
                        )
                    )
                }
                items.add(
                    LibraryItem.PlaylistCard(
                        id = "__CREATE__",
                        icon = "➕",
                        title = getString(R.string.create_playlist),
                        count = 0,
                        isCustom = false,
                        isCreateAction = true
                    )
                )
            }
            "ARTISTS" -> {
                val grouped = allTracks.groupBy { it.artist }.entries.sortedWith(
                    compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.initialLetter(it.key) }
                        .thenBy { it.key.lowercase(Locale.ROOT) }
                )
                items.add(LibraryItem.Header("${getString(R.string.tab_artists)} (${grouped.size})"))
                if (grouped.isEmpty()) {
                    items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
                } else {
                    grouped.forEach { (name, list) ->
                        items.add(
                            LibraryItem.GroupRow(
                                key = name,
                                badge = "🎤",
                                title = name,
                                subtitle = getString(R.string.tracks_count, list.size),
                                sampleUri = null,
                                indexLetter = PinyinIndexer.initialLetter(name)
                            )
                        )
                    }
                }
            }
            "ALBUMS" -> {
                val grouped = allTracks.groupBy { it.album }.entries.sortedWith(
                    compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.initialLetter(it.key) }
                        .thenBy { it.key.lowercase(Locale.ROOT) }
                )
                items.add(LibraryItem.Header("${getString(R.string.tab_albums)} (${grouped.size})"))
                if (grouped.isEmpty()) {
                    items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
                } else {
                    grouped.forEach { (name, list) ->
                        items.add(
                            LibraryItem.GroupRow(
                                key = name,
                                badge = "💿",
                                title = name,
                                subtitle = getString(R.string.tracks_count, list.size),
                                sampleUri = list.firstOrNull()?.uriString,
                                indexLetter = PinyinIndexer.initialLetter(name)
                            )
                        )
                    }
                }
            }
            else -> {
                val tracks = when (currentTab) {
                    "RECENT" -> {
                        val order = store.getRecentIds()
                        allTracks.filter { it.id in order }.sortedBy { order.indexOf(it.id) }
                    }
                    "MOST" -> allTracks.sortedByDescending { store.getPlayCount(it.id) }
                    "HAS_LYRIC" -> sortTracks(allTracks.filter { store.hasLyric(it.id) })
                    else -> sortTracks(allTracks)
                }
                currentRenderedQueue = tracks
                items.add(LibraryItem.Header("${tabLabelOf(currentTab)} (${tracks.size})"))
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
            }
        }

        libraryAdapter.submit(items, t, store.sizeScaleMode)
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
                renderContent()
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
                    renderContent()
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
                        renderContent()
                    }
                    which < builtIns.size + customs.size -> {
                        val cp = customs[which - builtIns.size]
                        val added = store.toggleCustomPlaylistTrack(cp.id, track.id)
                        val msg = if (added) getString(R.string.added_to, cp.icon, cp.name)
                        else getString(R.string.removed_from, cp.icon, cp.name)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        renderContent()
                    }
                    which == builtIns.size + customs.size -> {
                        showLyricEditorDialog(track)
                    }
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
                    1 -> if (track != null) showLyricEditorDialog(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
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

    private fun showLyricEditorDialog(track: Track) {
        val editor = EditText(this).apply {
            setText(store.getLyric(track.id))
            hint = "[00:00.00] LRC..."
            minLines = 8
        }
        AlertDialog.Builder(this)
            .setTitle("${getString(R.string.btn_lyric)} - ${track.title}")
            .setView(editor)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val raw = editor.text.toString()
                store.saveLyric(track.id, raw)
                if (currentTrack?.id == track.id) {
                    applyLyricsToUi(raw)
                }
                renderContent()
                Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(getString(R.string.import_lrc_btn)) { _, _ ->
                lyricImportTargetTrack = track
                importLrcLauncher.launch(arrayOf("*/*"))
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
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
                renderContent()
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
        handler.removeCallbacks(tickRunnable)
        sleepRunnable?.let { handler.removeCallbacks(it) }
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        super.onDestroy()
    }
}
