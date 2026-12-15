package com.vortexae.editor.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes an audio (or video) file's audio track to mono PCM locally with
 * MediaCodec, for FFT band analysis / beat-sync / cut-silences.
 */
object AudioAnalyzer {

    data class PcmData(val samples: FloatArray, val sampleRate: Int) {
        val durationSec: Float
            get() = if (sampleRate > 0) samples.size.toFloat() / sampleRate else 0f
    }

    /** Blocking decode; call off the main thread. Null on failure. */
    fun decodePcm(context: Context, uri: Uri, maxSeconds: Int = 600): PcmData? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 44100
            if (sampleRate <= 0) return null
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 1
            if (channels <= 0) channels = 1
            var floatPcm = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                format.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                android.media.AudioFormat.ENCODING_PCM_FLOAT
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val maxSamples = sampleRate * maxSeconds
            var samples = FloatArray(minOf(maxSamples, sampleRate * 60))
            var sampleCount = 0
            fun append(value: Float) {
                if (sampleCount >= maxSamples) return
                if (sampleCount >= samples.size) {
                    samples = samples.copyOf(
                        minOf(maxSamples, samples.size * 2)
                    )
                }
                samples[sampleCount++] = value
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var stalledRounds = 0
            while (!outputDone && sampleCount < maxSamples) {
                if (stalledRounds > 300) break // codec stall guard
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex)
                        val size = if (buffer != null) {
                            extractor.readSampleData(buffer, 0)
                        } else -1
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inputIndex, 0, size, extractor.sampleTime, 0,
                            )
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = codec.outputFormat
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFormat.getInteger(
                            MediaFormat.KEY_SAMPLE_RATE
                        ).coerceAtLeast(1)
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFormat.getInteger(
                            MediaFormat.KEY_CHANNEL_COUNT
                        ).coerceAtLeast(1)
                    }
                    floatPcm = outFormat.containsKey(
                        MediaFormat.KEY_PCM_ENCODING
                    ) && outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                        android.media.AudioFormat.ENCODING_PCM_FLOAT
                    stalledRounds = 0
                } else if (outputIndex >= 0) {
                    stalledRounds = 0
                    val buffer = codec.getOutputBuffer(outputIndex)
                    val isConfig = info.flags and
                        MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && info.size > 0 && !isConfig) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val ordered = buffer.order(ByteOrder.nativeOrder())
                        if (floatPcm) {
                            val floats = ordered.asFloatBuffer()
                            val frames = floats.remaining() / channels
                            for (frame in 0 until frames) {
                                var sum = 0f
                                for (channel in 0 until channels) {
                                    sum += floats.get(
                                        frame * channels + channel
                                    )
                                }
                                append(
                                    (sum / channels).coerceIn(-1f, 1f)
                                )
                            }
                        } else {
                            val shorts = ordered.asShortBuffer()
                            val frames = shorts.remaining() / channels
                            for (frame in 0 until frames) {
                                var sum = 0f
                                for (channel in 0 until channels) {
                                    sum += shorts.get(
                                        frame * channels + channel
                                    ) / 32768f
                                }
                                append(sum / channels)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                }
            }
            PcmData(samples.copyOf(sampleCount), sampleRate)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}
