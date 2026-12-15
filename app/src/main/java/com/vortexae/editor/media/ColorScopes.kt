package com.vortexae.editor.media

/**
 * Color scopes computed from preview pixels:
 * - Waveform: luminance distribution per image column
 * - RGB Parade: R/G/B distributions per column, side by side
 * - Histogram: per-channel counts
 * Pure math on ARGB ints — unit-tested, no Android dependency.
 */
class ScopeData(
    val columns: Int,
    /** waveform[column * 64 + level] = density 0..1 */
    val waveform: FloatArray,
    /** parade[channel][column * 64 + level], channel 0=R 1=G 2=B */
    val parade: Array<FloatArray>,
    /** histogram[channel][256] normalized 0..1 */
    val histogram: Array<FloatArray>,
)

object ColorScopes {
    const val LEVELS = 64

    fun compute(pixels: IntArray, width: Int, height: Int, columns: Int = 64): ScopeData {
        val waveform = FloatArray(columns * LEVELS)
        val parade = Array(3) { FloatArray(columns * LEVELS) }
        val histogramCounts = Array(3) { IntArray(256) }
        if (width <= 0 || height <= 0 || pixels.isEmpty()) {
            return ScopeData(columns, waveform, parade, Array(3) { FloatArray(256) })
        }
        val rowsPerColumn = height.coerceAtLeast(1)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = pixels[y * width + x]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                histogramCounts[0][r]++
                histogramCounts[1][g]++
                histogramCounts[2][b]++
                val column = (x * columns / width).coerceIn(0, columns - 1)
                val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b).toInt()
                waveform[column * LEVELS + lum * LEVELS / 256] += 1f
                parade[0][column * LEVELS + r * LEVELS / 256] += 1f
                parade[1][column * LEVELS + g * LEVELS / 256] += 1f
                parade[2][column * LEVELS + b * LEVELS / 256] += 1f
            }
        }
        // Normalize densities (log-ish so sparse traces stay visible).
        fun normalize(array: FloatArray) {
            val scale = 1f / rowsPerColumn
            for (i in array.indices) {
                val density = array[i] * scale * (columns.toFloat() / width.coerceAtLeast(1)) *
                    (width.toFloat() / columns)
                array[i] = (density * 4f).coerceIn(0f, 1f)
            }
        }
        normalize(waveform)
        parade.forEach(::normalize)
        val histogram = Array(3) { channel ->
            val max = histogramCounts[channel].max().coerceAtLeast(1)
            FloatArray(256) { histogramCounts[channel][it].toFloat() / max }
        }
        return ScopeData(columns, waveform, parade, histogram)
    }
}
