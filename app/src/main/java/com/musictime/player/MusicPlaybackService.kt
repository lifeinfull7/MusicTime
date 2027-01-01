package com.musictime.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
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
import android.provider.Settings
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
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
        const val ACTION_TILE_TOGGLE = "com.musictime.player.TILE_TOGGLE"

        @Volatile
        var isPlayingNow: Boolean = false

        @Volatile
        var activeInstance: MusicPlaybackService? = null

        @Volatile
        var onExitAppListener: (() -> Unit)? = null

        fun stopAndExitFromTile(context: android.content.Context) {
            isPlayingNow = false
            val svc = activeInstance
            if (svc != null) {
                svc.stopPlaybackAndClose(exitApp = true)
            } else {
                runCatching { context.stopService(Intent(context, MusicPlaybackService::class.java)) }
                runCatching { context.stopService(Intent(context, LyricOverlayService::class.java)) }
                onExitAppListener?.invoke()
            }
            MusicTileService.requestSync(context)
        }

        fun toggleFromTile(context: Context) {
            val svc = activeInstance
            if (svc != null && svc.isPlayerReady()) {
                svc.handleToggleAction(instant = true)
                return
            }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, MusicPlaybackService::class.java).apply {
                action = ACTION_TILE_TOGGLE
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure {
                runCatching { appCtx.startService(intent) }
            }
        }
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
        private set
    var bassBoost: BassBoost? = null
        private set

    private val mutableQueue = mutableListOf<Track>()
    val queue: List<Track> get() = mutableQueue.toList()
    var currentTrack: Track? = null
        private set
    private var currentArt: Bitmap? = null

    var currentVolumePercent: Int = 100
        private set
    var allowMixPlayback: Boolean = true
        private set
    var useAntiDuckChannel: Boolean = true
        private set
    var followSystemVolume: Boolean = true
        private set

    private var anchorSystemVolume: Int = -1
    private var lastObservedSysVolume: Int = -1
    private var audioManager: AudioManager? = null
    private var isForegroundStarted: Boolean = false
    @Volatile private var isStoppingForExit: Boolean = false

    // A-B Loop state
    var abStartMs: Long = -1L
        private set
    var abEndMs: Long = -1L
        private set
    val isAbActive: Boolean get() = abStartMs >= 0L && abEndMs > abStartMs + 300L

    var onTrackChangedListener: ((Track) -> Unit)? = null
    var onPlaylistChangedListener: ((PlaylistTag, String, Boolean) -> Unit)? = null
    var onPlayStateChangedListener: ((Boolean) -> Unit)? = null
    var onQueueChangedListener: (() -> Unit)? = null
    var onSystemVolumeChangedListener: ((Int, Int) -> Unit)? = null
    var onServiceStoppedListener: (() -> Unit)? = null

    private var fadeRunnable: Runnable? = null

    private val queueLoaderExecutor = Executors.newSingleThreadExecutor()
    private val queueGeneration = AtomicInteger(0)
    private var tailScanDelayRunnable: Runnable? = null

    fun isPlayerReady(): Boolean = ::player.isInitialized

    // Pure noise-free tail-silence detector (background MediaExtractor/MediaCodec, zero DSP on playback!)
    private val tailExecutor = Executors.newSingleThreadExecutor()
    private val tailScanToken = AtomicInteger(0)
    private val tailTrimCache = ConcurrentHashMap<String, Long>()
    @Volatile private var currentTailTrackId: String? = null
    @Volatile private var currentTailTrimEndMs: Long = -1L
    private var tailScanRequestedForId: String? = null
    private var tailTrimFiredTrackId: String? = null

    private fun handleSystemVolumeChanged() {
        val am = audioManager ?: return
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (cur != lastObservedSysVolume) {
            lastObservedSysVolume = cur
            if (!followSystemVolume && ::player.isInitialized) {
                applyEffectiveVolume()
            }
            onSystemVolumeChangedListener?.invoke(cur, max)
        }
    }

    private val systemVolumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            handleSystemVolumeChanged()
        }
    }

    private val volumeContentObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            handleSystemVolumeChanged()
        }
    }

    // 1-second background playback timer & stats persistence
    private val progressPushRunnable = object : Runnable {
        override fun run() {
            if (::player.isInitialized && player.isPlaying) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                store.lastTrackPosMs = pos
                store.addPlaySecond()
                updatePlaybackState()
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    // Fast 150ms A-B loop, pure noise-free tail-silence transition, and volume poll fallback
    private val abCheckRunnable = object : Runnable {
        override fun run() {
            if (::player.isInitialized && player.isPlaying) {
                val pos = player.currentPosition
                if (isAbActive && pos >= abEndMs) {
                    player.seekTo(abStartMs)
                } else if (store.gaplessSkipSilenceEnabled && !isAbActive) {
                    val trId = currentTrack?.id
                    val trimMs = currentTailTrimEndMs
                    if (trId != null && trId == currentTailTrackId && trimMs > 0L && pos >= trimMs) {
                        if (player.repeatMode == Player.REPEAT_MODE_ONE) {
                            player.seekTo(0L)
                        } else if (tailTrimFiredTrackId != trId && player.hasNextMediaItem()) {
                            tailTrimFiredTrackId = trId
                            player.seekToNextMediaItem()
                        }
                    }
                }
                handleSystemVolumeChanged()
            }
            mainHandler.postDelayed(this, 150L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        isStoppingForExit = false
        isPlayingNow = false
        store = LocalStore(this)
        currentVolumePercent = store.volumePercent
        allowMixPlayback = store.allowMixPlayback
        useAntiDuckChannel = store.antiDuckEnabled
        followSystemVolume = store.followSystemVolume

        audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        val initSys = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        anchorSystemVolume = initSys
        lastObservedSysVolume = initSys

        runCatching {
            val f = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(systemVolumeReceiver, f, RECEIVER_EXPORTED)
            } else {
                registerReceiver(systemVolumeReceiver, f)
            }
        }
        runCatching {
            contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                volumeContentObserver
            )
        }

        createNotificationChannel()

        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MusicTime::PlaybackWakeLock")
        }.getOrNull()

        mediaSession = MediaSessionCompat(this, "MusicTimeSession", null, null).apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    if (currentTrack != null) playWithOptionalFade()
                }

                override fun onPause() {
                    pauseWithOptionalFade()
                }

                override fun onSkipToNext() {
                    if (mutableQueue.isNotEmpty()) player.seekToNextMediaItem()
                }

                override fun onSkipToPrevious() {
                    if (mutableQueue.isNotEmpty()) player.seekToPreviousMediaItem()
                }

                override fun onSeekTo(pos: Long) {
                    player.seekTo(pos)
                    updatePlaybackState()
                }

                override fun onStop() {
                    stopPlaybackAndClose()
                }

                override fun onCustomAction(action: String?, extras: Bundle?) {
                    when (action) {
                        ACTION_LIKE -> toggleTagFromService(PlaylistTag.LIKE)
                        ACTION_STAR -> toggleTagFromService(PlaylistTag.STAR)
                        ACTION_NIGHT -> toggleTagFromService(PlaylistTag.NIGHT)
                        ACTION_PIANO -> toggleTagFromService(PlaylistTag.PIANO)
                        ACTION_JOY -> toggleTagFromService(PlaylistTag.JOY)
                        ACTION_LYRIC -> toggleDesktopLyric()
                        ACTION_STOP -> stopPlaybackAndClose()
                    }
                }
            })
            isActive = true
        }

        val fastLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 15_000, 100, 200)
            .build()

        player = ExoPlayer.Builder(this)
            .setLoadControl(fastLoadControl)
            .setAudioAttributes(buildAudioAttributes(useAntiDuckChannel), !allowMixPlayback)
            .setHandleAudioBecomingNoisy(false)
            .build()
            .apply {
            skipSilenceEnabled = false
            playbackParameters = PlaybackParameters(store.playbackSpeed, store.playbackPitch)
            addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    onSessionChanged(audioSessionId)
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val idx = player.currentMediaItemIndex
                    if (idx in mutableQueue.indices) {
                        clearAbLoop()
                        handleNewTrack(mutableQueue[idx])
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        val tr = currentTrack
                        val dur = player.duration
                        if (tr != null && dur > 15_000L && dur != C.TIME_UNSET && tailScanRequestedForId != tr.id) {
                            scheduleTailSilenceScanDeferred(tr, dur)
                        }
                        updateMediaMetadata()
                        updatePlaybackState()
                        if (!isStoppingForExit) refreshNotification()
                        updateWidget()
                    } else if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                        if (!player.playWhenReady) {
                            isPlayingNow = false
                            MusicTileService.requestSync(this@MusicPlaybackService)
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    isPlayingNow = false
                    updatePlaybackState()
                    if (!isStoppingForExit) refreshNotification()
                    updateWidget()
                    MusicTileService.requestSync(this@MusicPlaybackService)
                    onPlayStateChangedListener?.invoke(false)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    val bufferingPlay = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
                    isPlayingNow = isPlaying || bufferingPlay
                    updatePlaybackState()
                    if (isPlaying) {
                        isStoppingForExit = false
                        ensureForegroundSafe()
                    } else {
                        store.flushStatsNow()
                    }
                    if (!isStoppingForExit) {
                        refreshNotification()
                    }
                    updateWidget()
                    MusicTileService.requestSync(this@MusicPlaybackService)
                    onPlayStateChangedListener?.invoke(isPlaying)
                    mainHandler.removeCallbacks(progressPushRunnable)
                    if (isPlaying) {
                        mainHandler.postDelayed(progressPushRunnable, 1000L)
                        runCatching {
                            if (wakeLock?.isHeld == false) wakeLock?.acquire(24 * 60 * 60 * 1000L)
                        }
                    } else if (!bufferingPlay) {
                        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
                    }
                }
            })
        }

        applyPlayMode(store.playMode)
        applyEffectiveVolume()
        updateMediaMetadata()
        updatePlaybackState()
        updateWidget()
        mainHandler.post(abCheckRunnable)

        ensureForegroundSafe()
    }

    private fun ensureForegroundSafe() {
        runCatching {
            val notif = buildMediaNotification()
            val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFY_ID, notif, fgType)
            isForegroundStarted = true
        }
    }

    private fun buildAudioAttributes(antiDuck: Boolean): AudioAttributes {
        val usage = if (antiDuck) C.USAGE_GAME else C.USAGE_MEDIA
        val contentType = if (antiDuck) C.AUDIO_CONTENT_TYPE_SONIFICATION else C.AUDIO_CONTENT_TYPE_MUSIC
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(contentType)
            .build()
    }

    fun getSystemVolumePair(): Pair<Int, Int> {
        val am = audioManager ?: return 10 to 15
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return cur to max
    }

    fun setSystemMusicVolume(index: Int) {
        val am = audioManager ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val clamped = index.coerceIn(0, max)
        runCatching {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            lastObservedSysVolume = clamped
        }
    }

    fun setMixPlaybackEnabled(enabled: Boolean) {
        allowMixPlayback = enabled
        store.allowMixPlayback = enabled
        player.setAudioAttributes(buildAudioAttributes(useAntiDuckChannel), !enabled)
    }

    fun setAntiDuckMode(enabled: Boolean) {
        useAntiDuckChannel = enabled
        store.antiDuckEnabled = enabled
        player.setAudioAttributes(buildAudioAttributes(enabled), !allowMixPlayback)
    }

    fun setGaplessSkipSilence(enabled: Boolean) {
        store.gaplessSkipSilenceEnabled = enabled
        if (::player.isInitialized && player.skipSilenceEnabled) {
            player.skipSilenceEnabled = false
        }
        if (enabled) {
            val tr = currentTrack
            val dur = if (::player.isInitialized && player.duration > 0L && player.duration != C.TIME_UNSET) {
                player.duration
            } else {
                tr?.durationMs ?: 0L
            }
            if (tr != null && dur > 15_000L && currentTailTrackId != tr.id) {
                scheduleTailSilenceScan(tr, dur)
            }
        }
    }

    private fun cancelDeferredTailScan() {
        tailScanDelayRunnable?.let { mainHandler.removeCallbacks(it) }
        tailScanDelayRunnable = null
    }

    private fun scheduleTailSilenceScanDeferred(track: Track, knownDurationMs: Long) {
        if (!store.gaplessSkipSilenceEnabled || knownDurationMs <= 15_000L) return
        if (tailTrimCache.containsKey(track.id)) {
            scheduleTailSilenceScan(track, knownDurationMs)
            return
        }
        cancelDeferredTailScan()
        val r = Runnable {
            if (currentTrack?.id == track.id && tailScanRequestedForId != track.id) {
                scheduleTailSilenceScan(track, knownDurationMs)
            }
        }
        tailScanDelayRunnable = r
        mainHandler.postDelayed(r, 1800L)
    }

    private fun scheduleTailSilenceScan(track: Track, knownDurationMs: Long) {
        if (!store.gaplessSkipSilenceEnabled || knownDurationMs <= 15_000L) return
        tailScanRequestedForId = track.id
        val cached = tailTrimCache[track.id]
        if (cached != null) {
            currentTailTrackId = track.id
            currentTailTrimEndMs = cached
            return
        }
        val token = tailScanToken.incrementAndGet()
        tailExecutor.execute {
            val trimMs = detectTrailingSilenceEndMs(track, knownDurationMs, token)
            if (token == tailScanToken.get() && currentTrack?.id == track.id) {
                tailTrimCache[track.id] = trimMs
                currentTailTrackId = track.id
                currentTailTrimEndMs = trimMs
            }
        }
    }

    private fun detectTrailingSilenceEndMs(track: Track, durationMs: Long, token: Int): Long {
        if (durationMs <= 15_000L) return -1L
        val scanWindowMs = 25_000L.coerceAtMost(durationMs / 2L)
        val scanStartMs = (durationMs - scanWindowMs).coerceAtLeast(0L)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(this, track.uri, null)
            var audioIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioIdx < 0 || audioFormat == null) return -1L
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return -1L
            extractor.selectTrack(audioIdx)
            extractor.seekTo(scanStartMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(audioFormat, null, null, 0)
                start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var sawAudible = false
            var lastAudibleUs = -1L
            val startWall = System.currentTimeMillis()
            var loops = 0

            while (!outputDone && loops < 2400 && (System.currentTimeMillis() - startWall) < 1500L) {
                if (token != tailScanToken.get()) return -1L
                loops++

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val dup = outBuf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            dup.position(info.offset)
                            dup.limit(info.offset + info.size)
                            var peak = 0
                            if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                var posB = info.offset
                                val endB = info.offset + info.size - 4
                                while (posB <= endB) {
                                    val s = (abs(dup.getFloat(posB)) * 32767f).toInt()
                                    if (s > peak) peak = s
                                    if (peak > 140) break
                                    posB += 16
                                }
                            } else {
                                var posB = info.offset
                                val endB = info.offset + info.size - 2
                                while (posB <= endB) {
                                    val raw = dup.getShort(posB).toInt()
                                    val s = if (raw == Short.MIN_VALUE.toInt()) 32767 else abs(raw)
                                    if (s > peak) peak = s
                                    if (peak > 140) break
                                    posB += 8
                                }
                            }
                            if (peak > 140) {
                                sawAudible = true
                                if (info.presentationTimeUs > lastAudibleUs) {
                                    lastAudibleUs = info.presentationTimeUs
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (!sawAudible || lastAudibleUs <= 0L) return -1L
            val trimEndMs = (lastAudibleUs / 1000L) + 500L
            if (trimEndMs > scanStartMs + 500L && trimEndMs < durationMs - 1_200L) {
                trimEndMs
            } else {
                -1L
            }
        } catch (_: Throwable) {
            -1L
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    fun setFollowSystemVolume(enabled: Boolean) {
        followSystemVolume = enabled
        store.followSystemVolume = enabled
        if (!enabled) {
            anchorSystemVolume = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        }
        applyEffectiveVolume()
    }

    fun setPlaybackSpeedAndPitch(speed: Float, pitch: Float) {
        val s = speed.coerceIn(0.5f, 2.0f)
        val p = pitch.coerceIn(0.5f, 2.0f)
        store.playbackSpeed = s
        store.playbackPitch = p
        player.playbackParameters = PlaybackParameters(s, p)
    }

    fun setAbStart(ms: Long) {
        abStartMs = ms.coerceAtLeast(0L)
        abEndMs = -1L
    }

    fun setAbEnd(ms: Long) {
        if (abStartMs >= 0L && ms > abStartMs + 300L) {
            abEndMs = ms
        }
    }

    fun clearAbLoop() {
        abStartMs = -1L
        abEndMs = -1L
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

    private fun computeEffectivePercent(): Int {
        // In Follow System Volume mode: always output clean 100% (no DSP distortion!)
        if (followSystemVolume) return 100
        val am = audioManager ?: return currentVolumePercent
        val curSys = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (curSys <= 0) return currentVolumePercent.coerceAtMost(100)
        val anchor = if (anchorSystemVolume > 0) anchorSystemVolume else curSys.also { anchorSystemVolume = it }
        val ratio = anchor.toFloat() / curSys.toFloat()
        return (currentVolumePercent * ratio).toInt().coerceIn(5, 160)
    }

    private fun targetBaseVolume(): Float = (computeEffectivePercent().coerceAtMost(100)) / 100f

    private fun ensureLoudnessEnhancer(): LoudnessEnhancer? {
        val sid = player.audioSessionId
        if (sid == C.AUDIO_SESSION_ID_UNSET || sid <= 0) return null
        if (loudnessEnhancer == null) {
            loudnessEnhancer = runCatching { LoudnessEnhancer(sid) }.getOrNull()
        }
        return loudnessEnhancer
    }

    private fun applyEffectiveVolume() {
        val eff = computeEffectivePercent()
        if (eff <= 100) {
            player.volume = eff / 100f
            // Strictly disable LoudnessEnhancer <= 100% to guarantee ZERO crackling noise!
            runCatching {
                loudnessEnhancer?.setTargetGain(0)
                loudnessEnhancer?.enabled = false
            }
        } else {
            player.volume = 1.0f
            // Gentle gain cap (max +600mB = +6dB) to avoid digital clipping/crackling
            val extraGainMb = ((eff - 100) * 6).coerceAtMost(600)
            runCatching {
                ensureLoudnessEnhancer()?.apply {
                    enabled = true
                    setTargetGain(extraGainMb)
                }
            }
        }
    }

    fun setIndependentVolume(percent: Int) {
        currentVolumePercent = percent.coerceIn(0, 200)
        if (!followSystemVolume) {
            anchorSystemVolume = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: anchorSystemVolume
        }
        cancelFade()
        applyEffectiveVolume()
    }

    private fun cancelFade() {
        fadeRunnable?.let { mainHandler.removeCallbacks(it) }
        fadeRunnable = null
    }

    fun playWithOptionalFade(instant: Boolean = false) {
        isStoppingForExit = false
        cancelFade()
        runCatching { mediaSession.isActive = true }
        if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
            player.prepare()
        } else if (player.playbackState == Player.STATE_ENDED && player.mediaItemCount > 0) {
            player.seekTo(0L)
        }
        isPlayingNow = true
        ensureForegroundSafe()
        if (instant || !store.fadeTransitionEnabled) {
            applyEffectiveVolume()
            player.play()
            MusicTileService.requestSync(this)
            return
        }
        val target = targetBaseVolume()
        player.volume = target * 0.30f
        player.play()
        MusicTileService.requestSync(this)
        var step = 0
        val totalSteps = 4
        val r = object : Runnable {
            override fun run() {
                step++
                val frac = (0.30f + 0.70f * (step.toFloat() / totalSteps)).coerceIn(0f, 1f)
                player.volume = target * frac
                if (step < totalSteps && player.playWhenReady) {
                    mainHandler.postDelayed(this, 25L)
                } else {
                    applyEffectiveVolume()
                    fadeRunnable = null
                }
            }
        }
        fadeRunnable = r
        mainHandler.postDelayed(r, 25L)
    }

    fun pauseWithOptionalFade(instant: Boolean = false) {
        cancelFade()
        store.flushStatsNow()
        if (instant || !store.fadeTransitionEnabled || !player.isPlaying) {
            isPlayingNow = false
            player.pause()
            MusicTileService.requestSync(this)
            return
        }
        isPlayingNow = false
        MusicTileService.requestSync(this)
        val startVol = player.volume
        var step = 0
        val totalSteps = 4
        val r = object : Runnable {
            override fun run() {
                step++
                val frac = 1f - (step.toFloat() / totalSteps).coerceIn(0f, 1f)
                player.volume = startVol * frac
                if (step < totalSteps) {
                    mainHandler.postDelayed(this, 20L)
                } else {
                    player.pause()
                    applyEffectiveVolume()
                    fadeRunnable = null
                }
            }
        }
        fadeRunnable = r
        mainHandler.postDelayed(r, 20L)
    }

    fun getOrCreateEqualizer(): Equalizer? {
        val sid = player.audioSessionId
        if (sid == C.AUDIO_SESSION_ID_UNSET || sid <= 0) return null
        if (equalizer == null) {
            equalizer = runCatching { Equalizer(0, sid).apply { enabled = true } }.getOrNull()
        }
        return equalizer
    }

    fun setBassStrength(strength: Int) {
        val clamped = strength.coerceIn(0, 1000).toShort()
        val sid = player.audioSessionId
        runCatching {
            if (clamped <= 0) {
                bassBoost?.enabled = false
                return
            }
            if (bassBoost == null && sid != C.AUDIO_SESSION_ID_UNSET && sid > 0) {
                bassBoost = BassBoost(0, sid)
            }
            bassBoost?.enabled = true
            bassBoost?.setStrength(clamped)
        }
    }

    private fun onSessionChanged(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        runCatching { equalizer?.release() }
        equalizer = null
        runCatching { bassBoost?.release() }
        bassBoost = null
        if (store.bassBoostStrength > 0) {
            setBassStrength(store.bassBoostStrength)
        }
        applyEffectiveVolume()
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0, startPositionMs: Long = 0L, instant: Boolean = false) {
        if (tracks.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        val safePos = startPositionMs.coerceAtLeast(0L)
        val target = tracks[safeIdx]
        val gen = queueGeneration.incrementAndGet()
        clearAbLoop()

        if (tracks.size <= 30) {
            mutableQueue.clear()
            mutableQueue.addAll(tracks)
            val items = tracks.map { MediaItem.fromUri(it.uri) }
            player.setMediaItems(items, safeIdx, safePos)
            player.prepare()
            applyEffectiveVolume()
            playWithOptionalFade(instant = instant)
            handleNewTrack(target)
            onQueueChangedListener?.invoke()
            return
        }

        // Large queue fast path: start the target track immediately with 1 MediaItem,
        // then attach surrounding items seamlessly on the next frame with zero audio interruption.
        mutableQueue.clear()
        mutableQueue.add(target)
        player.setMediaItem(MediaItem.fromUri(target.uri), safePos)
        player.prepare()
        applyEffectiveVolume()
        playWithOptionalFade(instant = instant)
        handleNewTrack(target)
        onQueueChangedListener?.invoke()

        val beforeTracks = if (safeIdx > 0) tracks.subList(0, safeIdx).toList() else emptyList()
        val afterTracks = if (safeIdx < tracks.lastIndex) tracks.subList(safeIdx + 1, tracks.size).toList() else emptyList()
        mainHandler.post {
            if (queueGeneration.get() != gen || !::player.isInitialized || isStoppingForExit) return@post
            if (mutableQueue.size != 1 || mutableQueue[0].id != target.id) return@post
            if (beforeTracks.isNotEmpty()) {
                mutableQueue.addAll(0, beforeTracks)
                player.addMediaItems(0, beforeTracks.map { MediaItem.fromUri(it.uri) })
            }
            if (afterTracks.isNotEmpty()) {
                mutableQueue.addAll(afterTracks)
                player.addMediaItems(afterTracks.map { MediaItem.fromUri(it.uri) })
            }
            onQueueChangedListener?.invoke()
        }
    }

    fun playNextList(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (mutableQueue.isEmpty()) {
            playQueue(tracks, 0)
            return
        }
        val insertIdx = (player.currentMediaItemIndex + 1).coerceIn(0, mutableQueue.size)
        mutableQueue.addAll(insertIdx, tracks)
        player.addMediaItems(insertIdx, tracks.map { MediaItem.fromUri(it.uri) })
        onQueueChangedListener?.invoke()
    }

    fun playNext(track: Track) {
        if (mutableQueue.isEmpty()) {
            playQueue(listOf(track), 0)
            return
        }
        val insertIdx = (player.currentMediaItemIndex + 1).coerceIn(0, mutableQueue.size)
        mutableQueue.add(insertIdx, track)
        player.addMediaItem(insertIdx, MediaItem.fromUri(track.uri))
        onQueueChangedListener?.invoke()
    }

    fun addTracksToQueueEnd(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        if (mutableQueue.isEmpty()) {
            playQueue(tracks, 0)
            return
        }
        mutableQueue.addAll(tracks)
        player.addMediaItems(tracks.map { MediaItem.fromUri(it.uri) })
        onQueueChangedListener?.invoke()
    }

    fun moveQueueItem(from: Int, to: Int) {
        if (from !in mutableQueue.indices || to !in mutableQueue.indices || from == to) return
        val item = mutableQueue.removeAt(from)
        mutableQueue.add(to, item)
        player.moveMediaItem(from, to)
        onQueueChangedListener?.invoke()
    }

    fun removeQueueItem(index: Int) {
        if (index !in mutableQueue.indices) return
        mutableQueue.removeAt(index)
        player.removeMediaItem(index)
        if (mutableQueue.isEmpty()) {
            currentTrack = null
            player.pause()
        } else {
            val idx = player.currentMediaItemIndex
            if (idx in mutableQueue.indices) {
                currentTrack = mutableQueue[idx]
            }
        }
        refreshNotification()
        updateWidget()
        onQueueChangedListener?.invoke()
    }

    fun jumpToQueueIndex(index: Int) {
        if (index !in mutableQueue.indices) return
        clearAbLoop()
        player.seekTo(index, 0L)
        playWithOptionalFade()
        handleNewTrack(mutableQueue[index])
    }

    private fun handleNewTrack(track: Track) {
        if (::player.isInitialized && player.skipSilenceEnabled) player.skipSilenceEnabled = false
        currentTrack = track
        tailTrimFiredTrackId = null
        tailScanRequestedForId = null
        currentTailTrackId = track.id
        currentTailTrimEndMs = -1L
        val dur = if (::player.isInitialized && player.duration > 0L && player.duration != C.TIME_UNSET) {
            player.duration
        } else {
            track.durationMs
        }
        if (dur > 15_000L) {
            scheduleTailSilenceScanDeferred(track, dur)
        }
        store.lastTrackId = track.id
        store.saveLastTrack(track)
        store.incrementPlayCount(track.id)
        val theme = MusicThemes.PRESETS.getOrElse(store.themeIndex) { MusicThemes.PRESETS.first() }
        AlbumArtLoader.loadAsync(this, track.uriString, theme) { bmp ->
            if (currentTrack?.id == track.id) {
                currentArt = bmp
                updateMediaMetadata()
                refreshNotification()
                updateWidget()
            }
        }
        updateMediaMetadata()
        updatePlaybackState()
        refreshNotification()
        updateWidget()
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

    fun stopPlaybackAndClose(exitApp: Boolean = false) {
        queueGeneration.incrementAndGet()
        isStoppingForExit = true
        isPlayingNow = false
        cancelFade()
        cancelDeferredTailScan()
        mainHandler.removeCallbacks(progressPushRunnable)
        store.flushStatsNow()
        if (::player.isInitialized) {
            runCatching { player.pause() }
            if (exitApp) {
                runCatching { player.stop() }
                currentTrack = null
                mutableQueue.clear()
            }
        }
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        if (LyricOverlayService.isShowing) {
            runCatching { stopService(Intent(this, LyricOverlayService::class.java)) }
        }
        runCatching { mediaSession.isActive = false }
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
        runCatching {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIFY_ID)
        }
        updateWidget()
        MusicTileService.requestSync(this)
        onPlayStateChangedListener?.invoke(false)
        onServiceStoppedListener?.invoke()
        if (exitApp) {
            onExitAppListener?.invoke()
        }
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PREV -> if (mutableQueue.isNotEmpty()) player.seekToPreviousMediaItem()
            ACTION_NEXT -> if (mutableQueue.isNotEmpty()) player.seekToNextMediaItem()
            ACTION_TOGGLE -> handleToggleAction(instant = false)
            ACTION_TILE_TOGGLE -> handleToggleAction(instant = true)
            ACTION_LIKE -> toggleTagFromService(PlaylistTag.LIKE)
            ACTION_STAR -> toggleTagFromService(PlaylistTag.STAR)
            ACTION_NIGHT -> toggleTagFromService(PlaylistTag.NIGHT)
            ACTION_PIANO -> toggleTagFromService(PlaylistTag.PIANO)
            ACTION_JOY -> toggleTagFromService(PlaylistTag.JOY)
            ACTION_LYRIC -> toggleDesktopLyric()
            ACTION_STOP -> stopPlaybackAndClose()
        }
        return START_NOT_STICKY
    }

    fun handleToggleAction(instant: Boolean = false) {
        if (!::player.isInitialized) return
        if (player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)) {
            pauseWithOptionalFade(instant = instant)
        } else if (currentTrack != null && player.mediaItemCount > 0) {
            mediaSession.isActive = true
            playWithOptionalFade(instant = instant)
        } else {
            startInstantColdPlayback(instant = instant)
        }
    }

    private fun startInstantColdPlayback(instant: Boolean) {
        val lastTrack = store.loadLastTrack()
        val resumePos = store.lastTrackPosMs.coerceAtLeast(0L)
        if (lastTrack != null) {
            val gen = queueGeneration.incrementAndGet()
            mediaSession.isActive = true
            clearAbLoop()
            mutableQueue.clear()
            mutableQueue.add(lastTrack)
            player.setMediaItem(MediaItem.fromUri(lastTrack.uri), resumePos)
            player.prepare()
            applyEffectiveVolume()
            playWithOptionalFade(instant = instant)
            handleNewTrack(lastTrack)
            onQueueChangedListener?.invoke()

            // Attach the full cached queue in background without interrupting playback
            queueLoaderExecutor.execute {
                val cached = store.loadCachedTracks()
                if (cached.size <= 1) return@execute
                val idx = cached.indexOfFirst { it.id == lastTrack.id }
                if (idx < 0) return@execute
                val beforeTracks = if (idx > 0) cached.subList(0, idx).toList() else emptyList()
                val afterTracks = if (idx < cached.lastIndex) cached.subList(idx + 1, cached.size).toList() else emptyList()
                mainHandler.post {
                    if (queueGeneration.get() != gen || !::player.isInitialized || isStoppingForExit) return@post
                    if (mutableQueue.size != 1 || mutableQueue[0].id != lastTrack.id) return@post
                    if (beforeTracks.isNotEmpty()) {
                        mutableQueue.addAll(0, beforeTracks)
                        player.addMediaItems(0, beforeTracks.map { MediaItem.fromUri(it.uri) })
                    }
                    if (afterTracks.isNotEmpty()) {
                        mutableQueue.addAll(afterTracks)
                        player.addMediaItems(afterTracks.map { MediaItem.fromUri(it.uri) })
                    }
                    onQueueChangedListener?.invoke()
                }
            }
            return
        }

        // First-time fallback before last_track_json exists: load cached library off the main thread
        val gen = queueGeneration.incrementAndGet()
        queueLoaderExecutor.execute {
            val cached = store.loadCachedTracks()
            mainHandler.post {
                if (queueGeneration.get() != gen || !::player.isInitialized || isStoppingForExit) return@post
                if (cached.isNotEmpty()) {
                    mediaSession.isActive = true
                    val lastId = store.lastTrackId
                    val startIdx = cached.indexOfFirst { it.id == lastId }.coerceAtLeast(0)
                    val pos = if (startIdx > 0 || cached[0].id == lastId) store.lastTrackPosMs else 0L
                    playQueue(cached, startIdx, pos, instant = instant)
                } else {
                    isPlayingNow = false
                    MusicTileService.requestSync(this@MusicPlaybackService)
                }
            }
        }
    }

    private fun updateWidget() {
        val track = currentTrack
        val isPlaying = ::player.isInitialized && player.isPlaying
        MusicWidgetProvider.updateAllWidgets(
            context = this,
            title = track?.title ?: getString(R.string.app_name),
            artist = track?.artist ?: getString(R.string.ready_to_play),
            isPlaying = isPlaying,
            cover = currentArt
        )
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
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_STOP

        val liked = currentTrack?.let { store.isInPlaylist(PlaylistTag.LIKE, it.id) } ?: false
        val heartIcon = if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline

        val pbBuilder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, pos, if (isPlaying) store.playbackSpeed else 0.0f)
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_LIKE,
                    getString(R.string.pl_like),
                    heartIcon
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_STOP,
                    getString(R.string.notif_close),
                    R.drawable.ic_close
                ).build()
            )

        mediaSession.setPlaybackState(pbBuilder.build())
    }

    fun refreshNotification() {
        if (!mediaSession.isActive) return
        runCatching {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFY_ID, buildMediaNotification())
        }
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

        val mediaStyle = MediaNotificationCompat.MediaStyle()
            .setMediaSession(mediaSession.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setLargeIcon(currentArt)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(openIntent)
            .setDeleteIntent(actionPendingIntent(ACTION_STOP, 6))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(R.drawable.ic_skip_prev, "Prev", actionPendingIntent(ACTION_PREV, 1))
            .addAction(playIcon, if (isPlaying) "Pause" else "Play", actionPendingIntent(ACTION_TOGGLE, 2))
            .addAction(R.drawable.ic_skip_next, "Next", actionPendingIntent(ACTION_NEXT, 3))
            .addAction(heartIcon, getString(R.string.pl_like), actionPendingIntent(ACTION_LIKE, 4))
            .addAction(R.drawable.ic_close, getString(R.string.notif_close), actionPendingIntent(ACTION_STOP, 5))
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
        isPlayingNow = false
        if (activeInstance === this) activeInstance = null
        MusicTileService.requestSync(this)
        queueGeneration.incrementAndGet()
        cancelDeferredTailScan()
        tailScanToken.incrementAndGet()
        runCatching { queueLoaderExecutor.shutdownNow() }
        runCatching { tailExecutor.shutdownNow() }
        store.flushStatsNow()
        runCatching { unregisterReceiver(systemVolumeReceiver) }
        runCatching { contentResolver.unregisterContentObserver(volumeContentObserver) }
        cancelFade()
        mainHandler.removeCallbacks(progressPushRunnable)
        mainHandler.removeCallbacks(abCheckRunnable)
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { loudnessEnhancer?.release() }
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching {
            mediaSession.isActive = false
            mediaSession.release()
        }
        runCatching { player.release() }
        super.onDestroy()
    }
}
