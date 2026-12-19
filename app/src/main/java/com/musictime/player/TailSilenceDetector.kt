package com.musictime.player

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.abs

object TailSilenceDetector {

    fun detectTrimEndMs(
        context: Context,
        uri: Uri,
        durationMs: Long,
        scanWindowMs: Long = 15_000L,
        isCancelled: () -> Boolean = { false }
    ): Long {
        if (durationMs < 20_000L) return -1L
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    format = f
                    break
                }
            }
            if (audioTrackIdx < 0 || format == null) return -1L
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return -1L
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else 44100
            val channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else 2

            extractor.selectTrack(audioTrackIdx)
            val seekTargetUs = ((durationMs - scanWindowMs).coerceAtLeast(0L)) * 1000L
            extractor.seekTo(seekTargetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var actualSampleRate = sampleRate
            var actualChannels = channelCount

            // Strict true-silence threshold: 120 / 32767 (~ -48.7 dB), preserves soft piano/vocal fade-outs!
            val thresholdInt16 = 120
            val thresholdFloat = 120f / 32767f

            var lastAudibleMs = -1L
            var maxDecodedEndMs = -1L
            val deadlineMs = System.currentTimeMillis() + 900L

            while (!outputDone && System.currentTimeMillis() < deadlineMs) {
                if (isCancelled()) return -1L

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val read = extractor.readSampleData(inBuf, 0)
                            if (read < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            actualSampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            actualChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                        }
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val chunkStartMs = info.presentationTimeUs / 1000L
                            val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            val bytesPerFrame = bytesPerSample * actualChannels
                            val frameCount = info.size / bytesPerFrame
                            val chunkDurMs = (frameCount * 1000L) / actualSampleRate
                            val chunkEndMs = chunkStartMs + chunkDurMs
                            if (chunkEndMs > maxDecodedEndMs) maxDecodedEndMs = chunkEndMs

                            if (chunkEndMs >= durationMs - scanWindowMs - 2000L) {
                                val dup = outBuf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                                dup.position(info.offset)
                                dup.limit(info.offset + info.size)

                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val fb = dup.asFloatBuffer()
                                    val totalSamples = fb.remaining()
                                    var lastLoudSampleIdx = -1
                                    var idx = totalSamples - 1
                                    while (idx >= 0) {
                                        if (abs(fb.get(idx)) > thresholdFloat) {
                                            lastLoudSampleIdx = idx
                                            break
                                        }
                                        idx--
                                    }
                                    if (lastLoudSampleIdx >= 0) {
                                        val loudFrame = lastLoudSampleIdx / actualChannels
                                        val loudMs = chunkStartMs + (loudFrame * 1000L) / actualSampleRate
                                        if (loudMs > lastAudibleMs) lastAudibleMs = loudMs
                                    }
                                } else {
                                    val sb = dup.asShortBuffer()
                                    val totalSamples = sb.remaining()
                                    var lastLoudSampleIdx = -1
                                    var idx = totalSamples - 1
                                    while (idx >= 0) {
                                        val v = sb.get(idx).toInt()
                                        if (abs(v) > thresholdInt16) {
                                            lastLoudSampleIdx = idx
                                            break
                                        }
                                        idx--
                                    }
                                    if (lastLoudSampleIdx >= 0) {
                                        val loudFrame = lastLoudSampleIdx / actualChannels
                                        val loudMs = chunkStartMs + (loudFrame * 1000L) / actualSampleRate
                                        if (loudMs > lastAudibleMs) lastAudibleMs = loudMs
                                    }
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

            if (!outputDone || lastAudibleMs <= 0L) return -1L
            val effectiveDurMs = if (maxDecodedEndMs > 0L) maxOf(durationMs, maxDecodedEndMs) else durationMs
            val trimEnd = lastAudibleMs + 350L
            return if (trimEnd < effectiveDurMs - 1000L && trimEnd > durationMs - scanWindowMs) {
                trimEnd
            } else {
                -1L
            }
        } catch (_: Throwable) {
            return -1L
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
