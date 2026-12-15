package com.vortexae.editor

import com.vortexae.editor.media.ColorScopes
import com.vortexae.editor.media.CubeLut
import com.vortexae.editor.media.ShaderLint
import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.AnimationMath
import com.vortexae.editor.model.BuiltInLayerPresets
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EffectCatalog
import com.vortexae.editor.model.EffectInstance
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.Keyframe
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.LayerPreset
import com.vortexae.editor.model.PropertyTrack
import com.vortexae.editor.storage.ProjectJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2Test {

    @Test
    fun `keyframe evaluation interpolates with bezier easing`() {
        val track = PropertyTrack(
            AnimProperty.POS_X,
            listOf(Keyframe(0f, 0f), Keyframe(2f, 10f)),
        )
        assertEquals(0f, AnimationMath.evaluate(track, 0f, 99f), 0.001f)
        assertEquals(10f, AnimationMath.evaluate(track, 2f, 99f), 0.001f)
        // Default handles (0.33) give near-linear midpoint.
        assertEquals(5f, AnimationMath.evaluate(track, 1f, 99f), 0.6f)
        // Holds outside range.
        assertEquals(0f, AnimationMath.evaluate(track, -5f, 99f), 0.001f)
        assertEquals(10f, AnimationMath.evaluate(track, 99f, 99f), 0.001f)
        // Empty track falls back.
        assertEquals(
            42f,
            AnimationMath.evaluate(PropertyTrack(AnimProperty.SCALE), 1f, 42f),
            0.001f,
        )
    }

    @Test
    fun `separate XYZ tracks evaluate independently`() {
        val clip = Clip(
            kind = LayerKind.VIDEO, name = "v", trackIndex = 1,
            startSec = 5f, durationSec = 4f,
            tracks = listOf(
                PropertyTrack(
                    AnimProperty.POS_X,
                    listOf(Keyframe(0f, -1f), Keyframe(4f, 1f)),
                ),
                PropertyTrack(
                    AnimProperty.POS_Z,
                    listOf(Keyframe(0f, 1f), Keyframe(4f, 0f)),
                ),
            ),
        )
        val atStart = AnimationMath.transformAt(clip, 5f)
        assertEquals(-1f, atStart.posX, 0.001f)
        assertEquals(1f, atStart.posZ, 0.001f)
        assertEquals(0.5f, atStart.effectiveScale, 0.001f) // z=1 halves size
        val atEnd = AnimationMath.transformAt(clip, 9f)
        assertEquals(1f, atEnd.posX, 0.001f)
        assertEquals(0f, atEnd.posZ, 0.001f)
        assertEquals(1f, atEnd.effectiveScale, 0.001f)
    }

    @Test
    fun `speed graph derivative reflects easing`() {
        val track = PropertyTrack(
            AnimProperty.SCALE,
            listOf(Keyframe(0f, 0f), Keyframe(2f, 10f)),
        )
        val midSpeed = AnimationMath.speedAt(track, 1f, 0f)
        assertTrue("mid speed ~5/s, was $midSpeed", midSpeed in 3f..7f)
        // Held region: zero speed.
        assertEquals(0f, AnimationMath.speedAt(track, 10f, 0f), 0.001f)
    }

    @Test
    fun `keyframe stretch scales times proportionally`() {
        val tracks = listOf(
            PropertyTrack(
                AnimProperty.OPACITY,
                listOf(Keyframe(0f, 0f), Keyframe(1f, 1f), Keyframe(3f, 0f)),
            )
        )
        val stretched = AnimationMath.stretchTracks(tracks, 2f)
        assertEquals(
            listOf(0f, 2f, 6f),
            stretched[0].keyframes.map { it.timeSec },
        )
        val compressed = AnimationMath.stretchTracks(tracks, 0.5f)
        assertEquals(1.5f, compressed[0].keyframes.last().timeSec, 0.001f)
    }

    @Test
    fun `layer preset scales to layer duration`() {
        val preset = BuiltInLayerPresets.ALL.first { it.id == "fade-zoom" }
        val short = preset.applyTo(
            Clip(kind = LayerKind.TEXT, name = "t", trackIndex = 2,
                startSec = 0f, durationSec = 2f)
        )
        val long = preset.applyTo(
            Clip(kind = LayerKind.TEXT, name = "t", trackIndex = 2,
                startSec = 0f, durationSec = 10f)
        )
        val shortOpacity = short.tracks.first { it.property == AnimProperty.OPACITY }
        val longOpacity = long.tracks.first { it.property == AnimProperty.OPACITY }
        // Fade completes at 25% of duration in both cases.
        assertEquals(0.5f, shortOpacity.keyframes.last().timeSec, 0.001f)
        assertEquals(2.5f, longOpacity.keyframes.last().timeSec, 0.001f)

        // Capture from clip normalizes back.
        val captured = LayerPreset.fromClip("x", "x", long)
        val capturedOpacity = captured.tracks
            .first { it.property == AnimProperty.OPACITY }
        assertEquals(0.25f, capturedOpacity.keyframes.last().timeSec, 0.001f)
    }

    @Test
    fun `project JSON v2 round-trips keyframes and effects`() {
        val project = EditorProject(
            id = "p2", name = "Phase2", createdAtMs = 1, modifiedAtMs = 2,
            clips = listOf(
                Clip(
                    id = "c1", kind = LayerKind.VIDEO, name = "v.mp4",
                    trackIndex = 1, startSec = 0f, durationSec = 8f,
                    posX = 0.2f, posZ = 0.5f,
                    tracks = listOf(
                        PropertyTrack(
                            AnimProperty.POS_Y,
                            listOf(
                                Keyframe(0f, 1f, outHandleDx = 0.5f, outHandleDy = -0.2f),
                                Keyframe(3f, 0f),
                            ),
                        )
                    ),
                    effects = listOf(
                        EffectInstance(
                            id = "e1", type = "glow",
                            params = mapOf("intensity" to 1.5f, "threshold" to 0.4f),
                        ),
                        EffectInstance(
                            id = "e2", type = "lut3d", stringParam = "TealOrange",
                            params = mapOf("mix" to 0.8f),
                        ),
                    ),
                )
            ),
        )
        val restored = ProjectJson.deserialize(ProjectJson.serialize(project))
        assertEquals(project, restored)
    }

    @Test
    fun `cube LUT parses exports and round-trips`() {
        val identity = CubeLut.identity(size = 4, title = "Test LUT")
        val parsed = CubeLut.parse(identity.toCubeText())
        assertEquals(4, parsed.size)
        assertEquals("Test LUT", parsed.title)
        assertEquals(identity.data.size, parsed.data.size)
        for (i in identity.data.indices) {
            assertEquals(identity.data[i], parsed.data[i], 0.00001f)
        }
        // Incomplete LUT is rejected with a reason.
        val error = runCatching {
            CubeLut.parse("LUT_3D_SIZE 33\n0 0 0\n")
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `scopes compute waveform parade and histogram`() {
        // 4x2 image: left half white, right half black.
        val white = (0xFF shl 24) or 0xFFFFFF
        val black = (0xFF shl 24)
        val pixels = intArrayOf(
            white, white, black, black,
            white, white, black, black,
        )
        val scopes = ColorScopes.compute(pixels, 4, 2, columns = 4)
        // Histogram: white pixels in bin 255, black in bin 0.
        assertEquals(1f, scopes.histogram[0][255], 0.001f)
        assertEquals(1f, scopes.histogram[0][0], 0.001f)
        // Waveform: column 0 has energy at top level, column 3 at bottom.
        val topLevel = ColorScopes.LEVELS - 1
        assertTrue(scopes.waveform[0 * ColorScopes.LEVELS + topLevel] > 0f)
        assertTrue(scopes.waveform[3 * ColorScopes.LEVELS + 0] > 0f)
    }

    @Test
    fun `shader lint catches unsafe code and wraps header`() {
        assertTrue(ShaderLint.check(ShaderLint.TEMPLATE).isEmpty())
        assertTrue(
            ShaderLint.check("void main() { while(true) {} fragColor = vec4(1.0); }")
                .any { it.contains("Infinite") }
        )
        assertTrue(ShaderLint.check("").isNotEmpty())
        assertTrue(ShaderLint.wrap(ShaderLint.TEMPLATE).startsWith("#version 300 es"))
        val full = "#version 300 es\nvoid main() { fragColor = vec4(1.0); }"
        assertEquals(full, ShaderLint.wrap(full))
    }

    @Test
    fun `effect catalog covers all Phase 2 effects`() {
        val types = EffectCatalog.ALL.map { it.type }
        for (expected in listOf(
            "motion_blur", "glow", "displacement", "colorama",
            "light_sweep", "chromatic_vhs", "shadows_highlights",
            "lut3d", "custom",
        )) {
            assertTrue("missing $expected", expected in types)
        }
        // Uniform values pad to 8 and respect instance params.
        val glow = EffectCatalog.byType("glow")!!
        val values = glow.uniformValues(
            EffectInstance(type = "glow", params = mapOf("intensity" to 2f))
        )
        assertEquals(8, values.size)
        assertEquals(2f, values[0], 0.001f)
        assertEquals(0.6f, values[1], 0.001f) // default threshold
    }
}
