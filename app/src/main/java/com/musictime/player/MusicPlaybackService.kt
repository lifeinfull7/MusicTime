package com.musictime.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

@OptIn(UnstableApi::class)
class MusicPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "musictime_playback"
        const val NOTIFY_ID = 1001
        const val ACTION_PREV = "com.musictime.player.PREV"
        const val ACTION_TOGGLE = "com.musictime.player.TOGGLE"
        const val ACTION_NEXT = "com.musictime.player.NEXT"
        const val ACTION_LIKE = "com.musictime.player.LIKE"
        const val ACTION_STAR = "com.musictime.player.STAR"
        const val ACTION_NIGHT = "com.musictime.player.NIGHT"
        const val ACTION_PIANO = "com.musictime.player.PIANO"
        const val ACTION_JOY = "com.musictime.player.JOY"
        const val ACTION_LYRIC = "com.musictime.player.LYRIC"
    }

    inner class LocalBinder : Binder() {
        fun getService(): MusicPlaybackService = this@MusicPlaybackService
    }

    private val binder = LocalBinder()
    lateinit var player: ExoPlayer
    private var wakeLock: PowerManager.WakeLock? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    var equalizer: Equalizer? = null
    var bassBoost: BassBoost? = null

    var currentVolumePercent: Int = 100
        private set
    var useAntiDuckChannel: Boolean = false
        private set
    var currentTitle: String = "MusicTime"
        private set
    var currentSubtitle: String = "Ready"
        private set

    var onPlaylistTagAction: ((String) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val store = LocalStore(this)
        currentVolumePercent = store.volumePercent
        useAntiDuckChannel = store.antiDuckEnabled

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MusicTime::PlaybackWakeLock")

        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(buildAudioAttributes(useAntiDuckChannel), false)
            repeatMode = Player.REPEAT_MODE_ALL
            addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    attachAudioEffects(audioSessionId)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateNotification(currentTitle, currentSubtitle)
                }
            })
        }

        attachAudioEffects(player.audioSessionId)
        val notif = buildNotification(getString(R.string.app_name), getString(R.string.ready_to_play))
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFY_ID, notif, fgType)
    }

    private fun buildAudioAttributes(antiDuck: Boolean): AudioAttributes {
        val usage = if (antiDuck) C.USAGE_GAME else C.USAGE_MEDIA
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    }

    fun setAntiDuckMode(enabled: Boolean) {
        useAntiDuckChannel = enabled
        player.setAudioAttributes(buildAudioAttributes(enabled), false)
    }

    fun setIndependentVolume(percent: Int) {
        currentVolumePercent = percent.coerceIn(0, 200)
        if (currentVolumePercent <= 100) {
            player.volume = currentVolumePercent / 100f
            runCatching { loudnessEnhancer?.setTargetGain(0) }
        } else {
            player.volume = 1.0f
            val extraGainMb = (currentVolumePercent - 100) * 9
            runCatching { loudnessEnhancer?.setTargetGain(extraGainMb) }
        }
    }

    fun setBassStrength(strength: Int) {
        val clamped = strength.coerceIn(0, 1000).toShort()
        runCatching {
            bassBoost?.enabled = clamped > 0
            bassBoost?.setStrength(clamped)
        }
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
        runCatching {
            loudnessEnhancer?.release()
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply { enabled = true }
            setIndependentVolume(currentVolumePercent)
        }
        runCatching {
            equalizer?.release()
            equalizer = Equalizer(0, sessionId).apply { enabled = true }
        }
        runCatching {
            bassBoost?.release()
            bassBoost = BassBoost(0, sessionId).apply {
                val saved = LocalStore(this@MusicPlaybackService).bassBoostStrength.coerceIn(0, 1000)
                enabled = saved > 0
                setStrength(saved.toShort())
            }
        }
    }

    fun playTracks(uris: List<Uri>, startIndex: Int = 0) {
        val items = uris.map { MediaItem.fromUri(it) }
        player.setMediaItems(items, startIndex, 0L)
        player.prepare()
        player.play()
        attachAudioEffects(player.audioSessionId)
        setIndependentVolume(currentVolumePercent)
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(24 * 60 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PREV -> player.seekToPreviousMediaItem()
            ACTION_NEXT -> player.seekToNextMediaItem()
            ACTION_TOGGLE -> {
                if (player.isPlaying) player.pause() else player.play()
                updateNotification(currentTitle, currentSubtitle)
            }
            ACTION_LIKE -> onPlaylistTagAction?.invoke("LIKE")
            ACTION_STAR -> onPlaylistTagAction?.invoke("STAR")
            ACTION_NIGHT -> onPlaylistTagAction?.invoke("NIGHT")
            ACTION_PIANO -> onPlaylistTagAction?.invoke("PIANO")
            ACTION_JOY -> onPlaylistTagAction?.invoke("JOY")
            ACTION_LYRIC -> {
                startService(Intent(this, LyricOverlayService::class.java).apply {
                    action = LyricOverlayService.ACTION_TOGGLE
                })
            }
        }
        return START_STICKY
    }

    fun updateNotification(title: String, text: String) {
        currentTitle = title
        currentSubtitle = text
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFY_ID, buildNotification(title, text))
    }

    private fun actionPendingIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val playSymbol = if (::player.isInitialized && player.isPlaying) "⏸" else "▶"

        val collapsed = RemoteViews(packageName, R.layout.notification_music_collapsed).apply {
            setTextViewText(R.id.notif_title, title)
            setTextViewText(R.id.notif_subtitle, text)
            setTextViewText(R.id.btn_toggle, playSymbol)
            setOnClickPendingIntent(R.id.btn_prev, actionPendingIntent(ACTION_PREV, 1))
            setOnClickPendingIntent(R.id.btn_toggle, actionPendingIntent(ACTION_TOGGLE, 2))
            setOnClickPendingIntent(R.id.btn_next, actionPendingIntent(ACTION_NEXT, 3))
            setOnClickPendingIntent(R.id.btn_lyric, actionPendingIntent(ACTION_LYRIC, 9))
        }

        val expanded = RemoteViews(packageName, R.layout.notification_music_expanded).apply {
            setTextViewText(R.id.notif_title, title)
            setTextViewText(R.id.notif_subtitle, text)
            setTextViewText(R.id.btn_toggle, playSymbol)
            setOnClickPendingIntent(R.id.btn_prev, actionPendingIntent(ACTION_PREV, 1))
            setOnClickPendingIntent(R.id.btn_toggle, actionPendingIntent(ACTION_TOGGLE, 2))
            setOnClickPendingIntent(R.id.btn_next, actionPendingIntent(ACTION_NEXT, 3))
            setOnClickPendingIntent(R.id.btn_like, actionPendingIntent(ACTION_LIKE, 4))
            setOnClickPendingIntent(R.id.btn_star, actionPendingIntent(ACTION_STAR, 5))
            setOnClickPendingIntent(R.id.btn_night, actionPendingIntent(ACTION_NIGHT, 6))
            setOnClickPendingIntent(R.id.btn_piano, actionPendingIntent(ACTION_PIANO, 7))
            setOnClickPendingIntent(R.id.btn_joy, actionPendingIntent(ACTION_JOY, 8))
            setOnClickPendingIntent(R.id.btn_lyric, actionPendingIntent(ACTION_LYRIC, 9))
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "MusicTime Playback", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        runCatching { loudnessEnhancer?.release() }
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        player.release()
        super.onDestroy()
    }
}
