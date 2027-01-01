package com.musictime.player

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val folderName: String,
    val uriString: String,
    val durationMs: Long,
    val filePath: String = "",
    val folderPath: String = folderName
) {
    val uri: Uri get() = Uri.parse(uriString)
}

data class CustomPlaylist(
    val id: String,
    val name: String,
    val icon: String
)

data class CachedTrackMeta(
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long
)

enum class PlaylistTag(val key: String, val icon: String, val labelResId: Int) {
    LIKE("LIKE", "♥️", R.string.pl_like),
    STAR("STAR", "⭐", R.string.pl_star),
    NIGHT("NIGHT", "🌙", R.string.pl_night),
    PIANO("PIANO", "🎹", R.string.pl_piano),
    JOY("JOY", "☀️", R.string.pl_joy)
}

enum class SortMode(val labelResId: Int) {
    AZ(R.string.sort_az),
    PLAY_COUNT(R.string.sort_play_count),
    TITLE(R.string.sort_title),
    DURATION(R.string.sort_duration),
    ARTIST(R.string.sort_artist)
}

data class ThemePreset(
    val id: Int,
    val nameResId: Int,
    val pageBg: Int,
    val playerBgTop: Int,
    val playerBgBottom: Int,
    val accent: Int,
    val accentEnd: Int,
    val miniBarBg: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val isDark: Boolean = false
)

object MusicThemes {
    val PRESETS = listOf(
        ThemePreset(
            0, R.string.theme_peach,
            0xFFFDF1E8.toInt(), 0xFFD9F7FA.toInt(), 0xFFC8EEFF.toInt(),
            0xFFFF7A45.toInt(), 0xFFFF9A62.toInt(), 0xFFE3F7FA.toInt(),
            0xFF1F2329.toInt(), 0xFF6B7280.toInt(), false
        ),
        ThemePreset(
            1, R.string.theme_sky,
            0xFFEAF7FA.toInt(), 0xFFD2F3F8.toInt(), 0xFFEAF8FD.toInt(),
            0xFF0A3264.toInt(), 0xFF1A73E8.toInt(), 0xFFD5F1F8.toInt(),
            0xFF0E2540.toInt(), 0xFF53708F.toInt(), false
        ),
        ThemePreset(
            2, R.string.theme_aurora,
            0xFFF4EFFC.toInt(), 0xFFEBE2FB.toInt(), 0xFFDFE8FF.toInt(),
            0xFF6A11CB.toInt(), 0xFF2575FC.toInt(), 0xFFE5DCFA.toInt(),
            0xFF1D1833.toInt(), 0xFF665D82.toInt(), false
        ),
        ThemePreset(
            3, R.string.theme_sakura,
            0xFFFFF0F4.toInt(), 0xFFFFE1EA.toInt(), 0xFFFFF3E8.toInt(),
            0xFFFF5E7E.toInt(), 0xFFFF92A5.toInt(), 0xFFFFE0EA.toInt(),
            0xFF331822.toInt(), 0xFF825A69.toInt(), false
        ),
        ThemePreset(
            4, R.string.theme_forest,
            0xFFEEFBF5.toInt(), 0xFFDCF6EB.toInt(), 0xFFEAFCEB.toInt(),
            0xFF11998E.toInt(), 0xFF38C97E.toInt(), 0xFFD8F3E8.toInt(),
            0xFF123026.toInt(), 0xFF4F7568.toInt(), false
        ),
        ThemePreset(
            5, R.string.theme_ocean,
            0xFF0F1B2D.toInt(), 0xFF0D213F.toInt(), 0xFF16325C.toInt(),
            0xFF4A90E2.toInt(), 0xFF6AC6FF.toInt(), 0xFF182B47.toInt(),
            0xFFF3F6FA.toInt(), 0xFFA2B3C8.toInt(), true
        ),
        ThemePreset(
            6, R.string.theme_gold,
            0xFF18181B.toInt(), 0xFF1F1F24.toInt(), 0xFF2B2820.toInt(),
            0xFFEAB308.toInt(), 0xFFFDE047.toInt(), 0xFF242429.toInt(),
            0xFFF9FAFB.toInt(), 0xFFA1A1AA.toInt(), true
        )
    )

    val ALBUM_PASTELS = intArrayOf(
        0xFFE3F2A8.toInt(),
        0xFFFFD5B5.toInt(),
        0xFFB5DCF2.toInt(),
        0xFFE5D4F7.toInt(),
        0xFFC8F0DF.toInt(),
        0xFFFFD4DF.toInt()
    )
}

class LocalStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("musictime_store", Context.MODE_PRIVATE)
    private val metaPrefs = appContext.getSharedPreferences("musictime_meta_cache", Context.MODE_PRIVATE)

    init {
        if (!prefs.getBoolean("v292_mix_defaults_migrated", false)) {
            prefs.edit()
                .putBoolean("allow_mix_playback", true)
                .putBoolean("anti_duck", true)
                .putBoolean("v292_mix_defaults_migrated", true)
                .apply()
        }
    }

    var autoScanEnabled: Boolean
        get() = prefs.getBoolean("auto_scan", true)
        set(v) = prefs.edit().putBoolean("auto_scan", v).apply()

    // 与其他应用同时播放（不抢焦点）开关
    var allowMixPlayback: Boolean
        get() = prefs.getBoolean("allow_mix_playback", true)
        set(v) = prefs.edit().putBoolean("allow_mix_playback", v).apply()

    // 跟随系统音量开关：true=跟随系统音量变化，false=不跟随（自动反向补偿保持恒定响度）
    var followSystemVolume: Boolean
        get() = prefs.getBoolean("follow_system_volume", true)
        set(v) = prefs.edit().putBoolean("follow_system_volume", v).apply()

    var antiDuckEnabled: Boolean
        get() = prefs.getBoolean("anti_duck", true)
        set(v) = prefs.edit().putBoolean("anti_duck", v).apply()

    // 打开软件自动播放
    var autoPlayOnLaunch: Boolean
        get() = prefs.getBoolean("auto_play_on_launch", true)
        set(v) = prefs.edit().putBoolean("auto_play_on_launch", v).apply()

    // 无缝播放 & 跳过静音（消除歌曲末尾空白等待）
    var gaplessSkipSilenceEnabled: Boolean
        get() = prefs.getBoolean("gapless_skip_silence", true)
        set(v) = prefs.edit().putBoolean("gapless_skip_silence", v).apply()

    // 切歌/暂停恢复平滑淡入淡出
    var fadeTransitionEnabled: Boolean
        get() = prefs.getBoolean("fade_transition", true)
        set(v) = prefs.edit().putBoolean("fade_transition", v).apply()

    // 动态封面主色调背景
    var dynamicColorEnabled: Boolean
        get() = prefs.getBoolean("dynamic_color", true)
        set(v) = prefs.edit().putBoolean("dynamic_color", v).apply()

    // 过滤短音频阈值（秒，0=不过滤）
    var minDurationSec: Int
        get() = prefs.getInt("min_duration_sec", 0)
        set(v) = prefs.edit().putInt("min_duration_sec", v).apply()

    // 倍速与变调
    var playbackSpeed: Float
        get() = prefs.getFloat("playback_speed", 1.0f)
        set(v) = prefs.edit().putFloat("playback_speed", v.coerceIn(0.5f, 2.0f)).apply()

    var playbackPitch: Float
        get() = prefs.getFloat("playback_pitch", 1.0f)
        set(v) = prefs.edit().putFloat("playback_pitch", v.coerceIn(0.5f, 2.0f)).apply()

    // 上次播放记忆（用于打开自动播放恢复）
    var lastTrackId: String
        get() = prefs.getString("last_track_id", "") ?: ""
        set(v) = prefs.edit().putString("last_track_id", v).apply()

    var lastTrackPosMs: Long
        get() = prefs.getLong("last_track_pos_ms", 0L)
        set(v) = prefs.edit().putLong("last_track_pos_ms", v.coerceAtLeast(0L)).apply()

    fun saveLastTrack(tr: Track) {
        runCatching {
            val o = JSONObject().apply {
                put("id", tr.id)
                put("t", tr.title)
                put("a", tr.artist)
                put("al", tr.album)
                put("fn", tr.folderName)
                put("u", tr.uriString)
                put("d", tr.durationMs)
                put("p", tr.filePath)
                put("fp", tr.folderPath)
            }
            prefs.edit().putString("last_track_json", o.toString()).apply()
        }
    }

    fun loadLastTrack(): Track? {
        val raw = prefs.getString("last_track_json", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val fn = o.optString("fn", "")
            Track(
                id = o.getString("id"),
                title = o.optString("t", "Unknown"),
                artist = o.optString("a", "Unknown"),
                album = o.optString("al", "Unknown"),
                folderName = fn,
                uriString = o.getString("u"),
                durationMs = o.optLong("d", 0L),
                filePath = o.optString("p", ""),
                folderPath = o.optString("fp", fn)
            )
        }.getOrNull()
    }

    // 0 = 仅显示总路径文件夹(层级浏览), 1 = 显示歌曲名所在路径文件夹(平铺叶目录)
    var folderViewMode: Int
        get() = prefs.getInt("folder_view_mode", 0)
        set(v) = prefs.edit().putInt("folder_view_mode", v).apply()

    var themeIndex: Int
        get() = prefs.getInt("theme_index", 0)
        set(v) = prefs.edit().putInt("theme_index", v).apply()

    var sizeScaleMode: Int
        get() = prefs.getInt("size_scale", 1)
        set(v) = prefs.edit().putInt("size_scale", v).apply()

    var volumePercent: Int
        get() = prefs.getInt("volume_percent", 100)
        set(v) = prefs.edit().putInt("volume_percent", v).apply()

    var bassBoostStrength: Int
        get() = prefs.getInt("bass_boost", 0)
        set(v) = prefs.edit().putInt("bass_boost", v).apply()

    var playMode: Int
        get() = prefs.getInt("play_mode", 0)
        set(v) = prefs.edit().putInt("play_mode", v).apply()

    companion object {
        private var statsLoaded = false
        private var memTotalPlaySec = 0L
        private var memAppOpenSec = 0L
        private val dailyPlayMap = LinkedHashMap<String, Long>()
        private var unsavedStatTicks = 0
    }

    private val statsFile: File get() = File(appContext.filesDir, "stats_history.json")

    private fun todayDateKey(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
    }

    private fun ensureStatsLoaded() = synchronized(LocalStore::class.java) {
        if (statsLoaded) return@synchronized
        statsLoaded = true
        val prefPlay = prefs.getLong("total_play_sec", 0L)
        val prefOpen = prefs.getLong("app_open_sec", 0L)
        var filePlay = 0L
        var fileOpen = 0L
        runCatching {
            if (statsFile.exists()) {
                val o = JSONObject(statsFile.readText(Charsets.UTF_8))
                filePlay = o.optLong("total_play_sec", 0L)
                fileOpen = o.optLong("app_open_sec", 0L)
                o.optJSONObject("daily")?.let { d ->
                    d.keys().forEach { k ->
                        val v = d.optLong(k, 0L)
                        if (v > 0L) dailyPlayMap[k] = v
                    }
                }
            }
        }
        memTotalPlaySec = maxOf(prefPlay, filePlay)
        memAppOpenSec = maxOf(prefOpen, fileOpen)
        val dailySum = dailyPlayMap.values.sum()
        if (dailySum > memTotalPlaySec) memTotalPlaySec = dailySum
    }

    fun addPlaySecond() = synchronized(LocalStore::class.java) {
        ensureStatsLoaded()
        memTotalPlaySec += 1L
        val today = todayDateKey()
        dailyPlayMap[today] = (dailyPlayMap[today] ?: 0L) + 1L
        unsavedStatTicks++
        if (unsavedStatTicks >= 10) flushStatsNow()
    }

    fun addAppOpenSecond() = synchronized(LocalStore::class.java) {
        ensureStatsLoaded()
        memAppOpenSec += 1L
        unsavedStatTicks++
        if (unsavedStatTicks >= 10) flushStatsNow()
    }

    fun flushStatsNow() = synchronized(LocalStore::class.java) {
        ensureStatsLoaded()
        unsavedStatTicks = 0
        runCatching {
            prefs.edit()
                .putLong("total_play_sec", memTotalPlaySec)
                .putLong("app_open_sec", memAppOpenSec)
                .commit()
        }
        runCatching {
            val root = JSONObject()
            root.put("total_play_sec", memTotalPlaySec)
            root.put("app_open_sec", memAppOpenSec)
            val d = JSONObject()
            dailyPlayMap.entries.sortedByDescending { it.key }.take(120).forEach { (k, v) ->
                d.put(k, v)
            }
            root.put("daily", d)
            statsFile.writeText(root.toString(), Charsets.UTF_8)
        }
    }

    fun getTodayPlaySeconds(): Long = synchronized(LocalStore::class.java) {
        ensureStatsLoaded()
        dailyPlayMap[todayDateKey()] ?: 0L
    }

    fun getDailyPlayHistory(): List<Pair<String, Long>> = synchronized(LocalStore::class.java) {
        ensureStatsLoaded()
        dailyPlayMap.entries
            .filter { it.value > 0L }
            .sortedByDescending { it.key }
            .map { it.key to it.value }
    }

    var totalPlaySeconds: Long
        get() {
            ensureStatsLoaded()
            return memTotalPlaySec
        }
        set(v) {
            ensureStatsLoaded()
            memTotalPlaySec = v.coerceAtLeast(0L)
            flushStatsNow()
        }

    var appOpenSeconds: Long
        get() {
            ensureStatsLoaded()
            return memAppOpenSec
        }
        set(v) {
            ensureStatsLoaded()
            memAppOpenSec = v.coerceAtLeast(0L)
            flushStatsNow()
        }

    var lastOverlayLyric: String
        get() = prefs.getString("last_overlay_lyric", "MusicTime") ?: "MusicTime"
        set(v) = prefs.edit().putString("last_overlay_lyric", v).apply()

    var overlayX: Int
        get() = prefs.getInt("overlay_x", 0)
        set(v) = prefs.edit().putInt("overlay_x", v).apply()

    var overlayY: Int
        get() = prefs.getInt("overlay_y", 140)
        set(v) = prefs.edit().putInt("overlay_y", v).apply()

    var overlayWidth: Int
        get() = prefs.getInt("overlay_w", 860)
        set(v) = prefs.edit().putInt("overlay_w", v).apply()

    var overlayHeight: Int
        get() = prefs.getInt("overlay_h", 0)
        set(v) = prefs.edit().putInt("overlay_h", v).apply()

    var overlayTextSize: Float
        get() = prefs.getFloat("overlay_sp", 16f)
        set(v) = prefs.edit().putFloat("overlay_sp", v).apply()

    fun getPlayCount(trackId: String): Int = prefs.getInt("pc_$trackId", 0)

    fun incrementPlayCount(trackId: String) {
        prefs.edit().putInt("pc_$trackId", getPlayCount(trackId) + 1).apply()
        val recent = getRecentIds().toMutableList()
        recent.remove(trackId)
        recent.add(0, trackId)
        saveStringList("recent_ids", recent.take(100))
    }

    fun getRecentIds(): List<String> = loadStringList("recent_ids")

    fun getPlaylistIds(tag: PlaylistTag): Set<String> = loadStringList("pl_${tag.key}").toSet()

    fun isInPlaylist(tag: PlaylistTag, trackId: String): Boolean {
        return getPlaylistIds(tag).contains(trackId)
    }

    fun togglePlaylistTag(tag: PlaylistTag, trackId: String): Boolean {
        val current = getPlaylistIds(tag).toMutableList()
        val added = if (current.contains(trackId)) {
            current.remove(trackId)
            false
        } else {
            current.add(trackId)
            true
        }
        saveStringList("pl_${tag.key}", current)
        return added
    }

    fun addTracksToPlaylistTag(tag: PlaylistTag, trackIds: Collection<String>) {
        val current = getPlaylistIds(tag).toMutableList()
        for (id in trackIds) {
            if (!current.contains(id)) current.add(id)
        }
        saveStringList("pl_${tag.key}", current)
    }

    fun removeTracksFromPlaylistTag(tag: PlaylistTag, trackIds: Collection<String>) {
        val removeSet = trackIds.toSet()
        val current = getPlaylistIds(tag).filterNot { it in removeSet }
        saveStringList("pl_${tag.key}", current)
    }

    // --- Custom Playlists ---
    fun getCustomPlaylists(): List<CustomPlaylist> {
        val raw = prefs.getString("custom_playlists", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                CustomPlaylist(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    icon = o.optString("icon", "🎵")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveCustomPlaylists(list: List<CustomPlaylist>) {
        val arr = JSONArray()
        list.forEach { cp ->
            arr.put(JSONObject().apply {
                put("id", cp.id)
                put("name", cp.name)
                put("icon", cp.icon)
            })
        }
        prefs.edit().putString("custom_playlists", arr.toString()).apply()
    }

    fun createCustomPlaylist(name: String, icon: String): CustomPlaylist {
        val cp = CustomPlaylist("cpl_${UUID.randomUUID().toString().take(8)}", name.trim(), icon)
        val list = getCustomPlaylists().toMutableList()
        list.add(cp)
        saveCustomPlaylists(list)
        return cp
    }

    fun renameCustomPlaylist(playlistId: String, newName: String, newIcon: String) {
        val list = getCustomPlaylists().map {
            if (it.id == playlistId) it.copy(name = newName.trim(), icon = newIcon) else it
        }
        saveCustomPlaylists(list)
    }

    fun deleteCustomPlaylist(playlistId: String) {
        val list = getCustomPlaylists().filterNot { it.id == playlistId }
        saveCustomPlaylists(list)
        prefs.edit().remove("cpl_tracks_$playlistId").apply()
    }

    fun getCustomPlaylistTrackIds(playlistId: String): Set<String> {
        return loadStringList("cpl_tracks_$playlistId").toSet()
    }

    fun isInCustomPlaylist(playlistId: String, trackId: String): Boolean {
        return getCustomPlaylistTrackIds(playlistId).contains(trackId)
    }

    fun toggleCustomPlaylistTrack(playlistId: String, trackId: String): Boolean {
        val current = getCustomPlaylistTrackIds(playlistId).toMutableList()
        val added = if (current.contains(trackId)) {
            current.remove(trackId)
            false
        } else {
            current.add(trackId)
            true
        }
        saveStringList("cpl_tracks_$playlistId", current)
        return added
    }

    fun addTracksToCustomPlaylist(playlistId: String, trackIds: Collection<String>) {
        val current = getCustomPlaylistTrackIds(playlistId).toMutableList()
        for (id in trackIds) {
            if (!current.contains(id)) current.add(id)
        }
        saveStringList("cpl_tracks_$playlistId", current)
    }

    fun removeTracksFromCustomPlaylist(playlistId: String, trackIds: Collection<String>) {
        val removeSet = trackIds.toSet()
        val current = getCustomPlaylistTrackIds(playlistId).filterNot { it in removeSet }
        saveStringList("cpl_tracks_$playlistId", current)
    }

    // --- Imported Folders ---
    fun addFolderUri(uri: String) {
        val list = getImportedFolders().toMutableSet()
        list.add(uri)
        saveStringList("imported_folders", list.toList())
    }

    fun removeFolderUri(uri: String) {
        val list = getImportedFolders().filterNot { it == uri }
        saveStringList("imported_folders", list)
    }

    fun getImportedFolders(): List<String> = loadStringList("imported_folders")

    // --- Hidden Blacklist Folders (in-memory cached to avoid per-track JSON parsing) ---
    @Volatile
    private var hiddenFoldersCache: Set<String>? = null

    fun getHiddenFolders(): Set<String> {
        hiddenFoldersCache?.let { return it }
        val loaded = loadStringList("hidden_folders").toSet()
        hiddenFoldersCache = loaded
        return loaded
    }

    fun hideFolder(folderPath: String) {
        val clean = folderPath.trim('/')
        if (clean.isEmpty()) return
        val list = getHiddenFolders().toMutableSet()
        list.add(clean)
        hiddenFoldersCache = list.toSet()
        saveStringList("hidden_folders", list.toList())
    }

    fun unhideFolder(folderPath: String) {
        val clean = folderPath.trim('/')
        val list = getHiddenFolders().filterNot { it == clean }
        hiddenFoldersCache = list.toSet()
        saveStringList("hidden_folders", list)
    }

    fun isFolderHidden(folderPath: String): Boolean {
        val fp = folderPath.trim('/')
        if (fp.isEmpty()) return false
        val hidden = getHiddenFolders()
        if (hidden.isEmpty()) return false
        for (h in hidden) {
            if (fp.equals(h, true) || fp.startsWith("$h/", true)) return true
        }
        return false
    }

    // --- Persistent Track Library Cache (prevents empty library on restart / language change!) ---
    private val cacheFile: File get() = File(appContext.filesDir, "library_cache_v24.json")

    fun saveCachedTracks(tracks: List<Track>) {
        runCatching {
            val arr = JSONArray()
            for (tr in tracks) {
                arr.put(JSONObject().apply {
                    put("id", tr.id)
                    put("t", tr.title)
                    put("a", tr.artist)
                    put("al", tr.album)
                    put("fn", tr.folderName)
                    put("u", tr.uriString)
                    put("d", tr.durationMs)
                    put("p", tr.filePath)
                    put("fp", tr.folderPath)
                })
            }
            cacheFile.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    fun loadCachedTracks(): List<Track> {
        return runCatching {
            if (!cacheFile.exists()) return emptyList()
            val arr = JSONArray(cacheFile.readText(Charsets.UTF_8))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val fn = o.optString("fn", "")
                Track(
                    id = o.getString("id"),
                    title = o.optString("t", "Unknown"),
                    artist = o.optString("a", "Unknown"),
                    album = o.optString("al", "Unknown"),
                    folderName = fn,
                    uriString = o.getString("u"),
                    durationMs = o.optLong("d", 0L),
                    filePath = o.optString("p", ""),
                    folderPath = o.optString("fp", fn)
                )
            }
        }.getOrDefault(emptyList())
    }

    fun getCachedMeta(cacheKey: String): CachedTrackMeta? {
        val raw = metaPrefs.getString(cacheKey, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            CachedTrackMeta(
                title = o.optString("t", ""),
                artist = o.optString("a", ""),
                album = o.optString("al", ""),
                durationMs = o.optLong("d", 0L)
            )
        }.getOrNull()
    }

    fun saveCachedMeta(cacheKey: String, meta: CachedTrackMeta) {
        val o = JSONObject().apply {
            put("t", meta.title)
            put("a", meta.artist)
            put("al", meta.album)
            put("d", meta.durationMs)
        }
        metaPrefs.edit().putString(cacheKey, o.toString()).apply()
    }

    // --- Lyrics & Per-Track Time Offset ---
    fun saveLyric(trackId: String, lrcText: String) {
        prefs.edit().putString("lrc_$trackId", lrcText).apply()
    }

    fun getLyric(trackId: String): String = prefs.getString("lrc_$trackId", "") ?: ""

    fun hasLyric(trackId: String): Boolean = getLyric(trackId).isNotBlank()

    fun getLyricOffsetMs(trackId: String): Long = prefs.getLong("lrc_off_$trackId", 0L)

    fun setLyricOffsetMs(trackId: String, offsetMs: Long) {
        prefs.edit().putLong("lrc_off_$trackId", offsetMs.coerceIn(-30_000L, 30_000L)).apply()
    }

    fun exportAllToJson(): String {
        val root = JSONObject()
        root.put("auto_scan", autoScanEnabled)
        root.put("allow_mix_playback", allowMixPlayback)
        root.put("follow_system_volume", followSystemVolume)
        root.put("anti_duck", antiDuckEnabled)
        root.put("auto_play_on_launch", autoPlayOnLaunch)
        root.put("gapless_skip_silence", gaplessSkipSilenceEnabled)
        root.put("fade_transition", fadeTransitionEnabled)
        root.put("dynamic_color", dynamicColorEnabled)
        root.put("min_duration_sec", minDurationSec)
        root.put("playback_speed", playbackSpeed.toDouble())
        root.put("playback_pitch", playbackPitch.toDouble())
        root.put("folder_view_mode", folderViewMode)
        root.put("theme_index", themeIndex)
        root.put("size_scale", sizeScaleMode)
        root.put("volume_percent", volumePercent)
        root.put("bass_boost", bassBoostStrength)
        root.put("play_mode", playMode)
        root.put("total_play_sec", totalPlaySeconds)
        root.put("app_open_sec", appOpenSeconds)

        val playlistsObj = JSONObject()
        PlaylistTag.values().forEach { tag ->
            playlistsObj.put(tag.key, JSONArray(getPlaylistIds(tag).toList()))
        }
        root.put("playlists", playlistsObj)

        val customArr = JSONArray()
        val customTracksObj = JSONObject()
        getCustomPlaylists().forEach { cp ->
            customArr.put(JSONObject().apply {
                put("id", cp.id)
                put("name", cp.name)
                put("icon", cp.icon)
            })
            customTracksObj.put(cp.id, JSONArray(getCustomPlaylistTrackIds(cp.id).toList()))
        }
        root.put("custom_playlists", customArr)
        root.put("custom_playlist_tracks", customTracksObj)
        root.put("hidden_folders", JSONArray(getHiddenFolders().toList()))

        val countsObj = JSONObject()
        val lyricsObj = JSONObject()
        val offsetsObj = JSONObject()
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("pc_") && v is Int) countsObj.put(k, v)
            if (k.startsWith("lrc_") && !k.startsWith("lrc_off_") && v is String) lyricsObj.put(k, v)
            if (k.startsWith("lrc_off_") && v is Long) offsetsObj.put(k, v)
        }
        root.put("play_counts", countsObj)
        root.put("lyrics", lyricsObj)
        root.put("lyric_offsets", offsetsObj)
        root.put("recent_ids", JSONArray(getRecentIds()))
        return root.toString(2)
    }

    fun importAllFromJson(jsonStr: String) {
        val root = JSONObject(jsonStr)
        val ed = prefs.edit()
        if (root.has("auto_scan")) ed.putBoolean("auto_scan", root.getBoolean("auto_scan"))
        if (root.has("allow_mix_playback")) ed.putBoolean("allow_mix_playback", root.getBoolean("allow_mix_playback"))
        if (root.has("follow_system_volume")) ed.putBoolean("follow_system_volume", root.getBoolean("follow_system_volume"))
        if (root.has("anti_duck")) ed.putBoolean("anti_duck", root.getBoolean("anti_duck"))
        if (root.has("auto_play_on_launch")) ed.putBoolean("auto_play_on_launch", root.getBoolean("auto_play_on_launch"))
        if (root.has("gapless_skip_silence")) ed.putBoolean("gapless_skip_silence", root.getBoolean("gapless_skip_silence"))
        if (root.has("fade_transition")) ed.putBoolean("fade_transition", root.getBoolean("fade_transition"))
        if (root.has("dynamic_color")) ed.putBoolean("dynamic_color", root.getBoolean("dynamic_color"))
        if (root.has("min_duration_sec")) ed.putInt("min_duration_sec", root.getInt("min_duration_sec"))
        if (root.has("playback_speed")) ed.putFloat("playback_speed", root.getDouble("playback_speed").toFloat())
        if (root.has("playback_pitch")) ed.putFloat("playback_pitch", root.getDouble("playback_pitch").toFloat())
        if (root.has("folder_view_mode")) ed.putInt("folder_view_mode", root.getInt("folder_view_mode"))
        if (root.has("theme_index")) ed.putInt("theme_index", root.getInt("theme_index"))
        if (root.has("size_scale")) ed.putInt("size_scale", root.getInt("size_scale"))
        if (root.has("volume_percent")) ed.putInt("volume_percent", root.getInt("volume_percent"))
        if (root.has("bass_boost")) ed.putInt("bass_boost", root.getInt("bass_boost"))
        if (root.has("play_mode")) ed.putInt("play_mode", root.getInt("play_mode"))
        if (root.has("total_play_sec")) ed.putLong("total_play_sec", root.getLong("total_play_sec"))
        if (root.has("app_open_sec")) ed.putLong("app_open_sec", root.getLong("app_open_sec"))
        if (root.has("total_play_sec")) memTotalPlaySec = maxOf(memTotalPlaySec, root.getLong("total_play_sec"))
        if (root.has("app_open_sec")) memAppOpenSec = maxOf(memAppOpenSec, root.getLong("app_open_sec"))

        root.optJSONObject("playlists")?.let { plObj ->
            PlaylistTag.values().forEach { tag ->
                plObj.optJSONArray(tag.key)?.let { arr ->
                    val list = MutableList(arr.length()) { i -> arr.getString(i) }
                    ed.putString("pl_${tag.key}", JSONArray(list).toString())
                }
            }
        }
        root.optJSONArray("custom_playlists")?.let { arr ->
            ed.putString("custom_playlists", arr.toString())
        }
        root.optJSONObject("custom_playlist_tracks")?.let { obj ->
            obj.keys().forEach { id ->
                obj.optJSONArray(id)?.let { arr ->
                    ed.putString("cpl_tracks_$id", arr.toString())
                }
            }
        }
        root.optJSONArray("hidden_folders")?.let { arr ->
            ed.putString("hidden_folders", arr.toString())
        }
        root.optJSONObject("play_counts")?.let { cObj ->
            cObj.keys().forEach { k -> ed.putInt(k, cObj.getInt(k)) }
        }
        root.optJSONObject("lyrics")?.let { lObj ->
            lObj.keys().forEach { k -> ed.putString(k, lObj.getString(k)) }
        }
        root.optJSONObject("lyric_offsets")?.let { oObj ->
            oObj.keys().forEach { k -> ed.putLong(k, oObj.getLong(k)) }
        }
        root.optJSONArray("recent_ids")?.let { arr ->
            ed.putString("recent_ids", arr.toString())
        }
        ed.commit()
        hiddenFoldersCache = null
        flushStatsNow()
    }

    private fun saveStringList(key: String, list: List<String>) {
        prefs.edit().putString(key, JSONArray(list).toString()).apply()
    }

    private fun loadStringList(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> arr.getString(i) }
        }.getOrDefault(emptyList())
    }
}
