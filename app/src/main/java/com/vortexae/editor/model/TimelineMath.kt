package com.vortexae.editor.model

import java.util.UUID
import kotlin.math.abs

/** Pure timeline operations — unit-tested, no Android dependencies. */
object TimelineMath {
    const val MIN_CLIP_SEC = 0.1f
    const val SNAP_THRESHOLD_SEC = 0.25f

    /** Snap [timeSec] to [playheadSec] when close enough (snap-to-playhead). */
    fun snap(timeSec: Float, playheadSec: Float, thresholdSec: Float = SNAP_THRESHOLD_SEC): Float =
        if (abs(timeSec - playheadSec) <= thresholdSec) playheadSec else timeSec

    /** Move a clip, snapping its start or end edge to the playhead. Never before 0. */
    fun moveClip(clip: Clip, newStartSec: Float, playheadSec: Float): Clip {
        var start = newStartSec.coerceAtLeast(0f)
        start = snap(start, playheadSec)
        val snappedEnd = snap(start + clip.durationSec, playheadSec)
        if (snappedEnd != start + clip.durationSec) {
            start = (snappedEnd - clip.durationSec).coerceAtLeast(0f)
        }
        return clip.copy(startSec = start)
    }

    /** Trim the left edge by [deltaSec] (positive = trim in). Source offset follows. */
    fun trimStart(clip: Clip, deltaSec: Float, playheadSec: Float): Clip {
        val maxDelta = clip.durationSec - MIN_CLIP_SEC
        val minDelta = -clip.sourceStartSec // cannot reveal media before source start
        var delta = deltaSec.coerceIn(minDelta, maxDelta)
        val snappedStart = snap(clip.startSec + delta, playheadSec)
        delta = (snappedStart - clip.startSec).coerceIn(minDelta, maxDelta)
        return clip.copy(
            startSec = clip.startSec + delta,
            durationSec = clip.durationSec - delta,
            sourceStartSec = clip.sourceStartSec + delta,
        )
    }

    /** Trim the right edge by [deltaSec] (positive = extend). */
    fun trimEnd(clip: Clip, deltaSec: Float, playheadSec: Float): Clip {
        var duration = (clip.durationSec + deltaSec).coerceAtLeast(MIN_CLIP_SEC)
        val snappedEnd = snap(clip.startSec + duration, playheadSec)
        duration = (snappedEnd - clip.startSec).coerceAtLeast(MIN_CLIP_SEC)
        return clip.copy(durationSec = duration)
    }

    /**
     * Split [clip] at [atSec]. Returns (left, right), or null when the cut
     * would create a piece shorter than [MIN_CLIP_SEC].
     */
    fun splitClip(clip: Clip, atSec: Float): Pair<Clip, Clip>? {
        val offset = atSec - clip.startSec
        if (offset < MIN_CLIP_SEC || clip.durationSec - offset < MIN_CLIP_SEC) return null
        val left = clip.copy(durationSec = offset)
        val right = clip.copy(
            id = UUID.randomUUID().toString(),
            startSec = atSec,
            durationSec = clip.durationSec - offset,
            sourceStartSec = clip.sourceStartSec + offset,
        )
        return left to right
    }

    /**
     * Precision scrubbing: horizontal finger movement scrubs, moving the
     * finger perpendicular (away from the slider) scales sensitivity down
     * to 0.01x for frame-accurate control.
     */
    fun scrubSensitivity(perpendicularDistancePx: Float): Float {
        val d = abs(perpendicularDistancePx)
        return (1f / (1f + d / 40f)).coerceIn(0.01f, 1f)
    }

    fun scrubDeltaSec(
        horizontalDeltaPx: Float,
        perpendicularDistancePx: Float,
        pxPerSec: Float,
    ): Float = horizontalDeltaPx * scrubSensitivity(perpendicularDistancePx) / pxPerSec

    /** Reorder a palette color (long-press drag). Indices are clamped. */
    fun movePaletteColor(palette: List<Long>, fromIndex: Int, toIndex: Int): List<Long> {
        if (fromIndex !in palette.indices) return palette
        val target = toIndex.coerceIn(0, palette.lastIndex)
        if (fromIndex == target) return palette
        return palette.toMutableList().apply {
            add(target, removeAt(fromIndex))
        }
    }
}
