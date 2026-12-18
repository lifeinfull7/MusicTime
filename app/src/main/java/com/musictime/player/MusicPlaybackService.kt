package com.musictime.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

@OptIn(UnstableApi::class)
class MusicPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "musictime_media_card"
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
        const val ACTION_STOP = "com.musictime.player.STOP"
    }

    inner class LocalBinder : Binder() {
        fun getService(): MusicPlaybackService = this@MusicPlaybackService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    lateinit var store: LocalStore
    lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSessionCompat

    private var wakeLock: PowerManager.WakeLock? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    var equalizer: Equalizer? = null
    var bassBoost: BassBoost? = null

    var queue: List<Track> = emptyList()
        private set
    var currentTrack: Track? = null
        private set
    private var currentArt: Bitmap? = null

    var currentVolumePercent: Int = 100
        private set
    var useAntiDuckChannel: Boolean = false
        private set

    var onTrackChangedListener: ((Track) -> Unit)? = null
    var onPlaylistChangedListener: ((PlaylistTag, String, Boolean) -> Unit)? = null
    var onPlayStateChangedListener: ((Boolean) -> Unit)? = null

    private val progressPushRunnable = object : Runnable {
        override fun run() {
            if (::player.isInitialized && player.isPlaying) {
                updatePlaybackState()
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = LocalStore(this)
        currentVolumePercent = store.volumePercent
        useAntiDuckChannel = store.antiDuckEnabled
        createNotificationChannel()

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MusicTime::PlaybackWakeLock")

        mediaSession = MediaSessionCompat(this, "MusicTimeSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    if (currentTrack != null) {
                        player.play()
                    }
                }

                override fun onPause() {
                    player.pause()
                }

                override fun onSkipToNext() {
                    if (queue.isNotEmpty()) player.seekToNextMediaItem()
                }

                override fun onSkipToPrevious() {
                    if (queue.isNotEmpty()) player.seekToPreviousMediaItem()
                }

                override fun onSeekTo(pos: Long) {
                    player.seekTo(pos)
                    updatePlaybackState()
                }

                override fun onCustomAction(action: String?, extras: Bundle?) {
                    when (action) {
                        ACTION_LIKE -> toggleTagFromService(PlaylistTag.LIKE)
                        ACTION_STAR -> toggleTagFromService(PlaylistTag.STAR)
                        ACTION_NIGHT -> toggleTagFromService(PlaylistTag.NIGHT)
                        ACTION_PIANO -> toggleTagFromService(PlaylistTag.PIANO)
                        ACTION_JOY -> toggleTagFromService(PlaylistTag.JOY)
                        ACTION_LYRIC -> toggleDesktopLyric()
                    }
                }
            })
            isActive = true
        }

        player = ExoPlayer.Builder(this).build().apply {
            // 核心：handleAudioFocus = false，完全不抢音频焦点、不暂停、不中断
            setAudioAttributes(buildAudioAttributes(useAntiDuckChannel), false)
            applyPlayMode(store.playMode)
            addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    attachAudioEffects(audioSessionId)
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val idx = player.currentMediaItemIndex
                    if (idx in queue.indices) {
                        handleNewTrack(queue[idx])
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        updateMediaMetadata()
                        updatePlaybackState()
                        refreshNotification()
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updatePlaybackState()
                    refreshNotification()
                    onPlayStateChangedListener?.invoke(isPlaying)
                    mainHandler.removeCallbacks(progressPushRunnable)
                    if (isPlaying) {
                        mainHandler.postDelayed(progressPushRunnable, 1000L)
                        if (wakeLock?.isHeld == false) wakeLock?.acquire(24 * 60 * 60 * 1000L)
                    }
                }
            })
        }

        attachAudioEffects(player.audioSessionId)
        updateMediaMetadata()
        updatePlaybackState()

        val notif = buildMediaNotification()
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

    fun applyPlayMode(mode: Int) {
        store.playMode = mode
        when (mode) {
            1 -> {
                player.repeatMode = Player.REPEAT_MODE_ONE
                player.shuffleModeEnabled = false
            }
            2 -> {
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = true
            }
            else -> {
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = false
            }
        }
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
                val saved = store.bassBoostStrength.coerceIn(0, 1000)
                enabled = saved > 0
                setStrength(saved.toShort())
            }
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        queue = tracks
        val items = tracks.map { MediaItem.fromUri(it.uri) }
        player.setMediaItems(items, safeIdx, 0L)
        player.prepare()
        player.play()
        attachAudioEffects(player.audioSessionId)
        setIndependentVolume(currentVolumePercent)
        handleNewTrack(tracks[safeIdx])
    }

    private fun handleNewTrack(track: Track) {
        currentTrack = track
        store.incrementPlayCount(track.id)
        val theme = MusicThemes.PRESETS.getOrElse(store.themeIndex) { MusicThemes.PRESETS.first() }
        AlbumArtLoader.loadAsync(this, track.uriString, theme) { bmp ->
            if (currentTrack?.id == track.id) {
                currentArt = bmp
                updateMediaMetadata()
                refreshNotification()
            }
        }
        updateMediaMetadata()
        updatePlaybackState()
        refreshNotification()
        onTrackChangedListener?.invoke(track)
    }

    fun toggleTagFromService(tag: PlaylistTag): Boolean {
        val track = currentTrack
        if (track == null) {
            mainHandler.post {
                Toast.makeText(this, getString(R.string.play_first_hint), Toast.LENGTH_SHORT).show()
            }
            return false
        }
        val added = store.togglePlaylistTag(tag, track.id)
        val tagName = getString(tag.labelResId)
        val msg = if (added) getString(R.string.added_to, tag.icon, tagName) else getString(R.string.removed_from, tag.icon, tagName)
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        updatePlaybackState()
        refreshNotification()
        onPlaylistChangedListener?.invoke(tag, track.id, added)
        return added
    }

    fun toggleDesktopLyric() {
        runCatching {
            startService(Intent(this, LyricOverlayService::class.java).apply {
                action = LyricOverlayService.ACTION_TOGGLE
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PREV -> if (queue.isNotEmpty()) player.seekToPreviousMediaItem()
            ACTION_NEXT -> if (queue.isNotEmpty()) player.seekToNextMediaItem()
            ACTION_TOGGLE -> {
                if (player.isPlaying) player.pause() else if (currentTrack != null) player.play()
            }
            ACTION_LIKE -> toggleTagFromService(PlaylistTag.LIKE)
            ACTION_STAR -> toggleTagFromService(PlaylistTag.STAR)
            ACTION_NIGHT -> toggleTagFromService(PlaylistTag.NIGHT)
            ACTION_PIANO -> toggleTagFromService(PlaylistTag.PIANO)
            ACTION_JOY -> toggleTagFromService(PlaylistTag.JOY)
            ACTION_LYRIC -> toggleDesktopLyric()
            ACTION_STOP -> {
                player.pause()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun updateMediaMetadata() {
        val track = currentTrack
        val dur = if (::player.isInitialized && player.duration > 0 && player.duration != C.TIME_UNSET) {
            player.duration
        } else {
            track?.durationMs ?: 0L
        }
        val title = track?.title ?: getString(R.string.app_name)
        val artist = track?.artist ?: getString(R.string.ready_to_play)
        val album = track?.album ?: track?.folderName ?: getString(R.string.app_name)

        val metaBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur)

        val art = currentArt
        if (art != null) {
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, art)
        }
        mediaSession.setMetadata(metaBuilder.build())
    }

    private fun updatePlaybackState() {
        val isPlaying = ::player.isInitialized && player.isPlaying
        val pos = if (::player.isInitialized) player.currentPosition.coerceAtLeast(0L) else 0L
        val state = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO

        val liked = currentTrack?.let { store.isInPlaylist(PlaylistTag.LIKE, it.id) } ?: false
        val heartIcon = if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline

        val pbBuilder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, pos, if (isPlaying) 1.0f else 0.0f)
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_LIKE,
                    getString(R.string.pl_like),
                    heartIcon
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_LYRIC,
                    getString(R.string.tile_label),
                    R.drawable.ic_lyric_note
                ).build()
            )

        mediaSession.setPlaybackState(pbBuilder.build())
    }

    fun refreshNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFY_ID, buildMediaNotification())
    }

    private fun actionPendingIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildMediaNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val track = currentTrack
        val isPlaying = ::player.isInitialized && player.isPlaying
        val liked = track != null && store.isInPlaylist(PlaylistTag.LIKE, track.id)

        val title = track?.title ?: getString(R.string.app_name)
        val artist = track?.artist ?: getString(R.string.ready_to_play)

        val playIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
        val heartIcon = if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline

        // 关键：使用原生 MediaStyle + MediaSession Token（不使用 CustomRemoteViews），让系统将其放进独立媒体控制面板！
        val mediaStyle = MediaNotificationCompat.MediaStyle()
            .setMediaSession(mediaSession.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setLargeIcon(currentArt)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(openIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(R.drawable.ic_skip_prev, "Prev", actionPendingIntent(ACTION_PREV, 1))
            .addAction(playIcon, if (isPlaying) "Pause" else "Play", actionPendingIntent(ACTION_TOGGLE, 2))
            .addAction(R.drawable.ic_skip_next, "Next", actionPendingIntent(ACTION_NEXT, 3))
            .addAction(heartIcon, getString(R.string.pl_like), actionPendingIntent(ACTION_LIKE, 4))
            .addAction(R.drawable.ic_lyric_note, getString(R.string.tile_label), actionPendingIntent(ACTION_LYRIC, 5))
            .setStyle(mediaStyle)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "MusicTime Media", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                description = "Media playback controls"
            }
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        mainHandler.removeCallbacks(progressPushRunnable)
        wakeLock?.let { if (it.isHeld) it.release() }
        runCatching { loudnessEnhancer?.release() }
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        mediaSession.isActive = false
        mediaSession.release()
        player.release()
        super.onDestroy()
    }
}
