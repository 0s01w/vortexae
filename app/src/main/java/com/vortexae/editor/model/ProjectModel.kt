package com.vortexae.editor.model

import java.util.UUID

enum class LayerKind { VIDEO, IMAGE, AUDIO, TEXT, NULL, ADJUSTMENT, PRECOMP, MODEL3D }

/** Canvas preset. [backgroundColorArgb] is a packed ARGB long (portable in JSON). */
data class ProjectPreset(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val backgroundColorArgb: Long,
    val favorite: Boolean = false,
) {
    val label: String get() = "$name • ${width}×$height • ${fps}fps"
}

object BuiltInPresets {
    val ALL = listOf(
        ProjectPreset("1080p30", "1080p", 1920, 1080, 30, 0xFF000000, favorite = true),
        ProjectPreset("1080p60", "1080p Smooth", 1920, 1080, 60, 0xFF000000),
        ProjectPreset("2k30", "2K QHD", 2560, 1440, 30, 0xFF000000),
        ProjectPreset("4k30", "4K UHD", 3840, 2160, 30, 0xFF000000),
        ProjectPreset("vertical", "Vertical 9:16", 1080, 1920, 30, 0xFF101018, favorite = true),
        ProjectPreset("square", "Square 1:1", 1080, 1080, 30, 0xFF000000),
    )
}

/**
 * One timeline layer. [uri] is a content:// URI string for imported media
 * (persistable permission taken at import); null for text/color layers.
 * [sourceStartSec] is the trim-in point inside the source media.
 */
data class Clip(
    val id: String = UUID.randomUUID().toString(),
    val kind: LayerKind,
    val name: String,
    val uri: String? = null,
    val trackIndex: Int,
    val startSec: Float,
    val durationSec: Float,
    val sourceStartSec: Float = 0f,
    val colorArgb: Long = 0xFF2E5E8C,
    val text: String? = null,
    val opacity: Float = 1f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val volume: Float = 1f,
    /** Base position (normalized, -1..1) when no keyframes override it. */
    val posX: Float = 0f,
    val posY: Float = 0f,
    val posZ: Float = 0f,
    /** Separate X/Y/Z (and scale/rotation/opacity) keyframe tracks. */
    val tracks: List<PropertyTrack> = emptyList(),
    /** Applied VFX shader effects, in order. */
    val effects: List<EffectInstance> = emptyList(),
    /** Parent layer id (usually a Null) whose transform this layer follows. */
    val parentId: String? = null,
    /** For PRECOMP layers: composition id being nested. */
    val compId: String? = null,
    /** Track matte: type + source layer id. */
    val matteType: MatteType = MatteType.NONE,
    val matteSourceId: String? = null,
    /** Bezier pen mask. */
    val mask: MaskPath = MaskPath(),
    /** AE-style expressions per property name. */
    val expressions: Map<String, String> = emptyMap(),
    /** True 3D layer: X/Y rotation + perspective camera + lights. */
    val is3D: Boolean = false,
    val rotXDeg: Float = 0f,
    val rotYDeg: Float = 0f,
    /** PBR material (3D model / extruded text). */
    val material: PbrMaterial = PbrMaterial(),
    /** Extruded 3D text depth (0 = flat). */
    val extrudeDepth: Float = 0f,
    /** Puppet pins (normalized coords + moved positions). */
    val puppetPins: List<PuppetPin> = emptyList(),
    /** Corner-pin homography target corners (8 floats, normalized). */
    val cornerPin: List<Float> = emptyList(),
) {
    val endSec: Float get() = startSec + durationSec
    fun contains(timeSec: Float): Boolean = timeSec >= startSec && timeSec < endSec
    /** Position inside the source media for a timeline time. */
    fun sourceTimeAt(timeSec: Float): Float = sourceStartSec + (timeSec - startSec)
}

data class EditorProject(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val createdAtMs: Long,
    val modifiedAtMs: Long,
    val favorite: Boolean = false,
    val preset: ProjectPreset = BuiltInPresets.ALL.first(),
    val clips: List<Clip> = emptyList(),
    /** Nested pre-compositions available to PRECOMP layers. */
    val compositions: List<Composition> = emptyList(),
    /** Pick-whip expression links. */
    val expressionLinks: List<ExpressionLink> = emptyList(),
    /** Sound Keys audio links. */
    val audioLinks: List<AudioLink> = emptyList(),
    /** Auto beat-sync markers. */
    val beatMarkers: List<BeatMarker> = emptyList(),
    /** 3D camera + lights. */
    val camera: Camera3D = Camera3D(),
    val lights: List<Light3D> = emptyList(),
    /** Alight-style saved colors (ARGB longs), user-ordered. */
    val palette: List<Long> = DEFAULT_PALETTE,
) {
    val durationSec: Float
        get() = (clips.maxOfOrNull { it.endSec } ?: 0f).coerceAtLeast(10f)

    /** Topmost visual layer at [timeSec] (lowest trackIndex wins: V2 over V1). */
    fun topVisualClipAt(timeSec: Float): Clip? =
        clips.filter { it.kind != LayerKind.AUDIO && it.kind != LayerKind.NULL && it.contains(timeSec) }
            .minByOrNull { it.trackIndex }

    fun audioClipsAt(timeSec: Float): List<Clip> =
        clips.filter { it.kind == LayerKind.AUDIO && it.contains(timeSec) }

    companion object {
        val DEFAULT_PALETTE = listOf(
            0xFF4CC9F0, 0xFF7B61FF, 0xFFFF5D8F, 0xFFFFB454,
            0xFF2ED573, 0xFFFF4757, 0xFFFFFFFF, 0xFF000000,
        )
    }
}

/** Fixed track rows, top to bottom. Lower index renders on top. */
data class TrackDef(val index: Int, val label: String, val kind: LayerKind)

object Tracks {
    val ALL = listOf(
        TrackDef(0, "V2", LayerKind.VIDEO),
        TrackDef(1, "V1", LayerKind.VIDEO),
        TrackDef(2, "T1", LayerKind.TEXT),
        TrackDef(3, "A1", LayerKind.AUDIO),
    )
    fun defaultTrackFor(kind: LayerKind): Int = when (kind) {
        LayerKind.VIDEO, LayerKind.IMAGE, LayerKind.PRECOMP, LayerKind.MODEL3D -> 1
        LayerKind.TEXT, LayerKind.NULL, LayerKind.ADJUSTMENT -> 0
        LayerKind.AUDIO -> 3
    }
}

fun demoProject(nowMs: Long): EditorProject = EditorProject(
    name = "Untitled Project",
    createdAtMs = nowMs,
    modifiedAtMs = nowMs,
    clips = listOf(
        Clip(kind = LayerKind.TEXT, name = "Title", text = "My Video",
            trackIndex = 2, startSec = 1f, durationSec = 5f, colorArgb = 0xFF8A6D2E),
        Clip(kind = LayerKind.VIDEO, name = "Import a video →", trackIndex = 1,
            startSec = 0f, durationSec = 10f, colorArgb = 0xFF2E5E8C),
    ),
)
