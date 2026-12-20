package com.musictime.player

import android.icu.text.Transliterator
import android.os.Build
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object PinyinIndexer {
    val LETTERS = listOf(
        "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
        "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z", "#"
    )

    private val COLLATOR_ANCHORS = arrayOf(
        "啊" to "A", "芭" to "B", "擦" to "C", "搭" to "D", "蛾" to "E",
        "发" to "F", "噶" to "G", "哈" to "H", "击" to "J", "喀" to "K",
        "垃" to "L", "妈" to "M", "拿" to "N", "哦" to "O", "啪" to "P",
        "期" to "Q", "然" to "R", "撒" to "S", "塌" to "T", "挖" to "W",
        "昔" to "X", "压" to "Y", "匝" to "Z"
    )

    fun letterOrder(letter: String): Int {
        val idx = LETTERS.indexOf(letter)
        return if (idx >= 0) idx else LETTERS.lastIndex
    }

    private val charCache = ConcurrentHashMap<Char, String>()
    private val sortKeyCache = ConcurrentHashMap<String, String>()
    private val chinaCollator: Collator by lazy {
        Collator.getInstance(Locale.CHINA)
    }
    private val transliterator: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Han-Latin; Latin-ASCII") }.getOrNull()
        } else {
            null
        }
    }

    private fun stripLeadingDecorators(raw: String): String {
        return raw.trim().trimStart { ch ->
            ch.isWhitespace() || ch in "[]【】()（）《》「」『』\"'“”‘’♪♫★☆-_.,·\u3000"
        }
    }

    private fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) || (code in 0x3400..0x4DBF) || (code in 0xF900..0xFAFF)
    }

    fun initialLetter(raw: String): String {
        val cleaned = stripLeadingDecorators(raw)
        val first = cleaned.firstOrNull() ?: return "#"
        if (first in 'A'..'Z') return first.toString()
        if (first in 'a'..'z') return first.uppercaseChar().toString()

        // Common Chinese polyphonic surnames / characters
        when (first) {
            '阿' -> return "A"
            '柏' -> return "B"
            '重', '长', '長' -> return "C"
            '盖', '蓋', '葛' -> return "G"
            '解' -> return "X"
            '乐', '樂' -> return "L"
            '马', '馬', '麦', '麥', '缪', '繆' -> return "M"
            '宁', '寧' -> return "N"
            '区', '區' -> return "O"
            '朴' -> return "P"
            '仇', '覃' -> return "Q"
            '任' -> return "R"
            '单', '單', '沈' -> return "S"
            '曾', '查', '翟' -> return "Z"
        }

        charCache[first]?.let { return it }

        val mapped = resolveChar(first)
        charCache[first] = mapped
        return mapped
    }

    private fun isAsciiOnly(s: String): Boolean {
        for (i in 0 until s.length) {
            if (s[i].code > 0x7F) return false
        }
        return true
    }

    fun sortKey(raw: String): String {
        sortKeyCache[raw]?.let { return it }
        val cleaned = stripLeadingDecorators(raw)
        if (cleaned.isEmpty()) return ""
        val prefix = if (cleaned.length > 12) cleaned.substring(0, 12) else cleaned
        val result = if (isAsciiOnly(prefix)) {
            val sb = StringBuilder(prefix.length)
            for (ch in prefix) {
                if (!ch.isWhitespace()) sb.append(ch.lowercaseChar())
            }
            if (sb.isNotEmpty()) sb.toString() else cleaned.lowercase(Locale.ROOT)
        } else {
            val t = transliterator
            val converted = if (t != null) {
                runCatching { t.transliterate(prefix) }.getOrDefault(prefix)
            } else {
                prefix
            }
            val normalized = runCatching {
                Normalizer.normalize(converted, Normalizer.Form.NFKD)
            }.getOrDefault(converted)
            val sb = StringBuilder(normalized.length)
            for (ch in normalized) {
                val type = Character.getType(ch)
                if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) {
                    continue
                }
                if (!ch.isWhitespace()) {
                    sb.append(ch.lowercaseChar())
                }
            }
            if (sb.isNotEmpty()) sb.toString() else cleaned.lowercase(Locale.ROOT)
        }
        if (sortKeyCache.size < 8192) {
            sortKeyCache[raw] = result
        }
        return result
    }

    fun warmUpTracks(tracks: List<Track>) {
        val seenArtists = HashSet<String>()
        val seenAlbums = HashSet<String>()
        val seenFolders = HashSet<String>()
        for (tr in tracks) {
            initialLetter(tr.title)
            sortKey(tr.title)
            if (seenArtists.add(tr.artist)) {
                initialLetter(tr.artist)
                sortKey(tr.artist)
            }
            if (seenAlbums.add(tr.album)) {
                initialLetter(tr.album)
                sortKey(tr.album)
            }
            val fp = tr.folderPath.ifBlank { tr.folderName }.trim('/')
            val leaf = fp.substringAfterLast('/')
            if (seenFolders.add(leaf)) {
                initialLetter(leaf)
                sortKey(leaf)
            }
            val rootSeg = fp.substringBefore('/')
            if (seenFolders.add(rootSeg)) {
                initialLetter(rootSeg)
                sortKey(rootSeg)
            }
        }
    }

    private fun resolveChar(ch: Char): String {
        // Normalize full-width & accented Latin characters (e.g. Vietnamese / European diacritics)
        val normalized = runCatching {
            Normalizer.normalize(ch.toString(), Normalizer.Form.NFKD)
        }.getOrDefault("")
        for (nc in normalized) {
            val up = nc.uppercaseChar()
            if (up in 'A'..'Z') return up.toString()
        }

        if (!isCjkIdeograph(ch)) return "#"

        val t = transliterator
        if (t != null) {
            val latin = runCatching { t.transliterate(ch.toString()) }.getOrDefault("")
            for (lc in latin) {
                val up = lc.uppercaseChar()
                if (up in 'A'..'Z') return up.toString()
            }
        }

        // Exact Mandarin pinyin fallback using China Collator (supports Simplified & Traditional Han)
        return runCatching {
            val s = ch.toString()
            synchronized(chinaCollator) {
                if (chinaCollator.compare(s, COLLATOR_ANCHORS[0].first) < 0) return@runCatching "#"
                var lo = 0
                var hi = COLLATOR_ANCHORS.lastIndex
                var ans = 0
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    if (chinaCollator.compare(s, COLLATOR_ANCHORS[mid].first) >= 0) {
                        ans = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                COLLATOR_ANCHORS[ans].second
            }
        }.getOrDefault("#")
    }
}
