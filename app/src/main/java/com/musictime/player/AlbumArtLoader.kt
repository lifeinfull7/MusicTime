package com.musictime.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

object AlbumArtLoader {
    private val cache = LruCache<String, Bitmap>(24)
    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCachedOrNull(uriString: String): Bitmap? = cache.get(uriString)

    fun loadAsync(context: Context, uriString: String, theme: ThemePreset, callback: (Bitmap) -> Unit) {
        val hit = cache.get(uriString)
        if (hit != null) {
            callback(hit)
            return
        }
        executor.execute {
            val bmp = extractEmbedded(context, uriString) ?: makePlaceholder(context, theme)
            cache.put(uriString, bmp)
            mainHandler.post { callback(bmp) }
        }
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

    private fun extractEmbedded(context: Context, uriString: String): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, Uri.parse(uriString))
            val bytes = mmr.embeddedPicture ?: return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 640 || opts.outHeight / sample > 640) {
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
        val size = 512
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
        canvas.drawCircle(size * 0.8f, size * 0.2f, 140f, circlePaint)
        canvas.drawCircle(size * 0.2f, size * 0.85f, 110f, circlePaint)
        val note = ContextCompat.getDrawable(context, R.drawable.ic_music_note)?.mutate()
        if (note != null) {
            val pad = 148
            note.setTint(0xFFFFFFFF.toInt())
            note.setBounds(pad, pad, size - pad, size - pad)
            note.draw(canvas)
        }
        return bmp
    }
}
