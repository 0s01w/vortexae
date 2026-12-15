package com.vortexae.editor.importer

import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.BuiltInPresets
import com.vortexae.editor.model.Camera3D
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.Composition
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.Keyframe
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.Light3D
import com.vortexae.editor.model.LightType
import com.vortexae.editor.model.MaskPath
import com.vortexae.editor.model.MaskVertex
import com.vortexae.editor.model.ProjectPreset
import com.vortexae.editor.model.PropertyTrack
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** Import compatibility report shown after any import. */
data class ImportReport(
    val sourceName: String,
    val nativeItems: List<String> = emptyList(),
    val mappedEffects: List<String> = emptyList(),
    val unsupported: List<String> = emptyList(),
    val missingMedia: List<String> = emptyList(),
    val relinkedMedia: List<String> = emptyList(),
) {
    val summary: String
        get() = "${nativeItems.size} native • ${mappedEffects.size} GLSL-mapped" +
            " • ${unsupported.size} unsupported • ${missingMedia.size} missing media"
}

data class ImportResult(
    val project: EditorProject,
    val report: ImportReport,
)

/**
 * Universal local importer: Alight Motion .xml, After Effects .aepx (XML),
 * partial .aep/.ffx RIFX binary, and AE Collect Files .zip with media
 * relink. Everything parses on-device; no server.
 */
object ProjectImporter {

    // ---------- shared helpers ----------

    private fun parseXml(bytes: ByteArray): Element? = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            // XXE hardening: no external entities, ever.
            runCatching {
                setFeature(
                    "http://apache.org/xml/features/disallow-doctype-decl", true,
                )
            }
            runCatching {
                setFeature(
                    "http://xml.org/sax/features/external-general-entities",
                    false,
                )
            }
            runCatching {
                setFeature(
                    "http://xml.org/sax/features/external-parameter-entities",
                    false,
                )
            }
            isExpandEntityReferences = false
        }
        factory.newDocumentBuilder()
            .parse(ByteArrayInputStream(bytes)).documentElement
    }.getOrNull()

    private fun Element.children(tag: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType == Node.ELEMENT_NODE &&
                (node as Element).tagName == tag
            ) out.add(node)
        }
        return out
    }

    private fun Element.descendants(tag: String): List<Element> {
        val list = getElementsByTagName(tag)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private fun Element.attr(name: String): String? =
        if (hasAttribute(name)) getAttribute(name) else null

    private fun Element.floatAttr(name: String, default: Float = 0f): Float =
        attr(name)?.toFloatOrNull() ?: default

    private fun presetFor(width: Int, height: Int, fps: Int): ProjectPreset {
        val match = BuiltInPresets.ALL.firstOrNull {
            it.width == width && it.height == height
        }
        return match?.copy(fps = fps.coerceIn(1, 120))
            ?: ProjectPreset(
                id = "imported_${width}x$height",
                name = "Imported ${width}×$height",
                width = width.coerceAtLeast(16),
                height = height.coerceAtLeast(16),
                fps = fps.coerceIn(1, 120),
                backgroundColorArgb = 0xFF000000,
            )
    }

    private fun newProject(
        name: String,
        preset: ProjectPreset,
        clips: List<Clip>,
        compositions: List<Composition> = emptyList(),
        camera: Camera3D = Camera3D(),
        lights: List<Light3D> = emptyList(),
    ): EditorProject {
        val now = System.currentTimeMillis()
        return EditorProject(
            name = name,
            preset = preset,
            createdAtMs = now,
            modifiedAtMs = now,
            clips = clips,
            compositions = compositions,
            camera = camera,
            lights = lights,
        )
    }

    // ---------- Alight Motion .xml ----------

    /**
     * Alight Motion project XML: <scene> with <shape>/<text>/<image>/
     * <video>/<audio>/<embedScene> layers, <transform>, keyframed
     * properties with cubic-bezier curves, and <effect> entries.
     * Times are milliseconds.
     */
    fun importAlightXml(bytes: ByteArray, fileName: String): ImportResult? {
        val root = parseXml(bytes) ?: return null
        val scene = if (root.tagName == "scene") root
        else root.descendants("scene").firstOrNull() ?: root
        val width = scene.floatAttr("width", 1920f).toInt()
        val height = scene.floatAttr("height", 1080f).toInt()
        val fps = scene.floatAttr("fps", 30f).toInt()
        val native = ArrayList<String>()
        val mapped = ArrayList<String>()
        val unsupported = ArrayList<String>()
        val missing = ArrayList<String>()
        val clips = ArrayList<Clip>()
        var track = 10

        fun parseKeyframes(
            element: Element,
            property: AnimProperty,
            scale: Float,
            offset: Float = 0f,
        ): PropertyTrack? {
            val keys = element.children("keyframe").ifEmpty {
                element.descendants("keyframe")
            }
            if (keys.isEmpty()) return null
            val keyframes = keys.map { key ->
                val timeMs = key.floatAttr("t", key.floatAttr("time", 0f))
                val value = key.floatAttr("v", key.floatAttr("value", 0f))
                // Cubic bezier easing handles when present.
                val easing = key.attr("easing") ?: key.attr("curve")
                val handles = easing?.split(",")
                    ?.mapNotNull { it.trim().toFloatOrNull() }
                Keyframe(
                    timeSec = timeMs / 1000f,
                    value = value * scale + offset,
                    outHandleDx = handles?.getOrNull(0) ?: 0.33f,
                    outHandleDy = handles?.getOrNull(1) ?: 0f,
                    inHandleDx = handles?.getOrNull(2)?.let { it - 1f } ?: -0.33f,
                    inHandleDy = handles?.getOrNull(3)?.let { it - 1f } ?: 0f,
                )
            }
            return PropertyTrack(property, keyframes)
        }

        fun layerClip(element: Element, kind: LayerKind): Clip {
            val name = element.attr("label") ?: element.attr("name")
                ?: kind.name.lowercase()
            val startMs = element.floatAttr("startTime", 0f)
            val endMs = element.floatAttr(
                "endTime", startMs + element.floatAttr("duration", 5000f),
            )
            val transform = element.children("transform").firstOrNull()
            fun transformValue(tag: String, attrName: String): Element? =
                transform?.children(tag)?.firstOrNull()
                    ?: element.children(tag).firstOrNull()
            val location = transformValue("location", "value")
            val locX = location?.floatAttr("x", width / 2f) ?: width / 2f
            val locY = location?.floatAttr("y", height / 2f) ?: height / 2f
            val scaleElement = transformValue("scale", "value")
            val scaleValue = scaleElement?.let {
                it.floatAttr("x", it.floatAttr("value", 1f))
            } ?: 1f
            val rotation = transformValue("rotation", "value")
                ?.floatAttr("value", 0f) ?: 0f
            val opacity = element.children("opacity").firstOrNull()
                ?.floatAttr("value", 1f) ?: 1f

            val tracks = ArrayList<PropertyTrack>()
            location?.let { loc ->
                parseKeyframes(loc, AnimProperty.POS_X, 1f / width, -0.5f)
                    ?.let { tracks.add(it) }
            }
            scaleElement?.let {
                parseKeyframes(it, AnimProperty.SCALE, 1f)?.let { t -> tracks.add(t) }
            }
            transformValue("rotation", "value")?.let {
                parseKeyframes(it, AnimProperty.ROTATION, 1f)
                    ?.let { t -> tracks.add(t) }
            }
            element.children("opacity").firstOrNull()?.let {
                parseKeyframes(it, AnimProperty.OPACITY, 1f)
                    ?.let { t -> tracks.add(t) }
            }

            val effects = ArrayList<com.vortexae.editor.model.EffectInstance>()
            for (effectElement in element.descendants("effect")) {
                val effectName = effectElement.attr("id")
                    ?: effectElement.attr("name") ?: continue
                val params = HashMap<String, Float>()
                for (param in effectElement.descendants("property")) {
                    val paramName = param.attr("name") ?: continue
                    param.floatAttr("value", Float.NaN)
                        .takeIf { !it.isNaN() }
                        ?.let { params[paramName] = it }
                }
                val result = EffectMapping.mapEffect(effectName, params)
                if (result.instance != null) {
                    effects.add(result.instance)
                    mapped.add("$effectName → ${result.instance.type}")
                } else {
                    unsupported.add(effectName)
                }
            }

            val uri = element.attr("uri") ?: element.attr("src")
                ?: element.attr("file")
            if ((kind == LayerKind.VIDEO || kind == LayerKind.IMAGE ||
                    kind == LayerKind.AUDIO) && uri == null
            ) {
                missing.add(name)
            }
            native.add("${kind.name.lowercase()} layer '$name'")
            return Clip(
                kind = kind,
                name = name,
                uri = uri,
                text = element.attr("text")
                    ?: element.children("text").firstOrNull()?.textContent,
                trackIndex = track--,
                startSec = startMs / 1000f,
                durationSec = ((endMs - startMs) / 1000f).coerceAtLeast(0.1f),
                posX = locX / width - 0.5f,
                posY = locY / height - 0.5f,
                scale = scaleValue,
                rotationDeg = rotation,
                opacity = opacity.coerceIn(0f, 1f),
                colorArgb = when (kind) {
                    LayerKind.VIDEO -> 0xFF2E5E8C
                    LayerKind.IMAGE -> 0xFF5B4A8A
                    LayerKind.AUDIO -> 0xFF2E7D5B
                    else -> 0xFF8A6D2E
                },
                tracks = tracks,
                effects = effects,
            )
        }

        val layerTags = mapOf(
            "video" to LayerKind.VIDEO,
            "image" to LayerKind.IMAGE,
            "audio" to LayerKind.AUDIO,
            "text" to LayerKind.TEXT,
            "shape" to LayerKind.TEXT,
            "embedScene" to LayerKind.PRECOMP,
            "null" to LayerKind.NULL,
            "adjustment" to LayerKind.ADJUSTMENT,
        )
        for ((tag, kind) in layerTags) {
            for (element in scene.children(tag)) {
                clips.add(layerClip(element, kind))
            }
        }
        if (clips.isEmpty()) {
            // Fallback: any descendant layer-ish element.
            for ((tag, kind) in layerTags) {
                for (element in scene.descendants(tag)) {
                    clips.add(layerClip(element, kind))
                }
            }
        }
        val projectName = scene.attr("title") ?: scene.attr("name")
            ?: fileName.removeSuffix(".xml")
        return ImportResult(
            newProject(projectName, presetFor(width, height, fps), clips),
            ImportReport(
                sourceName = fileName,
                nativeItems = native,
                mappedEffects = mapped,
                unsupported = unsupported.distinct(),
                missingMedia = missing.distinct(),
            ),
        )
    }

    // ---------- After Effects .aepx (XML) ----------

    /**
     * AEPX is AE's XML project format. We extract comps, layers (footage/
     * text/solid/camera/light/null/adjustment), transforms, keyframes,
     * masks, expressions and effect parameters.
     */
    fun importAepx(bytes: ByteArray, fileName: String): ImportResult? {
        val root = parseXml(bytes) ?: return null
        val native = ArrayList<String>()
        val mapped = ArrayList<String>()
        val unsupported = ArrayList<String>()
        val missing = ArrayList<String>()
        val compositions = ArrayList<Composition>()
        var mainClips = ArrayList<Clip>()
        var mainPreset = presetFor(1920, 1080, 30)
        var camera = Camera3D()
        val lights = ArrayList<Light3D>()

        val comps = root.descendants("comp").ifEmpty {
            root.descendants("composition")
        }.ifEmpty { listOf(root) }

        for ((compIndex, comp) in comps.withIndex()) {
            val compName = comp.attr("name") ?: "Comp ${compIndex + 1}"
            val width = comp.floatAttr("width", 1920f).toInt()
            val height = comp.floatAttr("height", 1080f).toInt()
            val fps = comp.floatAttr("frameRate", comp.floatAttr("fps", 30f))
                .toInt()
            if (compIndex == 0) mainPreset = presetFor(width, height, fps)
            val clips = ArrayList<Clip>()
            var track = 20
            val layerElements = comp.descendants("layer")
            for (layer in layerElements) {
                val name = layer.attr("name") ?: "Layer"
                val type = (layer.attr("type") ?: "").lowercase()
                val start = layer.floatAttr("startTime", layer.floatAttr("inPoint", 0f))
                val duration = layer.floatAttr(
                    "duration",
                    (layer.floatAttr("outPoint", start + 5f) - start),
                ).coerceAtLeast(0.1f)
                when {
                    type.contains("camera") -> {
                        camera = Camera3D(
                            x = layer.floatAttr("posX", 0f) / width - 0.5f,
                            y = layer.floatAttr("posY", 0f) / height - 0.5f,
                            focalLengthMm = layer.floatAttr("focalLength", 35f),
                            dofEnabled = layer.attr("depthOfField") == "true",
                            focusDistance = layer.floatAttr("focusDistance", 2.2f),
                            aperture = layer.floatAttr("aperture", 2.8f),
                        )
                        native.add("camera '$name'")
                        continue
                    }
                    type.contains("light") -> {
                        lights.add(
                            Light3D(
                                name = name,
                                type = when {
                                    type.contains("spot") -> LightType.SPOT
                                    type.contains("ambient") -> LightType.AMBIENT
                                    else -> LightType.POINT
                                },
                                x = layer.floatAttr("posX", width / 2f) / width - 0.5f,
                                y = layer.floatAttr("posY", 0f) / height - 0.5f,
                                intensity = layer.floatAttr("intensity", 100f) / 100f,
                                coneAngleDeg = layer.floatAttr("coneAngle", 45f),
                            )
                        )
                        native.add("light '$name'")
                        continue
                    }
                }
                val kind = when {
                    type.contains("audio") -> LayerKind.AUDIO
                    type.contains("text") -> LayerKind.TEXT
                    type.contains("null") -> LayerKind.NULL
                    type.contains("adjustment") -> LayerKind.ADJUSTMENT
                    type.contains("precomp") || type.contains("comp") ->
                        LayerKind.PRECOMP
                    type.contains("image") || type.contains("still") ->
                        LayerKind.IMAGE
                    else -> LayerKind.VIDEO
                }
                // Transform + keyframes + expressions
                val tracks = ArrayList<PropertyTrack>()
                val expressions = HashMap<String, String>()
                var posX = 0f; var posY = 0f; var posZ = 0f
                var scale = 1f; var rotation = 0f; var opacity = 1f
                var rotX = 0f; var rotY = 0f
                for (property in layer.descendants("property")) {
                    val propName = (property.attr("name") ?: "").lowercase()
                    val value = property.floatAttr("value", Float.NaN)
                    val expression = property.children("expression")
                        .firstOrNull()?.textContent?.trim()
                        ?: property.attr("expression")
                    val animProperty = when {
                        propName.contains("position x") ||
                            propName == "positionx" -> AnimProperty.POS_X
                        propName.contains("position y") ||
                            propName == "positiony" -> AnimProperty.POS_Y
                        propName.contains("position z") ||
                            propName == "positionz" -> AnimProperty.POS_Z
                        propName.contains("scale") -> AnimProperty.SCALE
                        propName.contains("rotation") ||
                            propName.contains("orientation") ->
                            AnimProperty.ROTATION
                        propName.contains("opacity") -> AnimProperty.OPACITY
                        else -> null
                    }
                    if (!value.isNaN()) {
                        when {
                            propName.contains("position x") ->
                                posX = value / width - 0.5f
                            propName.contains("position y") ->
                                posY = value / height - 0.5f
                            propName.contains("position z") -> posZ = value / 1000f
                            propName.contains("scale") -> scale = value / 100f
                            propName == "x rotation" -> rotX = value
                            propName == "y rotation" -> rotY = value
                            propName.contains("rotation") -> rotation = value
                            propName.contains("opacity") ->
                                opacity = (value / 100f).coerceIn(0f, 1f)
                        }
                    }
                    val keyElements = property.descendants("keyframe")
                    if (animProperty != null && keyElements.isNotEmpty()) {
                        val valueScale = when (animProperty) {
                            AnimProperty.POS_X -> 1f / width
                            AnimProperty.POS_Y -> 1f / height
                            AnimProperty.SCALE, AnimProperty.OPACITY -> 0.01f
                            else -> 1f
                        }
                        val offset = when (animProperty) {
                            AnimProperty.POS_X, AnimProperty.POS_Y -> -0.5f
                            else -> 0f
                        }
                        tracks.add(
                            PropertyTrack(
                                animProperty,
                                keyElements.map { key ->
                                    Keyframe(
                                        timeSec = key.floatAttr("time", 0f),
                                        value = key.floatAttr("value", 0f) *
                                            valueScale + offset,
                                    )
                                },
                            )
                        )
                    }
                    if (animProperty != null && !expression.isNullOrBlank()) {
                        expressions[animProperty.name] = expression
                        native.add("expression on '$name'.${animProperty.label}")
                    }
                }
                // Masks
                var mask = MaskPath()
                val maskElement = layer.descendants("mask").firstOrNull()
                if (maskElement != null) {
                    val vertices = maskElement.descendants("vertex").map { vertex ->
                        MaskVertex(
                            x = vertex.floatAttr("x", 0f) / width,
                            y = vertex.floatAttr("y", 0f) / height,
                            feather = (vertex.floatAttr("feather", 10f) / 100f)
                                .coerceIn(0f, 1f),
                        )
                    }
                    if (vertices.size >= 3) {
                        mask = MaskPath(
                            vertices = vertices,
                            expansion = maskElement.floatAttr("expansion", 0f) / 100f,
                            inverted = maskElement.attr("inverted") == "true",
                        )
                        native.add("mask on '$name' (${vertices.size} points)")
                    }
                }
                // Effects
                val effects = ArrayList<com.vortexae.editor.model.EffectInstance>()
                for (effectElement in layer.descendants("effect")) {
                    val effectName = effectElement.attr("name")
                        ?: effectElement.attr("matchName") ?: continue
                    val params = HashMap<String, Float>()
                    for (param in effectElement.descendants("property")) {
                        val paramName = param.attr("name") ?: continue
                        param.floatAttr("value", Float.NaN)
                            .takeIf { !it.isNaN() }
                            ?.let { params[paramName] = it }
                    }
                    val result = EffectMapping.mapEffect(effectName, params)
                    if (result.instance != null) {
                        effects.add(result.instance)
                        mapped.add("$effectName → ${result.instance.type}")
                    } else {
                        unsupported.add(effectName)
                    }
                }
                val filePath = layer.attr("file") ?: layer.attr("path")
                    ?: layer.descendants("footage").firstOrNull()?.attr("path")
                if ((kind == LayerKind.VIDEO || kind == LayerKind.IMAGE ||
                        kind == LayerKind.AUDIO) && filePath == null
                ) {
                    missing.add(name)
                }
                native.add("${kind.name.lowercase()} layer '$name'")
                clips.add(
                    Clip(
                        kind = kind,
                        name = name,
                        uri = filePath,
                        text = layer.attr("text"),
                        trackIndex = track--,
                        startSec = start,
                        durationSec = duration,
                        posX = posX, posY = posY, posZ = posZ,
                        scale = scale, rotationDeg = rotation,
                        opacity = opacity,
                        colorArgb = 0xFF2E5E8C,
                        tracks = tracks,
                        effects = effects,
                        mask = mask,
                        expressions = expressions,
                        is3D = layer.attr("threeD") == "true" ||
                            rotX != 0f || rotY != 0f,
                        rotXDeg = rotX,
                        rotYDeg = rotY,
                    )
                )
            }
            if (compIndex == 0) {
                mainClips = clips
                native.add("comp '$compName' (${clips.size} layers)")
            } else {
                compositions.add(Composition(name = compName, clips = clips))
                native.add("pre-comp '$compName' (${clips.size} layers)")
            }
        }
        return ImportResult(
            newProject(
                fileName.removeSuffix(".aepx"), mainPreset, mainClips,
                compositions, camera, lights,
            ),
            ImportReport(
                sourceName = fileName,
                nativeItems = native,
                mappedEffects = mapped,
                unsupported = unsupported.distinct(),
                missingMedia = missing.distinct(),
            ),
        )
    }

    // ---------- .aep / .ffx RIFX partial parser ----------

    data class RifxChunk(
        val id: String,
        val offset: Int,
        val size: Int,
        val children: List<RifxChunk> = emptyList(),
    )

    /** Parse RIFF/RIFX chunk tree (big-endian sizes for RIFX). */
    fun parseRifx(bytes: ByteArray): List<RifxChunk> {
        if (bytes.size < 12) return emptyList()
        val magic = bytes.decodeToString(0, 4)
        if (magic != "RIFX" && magic != "RIFF") return emptyList()
        val bigEndian = magic == "RIFX"
        fun readInt(offset: Int): Int {
            if (offset + 4 > bytes.size) return 0
            return if (bigEndian) {
                ((bytes[offset].toInt() and 0xFF) shl 24) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 3].toInt() and 0xFF)
            } else {
                (bytes[offset].toInt() and 0xFF) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 3].toInt() and 0xFF) shl 24)
            }
        }
        fun parseRange(start: Int, end: Int, depth: Int): List<RifxChunk> {
            val chunks = ArrayList<RifxChunk>()
            var offset = start
            while (offset + 8 <= end && depth < 12) {
                val id = bytes.decodeToString(offset, offset + 4)
                val size = readInt(offset + 4)
                if (size < 0 || offset + 8 + size > bytes.size + 8) break
                val dataStart = offset + 8
                val dataEnd = minOf(bytes.size, dataStart + size)
                val children = if (id == "LIST" && dataStart + 4 <= dataEnd) {
                    parseRange(dataStart + 4, dataEnd, depth + 1)
                } else emptyList()
                chunks.add(RifxChunk(id, offset, size, children))
                offset = dataStart + size + (size % 2)
            }
            return chunks
        }
        val formSize = readInt(4)
        return parseRange(12, minOf(bytes.size, 8 + formSize), 0)
    }

    /** Extract printable strings (UTF-8 + UTF-16BE) from binary data. */
    fun extractStrings(bytes: ByteArray, minLength: Int = 4): List<String> {
        val strings = LinkedHashSet<String>()
        var current = StringBuilder()
        for (byte in bytes) {
            val char = byte.toInt() and 0xFF
            if (char in 32..126) {
                current.append(char.toChar())
            } else {
                if (current.length >= minLength) strings.add(current.toString())
                current = StringBuilder()
            }
        }
        if (current.length >= minLength) strings.add(current.toString())
        // UTF-16BE strings (AE stores names this way in places).
        current = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            if (bytes[i].toInt() == 0 && (bytes[i + 1].toInt() and 0xFF) in 32..126) {
                current.append((bytes[i + 1].toInt() and 0xFF).toChar())
                i += 2
            } else {
                if (current.length >= minLength) strings.add(current.toString())
                current = StringBuilder()
                i++
            }
        }
        if (current.length >= minLength) strings.add(current.toString())
        return strings.toList()
    }

    /**
     * Partial .aep/.ffx import: walk RIFX chunks, recover comp/layer/effect
     * names and media file references from strings, map known effects.
     * Full binary keyframe decoding is not attempted — the report says so.
     */
    fun importRifx(bytes: ByteArray, fileName: String): ImportResult? {
        val chunks = parseRifx(bytes)
        if (chunks.isEmpty()) return null
        val strings = extractStrings(bytes)
        val native = ArrayList<String>()
        val mapped = ArrayList<String>()
        val unsupported = ArrayList<String>()
        val missing = ArrayList<String>()
        val clips = ArrayList<Clip>()
        var track = 20

        fun countChunks(list: List<RifxChunk>): Int =
            list.size + list.sumOf { countChunks(it.children) }
        native.add("RIFX structure: ${countChunks(chunks)} chunks")

        val mediaExtensions = listOf(
            ".mp4", ".mov", ".avi", ".mkv", ".png", ".jpg", ".jpeg",
            ".wav", ".mp3", ".aac", ".psd", ".ai",
        )
        // Filenames may be glued to adjacent chunk ids in binary strings,
        // so scan for filename patterns inside each extracted string.
        val mediaPattern = Regex(
            "[A-Za-z0-9_][A-Za-z0-9_ .()\\-]*\\." +
                "(mp4|mov|avi|mkv|png|jpg|jpeg|wav|mp3|aac|psd|ai)",
            RegexOption.IGNORE_CASE,
        )
        val mediaFiles = strings.flatMap { candidate ->
            mediaPattern.findAll(candidate).map { it.value.trim() }
        }.filter { it.length < 260 }.distinct()
        for (media in mediaFiles) {
            val lower = media.lowercase()
            val kind = when {
                lower.endsWith(".wav") || lower.endsWith(".mp3") ||
                    lower.endsWith(".aac") -> LayerKind.AUDIO
                lower.endsWith(".png") || lower.endsWith(".jpg") ||
                    lower.endsWith(".jpeg") || lower.endsWith(".psd") ->
                    LayerKind.IMAGE
                else -> LayerKind.VIDEO
            }
            val baseName = media.substringAfterLast('/').substringAfterLast('\\')
            clips.add(
                Clip(
                    kind = kind,
                    name = baseName,
                    uri = media,
                    trackIndex = track--,
                    startSec = 0f,
                    durationSec = 5f,
                    colorArgb = 0xFF2E5E8C,
                )
            )
            missing.add(baseName)
            native.add("footage reference '$baseName'")
        }

        // Effect match names look like ADBE... / S_... / BCC...
        val effectCandidates = strings.filter { candidate ->
            candidate.startsWith("ADBE") || candidate.startsWith("S_") ||
                candidate.startsWith("BCC") || candidate.contains("Glow") ||
                candidate.contains("Blur")
        }.distinct()
        for (candidate in effectCandidates) {
            val cleaned = candidate.removePrefix("ADBE").trim()
            val result = EffectMapping.mapEffect(cleaned)
            if (result.instance != null) {
                mapped.add("$candidate → ${result.instance.type}")
                clips.firstOrNull()?.let { first ->
                    clips[0] = first.copy(effects = first.effects + result.instance)
                }
            } else if (cleaned.length > 3) {
                unsupported.add(candidate)
            }
        }
        if (clips.isEmpty()) {
            clips.add(
                Clip(
                    kind = LayerKind.TEXT,
                    name = "Imported (partial)",
                    text = fileName,
                    trackIndex = 1,
                    startSec = 0f,
                    durationSec = 5f,
                    colorArgb = 0xFF8A6D2E,
                )
            )
        }
        unsupported.add(
            "Binary keyframes/expressions: partial parse only — " +
                ".aepx export se full import milega"
        )
        return ImportResult(
            newProject(
                fileName.substringBeforeLast('.'),
                presetFor(1920, 1080, 30), clips,
            ),
            ImportReport(
                sourceName = fileName,
                nativeItems = native,
                mappedEffects = mapped,
                unsupported = unsupported.distinct(),
                missingMedia = missing.distinct(),
            ),
        )
    }

    // ---------- Collect Files .zip + media relink ----------

    data class ZipEntryInfo(val path: String, val size: Long)

    fun listZipEntries(bytes: ByteArray): List<ZipEntryInfo> {
        val entries = ArrayList<ZipEntryInfo>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries.add(ZipEntryInfo(entry.name, entry.size))
                }
                entry = zip.nextEntry
            }
        }
        return entries
    }

    /**
     * Resolve missing media against available file paths: exact basename
     * match first, then case-insensitive, then stem match (name without
     * extension). Returns missing -> resolved path (or null).
     */
    fun resolveRelink(
        missingMedia: List<String>,
        availablePaths: List<String>,
    ): Map<String, String?> {
        fun basename(path: String): String =
            path.substringAfterLast('/').substringAfterLast('\\')
        fun stem(path: String): String =
            basename(path).substringBeforeLast('.')
        return missingMedia.associateWith { missing ->
            val missingBase = basename(missing)
            availablePaths.firstOrNull { basename(it) == missingBase }
                ?: availablePaths.firstOrNull {
                    basename(it).equals(missingBase, ignoreCase = true)
                }
                ?: availablePaths.firstOrNull {
                    stem(it).equals(stem(missing), ignoreCase = true)
                }
        }
    }

    /**
     * Import an AE Collect Files zip: extract project file (.aepx/.aep/
     * .xml) + footage into [extractDir], import the project, auto-relink
     * footage by filename. Remaining missing media reported for the
     * 1-tap gallery picker.
     */
    fun importCollectZip(
        bytes: ByteArray,
        fileName: String,
        extractDir: File,
    ): ImportResult? {
        extractDir.mkdirs()
        var projectBytes: ByteArray? = null
        var projectEntryName: String? = null
        val extractedPaths = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val safeName = entry.name
                        .replace("\\", "/")
                        .split("/")
                        .filter { it.isNotBlank() && it != ".." }
                        .joinToString("/")
                    val data = zip.readBytes()
                    val lower = safeName.lowercase()
                    if (lower.endsWith(".aepx") || lower.endsWith(".aep") ||
                        lower.endsWith(".xml")
                    ) {
                        if (projectBytes == null) {
                            projectBytes = data
                            projectEntryName = safeName
                        }
                    } else {
                        val target = File(extractDir, safeName)
                        target.parentFile?.mkdirs()
                        // Zip-slip guard.
                        if (target.canonicalPath.startsWith(
                                extractDir.canonicalPath
                            )
                        ) {
                            target.writeBytes(data)
                            extractedPaths.add(target.absolutePath)
                        }
                    }
                }
                entry = zip.nextEntry
            }
        }
        val innerBytes = projectBytes ?: return null
        val innerName = projectEntryName ?: "project.aepx"
        val inner = when {
            innerName.endsWith(".aepx", ignoreCase = true) ->
                importAepx(innerBytes, innerName)
            innerName.endsWith(".xml", ignoreCase = true) ->
                importAlightXml(innerBytes, innerName)
            else -> importRifx(innerBytes, innerName)
        } ?: return null

        // Auto-relink: match clip footage references to extracted files.
        val relinked = ArrayList<String>()
        val stillMissing = ArrayList<String>()
        val resolved = resolveRelink(
            inner.project.clips.mapNotNull { it.uri } +
                inner.report.missingMedia,
            extractedPaths,
        )
        val relinkedClips = inner.project.clips.map { clip ->
            val reference = clip.uri
            val match = reference?.let { resolved[it] }
                ?: resolved[clip.name]
            if (match != null) {
                relinked.add("${clip.name} → ${File(match).name}")
                clip.copy(uri = "file://$match")
            } else {
                if (clip.kind == LayerKind.VIDEO ||
                    clip.kind == LayerKind.IMAGE ||
                    clip.kind == LayerKind.AUDIO
                ) stillMissing.add(clip.name)
                clip
            }
        }
        return ImportResult(
            inner.project.copy(clips = relinkedClips),
            inner.report.copy(
                sourceName = fileName,
                missingMedia = stillMissing.distinct(),
                relinkedMedia = relinked.distinct(),
                nativeItems = inner.report.nativeItems +
                    "Collect Files zip: ${extractedPaths.size} footage files extracted",
            ),
        )
    }

    /** Dispatch by extension. */
    fun importFile(
        bytes: ByteArray,
        fileName: String,
        extractDir: File,
    ): ImportResult? {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".zip") -> importCollectZip(bytes, fileName, extractDir)
            lower.endsWith(".aepx") -> importAepx(bytes, fileName)
            lower.endsWith(".aep") || lower.endsWith(".ffx") ->
                importRifx(bytes, fileName)
            lower.endsWith(".xml") -> {
                // Alight scene XML vs AEPX: sniff root content.
                val head = bytes.decodeToString(
                    0, minOf(bytes.size, 4096),
                )
                if (head.contains("<scene") || head.contains("alight")) {
                    importAlightXml(bytes, fileName)
                } else {
                    importAepx(bytes, fileName)
                        ?: importAlightXml(bytes, fileName)
                }
            }
            else -> null
        }
    }
}
