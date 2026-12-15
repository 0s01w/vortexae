package com.vortexae.editor.importer

import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EffectInstance
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.LayerPreset
import com.vortexae.editor.model.BuiltInPresets
import com.vortexae.editor.storage.ProjectJson

/**
 * Zero-server preset sharing: a lightweight .vaepreset / .json bundle with
 * layer presets (effects + motion), custom shader code and LUT names,
 * shareable via WhatsApp/Telegram/Discord as a plain file.
 */
object PresetBundle {

    const val FORMAT = "vortexae-preset-bundle-1"

    data class Bundle(
        val name: String,
        val layerPresets: List<LayerPreset>,
        val shaders: Map<String, String> = emptyMap(),
        val lutNames: List<String> = emptyList(),
    )

    private fun escape(text: String): String = buildString {
        for (char in text) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
    }

    /**
     * Serialize bundle. Layer presets ride inside a carrier project JSON
     * (one dummy clip per preset) so the full Phase 2/3 model round-trips.
     */
    fun serialize(bundle: Bundle): String {
        val now = System.currentTimeMillis()
        val carrierClips = bundle.layerPresets.mapIndexed { index, preset ->
            val dummy = Clip(
                kind = LayerKind.TEXT,
                name = preset.name,
                trackIndex = index,
                startSec = 0f,
                durationSec = 1f,
                colorArgb = 0xFF000000,
            )
            preset.applyTo(dummy).copy(name = preset.name)
        }
        val carrier = EditorProject(
            name = bundle.name,
            preset = BuiltInPresets.ALL.first(),
            createdAtMs = now,
            modifiedAtMs = now,
            clips = carrierClips,
        )
        val carrierJson = ProjectJson.serialize(carrier)
        val shadersJson = bundle.shaders.entries.joinToString(", ") {
            "\"${escape(it.key)}\": \"${escape(it.value)}\""
        }
        val lutsJson = bundle.lutNames.joinToString(", ") {
            "\"${escape(it)}\""
        }
        return "{\n" +
            "  \"format\": \"$FORMAT\",\n" +
            "  \"name\": \"${escape(bundle.name)}\",\n" +
            "  \"shaders\": {$shadersJson},\n" +
            "  \"lutNames\": [$lutsJson],\n" +
            "  \"carrier\": $carrierJson\n" +
            "}\n"
    }

    fun deserialize(text: String): Bundle? {
        if (!text.contains(FORMAT)) {
            // Legacy single layer-preset .vaepreset (carrier project JSON).
            val project = runCatching { ProjectJson.deserialize(text) }
                .getOrNull() ?: return null
            val presets = project.clips.map { clip ->
                LayerPreset.fromClip(clip.name, clip.name, clip)
            }
            return Bundle(project.name, presets)
        }
        val name = Regex("\"name\"\\s*:\\s*\"([^\"]*)\"")
            .find(text)?.groupValues?.get(1) ?: "Preset Bundle"
        // Carrier project JSON is the last object; find its start.
        val carrierStart = text.indexOf("\"carrier\"")
        if (carrierStart < 0) return null
        val braceStart = text.indexOf('{', carrierStart)
        if (braceStart < 0) return null
        // Balance braces (string-aware enough for our own format).
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        for (i in braceStart until text.length) {
            val char = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (char == '\\' && inString) {
                escaped = true
                continue
            }
            if (char == '"') inString = !inString
            if (!inString) {
                if (char == '{') depth++
                if (char == '}') {
                    depth--
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }
        if (end < 0) return null
        val carrierJson = text.substring(braceStart, end + 1)
        val carrier = runCatching { ProjectJson.deserialize(carrierJson) }
            .getOrNull() ?: return null
        val presets = carrier.clips.map { clip ->
            LayerPreset.fromClip(clip.name, clip.name, clip)
        }
        // Shaders map (simple extraction).
        val shaders = HashMap<String, String>()
        val shadersStart = text.indexOf("\"shaders\"")
        if (shadersStart >= 0) {
            val objStart = text.indexOf('{', shadersStart)
            var objEnd = -1
            var braceDepth = 0
            var inStr = false
            var esc = false
            for (i in objStart until text.length) {
                val char = text[i]
                if (esc) { esc = false; continue }
                if (char == '\\' && inStr) { esc = true; continue }
                if (char == '"') inStr = !inStr
                if (!inStr) {
                    if (char == '{') braceDepth++
                    if (char == '}') {
                        braceDepth--
                        if (braceDepth == 0) { objEnd = i; break }
                    }
                }
            }
            if (objStart >= 0 && objEnd > objStart) {
                val body = text.substring(objStart + 1, objEnd)
                for (match in Regex(
                    "\"((?:[^\"\\\\]|\\\\.)*)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\""
                ).findAll(body)) {
                    shaders[unescape(match.groupValues[1])] =
                        unescape(match.groupValues[2])
                }
            }
        }
        val lutNames = Regex("\"lutNames\"\\s*:\\s*\\[([^\\]]*)\\]")
            .find(text)?.groupValues?.get(1)
            ?.let { body ->
                Regex("\"([^\"]*)\"").findAll(body)
                    .map { it.groupValues[1] }.toList()
            } ?: emptyList()
        return Bundle(name, presets, shaders, lutNames)
    }

    private fun unescape(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            if (text[i] == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    '"' -> append('"')
                    '\\' -> append('\\')
                    else -> append(text[i + 1])
                }
                i += 2
            } else {
                append(text[i])
                i++
            }
        }
    }

    /** Bundle from the current project: selected clip preset + its shaders. */
    fun fromClip(
        clip: Clip,
        shaderCode: (String) -> String?,
    ): Bundle {
        val preset = LayerPreset.fromClip(clip.name + " Preset", clip.name + " Preset", clip)
        val shaders = HashMap<String, String>()
        val luts = ArrayList<String>()
        for (effect: EffectInstance in clip.effects) {
            when (effect.type) {
                "custom" -> effect.stringParam?.let { name ->
                    shaderCode(name)?.let { shaders[name] = it }
                }
                "lut3d" -> effect.stringParam?.let { luts.add(it) }
            }
        }
        return Bundle(preset.name, listOf(preset), shaders, luts)
    }
}
