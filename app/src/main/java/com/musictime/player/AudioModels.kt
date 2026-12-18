package com.musictime.player

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val folderName: String,
    val uriString: String,
    val durationMs: Long
) {
    val uri: Uri get() = Uri.parse(uriString)
}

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
    val startColor: Int,
    val endColor: Int,
    val accentColor: Int
)

object MusicThemes {
    val PRESETS = listOf(
        ThemePreset(0, R.string.theme_aurora, 0xFF6A11CB.toInt(), 0xFF2575FC.toInt(), 0xFF8E54E9.toInt()),
        ThemePreset(1, R.string.theme_sakura, 0xFFFF758C.toInt(), 0xFFFF7EB3.toInt(), 0xFFFF5E7E.toInt()),
        ThemePreset(2, R.string.theme_sky, 0xFF00C6FB.toInt(), 0xFF005BEA.toInt(), 0xFF1CB5E0.toInt()),
        ThemePreset(3, R.string.theme_forest, 0xFF11998E.toInt(), 0xFF38EF7D.toInt(), 0xFF28C76F.toInt()),
        ThemePreset(4, R.string.theme_sunset, 0xFFFF512F.toInt(), 0xFFF09819.toInt(), 0xFFFF7B00.toInt()),
        ThemePreset(5, R.string.theme_ocean, 0xFF141E30.toInt(), 0xFF243B55.toInt(), 0xFF4A90E2.toInt()),
        ThemePreset(6, R.string.theme_gold, 0xFF232526.toInt(), 0xFF414345.toInt(), 0xFFFFD700.toInt())
    )
}

class LocalStore(context: Context) {
    private val prefs = context.getSharedPreferences("musictime_store", Context.MODE_PRIVATE)

    var autoScanEnabled: Boolean
        get() = prefs.getBoolean("auto_scan", true)
        set(v) = prefs.edit().putBoolean("auto_scan", v).apply()

    var antiDuckEnabled: Boolean
        get() = prefs.getBoolean("anti_duck", false)
        set(v) = prefs.edit().putBoolean("anti_duck", v).apply()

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

    var totalPlaySeconds: Long
        get() = prefs.getLong("total_play_sec", 0L)
        set(v) = prefs.edit().putLong("total_play_sec", v).apply()

    var appOpenSeconds: Long
        get() = prefs.getLong("app_open_sec", 0L)
        set(v) = prefs.edit().putLong("app_open_sec", v).apply()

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
        get() = prefs.getInt("overlay_w", 820)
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

    fun addFolderUri(uri: String) {
        val list = getImportedFolders().toMutableSet()
        list.add(uri)
        saveStringList("imported_folders", list.toList())
    }

    fun getImportedFolders(): List<String> = loadStringList("imported_folders")

    fun saveLyric(trackId: String, lrcText: String) {
        prefs.edit().putString("lrc_$trackId", lrcText).apply()
    }

    fun getLyric(trackId: String): String = prefs.getString("lrc_$trackId", "") ?: ""

    fun hasLyric(trackId: String): Boolean = getLyric(trackId).isNotBlank()

    fun exportAllToJson(): String {
        val root = JSONObject()
        root.put("auto_scan", autoScanEnabled)
        root.put("anti_duck", antiDuckEnabled)
        root.put("theme_index", themeIndex)
        root.put("size_scale", sizeScaleMode)
        root.put("volume_percent", volumePercent)
        root.put("bass_boost", bassBoostStrength)
        root.put("total_play_sec", totalPlaySeconds)
        root.put("app_open_sec", appOpenSeconds)

        val playlistsObj = JSONObject()
        PlaylistTag.values().forEach { tag ->
            playlistsObj.put(tag.key, JSONArray(getPlaylistIds(tag).toList()))
        }
        root.put("playlists", playlistsObj)

        val countsObj = JSONObject()
        val lyricsObj = JSONObject()
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("pc_") && v is Int) countsObj.put(k, v)
            if (k.startsWith("lrc_") && v is String) lyricsObj.put(k, v)
        }
        root.put("play_counts", countsObj)
        root.put("lyrics", lyricsObj)
        root.put("recent_ids", JSONArray(getRecentIds()))
        return root.toString(2)
    }

    fun importAllFromJson(jsonStr: String) {
        val root = JSONObject(jsonStr)
        val ed = prefs.edit()
        if (root.has("auto_scan")) ed.putBoolean("auto_scan", root.getBoolean("auto_scan"))
        if (root.has("anti_duck")) ed.putBoolean("anti_duck", root.getBoolean("anti_duck"))
        if (root.has("theme_index")) ed.putInt("theme_index", root.getInt("theme_index"))
        if (root.has("size_scale")) ed.putInt("size_scale", root.getInt("size_scale"))
        if (root.has("volume_percent")) ed.putInt("volume_percent", root.getInt("volume_percent"))
        if (root.has("bass_boost")) ed.putInt("bass_boost", root.getInt("bass_boost"))
        if (root.has("total_play_sec")) ed.putLong("total_play_sec", root.getLong("total_play_sec"))
        if (root.has("app_open_sec")) ed.putLong("app_open_sec", root.getLong("app_open_sec"))

        root.optJSONObject("playlists")?.let { plObj ->
            PlaylistTag.values().forEach { tag ->
                plObj.optJSONArray(tag.key)?.let { arr ->
                    val list = MutableList(arr.length()) { i -> arr.getString(i) }
                    ed.putString("pl_${tag.key}", JSONArray(list).toString())
                }
            }
        }
        root.optJSONObject("play_counts")?.let { cObj ->
            cObj.keys().forEach { k -> ed.putInt(k, cObj.getInt(k)) }
        }
        root.optJSONObject("lyrics")?.let { lObj ->
            lObj.keys().forEach { k -> ed.putString(k, lObj.getString(k)) }
        }
        root.optJSONArray("recent_ids")?.let { arr ->
            ed.putString("recent_ids", arr.toString())
        }
        ed.apply()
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
