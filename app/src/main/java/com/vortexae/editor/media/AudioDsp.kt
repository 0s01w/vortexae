package com.vortexae.editor.media

import com.vortexae.editor.model.AudioBand
import com.vortexae.editor.model.BeatMarker
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Local audio DSP: radix-2 FFT band analysis (Sound Keys style),
 * onset beat detection, and silence detection for Cut Silences.
 * Pure functions over PCM samples — fully unit-testable, zero server cost.
 */
object AudioDsp {

    data class BandFrame(
        val timeSec: Float,
        val bass: Float,
        val mid: Float,
        val treble: Float,
        val rms: Float,
    ) {
        fun amplitude(band: AudioBand): Float = when (band) {
            AudioBand.BASS -> bass
            AudioBand.MID -> mid
            AudioBand.TREBLE -> treble
        }
    }

    /** Iterative radix-2 FFT. Input size must be a power of two. */
    fun fftMagnitudes(samples: FloatArray): FloatArray {
        val n = samples.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be power of two" }
        val real = DoubleArray(n) { samples[it].toDouble() }
        val imag = DoubleArray(n)
        // Bit reversal
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var tmp = real[i]; real[i] = real[j]; real[j] = tmp
                tmp = imag[i]; imag[i] = imag[j]; imag[j] = tmp
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * PI / length
            val wReal = cos(angle)
            val wImag = sin(angle)
            var i = 0
            while (i < n) {
                var curReal = 1.0
                var curImag = 0.0
                for (k in 0 until length / 2) {
                    val even = i + k
                    val odd = i + k + length / 2
                    val oddReal = real[odd] * curReal - imag[odd] * curImag
                    val oddImag = real[odd] * curImag + imag[odd] * curReal
                    real[odd] = real[even] - oddReal
                    imag[odd] = imag[even] - oddImag
                    real[even] += oddReal
                    imag[even] += oddImag
                    val nextReal = curReal * wReal - curImag * wImag
                    curImag = curReal * wImag + curImag * wReal
                    curReal = nextReal
                }
                i += length
            }
            length = length shl 1
        }
        return FloatArray(n / 2) { bin ->
            (sqrt(real[bin] * real[bin] + imag[bin] * imag[bin]) / n).toFloat()
        }
    }

    /**
     * Analyze mono PCM into band frames every [hopSec].
     * Bands: bass 20-250 Hz, mid 250-4000 Hz, treble 4000-16000 Hz.
     * Amplitudes normalized 0..1 against the loudest frame per band.
     */
    fun analyzeBands(
        pcm: FloatArray,
        sampleRate: Int,
        hopSec: Float = 0.05f,
        fftSize: Int = 2048,
    ): List<BandFrame> {
        if (pcm.isEmpty() || sampleRate <= 0) return emptyList()
        val hop = max(1, (hopSec * sampleRate).toInt())
        val window = FloatArray(fftSize) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat()
        }
        fun bandEnergy(magnitudes: FloatArray, lowHz: Double, highHz: Double): Float {
            val binHz = sampleRate.toDouble() / fftSize
            val from = max(1, (lowHz / binHz).toInt())
            val to = min(magnitudes.size - 1, (highHz / binHz).toInt())
            if (to < from) return 0f
            var sum = 0f
            for (bin in from..to) sum += magnitudes[bin] * magnitudes[bin]
            return sqrt(sum / (to - from + 1))
        }
        val raw = ArrayList<BandFrame>()
        var offset = 0
        while (offset < pcm.size) {
            val frame = FloatArray(fftSize)
            var rmsSum = 0f
            var count = 0
            for (i in 0 until fftSize) {
                val index = offset + i
                val sample = if (index < pcm.size) pcm[index] else 0f
                frame[i] = sample * window[i]
                if (index < pcm.size) {
                    rmsSum += sample * sample
                    count++
                }
            }
            val magnitudes = fftMagnitudes(frame)
            raw.add(
                BandFrame(
                    timeSec = offset.toFloat() / sampleRate,
                    bass = bandEnergy(magnitudes, 20.0, 250.0),
                    mid = bandEnergy(magnitudes, 250.0, 4000.0),
                    treble = bandEnergy(magnitudes, 4000.0, 16000.0),
                    rms = if (count > 0) sqrt(rmsSum / count) else 0f,
                )
            )
            offset += hop
        }
        val maxBass = raw.maxOfOrNull { it.bass }?.coerceAtLeast(1e-6f) ?: 1f
        val maxMid = raw.maxOfOrNull { it.mid }?.coerceAtLeast(1e-6f) ?: 1f
        val maxTreble = raw.maxOfOrNull { it.treble }?.coerceAtLeast(1e-6f) ?: 1f
        return raw.map {
            it.copy(
                bass = (it.bass / maxBass).coerceIn(0f, 1f),
                mid = (it.mid / maxMid).coerceIn(0f, 1f),
                treble = (it.treble / maxTreble).coerceIn(0f, 1f),
            )
        }
    }

    /** Amplitude of [band] at [timeSec] from analyzed frames (linear interp). */
    fun amplitudeAt(
        frames: List<BandFrame>,
        band: AudioBand,
        timeSec: Float,
    ): Float {
        if (frames.isEmpty()) return 0f
        if (timeSec <= frames.first().timeSec) return frames.first().amplitude(band)
        if (timeSec >= frames.last().timeSec) return frames.last().amplitude(band)
        val index = frames.indexOfLast { it.timeSec <= timeSec }
        val a = frames[index]
        val b = frames[index + 1]
        val span = (b.timeSec - a.timeSec).coerceAtLeast(1e-6f)
        val t = (timeSec - a.timeSec) / span
        return a.amplitude(band) + (b.amplitude(band) - a.amplitude(band)) * t
    }

    /**
     * 1-tap beat detection: spectral-energy onset peaks above an adaptive
     * threshold, minimum 0.25 s apart (max ~240 BPM).
     */
    fun detectBeats(frames: List<BandFrame>): List<BeatMarker> {
        if (frames.size < 8) return emptyList()
        val energy = frames.map { it.bass * 0.7f + it.rms * 0.3f }
        val beats = ArrayList<BeatMarker>()
        var lastBeatTime = -1f
        for (i in 2 until frames.size - 1) {
            val localAverage = (energy[i - 2] + energy[i - 1] + energy[i]) / 3f
            val onset = energy[i] - energy[i - 1]
            val isPeak = energy[i] >= energy[i - 1] && energy[i] >= energy[i + 1]
            val strong = energy[i] > localAverage * 1.25f && onset > 0.05f
            val time = frames[i].timeSec
            if (isPeak && strong && time - lastBeatTime >= 0.25f) {
                beats.add(BeatMarker(time, energy[i].coerceIn(0f, 1f)))
                lastBeatTime = time
            }
        }
        return beats
    }

    data class SilenceRange(val startSec: Float, val endSec: Float) {
        val durationSec: Float get() = endSec - startSec
    }

    /**
     * Detect silent ranges in PCM: RMS below [thresholdDb] for at least
     * [minSilenceSec], keeping [paddingSec] of audio at each edge.
     */
    fun detectSilences(
        pcm: FloatArray,
        sampleRate: Int,
        thresholdDb: Float = -40f,
        minSilenceSec: Float = 0.4f,
        paddingSec: Float = 0.05f,
    ): List<SilenceRange> {
        if (pcm.isEmpty() || sampleRate <= 0) return emptyList()
        val threshold = Math.pow(10.0, thresholdDb / 20.0).toFloat()
        val windowSamples = max(1, sampleRate / 50) // 20 ms windows
        val silentWindows = BooleanArray((pcm.size + windowSamples - 1) / windowSamples)
        for (w in silentWindows.indices) {
            var sum = 0f
            var count = 0
            val start = w * windowSamples
            for (i in start until min(pcm.size, start + windowSamples)) {
                sum += pcm[i] * pcm[i]
                count++
            }
            val rms = if (count > 0) sqrt(sum / count) else 0f
            silentWindows[w] = rms < threshold
        }
        val windowSec = windowSamples.toFloat() / sampleRate
        val ranges = ArrayList<SilenceRange>()
        var runStart = -1
        for (w in silentWindows.indices) {
            if (silentWindows[w] && runStart < 0) runStart = w
            val runEnds = !silentWindows[w] || w == silentWindows.lastIndex
            if (runStart >= 0 && runEnds) {
                val runEnd = if (silentWindows[w]) w + 1 else w
                val startSec = runStart * windowSec + paddingSec
                val endSec = runEnd * windowSec - paddingSec
                if (endSec - startSec >= minSilenceSec) {
                    ranges.add(SilenceRange(startSec, endSec))
                }
                runStart = -1
            }
        }
        return ranges
    }

    /** dBFS of a normalized amplitude, for UI display. */
    fun toDb(amplitude: Float): Float =
        if (amplitude <= 1e-6f) -60f else (20.0 * ln(amplitude.toDouble()) / ln(10.0)).toFloat()
}
