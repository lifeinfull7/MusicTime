package com.musictime.player

import android.Manifest
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcelable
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
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
import androidx.recyclerview.widget.ItemTouchHelper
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
        const val EXTRA_LAUNCH_FROM_TILE = "com.musictime.player.LAUNCH_FROM_TILE"
    }

    private val tabKeys = listOf("SONGS", "PLAYLISTS", "FOLDERS", "ARTISTS", "ALBUMS")

    private lateinit var store: LocalStore
    private var musicService: MusicPlaybackService? = null
    private var serviceBound = false
    private var autoPlayTriggered = false
    private val exitAppCallback: () -> Unit = { runOnUiThread { exitBackgroundNow() } }

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val allTracks = mutableListOf<Track>()
    private var isScanning = false
    private var isHydratingCache = false

    private var currentTrack: Track? = null
    private var currentLyrics: List<LyricLine> = emptyList()
    private var currentActiveLyricIndex = -1
    private var lastManualLyricScrollMs = 0L
    private var currentDynamicPalette: DynamicPalette? = null

    private var currentSort = SortMode.AZ
    private var currentTabIndex = TAB_FOLDERS
    private var searchQuery = ""
    private var isSearchVisible = false
    private var isNowPlayingOpen = false
    private var isLyricsPageOpen = false
    private var isSettingsOpen = false
    private var isLyricEditorOpen = false
    private var userSeekingProgress = false

    // Anti-misclick state while ViewPager2 is dragging/settling
    private var pagerScrollState = ViewPager2.SCROLL_STATE_IDLE
    private var lastPagerScrollEndMs = 0L
    private fun canAcceptCardClick(): Boolean {
        return pagerScrollState == ViewPager2.SCROLL_STATE_IDLE &&
            (System.currentTimeMillis() - lastPagerScrollEndMs) > 130L
    }

    // Batch multi-select state (supports Tracks, Folders, Artists, Albums!)
    private var isSelectionMode = false
    private var selectionKind = "TRACK" // "TRACK", "FOLDER", "ARTIST", "ALBUM"
    private val selectedTrackIds = linkedSetOf<String>()
    private val selectedGroupKeys = linkedSetOf<String>()

    // Per-tab drill-down states
    private var selectedPlaylistId: String? = null
    private var selectedPlaylistIsCustom = false
    private var selectedFolderPath: String? = null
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

    // Mini player + Batch Action Bar
    private lateinit var miniBar: LinearLayout
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlayBtn: ImageView
    private lateinit var miniNextBtn: ImageView
    private lateinit var batchBar: LinearLayout
    private lateinit var batchCountTv: TextView
    private lateinit var batchRemovePlBtn: TextView

    // Full-screen Now Playing page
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
    private lateinit var npQueueBtn: ImageView
    private lateinit var npSpeedPillBtn: TextView
    private lateinit var npAbPillBtn: TextView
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
    private lateinit var lyrOffsetLabel: TextView
    private lateinit var lyrOffsetRow: LinearLayout
    private lateinit var lyrRecycler: RecyclerView
    private lateinit var lyrLayoutManager: LinearLayoutManager
    private lateinit var lyrAdapter: LyricListAdapter
    private lateinit var lyrEmptyBox: LinearLayout

    // Full-screen Scrollable Lyric Editor page
    private lateinit var lyricEditorScreen: LinearLayout
    private lateinit var lyricEditorTitle: TextView
    private lateinit var lyricEditorInput: EditText
    private var lyricEditorTrack: Track? = null

    // Full-screen Clean Settings page
    private lateinit var settingsScreen: LinearLayout
    private lateinit var settingsContent: LinearLayout
    private var settingsStatsTodayTv: TextView? = null
    private var settingsStatsPlayTv: TextView? = null
    private var settingsStatsOpenTv: TextView? = null
    private var isUpdatingVolumeSlider = false

    private var lyricImportTargetTrack: Track? = null
    private var lyricExportTargetTrack: Track? = null

    inner class TabPageHolder(val tabIndex: Int) {
        val root = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val swipeHost = DirectionalSwipeHost(this@MainActivity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        inner class LayerView(val key: String) {
            val container = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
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
            val adapter = LibraryAdapter(
                context = this@MainActivity,
                onFolderClick = { card ->
                    if (isSelectionMode && selectionKind == "FOLDER") {
                        toggleGroupSelection("FOLDER", card.key)
                    } else if (!isSelectionMode) {
                        selectedFolderPath = card.key
                        renderTab(TAB_FOLDERS, resetScrollToTop = true)
                    }
                },
                onFolderLongClick = { card ->
                    enterGroupSelectionMode("FOLDER", card.key)
                },
                onPlaylistClick = { card ->
                    if (card.isCreateAction) {
                        showCreateOrEditPlaylistDialog(null)
                    } else {
                        selectedPlaylistId = card.id
                        selectedPlaylistIsCustom = card.isCustom
                        renderTab(TAB_PLAYLISTS, resetScrollToTop = true)
                    }
                },
                onPlaylistMenuClick = { card -> showCustomPlaylistMenu(card) },
                onArtistClick = { artist ->
                    if (isSelectionMode && selectionKind == "ARTIST") {
                        toggleGroupSelection("ARTIST", artist)
                    } else if (!isSelectionMode) {
                        selectedArtist = artist
                        renderTab(TAB_ARTISTS, resetScrollToTop = true)
                    }
                },
                onArtistLongClick = { artist ->
                    enterGroupSelectionMode("ARTIST", artist)
                },
                onAlbumClick = { album ->
                    if (isSelectionMode && selectionKind == "ALBUM") {
                        toggleGroupSelection("ALBUM", album)
                    } else if (!isSelectionMode) {
                        selectedAlbum = album
                        renderTab(TAB_ALBUMS, resetScrollToTop = true)
                    }
                },
                onAlbumLongClick = { album ->
                    enterGroupSelectionMode("ALBUM", album)
                },
                canClick = { canAcceptCardClick() },
                onTrackClick = { track, queueIdx ->
                    if (isSelectionMode) {
                        toggleTrackSelection(track.id)
                    } else if (renderedQueue.isNotEmpty() && queueIdx in renderedQueue.indices) {
                        musicService?.playQueue(renderedQueue, queueIdx)
                        syncCurrentTrackUi(track)
                        renderAllTabs(preserveScroll = true)
                    }
                },
                onTrackLongClick = { track ->
                    enterSelectionMode(track.id)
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
                adapter = this@LayerView.adapter
                setPadding(dp(10), dp(2), dp(4), dp(12))
                clipToPadding = false
                itemAnimator = null
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }
            var savedLayoutState: Parcelable? = null
            var hasRendered: Boolean = false
            var renderedThemeId: Int = -1
            var renderedScaleMode: Int = -1
            var renderedTrackCount: Int = -1
            var renderedSelectionMode: Boolean = false

            init {
                subBackBar.addView(subBackBtn)
                subBackBar.addView(subBackTitle)
                container.addView(subBackBar)
                container.addView(recycler)
            }
        }

        private val layerMap = LinkedHashMap<String, LayerView>()
        private var activeKey: String = "ROOT"
        var renderedQueue: List<Track> = emptyList()

        private fun getOrCreateLayer(key: String): LayerView {
            return layerMap.getOrPut(key) {
                LayerView(key).also { lv ->
                    lv.container.visibility = View.INVISIBLE
                    swipeHost.addView(lv.container)
                }
            }
        }

        fun activeLayer(): LayerView = getOrCreateLayer(activeKey)

        fun switchToLayer(targetKey: String, dropKey: String? = null) {
            if (activeKey != targetKey && dropKey == null) {
                layerMap[activeKey]?.let { cur ->
                    cur.recycler.stopScroll()
                    cur.savedLayoutState = cur.gridManager.onSaveInstanceState()
                }
            }
            if (dropKey != null && dropKey != targetKey) {
                layerMap.remove(dropKey)?.let { old ->
                    swipeHost.removeView(old.container)
                }
            }
            getOrCreateLayer(targetKey)
            for ((k, lv) in layerMap) {
                lv.container.visibility = if (k == targetKey) View.VISIBLE else View.INVISIBLE
            }
            activeKey = targetKey
            // Keep cache lean (retain current root + active hierarchy)
            if (layerMap.size > 10) {
                val rootPrefix = "ROOT"
                val iter = layerMap.entries.iterator()
                while (iter.hasNext() && layerMap.size > 10) {
                    val e = iter.next()
                    if (e.key != activeKey && !e.key.startsWith(rootPrefix)) {
                        swipeHost.removeView(e.value.container)
                        iter.remove()
                    }
                }
            }
        }

        fun clearAllLayers() {
            for (lv in layerMap.values) {
                swipeHost.removeView(lv.container)
            }
            layerMap.clear()
        }

        val subBackBar: LinearLayout get() = getOrCreateLayer(activeKey).subBackBar
        val subBackBtn: ImageView get() = getOrCreateLayer(activeKey).subBackBtn
        val subBackTitle: TextView get() = getOrCreateLayer(activeKey).subBackTitle
        val adapter: LibraryAdapter get() = getOrCreateLayer(activeKey).adapter
        val gridManager: GridLayoutManager get() = getOrCreateLayer(activeKey).gridManager
        val recycler: RecyclerView get() = getOrCreateLayer(activeKey).recycler

        init {
            root.addView(swipeHost)
            switchToLayer(currentScrollKeyForTab(tabIndex))
        }
    }

    private fun currentScrollKeyForTab(tabIndex: Int): String = when (tabIndex) {
        TAB_PLAYLISTS -> if (selectedPlaylistId == null) "ROOT" else "PL:$selectedPlaylistId"
        TAB_FOLDERS -> if (selectedFolderPath.isNullOrEmpty()) "ROOT_${store.folderViewMode}" else "DIR:$selectedFolderPath"
        TAB_ARTISTS -> if (selectedArtist == null) "ROOT" else "ART:$selectedArtist"
        TAB_ALBUMS -> if (selectedAlbum == null) "ROOT" else "ALB:$selectedAlbum"
        else -> "ROOT"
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
            val page = pageHolders[position]
            val layer = page?.activeLayer()
            val t = theme()
            if (layer != null &&
                layer.hasRendered &&
                !isHydratingCache &&
                layer.renderedTrackCount == allTracks.size &&
                layer.renderedThemeId == t.id &&
                layer.renderedScaleMode == store.sizeScaleMode &&
                layer.renderedSelectionMode == isSelectionMode
            ) {
                return
            }
            renderTab(position)
        }
        inner class PageVH(view: View) : RecyclerView.ViewHolder(view)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicPlaybackService.LocalBinder
            musicService = binder.getService()
            serviceBound = true
            musicService?.setMixPlaybackEnabled(store.allowMixPlayback)
            musicService?.setFollowSystemVolume(store.followSystemVolume)
            musicService?.setAntiDuckMode(store.antiDuckEnabled)
            musicService?.setGaplessSkipSilence(store.gaplessSkipSilenceEnabled)
            musicService?.setPlaybackSpeedAndPitch(store.playbackSpeed, store.playbackPitch)
            musicService?.setIndependentVolume(store.volumePercent)
            musicService?.setBassStrength(store.bassBoostStrength)
            musicService?.onTrackChangedListener = { track ->
                runOnUiThread {
                    syncCurrentTrackUi(track)
                    renderAllTabs(preserveScroll = true)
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
            musicService?.onSystemVolumeChangedListener = { _, _ ->
                runOnUiThread { syncVolumeSliderUi() }
            }
            musicService?.currentTrack?.let { syncCurrentTrackUi(it) }
            updatePlayPauseIcons(musicService?.player?.isPlaying == true)
            syncVolumeSliderUi()
            updateAbPillText()
            updateSpeedPillText()
            tryAutoPlayOnLaunch()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            musicService = null
        }
    }

    private val pickFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.onFailure {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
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
                renderAllTabs(preserveScroll = true)
                Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.restore_fail), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val exportLrcLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        val target = lyricExportTargetTrack ?: currentTrack
        if (uri != null && target != null) {
            val raw = store.getLyric(target.id)
            if (raw.isBlank()) {
                Toast.makeText(this, getString(R.string.no_lyric_to_export), Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            val offset = store.getLyricOffsetMs(target.id)
            val content = LyricEngine.formatForExport(raw, offset)
            val ok = LocalBackupManager.writeBackup(this, uri, content)
            Toast.makeText(this, getString(if (ok) R.string.export_lrc_ok else R.string.backup_fail), Toast.LENGTH_SHORT).show()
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
                    musicService?.setMixPlaybackEnabled(store.allowMixPlayback)
                    musicService?.setFollowSystemVolume(store.followSystemVolume)
            musicService?.setAntiDuckMode(store.antiDuckEnabled)
                    musicService?.setGaplessSkipSilence(store.gaplessSkipSilenceEnabled)
                    musicService?.setPlaybackSpeedAndPitch(store.playbackSpeed, store.playbackPitch)
                    musicService?.setIndependentVolume(store.volumePercent)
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
                    val offset = currentTrack?.let { store.getLyricOffsetMs(it.id) } ?: 0L
                    val idx = LyricEngine.findActiveIndex(currentLyrics, pos, offset)
                    if (idx != currentActiveLyricIndex && idx in currentLyrics.indices) {
                        currentActiveLyricIndex = idx
                        lyrAdapter.updateActive(idx)
                        if (isLyricsPageOpen && System.currentTimeMillis() - lastManualLyricScrollMs > 3000L) {
                            centerLyricLine(idx, smooth = true)
                        }
                        val lineObj = currentLyrics[idx]
                        val overlayStr = if (lineObj.subText.isNotBlank()) "${lineObj.text}\n${lineObj.subText}" else lineObj.text
                        if (LyricOverlayService.isShowing && overlayStr.isNotEmpty()) {
                            runCatching {
                                startService(Intent(this@MainActivity, LyricOverlayService::class.java).apply {
                                    action = LyricOverlayService.ACTION_UPDATE_TEXT
                                    putExtra(LyricOverlayService.EXTRA_TEXT, overlayStr)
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

    // 1-second foreground open-time ticker & live stats refresh
    private val statsTickRunnable = object : Runnable {
        override fun run() {
            store.addAppOpenSecond()
            if (isSettingsOpen) {
                val s = musicService?.store ?: store
                settingsStatsTodayTv?.text = formatSeconds(s.getTodayPlaySeconds())
                settingsStatsPlayTv?.text = formatSeconds(s.totalPlaySeconds)
                settingsStatsOpenTv?.text = formatSeconds(store.appOpenSeconds)
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LocalStore(this)
        MusicPlaybackService.onExitAppListener = exitAppCallback
        val launchedFromTile = intent?.getBooleanExtra(EXTRA_LAUNCH_FROM_TILE, false) == true
        if (savedInstanceState != null && !launchedFromTile) {
            autoPlayTriggered = true
        }
        isHydratingCache = true
        isScanning = true

        buildRootUi()
        applyTheme(renderTabs = false)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isSelectionMode -> exitSelectionMode()
                    isLyricEditorOpen -> closeLyricEditor()
                    isSettingsOpen -> closeSettingsPage()
                    isNowPlayingOpen && isLyricsPageOpen -> closeLyricsMode()
                    isNowPlayingOpen -> closeNowPlaying()
                    isSearchVisible && searchQuery.isNotEmpty() -> searchInput.setText("")
                    isSearchVisible -> {
                        isSearchVisible = false
                        hideSoftKeyboard(searchInput)
                        searchBarContainer.visibility = View.GONE
                        searchRecycler.visibility = View.GONE
                        viewPager.visibility = View.VISIBLE
                    }
                    hasSubStateInTab(currentTabIndex) -> stepBackInTab(currentTabIndex)
                    else -> finish()
                }
            }
        })

        // Kick off background cache read & pinyin warm-up immediately (zero main-thread blocking)
        hydrateCacheAsync()
        installCrashRecorder()

        // Defer service startup, permissions, and full MediaStore/SAF scan until right after first frame renders
        rootFrame.post {
            if (isFinishing || isDestroyed) return@post
            requestNeededPermissions()
            val svcIntent = Intent(this, MusicPlaybackService::class.java)
            runCatching { startService(svcIntent) }
            runCatching { bindService(svcIntent, serviceConnection, BIND_AUTO_CREATE) }
            reloadLibraryAsync()
            handler.post(fastSyncRunnable)
            handler.post(statsTickRunnable)
        }
    }

    private fun hydrateCacheAsync() {
        bgExecutor.execute {
            val cached = filterVisibleTracks(store.loadCachedTracks())
            if (cached.isNotEmpty()) {
                PinyinIndexer.warmUp(cached)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isHydratingCache = false
                if (cached.isNotEmpty() && allTracks.isEmpty()) {
                    allTracks.addAll(cached)
                    renderActiveThenDeferredTabs(preserveScroll = true)
                    tryAutoPlayOnLaunch()
                } else {
                    renderTab(currentTabIndex, preserveCurrentScroll = true)
                }
            }
        }
    }

    private fun renderActiveThenDeferredTabs(preserveScroll: Boolean = true) {
        val active = currentTabIndex
        renderTab(active, preserveCurrentScroll = preserveScroll)
        handler.post {
            if (isFinishing || isDestroyed) return@post
            for (i in tabKeys.indices) {
                if (i != active) {
                    renderTab(i, preserveCurrentScroll = preserveScroll)
                }
            }
        }
    }

    private fun installCrashRecorder() {
        val crashFile = File(filesDir, "last_crash.txt")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            runCatching {
                val txt = android.util.Log.getStackTraceString(ex)
                crashFile.writeText(txt, Charsets.UTF_8)
            }
            prev?.uncaughtException(thread, ex)
        }
        bgExecutor.execute {
            if (crashFile.exists()) {
                val trace = runCatching { crashFile.readText(Charsets.UTF_8) }.getOrDefault("")
                runCatching { crashFile.delete() }
                if (trace.isNotBlank()) {
                    handler.postDelayed({
                        if (isFinishing || isDestroyed) return@postDelayed
                        runCatching {
                            AlertDialog.Builder(this)
                                .setTitle(getString(R.string.crash_dialog_title))
                                .setMessage(trace.take(1500))
                                .setPositiveButton(getString(R.string.copy_log)) { _, _ ->
                                    val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("MusicTimeCrash", trace))
                                    Toast.makeText(this, getString(R.string.copied_toast), Toast.LENGTH_SHORT).show()
                                }
                                .setNegativeButton(getString(R.string.ok), null)
                                .show()
                        }
                    }, 600L)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_LAUNCH_FROM_TILE, false)) {
            handleTileLaunchAutoPlay()
        }
    }

    private fun handleTileLaunchAutoPlay() {
        if (!store.autoPlayOnLaunch) return
        autoPlayTriggered = false
        val svc = musicService
        if (svc == null) {
            val svcIntent = Intent(this, MusicPlaybackService::class.java)
            runCatching { startService(svcIntent) }
            runCatching { bindService(svcIntent, serviceConnection, BIND_AUTO_CREATE) }
        } else {
            tryAutoPlayOnLaunch()
        }
    }

    private fun exitBackgroundNow() {
        store.flushStatsNow()
        handler.removeCallbacks(fastSyncRunnable)
        handler.removeCallbacks(statsTickRunnable)
        sleepRunnable?.let { handler.removeCallbacks(it) }
        if (serviceBound) {
            runCatching { unbindService(serviceConnection) }
            serviceBound = false
        }
        musicService = null
        if (!isFinishing && !isDestroyed) {
            finishAndRemoveTask()
        }
    }

    override fun onPause() {
        super.onPause()
        store.flushStatsNow()
    }

    override fun onStop() {
        super.onStop()
        store.flushStatsNow()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) reloadLibraryAsync()
    }

    private fun tryAutoPlayOnLaunch() {
        if (autoPlayTriggered || !store.autoPlayOnLaunch) return
        val svc = musicService ?: return
        if (svc.player.isPlaying) {
            autoPlayTriggered = true
            return
        }
        val existingTrack = svc.currentTrack
        if (existingTrack != null) {
            autoPlayTriggered = true
            svc.playWithOptionalFade()
            syncCurrentTrackUi(existingTrack)
            updatePlayPauseIcons(true)
            return
        }
        if (allTracks.isEmpty()) return
        autoPlayTriggered = true
        val sorted = sortTracks(allTracks)
        val lastId = store.lastTrackId
        val idx = sorted.indexOfFirst { it.id == lastId }
        val startIdx = if (idx >= 0) idx else 0
        val startPos = if (idx >= 0) store.lastTrackPosMs else 0L
        svc.playQueue(sorted, startIdx, startPos)
        syncCurrentTrackUi(sorted[startIdx])
        renderAllTabs(preserveScroll = true)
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
                hideSoftKeyboard(searchInput)
                searchInput.setText("")
                searchRecycler.visibility = View.GONE
                viewPager.visibility = View.VISIBLE
            } else {
                showSoftKeyboard(searchInput)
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
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    hideSoftKeyboard(v)
                    true
                } else {
                    false
                }
            }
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

        // Horizontal 5-Pill Tab Bar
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

        // Middle Area: ViewPager2 + Search Overlay + Draggable A-Z Sidebar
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
            offscreenPageLimit = 1
            adapter = TabPagerAdapter()
            setCurrentItem(currentTabIndex, false)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageScrollStateChanged(state: Int) {
                    if (pagerScrollState != ViewPager2.SCROLL_STATE_IDLE && state == ViewPager2.SCROLL_STATE_IDLE) {
                        lastPagerScrollEndMs = System.currentTimeMillis()
                    }
                    pagerScrollState = state
                }
                override fun onPageSelected(position: Int) {
                    currentTabIndex = position
                    updateTabPillsVisual()
                    scrollTabIntoView(position)
                    updateBatchBarVisibility()
                    updateIndexSidebarAppearance()
                }
            })
        }

        searchAdapter = LibraryAdapter(
            context = this,
            onFolderClick = {},
            onFolderLongClick = {},
            onPlaylistClick = {},
            onPlaylistMenuClick = {},
            onArtistClick = {},
            onArtistLongClick = {},
            onAlbumClick = {},
            onAlbumLongClick = {},
            onTrackClick = { track, queueIdx ->
                if (isSelectionMode) {
                    toggleTrackSelection(track.id)
                } else if (searchRenderedQueue.isNotEmpty() && queueIdx in searchRenderedQueue.indices) {
                    hideSoftKeyboard(searchInput)
                    musicService?.playQueue(searchRenderedQueue, queueIdx)
                    syncCurrentTrackUi(track)
                    updateSearchOverlay()
                }
            },
            onTrackLongClick = { track -> enterSelectionMode(track.id) },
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

        // Bottom container holding Mini-Player Bar OR Batch Multi-Select Bar
        val bottomDock = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Floating Mini-Player Bar
        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(68)).apply {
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

        // Batch Multi-Select Action Bar
        batchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(68)).apply {
                setMargins(dp(10), dp(4), dp(10), dp(10))
            }
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
        batchCountTv = TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(6), 0, dp(8), 0)
        }
        fun batchBtn(label: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(dp(9), dp(7), dp(9), dp(7))
                background = roundedBg(0x33FFFFFF, 14)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener { onClick() }
            }
        }
        val batchScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val batchBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val batchAllBtn = batchBtn(getString(R.string.batch_select_all)) { selectAllInCurrentView() }
        val batchAddPlBtn = batchBtn(getString(R.string.batch_add_playlist)) { showBatchAddToPlaylistDialog() }
        val batchPlayNextBtn = batchBtn(getString(R.string.play_next_action)) { batchPlayNext() }
        val batchQueueBtn = batchBtn(getString(R.string.batch_add_queue)) { batchAddToQueue() }
        batchRemovePlBtn = batchBtn(getString(R.string.batch_remove_playlist)) { batchRemoveFromCurrentPlaylist() }
        val batchExitBtn = batchBtn(getString(R.string.cancel)) { exitSelectionMode() }

        batchBtnRow.addView(batchAllBtn)
        batchBtnRow.addView(batchAddPlBtn)
        batchBtnRow.addView(batchPlayNextBtn)
        batchBtnRow.addView(batchQueueBtn)
        batchBtnRow.addView(batchRemovePlBtn)
        batchBtnRow.addView(batchExitBtn)
        batchScroll.addView(batchBtnRow)
        batchBar.addView(batchCountTv)
        batchBar.addView(batchScroll)

        bottomDock.addView(miniBar)
        bottomDock.addView(batchBar)
        libraryScreen.addView(bottomDock)
    }

    private fun enterSelectionMode(firstTrackId: String) {
        isSelectionMode = true
        selectionKind = "TRACK"
        selectedGroupKeys.clear()
        selectedTrackIds.clear()
        selectedTrackIds.add(firstTrackId)
        updateBatchBarVisibility()
        renderAllTabs(preserveScroll = true)
        if (searchQuery.isNotEmpty()) updateSearchOverlay()
    }

    private fun enterGroupSelectionMode(kind: String, firstKey: String) {
        isSelectionMode = true
        selectionKind = kind
        selectedTrackIds.clear()
        selectedGroupKeys.clear()
        selectedGroupKeys.add(firstKey)
        updateBatchBarVisibility()
        renderAllTabs(preserveScroll = true)
    }

    private fun toggleTrackSelection(trackId: String) {
        if (selectedTrackIds.contains(trackId)) selectedTrackIds.remove(trackId) else selectedTrackIds.add(trackId)
        if (selectedTrackIds.isEmpty()) {
            exitSelectionMode()
            return
        }
        updateBatchBarVisibility()
        renderAllTabs(preserveScroll = true)
        if (searchQuery.isNotEmpty()) updateSearchOverlay()
    }

    private fun toggleGroupSelection(kind: String, key: String) {
        if (selectionKind != kind) return
        if (selectedGroupKeys.contains(key)) selectedGroupKeys.remove(key) else selectedGroupKeys.add(key)
        if (selectedGroupKeys.isEmpty()) {
            exitSelectionMode()
            return
        }
        updateBatchBarVisibility()
        renderAllTabs(preserveScroll = true)
    }

    private fun exitSelectionMode() {
        isSelectionMode = false
        selectionKind = "TRACK"
        selectedTrackIds.clear()
        selectedGroupKeys.clear()
        updateBatchBarVisibility()
        renderAllTabs(preserveScroll = true)
        if (searchQuery.isNotEmpty()) updateSearchOverlay()
    }

    private fun resolveSelectedTracks(): List<Track> {
        return when (selectionKind) {
            "TRACK" -> allTracks.filter { it.id in selectedTrackIds }
            "FOLDER" -> allTracks.filter { tr ->
                val fp = tr.folderPath.ifBlank { tr.folderName }.trim('/')
                selectedGroupKeys.any { k ->
                    val nk = k.trim('/')
                    fp == nk || fp.startsWith("$nk/")
                }
            }
            "ARTIST" -> allTracks.filter { it.artist in selectedGroupKeys }
            "ALBUM" -> allTracks.filter { it.album in selectedGroupKeys }
            else -> emptyList()
        }
    }

    private fun updateBatchBarVisibility() {
        if (!isSelectionMode) {
            batchBar.visibility = View.GONE
            miniBar.visibility = View.VISIBLE
            return
        }
        miniBar.visibility = View.GONE
        batchBar.visibility = View.VISIBLE
        batchBar.background = roundedBg(theme().accent, 22)
        val count = if (selectionKind == "TRACK") selectedTrackIds.size else selectedGroupKeys.size
        batchCountTv.text = getString(R.string.batch_selected_count, count)
        val inEditablePlaylist = selectionKind == "TRACK" &&
            currentTabIndex == TAB_PLAYLISTS &&
            selectedPlaylistId != null &&
            selectedPlaylistId != SMART_RECENT &&
            selectedPlaylistId != SMART_MOST &&
            selectedPlaylistId != SMART_LYRIC
        batchRemovePlBtn.visibility = if (inEditablePlaylist) View.VISIBLE else View.GONE
    }

    private fun selectAllInCurrentView() {
        if (selectionKind != "TRACK") {
            val allKeys = when (selectionKind) {
                "ARTIST" -> allTracks.map { it.artist }.distinct()
                "ALBUM" -> allTracks.map { it.album }.distinct()
                "FOLDER" -> allTracks.map { it.folderPath.ifBlank { it.folderName } }.distinct()
                else -> emptyList()
            }
            if (allKeys.isEmpty()) return
            if (allKeys.all { it in selectedGroupKeys }) {
                exitSelectionMode()
            } else {
                selectedGroupKeys.addAll(allKeys)
                updateBatchBarVisibility()
                renderAllTabs(preserveScroll = true)
            }
            return
        }
        val visibleTracks = if (searchQuery.isNotEmpty()) {
            searchRenderedQueue
        } else {
            pageHolders[currentTabIndex]?.renderedQueue ?: emptyList()
        }
        if (visibleTracks.isEmpty()) return
        val allIds = visibleTracks.map { it.id }
        if (allIds.all { it in selectedTrackIds }) {
            selectedTrackIds.clear()
            exitSelectionMode()
        } else {
            selectedTrackIds.addAll(allIds)
            updateBatchBarVisibility()
            renderAllTabs(preserveScroll = true)
            if (searchQuery.isNotEmpty()) updateSearchOverlay()
        }
    }

    private fun showBatchAddToPlaylistDialog() {
        val targetTracks = resolveSelectedTracks()
        if (targetTracks.isEmpty()) return
        val targetIds = targetTracks.map { it.id }
        val builtIns = PlaylistTag.values()
        val customs = store.getCustomPlaylists()
        val items = mutableListOf<String>()
        items.add("➕ ${getString(R.string.create_playlist)}")
        builtIns.forEach { tag ->
            val cnt = store.getPlaylistIds(tag).size
            items.add("${tag.icon} ${getString(tag.labelResId)} ($cnt)")
        }
        customs.forEach { cp ->
            val cnt = store.getCustomPlaylistTrackIds(cp.id).size
            items.add("${cp.icon} ${cp.name} ($cnt)")
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.add_to_playlist))
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which == 0 -> {
                        showCreateOrEditPlaylistDialog(null)
                    }
                    which <= builtIns.size -> {
                        val tag = builtIns[which - 1]
                        store.addTracksToPlaylistTag(tag, targetIds)
                        Toast.makeText(this, getString(R.string.batch_done_added, targetIds.size, getString(tag.labelResId)), Toast.LENGTH_SHORT).show()
                        exitSelectionMode()
                    }
                    else -> {
                        val cp = customs[which - 1 - builtIns.size]
                        store.addTracksToCustomPlaylist(cp.id, targetIds)
                        Toast.makeText(this, getString(R.string.batch_done_added, targetIds.size, cp.name), Toast.LENGTH_SHORT).show()
                        exitSelectionMode()
                    }
                }
            }
            .show()
    }

    private fun batchPlayNext() {
        val tracks = resolveSelectedTracks()
        if (tracks.isEmpty()) return
        musicService?.playNextList(tracks)
        Toast.makeText(this, getString(R.string.play_next_done), Toast.LENGTH_SHORT).show()
        exitSelectionMode()
    }

    private fun batchAddToQueue() {
        val tracks = resolveSelectedTracks()
        if (tracks.isEmpty()) return
        musicService?.addTracksToQueueEnd(tracks)
        Toast.makeText(this, getString(R.string.added_to_queue_count, tracks.size), Toast.LENGTH_SHORT).show()
        exitSelectionMode()
    }

    private fun batchRemoveFromCurrentPlaylist() {
        val plId = selectedPlaylistId ?: return
        if (selectedTrackIds.isEmpty()) return
        if (selectedPlaylistIsCustom) {
            store.removeTracksFromCustomPlaylist(plId, selectedTrackIds)
        } else {
            val tag = PlaylistTag.values().firstOrNull { it.key == plId } ?: return
            store.removeTracksFromPlaylistTag(tag, selectedTrackIds)
        }
        Toast.makeText(this, getString(R.string.batch_done_removed, selectedTrackIds.size), Toast.LENGTH_SHORT).show()
        exitSelectionMode()
    }

    private fun showSoftKeyboard(target: EditText) {
        target.isFocusable = true
        target.isFocusableInTouchMode = true
        target.requestFocus()
        target.postDelayed({
            if (isSearchVisible) {
                target.requestFocus()
                target.setSelection(target.text?.length ?: 0)
                val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 60L)
    }

    private fun hideSoftKeyboard(target: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(target.windowToken, 0)
        target.clearFocus()
    }

    private fun activeIndexAvailableLetters(): Set<String> {
        return if (searchQuery.isNotEmpty()) {
            searchAdapter.availableLetters()
        } else {
            pageHolders[currentTabIndex]?.adapter?.availableLetters().orEmpty()
        }
    }

    private fun updateIndexSidebarAppearance(activeLetter: String? = null) {
        if (!::indexSidebar.isInitialized) return
        val t = theme()
        val available = activeIndexAvailableLetters()
        val count = minOf(indexSidebar.childCount, PinyinIndexer.LETTERS.size)
        for (i in 0 until count) {
            val tv = indexSidebar.getChildAt(i) as? TextView ?: continue
            val ch = PinyinIndexer.LETTERS[i]
            when {
                ch == activeLetter -> {
                    tv.setTextColor(t.accent)
                    tv.typeface = Typeface.DEFAULT_BOLD
                    tv.alpha = 1f
                }
                ch in available -> {
                    tv.setTextColor(t.textPrimary)
                    tv.typeface = Typeface.DEFAULT
                    tv.alpha = 0.85f
                }
                else -> {
                    tv.setTextColor(t.textSecondary)
                    tv.typeface = Typeface.DEFAULT
                    tv.alpha = 0.28f
                }
            }
        }
    }

    private fun hitTestIndexSidebarLetter(y: Float): Int {
        val count = minOf(indexSidebar.childCount, PinyinIndexer.LETTERS.size)
        if (count <= 0) return -1
        val first = indexSidebar.getChildAt(0)
        val last = indexSidebar.getChildAt(count - 1)
        if (y <= first.top) return 0
        if (y >= last.bottom) return count - 1
        for (i in 0 until count) {
            val child = indexSidebar.getChildAt(i)
            if (y >= child.top && y < child.bottom) return i
        }
        val contentH = (last.bottom - first.top).coerceAtLeast(1)
        val rel = ((y - first.top) / contentH.toFloat()).coerceIn(0f, 0.9999f)
        return (rel * count).toInt().coerceIn(0, count - 1)
    }

    private fun setupDraggableIndexBar() {
        var lastLetter = ""
        var scrollSeq = 0
        indexSidebar.setOnTouchListener { v, event ->
            if (indexSidebar.childCount == 0) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    val idx = hitTestIndexSidebarLetter(event.y)
                    if (idx !in PinyinIndexer.LETTERS.indices) return@setOnTouchListener true
                    val letter = PinyinIndexer.LETTERS[idx]
                    val target = if (searchQuery.isNotEmpty()) {
                        searchAdapter.findPositionForLetter(letter)
                    } else {
                        pageHolders[currentTabIndex]?.adapter?.findPositionForLetter(letter) ?: -1
                    }
                    val t = theme()
                    indexBubble.text = letter
                    indexBubble.background = roundedBg(if (target >= 0) t.accent else 0xFF8C8C94.toInt(), 32)
                    indexBubble.visibility = View.VISIBLE
                    updateIndexSidebarAppearance(activeLetter = letter)
                    if (event.actionMasked == MotionEvent.ACTION_DOWN || letter != lastLetter) {
                        lastLetter = letter
                        val seq = ++scrollSeq
                        if (target >= 0) {
                            if (searchQuery.isNotEmpty()) {
                                searchRecycler.stopScroll()
                                (searchRecycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
                            } else {
                                val page = pageHolders[currentTabIndex]
                                if (page != null) {
                                    val rv = page.recycler
                                    val gm = page.gridManager
                                    rv.stopScroll()
                                    gm.scrollToPositionWithOffset(target, 0)
                                    rv.post {
                                        if (scrollSeq == seq) {
                                            gm.scrollToPositionWithOffset(target, 0)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lastLetter = ""
                    indexBubble.visibility = View.GONE
                    updateIndexSidebarAppearance(activeLetter = null)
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
        val leavingKey = currentScrollKeyForTab(tabIndex)
        when (tabIndex) {
            TAB_PLAYLISTS -> {
                selectedPlaylistId = null
                selectedPlaylistIsCustom = false
                renderTab(TAB_PLAYLISTS, dropLayerKey = leavingKey)
            }
            TAB_FOLDERS -> {
                val cur = selectedFolderPath
                if (store.folderViewMode == 0 && cur != null && cur.contains('/')) {
                    selectedFolderPath = cur.substringBeforeLast('/')
                } else {
                    selectedFolderPath = null
                }
                renderTab(TAB_FOLDERS, dropLayerKey = leavingKey)
            }
            TAB_ARTISTS -> {
                selectedArtist = null
                renderTab(TAB_ARTISTS, dropLayerKey = leavingKey)
            }
            TAB_ALBUMS -> {
                selectedAlbum = null
                renderTab(TAB_ALBUMS, dropLayerKey = leavingKey)
            }
        }
        updateBatchBarVisibility()
    }

    private fun buildNowPlayingScreen() {
        playerScreen = FrameLayout(this)

        // --- Mode 1: Cover Art Now Playing ---
        npArtMode = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(20))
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
        npSpeedPillBtn = TextView(this).apply {
            text = "1.0x"
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { showSpeedPitchDialog() }
        }
        npAbPillBtn = TextView(this).apply {
            text = "A-B"
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { handleAbLoopButtonClick() }
        }
        npLyricPillBtn = TextView(this).apply {
            text = getString(R.string.btn_lyric)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { openLyricsMode() }
        }
        npDesktopLyricBtn = TextView(this).apply {
            text = "🎵"
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
            setOnClickListener { toggleDesktopLyric() }
        }
        val moreBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { showNowPlayingMoreMenu() }
        }
        topNav.addView(downBtn)
        topNav.addView(spacer)
        topNav.addView(npSpeedPillBtn)
        topNav.addView(npAbPillBtn)
        topNav.addView(npLyricPillBtn)
        topNav.addView(npDesktopLyricBtn)
        topNav.addView(moreBtn)
        npArtMode.addView(topNav)

        npCoverCard = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                setMargins(dp(10), dp(8), dp(10), dp(12))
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
            setPadding(dp(4), dp(4), dp(4), dp(8))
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(21.5f))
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
            setPadding(0, dp(2), 0, dp(8))
        }
        npMoodButtons.clear()
        PlaylistTag.values().forEach { tag ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(7), dp(6), dp(7))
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
            setPadding(dp(10), 0, dp(10), dp(10))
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
            setPadding(0, dp(4), 0, dp(14))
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
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(74))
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

        // Bottom Bar: EQ | 0%~200% Volume Pill | PlayMode | Queue
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val eqBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_eq)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { showEqualizerDialog() }
        }
        val volPill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(4), 0, dp(4), 0)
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
                    if (isUpdatingVolumeSlider || !fromUser) return
                    if (store.followSystemVolume) {
                        val svc = musicService
                        if (svc != null) {
                            svc.setSystemMusicVolume(progress)
                            val (_, maxV) = svc.getSystemVolumePair()
                            val pct = ((progress * 100f) / maxV.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                            npVolumeLabel.text = getString(R.string.sys_volume_format, pct)
                        }
                    } else {
                        store.volumePercent = progress
                        npVolumeLabel.text = getString(R.string.volume_format, progress)
                        musicService?.setIndependentVolume(progress)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        volPill.addView(npVolumeLabel)
        volPill.addView(npVolumeSeek)

        npModeBtn = ImageView(this).apply {
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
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
        npQueueBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_queue)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { showQueueDialog() }
        }
        updatePlayModeIcon()

        bottomRow.addView(eqBtn)
        bottomRow.addView(volPill)
        bottomRow.addView(npModeBtn)
        bottomRow.addView(npQueueBtn)
        npArtMode.addView(bottomRow)

        // --- Mode 2: Full-Screen Scrollable Bilingual Lyrics Page ---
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
            setPadding(0, dp(4), 0, dp(6))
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

        // Lyric time-offset & LRC export compact bar
        lyrOffsetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(8))
        }
        fun offsetChip(label: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setPadding(dp(10), dp(5), dp(10), dp(5))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener { onClick() }
            }
        }
        val minusBtn = offsetChip("-0.5s") { adjustCurrentLyricOffset(-500L) }
        lyrOffsetLabel = offsetChip("0.0s") { adjustCurrentLyricOffset(0L, reset = true) }
        val plusBtn = offsetChip("+0.5s") { adjustCurrentLyricOffset(500L) }
        val exportChip = offsetChip(getString(R.string.export_lrc_short)) {
            currentTrack?.let { launchExportLrc(it) }
        }
        lyrOffsetRow.addView(minusBtn)
        lyrOffsetRow.addView(lyrOffsetLabel)
        lyrOffsetRow.addView(plusBtn)
        lyrOffsetRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        lyrOffsetRow.addView(exportChip)

        // Instant click-to-center & seek (0ms delay)
        lyrAdapter = LyricListAdapter(this) { idx, line ->
            lastManualLyricScrollMs = 0L
            currentActiveLyricIndex = idx
            lyrAdapter.updateActive(idx)
            centerLyricLine(idx, smooth = true)
            if (line.timeMs >= 0L) {
                val offset = currentTrack?.let { store.getLyricOffsetMs(it.id) } ?: 0L
                val seekTarget = (line.timeMs - offset).coerceAtLeast(0L)
                musicService?.player?.seekTo(seekTarget)
                npSeekBar.progress = seekTarget.toInt().coerceAtMost(npSeekBar.max)
                npElapsed.text = formatTimeMs(seekTarget)
                lyrMiniProgress.progress = seekTarget.toInt().coerceAtMost(lyrMiniProgress.max)
            }
            val overlayStr = if (line.subText.isNotBlank()) "${line.text}\n${line.subText}" else line.text
            if (LyricOverlayService.isShowing && overlayStr.isNotEmpty()) {
                runCatching {
                    startService(Intent(this@MainActivity, LyricOverlayService::class.java).apply {
                        action = LyricOverlayService.ACTION_UPDATE_TEXT
                        putExtra(LyricOverlayService.EXTRA_TEXT, overlayStr)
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
        lyrCardSurface.addView(lyrOffsetRow)
        lyrCardSurface.addView(lyrRecycler)
        lyrCardSurface.addView(lyrEmptyBox)
        npLyricsMode.addView(lyrCardSurface)

        playerScreen.addView(npArtMode, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playerScreen.addView(npLyricsMode, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun adjustCurrentLyricOffset(deltaMs: Long, reset: Boolean = false) {
        val tr = currentTrack ?: return
        val newOff = if (reset) 0L else (store.getLyricOffsetMs(tr.id) + deltaMs).coerceIn(-30_000L, 30_000L)
        store.setLyricOffsetMs(tr.id, newOff)
        updateLyricOffsetLabel()
        val pos = musicService?.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val idx = LyricEngine.findActiveIndex(currentLyrics, pos, newOff)
        if (idx in currentLyrics.indices) {
            currentActiveLyricIndex = idx
            lyrAdapter.updateActive(idx)
            centerLyricLine(idx, smooth = true)
        }
    }

    private fun updateLyricOffsetLabel() {
        val offMs = currentTrack?.let { store.getLyricOffsetMs(it.id) } ?: 0L
        val sec = offMs / 1000.0
        val sign = if (offMs > 0) "+" else ""
        lyrOffsetLabel.text = String.format(Locale.ROOT, "%s%.1fs", sign, sec)
    }

    private fun launchExportLrc(track: Track) {
        if (!store.hasLyric(track.id)) {
            Toast.makeText(this, getString(R.string.no_lyric_to_export), Toast.LENGTH_SHORT).show()
            return
        }
        lyricExportTargetTrack = track
        val safeName = track.title.replace(Regex("[/:*?<>|]"), "_")
        exportLrcLauncher.launch("$safeName.lrc")
    }

    private fun handleAbLoopButtonClick() {
        val svc = musicService ?: return
        val tr = currentTrack
        if (tr == null) {
            Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            return
        }
        val pos = svc.player.currentPosition.coerceAtLeast(0L)
        when {
            svc.abStartMs < 0L -> {
                svc.setAbStart(pos)
                Toast.makeText(this, getString(R.string.ab_set_a, formatTimeMs(pos)), Toast.LENGTH_SHORT).show()
            }
            svc.abEndMs < 0L -> {
                if (pos <= svc.abStartMs + 500L) {
                    Toast.makeText(this, getString(R.string.ab_need_later), Toast.LENGTH_SHORT).show()
                } else {
                    svc.setAbEnd(pos)
                    svc.player.seekTo(svc.abStartMs)
                    Toast.makeText(this, getString(R.string.ab_looping, formatTimeMs(svc.abStartMs), formatTimeMs(pos)), Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                svc.clearAbLoop()
                Toast.makeText(this, getString(R.string.ab_cleared), Toast.LENGTH_SHORT).show()
            }
        }
        updateAbPillText()
    }

    private fun updateAbPillText() {
        val svc = musicService
        val t = activePlayerAccent()
        when {
            svc != null && svc.isAbActive -> {
                npAbPillBtn.text = "A-B ✓"
                npAbPillBtn.setTextColor(Color.WHITE)
                npAbPillBtn.background = roundedBg(t, 16)
            }
            svc != null && svc.abStartMs >= 0L -> {
                npAbPillBtn.text = "A:${formatTimeMs(svc.abStartMs)}"
                npAbPillBtn.setTextColor(Color.WHITE)
                npAbPillBtn.background = roundedBg(t, 16)
            }
            else -> {
                npAbPillBtn.text = "A-B"
                val isDark = activePlayerIsDark()
                npAbPillBtn.setTextColor(activePlayerTextPrimary())
                npAbPillBtn.background = roundedBg(if (isDark) 0x33FFFFFF else 0x66FFFFFF, 16)
            }
        }
    }

    private fun updateSpeedPillText() {
        val spd = store.playbackSpeed
        npSpeedPillBtn.text = String.format(Locale.ROOT, "%.2gx", spd)
    }

    private fun showSpeedPitchDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val speedLabel = TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            text = "${getString(R.string.speed_label)}: ${String.format(Locale.ROOT, "%.2fx", store.playbackSpeed)}"
        }
        val speedSeek = SeekBar(this).apply {
            max = 30 // 0.50 .. 2.00 step 0.05
            progress = ((store.playbackSpeed - 0.5f) / 0.05f).toInt().coerceIn(0, 30)
        }
        val pitchLabel = TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, 0)
            text = "${getString(R.string.pitch_label)}: ${String.format(Locale.ROOT, "%.2fx", store.playbackPitch)}"
        }
        val pitchSeek = SeekBar(this).apply {
            max = 30
            progress = ((store.playbackPitch - 0.5f) / 0.05f).toInt().coerceIn(0, 30)
        }

        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(6))
        }
        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
            presetsRow.addView(TextView(this).apply {
                text = String.format(Locale.ROOT, "%.2gx", spd)
                setPadding(dp(7), dp(6), dp(7), dp(6))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setOnClickListener {
                    speedSeek.progress = ((spd - 0.5f) / 0.05f).toInt().coerceIn(0, 30)
                    musicService?.setPlaybackSpeedAndPitch(spd, store.playbackPitch)
                    speedLabel.text = "${getString(R.string.speed_label)}: ${String.format(Locale.ROOT, "%.2fx", spd)}"
                    updateSpeedPillText()
                }
            })
        }

        speedSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val spd = 0.5f + progress * 0.05f
                musicService?.setPlaybackSpeedAndPitch(spd, store.playbackPitch)
                speedLabel.text = "${getString(R.string.speed_label)}: ${String.format(Locale.ROOT, "%.2fx", spd)}"
                updateSpeedPillText()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        pitchSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val pt = 0.5f + progress * 0.05f
                musicService?.setPlaybackSpeedAndPitch(store.playbackSpeed, pt)
                pitchLabel.text = "${getString(R.string.pitch_label)}: ${String.format(Locale.ROOT, "%.2fx", pt)}"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        box.addView(speedLabel)
        box.addView(speedSeek)
        box.addView(presetsRow)
        box.addView(pitchLabel)
        box.addView(pitchSeek)

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.speed_pitch_title))
            .setView(box)
            .setNeutralButton(getString(R.string.reset_default)) { _, _ ->
                musicService?.setPlaybackSpeedAndPitch(1.0f, 1.0f)
                updateSpeedPillText()
            }
            .setPositiveButton(getString(R.string.ok), null)
            .show()
    }

    private fun showQueueDialog() {
        val svc = musicService ?: return
        val q = svc.queue
        if (q.isEmpty()) {
            Toast.makeText(this, getString(R.string.empty_list), Toast.LENGTH_SHORT).show()
            return
        }
        val t = theme()
        lateinit var touchHelper: ItemTouchHelper
        lateinit var dialog: AlertDialog

        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380))
        }
        lateinit var qAdapter: QueueAdapter
        qAdapter = QueueAdapter(
            context = this,
            theme = t,
            currentTrackId = svc.currentTrack?.id,
            onClickItem = { pos ->
                svc.jumpToQueueIndex(pos)
                dialog.dismiss()
            },
            onRemoveItem = { pos ->
                svc.removeQueueItem(pos)
                qAdapter.removeLocal(pos)
            },
            onStartDrag = { vh -> touchHelper.startDrag(vh) }
        )
        qAdapter.setTracks(q, svc.currentTrack?.id)
        rv.adapter = qAdapter

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                svc.moveQueueItem(from, to)
                qAdapter.moveLocal(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
            override fun isLongPressDragEnabled(): Boolean = true
        })
        touchHelper.attachToRecyclerView(rv)

        val curIdx = q.indexOfFirst { it.id == svc.currentTrack?.id }
        if (curIdx > 0) rv.scrollToPosition(curIdx)

        dialog = AlertDialog.Builder(this)
            .setTitle("${getString(R.string.play_queue_title)} (${q.size})")
            .setView(rv)
            .setPositiveButton(getString(R.string.ok), null)
            .create()
        dialog.show()
    }

    private fun centerLyricLine(index: Int, smooth: Boolean) {
        if (index !in currentLyrics.indices) return
        val h = lyrRecycler.height
        if (h <= 0) {
            lyrRecycler.post { centerLyricLine(index, smooth = false) }
            return
        }
        if (!smooth) {
            val targetOffset = (h / 2) - lyrRecycler.paddingTop - dp(28)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(16f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
        }
        val importBtn = TextView(this).apply {
            text = getString(R.string.import_lrc_short)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            tag = "LYRIC_EDITOR_IMPORT"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
            setOnClickListener {
                lyricImportTargetTrack = lyricEditorTrack
                importLrcLauncher.launch(arrayOf("*/*"))
            }
        }
        val exportBtn = TextView(this).apply {
            text = getString(R.string.export_lrc_short)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            tag = "LYRIC_EDITOR_EXPORT"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
            setOnClickListener {
                val tr = lyricEditorTrack ?: return@setOnClickListener
                store.saveLyric(tr.id, lyricEditorInput.text.toString())
                launchExportLrc(tr)
            }
        }
        val saveBtn = TextView(this).apply {
            text = getString(R.string.save)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(13), dp(7), dp(13), dp(7))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
            tag = "LYRIC_EDITOR_SAVE"
            setOnClickListener {
                val tr = lyricEditorTrack ?: return@setOnClickListener
                val raw = lyricEditorInput.text.toString()
                store.saveLyric(tr.id, raw)
                if (currentTrack?.id == tr.id) {
                    applyLyricsToUi(raw)
                }
                renderAllTabs(preserveScroll = true)
                Toast.makeText(this@MainActivity, getString(R.string.saved), Toast.LENGTH_SHORT).show()
                closeLyricEditor()
            }
        }
        topBar.addView(backBtn)
        topBar.addView(lyricEditorTitle)
        topBar.addView(importBtn)
        topBar.addView(exportBtn)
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
        val pillBg = if (t.isDark) 0x33FFFFFF else 0xFFFFFFFF.toInt()
        lyricEditorScreen.findViewWithTag<TextView>("LYRIC_EDITOR_IMPORT")?.apply {
            setTextColor(t.textPrimary)
            background = roundedBg(pillBg, 16)
        }
        lyricEditorScreen.findViewWithTag<TextView>("LYRIC_EDITOR_EXPORT")?.apply {
            setTextColor(t.textPrimary)
            background = roundedBg(pillBg, 16)
        }
        lyricEditorScreen.findViewWithTag<TextView>("LYRIC_EDITOR_SAVE")?.background = roundedBg(t.accent, 16)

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
        val statSource = musicService?.store ?: store
        val (c0, v0) = statCol(getString(R.string.stat_today_label), formatSeconds(statSource.getTodayPlaySeconds()))
        val (c1, v1) = statCol(getString(R.string.stat_play_label), formatSeconds(statSource.totalPlaySeconds))
        val (c2, v2) = statCol(getString(R.string.stat_open_label), formatSeconds(store.appOpenSeconds))
        settingsStatsTodayTv = v0
        settingsStatsPlayTv = v1
        settingsStatsOpenTv = v2
        statsCard.addView(c0)
        statsCard.addView(View(this).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(36)).apply { gravity = Gravity.CENTER_VERTICAL }
        })
        statsCard.addView(c1)
        statsCard.addView(View(this).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(36)).apply { gravity = Gravity.CENTER_VERTICAL }
        })
        statsCard.addView(c2)
        statsCard.setOnClickListener { showListeningHistoryDialog() }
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
            getString(R.string.mix_playback_label),
            getString(R.string.mix_playback_sub),
            store.allowMixPlayback
        ) { checked ->
            store.allowMixPlayback = checked
            musicService?.setMixPlaybackEnabled(checked)
        }
        addDivider(playbackCard)
        addSwitchRow(
            playbackCard,
            getString(R.string.follow_sys_vol_label),
            getString(R.string.follow_sys_vol_sub),
            store.followSystemVolume
        ) { checked ->
            store.followSystemVolume = checked
            musicService?.setFollowSystemVolume(checked)
            syncVolumeSliderUi()
        }
        addDivider(playbackCard)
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
        addSwitchRow(
            playbackCard,
            getString(R.string.auto_play_label),
            getString(R.string.auto_play_sub),
            store.autoPlayOnLaunch
        ) { checked ->
            store.autoPlayOnLaunch = checked
        }
        addDivider(playbackCard)
        addSwitchRow(
            playbackCard,
            getString(R.string.gapless_label),
            getString(R.string.gapless_sub),
            store.gaplessSkipSilenceEnabled
        ) { checked ->
            store.gaplessSkipSilenceEnabled = checked
            musicService?.setGaplessSkipSilence(checked)
        }
        addDivider(playbackCard)
        addSwitchRow(
            playbackCard,
            getString(R.string.fade_label),
            getString(R.string.fade_sub),
            store.fadeTransitionEnabled
        ) { checked ->
            store.fadeTransitionEnabled = checked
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
        addClickRow(libCard, getString(R.string.folder_view_mode_label), modeDesc) {
            toggleFolderViewMode()
            renderSettingsContent()
        }
        addDivider(libCard)
        val durDesc = if (store.minDurationSec <= 0) getString(R.string.filter_off) else getString(R.string.filter_under_sec, store.minDurationSec)
        addClickRow(libCard, getString(R.string.duration_filter_label), durDesc) {
            showDurationFilterDialog()
        }
        addDivider(libCard)
        val hiddenCnt = store.getHiddenFolders().size
        addClickRow(
            libCard,
            getString(R.string.hidden_folders_label),
            getString(R.string.hidden_folders_count, hiddenCnt)
        ) { showHiddenFoldersDialog() }
        settingsContent.addView(libCard)

        // Section: Appearance & Shortcuts
        sectionTitle(getString(R.string.sec_appearance))
        val uiCard = makeCard()
        addSwitchRow(
            uiCard,
            getString(R.string.dynamic_color_label),
            getString(R.string.dynamic_color_sub),
            store.dynamicColorEnabled
        ) { checked ->
            store.dynamicColorEnabled = checked
            if (!checked) currentDynamicPalette = null
            applyTheme()
        }
        addDivider(uiCard)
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

    private fun showListeningHistoryDialog() {
        val statSource = musicService?.store ?: store
        val history = statSource.getDailyPlayHistory()
        val sb = StringBuilder()
        sb.append(getString(R.string.stat_play_label)).append(": ").append(formatSeconds(statSource.totalPlaySeconds)).append("\n")
        sb.append(getString(R.string.stat_open_label)).append(": ").append(formatSeconds(store.appOpenSeconds)).append("\n\n")
        if (history.isEmpty()) {
            sb.append(getString(R.string.history_empty))
        } else {
            history.take(30).forEach { (date, sec) ->
                sb.append(date).append("   •   ").append(formatSeconds(sec)).append("\n")
            }
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.history_stats_title))
            .setMessage(sb.toString().trim())
            .setPositiveButton(getString(R.string.ok), null)
            .show()
    }

    private fun showDurationFilterDialog() {
        val options = arrayOf(
            getString(R.string.filter_off),
            getString(R.string.filter_under_sec, 15),
            getString(R.string.filter_under_sec, 30),
            getString(R.string.filter_under_sec, 60)
        )
        val secs = intArrayOf(0, 15, 30, 60)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.duration_filter_label))
            .setItems(options) { _, which ->
                store.minDurationSec = secs[which]
                reloadLibraryAsync()
                if (isSettingsOpen) renderSettingsContent()
            }
            .show()
    }

    private fun showFolderLongClickMenu(card: LibraryItem.FolderCard) {
        AlertDialog.Builder(this)
            .setTitle(card.displayName)
            .setItems(arrayOf(getString(R.string.hide_folder_action))) { _, _ ->
                store.hideFolder(card.key)
                reloadLibraryAsync()
                Toast.makeText(this, getString(R.string.folder_hidden_toast, card.displayName), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun showHiddenFoldersDialog() {
        val hidden = store.getHiddenFolders().toList().sorted()
        if (hidden.isEmpty()) {
            Toast.makeText(this, getString(R.string.no_hidden_folders), Toast.LENGTH_SHORT).show()
            return
        }
        val items = hidden.map { "👁 $it" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.hidden_folders_label))
            .setItems(items) { _, which ->
                store.unhideFolder(hidden[which])
                reloadLibraryAsync()
                if (isSettingsOpen) renderSettingsContent()
                Toast.makeText(this, getString(R.string.folder_restored_toast), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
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
        pageHolders[TAB_FOLDERS]?.clearAllLayers()
        renderTab(TAB_FOLDERS, resetScrollToTop = true)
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
        val svc = musicService ?: return
        if (svc.player.isPlaying) {
            svc.pauseWithOptionalFade()
        } else if (currentTrack != null) {
            svc.playWithOptionalFade()
        } else if (allTracks.isNotEmpty()) {
            val sorted = sortTracks(allTracks)
            svc.playQueue(sorted, 0)
            syncCurrentTrackUi(sorted[0])
            renderAllTabs(preserveScroll = true)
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

    private fun activePlayerAccent(): Int = currentDynamicPalette?.accent ?: theme().accent
    private fun activePlayerTextPrimary(): Int = currentDynamicPalette?.textPrimary ?: theme().textPrimary
    private fun activePlayerTextSecondary(): Int = currentDynamicPalette?.textSecondary ?: theme().textSecondary
    private fun activePlayerIsDark(): Boolean = currentDynamicPalette?.isDark ?: theme().isDark

    private fun refreshMoodButtonsUi() {
        val trackId = currentTrack?.id
        val liked = trackId != null && store.isInPlaylist(PlaylistTag.LIKE, trackId)
        val accent = activePlayerAccent()
        val textP = activePlayerTextPrimary()
        val isDark = activePlayerIsDark()
        npHeartTopBtn.setImageResource(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        if (!liked) npHeartTopBtn.setColorFilter(textP) else npHeartTopBtn.clearColorFilter()

        npMoodButtons.forEach { (tag, chip) ->
            val active = trackId != null && store.isInPlaylist(tag, trackId)
            if (active) {
                chip.background = roundedBg(accent, 18)
                chip.alpha = 1.0f
            } else {
                val inactiveBg = if (isDark) 0x26FFFFFF else 0x55FFFFFF
                chip.background = roundedBg(inactiveBg, 18, 0x33000000, 1)
                chip.alpha = 0.78f
            }
        }
    }

    private fun applyDynamicPlayerColors(bmp: Bitmap?) {
        if (!store.dynamicColorEnabled || bmp == null) {
            currentDynamicPalette = null
            applyPlayerVisuals()
            return
        }
        val baseTheme = theme()
        bgExecutor.execute {
            val pal = runCatching { AlbumArtLoader.extractDynamicPalette(bmp, baseTheme) }.getOrNull()
            runOnUiThread {
                currentDynamicPalette = pal
                applyPlayerVisuals()
            }
        }
    }

    private fun applyPlayerVisuals() {
        val t = theme()
        val pal = if (store.dynamicColorEnabled) currentDynamicPalette else null
        val bgTop = pal?.bgTop ?: t.playerBgTop
        val bgBottom = pal?.bgBottom ?: t.playerBgBottom
        val miniBg = pal?.miniBarBg ?: t.miniBarBg
        val textP = pal?.textPrimary ?: t.textPrimary
        val textS = pal?.textSecondary ?: t.textSecondary
        val isDark = pal?.isDark ?: t.isDark

        playerScreen.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(bgTop, bgBottom)
        )

        miniBar.background = roundedBg(miniBg, 22)
        miniTitle.setTextColor(textP)
        miniArtist.setTextColor(textS)
        miniPlayBtn.setColorFilter(textP)
        miniNextBtn.setColorFilter(textP)

        npTitle.setTextColor(textP)
        npArtist.setTextColor(textS)
        npElapsed.setTextColor(textS)
        npTotal.setTextColor(textS)
        npVolumeLabel.setTextColor(textP)

        val pillBgColor = if (isDark) 0x33FFFFFF else 0x66FFFFFF
        npSpeedPillBtn.setTextColor(textP)
        npSpeedPillBtn.background = roundedBg(pillBgColor, 16)
        npLyricPillBtn.setTextColor(textP)
        npLyricPillBtn.background = roundedBg(pillBgColor, 16)
        npDesktopLyricBtn.setTextColor(textP)
        npDesktopLyricBtn.background = roundedBg(pillBgColor, 16)

        val volPill = playerScreen.findViewWithTag<View>("VOL_PILL")
        volPill?.background = roundedBg(pillBgColor, 22)

        lyrMiniTitle.setTextColor(textP)
        lyrMiniArtist.setTextColor(textS)
        lyrMiniPlayBtn.setColorFilter(textP)
        val sheetBg = if (isDark) 0xCC1C2433.toInt() else 0x99FFFFFF.toInt()
        lyrCardSurface.background = topRoundedBg(sheetBg, 26)
        lyrHeaderTitle.setTextColor(textP)
        lyrEditBtn.setColorFilter(textP)
        lyrMoreBtn.setColorFilter(textP)
        (lyrCardSurface.getChildAt(0) as? ImageView)?.setColorFilter(textS)

        for (i in 0 until lyrOffsetRow.childCount) {
            val child = lyrOffsetRow.getChildAt(i)
            if (child is TextView) {
                child.setTextColor(textP)
                child.background = roundedBg(pillBgColor, 14)
            }
        }

        tintChromeIcons(npArtMode, textP)
        updatePlayModeIcon()
        updateAbPillText()
        refreshMoodButtonsUi()

        lyrAdapter.submit(currentLyrics, currentActiveLyricIndex, textP, textS, store.sizeScaleMode)
        if (currentLyrics.isEmpty()) renderLyricsEmptyBox()
    }

    private fun syncVolumeSliderUi() {
        if (!::npVolumeSeek.isInitialized || !::npVolumeLabel.isInitialized) return
        isUpdatingVolumeSlider = true
        try {
            if (store.followSystemVolume) {
                val pair = musicService?.getSystemVolumePair() ?: run {
                    val am = getSystemService(AUDIO_SERVICE) as? android.media.AudioManager
                    val c = am?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 10
                    val m = am?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                    c to m
                }
                npVolumeSeek.max = pair.second
                npVolumeSeek.progress = pair.first.coerceIn(0, pair.second)
                val pct = ((pair.first * 100f) / pair.second.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                npVolumeLabel.text = getString(R.string.sys_volume_format, pct)
            } else {
                npVolumeSeek.max = 200
                npVolumeSeek.progress = store.volumePercent.coerceIn(0, 200)
                npVolumeLabel.text = getString(R.string.volume_format, store.volumePercent)
            }
        } finally {
            isUpdatingVolumeSlider = false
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
        updateAbPillText()
        updateSpeedPillText()
        syncVolumeSliderUi()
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
        updateLyricOffsetLabel()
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
        updateLyricOffsetLabel()
        updateAbPillText()
        updateSpeedPillText()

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
                applyDynamicPlayerColors(bmp)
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
        val off = currentTrack?.let { store.getLyricOffsetMs(it.id) } ?: 0L
        currentActiveLyricIndex = LyricEngine.findActiveIndex(currentLyrics, pos, off)
        lyrAdapter.submit(currentLyrics, currentActiveLyricIndex, activePlayerTextPrimary(), activePlayerTextSecondary(), store.sizeScaleMode)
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
        val textP = activePlayerTextPrimary()
        val textS = activePlayerTextSecondary()
        val accent = activePlayerAccent()
        val isDark = activePlayerIsDark()
        lyrEmptyBox.removeAllViews()
        lyrEmptyBox.addView(TextView(this).apply {
            text = getString(R.string.no_lyric_hint)
            setTextColor(textS)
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
            background = roundedBg(accent, 20)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
            setOnClickListener { currentTrack?.let { openLyricEditor(it) } }
        }
        val importPill = TextView(this).apply {
            text = "📂 ${getString(R.string.import_lrc_btn)}"
            setTextColor(textP)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(if (isDark) 0x33FFFFFF else 0xFFFFFFFF.toInt(), 20)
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
            "💾 ${getString(R.string.export_lrc_btn)}",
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
                    2 -> launchExportLrc(track)
                    3 -> toggleDesktopLyric()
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
        npModeBtn.setColorFilter(activePlayerTextPrimary())
    }

    private fun applyTheme(renderTabs: Boolean = true) {
        val t = theme()
        window.setBackgroundDrawable(ColorDrawable(t.pageBg))
        libraryScreen.setBackgroundColor(t.pageBg)

        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        searchInput.background = roundedBg(cardBg, 22)
        searchInput.setTextColor(t.textPrimary)
        searchInput.setHintTextColor(t.textSecondary)

        for (i in 0 until libraryTopBar.childCount) {
            val child = libraryTopBar.getChildAt(i)
            if (child is TextView) child.setTextColor(t.textPrimary)
            if (child is ImageView && i >= 2) child.setColorFilter(t.textPrimary)
        }

        updateIndexSidebarAppearance()

        val art = currentTrack?.let { AlbumArtLoader.getCachedOrNull(it.uriString) } ?: AlbumArtLoader.makePlaceholder(this, t)
        miniCover.setImageBitmap(art)
        npCoverImg.setImageBitmap(art)
        lyrMiniCover.setImageBitmap(art)

        if (store.dynamicColorEnabled && currentTrack != null) {
            applyDynamicPlayerColors(art)
        } else {
            currentDynamicPalette = null
            applyPlayerVisuals()
        }

        buildTabPills()
        if (renderTabs) {
            renderAllTabs(preserveScroll = true)
        }
        if (searchQuery.isNotEmpty()) updateSearchOverlay()
        if (isSettingsOpen) renderSettingsContent()
        updateBatchBarVisibility()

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

    // --- Library Scanning (Persistent Cache + SAF + MediaStore Prefix Fallback + Blacklist + Duration Filter) ---
    private fun filterVisibleTracks(tracks: List<Track>): List<Track> {
        val minMs = store.minDurationSec * 1000L
        return tracks.filter { tr ->
            if (store.isFolderHidden(tr.folderPath.ifBlank { tr.folderName })) return@filter false
            if (minMs > 0L && tr.durationMs in 1L until minMs) return@filter false
            true
        }
    }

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
        if (allTracks.isEmpty() && !isHydratingCache) renderTab(currentTabIndex, preserveCurrentScroll = true)
        bgExecutor.execute {
            val loaded = mutableListOf<Track>()
            val seenUris = mutableSetOf<String>()
            val seenPathKeys = mutableSetOf<String>()

            val (msList, msDict) = queryMediaStoreDictionary()

            // 1. Auto-scan tracks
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

            // 2. Imported folders (SAF first + MediaStore prefix fallback so restart/locale switch NEVER empties them!)
            val importedFolders = store.getImportedFolders()
            val cachedPrevious = store.loadCachedTracks()
            importedFolders.forEach { folderUriStr ->
                val beforeCount = loaded.size
                val treeUri = Uri.parse(folderUriStr)
                val rootDisplayPath = extractTreeDisplayPath(treeUri)
                val rootFolderName = rootDisplayPath.substringAfterLast('/').ifBlank {
                    getString(R.string.imported_folder_default)
                }

                runCatching {
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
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

                // Fallback 1: If SAF query returned 0 (e.g. ColorOS dropped persistable URI grant after restart/locale change),
                // match all tracks under rootDisplayPath directly from MediaStore!
                if (loaded.size == beforeCount && rootDisplayPath.isNotBlank()) {
                    val normRoot = rootDisplayPath.trim('/').lowercase(Locale.ROOT)
                    for (m in msList) {
                        val fp = m.folderPath.trim('/').lowercase(Locale.ROOT)
                        if (fp == normRoot || fp.startsWith("$normRoot/")) {
                            if (!seenUris.add(m.contentUri)) continue
                            val pKey = "${fp}||${m.title.lowercase(Locale.ROOT)}"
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
                }

                // Fallback 2: Keep previously cached tracks belonging to this imported folder rather than wiping them out!
                if (loaded.size == beforeCount && rootDisplayPath.isNotBlank()) {
                    val normRoot = rootDisplayPath.trim('/').lowercase(Locale.ROOT)
                    for (tr in cachedPrevious) {
                        val fp = tr.folderPath.trim('/').lowercase(Locale.ROOT)
                        if (fp == normRoot || fp.startsWith("$normRoot/")) {
                            if (seenUris.add(tr.uriString)) {
                                loaded.add(tr)
                            }
                        }
                    }
                }
            }

            // Persist full raw cache whenever sources are active and tracks exist (or user intentionally turned off all sources)
            val hasAnySource = store.autoScanEnabled || importedFolders.isNotEmpty()
            if (loaded.isNotEmpty() || !hasAnySource) {
                store.saveCachedTracks(loaded)
            }
            val finalVisible = filterVisibleTracks(if (loaded.isNotEmpty() || !hasAnySource) loaded else cachedPrevious)
            if (finalVisible.isNotEmpty()) {
                PinyinIndexer.warmUp(finalVisible)
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isHydratingCache = false
                isScanning = false
                allTracks.clear()
                allTracks.addAll(finalVisible)
                renderActiveThenDeferredTabs(preserveScroll = true)
                if (searchQuery.isNotEmpty()) updateSearchOverlay()
                tryAutoPlayOnLaunch()
                if (notifyOnDone) {
                    Toast.makeText(
                        this,
                        getString(R.string.scan_done_count, finalVisible.size),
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
        val audioFiles = mutableListOf<Triple<String, String, Long>>()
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
                compareBy<Track> { PinyinIndexer.letterOrder(PinyinIndexer.initialLetter(it.title)) }
                    .thenBy { PinyinIndexer.sortKey(it.title) }
                    .thenBy { it.title.lowercase(Locale.ROOT) }
            )
            SortMode.PLAY_COUNT -> list.sortedByDescending { store.getPlayCount(it.id) }
            SortMode.DURATION -> list.sortedByDescending { it.durationMs }
            SortMode.ARTIST -> list.sortedWith(
                compareBy<Track> { PinyinIndexer.letterOrder(PinyinIndexer.initialLetter(it.artist)) }
                    .thenBy { PinyinIndexer.sortKey(it.artist) }
                    .thenBy { it.artist.lowercase(Locale.ROOT) }
            )
        }
    }

    private fun updateSearchOverlay() {
        val t = theme()
        if (searchQuery.isEmpty()) {
            searchRecycler.visibility = View.GONE
            viewPager.visibility = View.VISIBLE
            updateIndexSidebarAppearance()
            return
        }
        viewPager.visibility = View.GONE
        searchRecycler.visibility = View.VISIBLE

        val q = searchQuery.trim()
        val hits = allTracks.asSequence()
            .distinctBy { it.id }
            .filter { tr ->
                q.isNotEmpty() && (
                    tr.title.contains(q, ignoreCase = true) ||
                        tr.artist.contains(q, ignoreCase = true)
                )
            }
            .toList()
            .sortedWith(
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
                        isSelectionMode = isSelectionMode,
                        isSelected = tr.id in selectedTrackIds,
                        indexLetter = PinyinIndexer.initialLetter(tr.title)
                    )
                )
            }
        }
        searchAdapter.submit(items, t, store.sizeScaleMode)
        searchRecycler.scrollToPosition(0)
        updateIndexSidebarAppearance()
    }

    private fun renderAllTabs(preserveScroll: Boolean = false) {
        for (i in tabKeys.indices) renderTab(i, preserveCurrentScroll = preserveScroll)
    }

    private fun renderTab(
        tabIndex: Int,
        resetScrollToTop: Boolean = false,
        preserveCurrentScroll: Boolean = false,
        dropLayerKey: String? = null
    ) {
        val page = pageHolders[tabIndex] ?: return
        val t = theme()

        val targetKey = currentScrollKeyForTab(tabIndex)
        page.switchToLayer(targetKey, dropKey = dropLayerKey)
        page.subBackBtn.setColorFilter(t.textPrimary)
        page.subBackTitle.setTextColor(t.textPrimary)
        val layer = page.activeLayer()
        val isPoppingBack = dropLayerKey != null

        val canKeepFrozenParent = isPoppingBack &&
            !isSelectionMode &&
            !layer.renderedSelectionMode &&
            layer.hasRendered &&
            layer.renderedThemeId == t.id &&
            layer.renderedScaleMode == store.sizeScaleMode &&
            layer.renderedTrackCount == allTracks.size &&
            (tabIndex == TAB_ARTISTS || tabIndex == TAB_ALBUMS || tabIndex == TAB_FOLDERS)

        if (!canKeepFrozenParent) {
            when (tabIndex) {
                TAB_SONGS -> renderSongsTab(page, t)
                TAB_PLAYLISTS -> renderPlaylistsTab(page, t)
                TAB_FOLDERS -> renderFoldersTab(page, t)
                TAB_ARTISTS -> renderArtistsTab(page, t)
                TAB_ALBUMS -> renderAlbumsTab(page, t)
            }
            layer.hasRendered = true
            layer.renderedThemeId = t.id
            layer.renderedScaleMode = store.sizeScaleMode
            layer.renderedTrackCount = allTracks.size
            layer.renderedSelectionMode = isSelectionMode
        }

        if (resetScrollToTop) {
            layer.savedLayoutState = null
            page.recycler.stopScroll()
            page.gridManager.scrollToPositionWithOffset(0, 0)
        } else if (isPoppingBack && !canKeepFrozenParent) {
            val state = layer.savedLayoutState
            if (state != null) {
                page.recycler.stopScroll()
                page.gridManager.onRestoreInstanceState(state)
            }
        }
        if (tabIndex == currentTabIndex) {
            updateIndexSidebarAppearance()
        }
    }

    private fun makeTrackRow(tr: Track, idx: Int): LibraryItem.TrackRow {
        return LibraryItem.TrackRow(
            track = tr,
            queueIndex = idx,
            playCount = store.getPlayCount(tr.id),
            hasLyric = store.hasLyric(tr.id),
            isCurrent = currentTrack?.id == tr.id,
            isSelectionMode = isSelectionMode,
            isSelected = tr.id in selectedTrackIds,
            indexLetter = PinyinIndexer.initialLetter(if (currentSort == SortMode.ARTIST) tr.artist else tr.title)
        )
    }

    private fun renderSongsTab(page: TabPageHolder, t: ThemePreset) {
        page.subBackBar.visibility = View.GONE
        val sorted = sortTracks(allTracks)
        page.renderedQueue = sorted
        val items = mutableListOf<LibraryItem>(LibraryItem.Header("${getString(R.string.tab_songs)} (${sorted.size})"))
        if (sorted.isEmpty()) {
            if (!isHydratingCache) items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_library)))
        } else {
            val useAlphaSections = currentSort == SortMode.AZ || currentSort == SortMode.TITLE || currentSort == SortMode.ARTIST
            if (useAlphaSections) {
                val letterCounts = LinkedHashMap<String, Int>()
                sorted.forEach { tr ->
                    val ltr = PinyinIndexer.initialLetter(if (currentSort == SortMode.ARTIST) tr.artist else tr.title)
                    letterCounts[ltr] = (letterCounts[ltr] ?: 0) + 1
                }
                var lastLetter = ""
                sorted.forEachIndexed { idx, tr ->
                    val ltr = PinyinIndexer.initialLetter(if (currentSort == SortMode.ARTIST) tr.artist else tr.title)
                    if (ltr != lastLetter) {
                        lastLetter = ltr
                        items.add(LibraryItem.SectionHeader(ltr, letterCounts[ltr] ?: 0))
                    }
                    items.add(makeTrackRow(tr, idx))
                }
            } else {
                sorted.forEachIndexed { idx, tr -> items.add(makeTrackRow(tr, idx)) }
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
                tracks.forEachIndexed { idx, tr -> items.add(makeTrackRow(tr, idx)) }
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

        val likeTag = PlaylistTag.LIKE
        items.add(makeCard(likeTag.key, likeTag.icon, getString(likeTag.labelResId), tracksForPlaylistId(likeTag.key, false), false, false))
        items.add(makeCard(SMART_RECENT, "🕒", getString(R.string.tab_recent), tracksForPlaylistId(SMART_RECENT, false), false, true))
        items.add(makeCard(SMART_MOST, "🔥", getString(R.string.tab_most), tracksForPlaylistId(SMART_MOST, false), false, true))
        items.add(makeCard(SMART_LYRIC, "💬", getString(R.string.tab_has_lyric), tracksForPlaylistId(SMART_LYRIC, false), false, true))

        listOf(PlaylistTag.STAR, PlaylistTag.NIGHT, PlaylistTag.PIANO, PlaylistTag.JOY).forEach { tag ->
            items.add(makeCard(tag.key, tag.icon, getString(tag.labelResId), tracksForPlaylistId(tag.key, false), false, false))
        }

        store.getCustomPlaylists().forEach { cp ->
            items.add(makeCard(cp.id, cp.icon, cp.name, tracksForPlaylistId(cp.id, true), true, false))
        }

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
            if (!curPath.isNullOrEmpty()) {
                val tracks = sortTracks(allTracks.filter { it.folderPath == curPath || it.folderName == curPath })
                page.subBackBar.visibility = View.VISIBLE
                page.subBackTitle.text = "${curPath.substringAfterLast('/')} (${tracks.size})"
                page.renderedQueue = tracks
                val items = mutableListOf<LibraryItem>()
                if (tracks.isEmpty()) {
                    items.add(LibraryItem.EmptyHint(getString(R.string.empty_list)))
                } else {
                    tracks.forEachIndexed { idx, tr -> items.add(makeTrackRow(tr, idx)) }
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
                if (!isHydratingCache) items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_library)))
            } else {
                val grouped = allTracks.groupBy { it.folderPath.ifBlank { it.folderName } }.entries.sortedWith(
                    compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.letterOrder(PinyinIndexer.initialLetter(it.key.substringAfterLast('/'))) }
                        .thenBy { PinyinIndexer.sortKey(it.key.substringAfterLast('/')) }
                        .thenBy { it.key.substringAfterLast('/').lowercase(Locale.ROOT) }
                )
                val letterCounts = LinkedHashMap<String, Int>()
                grouped.forEach { (fullPath, _) ->
                    val ltr = PinyinIndexer.initialLetter(fullPath.substringAfterLast('/'))
                    letterCounts[ltr] = (letterCounts[ltr] ?: 0) + 1
                }
                var lastLetter = ""
                grouped.forEach { (fullPath, list) ->
                    val leafName = fullPath.substringAfterLast('/')
                    val ltr = PinyinIndexer.initialLetter(leafName)
                    if (ltr != lastLetter) {
                        lastLetter = ltr
                        items.add(LibraryItem.SectionHeader(ltr, letterCounts[ltr] ?: 0))
                    }
                    items.add(
                        LibraryItem.FolderCard(
                            key = fullPath,
                            displayName = leafName,
                            isTreeNode = false,
                            count = list.size,
                            preview1 = list.getOrNull(0)?.let { "♪ ${it.title}" },
                            preview2 = list.getOrNull(1)?.let { "♪ ${it.title}" },
                            isSelectionMode = isSelectionMode && selectionKind == "FOLDER",
                            isSelected = isSelectionMode && selectionKind == "FOLDER" && fullPath in selectedGroupKeys,
                            indexLetter = ltr
                        )
                    )
                }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        // Mode 1: Hierarchy Root-Path Mode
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
            if (!isHydratingCache) items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_library)))
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        val childFoldersMap = linkedMapOf<String, MutableList<Track>>()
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
            compareBy<Map.Entry<String, MutableList<Track>>> { PinyinIndexer.letterOrder(PinyinIndexer.initialLetter(it.key.substringAfterLast('/'))) }
                .thenBy { PinyinIndexer.sortKey(it.key.substringAfterLast('/')) }
                .thenBy { it.key.substringAfterLast('/').lowercase(Locale.ROOT) }
        )

        val folderLetterCounts = LinkedHashMap<String, Int>()
        if (sortedChildFolders.size >= 4) {
            sortedChildFolders.forEach { (childFullPath, _) ->
                val ltr = PinyinIndexer.initialLetter(childFullPath.substringAfterLast('/'))
                folderLetterCounts[ltr] = (folderLetterCounts[ltr] ?: 0) + 1
            }
        }
        var lastFolderLetter = ""
        sortedChildFolders.forEach { (childFullPath, subtreeTracks) ->
            val displayName = childFullPath.substringAfterLast('/')
            val ltr = PinyinIndexer.initialLetter(displayName)
            if (sortedChildFolders.size >= 4 && ltr != lastFolderLetter) {
                lastFolderLetter = ltr
                items.add(LibraryItem.SectionHeader(ltr, folderLetterCounts[ltr] ?: 0))
            }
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
                    isSelectionMode = isSelectionMode && selectionKind == "FOLDER",
                    isSelected = isSelectionMode && selectionKind == "FOLDER" && childFullPath in selectedGroupKeys,
                    indexLetter = ltr
                )
            )
        }

        val sortedDirect = sortTracks(directTracks)
        page.renderedQueue = sortedDirect
        sortedDirect.forEachIndexed { idx, tr -> items.add(makeTrackRow(tr, idx)) }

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
                tracks.forEachIndexed { idx, tr -> items.add(makeTrackRow(tr, idx)) }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        page.subBackBar.visibility = View.GONE
        val grouped = allTracks.groupBy { it.artist }.entries.sortedWith(
            compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.letterOrder(PinyinIndexer.initialLetter(it.key)) }
                .thenBy { PinyinIndexer.sortKey(it.key) }
                .thenBy { it.key.lowercase(Locale.ROOT) }
                .thenByDescending { it.value.size }
        )
        val items = mutableListOf<LibraryItem>()
        if (grouped.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_list)))
        } else {
            val letterCounts = LinkedHashMap<String, Int>()
            grouped.forEach { (artistName, _) ->
                val ltr = PinyinIndexer.initialLetter(artistName)
                letterCounts[ltr] = (letterCounts[ltr] ?: 0) + 1
            }
            var lastLetter = ""
            grouped.forEach { (artistName, list) ->
                val ltr = PinyinIndexer.initialLetter(artistName)
                if (ltr != lastLetter) {
                    lastLetter = ltr
                    items.add(LibraryItem.SectionHeader(ltr, letterCounts[ltr] ?: 0))
                }
                items.add(
                    LibraryItem.ArtistCard(
                        artistName = artistName,
                        count = list.size,
                        preview1 = list.getOrNull(0)?.title,
                        preview2 = list.getOrNull(1)?.title,
                        sampleUris = list.take(4).map { it.uriString },
                        isSelectionMode = isSelectionMode && selectionKind == "ARTIST",
                        isSelected = isSelectionMode && selectionKind == "ARTIST" && artistName in selectedGroupKeys,
                        indexLetter = ltr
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
                tracks.forEachIndexed { idx, tr -> items.add(makeTrackRow(tr, idx)) }
            }
            page.adapter.submit(items, t, store.sizeScaleMode)
            return
        }

        page.subBackBar.visibility = View.GONE
        val grouped = allTracks.groupBy { it.album }.entries.sortedWith(
            compareBy<Map.Entry<String, List<Track>>> { PinyinIndexer.letterOrder(PinyinIndexer.initialLetter(it.key)) }
                .thenBy { PinyinIndexer.sortKey(it.key) }
                .thenBy { it.key.lowercase(Locale.ROOT) }
                .thenByDescending { it.value.size }
        )
        val items = mutableListOf<LibraryItem>()
        if (grouped.isEmpty()) {
            items.add(LibraryItem.EmptyHint(getString(if (isScanning) R.string.scanning_folder else R.string.empty_list)))
        } else {
            val letterCounts = LinkedHashMap<String, Int>()
            grouped.forEach { (albumName, _) ->
                val ltr = PinyinIndexer.initialLetter(albumName)
                letterCounts[ltr] = (letterCounts[ltr] ?: 0) + 1
            }
            var lastLetter = ""
            grouped.forEachIndexed { idx, (albumName, list) ->
                val ltr = PinyinIndexer.initialLetter(albumName)
                if (ltr != lastLetter) {
                    lastLetter = ltr
                    items.add(LibraryItem.SectionHeader(ltr, letterCounts[ltr] ?: 0))
                }
                items.add(
                    LibraryItem.AlbumCard(
                        albumName = albumName,
                        count = list.size,
                        preview1 = list.getOrNull(0)?.title,
                        preview2 = list.getOrNull(1)?.title,
                        sampleUris = list.take(4).map { it.uriString },
                        colorSeed = idx,
                        isSelectionMode = isSelectionMode && selectionKind == "ALBUM",
                        isSelected = isSelectionMode && selectionKind == "ALBUM" && albumName in selectedGroupKeys,
                        indexLetter = ltr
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
                renderTab(TAB_PLAYLISTS, preserveCurrentScroll = true)
                if (existing == null && selectedPlaylistId == null) {
                    pageHolders[TAB_PLAYLISTS]?.let { p ->
                        val lastIdx = (p.adapter.itemCount - 1).coerceAtLeast(0)
                        p.recycler.post { p.recycler.scrollToPosition(lastIdx) }
                    }
                }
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
                    renderTab(TAB_PLAYLISTS, preserveCurrentScroll = true)
                }
            }
            .show()
    }

    private fun showTrackQuickTagDialog(track: Track) {
        val builtIns = PlaylistTag.values()
        val customs = store.getCustomPlaylists()
        val items = mutableListOf<String>()
        items.add("⏭ ${getString(R.string.play_next_action)}")
        items.add("➕ ${getString(R.string.add_to_queue_action)}")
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
        items.add("💾 ${getString(R.string.export_lrc_btn)}")

        AlertDialog.Builder(this)
            .setTitle(track.title)
            .setItems(items.toTypedArray()) { _, which ->
                val baseOffset = 2
                when {
                    which == 0 -> {
                        musicService?.playNext(track)
                        Toast.makeText(this, getString(R.string.play_next_done), Toast.LENGTH_SHORT).show()
                    }
                    which == 1 -> {
                        musicService?.addTracksToQueueEnd(listOf(track))
                        Toast.makeText(this, getString(R.string.added_to_queue_count, 1), Toast.LENGTH_SHORT).show()
                    }
                    which < baseOffset + builtIns.size -> {
                        val tag = builtIns[which - baseOffset]
                        val added = store.togglePlaylistTag(tag, track.id)
                        val msg = if (added) getString(R.string.added_to, tag.icon, getString(tag.labelResId))
                        else getString(R.string.removed_from, tag.icon, getString(tag.labelResId))
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        refreshMoodButtonsUi()
                        musicService?.refreshNotification()
                        renderTab(TAB_PLAYLISTS, preserveCurrentScroll = true)
                    }
                    which < baseOffset + builtIns.size + customs.size -> {
                        val cp = customs[which - baseOffset - builtIns.size]
                        val added = store.toggleCustomPlaylistTrack(cp.id, track.id)
                        val msg = if (added) getString(R.string.added_to, cp.icon, cp.name)
                        else getString(R.string.removed_from, cp.icon, cp.name)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        renderTab(TAB_PLAYLISTS, preserveCurrentScroll = true)
                    }
                    which == baseOffset + builtIns.size + customs.size -> openLyricEditor(track)
                    which == baseOffset + builtIns.size + customs.size + 1 -> {
                        lyricImportTargetTrack = track
                        importLrcLauncher.launch(arrayOf("*/*"))
                    }
                    else -> launchExportLrc(track)
                }
            }
            .show()
    }

    private fun showNowPlayingMoreMenu() {
        val track = currentTrack
        val items = arrayOf(
            "➕ ${getString(R.string.add_to_playlist)}",
            "📋 ${getString(R.string.play_queue_title)}",
            "⏩ ${getString(R.string.speed_pitch_title)}",
            "📝 ${getString(R.string.edit_lyric_btn)}",
            "📂 ${getString(R.string.import_lrc_btn)}",
            "💾 ${getString(R.string.export_lrc_btn)}",
            "⏱ ${getString(R.string.btn_timer)}",
            "🎨 ${getString(R.string.btn_theme)}",
            "⚙️ ${getString(R.string.settings_title)}"
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> if (track != null) showTrackQuickTagDialog(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    1 -> showQueueDialog()
                    2 -> showSpeedPitchDialog()
                    3 -> if (track != null) openLyricEditor(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    4 -> if (track != null) {
                        lyricImportTargetTrack = track
                        importLrcLauncher.launch(arrayOf("*/*"))
                    } else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    5 -> if (track != null) launchExportLrc(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    6 -> showSleepTimerDialog()
                    7 -> showThemeDialog()
                    8 -> openSettingsPage()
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
        val eq = musicService?.getOrCreateEqualizer()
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
                renderAllTabs(preserveScroll = false)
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
            musicService?.pauseWithOptionalFade()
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
                // Save current track cache right before locale recreation so library stays intact!
                if (allTracks.isNotEmpty()) store.saveCachedTracks(allTracks)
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
        if (MusicPlaybackService.onExitAppListener === exitAppCallback) {
            MusicPlaybackService.onExitAppListener = null
        }
        store.flushStatsNow()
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
