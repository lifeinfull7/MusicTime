package com.musictime.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews

class MusicWidgetProvider : AppWidgetProvider() {

    companion object {
        fun updateAllWidgets(
            context: Context,
            title: String,
            artist: String,
            isPlaying: Boolean,
            cover: Bitmap?
        ) {
            runCatching {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, MusicWidgetProvider::class.java))
            if (ids.isEmpty()) return@runCatching

            val openIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val openPi = PendingIntent.getActivity(
                context, 100, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            fun svcPi(action: String, code: Int): PendingIntent {
                val i = Intent(context, MusicPlaybackService::class.java).setAction(action)
                return PendingIntent.getForegroundService(
                    context, code, i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            val views = RemoteViews(context.packageName, R.layout.widget_music_player).apply {
                setTextViewText(R.id.widget_title, title)
                setTextViewText(R.id.widget_artist, artist)
                setImageViewResource(R.id.widget_play, if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow)
                if (cover != null) {
                    setImageViewBitmap(R.id.widget_cover, AlbumArtLoader.scaleForWidget(cover))
                } else {
                    setImageViewResource(R.id.widget_cover, R.drawable.ic_music_note)
                }
                setOnClickPendingIntent(R.id.widget_cover, openPi)
                setOnClickPendingIntent(R.id.widget_info_box, openPi)
                setOnClickPendingIntent(R.id.widget_prev, svcPi(MusicPlaybackService.ACTION_PREV, 101))
                setOnClickPendingIntent(R.id.widget_play, svcPi(MusicPlaybackService.ACTION_TOGGLE, 102))
                setOnClickPendingIntent(R.id.widget_next, svcPi(MusicPlaybackService.ACTION_NEXT, 103))
            }

            for (id in ids) {
                mgr.updateAppWidget(id, views)
            }
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAllWidgets(
            context = context,
            title = context.getString(R.string.app_name),
            artist = context.getString(R.string.ready_to_play),
            isPlaying = false,
            cover = null
        )
    }
}
