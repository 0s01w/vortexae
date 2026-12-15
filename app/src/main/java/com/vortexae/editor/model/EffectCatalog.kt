package com.vortexae.editor.model

/** One shader uniform exposed as a slider. Order = u_params index. */
data class EffectParam(
    val key: String,
    val label: String,
    val min: Float,
    val max: Float,
    val default: Float,
)

data class EffectDef(
    val type: String,
    val label: String,
    val shaderAsset: String,
    val params: List<EffectParam>,
    val needsLut: Boolean = false,
    val needsCustomShader: Boolean = false,
) {
    fun defaultInstance(): EffectInstance = EffectInstance(
        type = type,
        params = params.associate { it.key to it.default },
    )

    /** Param values in catalog order, padded to 8 for u_params[8]. */
    fun uniformValues(instance: EffectInstance): FloatArray {
        val values = FloatArray(8)
        params.forEachIndexed { index, param ->
            values[index] = instance.params[param.key] ?: param.default
        }
        return values
    }
}

/**
 * Built-in GPU VFX shaders. All run on-device in OpenGL ES 3.0 —
 * zero server cost, works fully offline.
 * Uniform contract: u_texture, u_resolution, u_time, u_params[8],
 * plus u_lut (sampler3D) for the LUT effect.
 */
object EffectCatalog {
    val ALL = listOf(
        EffectDef(
            "motion_blur", "Motion Blur", "shaders/fx_motion_blur.frag",
            listOf(
                EffectParam("mode", "Mode (0 dir, 1 radial, 2 curve)", 0f, 2f, 0f),
                EffectParam("angle", "Direction angle°", 0f, 360f, 0f),
                EffectParam("strength", "Strength", 0f, 0.2f, 0.05f),
                EffectParam("shutter", "Shutter angle°", 0f, 360f, 180f),
                EffectParam("centerX", "Center X", 0f, 1f, 0.5f),
                EffectParam("centerY", "Center Y", 0f, 1f, 0.5f),
            ),
        ),
        EffectDef(
            "glow", "Glow / Glint", "shaders/fx_glow.frag",
            listOf(
                EffectParam("intensity", "Intensity", 0f, 3f, 1f),
                EffectParam("threshold", "Threshold", 0f, 1f, 0.6f),
                EffectParam("radius", "Radius px", 1f, 24f, 8f),
                EffectParam("glint", "Glint (star streaks)", 0f, 1f, 0.3f),
            ),
        ),
        EffectDef(
            "displacement", "Displacement Map", "shaders/fx_displacement.frag",
            listOf(
                EffectParam("amount", "Amount", 0f, 0.2f, 0.04f),
                EffectParam("scale", "Noise scale", 1f, 40f, 8f),
                EffectParam("speed", "Speed", 0f, 3f, 0.6f),
            ),
        ),
        EffectDef(
            "colorama", "Colorama", "shaders/fx_colorama.frag",
            listOf(
                EffectParam("phase", "Phase shift", 0f, 1f, 0f),
                EffectParam("cycles", "Palette cycles", 1f, 6f, 1f),
                EffectParam("mix", "Mix", 0f, 1f, 0.85f),
            ),
        ),
        EffectDef(
            "light_sweep", "Light Sweep", "shaders/fx_light_sweep.frag",
            listOf(
                EffectParam("angle", "Angle° (0-360)", 0f, 360f, 45f),
                EffectParam("position", "Position", -0.5f, 1.5f, 0.5f),
                EffectParam("width", "Width", 0.02f, 0.8f, 0.25f),
                EffectParam("intensity", "Intensity", 0f, 2f, 0.9f),
            ),
        ),
        EffectDef(
            "chromatic_vhs", "Chromatic / VHS", "shaders/fx_chromatic_vhs.frag",
            listOf(
                EffectParam("amount", "Chromatic amount", 0f, 0.05f, 0.008f),
                EffectParam("noise", "Noise", 0f, 1f, 0.25f),
                EffectParam("scanlines", "Scanlines", 0f, 1f, 0.35f),
                EffectParam("tracking", "Tracking glitch", 0f, 1f, 0.2f),
            ),
        ),
        EffectDef(
            "shadows_highlights", "Shadows / Highlights",
            "shaders/fx_shadows_highlights.frag",
            listOf(
                EffectParam("shadows", "Shadows", -1f, 1f, 0.25f),
                EffectParam("highlights", "Highlights", -1f, 1f, -0.15f),
                EffectParam("contrast", "Contrast", 0.5f, 1.8f, 1f),
                EffectParam("saturation", "Saturation", 0f, 2f, 1.1f),
            ),
        ),
        EffectDef(
            "lut3d", "3D LUT (.cube)", "shaders/fx_lut3d.frag",
            listOf(EffectParam("mix", "Mix", 0f, 1f, 1f)),
            needsLut = true,
        ),
        EffectDef(
            "custom", "Custom Shader", "",
            listOf(
                EffectParam("p0", "Param 0", -2f, 2f, 0.5f),
                EffectParam("p1", "Param 1", -2f, 2f, 0.5f),
                EffectParam("p2", "Param 2", -2f, 2f, 0.5f),
                EffectParam("p3", "Param 3", -2f, 2f, 0.5f),
            ),
            needsCustomShader = true,
        ),
    )

    fun byType(type: String): EffectDef? = ALL.firstOrNull { it.type == type }
}
