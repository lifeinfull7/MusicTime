package com.musictime.player

import android.icu.text.Transliterator
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

object PinyinIndexer {
    val LETTERS = listOf(
        "#", "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
        "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z"
    )

    private val charCache = ConcurrentHashMap<Char, String>()
    private val transliterator: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Han-Latin; Latin-ASCII") }.getOrNull()
        } else {
            null
        }
    }

    fun initialLetter(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "#"
        val cleaned = trimmed.trimStart('[', '【', '(', '（', '《', '「', '"', ' ')
        val first = cleaned.firstOrNull() ?: return "#"
        when (first) {
            '马', '麦' -> return "M"
            '重', '长' -> return "C"
            '乐' -> return "L"
            '曾' -> return "Z"
            '仇' -> return "Q"
            '单' -> return "S"
            '解' -> return "X"
            '查' -> return "Z"
        }
        if (first in 'A'..'Z') return first.toString()
        if (first in 'a'..'z') return first.uppercaseChar().toString()
        charCache[first]?.let { return it }

        val mapped = resolveChar(first)
        charCache[first] = mapped
        return mapped
    }

    private fun resolveChar(ch: Char): String {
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
