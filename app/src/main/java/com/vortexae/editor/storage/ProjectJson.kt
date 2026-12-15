package com.vortexae.editor.storage

import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.EffectInstance
import com.vortexae.editor.model.Keyframe
import com.vortexae.editor.model.PropertyTrack
import com.vortexae.editor.model.AudioBand
import com.vortexae.editor.model.AudioLink
import com.vortexae.editor.model.BeatMarker
import com.vortexae.editor.model.Composition
import com.vortexae.editor.model.ExpressionLink
import com.vortexae.editor.model.MaskKeyframe
import com.vortexae.editor.model.MaskPath
import com.vortexae.editor.model.MaskVertex
import com.vortexae.editor.model.MatteType
import com.vortexae.editor.model.Camera3D
import com.vortexae.editor.model.Light3D
import com.vortexae.editor.model.LightType
import com.vortexae.editor.model.PbrMaterial
import com.vortexae.editor.model.ProjectPreset
import com.vortexae.editor.model.PuppetPin

/**
 * Portable project JSON (schema v1). Hand-rolled writer + parser so project
 * files stay dependency-free, human-readable and openable anywhere.
 * Unknown fields are ignored on load (forward compatibility).
 */
object ProjectJson {
    const val SCHEMA_VERSION = 4

    fun serialize(project: EditorProject): String = buildString {
        append("{\n")
        field("schemaVersion", SCHEMA_VERSION); append(",\n")
        field("id", project.id); append(",\n")
        field("name", project.name); append(",\n")
        field("createdAtMs", project.createdAtMs); append(",\n")
        field("modifiedAtMs", project.modifiedAtMs); append(",\n")
        field("favorite", project.favorite); append(",\n")
        append("  \"preset\": ").append(presetJson(project.preset)).append(",\n")
        append("  \"palette\": [")
        append(project.palette.joinToString(", "))
        append("],\n")
        append("  \"clips\": [\n")
        project.clips.forEachIndexed { i, clip ->
            append("    ").append(clipJson(clip))
            if (i < project.clips.lastIndex) append(",")
            append("\n")
        }
        append("  ],\n")
        append("  \"compositions\": [")
        append(project.compositions.joinToString(", ") { comp ->
            "{\"id\": ${quoted(comp.id)}, \"name\": ${quoted(comp.name)}, " +
                "\"clips\": [" + comp.clips.joinToString(", ") { clipJson(it) } + "]}"
        })
        append("],\n")
        append("  \"expressionLinks\": [")
        append(project.expressionLinks.joinToString(", ") { link ->
            "{\"fromClipId\": ${quoted(link.fromClipId)}, " +
                "\"fromProperty\": ${quoted(link.fromProperty.name)}, " +
                "\"toClipId\": ${quoted(link.toClipId)}, " +
                "\"toProperty\": ${quoted(link.toProperty.name)}}"
        })
        append("],\n")
        append("  \"audioLinks\": [")
        append(project.audioLinks.joinToString(", ") { link ->
            "{\"id\": ${quoted(link.id)}, \"audioClipId\": ${quoted(link.audioClipId)}, " +
                "\"targetClipId\": ${quoted(link.targetClipId)}, " +
                "\"targetProperty\": ${quoted(link.targetProperty.name)}, " +
                "\"band\": ${quoted(link.band.name)}, " +
                "\"outputMin\": ${link.outputMin}, \"outputMax\": ${link.outputMax}, " +
                "\"inputMin\": ${link.inputMin}, \"inputMax\": ${link.inputMax}}"
        })
        append("],\n")
        append("  \"beatMarkers\": [")
        append(project.beatMarkers.joinToString(", ") {
            "{\"t\": ${it.timeSec}, \"s\": ${it.strength}}"
        })
        append("],\n")
        append("  \"camera\": {")
        append("\"x\": ${project.camera.x}, \"y\": ${project.camera.y}, ")
        append("\"z\": ${project.camera.z}, ")
        append("\"rotX\": ${project.camera.rotXDeg}, ")
        append("\"rotY\": ${project.camera.rotYDeg}, ")
        append("\"focal\": ${project.camera.focalLengthMm}, ")
        append("\"dof\": ${project.camera.dofEnabled}, ")
        append("\"focus\": ${project.camera.focusDistance}, ")
        append("\"aperture\": ${project.camera.aperture}}")
        append(",\n  \"lights\": [")
        append(project.lights.joinToString(", ") { light ->
            "{\"id\": ${quoted(light.id)}, \"name\": ${quoted(light.name)}, " +
                "\"type\": ${quoted(light.type.name)}, " +
                "\"x\": ${light.x}, \"y\": ${light.y}, \"z\": ${light.z}, " +
                "\"intensity\": ${light.intensity}, " +
                "\"color\": ${light.colorArgb}, " +
                "\"cone\": ${light.coneAngleDeg}, " +
                "\"dirX\": ${light.dirX}, \"dirY\": ${light.dirY}, " +
                "\"dirZ\": ${light.dirZ}, \"shadow\": ${light.castsShadow}}"
        })
        append("]\n}\n")
    }

    fun serializePresets(presets: List<ProjectPreset>): String =
        presets.joinToString(",\n", prefix = "[\n", postfix = "\n]\n") { "  " + presetJson(it) }

    fun deserializePresets(json: String): List<ProjectPreset> {
        val root = JsonParser(json).parse() as? List<*> ?: return emptyList()
        return root.mapNotNull { (it as? Map<*, *>)?.let(::presetFrom) }
    }

    fun deserialize(json: String): EditorProject {
        val root = JsonParser(json).parse() as? Map<*, *>
            ?: throw IllegalArgumentException("Project file is not a JSON object")
        fun str(key: String, default: String = "") = root[key] as? String ?: default
        fun long(key: String, default: Long = 0) = (root[key] as? Number)?.toLong() ?: default
        fun bool(key: String) = root[key] as? Boolean ?: false
        val preset = (root["preset"] as? Map<*, *>)?.let(::presetFrom)
            ?: ProjectPreset("1080p30", "1080p", 1920, 1080, 30, 0xFF000000)
        val palette = (root["palette"] as? List<*>)
            ?.mapNotNull { (it as? Number)?.toLong() }
            ?: EditorProject.DEFAULT_PALETTE
        val clips = (root["clips"] as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.let(::clipFrom) }
            ?: emptyList()
        return EditorProject(
            id = str("id").ifBlank { throw IllegalArgumentException("Project id missing") },
            name = str("name", "Untitled"),
            createdAtMs = long("createdAtMs"),
            modifiedAtMs = long("modifiedAtMs"),
            favorite = bool("favorite"),
            preset = preset,
            clips = clips,
            palette = palette,
            compositions = (root["compositions"] as? List<*>)
                ?.mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    Composition(
                        id = m["id"] as? String ?: return@mapNotNull null,
                        name = m["name"] as? String ?: "Pre-comp",
                        clips = (m["clips"] as? List<*>)
                            ?.mapNotNull { (it as? Map<*, *>)?.let(::clipFrom) }
                            ?: emptyList(),
                    )
                } ?: emptyList(),
            expressionLinks = (root["expressionLinks"] as? List<*>)
                ?.mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    val fromProp = runCatching {
                        AnimProperty.valueOf(m["fromProperty"] as? String ?: "")
                    }.getOrNull() ?: return@mapNotNull null
                    val toProp = runCatching {
                        AnimProperty.valueOf(m["toProperty"] as? String ?: "")
                    }.getOrNull() ?: return@mapNotNull null
                    ExpressionLink(
                        fromClipId = m["fromClipId"] as? String
                            ?: return@mapNotNull null,
                        fromProperty = fromProp,
                        toClipId = m["toClipId"] as? String
                            ?: return@mapNotNull null,
                        toProperty = toProp,
                    )
                } ?: emptyList(),
            audioLinks = (root["audioLinks"] as? List<*>)
                ?.mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    fun f(key: String, d: Float) =
                        (m[key] as? Number)?.toFloat() ?: d
                    AudioLink(
                        id = m["id"] as? String
                            ?: java.util.UUID.randomUUID().toString(),
                        audioClipId = m["audioClipId"] as? String
                            ?: return@mapNotNull null,
                        targetClipId = m["targetClipId"] as? String
                            ?: return@mapNotNull null,
                        targetProperty = runCatching {
                            AnimProperty.valueOf(m["targetProperty"] as? String ?: "")
                        }.getOrDefault(AnimProperty.SCALE),
                        band = runCatching {
                            AudioBand.valueOf(m["band"] as? String ?: "")
                        }.getOrDefault(AudioBand.BASS),
                        outputMin = f("outputMin", 0f),
                        outputMax = f("outputMax", 1f),
                        inputMin = f("inputMin", 0f),
                        inputMax = f("inputMax", 1f),
                    )
                } ?: emptyList(),
            beatMarkers = (root["beatMarkers"] as? List<*>)
                ?.mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    BeatMarker(
                        timeSec = (m["t"] as? Number)?.toFloat() ?: 0f,
                        strength = (m["s"] as? Number)?.toFloat() ?: 1f,
                    )
                } ?: emptyList(),
            camera = (root["camera"] as? Map<*, *>)?.let { m ->
                fun f(key: String, d: Float) =
                    (m[key] as? Number)?.toFloat() ?: d
                Camera3D(
                    x = f("x", 0f), y = f("y", 0f), z = f("z", -2.2f),
                    rotXDeg = f("rotX", 0f), rotYDeg = f("rotY", 0f),
                    focalLengthMm = f("focal", 35f),
                    dofEnabled = m["dof"] as? Boolean ?: false,
                    focusDistance = f("focus", 2.2f),
                    aperture = f("aperture", 2.8f),
                )
            } ?: Camera3D(),
            lights = (root["lights"] as? List<*>)
                ?.mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    fun f(key: String, d: Float) =
                        (m[key] as? Number)?.toFloat() ?: d
                    Light3D(
                        id = m["id"] as? String
                            ?: java.util.UUID.randomUUID().toString(),
                        name = m["name"] as? String ?: "Light",
                        type = runCatching {
                            LightType.valueOf(m["type"] as? String ?: "POINT")
                        }.getOrDefault(LightType.POINT),
                        x = f("x", 0.5f), y = f("y", -0.5f), z = f("z", -1f),
                        intensity = f("intensity", 1f),
                        colorArgb = (m["color"] as? Number)?.toLong()
                            ?: 0xFFFFFFFF,
                        coneAngleDeg = f("cone", 45f),
                        dirX = f("dirX", 0f), dirY = f("dirY", 0f),
                        dirZ = f("dirZ", 1f),
                        castsShadow = m["shadow"] as? Boolean ?: true,
                    )
                } ?: emptyList(),
        )
    }

    private fun presetJson(p: ProjectPreset): String = buildString {
        append("{")
        append("\"id\": ").append(quoted(p.id)).append(", ")
        append("\"name\": ").append(quoted(p.name)).append(", ")
        append("\"width\": ").append(p.width).append(", ")
        append("\"height\": ").append(p.height).append(", ")
        append("\"fps\": ").append(p.fps).append(", ")
        append("\"backgroundColorArgb\": ").append(p.backgroundColorArgb).append(", ")
        append("\"favorite\": ").append(p.favorite)
        append("}")
    }

    private fun clipJson(c: Clip): String = buildString {
        append("{")
        append("\"id\": ").append(quoted(c.id)).append(", ")
        append("\"kind\": ").append(quoted(c.kind.name)).append(", ")
        append("\"name\": ").append(quoted(c.name)).append(", ")
        append("\"uri\": ").append(c.uri?.let(::quoted) ?: "null").append(", ")
        append("\"trackIndex\": ").append(c.trackIndex).append(", ")
        append("\"startSec\": ").append(c.startSec).append(", ")
        append("\"durationSec\": ").append(c.durationSec).append(", ")
        append("\"sourceStartSec\": ").append(c.sourceStartSec).append(", ")
        append("\"colorArgb\": ").append(c.colorArgb).append(", ")
        append("\"text\": ").append(c.text?.let(::quoted) ?: "null").append(", ")
        append("\"opacity\": ").append(c.opacity).append(", ")
        append("\"scale\": ").append(c.scale).append(", ")
        append("\"rotationDeg\": ").append(c.rotationDeg).append(", ")
        append("\"volume\": ").append(c.volume).append(", ")
        append("\"posX\": ").append(c.posX).append(", ")
        append("\"posY\": ").append(c.posY).append(", ")
        append("\"posZ\": ").append(c.posZ).append(", ")
        append("\"tracks\": [")
        append(c.tracks.joinToString(", ") { trackJson(it) })
        append("], ")
        append("\"effects\": [")
        append(c.effects.joinToString(", ") { effectJson(it) })
        append("], ")
        append("\"parentId\": ").append(c.parentId?.let(::quoted) ?: "null").append(", ")
        append("\"compId\": ").append(c.compId?.let(::quoted) ?: "null").append(", ")
        append("\"matteType\": ").append(quoted(c.matteType.name)).append(", ")
        append("\"matteSourceId\": ")
            .append(c.matteSourceId?.let(::quoted) ?: "null").append(", ")
        append("\"mask\": ").append(maskJson(c.mask)).append(", ")
        append("\"expressions\": {")
        append(c.expressions.entries.joinToString(", ") {
            "${quoted(it.key)}: ${quoted(it.value)}"
        })
        append("}, ")
        append("\"is3D\": ").append(c.is3D).append(", ")
        append("\"rotX\": ").append(c.rotXDeg).append(", ")
        append("\"rotY\": ").append(c.rotYDeg).append(", ")
        append("\"extrude\": ").append(c.extrudeDepth).append(", ")
        append("\"material\": {")
        append("\"base\": ${c.material.baseColorArgb}, ")
        append("\"metallic\": ${c.material.metallic}, ")
        append("\"roughness\": ${c.material.roughness}, ")
        append("\"emissive\": ${c.material.emissiveArgb}}")
        append(", ")
        append("\"puppetPins\": [")
        append(c.puppetPins.joinToString(", ") { pin ->
            "{\"id\": ${quoted(pin.id)}, \"rx\": ${pin.restX}, " +
                "\"ry\": ${pin.restY}, \"x\": ${pin.x}, \"y\": ${pin.y}, " +
                "\"stiffness\": ${pin.stiffness}}"
        })
        append("], ")
        append("\"cornerPin\": [")
        append(c.cornerPin.joinToString(", "))
        append("]")
        append("}")
    }

    private fun trackJson(track: PropertyTrack): String = buildString {
        append("{\"property\": ").append(quoted(track.property.name))
        append(", \"keyframes\": [")
        append(track.keyframes.joinToString(", ") { key ->
            "{\"t\": ${key.timeSec}, \"v\": ${key.value}, " +
                "\"odx\": ${key.outHandleDx}, \"ody\": ${key.outHandleDy}, " +
                "\"idx\": ${key.inHandleDx}, \"idy\": ${key.inHandleDy}}"
        })
        append("]}")
    }

    private fun effectJson(effect: EffectInstance): String = buildString {
        append("{\"id\": ").append(quoted(effect.id))
        append(", \"type\": ").append(quoted(effect.type))
        append(", \"enabled\": ").append(effect.enabled)
        append(", \"stringParam\": ")
        append(effect.stringParam?.let(::quoted) ?: "null")
        append(", \"params\": {")
        append(effect.params.entries.joinToString(", ") {
            "${quoted(it.key)}: ${it.value}"
        })
        append("}}")
    }

    private fun trackFrom(m: Map<*, *>): PropertyTrack? {
        val property = runCatching {
            AnimProperty.valueOf(m["property"] as? String ?: return null)
        }.getOrNull() ?: return null
        val keys = (m["keyframes"] as? List<*>)?.mapNotNull { item ->
            val k = item as? Map<*, *> ?: return@mapNotNull null
            fun f(key: String, d: Float) = (k[key] as? Number)?.toFloat() ?: d
            Keyframe(
                timeSec = f("t", 0f), value = f("v", property.defaultValue),
                outHandleDx = f("odx", 0.33f), outHandleDy = f("ody", 0f),
                inHandleDx = f("idx", -0.33f), inHandleDy = f("idy", 0f),
            )
        } ?: emptyList()
        return PropertyTrack(property, keys)
    }

    private fun effectFrom(m: Map<*, *>): EffectInstance? {
        val type = m["type"] as? String ?: return null
        val params = (m["params"] as? Map<*, *>)?.entries?.mapNotNull { (k, v) ->
            val key = k as? String ?: return@mapNotNull null
            val value = (v as? Number)?.toFloat() ?: return@mapNotNull null
            key to value
        }?.toMap() ?: emptyMap()
        return EffectInstance(
            id = m["id"] as? String ?: java.util.UUID.randomUUID().toString(),
            type = type,
            enabled = m["enabled"] as? Boolean ?: true,
            params = params,
            stringParam = m["stringParam"] as? String,
        )
    }

    private fun vertexJson(v: MaskVertex): String =
        "{\"x\": ${v.x}, \"y\": ${v.y}, \"idx\": ${v.inDx}, \"idy\": ${v.inDy}, " +
            "\"odx\": ${v.outDx}, \"ody\": ${v.outDy}, \"f\": ${v.feather}}"

    private fun maskJson(mask: MaskPath): String = buildString {
        append("{\"expansion\": ").append(mask.expansion)
        append(", \"inverted\": ").append(mask.inverted)
        append(", \"vertices\": [")
        append(mask.vertices.joinToString(", ") { vertexJson(it) })
        append("], \"keyframes\": [")
        append(mask.keyframes.joinToString(", ") { key ->
            "{\"t\": ${key.timeSec}, \"vertices\": [" +
                key.vertices.joinToString(", ") { vertexJson(it) } + "]}"
        })
        append("]}")
    }

    private fun vertexFrom(m: Map<*, *>): MaskVertex {
        fun f(key: String, d: Float) = (m[key] as? Number)?.toFloat() ?: d
        return MaskVertex(
            x = f("x", 0f), y = f("y", 0f),
            inDx = f("idx", 0f), inDy = f("idy", 0f),
            outDx = f("odx", 0f), outDy = f("ody", 0f),
            feather = f("f", 0.1f),
        )
    }

    private fun maskFrom(m: Map<*, *>?): MaskPath {
        if (m == null) return MaskPath()
        return MaskPath(
            vertices = (m["vertices"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.let(::vertexFrom) }
                ?: emptyList(),
            expansion = (m["expansion"] as? Number)?.toFloat() ?: 0f,
            inverted = m["inverted"] as? Boolean ?: false,
            keyframes = (m["keyframes"] as? List<*>)
                ?.mapNotNull { item ->
                    val k = item as? Map<*, *> ?: return@mapNotNull null
                    MaskKeyframe(
                        timeSec = (k["t"] as? Number)?.toFloat() ?: 0f,
                        vertices = (k["vertices"] as? List<*>)
                            ?.mapNotNull { (it as? Map<*, *>)?.let(::vertexFrom) }
                            ?: emptyList(),
                    )
                } ?: emptyList(),
        )
    }

    private fun presetFrom(m: Map<*, *>): ProjectPreset? {
        val id = m["id"] as? String ?: return null
        fun int(key: String, d: Int) = (m[key] as? Number)?.toInt() ?: d
        return ProjectPreset(
            id = id,
            name = m["name"] as? String ?: id,
            width = int("width", 1920),
            height = int("height", 1080),
            fps = int("fps", 30),
            backgroundColorArgb = (m["backgroundColorArgb"] as? Number)?.toLong() ?: 0xFF000000,
            favorite = m["favorite"] as? Boolean ?: false,
        )
    }

    private fun clipFrom(m: Map<*, *>): Clip? {
        val id = m["id"] as? String ?: return null
        fun float(key: String, d: Float) = (m[key] as? Number)?.toFloat() ?: d
        val kind = runCatching {
            LayerKind.valueOf(m["kind"] as? String ?: "VIDEO")
        }.getOrDefault(LayerKind.VIDEO)
        return Clip(
            id = id,
            kind = kind,
            name = m["name"] as? String ?: "Clip",
            uri = m["uri"] as? String,
            trackIndex = (m["trackIndex"] as? Number)?.toInt() ?: 1,
            startSec = float("startSec", 0f),
            durationSec = float("durationSec", 5f),
            sourceStartSec = float("sourceStartSec", 0f),
            colorArgb = (m["colorArgb"] as? Number)?.toLong() ?: 0xFF2E5E8C,
            text = m["text"] as? String,
            opacity = float("opacity", 1f),
            scale = float("scale", 1f),
            rotationDeg = float("rotationDeg", 0f),
            volume = float("volume", 1f),
            posX = float("posX", 0f),
            posY = float("posY", 0f),
            posZ = float("posZ", 0f),
            tracks = (m["tracks"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.let(::trackFrom) }
                ?: emptyList(),
            effects = (m["effects"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.let(::effectFrom) }
                ?: emptyList(),
            parentId = m["parentId"] as? String,
            compId = m["compId"] as? String,
            matteType = runCatching {
                MatteType.valueOf(m["matteType"] as? String ?: "NONE")
            }.getOrDefault(MatteType.NONE),
            matteSourceId = m["matteSourceId"] as? String,
            mask = maskFrom(m["mask"] as? Map<*, *>),
            expressions = (m["expressions"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val key = k as? String ?: return@mapNotNull null
                    val value = v as? String ?: return@mapNotNull null
                    key to value
                }?.toMap() ?: emptyMap(),
            is3D = m["is3D"] as? Boolean ?: false,
            rotXDeg = (m["rotX"] as? Number)?.toFloat() ?: 0f,
            rotYDeg = (m["rotY"] as? Number)?.toFloat() ?: 0f,
            extrudeDepth = (m["extrude"] as? Number)?.toFloat() ?: 0f,
            material = (m["material"] as? Map<*, *>)?.let { mat ->
                PbrMaterial(
                    baseColorArgb = (mat["base"] as? Number)?.toLong()
                        ?: 0xFF4CC9F0,
                    metallic = (mat["metallic"] as? Number)?.toFloat() ?: 0.1f,
                    roughness = (mat["roughness"] as? Number)?.toFloat()
                        ?: 0.4f,
                    emissiveArgb = (mat["emissive"] as? Number)?.toLong()
                        ?: 0xFF000000,
                )
            } ?: PbrMaterial(),
            puppetPins = (m["puppetPins"] as? List<*>)
                ?.mapNotNull { item ->
                    val pin = item as? Map<*, *> ?: return@mapNotNull null
                    fun f(key: String, d: Float) =
                        (pin[key] as? Number)?.toFloat() ?: d
                    PuppetPin(
                        id = pin["id"] as? String
                            ?: java.util.UUID.randomUUID().toString(),
                        restX = f("rx", 0.5f), restY = f("ry", 0.5f),
                        x = f("x", 0.5f), y = f("y", 0.5f),
                        stiffness = f("stiffness", 1f),
                    )
                } ?: emptyList(),
            cornerPin = (m["cornerPin"] as? List<*>)
                ?.mapNotNull { (it as? Number)?.toFloat() }
                ?: emptyList(),
        )
    }

    private fun StringBuilder.field(key: String, value: Any) {
        append("  ").append(quoted(key)).append(": ")
        append(if (value is String) quoted(value) else value.toString())
    }

    private fun quoted(s: String): String = buildString {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }
}

/** Minimal JSON parser: objects, arrays, strings, numbers, booleans, null. */
internal class JsonParser(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        val value = readValue()
        skipWhitespace()
        return value
    }

    private fun readValue(): Any? {
        skipWhitespace()
        if (pos >= text.length) return null
        return when (text[pos]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> { expect("true"); true }
            'f' -> { expect("false"); false }
            'n' -> { expect("null"); null }
            else -> readNumber()
        }
    }

    private fun readObject(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        pos++ // {
        skipWhitespace()
        if (peek() == '}') { pos++; return map }
        while (true) {
            skipWhitespace()
            val key = readString()
            skipWhitespace()
            if (peek() == ':') pos++
            map[key] = readValue()
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                '}' -> { pos++; return map }
                else -> return map
            }
        }
    }

    private fun readArray(): List<Any?> {
        val list = ArrayList<Any?>()
        pos++ // [
        skipWhitespace()
        if (peek() == ']') { pos++; return list }
        while (true) {
            list.add(readValue())
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                ']' -> { pos++; return list }
                else -> return list
            }
        }
    }

    private fun readString(): String {
        val sb = StringBuilder()
        pos++ // opening quote
        while (pos < text.length) {
            val ch = text[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= text.length) break
                    when (val esc = text[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            val hex = text.substring(pos, (pos + 4).coerceAtMost(text.length))
                            sb.append(hex.toIntOrNull(16)?.toChar() ?: '?')
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun readNumber(): Number {
        val start = pos
        while (pos < text.length && text[pos] in "-+0123456789.eE") pos++
        val raw = text.substring(start, pos)
        return raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: 0
    }

    private fun expect(literal: String) {
        if (text.startsWith(literal, pos)) pos += literal.length
    }

    private fun peek(): Char = if (pos < text.length) text[pos] else '\u0000'
    private fun skipWhitespace() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }
}
