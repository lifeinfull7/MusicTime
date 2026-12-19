package com.musictime.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.core.content.ContextCompat
import java.util.Collections
import java.util.concurrent.Executors

data class DynamicPalette(
    val bgTop: Int,
    val bgBottom: Int,
    val miniBarBg: Int,
    val accent: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val isDark: Boolean
)

object AlbumArtLoader {
    private val cache = LruCache<String, Bitmap>(72)
    private val noArtUris: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCachedOrNull(uriString: String): Bitmap? = cache.get(uriString)

    fun loadAsync(context: Context, uriString: String, theme: ThemePreset, callback: (Bitmap) -> Unit) {
        val hit = cache.get(uriString)
        if (hit != null) {
            callback(hit)
            return
        }
        if (noArtUris.contains(uriString)) {
            callback(makePlaceholder(context, theme))
            return
        }
        executor.execute {
            val bmp = extractEmbedded(context, uriString, 512)
            if (bmp != null) {
                cache.put(uriString, bmp)
                mainHandler.post { callback(bmp) }
            } else {
                noArtUris.add(uriString)
                val ph = makePlaceholder(context, theme)
                mainHandler.post { callback(ph) }
            }
        }
    }

    fun loadFirstEmbeddedAsync(context: Context, uris: List<String>, callback: (Bitmap?) -> Unit) {
        if (uris.isEmpty()) {
            callback(null)
            return
        }
        for (u in uris) {
            val hit = cache.get(u)
            if (hit != null) {
                callback(hit)
                return
            }
        }
        executor.execute {
            var found: Bitmap? = null
            for (u in uris.take(4)) {
                if (noArtUris.contains(u)) continue
                val bmp = cache.get(u) ?: extractEmbedded(context, u, 360)
                if (bmp != null) {
                    cache.put(u, bmp)
                    found = bmp
                    break
                } else {
                    noArtUris.add(u)
                }
            }
            mainHandler.post { callback(found) }
        }
    }

    fun extractDynamicPalette(bmp: Bitmap, baseTheme: ThemePreset): DynamicPalette {
        val small = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        val hsv = FloatArray(3)
        val buckets = IntArray(36)
        val rSum = LongArray(36)
        val gSum = LongArray(36)
        val bSum = LongArray(36)

        var totalR = 0L
        var totalG = 0L
        var totalB = 0L
        var countAll = 0

        for (y in 0 until small.height) {
            for (x in 0 until small.width) {
                val px = small.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                totalR += r
                totalG += g
                totalB += b
                countAll++
                Color.RGBToHSV(r, g, b, hsv)
                if (hsv[1] > 0.16f && hsv[2] in 0.14f..0.95f) {
                    val idx = ((hsv[0] / 10f).toInt()).coerceIn(0, 35)
                    buckets[idx]++
                    rSum[idx] = rSum[idx] + r.toLong()
                    gSum[idx] = gSum[idx] + g.toLong()
                    bSum[idx] = bSum[idx] + b.toLong()
                }
            }
        }
        if (small !== bmp) small.recycle()

        var bestIdx = -1
        var bestScore = 0
        for (i in 0 until 36) {
            if (buckets[i] > bestScore) {
                bestScore = buckets[i]
                bestIdx = i
            }
        }

        val domColor = if (bestIdx >= 0 && bestScore > 0) {
            Color.rgb(
                (rSum[bestIdx] / bestScore).toInt(),
                (gSum[bestIdx] / bestScore).toInt(),
                (bSum[bestIdx] / bestScore).toInt()
            )
        } else if (countAll > 0) {
            Color.rgb(
                (totalR / countAll).toInt(),
                (totalG / countAll).toInt(),
                (totalB / countAll).toInt()
            )
        } else {
            baseTheme.accent
        }

        Color.colorToHSV(domColor, hsv)
        val hue = hsv[0]
        val sat = hsv[1].coerceIn(0.18f, 0.58f)

        return if (baseTheme.isDark) {
            val top = Color.HSVToColor(floatArrayOf(hue, (sat * 0.85f).coerceIn(0.18f, 0.55f), 0.24f))
            val bottom = Color.HSVToColor(floatArrayOf(hue, (sat * 0.90f).coerceIn(0.15f, 0.50f), 0.12f))
            val mini = Color.HSVToColor(floatArrayOf(hue, (sat * 0.75f).coerceIn(0.15f, 0.48f), 0.20f))
            val accent = Color.HSVToColor(floatArrayOf(hue, (sat * 1.25f).coerceIn(0.45f, 0.85f), 0.92f))
            DynamicPalette(top, bottom, mini, accent, 0xFFF5F7FA.toInt(), 0xFFB0BEC5.toInt(), true)
        } else {
            val top = Color.HSVToColor(floatArrayOf(hue, (sat * 0.42f).coerceIn(0.10f, 0.24f), 0.96f))
            val bottom = Color.HSVToColor(floatArrayOf(hue, (sat * 0.55f).coerceIn(0.14f, 0.30f), 0.90f))
            val mini = Color.HSVToColor(floatArrayOf(hue, (sat * 0.40f).coerceIn(0.10f, 0.22f), 0.95f))
            val accent = Color.HSVToColor(floatArrayOf(hue, (sat * 1.2f).coerceIn(0.42f, 0.82f), 0.55f))
            val textP = Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.18f))
            val textS = Color.HSVToColor(floatArrayOf(hue, 0.28f, 0.42f))
            DynamicPalette(top, bottom, mini, accent, textP, textS, false)
        }
    }

    fun scaleForWidget(bmp: Bitmap): Bitmap {
        return if (bmp.width <= 160 && bmp.height <= 160) bmp
        else Bitmap.createScaledBitmap(bmp, 160, 160, true)
    }

    fun getDurationMs(context: Context, uriString: String): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, Uri.parse(uriString))
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun extractMeta(context: Context, uriString: String): CachedTrackMeta? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, Uri.parse(uriString))
            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().orEmpty()
            val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim().orEmpty()
            val album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim().orEmpty()
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            CachedTrackMeta(title, artist, album, dur)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun extractEmbedded(context: Context, uriString: String, targetSize: Int): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, Uri.parse(uriString))
            val bytes = mmr.embeddedPicture ?: return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > targetSize || opts.outHeight / sample > targetSize) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun makePlaceholder(context: Context, theme: ThemePreset): Bitmap {
        val size = 360
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                theme.accent, theme.accentEnd, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x26FFFFFF
        }
        canvas.drawCircle(size * 0.8f, size * 0.2f, 96f, circlePaint)
        canvas.drawCircle(size * 0.2f, size * 0.85f, 76f, circlePaint)
        val note = ContextCompat.getDrawable(context, R.drawable.ic_music_note)?.mutate()
        if (note != null) {
            val pad = 104
            note.setTint(0xFFFFFFFF.toInt())
            note.setBounds(pad, pad, size - pad, size - pad)
            note.draw(canvas)
        }
        return bmp
    }
}
