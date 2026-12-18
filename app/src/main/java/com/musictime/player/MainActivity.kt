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
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: LocalStore
    private var musicService: MusicPlaybackService? = null
    private var serviceBound = false

    private val allTracks = mutableListOf<Track>()
    private var currentTrack: Track? = null
    private var currentLyrics: List<LyricLine> = emptyList()
    private var currentSort = SortMode.AZ
    private var currentTab = "FOLDERS" // SONGS, PLAYLISTS, FOLDERS, ARTISTS, ALBUMS, RECENT, MOST, HAS_LYRIC
    private var selectedSubGroup: String? = null // folder / artist / album / playlist key
    private var searchQuery = ""
    private var isSearchVisible = false
    private var isNowPlayingOpen = false
    private var showInlineLyrics = false
    private var userSeekingProgress = false

    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null

    // Root views
    private lateinit var rootFrame: FrameLayout
    private lateinit var libraryScreen: LinearLayout
    private lateinit var libraryTopBar: LinearLayout
    private lateinit var searchBarContainer: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var pillTabRow: LinearLayout
    private lateinit var contentScroll: ScrollView
    private lateinit var contentContainer: LinearLayout
    private lateinit var indexSidebar: LinearLayout
    private val sectionAnchorViews = mutableMapOf<String, View>()

    // Mini player
    private lateinit var miniBar: LinearLayout
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlayBtn: ImageView
    private lateinit var miniNextBtn: ImageView

    // Full-screen Now Playing page
    private lateinit var playerScreen: LinearLayout
    private lateinit var npCoverCard: FrameLayout
    private lateinit var npCoverImg: ImageView
    private lateinit var npLyricOverlay: TextView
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
    private lateinit var npLyricToggleBtn: TextView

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
            reloadLibrary()
            Toast.makeText(this, getString(R.string.folder_imported), Toast.LENGTH_SHORT).show()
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
                    val line = LyricEngine.findActiveLine(currentLyrics, pos)
                    if (line.isNotEmpty()) {
                        npLyricOverlay.text = line
                        if (LyricOverlayService.isShowing) {
                            runCatching {
                                startService(Intent(this@MainActivity, LyricOverlayService::class.java).apply {
                                    action = LyricOverlayService.ACTION_UPDATE_TEXT
                                    putExtra(LyricOverlayService.EXTRA_TEXT, line)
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
                }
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
                    isNowPlayingOpen -> closeNowPlaying()
                    selectedSubGroup != null -> {
                        selectedSubGroup = null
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

        reloadLibrary()
        handler.post(tickRunnable)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) reloadLibrary()
    }

    private fun theme(): ThemePreset = MusicThemes.PRESETS.getOrElse(store.themeIndex) { MusicThemes.PRESETS.first() }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun scaledSp(base: Float): Float {
        return when (store.sizeScaleMode) {
            0 -> base * 0.90f
            2 -> base * 1.15f
            else -> base
        }
    }

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeWidthDp: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0 && strokeWidthDp > 0) setStroke(dp(strokeWidthDp), strokeColor)
        }
    }

    private fun buildRootUi() {
        rootFrame = FrameLayout(this)

        buildLibraryScreen()
        buildNowPlayingScreen()

        rootFrame.addView(libraryScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        rootFrame.addView(playerScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playerScreen.visibility = View.GONE

        setContentView(rootFrame)
    }

    private fun buildLibraryScreen() {
        libraryScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top Bar (Logo + Title + Search / Sort / Settings)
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
            tag = "PRIMARY_TEXT"
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(19f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchIcon = topIconBtn(R.drawable.ic_search) {
            isSearchVisible = !isSearchVisible
            searchBarContainer.visibility = if (isSearchVisible) View.VISIBLE else View.GONE
            if (!isSearchVisible) searchInput.setText("")
        }
        val sortIcon = topIconBtn(R.drawable.ic_sort) { showSortDialog() }
        val settingsIcon = topIconBtn(R.drawable.ic_settings) { showSettingsDialog() }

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

        // Horizontal Pill Tabs (歌曲 | 歌单 | 文件夹 | 艺术家 | 专辑 | 最近 | 最多 | 有词)
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        pillTabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabScroll.addView(pillTabRow)
        libraryScreen.addView(tabScroll)

        // Middle content area + Right-side A-Z sidebar
        val midRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        contentScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isVerticalScrollBarEnabled = false
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(6), dp(90))
        }
        contentScroll.addView(contentContainer)

        indexSidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(8), dp(4), dp(84))
            layoutParams = LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val letters = listOf("#", "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M", "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z")
        letters.forEach { ch ->
            val tv = TextView(this).apply {
                text = ch
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                setOnClickListener {
                    val anchor = sectionAnchorViews[ch]
                    if (anchor != null) {
                        contentScroll.smoothScrollTo(0, anchor.top)
                    } else {
                        Toast.makeText(this@MainActivity, ch, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            indexSidebar.addView(tv)
        }

        midRow.addView(contentScroll)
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
            setOnClickListener {
                val p = musicService?.player ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else if (currentTrack != null) p.play() else Toast.makeText(this@MainActivity, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            }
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

    private fun buildNowPlayingScreen() {
        playerScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(24))
        }

        // Top nav row (Collapse down arrow, desktop lyric toggle, more options)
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
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        npLyricToggleBtn = TextView(this).apply {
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
        topNav.addView(npLyricToggleBtn)
        topNav.addView(moreBtn)
        playerScreen.addView(topNav)

        // Square rounded cover art card (tap to toggle inline LRC lyrics!)
        npCoverCard = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                setMargins(dp(10), dp(12), dp(10), dp(16))
            }
            clipToOutline = true
            background = roundedBg(0xFF0A3264.toInt(), 24)
            setOnClickListener {
                showInlineLyrics = !showInlineLyrics
                npLyricOverlay.visibility = if (showInlineLyrics) View.VISIBLE else View.GONE
            }
        }
        npCoverImg = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        npLyricOverlay = TextView(this).apply {
            text = getString(R.string.no_lyric_hint)
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(18f))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        npCoverCard.addView(npCoverImg)
        npCoverCard.addView(npLyricOverlay)
        playerScreen.addView(npCoverCard)

        // Title + Artist + Heart icon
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(23f))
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
        playerScreen.addView(infoRow)

        // 5 Quick Playlist Mood Buttons with REAL highlight state
        npMoodRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(12))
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
                val label = TextView(this@MainActivity).apply {
                    text = tag.icon
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    gravity = Gravity.CENTER
                }
                addView(label)
                setOnClickListener { handleTagClick(tag) }
            }
            npMoodButtons[tag] = chip
            npMoodRow.addView(chip)
        }
        playerScreen.addView(npMoodRow)

        // Progress SeekBar + timestamps
        npSeekBar = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) npElapsed.text = formatTimeMs(progress.toLong())
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userSeekingProgress = true
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    userSeekingProgress = false
                    musicService?.player?.seekTo((seekBar?.progress ?: 0).toLong())
                }
            })
        }
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), dp(14))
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
        playerScreen.addView(npSeekBar)
        playerScreen.addView(timeRow)

        // Large Bold Playback Controls (Prev | Play/Pause | Next)
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(22))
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
            layoutParams = LinearLayout.LayoutParams(dp(78), dp(78))
            setOnClickListener {
                val p = musicService?.player ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else if (currentTrack != null) p.play() else Toast.makeText(this@MainActivity, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            }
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
        playerScreen.addView(ctrlRow)

        // Bottom Bar: EQ icon | 0% ~ 200% Independent Volume Pill | Loop/Shuffle icon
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
        playerScreen.addView(bottomRow)
    }

    private fun topIconBtn(resId: Int, onClick: () -> Unit): ImageView {
        return ImageView(this).apply {
            setImageResource(resId)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { onClick() }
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
        if (!liked) {
            npHeartTopBtn.setColorFilter(t.textPrimary)
        } else {
            npHeartTopBtn.clearColorFilter()
        }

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
        playerScreen.visibility = View.VISIBLE
        libraryScreen.visibility = View.GONE
        refreshMoodButtonsUi()
    }

    private fun closeNowPlaying() {
        isNowPlayingOpen = false
        playerScreen.visibility = View.GONE
        libraryScreen.visibility = View.VISIBLE
    }

    private fun syncCurrentTrackUi(track: Track) {
        currentTrack = track
        miniTitle.text = track.title
        miniArtist.text = track.artist
        npTitle.text = track.title
        npArtist.text = track.artist

        val dur = if (track.durationMs > 0L) track.durationMs else AlbumArtLoader.getDurationMs(this, track.uriString)
        if (dur > 0L) {
            npTotal.text = formatTimeMs(dur)
            npSeekBar.max = dur.toInt()
        }

        val lrcRaw = store.getLyric(track.id)
        currentLyrics = LyricEngine.parseLrc(lrcRaw)
        val firstLine = if (currentLyrics.isEmpty()) getString(R.string.no_lyric_hint) else currentLyrics.first().text
        npLyricOverlay.text = firstLine

        AlbumArtLoader.loadAsync(this, track.uriString, theme()) { bmp ->
            if (currentTrack?.id == track.id) {
                miniCover.setImageBitmap(bmp)
                npCoverImg.setImageBitmap(bmp)
            }
        }
        refreshMoodButtonsUi()
    }

    private fun updatePlayPauseIcons(isPlaying: Boolean) {
        val res = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
        miniPlayBtn.setImageResource(res)
        npPlayBtn.setImageResource(res)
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
            val child = indexSidebar.getChildAt(i)
            if (child is TextView) child.setTextColor(t.textSecondary)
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
        npLyricToggleBtn.setTextColor(t.textPrimary)
        npLyricToggleBtn.background = roundedBg(if (t.isDark) 0x33FFFFFF else 0x66FFFFFF, 16)

        val volPill = playerScreen.findViewWithTag<View>("VOL_PILL")
        volPill?.background = roundedBg(if (t.isDark) 0x33FFFFFF else 0x66FFFFFF, 22)

        tintPlayerChrome(playerScreen, t.textPrimary)
        updatePlayModeIcon()
        refreshMoodButtonsUi()

        val art = currentTrack?.let { AlbumArtLoader.getCachedOrNull(it.uriString) } ?: AlbumArtLoader.makePlaceholder(this, t)
        miniCover.setImageBitmap(art)
        npCoverImg.setImageBitmap(art)

        renderTabs()
        renderContent()

        if (LyricOverlayService.isShowing) {
            runCatching {
                startService(Intent(this, LyricOverlayService::class.java).apply {
                    action = LyricOverlayService.ACTION_UPDATE_STYLE
                })
            }
        }
    }

    private fun tintPlayerChrome(group: ViewGroup, color: Int) {
        for (i in 0 until group.childCount) {
            val v = group.getChildAt(i)
            if (v is ImageView && v !== npCoverImg && v !== npHeartTopBtn) {
                v.setColorFilter(color)
            } else if (v is ViewGroup && v !== npMoodRow && v !== npCoverCard) {
                tintPlayerChrome(v, color)
            }
        }
    }

    private fun renderTabs() {
        val t = theme()
        pillTabRow.removeAllViews()
        val tabs = listOf(
            "SONGS" to getString(R.string.tab_songs),
            "PLAYLISTS" to getString(R.string.tab_playlists),
            "FOLDERS" to getString(R.string.tab_folders),
            "ARTISTS" to getString(R.string.tab_artists),
            "ALBUMS" to getString(R.string.tab_albums),
            "RECENT" to getString(R.string.tab_recent),
            "MOST" to getString(R.string.tab_most),
            "HAS_LYRIC" to getString(R.string.tab_has_lyric)
        )
        tabs.forEach { (key, label) ->
            val active = currentTab == key
            val pill = TextView(this).apply {
                text = label
                typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (active) Color.WHITE else t.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                setPadding(dp(18), dp(8), dp(18), dp(8))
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
                    renderTabs()
                    renderContent()
                }
            }
            pillTabRow.addView(pill)
        }
    }

    private fun reloadLibrary() {
        allTracks.clear()
        val seenUris = mutableSetOf<String>()

        store.getImportedFolders().forEach { folderUriStr ->
            val tree = DocumentFile.fromTreeUri(this, Uri.parse(folderUriStr)) ?: return@forEach
            val folderName = tree.name ?: getString(R.string.imported_folder_default)
            scanDocumentTree(tree, folderName, seenUris)
        }

        if (store.autoScanEnabled) {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Audio.Media.MIME_TYPE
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

                    while (cursor.moveToNext()) {
                        val mime = cursor.getString(mimeCol) ?: ""
                        if (mime.startsWith("video/")) continue
                        val id = cursor.getLong(idCol)
                        val contentUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString()).toString()
                        if (!seenUris.add(contentUri)) continue
                        allTracks.add(
                            Track(
                                id = "ms_$id",
                                title = cursor.getString(titleCol) ?: "Unknown",
                                artist = cursor.getString(artistCol) ?: "Unknown",
                                album = cursor.getString(albumCol) ?: "Unknown",
                                folderName = cursor.getString(bucketCol) ?: getString(R.string.local_music_default),
                                uriString = contentUri,
                                durationMs = cursor.getLong(durCol)
                            )
                        )
                    }
                }
            }
        }
        renderContent()
    }

    private fun scanDocumentTree(dir: DocumentFile, folderName: String, seenUris: MutableSet<String>) {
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
                scanDocumentTree(file, file.name ?: folderName, seenUris)
            } else if (file.isFile) {
                val name = file.name ?: continue
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in blockedExt) continue
                val mime = file.type ?: ""
                if (!mime.startsWith("audio/") && ext !in audioExt) continue
                val uriStr = file.uri.toString()
                if (!seenUris.add(uriStr)) continue
                val baseName = name.substringBeforeLast('.')
                val trackId = "doc_${uriStr.hashCode()}"
                if (!store.hasLyric(trackId)) {
                    lrcMap[baseName.lowercase(Locale.ROOT)]?.let { lrcUri ->
                        runCatching {
                            contentResolver.openInputStream(lrcUri)?.use { input ->
                                val text = BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
                                if (text.isNotBlank()) store.saveLyric(trackId, text)
                            }
                        }
                    }
                }
                allTracks.add(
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
            SortMode.AZ, SortMode.TITLE -> list.sortedBy { it.title.lowercase(Locale.ROOT) }
            SortMode.PLAY_COUNT -> list.sortedByDescending { store.getPlayCount(it.id) }
            SortMode.DURATION -> list.sortedByDescending { it.durationMs }
            SortMode.ARTIST -> list.sortedBy { it.artist.lowercase(Locale.ROOT) }
        }
    }

    private fun letterKeyOf(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "#"
        val c = trimmed.first().uppercaseChar()
        return if (c in 'A'..'Z') c.toString() else "#"
    }

    private fun renderContent() {
        val t = theme()
        contentContainer.removeAllViews()
        sectionAnchorViews.clear()

        if (searchQuery.isNotEmpty()) {
            val hits = sortTracks(allTracks.filter {
                it.title.contains(searchQuery, true) ||
                    it.artist.contains(searchQuery, true) ||
                    it.album.contains(searchQuery, true) ||
                    it.folderName.contains(searchQuery, true)
            })
            renderTrackList(hits, getString(R.string.search_results, hits.size))
            return
        }

        if (selectedSubGroup != null) {
            val groupTracks = when (currentTab) {
                "FOLDERS" -> allTracks.filter { it.folderName == selectedSubGroup }
                "ARTISTS" -> allTracks.filter { it.artist == selectedSubGroup }
                "ALBUMS" -> allTracks.filter { it.album == selectedSubGroup }
                "PLAYLISTS" -> {
                    val tag = PlaylistTag.values().firstOrNull { it.key == selectedSubGroup }
                    if (tag != null) allTracks.filter { it.id in store.getPlaylistIds(tag) } else emptyList()
                }
                else -> emptyList()
            }
            val backBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(4), dp(8), dp(12))
                val backBtn = ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_back)
                    setColorFilter(t.textPrimary)
                    setPadding(dp(6), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    setOnClickListener {
                        selectedSubGroup = null
                        renderContent()
                    }
                }
                val labelText = if (currentTab == "PLAYLISTS") {
                    val tag = PlaylistTag.values().firstOrNull { it.key == selectedSubGroup }
                    if (tag != null) "${tag.icon} ${getString(tag.labelResId)}" else selectedSubGroup
                } else {
                    selectedSubGroup
                }
                val heading = TextView(this@MainActivity).apply {
                    text = "$labelText (${groupTracks.size})"
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(t.textPrimary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(17f))
                }
                addView(backBtn)
                addView(heading)
            }
            contentContainer.addView(backBar)
            renderTrackList(sortTracks(groupTracks), null)
            return
        }

        when (currentTab) {
            "FOLDERS" -> renderFolderGrid()
            "PLAYLISTS" -> renderPlaylistGrid()
            "ARTISTS" -> renderGroupGrid(allTracks.groupBy { it.artist }.toSortedMap(), getString(R.string.tab_artists), "🎤")
            "ALBUMS" -> renderGroupGrid(allTracks.groupBy { it.album }.toSortedMap(), getString(R.string.tab_albums), "💿")
            "RECENT" -> {
                val order = store.getRecentIds()
                val list = allTracks.filter { it.id in order }.sortedBy { order.indexOf(it.id) }
                renderTrackList(list, getString(R.string.tab_recent))
            }
            "MOST" -> renderTrackList(allTracks.sortedByDescending { store.getPlayCount(it.id) }, getString(R.string.tab_most))
            "HAS_LYRIC" -> renderTrackList(sortTracks(allTracks.filter { store.hasLyric(it.id) }), getString(R.string.tab_has_lyric))
            else -> renderTrackList(sortTracks(allTracks), getString(R.string.tab_songs))
        }
    }

    private fun renderFolderGrid() {
        val t = theme()
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(12))
        }
        val title = TextView(this).apply {
            text = getString(R.string.internal_storage)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(t.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(15f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val importBtn = TextView(this).apply {
            text = "+ ${getString(R.string.btn_import_folder)}"
            setTextColor(t.accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = roundedBg(if (t.isDark) 0x22FFFFFF else 0xFFFFFFFF.toInt(), 16)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12.5f))
            setOnClickListener { pickFolderLauncher.launch(null) }
        }
        headerRow.addView(title)
        headerRow.addView(importBtn)
        contentContainer.addView(headerRow)

        if (allTracks.isEmpty()) {
            contentContainer.addView(emptyStateView(getString(R.string.empty_library)))
            return
        }

        val grouped = allTracks.groupBy { it.folderName }.entries.sortedBy { it.key.lowercase(Locale.ROOT) }
        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()

        var i = 0
        while (i < grouped.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            }
            for (col in 0..1) {
                val idx = i + col
                if (idx < grouped.size) {
                    val entry = grouped[idx]
                    val card = createFolderCard(entry.key, entry.value, cardBg, t)
                    val keyLetter = letterKeyOf(entry.key)
                    if (!sectionAnchorViews.containsKey(keyLetter)) {
                        sectionAnchorViews[keyLetter] = row
                    }
                    card.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col == 0) marginEnd = dp(6) else marginStart = dp(6)
                    }
                    row.addView(card)
                } else {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(6) }
                    })
                }
            }
            contentContainer.addView(row)
            i += 2
        }
    }

    private fun createFolderCard(folderName: String, items: List<Track>, cardBg: Int, t: ThemePreset): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = roundedBg(cardBg, 18)
            elevation = dp(1).toFloat()

            val icon = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_folder_solid)
                setColorFilter(t.accent)
                layoutParams = LinearLayout.LayoutParams(dp(78), dp(66)).apply {
                    bottomMargin = dp(10)
                }
            }
            val nameTv = TextView(this@MainActivity).apply {
                text = folderName
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(t.textPrimary)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            }
            addView(icon)
            addView(nameTv)

            val previews = items.take(2)
            previews.forEach { tr ->
                val pTv = TextView(this@MainActivity).apply {
                    text = "♪ ${tr.title}"
                    setTextColor(t.textSecondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(11.5f))
                    setPadding(0, dp(2), 0, 0)
                }
                addView(pTv)
            }

            setOnClickListener {
                selectedSubGroup = folderName
                renderContent()
            }
        }
    }

    private fun renderPlaylistGrid() {
        val t = theme()
        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        val tags = PlaylistTag.values()
        var i = 0
        while (i < tags.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            }
            for (col in 0..1) {
                val idx = i + col
                if (idx < tags.size) {
                    val tag = tags[idx]
                    val count = store.getPlaylistIds(tag).size
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(18), dp(18), dp(18), dp(18))
                        background = roundedBg(cardBg, 18)
                        elevation = dp(1).toFloat()
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (col == 0) marginEnd = dp(6) else marginStart = dp(6)
                        }
                        val emojiTv = TextView(this@MainActivity).apply {
                            text = tag.icon
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                        }
                        val nameTv = TextView(this@MainActivity).apply {
                            text = getString(tag.labelResId)
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(t.textPrimary)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(15.5f))
                            setPadding(0, dp(10), 0, dp(2))
                        }
                        val cntTv = TextView(this@MainActivity).apply {
                            text = getString(R.string.tracks_count, count)
                            setTextColor(t.textSecondary)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
                        }
                        addView(emojiTv)
                        addView(nameTv)
                        addView(cntTv)
                        setOnClickListener {
                            selectedSubGroup = tag.key
                            renderContent()
                        }
                    }
                    row.addView(card)
                } else {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(6) }
                    })
                }
            }
            contentContainer.addView(row)
            i += 2
        }
    }

    private fun renderGroupGrid(map: Map<String, List<Track>>, header: String, badge: String) {
        val t = theme()
        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        if (map.isEmpty()) {
            contentContainer.addView(emptyStateView(getString(R.string.empty_list)))
            return
        }
        val title = TextView(this).apply {
            text = "$header (${map.size})"
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(t.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }
        contentContainer.addView(title)

        map.forEach { (name, tracks) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = roundedBg(cardBg, 16)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                val iconTv = TextView(this@MainActivity).apply {
                    text = badge
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    setPadding(0, 0, dp(12), 0)
                }
                val col = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this@MainActivity).apply {
                    text = name
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(t.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
                })
                col.addView(TextView(this@MainActivity).apply {
                    text = getString(R.string.tracks_count, tracks.size)
                    setTextColor(t.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
                })
                addView(iconTv)
                addView(col)
                setOnClickListener {
                    selectedSubGroup = name
                    renderContent()
                }
            }
            val keyLetter = letterKeyOf(name)
            if (!sectionAnchorViews.containsKey(keyLetter)) sectionAnchorViews[keyLetter] = row
            contentContainer.addView(row)
        }
    }

    private fun renderTrackList(tracks: List<Track>, header: String?) {
        val t = theme()
        val cardBg = if (t.isDark) 0xFF23252C.toInt() else 0xFFFFFFFF.toInt()
        if (header != null) {
            contentContainer.addView(TextView(this).apply {
                text = header
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(t.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                setPadding(dp(4), dp(4), dp(4), dp(10))
            })
        }
        if (tracks.isEmpty()) {
            contentContainer.addView(emptyStateView(getString(R.string.empty_list)))
            return
        }

        tracks.forEachIndexed { idx, track ->
            val isCurrent = currentTrack?.id == track.id
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(8), dp(10))
                background = roundedBg(if (isCurrent) t.miniBarBg else cardBg, 14)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }

                val badge = TextView(this@MainActivity).apply {
                    text = "♪"
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    background = roundedBg(t.accent, 10)
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                }
                val col = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val titleTv = TextView(this@MainActivity).apply {
                    text = track.title
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(if (isCurrent) t.accent else t.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14.5f))
                }
                val pc = store.getPlayCount(track.id)
                val lrcMark = if (store.hasLyric(track.id)) " • LRC" else ""
                val subTv = TextView(this@MainActivity).apply {
                    text = "${track.artist} • ${pc}$lrcMark"
                    setTextColor(t.textSecondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
                }
                col.addView(titleTv)
                col.addView(subTv)

                val menuBtn = ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_more_vert)
                    setColorFilter(t.textSecondary)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
                    setOnClickListener { showTrackQuickTagDialog(track) }
                }

                addView(badge)
                addView(col)
                addView(menuBtn)

                setOnClickListener {
                    musicService?.playQueue(tracks, idx)
                    syncCurrentTrackUi(track)
                    renderContent()
                }
            }
            val keyLetter = letterKeyOf(track.title)
            if (!sectionAnchorViews.containsKey(keyLetter)) sectionAnchorViews[keyLetter] = row
            contentContainer.addView(row)
        }
    }

    private fun emptyStateView(msg: String): TextView {
        return TextView(this).apply {
            text = msg
            setTextColor(theme().textSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(48))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
        }
    }

    private fun showTrackQuickTagDialog(track: Track) {
        val tags = PlaylistTag.values()
        val items = tags.map { tag ->
            val mark = if (store.isInPlaylist(tag, track.id)) "✓ " else ""
            "$mark${tag.icon} ${getString(tag.labelResId)}"
        }.toMutableList()
        items.add("📝 ${getString(R.string.btn_lyric)}")

        AlertDialog.Builder(this)
            .setTitle(track.title)
            .setItems(items.toTypedArray()) { _, which ->
                if (which < tags.size) {
                    val tag = tags[which]
                    val added = store.togglePlaylistTag(tag, track.id)
                    val msg = if (added) getString(R.string.added_to, tag.icon, getString(tag.labelResId)) else getString(R.string.removed_from, tag.icon, getString(tag.labelResId))
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    refreshMoodButtonsUi()
                    musicService?.refreshNotification()
                    renderContent()
                } else {
                    currentTrack = track
                    showLyricEditorDialog(track)
                }
            }
            .show()
    }

    private fun showNowPlayingMoreMenu() {
        val track = currentTrack
        val items = arrayOf(
            "📝 ${getString(R.string.btn_lyric)}",
            "⏱ ${getString(R.string.btn_timer)}",
            "🎨 ${getString(R.string.btn_theme)}",
            "⚙️ ${getString(R.string.settings_title)}"
        )
        AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> if (track != null) showLyricEditorDialog(track) else Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
                    1 -> showSleepTimerDialog()
                    2 -> showThemeDialog()
                    3 -> showSettingsDialog()
                }
            }
            .show()
    }

    private fun showSettingsDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }

        val statsTv = TextView(this).apply {
            text = getString(R.string.stats_format, formatSeconds(store.totalPlaySeconds), formatSeconds(store.appOpenSeconds))
            setPadding(0, dp(4), 0, dp(10))
            typeface = Typeface.DEFAULT_BOLD
        }
        box.addView(statsTv)

        val scanSwitch = Switch(this).apply {
            text = getString(R.string.auto_scan_label)
            isChecked = store.autoScanEnabled
            setOnCheckedChangeListener { _, checked ->
                store.autoScanEnabled = checked
                reloadLibrary()
            }
        }
        val duckSwitch = Switch(this).apply {
            text = getString(R.string.anti_duck_label)
            isChecked = store.antiDuckEnabled
            setOnCheckedChangeListener { _, checked ->
                store.antiDuckEnabled = checked
                musicService?.setAntiDuckMode(checked)
            }
        }
        box.addView(scanSwitch)
        box.addView(duckSwitch)

        val actions = listOf(
            "📁 ${getString(R.string.btn_import_folder)}" to { pickFolderLauncher.launch(null) },
            "🧩 ${getString(R.string.add_qs_tile)}" to { requestAddQuickSettingsTile() },
            "🎵 ${getString(R.string.tile_label)}" to { toggleDesktopLyric() },
            "🎚 ${getString(R.string.btn_eq)}" to { showEqualizerDialog() },
            "⏱ ${getString(R.string.btn_timer)}" to { showSleepTimerDialog() },
            "🎨 ${getString(R.string.btn_theme)}" to { showThemeDialog() },
            "🌐 ${getString(R.string.btn_language)}" to { showLanguageDialog() },
            "💾 ${getString(R.string.btn_backup)}" to { showBackupDialog() }
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.settings_title))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(getString(R.string.ok), null)
            .create()

        actions.forEach { (label, fn) ->
            val btn = TextView(this).apply {
                text = label
                setPadding(dp(8), dp(12), dp(8), dp(12))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(15f))
                setOnClickListener {
                    dialog.dismiss()
                    fn()
                }
            }
            box.addView(btn)
        }
        dialog.show()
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
                    currentLyrics = LyricEngine.parseLrc(raw)
                    npLyricOverlay.text = if (currentLyrics.isEmpty()) getString(R.string.no_lyric_hint) else currentLyrics.first().text
                }
                renderContent()
                Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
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
