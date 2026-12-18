package com.musictime.player

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity : AppCompatActivity() {

    private lateinit var store: LocalStore
    private var musicService: MusicPlaybackService? = null
    private var serviceBound = false

    private val allTracks = mutableListOf<Track>()
    private var activeQueue: List<Track> = emptyList()
    private var currentTrack: Track? = null
    private var currentLyrics: List<LyricLine> = emptyList()
    private var currentSort = SortMode.AZ
    private var currentFilter = "FOLDERS"
    private var searchQuery = ""
    private var selectedFolder: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null

    private lateinit var rootContainer: LinearLayout
    private lateinit var headerView: LinearLayout
    private lateinit var statsText: TextView
    private lateinit var nowPlayingText: TextView
    private lateinit var activeLyricText: TextView
    private lateinit var volumeLabel: TextView
    private lateinit var listContainer: LinearLayout

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicPlaybackService.LocalBinder
            musicService = binder.getService()
            serviceBound = true
            musicService?.setIndependentVolume(store.volumePercent)
            musicService?.setAntiDuckMode(store.antiDuckEnabled)
            musicService?.setBassStrength(store.bassBoostStrength)
            musicService?.onPlaylistTagAction = { tagKey ->
                currentTrack?.let { t ->
                    val tag = PlaylistTag.values().firstOrNull { it.key == tagKey } ?: return@let
                    val added = store.togglePlaylistTag(tag, t.id)
                    runOnUiThread {
                        val tagName = getString(tag.labelResId)
                        val msg = if (added) getString(R.string.added_to, tag.icon, tagName) else getString(R.string.removed_from, tag.icon, tagName)
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        if (currentFilter == tag.key) renderList()
                    }
                }
            }
            musicService?.player?.addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val idx = musicService?.player?.currentMediaItemIndex ?: return
                    if (idx in activeQueue.indices) {
                        onTrackChanged(activeQueue[idx])
                    }
                }
            })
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
                    renderList()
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
            if (player != null && player.isPlaying) {
                store.totalPlaySeconds += 1
                val line = LyricEngine.findActiveLine(currentLyrics, player.currentPosition)
                if (line.isNotEmpty()) {
                    activeLyricText.text = line
                    startService(Intent(this@MainActivity, LyricOverlayService::class.java).apply {
                        action = LyricOverlayService.ACTION_UPDATE_TEXT
                        putExtra(LyricOverlayService.EXTRA_TEXT, line)
                    })
                }
            }
            statsText.text = getString(R.string.stats_format, formatSeconds(store.totalPlaySeconds), formatSeconds(store.appOpenSeconds))
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LocalStore(this)
        buildUi()
        applyTheme()
        requestNeededPermissions()

        val svcIntent = Intent(this, MusicPlaybackService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svcIntent) else startService(svcIntent)
        bindService(svcIntent, serviceConnection, BIND_AUTO_CREATE)

        reloadLibrary()
        handler.post(tickRunnable)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            reloadLibrary()
        }
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 48)
        }

        headerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
        }
        val titleView = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(22f))
        }
        statsText = TextView(this).apply {
            setTextColor(0xDDFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
        }
        nowPlayingText = TextView(this).apply {
            text = getString(R.string.ready_to_play)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(15f))
            setPadding(0, 12, 0, 4)
        }
        activeLyricText = TextView(this).apply {
            text = "♪"
            setTextColor(0xEEFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
        }
        headerView.addView(titleView)
        headerView.addView(statsText)
        headerView.addView(nowPlayingText)
        headerView.addView(activeLyricText)
        rootContainer.addView(headerView)

        // 0% ~ 200% independent volume slider
        volumeLabel = TextView(this).apply {
            text = getString(R.string.volume_format, store.volumePercent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
            setPadding(0, 20, 0, 4)
        }
        val volumeBar = SeekBar(this).apply {
            max = 200
            progress = store.volumePercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    store.volumePercent = progress
                    volumeLabel.text = getString(R.string.volume_format, progress)
                    musicService?.setIndependentVolume(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        rootContainer.addView(volumeLabel)
        rootContainer.addView(volumeBar)

        // 6 quick icons: ♥️ ⭐ 🌙 🎹 ☀️ 🎵
        val iconRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 8)
        }
        PlaylistTag.values().forEach { tag ->
            iconRow.addView(weightBtn(tag.icon) {
                val track = currentTrack ?: return@weightBtn
                val added = store.togglePlaylistTag(tag, track.id)
                val tagName = getString(tag.labelResId)
                val msg = if (added) getString(R.string.added_to, tag.icon, tagName) else getString(R.string.removed_from, tag.icon, tagName)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                if (currentFilter == tag.key) renderList()
            })
        }
        iconRow.addView(weightBtn("🎵") { toggleDesktopLyric() })
        rootContainer.addView(iconRow)

        // Playback controls
        val playRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        playRow.addView(weightBtn("⏮") { musicService?.player?.seekToPreviousMediaItem() })
        playRow.addView(weightBtn("⏯") {
            musicService?.player?.let { if (it.isPlaying) it.pause() else it.play() }
        })
        playRow.addView(weightBtn("⏭") { musicService?.player?.seekToNextMediaItem() })
        playRow.addView(weightBtn("🔀") {
            musicService?.player?.let { p ->
                p.shuffleModeEnabled = !p.shuffleModeEnabled
                Toast.makeText(this, if (p.shuffleModeEnabled) "🔀 ON" else "🔁 SEQ", Toast.LENGTH_SHORT).show()
            }
        })
        playRow.addView(weightBtn(getString(R.string.btn_lyric)) { showLyricEditorDialog() })
        playRow.addView(weightBtn(getString(R.string.btn_eq)) { showEqualizerDialog() })
        rootContainer.addView(playRow)

        // Search input
        val searchBox = EditText(this).apply {
            hint = getString(R.string.search_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    renderList()
                }
            })
        }
        rootContainer.addView(searchBox)

        // Tools bar (scrollable horizontally for compact screens)
        val toolsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        toolsRow.addView(wrapBtn(getString(R.string.btn_import_folder)) { pickFolderLauncher.launch(null) })
        toolsRow.addView(wrapBtn(getString(R.string.btn_sort)) { showSortDialog() })
        toolsRow.addView(wrapBtn(getString(R.string.btn_timer)) { showSleepTimerDialog() })
        toolsRow.addView(wrapBtn(getString(R.string.btn_theme)) { showThemeDialog() })
        toolsRow.addView(wrapBtn(getString(R.string.btn_backup)) { showBackupDialog() })
        toolsRow.addView(wrapBtn(getString(R.string.btn_language)) { showLanguageDialog() })
        toolsScroll.addView(toolsRow)
        rootContainer.addView(toolsScroll)

        // Auto-scan & Anti-ducking switches
        val scanSwitch = Switch(this).apply {
            text = getString(R.string.auto_scan_label)
            isChecked = store.autoScanEnabled
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
            setOnCheckedChangeListener { _, checked ->
                store.autoScanEnabled = checked
                reloadLibrary()
            }
        }
        val duckSwitch = Switch(this).apply {
            text = getString(R.string.anti_duck_label)
            isChecked = store.antiDuckEnabled
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
            setOnCheckedChangeListener { _, checked ->
                store.antiDuckEnabled = checked
                musicService?.setAntiDuckMode(checked)
            }
        }
        rootContainer.addView(scanSwitch)
        rootContainer.addView(duckSwitch)

        // Filter bar (all folders + smart lists + all 5 emoji playlists)
        val filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 8, 0, 8)
        }
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val filters = listOf(
            "FOLDERS" to getString(R.string.tab_folders),
            "RECENT" to getString(R.string.tab_recent),
            "MOST" to getString(R.string.tab_most),
            "HAS_LYRIC" to getString(R.string.tab_has_lyric),
            "LIKE" to "♥️ " + getString(R.string.pl_like),
            "STAR" to "⭐ " + getString(R.string.pl_star),
            "NIGHT" to "🌙 " + getString(R.string.pl_night),
            "PIANO" to "🎹 " + getString(R.string.pl_piano),
            "JOY" to "☀️ " + getString(R.string.pl_joy)
        )
        filters.forEach { (key, label) ->
            filterRow.addView(wrapBtn(label) {
                currentFilter = key
                selectedFolder = null
                renderList()
            })
        }
        filterScroll.addView(filterRow)
        rootContainer.addView(filterScroll)

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rootContainer.addView(listContainer)

        scroll.addView(rootContainer)
        setContentView(scroll)
    }

    private fun weightBtn(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setPadding(8, 8, 8, 8)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { setMargins(4, 4, 4, 4) }
            setOnClickListener { onClick() }
        }
    }

    private fun wrapBtn(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setPadding(20, 8, 20, 8)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(12f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(4, 4, 4, 4) }
            setOnClickListener { onClick() }
        }
    }

    private fun scaledSp(base: Float): Float {
        return when (store.sizeScaleMode) {
            0 -> base * 0.88f
            2 -> base * 1.18f
            else -> base
        }
    }

    private fun applyTheme() {
        val preset = MusicThemes.PRESETS.getOrElse(store.themeIndex) { MusicThemes.PRESETS.first() }
        val bg = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(preset.startColor, preset.endColor)
        ).apply { cornerRadius = 32f }
        headerView.background = bg
        startService(Intent(this, LyricOverlayService::class.java).apply {
            action = LyricOverlayService.ACTION_UPDATE_STYLE
        })
    }

    private fun reloadLibrary() {
        allTracks.clear()
        val seenUris = mutableSetOf<String>()

        // 1. Imported folders (priority)
        store.getImportedFolders().forEach { folderUriStr ->
            val tree = DocumentFile.fromTreeUri(this, Uri.parse(folderUriStr)) ?: return@forEach
            val folderName = tree.name ?: getString(R.string.imported_folder_default)
            scanDocumentTree(tree, folderName, seenUris)
        }

        // 2. Auto-scan audio only (strictly excludes video files)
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
                        val trackId = "ms_$id"
                        allTracks.add(
                            Track(
                                id = trackId,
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
        renderList()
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
                    lrcMap[n.substringBeforeLast('.').lowercase()] = file.uri
                }
            }
        }
        for (file in children) {
            if (file.isDirectory) {
                scanDocumentTree(file, file.name ?: folderName, seenUris)
            } else if (file.isFile) {
                val name = file.name ?: continue
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext in blockedExt) continue
                val mime = file.type ?: ""
                if (!mime.startsWith("audio/") && ext !in audioExt) continue
                val uriStr = file.uri.toString()
                if (!seenUris.add(uriStr)) continue
                val baseName = name.substringBeforeLast('.')
                val trackId = "doc_${uriStr.hashCode()}"
                if (!store.hasLyric(trackId)) {
                    lrcMap[baseName.lowercase()]?.let { lrcUri ->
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

    private fun getDisplayedTracks(): List<Track> {
        var list = allTracks.toList()
        if (searchQuery.isNotEmpty()) {
            list = list.filter {
                it.title.contains(searchQuery, true) ||
                    it.artist.contains(searchQuery, true) ||
                    it.album.contains(searchQuery, true)
            }
        }
        list = when (currentFilter) {
            "RECENT" -> {
                val order = store.getRecentIds()
                list.filter { it.id in order }.sortedBy { order.indexOf(it.id) }
            }
            "MOST" -> list.sortedByDescending { store.getPlayCount(it.id) }
            "HAS_LYRIC" -> list.filter { store.hasLyric(it.id) }
            "LIKE" -> list.filter { it.id in store.getPlaylistIds(PlaylistTag.LIKE) }
            "STAR" -> list.filter { it.id in store.getPlaylistIds(PlaylistTag.STAR) }
            "NIGHT" -> list.filter { it.id in store.getPlaylistIds(PlaylistTag.NIGHT) }
            "PIANO" -> list.filter { it.id in store.getPlaylistIds(PlaylistTag.PIANO) }
            "JOY" -> list.filter { it.id in store.getPlaylistIds(PlaylistTag.JOY) }
            else -> if (selectedFolder != null) list.filter { it.folderName == selectedFolder } else list
        }
        return when (currentSort) {
            SortMode.AZ, SortMode.TITLE -> list.sortedBy { it.title.lowercase() }
            SortMode.PLAY_COUNT -> list.sortedByDescending { store.getPlayCount(it.id) }
            SortMode.DURATION -> list.sortedByDescending { it.durationMs }
            SortMode.ARTIST -> list.sortedBy { it.artist.lowercase() }
        }
    }

    private fun renderList() {
        listContainer.removeAllViews()
        if (currentFilter == "FOLDERS" && selectedFolder == null && searchQuery.isEmpty()) {
            val grouped = allTracks.groupBy { it.folderName }.toSortedMap()
            if (grouped.isEmpty()) {
                listContainer.addView(TextView(this).apply {
                    text = getString(R.string.empty_library)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                    setPadding(12, 24, 12, 24)
                })
                return
            }
            grouped.forEach { (folder, items) ->
                val row = Button(this).apply {
                    text = "📁 $folder (${items.size})"
                    isAllCaps = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                    setOnClickListener {
                        selectedFolder = folder
                        renderList()
                    }
                }
                listContainer.addView(row)
            }
            return
        }

        if (currentFilter == "FOLDERS" && selectedFolder != null) {
            listContainer.addView(Button(this).apply {
                text = "⬅ ${getString(R.string.back_to_folders)} ($selectedFolder)"
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
                setOnClickListener {
                    selectedFolder = null
                    renderList()
                }
            })
        }

        val tracks = getDisplayedTracks()
        if (tracks.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = getString(R.string.empty_list)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(14f))
                setPadding(12, 24, 12, 24)
            })
            return
        }

        tracks.forEachIndexed { index, track ->
            val btn = Button(this).apply {
                val pc = store.getPlayCount(track.id)
                val lrcMark = if (store.hasLyric(track.id)) " [LRC]" else ""
                text = "♪ ${track.title}  —  ${track.artist}  ($pc)$lrcMark"
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp(13f))
                setOnClickListener {
                    activeQueue = tracks
                    musicService?.playTracks(tracks.map { it.uri }, index)
                    onTrackChanged(track)
                }
            }
            listContainer.addView(btn)
        }
    }

    private fun onTrackChanged(track: Track) {
        currentTrack = track
        store.incrementPlayCount(track.id)
        nowPlayingText.text = "${track.title} - ${track.artist}"
        val lrcRaw = store.getLyric(track.id)
        currentLyrics = LyricEngine.parseLrc(lrcRaw)
        val firstLine = if (currentLyrics.isEmpty()) getString(R.string.no_lyric_hint) else currentLyrics.first().text
        activeLyricText.text = firstLine
        startService(Intent(this, LyricOverlayService::class.java).apply {
            action = LyricOverlayService.ACTION_UPDATE_TEXT
            putExtra(LyricOverlayService.EXTRA_TEXT, if (currentLyrics.isEmpty()) track.title else firstLine)
        })
        musicService?.updateNotification(track.title, track.artist)
    }

    private fun toggleDesktopLyric() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            Toast.makeText(this, getString(R.string.grant_overlay_permission), Toast.LENGTH_SHORT).show()
            return
        }
        startService(Intent(this, LyricOverlayService::class.java).apply {
            action = LyricOverlayService.ACTION_TOGGLE
        })
    }

    private fun showLyricEditorDialog() {
        val track = currentTrack ?: return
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
                currentLyrics = LyricEngine.parseLrc(raw)
                renderList()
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
            setPadding(32, 16, 32, 16)
        }

        // Bass boost slider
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
            val bar = SeekBar(this).apply {
                max = maxLv - minLv
                progress = eq.getBandLevel(band) - minLv
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        runCatching { eq.setBandLevel(band, (progress + minLv).toShort()) }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            box.addView(bar)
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
                renderList()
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
                if (which == 0) {
                    exportBackupLauncher.launch("musictime_backup.json")
                } else {
                    importBackupLauncher.launch(arrayOf("application/json", "text/plain"))
                }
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
