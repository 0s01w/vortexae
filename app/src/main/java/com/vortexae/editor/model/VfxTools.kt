package com.vortexae.editor.model

import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Puppet pin: rest position + animated position (normalized 0..1). */
data class PuppetPin(
    val id: String = UUID.randomUUID().toString(),
    val restX: Float,
    val restY: Float,
    val x: Float = restX,
    val y: Float = restY,
    /** Stiffness: higher = less influence falloff. */
    val stiffness: Float = 1f,
)

/**
 * Puppet Pin mesh warp: triangulated grid over the layer, vertices displaced
 * by inverse-distance-weighted pin movement. Pure math, GPU draws the mesh.
 */
object PuppetWarp {
    const val GRID = 12

    /** Grid vertices (rest) + triangle indices. */
    fun gridMesh(grid: Int = GRID): Pair<FloatArray, ShortArray> {
        val vertices = FloatArray((grid + 1) * (grid + 1) * 2)
        var index = 0
        for (row in 0..grid) {
            for (col in 0..grid) {
                vertices[index++] = col.toFloat() / grid
                vertices[index++] = row.toFloat() / grid
            }
        }
        val indices = ArrayList<Short>()
        for (row in 0 until grid) {
            for (col in 0 until grid) {
                val a = (row * (grid + 1) + col).toShort()
                val b = (a + 1).toShort()
                val c = (a + grid + 1).toShort()
                val d = (c + 1).toShort()
                indices.add(a); indices.add(c); indices.add(b)
                indices.add(b); indices.add(c); indices.add(d)
            }
        }
        return vertices to indices.toShortArray()
    }

    /** Warped vertex positions for the given pins. */
    fun warp(pins: List<PuppetPin>, grid: Int = GRID): FloatArray {
        val (rest, _) = gridMesh(grid)
        if (pins.isEmpty()) return rest
        val out = FloatArray(rest.size)
        for (i in rest.indices step 2) {
            val x = rest[i]
            val y = rest[i + 1]
            var weightSum = 0f
            var dx = 0f
            var dy = 0f
            for (pin in pins) {
                val distSq = (x - pin.restX) * (x - pin.restX) +
                    (y - pin.restY) * (y - pin.restY)
                val weight = 1f / (distSq * pin.stiffness + 0.002f)
                weightSum += weight
                dx += weight * (pin.x - pin.restX)
                dy += weight * (pin.y - pin.restY)
            }
            // Anchor borders so the layer edge does not tear away.
            val border = min(
                min(x, 1f - x), min(y, 1f - y)
            ).coerceIn(0f, 0.12f) / 0.12f
            out[i] = x + (dx / weightSum) * border
            out[i + 1] = y + (dy / weightSum) * border
        }
        return out
    }
}

/** Homography (3x3) for planar / corner-pin tracking. */
object Homography {
    /** Solve homography mapping src 4 points -> dst 4 points (DLT). */
    fun solve(src: FloatArray, dst: FloatArray): FloatArray? {
        require(src.size == 8 && dst.size == 8)
        // Build 8x8 linear system Ah = b with h33 = 1.
        val a = Array(8) { DoubleArray(8) }
        val b = DoubleArray(8)
        for (i in 0 until 4) {
            val x = src[i * 2].toDouble()
            val y = src[i * 2 + 1].toDouble()
            val u = dst[i * 2].toDouble()
            val v = dst[i * 2 + 1].toDouble()
            a[i * 2] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
            b[i * 2] = u
            a[i * 2 + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
            b[i * 2 + 1] = v
        }
        val h = gaussianElimination(a, b) ?: return null
        return floatArrayOf(
            h[0].toFloat(), h[1].toFloat(), h[2].toFloat(),
            h[3].toFloat(), h[4].toFloat(), h[5].toFloat(),
            h[6].toFloat(), h[7].toFloat(), 1f,
        )
    }

    fun apply(h: FloatArray, x: Float, y: Float): FloatArray {
        val w = h[6] * x + h[7] * y + h[8]
        val denom = if (abs(w) < 1e-9f) 1f else w
        return floatArrayOf(
            (h[0] * x + h[1] * y + h[2]) / denom,
            (h[3] * x + h[4] * y + h[5]) / denom,
        )
    }

    private fun gaussianElimination(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = 8
        val m = Array(n) { row -> DoubleArray(n + 1) { col ->
            if (col < n) a[row][col] else b[row]
        } }
        for (col in 0 until n) {
            var pivot = col
            for (row in col + 1 until n) {
                if (abs(m[row][col]) > abs(m[pivot][col])) pivot = row
            }
            if (abs(m[pivot][col]) < 1e-12) return null
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            for (row in col + 1 until n) {
                val factor = m[row][col] / m[col][col]
                for (k in col..n) m[row][k] -= factor * m[col][k]
            }
        }
        val x = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = m[row][n]
            for (k in row + 1 until n) sum -= m[row][k] * x[k]
            x[row] = sum / m[row][row]
        }
        return x
    }
}

/**
 * Planar tracker: template matching (normalized cross-correlation) of four
 * corner patches across grayscale frames, then homography per frame.
 */
object PlanarTracker {

    data class TrackResult(
        val cornersPerFrame: List<FloatArray>,
        val homographies: List<FloatArray>,
        val confidence: Float,
    )

    /**
     * Track [initialCorners] (8 floats normalized) through [frames]
     * (grayscale 0..255, all [width]x[height]).
     */
    fun track(
        frames: List<IntArray>,
        width: Int,
        height: Int,
        initialCorners: FloatArray,
        patchRadius: Int = 8,
        searchRadius: Int = 24,
    ): TrackResult {
        if (frames.isEmpty()) return TrackResult(emptyList(), emptyList(), 0f)
        var corners = initialCorners.copyOf()
        val cornersPerFrame = ArrayList<FloatArray>()
        val homographies = ArrayList<FloatArray>()
        var totalConfidence = 0f
        var matches = 0
        cornersPerFrame.add(corners.copyOf())
        Homography.solve(initialCorners, corners)?.let { homographies.add(it) }
        for (frameIndex in 1 until frames.size) {
            val previous = frames[frameIndex - 1]
            val current = frames[frameIndex]
            val next = corners.copyOf()
            for (corner in 0 until 4) {
                val cx = (corners[corner * 2] * width).toInt()
                val cy = (corners[corner * 2 + 1] * height).toInt()
                val best = bestMatch(
                    previous, current, width, height,
                    cx, cy, patchRadius, searchRadius,
                )
                if (best != null) {
                    next[corner * 2] = best.first.toFloat() / width
                    next[corner * 2 + 1] = best.second.toFloat() / height
                    totalConfidence += best.third
                    matches++
                }
            }
            corners = next
            cornersPerFrame.add(corners.copyOf())
            Homography.solve(initialCorners, corners)?.let { homographies.add(it) }
        }
        return TrackResult(
            cornersPerFrame, homographies,
            if (matches > 0) totalConfidence / matches else 0f,
        )
    }

    private fun bestMatch(
        template: IntArray,
        search: IntArray,
        width: Int,
        height: Int,
        cx: Int,
        cy: Int,
        patchRadius: Int,
        searchRadius: Int,
    ): Triple<Int, Int, Float>? {
        var bestScore = -2.0
        var bestX = cx
        var bestY = cy
        val xFrom = max(patchRadius, cx - searchRadius)
        val xTo = min(width - patchRadius - 1, cx + searchRadius)
        val yFrom = max(patchRadius, cy - searchRadius)
        val yTo = min(height - patchRadius - 1, cy + searchRadius)
        if (xTo < xFrom || yTo < yFrom) return null
        for (sy in yFrom..yTo step 2) {
            for (sx in xFrom..xTo step 2) {
                var numerator = 0.0
                var templateEnergy = 0.0
                var searchEnergy = 0.0
                for (dy in -patchRadius..patchRadius step 2) {
                    for (dx in -patchRadius..patchRadius step 2) {
                        val t = template[(cy + dy) * width + (cx + dx)].toDouble()
                        val s = search[(sy + dy) * width + (sx + dx)].toDouble()
                        numerator += t * s
                        templateEnergy += t * t
                        searchEnergy += s * s
                    }
                }
                val denom = sqrt(templateEnergy * searchEnergy)
                val score = if (denom > 1e-9) numerator / denom else 0.0
                if (score > bestScore) {
                    bestScore = score
                    bestX = sx
                    bestY = sy
                }
            }
        }
        return Triple(bestX, bestY, bestScore.toFloat().coerceIn(0f, 1f))
    }
}

/**
 * Optical flow frame interpolation (Twixtor-style): block-matching flow
 * between two frames, warp-blend at time t. Automatic downscale fallback
 * for low-RAM / Mali devices.
 */
object OpticalFlow {

    data class FlowConfig(
        val analysisWidth: Int,
        val blockSize: Int,
        val searchRadius: Int,
        val downscaled: Boolean,
    )

    /** Pick analysis size from device capability. */
    fun configFor(
        sourceWidth: Int,
        totalRamBytes: Long,
        gpuVendor: String,
    ): FlowConfig {
        val lowRam = totalRamBytes in 1 until (3L shl 30)
        val mali = gpuVendor.contains("Mali", ignoreCase = true) ||
            gpuVendor.contains("PowerVR", ignoreCase = true)
        return when {
            lowRam || mali -> FlowConfig(
                analysisWidth = min(sourceWidth, 640),
                blockSize = 16, searchRadius = 12, downscaled = true,
            )
            totalRamBytes in (3L shl 30) until (6L shl 30) -> FlowConfig(
                analysisWidth = min(sourceWidth, 1280),
                blockSize = 16, searchRadius = 16, downscaled = sourceWidth > 1280,
            )
            else -> FlowConfig(
                analysisWidth = min(sourceWidth, 1920),
                blockSize = 12, searchRadius = 20, downscaled = sourceWidth > 1920,
            )
        }
    }

    /**
     * Estimate per-block flow (dx, dy) from frame A to B on grayscale.
     * Returns flow array sized (blocksX * blocksY * 2) + grid dims.
     */
    fun estimateFlow(
        frameA: IntArray,
        frameB: IntArray,
        width: Int,
        height: Int,
        blockSize: Int = 16,
        searchRadius: Int = 16,
    ): Triple<FloatArray, Int, Int> {
        val blocksX = max(1, width / blockSize)
        val blocksY = max(1, height / blockSize)
        val flow = FloatArray(blocksX * blocksY * 2)
        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val cx = bx * blockSize + blockSize / 2
                val cy = by * blockSize + blockSize / 2
                var bestError = Long.MAX_VALUE
                var bestDx = 0
                var bestDy = 0
                val half = blockSize / 2
                for (dy in -searchRadius..searchRadius step 2) {
                    for (dx in -searchRadius..searchRadius step 2) {
                        var error = 0L
                        var samples = 0
                        for (py in -half until half step 2) {
                            for (px in -half until half step 2) {
                                val ax = cx + px
                                val ay = cy + py
                                val bxPos = ax + dx
                                val byPos = ay + dy
                                if (ax !in 0 until width || ay !in 0 until height ||
                                    bxPos !in 0 until width || byPos !in 0 until height
                                ) continue
                                error += abs(
                                    frameA[ay * width + ax] -
                                        frameB[byPos * width + bxPos]
                                )
                                samples++
                            }
                        }
                        if (samples > 0 && error < bestError) {
                            bestError = error
                            bestDx = dx
                            bestDy = dy
                        }
                    }
                }
                val index = (by * blocksX + bx) * 2
                flow[index] = bestDx.toFloat()
                flow[index + 1] = bestDy.toFloat()
            }
        }
        return Triple(flow, blocksX, blocksY)
    }

    /**
     * Interpolate ARGB frames at [t] (0..1) using flow: warp A forward and
     * B backward, cross-blend. Bilinear sampling, edge clamp.
     */
    fun interpolate(
        pixelsA: IntArray,
        pixelsB: IntArray,
        grayA: IntArray,
        grayB: IntArray,
        width: Int,
        height: Int,
        t: Float,
        config: FlowConfig,
    ): IntArray {
        val (flow, blocksX, blocksY) = estimateFlow(
            grayA, grayB, width, height, config.blockSize, config.searchRadius,
        )
        fun flowAt(x: Int, y: Int): Pair<Float, Float> {
            val bx = (x / config.blockSize).coerceIn(0, blocksX - 1)
            val by = (y / config.blockSize).coerceIn(0, blocksY - 1)
            val index = (by * blocksX + bx) * 2
            return flow[index] to flow[index + 1]
        }
        fun sample(pixels: IntArray, x: Float, y: Float): Int {
            val sx = x.coerceIn(0f, (width - 1).toFloat())
            val sy = y.coerceIn(0f, (height - 1).toFloat())
            val x0 = sx.toInt(); val y0 = sy.toInt()
            val x1 = min(width - 1, x0 + 1); val y1 = min(height - 1, y0 + 1)
            val fx = sx - x0; val fy = sy - y0
            fun channel(shift: Int): Int {
                val c00 = (pixels[y0 * width + x0] shr shift) and 0xFF
                val c10 = (pixels[y0 * width + x1] shr shift) and 0xFF
                val c01 = (pixels[y1 * width + x0] shr shift) and 0xFF
                val c11 = (pixels[y1 * width + x1] shr shift) and 0xFF
                val top = c00 + (c10 - c00) * fx
                val bottom = c01 + (c11 - c01) * fx
                return (top + (bottom - top) * fy).toInt().coerceIn(0, 255)
            }
            return (0xFF shl 24) or (channel(16) shl 16) or
                (channel(8) shl 8) or channel(0)
        }
        val out = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (dx, dy) = flowAt(x, y)
                val fromA = sample(pixelsA, x - dx * t, y - dy * t)
                val fromB = sample(pixelsB, x + dx * (1f - t), y + dy * (1f - t))
                fun blend(shift: Int): Int {
                    val a = (fromA shr shift) and 0xFF
                    val b = (fromB shr shift) and 0xFF
                    return (a + (b - a) * t).toInt().coerceIn(0, 255)
                }
                out[y * width + x] = (0xFF shl 24) or (blend(16) shl 16) or
                    (blend(8) shl 8) or blend(0)
            }
        }
        return out
    }
}
