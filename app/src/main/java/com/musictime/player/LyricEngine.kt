package com.musictime.player

data class LyricLine(val timeMs: Long, val text: String)

object LyricEngine {
    private val TIME_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")

    fun parseLrc(raw: String): List<LyricLine> {
        val result = mutableListOf<LyricLine>()
        val lines = raw.split('\n', '\r')
        for (line in lines) {
            val matches = TIME_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = line.replace(TIME_REGEX, "").trim()
            if (text.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val msStr = m.groupValues[3]
                val ms = when (msStr.length) {
                    1 -> (msStr.toLongOrNull() ?: 0L) * 100L
                    2 -> (msStr.toLongOrNull() ?: 0L) * 10L
                    3 -> msStr.toLongOrNull() ?: 0L
                    else -> 0L
                }
                result.add(LyricLine(min * 60_000L + sec * 1_000L + ms, text))
            }
        }
        return result.sortedBy { it.timeMs }
    }

    fun findActiveLine(lyrics: List<LyricLine>, positionMs: Long): String {
        if (lyrics.isEmpty()) return ""
        var current = lyrics.first().text
        for (item in lyrics) {
            if (item.timeMs <= positionMs) current = item.text else break
        }
        return current
    }
}
