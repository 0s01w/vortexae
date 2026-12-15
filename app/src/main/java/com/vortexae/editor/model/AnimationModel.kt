package com.vortexae.editor.model

import java.util.UUID
import kotlin.math.abs

/** Animatable layer properties. Position dimensions keyframe separately. */
enum class AnimProperty(val label: String, val defaultValue: Float) {
    POS_X("Position X", 0f),
    POS_Y("Position Y", 0f),
    POS_Z("Position Z", 0f),
    SCALE("Scale", 1f),
    ROTATION("Rotation", 0f),
    OPACITY("Opacity", 1f),
}

/**
 * One keyframe. [timeSec] is clip-local (0 = clip start).
 * Bezier handles are offsets in (seconds, value) from the keyframe,
 * used by the Value Graph editor; evaluation solves the cubic bezier.
 */
data class Keyframe(
    val timeSec: Float,
    val value: Float,
    val outHandleDx: Float = 0.33f,
    val outHandleDy: Float = 0f,
    val inHandleDx: Float = -0.33f,
    val inHandleDy: Float = 0f,
)

data class PropertyTrack(
    val property: AnimProperty,
    val keyframes: List<Keyframe> = emptyList(),
)

/** One applied effect instance on a clip. Params are shader uniforms. */
data class EffectInstance(
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val enabled: Boolean = true,
    val params: Map<String, Float> = emptyMap(),
    /** LUT name, custom shader name, etc. */
    val stringParam: String? = null,
)

/** Evaluated transform of a clip at a moment in time. */
data class AnimatedTransform(
    val posX: Float = 0f,
    val posY: Float = 0f,
    val posZ: Float = 0f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
) {
    /** Z pushes the layer away: apparent scale shrinks with depth. */
    val effectiveScale: Float get() = scale / (1f + posZ.coerceAtLeast(-0.9f))
}

object AnimationMath {

    /** Cubic bezier easing solve: given x in [0,1], return y. */
    fun cubicBezierY(x: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        // Newton solve for t where bezierX(t) = x.
        var t = x
        repeat(8) {
            val cx = bezier(t, x1, x2) - x
            val dx = bezierDerivative(t, x1, x2)
            if (abs(dx) < 1e-6f) return@repeat
            t = (t - cx / dx).coerceIn(0f, 1f)
        }
        return bezier(t, y1, y2)
    }

    private fun bezier(t: Float, p1: Float, p2: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t
    }

    private fun bezierDerivative(t: Float, p1: Float, p2: Float): Float {
        val u = 1f - t
        return 3f * u * u * p1 + 6f * u * t * (p2 - p1) + 3f * t * t * (1f - p2)
    }

    /** Value of a property track at clip-local [timeSec]. */
    fun evaluate(track: PropertyTrack, timeSec: Float, fallback: Float): Float {
        val keys = track.keyframes.sortedBy { it.timeSec }
        if (keys.isEmpty()) return fallback
        if (timeSec <= keys.first().timeSec) return keys.first().value
        if (timeSec >= keys.last().timeSec) return keys.last().value
        val index = keys.indexOfLast { it.timeSec <= timeSec }
        val a = keys[index]
        val b = keys[index + 1]
        val span = (b.timeSec - a.timeSec).coerceAtLeast(1e-6f)
        val x = (timeSec - a.timeSec) / span
        val valueSpan = b.value - a.value
        // Normalize handles into unit bezier space.
        val x1 = (a.outHandleDx / span).coerceIn(0f, 1f)
        val x2 = (1f + b.inHandleDx / span).coerceIn(0f, 1f)
        val y1 = if (abs(valueSpan) > 1e-6f) a.outHandleDy / valueSpan else 0f
        val y2 = if (abs(valueSpan) > 1e-6f) 1f + b.inHandleDy / valueSpan else 1f
        val eased = cubicBezierY(x, x1, y1, x2, y2)
        return a.value + valueSpan * eased
    }

    /** Speed (value/sec) at [timeSec] — drives the Speed Graph. */
    fun speedAt(track: PropertyTrack, timeSec: Float, fallback: Float): Float {
        val dt = 0.01f
        val before = evaluate(track, timeSec - dt, fallback)
        val after = evaluate(track, timeSec + dt, fallback)
        return (after - before) / (2f * dt)
    }

    /** Full animated transform for [clip] at timeline [timeSec]. */
    fun transformAt(clip: Clip, timeSec: Float): AnimatedTransform {
        val local = timeSec - clip.startSec
        fun value(property: AnimProperty, fallback: Float): Float {
            val track = clip.tracks.firstOrNull { it.property == property }
                ?: return fallback
            return evaluate(track, local, fallback)
        }
        return AnimatedTransform(
            posX = value(AnimProperty.POS_X, clip.posX),
            posY = value(AnimProperty.POS_Y, clip.posY),
            posZ = value(AnimProperty.POS_Z, clip.posZ),
            scale = value(AnimProperty.SCALE, clip.scale),
            rotationDeg = value(AnimProperty.ROTATION, clip.rotationDeg),
            opacity = value(AnimProperty.OPACITY, clip.opacity).coerceIn(0f, 1f),
        )
    }

    /**
     * Keyframe stretch tool: scale all keyframe times (and handle dx)
     * proportionally, e.g. factor 2 = animation takes twice as long.
     */
    fun stretchTracks(tracks: List<PropertyTrack>, factor: Float): List<PropertyTrack> {
        val f = factor.coerceIn(0.05f, 20f)
        return tracks.map { track ->
            track.copy(
                keyframes = track.keyframes.map { key ->
                    key.copy(
                        timeSec = key.timeSec * f,
                        outHandleDx = key.outHandleDx * f,
                        inHandleDx = key.inHandleDx * f,
                    )
                }
            )
        }
    }

    /** Insert or replace a keyframe (same time within 1ms replaces). */
    fun upsertKeyframe(track: PropertyTrack, keyframe: Keyframe): PropertyTrack {
        val existing = track.keyframes.filter { abs(it.timeSec - keyframe.timeSec) > 0.001f }
        return track.copy(
            keyframes = (existing + keyframe).sortedBy { it.timeSec }
        )
    }
}

/**
 * Layer preset: effects + motion keyframes with times normalized to
 * 0..1, so applying it scales proportionally to any layer duration.
 */
data class LayerPreset(
    val id: String,
    val name: String,
    val tracks: List<PropertyTrack>,
    val effects: List<EffectInstance> = emptyList(),
) {
    /** Capture from a clip: normalize keyframe times by clip duration. */
    companion object {
        fun fromClip(id: String, name: String, clip: Clip): LayerPreset {
            val duration = clip.durationSec.coerceAtLeast(0.1f)
            val normalized = clip.tracks.map { track ->
                track.copy(
                    keyframes = track.keyframes.map { key ->
                        key.copy(
                            timeSec = key.timeSec / duration,
                            outHandleDx = key.outHandleDx / duration,
                            inHandleDx = key.inHandleDx / duration,
                        )
                    }
                )
            }
            return LayerPreset(id, name, normalized, clip.effects)
        }
    }

    /** Apply to a clip: keyframe times scale to the clip's duration. */
    fun applyTo(clip: Clip): Clip {
        val duration = clip.durationSec.coerceAtLeast(0.1f)
        val scaled = tracks.map { track ->
            track.copy(
                keyframes = track.keyframes.map { key ->
                    key.copy(
                        timeSec = key.timeSec * duration,
                        outHandleDx = key.outHandleDx * duration,
                        inHandleDx = key.inHandleDx * duration,
                    )
                }
            )
        }
        return clip.copy(
            tracks = scaled,
            effects = effects.map { it.copy(id = UUID.randomUUID().toString()) },
        )
    }
}

object BuiltInLayerPresets {
    private fun track(
        property: AnimProperty,
        vararg keys: Pair<Float, Float>,
    ) = PropertyTrack(property, keys.map { Keyframe(it.first, it.second) })

    val ALL = listOf(
        LayerPreset(
            "fade-zoom", "Fade Zoom In",
            tracks = listOf(
                track(AnimProperty.OPACITY, 0f to 0f, 0.25f to 1f),
                track(AnimProperty.SCALE, 0f to 0.8f, 0.3f to 1f),
            ),
        ),
        LayerPreset(
            "slide-in", "Slide In Left",
            tracks = listOf(
                track(AnimProperty.POS_X, 0f to -1.2f, 0.3f to 0f),
                track(AnimProperty.OPACITY, 0f to 0f, 0.2f to 1f),
            ),
        ),
        LayerPreset(
            "drop-z", "Drop From Z",
            tracks = listOf(
                track(AnimProperty.POS_Z, 0f to 2f, 0.35f to 0f),
                track(AnimProperty.OPACITY, 0f to 0f, 0.25f to 1f),
            ),
        ),
        LayerPreset(
            "spin-in", "Spin In",
            tracks = listOf(
                track(AnimProperty.ROTATION, 0f to -180f, 0.4f to 0f),
                track(AnimProperty.SCALE, 0f to 0.2f, 0.4f to 1f),
                track(AnimProperty.OPACITY, 0f to 0f, 0.3f to 1f),
            ),
        ),
        LayerPreset(
            "pulse-glow", "Pulse + Glow",
            tracks = listOf(
                track(
                    AnimProperty.SCALE,
                    0f to 1f, 0.25f to 1.08f, 0.5f to 1f, 0.75f to 1.08f, 1f to 1f,
                ),
            ),
            effects = listOf(
                EffectInstance(
                    type = "glow",
                    params = mapOf("intensity" to 0.8f, "threshold" to 0.55f, "radius" to 6f),
                )
            ),
        ),
        LayerPreset(
            "glitch-in", "Glitch In",
            tracks = listOf(
                track(AnimProperty.POS_X, 0f to 0.15f, 0.08f to -0.1f, 0.16f to 0f),
            ),
            effects = listOf(
                EffectInstance(
                    type = "chromatic_vhs",
                    params = mapOf("amount" to 0.012f, "noise" to 0.25f, "scanlines" to 0.3f),
                )
            ),
        ),
    )
}
