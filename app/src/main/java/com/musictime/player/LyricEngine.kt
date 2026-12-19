package com.musictime.player

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.abs

data class LyricLine(
    val timeMs: Long,
    val text: String,
    val subText: String = ""
)

object LyricEngine {
    private val TIME_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")
    private val META_TAG_REGEX = Regex("""^\[(?:ti|ar|al|by|offset|re|ve):.*]$""", RegexOption.IGNORE_CASE)

    fun parseLrc(raw: String): List<LyricLine> {
        val flat = mutableListOf<Pair<Long, String>>()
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
                flat.add((min * 60_000L + sec * 1_000L + ms) to text)
            }
        }
        val sorted = flat.sortedBy { it.first }
        // Merge bilingual lines sharing the same timestamp (within 40ms)
        val merged = mutableListOf<LyricLine>()
        for ((timeMs, txt) in sorted) {
            val last = merged.lastOrNull()
            if (last != null && abs(last.timeMs - timeMs) <= 40L && last.subText.isEmpty() && last.text != txt) {
                merged[merged.lastIndex] = last.copy(subText = txt)
            } else {
                val (p, s) = splitInlineBilingual(txt)
                merged.add(LyricLine(timeMs, p, s))
            }
        }
        return merged
    }

    private fun splitInlineBilingual(raw: String): Pair<String, String> {
        // Handle "原词 / 译文"
        val slashIdx = raw.indexOf(" / ")
        if (slashIdx > 2 && slashIdx + 3 < raw.length - 1) {
            return raw.substring(0, slashIdx).trim() to raw.substring(slashIdx + 3).trim()
        }
        // Handle "Original (翻译)" or "Original（翻译）" when both parts are substantial
        val openChars = listOf('(', '（')
        val closeChars = listOf(')', '）')
        for (k in openChars.indices) {
            val o = openChars[k]
            val c = closeChars[k]
            if (raw.endsWith(c)) {
                val idx = raw.lastIndexOf(o)
                if (idx >= 3 && idx < raw.length - 2) {
                    val left = raw.substring(0, idx).trim()
                    val right = raw.substring(idx + 1, raw.length - 1).trim()
                    if (left.length >= 3 && right.length >= 2) {
                        val leftHasLatinOrKana = left.any { it in 'a'..'z' || it in 'A'..'Z' || it in '\u3040'..'\u30FF' || it in '\uAC00'..'\uD7A3' }
                        val rightHasCjk = right.any { it in '\u4E00'..'\u9FFF' }
                        if (leftHasLatinOrKana && rightHasCjk) {
                            return left to right
                        }
                    }
                }
            }
        }
        return raw to ""
    }

    fun parseDisplayLines(raw: String): List<LyricLine> {
        if (raw.isBlank()) return emptyList()
        val timed = parseLrc(raw)
        if (timed.isNotEmpty()) return timed
        val plain = mutableListOf<LyricLine>()
        for (line in raw.split('\n', '\r')) {
            val t = line.trim()
            if (t.isEmpty() || META_TAG_REGEX.matches(t)) continue
            val (p, s) = splitInlineBilingual(t)
            plain.add(LyricLine(-1L, p, s))
        }
        return plain
    }

    fun findActiveIndex(lyrics: List<LyricLine>, positionMs: Long, offsetMs: Long = 0L): Int {
        if (lyrics.isEmpty()) return -1
        if (lyrics.first().timeMs < 0L) return 0
        val effectivePos = positionMs + offsetMs
        var active = 0
        for (i in lyrics.indices) {
            if (lyrics[i].timeMs <= effectivePos) active = i else break
        }
        return active
    }

    fun formatForExport(raw: String, offsetMs: Long): String {
        if (offsetMs == 0L) return raw
        val lines = raw.split('\n')
        val out = StringBuilder()
        for (line in lines) {
            val matches = TIME_REGEX.findAll(line).toList()
            if (matches.isEmpty()) {
                out.append(line).append('\n')
            } else {
                val text = line.replace(TIME_REGEX, "").trim()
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
                    val shifted = (min * 60_000L + sec * 1_000L + ms - offsetMs).coerceAtLeast(0L)
                    val nMin = shifted / 60_000L
                    val nSec = (shifted % 60_000L) / 1000L
                    val nCs = (shifted % 1000L) / 10L
                    out.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]", nMin, nSec, nCs))
                }
                out.append(text).append('\n')
            }
        }
        return out.toString()
    }

    fun readBytesSmartText(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        if (!utf8.contains('\uFFFD')) return utf8
        return runCatching { String(bytes, Charset.forName("GBK")) }.getOrDefault(utf8)
    }

    fun readUriText(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                readBytesSmartText(input.readBytes())
            } ?: ""
        }.getOrDefault("")
    }

    fun resolveLyrics(context: Context, track: Track, store: LocalStore): String {
        val saved = store.getLyric(track.id)
        if (saved.isNotBlank()) return saved

        val sibling = findSiblingLrcFast(track.filePath, track.title)
        if (sibling.isNotBlank()) {
            store.saveLyric(track.id, sibling)
            return sibling
        }

        val embedded = extractEmbeddedLyrics(context, track.uri)
        if (embedded.isNotBlank()) {
            store.saveLyric(track.id, embedded)
            return embedded
        }
        return ""
    }

    fun findSiblingLrcFast(filePath: String, title: String): String {
        if (filePath.isBlank()) return ""
        return runCatching {
            val audioFile = File(filePath)
            val parent = audioFile.parentFile ?: return ""
            val base = audioFile.nameWithoutExtension
            val candidates = listOf(
                File(parent, "$base.lrc"),
                File(parent, "$base.LRC"),
                File(parent, "$title.lrc")
            )
            for (f in candidates) {
                if (f.exists() && f.isFile && f.canRead() && f.length() in 1L..512_000L) {
                    val txt = readBytesSmartText(f.readBytes())
                    if (txt.isNotBlank()) return txt
                }
            }
            ""
        }.getOrDefault("")
    }

    private fun extractEmbeddedLyrics(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val head = readUpTo(stream, 512 * 1024)
                if (head.size < 16) return ""
                if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                    val id3 = parseId3v2Uslt(head)
                    if (id3.isNotBlank()) return id3
                }
                if (head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()) {
                    val flac = parseFlacVorbisLyrics(head)
                    if (flac.isNotBlank()) return flac
                }
                val mp4 = parseMp4Lyrics(head)
                if (mp4.isNotBlank()) return mp4
                ""
            } ?: ""
        }.getOrDefault("")
    }

    private fun readUpTo(input: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, total, maxBytes - total)
            if (n <= 0) break
            total += n
        }
        return if (total == maxBytes) buf else buf.copyOf(total)
    }

    private fun synchsafeToInt(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0x7F) shl 21) or
            ((b[off + 1].toInt() and 0x7F) shl 14) or
            ((b[off + 2].toInt() and 0x7F) shl 7) or
            (b[off + 3].toInt() and 0x7F)
    }

    private fun bigEndianInt(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }

    private fun littleEndianInt(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun parseId3v2Uslt(data: ByteArray): String {
        val major = data[3].toInt() and 0xFF
        val flags = data[5].toInt() and 0xFF
        val tagSize = synchsafeToInt(data, 6)
        val end = minOf(10 + tagSize, data.size)
        var pos = 10
        if ((flags and 0x40) != 0 && pos + 4 <= end) {
            val extSize = if (major >= 4) synchsafeToInt(data, pos) else bigEndianInt(data, pos)
            pos += if (major >= 4) extSize else extSize + 4
        }
        while (pos + 10 <= end) {
            if (data[pos] == 0.toByte()) break
            val frameId = String(data, pos, 4, Charsets.ISO_8859_1)
            val frameSize = if (major >= 4) synchsafeToInt(data, pos + 4) else bigEndianInt(data, pos + 4)
            if (frameSize <= 0) break
            val contentStart = pos + 10
            val contentEnd = minOf(contentStart + frameSize, end)
            if (frameId == "USLT" && contentStart + 4 < contentEnd) {
                val enc = data[contentStart].toInt() and 0xFF
                val textStart = skipId3Descriptor(data, contentStart + 4, contentEnd, enc)
                if (textStart < contentEnd) {
                    val decoded = decodeId3Text(data, textStart, contentEnd - textStart, enc).trim()
                    if (decoded.isNotBlank()) return decoded
                }
            }
            pos = contentStart + frameSize
        }
        return ""
    }

    private fun skipId3Descriptor(data: ByteArray, start: Int, end: Int, enc: Int): Int {
        var i = start
        if (enc == 1 || enc == 2) {
            while (i + 1 < end) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) return i + 2
                i += 2
            }
            return start
        } else {
            while (i < end) {
                if (data[i] == 0.toByte()) return i + 1
                i++
            }
            return start
        }
    }

    private fun decodeId3Text(data: ByteArray, off: Int, len: Int, enc: Int): String {
        if (len <= 0) return ""
        return when (enc) {
            0 -> readBytesSmartText(data.copyOfRange(off, off + len))
            1 -> String(data, off, len, Charsets.UTF_16)
            2 -> String(data, off, len, Charsets.UTF_16BE)
            3 -> String(data, off, len, Charsets.UTF_8)
            else -> readBytesSmartText(data.copyOfRange(off, off + len))
        }.trimEnd('\u0000')
    }

    private fun parseFlacVorbisLyrics(data: ByteArray): String {
        var pos = 4
        while (pos + 4 <= data.size) {
            val header = data[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val len = ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or
                (data[pos + 3].toInt() and 0xFF)
            val blockStart = pos + 4
            val blockEnd = minOf(blockStart + len, data.size)
            if (blockType == 4 && blockStart + 8 <= blockEnd) {
                var cPos = blockStart
                val vendorLen = littleEndianInt(data, cPos)
                cPos += 4 + vendorLen
                if (cPos + 4 <= blockEnd) {
                    val count = littleEndianInt(data, cPos)
                    cPos += 4
                    for (i in 0 until minOf(count, 256)) {
                        if (cPos + 4 > blockEnd) break
                        val itemLen = littleEndianInt(data, cPos)
                        cPos += 4
                        if (itemLen < 0 || cPos + itemLen > blockEnd) break
                        val entry = String(data, cPos, itemLen, Charsets.UTF_8)
                        cPos += itemLen
                        val eqIdx = entry.indexOf('=')
                        if (eqIdx > 0) {
                            val key = entry.substring(0, eqIdx).uppercase(Locale.ROOT)
                            if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "LYRIC") {
                                val v = entry.substring(eqIdx + 1).trim()
                                if (v.isNotBlank()) return v
                            }
                        }
                    }
                }
            }
            if (isLast) break
            pos = blockStart + len
        }
        return ""
    }

    private fun parseMp4Lyrics(data: ByteArray): String {
        val target = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        val maxSearch = data.size - 24
        for (i in 0..maxSearch) {
            if (data[i] == target[0] && data[i + 1] == target[1] && data[i + 2] == target[2] && data[i + 3] == target[3]) {
                val dataAtomPos = i + 4
                if (dataAtomPos + 16 <= data.size &&
                    data[dataAtomPos + 4] == 'd'.code.toByte() &&
                    data[dataAtomPos + 5] == 'a'.code.toByte() &&
                    data[dataAtomPos + 6] == 't'.code.toByte() &&
                    data[dataAtomPos + 7] == 'a'.code.toByte()
                ) {
                    val atomSize = bigEndianInt(data, dataAtomPos)
                    val textStart = dataAtomPos + 16
                    val textLen = atomSize - 16
                    if (textLen > 0 && textStart + textLen <= data.size) {
                        val txt = String(data, textStart, textLen, Charsets.UTF_8).trim()
                        if (txt.isNotBlank()) return txt
                    }
                }
            }
        }
        return ""
    }
}
