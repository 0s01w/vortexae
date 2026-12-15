package com.vortexae.editor.model

import com.vortexae.editor.media.AudioDsp
import com.vortexae.engine.EngineNative

/**
 * Resolves a layer's final transform at a comp time:
 * keyframes -> pick-whip links -> expressions (QuickJS) -> audio links.
 * Expression errors never break rendering: the pre-expression value is kept
 * and the error is reported through [lastExpressionErrors].
 */
class TransformResolver(
    private val project: EditorProject,
    /** Analyzed audio frames per audio clip id. */
    private val audioFrames: Map<String, List<AudioDsp.BandFrame>> = emptyMap(),
) {
    // Mutated on render/export threads, read from UI: concurrent map.
    val lastExpressionErrors =
        java.util.concurrent.ConcurrentHashMap<String, String>()

    private val allClips: List<Clip> =
        project.clips + project.compositions.flatMap { it.clips }

    private fun clipById(id: String): Clip? = allClips.firstOrNull { it.id == id }

    private fun baseValue(clip: Clip, property: AnimProperty, timeSec: Float): Float {
        val transform = AnimationMath.transformAt(clip, timeSec)
        return when (property) {
            AnimProperty.POS_X -> transform.posX
            AnimProperty.POS_Y -> transform.posY
            AnimProperty.POS_Z -> transform.posZ
            AnimProperty.SCALE -> transform.scale
            AnimProperty.ROTATION -> transform.rotationDeg
            AnimProperty.OPACITY -> transform.opacity
        }
    }

    /**
     * Value of one property, following pick-whip links (cycle-safe: the
     * graph prevents cycles at creation; depth cap is belt-and-braces).
     */
    fun propertyValue(
        clip: Clip,
        property: AnimProperty,
        timeSec: Float,
        depth: Int = 0,
    ): Float {
        var value = baseValue(clip, property, timeSec)
        if (depth < 8) {
            val link = project.expressionLinks.firstOrNull {
                it.toClipId == clip.id && it.toProperty == property
            }
            if (link != null) {
                clipById(link.fromClipId)?.let { source ->
                    value = propertyValue(source, link.fromProperty, timeSec, depth + 1)
                }
            }
        }
        val expression = clip.expressions[property.name]
        if (!expression.isNullOrBlank()) {
            val track = clip.tracks.firstOrNull { it.property == property }
            val keyTimes = track?.keyframes
                ?.map { (clip.startSec + it.timeSec).toDouble() }
                ?.toDoubleArray() ?: DoubleArray(0)
            val keyValues = track?.keyframes
                ?.map { it.value.toDouble() }
                ?.toDoubleArray() ?: DoubleArray(0)
            val layers = project.clips.mapIndexed { index, layer ->
                val t = AnimationMath.transformAt(layer, timeSec)
                EngineNative.LayerSnapshot(
                    name = layer.name,
                    index = index + 1,
                    posX = t.posX.toDouble(),
                    posY = t.posY.toDouble(),
                    posZ = t.posZ.toDouble(),
                    scale = t.scale.toDouble(),
                    rotation = t.rotationDeg.toDouble(),
                    opacity = t.opacity.toDouble(),
                )
            }
            val outcome = EngineNative.evaluateExpression(
                code = expression,
                time = timeSec.toDouble(),
                value = value.toDouble(),
                index = project.clips.indexOfFirst { it.id == clip.id } + 1,
                layerStart = clip.startSec.toDouble(),
                layerEnd = clip.endSec.toDouble(),
                keyTimes = keyTimes,
                keyValues = keyValues,
                layers = layers,
            )
            if (outcome.ok && outcome.value.isFinite()) {
                value = outcome.value.toFloat()
                lastExpressionErrors.remove(clip.id + property.name)
            } else {
                lastExpressionErrors[clip.id + property.name] = outcome.error
            }
        }
        // Sound Keys audio links add on top (scale/opacity multiply-ish via
        // direct replacement when output range is absolute; additive offset
        // from the mapped value minus outputMin keeps base motion).
        for (audioLink in project.audioLinks) {
            if (audioLink.targetClipId != clip.id ||
                audioLink.targetProperty != property
            ) continue
            val frames = audioFrames[audioLink.audioClipId] ?: continue
            val audioClip = clipById(audioLink.audioClipId) ?: continue
            val localTime = timeSec - audioClip.startSec + audioClip.sourceStartSec
            val amplitude = AudioDsp.amplitudeAt(frames, audioLink.band, localTime)
            val mapped = audioLink.mapAmplitude(amplitude) -
                audioLink.outputMin
            if (mapped.isFinite()) value += mapped
        }
        // NaN guard: a poisoned transform makes the layer vanish and can
        // corrupt GL state on some drivers. Fall back to base value.
        return if (value.isFinite()) value
        else baseValue(clip, property, timeSec).takeIf { it.isFinite() }
            ?: 0f
    }

    /** Final transform with expressions/links applied. */
    fun transformAt(clip: Clip, timeSec: Float): AnimatedTransform {
        val hasDynamics = clip.expressions.isNotEmpty() ||
            project.expressionLinks.any { it.toClipId == clip.id } ||
            project.audioLinks.any { it.targetClipId == clip.id }
        if (!hasDynamics) return AnimationMath.transformAt(clip, timeSec)
        return AnimatedTransform(
            posX = propertyValue(clip, AnimProperty.POS_X, timeSec),
            posY = propertyValue(clip, AnimProperty.POS_Y, timeSec),
            posZ = propertyValue(clip, AnimProperty.POS_Z, timeSec),
            scale = propertyValue(clip, AnimProperty.SCALE, timeSec),
            rotationDeg = propertyValue(clip, AnimProperty.ROTATION, timeSec),
            opacity = propertyValue(clip, AnimProperty.OPACITY, timeSec)
                .coerceIn(0f, 1f),
        )
    }
}
