package com.musictime.player

import android.icu.text.Transliterator
import android.os.Build
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

object PinyinIndexer {
    val LETTERS = listOf(
        "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
        "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z", "#"
    )

    fun letterOrder(letter: String): Int {
        val idx = LETTERS.indexOf(letter)
        return if (idx >= 0) idx else LETTERS.lastIndex
    }

    private val charCache = ConcurrentHashMap<Char, String>()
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

    fun initialLetter(raw: String): String {
        val cleaned = stripLeadingDecorators(raw)
        val first = cleaned.firstOrNull() ?: return "#"
        if (first in 'A'..'Z') return first.toString()
        if (first in 'a'..'z') return first.uppercaseChar().toString()

        // Common Chinese polyphonic surnames / characters
        when (first) {
            '马', '馬', '麦', '麥', '缪', '繆' -> return "M"
            '重', '长', '長' -> return "C"
            '乐', '樂' -> return "L"
            '曾', '查', '翟' -> return "Z"
            '仇', '覃' -> return "Q"
            '单', '單', '沈' -> return "S"
            '解' -> return "X"
            '区', '區' -> return "O"
            '任' -> return "R"
            '朴' -> return "P"
            '宁', '寧' -> return "N"
        }

        charCache[first]?.let { return it }

        val mapped = resolveChar(first)
        charCache[first] = mapped
        return mapped
    }

    private fun resolveChar(ch: Char): String {
        // Normalize accented Latin characters (e.g. Vietnamese / European diacritics)
        val normalized = runCatching {
            Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
        }.getOrDefault("")
        val normFirst = normalized.firstOrNull()?.uppercaseChar()
        if (normFirst != null && normFirst in 'A'..'Z') return normFirst.toString()

        val t = transliterator
        if (t != null) {
            val latin = runCatching { t.transliterate(ch.toString()) }.getOrDefault("")
            val c = latin.firstOrNull()?.uppercaseChar()
            if (c != null && c in 'A'..'Z') return c.toString()
        }
        // Fallback GBK boundary lookup for API 26-28
        return runCatching {
            val bytes = ch.toString().toByteArray(charset("GB2312"))
            if (bytes.size == 2) {
                val code = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
                when {
                    code < 0xB0A1 -> "#"
                    code < 0xB0C5 -> "A"
                    code < 0xB2C1 -> "B"
                    code < 0xB4EE -> "C"
                    code < 0xB6EA -> "D"
                    code < 0xB7A2 -> "E"
                    code < 0xB8C1 -> "F"
                    code < 0xB9FE -> "G"
                    code < 0xBBF7 -> "H"
                    code < 0xBFA6 -> "J"
                    code < 0xC0AC -> "K"
                    code < 0xC2E8 -> "L"
                    code < 0xC4C3 -> "M"
                    code < 0xC5B6 -> "N"
                    code < 0xC5BE -> "O"
                    code < 0xC6DA -> "P"
                    code < 0xC8BB -> "Q"
                    code < 0xC8F6 -> "R"
                    code < 0xCBFA -> "S"
                    code < 0xCDDA -> "T"
                    code < 0xCEF4 -> "W"
                    code < 0xD1B9 -> "X"
                    code < 0xD4D1 -> "Y"
                    code <= 0xD7F9 -> "Z"
                    else -> "#"
                }
            } else {
                "#"
            }
        }.getOrDefault("#")
    }
}
