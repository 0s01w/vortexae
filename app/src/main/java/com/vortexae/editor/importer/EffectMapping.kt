package com.vortexae.editor.importer

import com.vortexae.editor.model.EffectCatalog
import com.vortexae.editor.model.EffectInstance

/**
 * Effect Mapping Table: recognized AE / Sapphire / BCC / Alight effect
 * names -> VortexAE built-in GLSL equivalents, with parameter mapping.
 * Unknown effects fall back to a custom-shader placeholder entry in the
 * compatibility report (user can replace with their own .glsl).
 */
object EffectMapping {

    data class Mapping(
        /** VortexAE EffectCatalog type. */
        val vortexType: String,
        /** Source param name (lowercase) -> VortexAE param key + scale. */
        val paramMap: Map<String, Pair<String, Float>> = emptyMap(),
        val note: String = "",
    )

    private fun m(
        type: String,
        vararg params: Pair<String, Pair<String, Float>>,
        note: String = "",
    ) = Mapping(type, mapOf(*params), note)

    /** Key: normalized effect name (lowercase, no spaces/punctuation). */
    val TABLE: Map<String, Mapping> = mapOf(
        // --- After Effects built-ins ---
        "gaussianblur" to m(
            "glow", "blurriness" to ("radius" to 0.01f),
            note = "Blur approximated by glow diffusion",
        ),
        "fastblur" to m("glow", "blurriness" to ("radius" to 0.01f)),
        "cameralensblur" to m("glow", "blurriness" to ("radius" to 0.01f)),
        "glow" to m(
            "glow",
            "glowthreshold" to ("threshold" to 0.01f),
            "glowradius" to ("radius" to 0.01f),
            "glowintensity" to ("intensity" to 1f),
        ),
        "directionalblur" to m(
            "motion_blur",
            "direction" to ("angle" to 1f),
            "blurlength" to ("strength" to 0.01f),
        ),
        "radialblur" to m(
            "motion_blur", "amount" to ("strength" to 0.01f),
            note = "Set mode=Radial in inspector",
        ),
        "ccradialblur" to m("motion_blur", "amount" to ("strength" to 0.01f)),
        "displacementmap" to m(
            "displacement",
            "maxhorizontaldisplacement" to ("amount" to 0.01f),
            "maxverticaldisplacement" to ("amount" to 0.01f),
        ),
        "turbulentdisplace" to m(
            "displacement", "amount" to ("amount" to 0.01f),
            note = "Turbulence approximated by wave displacement",
        ),
        "colorama" to m("colorama", "phase" to ("phase" to 0.01f)),
        "hueandsaturation" to m(
            "colorama", "masterhue" to ("phase" to 0.0028f),
            note = "Hue shift via colorama phase",
        ),
        "tint" to m("colorama", note = "Tint approximated by colorama"),
        "curves" to m(
            "shadows_highlights",
            note = "Curves approximated by shadows/highlights",
        ),
        "levels" to m(
            "shadows_highlights",
            "inputblack" to ("shadows" to 0.01f),
            "inputwhite" to ("highlights" to 0.01f),
        ),
        "brightnessandcontrast" to m(
            "shadows_highlights",
            "brightness" to ("shadows" to 0.01f),
            "contrast" to ("highlights" to 0.01f),
        ),
        "shadowhighlight" to m(
            "shadows_highlights",
            "shadowamount" to ("shadows" to 0.01f),
            "highlightamount" to ("highlights" to 0.01f),
        ),
        "lumetricolor" to m("shadows_highlights", note = "Lumetri basic grade"),
        "applylut" to m("lut3d", note = "Re-import the .cube LUT"),
        "lightsweep" to m(
            "light_sweep",
            "center" to ("angle" to 1f),
            "width" to ("width" to 0.01f),
        ),
        "cclightsweep" to m("light_sweep", "width" to ("width" to 0.01f)),
        "chromaticalerration" to m(
            "chromatic_vhs", "amount" to ("amount" to 0.01f),
        ),
        "vhs" to m("chromatic_vhs"),
        "noise" to m(
            "chromatic_vhs", "amountofnoise" to ("noise" to 0.01f),
        ),
        "fractalnoise" to m(
            "displacement", note = "Fractal noise approximated by displacement",
        ),
        "opticscompensation" to m(
            "displacement", note = "Lens distortion approximated",
        ),
        "transform" to m("custom", note = "Use layer transform instead"),
        // --- Sapphire (S_*) ---
        "sglow" to m("glow", "brightness" to ("intensity" to 1f)),
        "sglint" to m("glow", note = "Glint via glow streaks"),
        "sblur" to m("glow", "blur" to ("radius" to 0.01f)),
        "sblurmotion" to m("motion_blur"),
        "sshake" to m("displacement", note = "Shake via displacement"),
        "swarp" to m("displacement"),
        "sdistort" to m("displacement"),
        "scolorcorrect" to m("shadows_highlights"),
        "sfilmeffect" to m("chromatic_vhs"),
        "stvchannelchange" to m("chromatic_vhs"),
        "srays" to m("light_sweep", note = "Rays approximated by light sweep"),
        // --- BCC ---
        "bccglow" to m("glow"),
        "bccblur" to m("glow", "blur" to ("radius" to 0.01f)),
        "bccdirectionalblur" to m("motion_blur"),
        "bccchromaticalerration" to m("chromatic_vhs"),
        "bcccolorize" to m("colorama"),
        "bcclightsweep" to m("light_sweep"),
        "bccdisplacement" to m("displacement"),
        // --- Alight Motion ---
        "gaussianbluram" to m("glow"),
        "motionbluram" to m("motion_blur"),
        "glowam" to m("glow"),
        "chromaticaberration" to m("chromatic_vhs"),
        "hue" to m("colorama", "hue" to ("phase" to 0.0028f)),
        "saturation" to m("colorama"),
        "exposure" to m("shadows_highlights", "exposure" to ("shadows" to 0.5f)),
        "vignette" to m("shadows_highlights", note = "Vignette approximated"),
        "wavewarp" to m("displacement", "amplitude" to ("amount" to 0.01f)),
        "pinchbulge" to m("displacement"),
        "tiles" to m("displacement", note = "Tiles approximated"),
        "rgbshift" to m("chromatic_vhs", "offset" to ("amount" to 0.01f)),
        "scanlines" to m("chromatic_vhs"),
        "film" to m("chromatic_vhs"),
    )

    fun normalize(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]"), "")

    fun lookup(effectName: String): Mapping? {
        val key = normalize(effectName)
        TABLE[key]?.let { return it }
        // Prefix/suffix tolerant: S_Glow, BCC Glow, CC Light Sweep...
        val stripped = key.removePrefix("s").removePrefix("bcc")
            .removePrefix("cc").removePrefix("ae")
        TABLE[stripped]?.let { return it }
        TABLE["s$stripped"]?.let { return it }
        TABLE["bcc$stripped"]?.let { return it }
        // Contains match for long plugin names.
        return TABLE.entries.firstOrNull { (tableKey, _) ->
            key.contains(tableKey) && tableKey.length >= 5
        }?.value
    }

    data class MappedResult(
        val instance: EffectInstance?,
        val mapped: Boolean,
        val note: String,
    )

    /**
     * Map a source effect + params to a VortexAE EffectInstance.
     * Unmapped effects return instance=null (report lists them as
     * unsupported, replaceable with a custom .glsl shader).
     */
    fun mapEffect(
        effectName: String,
        params: Map<String, Float> = emptyMap(),
    ): MappedResult {
        val mapping = lookup(effectName)
            ?: return MappedResult(
                null, mapped = false,
                note = "Unsupported plugin — custom .glsl se replace kar sakte ho",
            )
        val def = EffectCatalog.byType(mapping.vortexType)
            ?: return MappedResult(null, false, "No built-in equivalent")
        val mappedParams = HashMap<String, Float>()
        for ((sourceName, value) in params) {
            val target = mapping.paramMap[normalize(sourceName)]
            if (target != null) {
                mappedParams[target.first] = value * target.second
            } else {
                // Same-name param passthrough when the def has it.
                val defParam = def.params.firstOrNull {
                    normalize(it.key) == normalize(sourceName) ||
                        normalize(it.label) == normalize(sourceName)
                }
                if (defParam != null) mappedParams[defParam.key] = value
            }
        }
        // Clamp to def ranges.
        for (param in def.params) {
            mappedParams[param.key]?.let { value ->
                mappedParams[param.key] = value.coerceIn(param.min, param.max)
            }
        }
        return MappedResult(
            EffectInstance(type = mapping.vortexType, params = mappedParams),
            mapped = true,
            note = mapping.note,
        )
    }
}
