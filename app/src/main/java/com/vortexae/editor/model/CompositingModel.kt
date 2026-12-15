package com.vortexae.editor.model

import java.util.UUID

enum class MatteType(val label: String) {
    NONE("None"),
    ALPHA("Alpha Matte"),
    ALPHA_INVERTED("Alpha Inverted"),
    LUMA("Luma Matte"),
    LUMA_INVERTED("Luma Inverted"),
}

/** One mask vertex. Coordinates normalized 0..1 in canvas space. */
data class MaskVertex(
    val x: Float,
    val y: Float,
    /** Bezier control offsets from the vertex. */
    val inDx: Float = 0f,
    val inDy: Float = 0f,
    val outDx: Float = 0f,
    val outDy: Float = 0f,
    /** Per-vertex feather amount 0..1. */
    val feather: Float = 0.1f,
)

data class MaskKeyframe(
    val timeSec: Float,
    val vertices: List<MaskVertex>,
)

/** Bezier pen mask with expansion and path keyframing. */
data class MaskPath(
    val vertices: List<MaskVertex> = emptyList(),
    /** Expansion -0.2..0.2 (negative contracts). */
    val expansion: Float = 0f,
    val inverted: Boolean = false,
    val keyframes: List<MaskKeyframe> = emptyList(),
) {
    val isEmpty: Boolean get() = vertices.size < 3 && keyframes.isEmpty()

    /** Interpolated vertices at clip-local [timeSec]. */
    fun verticesAt(timeSec: Float): List<MaskVertex> {
        if (keyframes.isEmpty()) return vertices
        val sorted = keyframes.sortedBy { it.timeSec }
        if (timeSec <= sorted.first().timeSec) return sorted.first().vertices
        if (timeSec >= sorted.last().timeSec) return sorted.last().vertices
        val index = sorted.indexOfLast { it.timeSec <= timeSec }
        val a = sorted[index]
        val b = sorted[index + 1]
        val span = (b.timeSec - a.timeSec).coerceAtLeast(1e-6f)
        val t = (timeSec - a.timeSec) / span
        if (a.vertices.size != b.vertices.size) {
            return if (t < 0.5f) a.vertices else b.vertices
        }
        return a.vertices.zip(b.vertices).map { (va, vb) ->
            MaskVertex(
                x = va.x + (vb.x - va.x) * t,
                y = va.y + (vb.y - va.y) * t,
                inDx = va.inDx + (vb.inDx - va.inDx) * t,
                inDy = va.inDy + (vb.inDy - va.inDy) * t,
                outDx = va.outDx + (vb.outDx - va.outDx) * t,
                outDy = va.outDy + (vb.outDy - va.outDy) * t,
                feather = va.feather + (vb.feather - va.feather) * t,
            )
        }
    }
}

/** A nested composition (pre-comp) with its own layers. */
data class Composition(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val clips: List<Clip> = emptyList(),
)

/** Pick-whip link: target property follows source property. */
data class ExpressionLink(
    val fromClipId: String,
    val fromProperty: AnimProperty,
    val toClipId: String,
    val toProperty: AnimProperty,
) {
    /** Generated AE-style expression for the target property. */
    fun toExpression(sourceClipName: String): String =
        "thisComp.layer(\"$sourceClipName\").${propertyAccessor(fromProperty)}"

    companion object {
        fun propertyAccessor(property: AnimProperty): String = when (property) {
            AnimProperty.POS_X -> "transform.position[0]"
            AnimProperty.POS_Y -> "transform.position[1]"
            AnimProperty.POS_Z -> "transform.position[2]"
            AnimProperty.SCALE -> "transform.scale"
            AnimProperty.ROTATION -> "transform.rotation"
            AnimProperty.OPACITY -> "transform.opacity"
        }
    }
}

enum class AudioBand { BASS, MID, TREBLE }

/** Sound Keys style link: audio band amplitude drives a property. */
data class AudioLink(
    val id: String = UUID.randomUUID().toString(),
    val audioClipId: String,
    val targetClipId: String,
    val targetProperty: AnimProperty,
    val band: AudioBand,
    val outputMin: Float = 0f,
    val outputMax: Float = 1f,
    val inputMin: Float = 0f,
    val inputMax: Float = 1f,
) {
    fun mapAmplitude(amplitude: Float): Float {
        val t = ((amplitude - inputMin) / (inputMax - inputMin).coerceAtLeast(1e-6f))
            .coerceIn(0f, 1f)
        return outputMin + (outputMax - outputMin) * t
    }
}

data class BeatMarker(val timeSec: Float, val strength: Float = 1f)

/**
 * Recursive comp flattening with cycle protection.
 * A precomp clip expands into its composition's clips with transforms
 * composed (parent offset/scale/rotation/opacity multiply through).
 */
object CompGraph {
    const val MAX_DEPTH = 8

    data class FlatLayer(
        val clip: Clip,
        /** Accumulated parent/precomp transform. */
        val parentTransform: AnimatedTransform,
        val depth: Int,
    )

    sealed interface FlattenResult {
        data class Ok(val layers: List<FlatLayer>) : FlattenResult
        data class Cycle(val path: List<String>) : FlattenResult
    }

    /** Detect a cycle in the precomp reference graph. Returns cycle path. */
    fun findCycle(project: EditorProject): List<String>? {
        val byId = project.compositions.associateBy { it.id }
        val visiting = ArrayDeque<String>()
        val done = HashSet<String>()
        fun dfs(compId: String): List<String>? {
            if (compId in visiting) {
                return visiting.dropWhile { it != compId } + compId
            }
            if (compId in done) return null
            val comp = byId[compId] ?: return null
            visiting.addLast(compId)
            for (clip in comp.clips) {
                val childId = clip.compId ?: continue
                dfs(childId)?.let { return it }
            }
            visiting.removeLast()
            done.add(compId)
            return null
        }
        for (comp in project.compositions) {
            dfs(comp.id)?.let { return it }
        }
        return null
    }

    /** Would adding [childCompId] inside [parentCompId] create a cycle? */
    fun wouldCreateCycle(
        project: EditorProject,
        parentCompId: String?,
        childCompId: String,
    ): Boolean {
        if (parentCompId == null) return false
        if (parentCompId == childCompId) return true
        val byId = project.compositions.associateBy { it.id }
        val stack = ArrayDeque<String>()
        val seen = HashSet<String>()
        stack.addLast(childCompId)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == parentCompId) return true
            if (!seen.add(current)) continue
            byId[current]?.clips?.forEach { clip ->
                clip.compId?.let { stack.addLast(it) }
            }
        }
        return false
    }

    fun flatten(
        project: EditorProject,
        timeSec: Float,
    ): FlattenResult {
        findCycle(project)?.let { return FlattenResult.Cycle(it) }
        val byId = project.compositions.associateBy { it.id }
        val result = ArrayList<FlatLayer>()

        fun walk(
            clips: List<Clip>,
            parent: AnimatedTransform,
            depth: Int,
            timeOffset: Float,
            activeComps: Set<String>,
        ) {
            // Parenting within this comp level (null layers etc.)
            val byClipId = clips.associateBy { it.id }
            fun parentTransformOf(clip: Clip, seen: Set<String>): AnimatedTransform {
                val parentId = clip.parentId ?: return parent
                if (parentId in seen) return parent // parenting cycle: ignore
                val parentClip = byClipId[parentId] ?: return parent
                val grandParent = parentTransformOf(parentClip, seen + parentId)
                val own = AnimationMath.transformAt(
                    parentClip, timeSec - timeOffset,
                )
                return compose(grandParent, own)
            }
            for (clip in clips.sortedByDescending { it.trackIndex }) {
                val localTime = timeSec - timeOffset
                if (!clip.contains(localTime) && clip.kind != LayerKind.NULL) continue
                val clipParent = parentTransformOf(clip, emptySet())
                if (clip.kind == LayerKind.PRECOMP && clip.compId != null) {
                    val comp = byId[clip.compId] ?: continue
                    if (clip.compId in activeComps || depth >= MAX_DEPTH) continue
                    val own = AnimationMath.transformAt(clip, localTime)
                    walk(
                        comp.clips,
                        compose(clipParent, own),
                        depth + 1,
                        timeOffset + clip.startSec - clip.sourceStartSec,
                        activeComps + clip.compId,
                    )
                } else if (clip.kind != LayerKind.NULL &&
                    clip.kind != LayerKind.AUDIO
                ) {
                    result.add(FlatLayer(clip, clipParent, depth))
                }
            }
        }
        walk(project.clips, AnimatedTransform(), 0, 0f, emptySet())
        return FlattenResult.Ok(result)
    }

    fun compose(parent: AnimatedTransform, child: AnimatedTransform): AnimatedTransform =
        AnimatedTransform(
            posX = parent.posX + child.posX * parent.effectiveScale,
            posY = parent.posY + child.posY * parent.effectiveScale,
            posZ = parent.posZ + child.posZ,
            scale = parent.scale * child.scale,
            rotationDeg = parent.rotationDeg + child.rotationDeg,
            opacity = (parent.opacity * child.opacity).coerceIn(0f, 1f),
        )

    /** Next auto-numbered null name: "Null 1", "Null 2", ... */
    fun nextNullName(clips: List<Clip>): String {
        val used = clips.map { it.name }.toSet()
        var n = 1
        while ("Null $n" in used) n++
        return "Null $n"
    }
}

/** Circular pick-whip / expression dependency prevention. */
object ExpressionGraph {
    /** Node id: clipId + property. */
    fun nodeId(clipId: String, property: AnimProperty): String =
        "$clipId:${property.name}"

    /**
     * Would adding [link] create a dependency cycle?
     * Edge direction: target depends on source.
     */
    fun wouldCreateCycle(
        existingLinks: List<ExpressionLink>,
        link: ExpressionLink,
    ): Boolean {
        val target = nodeId(link.toClipId, link.toProperty)
        val source = nodeId(link.fromClipId, link.fromProperty)
        if (target == source) return true
        // DFS from source following "depends on" edges; reaching target = cycle.
        val dependencies = HashMap<String, MutableList<String>>()
        for (existing in existingLinks) {
            dependencies.getOrPut(
                nodeId(existing.toClipId, existing.toProperty)
            ) { ArrayList() }.add(nodeId(existing.fromClipId, existing.fromProperty))
        }
        val stack = ArrayDeque<String>()
        val seen = HashSet<String>()
        stack.addLast(source)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == target) return true
            if (!seen.add(current)) continue
            dependencies[current]?.forEach { stack.addLast(it) }
        }
        return false
    }

    /** Add link if acyclic; returns null when rejected as circular. */
    fun addLink(
        existingLinks: List<ExpressionLink>,
        link: ExpressionLink,
    ): List<ExpressionLink>? {
        if (wouldCreateCycle(existingLinks, link)) return null
        return existingLinks.filterNot {
            it.toClipId == link.toClipId && it.toProperty == link.toProperty
        } + link
    }
}
