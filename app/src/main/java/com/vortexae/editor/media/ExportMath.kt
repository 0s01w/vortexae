package com.vortexae.editor.media

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure export math (unit-testable): encoder-safe dimensions, H.264 level
 * selection, storage estimation, and timeline audio mixing for A/V sync.
 */
object ExportMath {

    /**
     * Align a dimension to a multiple of 16. Many MediaTek/Mali encoders
     * reject or crop non-16-aligned sizes (1080, vertical 1080x1920);
     * H.264 macroblocks are 16x16. Rounds to nearest, minimum 16.
     */
    fun align16(value: Int): Int {
        if (value <= 16) return 16
        val down = value / 16 * 16
        val up = down + 16
        return if (value - down < up - value) down else up
    }

    fun alignedSize(width: Int, height: Int): Pair<Int, Int> =
        align16(width) to align16(height)

    /** Clamp fps to what phone encoders reliably accept. */
    fun safeFps(fps: Int): Int = fps.coerceIn(1, 60)

    /**
     * H.264 level (MediaCodecInfo.CodecProfileLevel values) sufficient for
     * the resolution/fps, so 4K does not fail configure on encoders whose
     * default level is too low. Returns AVCLevel constants as ints:
     * 4=1024? We return the level * 10 style used by AVCLevel fields:
     * Level4 = 0x800? To stay dependency-free in tests, return the level
     * as a double (4.0, 4.1, 4.2, 5.0, 5.1, 5.2).
     */
    fun h264Level(width: Int, height: Int, fps: Int): Double {
        val macroblocksPerSec =
            (width / 16.0) * (height / 16.0) * fps.coerceAtLeast(1)
        return when {
            macroblocksPerSec <= 245_760 -> 4.0   // 1080p30
            macroblocksPerSec <= 522_240 -> 4.2   // 1080p60 / 2K30
            macroblocksPerSec <= 589_824 -> 5.0
            macroblocksPerSec <= 983_040 -> 5.1   // 4K30
            else -> 5.2                            // 4K60
        }
    }

    /** Rough output size estimate for the free-space precheck. */
    fun estimatedBytes(
        durationSec: Float,
        videoBitrate: Int,
        audioBitrate: Int = 128_000,
    ): Long {
        if (durationSec <= 0f) return 0
        val bits = durationSec.toDouble() * (videoBitrate + audioBitrate)
        return (bits / 8.0 * 1.25).toLong() + 1_000_000
    }

    data class AudioSegment(
        val samples: FloatArray,
        val sampleRate: Int,
        /** Timeline position where the segment starts, seconds. */
        val startSec: Float,
        /** Offset into the source samples, seconds (trim). */
        val sourceStartSec: Float = 0f,
        val durationSec: Float,
        val volume: Float = 1f,
    )

    /**
     * Mix timeline audio segments into one mono track at [targetRate],
     * sample-accurate against the video clock (frame N time = N / fps),
     * so audio and video PTS share the same zero point. Linear resampling,
     * soft clipping to avoid inter-sample overflow distortion.
     */
    fun mixAudio(
        segments: List<AudioSegment>,
        totalDurationSec: Float,
        targetRate: Int = 44_100,
    ): FloatArray {
        if (totalDurationSec <= 0f || targetRate <= 0) return FloatArray(0)
        val totalSamples = (totalDurationSec * targetRate).roundToInt()
        val mix = FloatArray(totalSamples)
        for (segment in segments) {
            if (segment.samples.isEmpty() || segment.sampleRate <= 0) continue
            if (segment.volume == 0f || segment.durationSec <= 0f) continue
            val startSample = (segment.startSec * targetRate).roundToInt()
            val segmentSamples =
                (segment.durationSec * targetRate).roundToInt()
            val rateRatio = segment.sampleRate.toDouble() / targetRate
            for (i in 0 until segmentSamples) {
                val outIndex = startSample + i
                if (outIndex < 0) continue
                if (outIndex >= totalSamples) break
                val sourcePos =
                    (segment.sourceStartSec + i.toFloat() / targetRate) *
                        segment.sampleRate
                val index = sourcePos.toInt()
                if (index < 0 || index >= segment.samples.size) continue
                val frac = (sourcePos - index).toFloat()
                val current = segment.samples[index]
                val next = if (index + 1 < segment.samples.size) {
                    segment.samples[index + 1]
                } else current
                mix[outIndex] +=
                    (current + (next - current) * frac) * segment.volume
            }
        }
        // Soft clip: tanh-style limiter, keeps peaks under 1.0.
        for (i in mix.indices) {
            val value = mix[i]
            if (abs(value) > 0.9f) {
                mix[i] = (value / (1f + abs(value) * 0.5f))
                    .coerceIn(-1f, 1f)
            }
        }
        return mix
    }

    /** Presentation timestamp (microseconds) for a video frame index. */
    fun framePtsUs(frame: Int, fps: Int): Long =
        frame.toLong() * 1_000_000L / safeFps(fps)

    /** Presentation timestamp (microseconds) for an audio sample index. */
    fun audioPtsUs(sampleIndex: Long, sampleRate: Int): Long =
        if (sampleRate <= 0) 0 else sampleIndex * 1_000_000L / sampleRate
}
