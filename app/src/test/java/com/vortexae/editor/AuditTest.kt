package com.vortexae.editor

import com.vortexae.editor.media.ExportMath
import com.vortexae.editor.media.ExportSettings
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.ProjectPreset
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Production-audit regressions: export alignment, A/V sync, shaders. */
class AuditTest {

    @Test
    fun align16ForEncoderSizes() {
        assertEquals(1088, ExportMath.align16(1080))
        assertEquals(1920, ExportMath.align16(1920))
        assertEquals(2560, ExportMath.align16(2560))
        assertEquals(1440, ExportMath.align16(1440))
        assertEquals(3840, ExportMath.align16(3840))
        assertEquals(2160, ExportMath.align16(2160))
        assertEquals(16, ExportMath.align16(2))
        assertEquals(720, ExportMath.align16(720))
        val (w, h) = ExportMath.alignedSize(1080, 1920)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
    }

    @Test
    fun exportSettingsAre16AlignedVerticalAndLandscape() {
        val vertical = EditorProject(
            name = "v",
            preset = ProjectPreset("v", "v", 1080, 1920, 30, 0xFF000000),
            clips = emptyList(), createdAtMs = 0, modifiedAtMs = 0,
        )
        val settings = ExportSettings.forResolution(
            "1080p", vertical, File("/tmp"),
        )
        assertEquals(0, settings.width % 16)
        assertEquals(0, settings.height % 16)
        assertTrue(settings.height > settings.width)

        val landscape = EditorProject(
            name = "l",
            preset = ProjectPreset("l", "l", 1920, 1080, 60, 0xFF000000),
            clips = emptyList(), createdAtMs = 0, modifiedAtMs = 0,
        )
        val fourK = ExportSettings.forResolution("4K", landscape, File("/tmp"))
        assertEquals(3840, fourK.width)
        assertEquals(0, fourK.height % 16)
        assertEquals(60, fourK.fps)
    }

    @Test
    fun h264LevelCoversResolution() {
        assertEquals(4.0, ExportMath.h264Level(1920, 1088, 30), 0.01)
        assertTrue(ExportMath.h264Level(3840, 2160, 30) >= 5.1)
        assertTrue(ExportMath.h264Level(3840, 2160, 60) >= 5.2)
        assertTrue(ExportMath.h264Level(2560, 1440, 30) >= 4.2)
    }

    @Test
    fun audioMixSyncOffsetTrimAndClip() {
        val rate = 44_100
        val source = FloatArray(rate) { 0.5f } // 1s constant
        val mix = ExportMath.mixAudio(
            segments = listOf(
                ExportMath.AudioSegment(
                    samples = source, sampleRate = rate,
                    startSec = 0.5f, durationSec = 1f, volume = 1f,
                )
            ),
            totalDurationSec = 2f,
            targetRate = rate,
        )
        assertEquals(2 * rate, mix.size)
        assertEquals(0f, mix[0], 0.001f)
        assertEquals(0f, mix[(0.5f * rate).toInt() - 1], 0.001f)
        assertEquals(0.5f, mix[(0.5f * rate).toInt()], 0.01f)
        assertEquals(0.5f, mix[(1.4f * rate).toInt()], 0.01f)
        assertEquals(0f, mix[(1.6f * rate).toInt()], 0.001f)

        // Overlapping loud segments soft-clip under 1.0.
        val loud = ExportMath.mixAudio(
            segments = listOf(
                ExportMath.AudioSegment(
                    FloatArray(rate) { 0.9f }, rate, 0f,
                    durationSec = 1f,
                ),
                ExportMath.AudioSegment(
                    FloatArray(rate) { 0.9f }, rate, 0f,
                    durationSec = 1f,
                ),
            ),
            totalDurationSec = 1f,
            targetRate = rate,
        )
        assertTrue(loud.all { it in -1f..1f })

        // Resample 22050 -> 44100 keeps duration.
        val resampled = ExportMath.mixAudio(
            segments = listOf(
                ExportMath.AudioSegment(
                    FloatArray(22_050) { 0.25f }, 22_050, 0f,
                    durationSec = 1f,
                )
            ),
            totalDurationSec = 1f,
            targetRate = rate,
        )
        assertEquals(0.25f, resampled[rate / 2], 0.01f)
    }

    @Test
    fun ptsShareSameClock() {
        // Frame 30 at 30fps = 1s; audio sample 44100 at 44.1k = 1s.
        assertEquals(1_000_000L, ExportMath.framePtsUs(30, 30))
        assertEquals(1_000_000L, ExportMath.audioPtsUs(44_100, 44_100))
        assertEquals(0L, ExportMath.framePtsUs(0, 30))
        assertEquals(1, ExportMath.safeFps(0))
        assertEquals(60, ExportMath.safeFps(240))
    }

    @Test
    fun shaderSourcesPassPrecisionAudit() {
        val dir = listOf(
            File("shaders/src/main/assets/shaders"),
            File("../shaders/src/main/assets/shaders"),
        ).firstOrNull { it.isDirectory }
            ?: error("shader dir not found from ${File(".").absolutePath}")
        val shaders = dir.listFiles().orEmpty()
            .filter { it.extension == "frag" || it.extension == "vert" }
        assertTrue(shaders.size >= 15)
        for (shader in shaders) {
            val source = shader.readText()
            assertTrue(
                "${shader.name}: missing #version 300 es",
                source.trimStart().startsWith("#version 300 es"),
            )
            if (shader.extension == "frag") {
                assertTrue(
                    "${shader.name}: fragment precision missing",
                    source.contains("precision mediump float") ||
                        source.contains("precision highp float"),
                )
                // pow(negative, 2) NaN traps and fp16 hash overflow.
                assertTrue(
                    "${shader.name}: unsafe pow(x, 2.0)",
                    !source.contains("pow(") ||
                        !Regex("pow\\([^,]+,\\s*2\\.0\\)").containsMatchIn(source),
                )
                assertTrue(
                    "${shader.name}: fp16-overflow hash constant",
                    !source.contains("43758"),
                )
            }
        }
        // Varying precision agreement for v_uv (mediump both stages).
        val previewVert = File(dir, "preview.vert").readText()
        assertTrue(previewVert.contains("out mediump vec2 v_uv"))
        val lutFrag = File(dir, "fx_lut3d.frag").readText()
        assertTrue(lutFrag.contains("precision mediump sampler3D"))
        val videoFrag = File(dir, "video_external.frag").readText()
        assertTrue(videoFrag.contains("samplerExternalOES"))
    }
}
