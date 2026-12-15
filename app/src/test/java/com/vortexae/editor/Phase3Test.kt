package com.vortexae.editor

import com.vortexae.editor.media.AudioDsp
import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.AudioBand
import com.vortexae.editor.model.AudioLink
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.CompGraph
import com.vortexae.editor.model.Composition
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.ExpressionGraph
import com.vortexae.editor.model.ExpressionLink
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.MaskKeyframe
import com.vortexae.editor.model.MaskPath
import com.vortexae.editor.model.MaskVertex
import com.vortexae.editor.model.MatteType
import com.vortexae.editor.model.ProjectPreset
import com.vortexae.editor.storage.ProjectJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class Phase3Test {

    private fun project(clips: List<Clip>, comps: List<Composition> = emptyList()) =
        EditorProject(
            name = "Test",
            preset = com.vortexae.editor.model.BuiltInPresets.ALL.first(),
            createdAtMs = 0L,
            modifiedAtMs = 0L,
            clips = clips,
            compositions = comps,
        )

    private fun clip(
        id: String,
        kind: LayerKind = LayerKind.TEXT,
        start: Float = 0f,
        duration: Float = 10f,
        compId: String? = null,
        parentId: String? = null,
    ) = Clip(
        id = id, kind = kind, name = id, trackIndex = 1,
        startSec = start, durationSec = duration,
        compId = compId, parentId = parentId,
    )

    // --- Nested pre-comps ---

    @Test
    fun nestedPrecompFlattensRecursively() {
        val inner = Composition(
            id = "inner", name = "Inner",
            clips = listOf(clip("deep")),
        )
        val middle = Composition(
            id = "middle", name = "Middle",
            clips = listOf(
                clip("midText"),
                clip("preInner", LayerKind.PRECOMP, compId = "inner"),
            ),
        )
        val proj = project(
            clips = listOf(clip("preMiddle", LayerKind.PRECOMP, compId = "middle")),
            comps = listOf(inner, middle),
        )
        val result = CompGraph.flatten(proj, 1f)
        assertTrue(result is CompGraph.FlattenResult.Ok)
        val layers = (result as CompGraph.FlattenResult.Ok).layers
        assertEquals(setOf("midText", "deep"), layers.map { it.clip.id }.toSet())
        assertEquals(2, layers.first { it.clip.id == "deep" }.depth)
    }

    @Test
    fun nestedCompCycleDetected() {
        val a = Composition(
            id = "a", name = "A",
            clips = listOf(clip("preB", LayerKind.PRECOMP, compId = "b")),
        )
        val b = Composition(
            id = "b", name = "B",
            clips = listOf(clip("preA", LayerKind.PRECOMP, compId = "a")),
        )
        val proj = project(
            clips = listOf(clip("preA2", LayerKind.PRECOMP, compId = "a")),
            comps = listOf(a, b),
        )
        assertNotNull(CompGraph.findCycle(proj))
        assertTrue(CompGraph.flatten(proj, 1f) is CompGraph.FlattenResult.Cycle)
        // Self-nesting also a cycle.
        val self = Composition(
            id = "self", name = "Self",
            clips = listOf(clip("preSelf", LayerKind.PRECOMP, compId = "self")),
        )
        assertNotNull(CompGraph.findCycle(project(emptyList(), listOf(self))))
    }

    @Test
    fun wouldCreateCycleGuard() {
        val a = Composition(id = "a", name = "A", clips = emptyList())
        val b = Composition(
            id = "b", name = "B",
            clips = listOf(clip("preA", LayerKind.PRECOMP, compId = "a")),
        )
        val proj = project(emptyList(), listOf(a, b))
        // Putting B inside A would cycle (B already contains A).
        assertTrue(CompGraph.wouldCreateCycle(proj, "a", "b"))
        assertFalse(CompGraph.wouldCreateCycle(proj, "b", "a"))
        assertTrue(CompGraph.wouldCreateCycle(proj, "a", "a"))
    }

    @Test
    fun nullParentingAndAutoNumbering() {
        val null1 = clip("n1", LayerKind.NULL).copy(name = "Null 1", posX = 0.2f)
        val child = clip("child", parentId = "n1")
        val proj = project(listOf(null1, child))
        val layers = (CompGraph.flatten(proj, 1f)
            as CompGraph.FlattenResult.Ok).layers
        // Null itself is not drawn; child inherits its offset.
        assertEquals(listOf("child"), layers.map { it.clip.id })
        assertEquals(0.2f, layers.first().parentTransform.posX, 0.001f)
        assertEquals("Null 2", CompGraph.nextNullName(listOf(null1)))
        assertEquals(
            "Null 1",
            CompGraph.nextNullName(listOf(clip("x").copy(name = "Other"))),
        )
    }

    @Test
    fun adjustmentLayerInFlatten() {
        val adjustment = clip("adj", LayerKind.ADJUSTMENT)
        val text = clip("text")
        val layers = (CompGraph.flatten(project(listOf(adjustment, text)), 1f)
            as CompGraph.FlattenResult.Ok).layers
        assertTrue(layers.any { it.clip.kind == LayerKind.ADJUSTMENT })
    }

    // --- Pick-whip circular prevention ---

    @Test
    fun circularPickWhipRejected() {
        val aToB = ExpressionLink("a", AnimProperty.POS_X, "b", AnimProperty.POS_X)
        val bToA = ExpressionLink("b", AnimProperty.POS_X, "a", AnimProperty.POS_X)
        val withFirst = ExpressionGraph.addLink(emptyList(), aToB)
        assertNotNull(withFirst)
        assertNull(ExpressionGraph.addLink(withFirst!!, bToA))
        // Self link rejected.
        assertNull(
            ExpressionGraph.addLink(
                emptyList(),
                ExpressionLink("a", AnimProperty.SCALE, "a", AnimProperty.SCALE),
            )
        )
        // Longer chain cycle: a->b, b->c, then c->a rejected.
        val bToC = ExpressionLink("b", AnimProperty.POS_X, "c", AnimProperty.POS_X)
        val cToA = ExpressionLink("c", AnimProperty.POS_X, "a", AnimProperty.POS_X)
        val chain = ExpressionGraph.addLink(withFirst, bToC)
        assertNotNull(chain)
        assertNull(ExpressionGraph.addLink(chain!!, cToA))
        // Different property is fine (no cycle).
        val otherProperty = ExpressionLink(
            "b", AnimProperty.ROTATION, "a", AnimProperty.ROTATION,
        )
        assertNotNull(ExpressionGraph.addLink(withFirst, otherProperty))
    }

    @Test
    fun pickWhipExpressionText() {
        val link = ExpressionLink("src", AnimProperty.POS_X, "dst", AnimProperty.POS_X)
        assertEquals(
            "thisComp.layer(\"Null 1\").transform.position[0]",
            link.toExpression("Null 1"),
        )
    }

    // --- Mask ---

    @Test
    fun maskKeyframeInterpolation() {
        val mask = MaskPath(
            keyframes = listOf(
                MaskKeyframe(
                    0f,
                    listOf(
                        MaskVertex(0f, 0f), MaskVertex(1f, 0f),
                        MaskVertex(1f, 1f),
                    ),
                ),
                MaskKeyframe(
                    2f,
                    listOf(
                        MaskVertex(0.5f, 0f), MaskVertex(1f, 0f),
                        MaskVertex(1f, 1f),
                    ),
                ),
            ),
        )
        val mid = mask.verticesAt(1f)
        assertEquals(0.25f, mid.first().x, 0.001f)
        assertEquals(0f, mask.verticesAt(-1f).first().x, 0.001f)
        assertEquals(0.5f, mask.verticesAt(5f).first().x, 0.001f)
    }

    // --- Audio DSP ---

    private fun sine(freq: Double, seconds: Double, sampleRate: Int = 44100): FloatArray =
        FloatArray((seconds * sampleRate).toInt()) { i ->
            (sin(2.0 * PI * freq * i / sampleRate) * 0.8).toFloat()
        }

    @Test
    fun fftFindsDominantFrequency() {
        val samples = sine(440.0, 2048.0 / 44100)
        val magnitudes = AudioDsp.fftMagnitudes(samples)
        val peakBin = magnitudes.indices.maxByOrNull { magnitudes[it] } ?: -1
        val peakHz = peakBin * 44100.0 / 2048
        assertTrue("peak $peakHz Hz near 440", kotlin.math.abs(peakHz - 440) < 30)
    }

    @Test
    fun bandAnalysisSeparatesBassAndTreble() {
        val bassFrames = AudioDsp.analyzeBands(sine(60.0, 1.0), 44100)
        assertTrue(bassFrames.isNotEmpty())
        val bassFrame = bassFrames[bassFrames.size / 2]
        assertTrue(bassFrame.bass > 0.5f)
        val trebleFrames = AudioDsp.analyzeBands(sine(8000.0, 1.0), 44100)
        val trebleFrame = trebleFrames[trebleFrames.size / 2]
        assertTrue(trebleFrame.treble > 0.5f)
        assertTrue(
            AudioDsp.amplitudeAt(bassFrames, AudioBand.BASS, 0.5f) > 0.5f
        )
    }

    @Test
    fun beatDetectionFindsPulses() {
        val sampleRate = 44100
        val pcm = FloatArray(sampleRate * 4)
        // Bass pulses every 0.5 s (120 BPM).
        for (beat in 0 until 8) {
            val start = (beat * 0.5 * sampleRate).toInt()
            for (i in 0 until sampleRate / 10) {
                val index = start + i
                if (index < pcm.size) {
                    val envelope = 1f - i.toFloat() / (sampleRate / 10)
                    pcm[index] = (sin(2.0 * PI * 55.0 * i / sampleRate) *
                        envelope).toFloat()
                }
            }
        }
        val frames = AudioDsp.analyzeBands(pcm, sampleRate)
        val beats = AudioDsp.detectBeats(frames)
        assertTrue("found ${beats.size} beats", beats.size in 5..10)
    }

    @Test
    fun silenceDetection() {
        val sampleRate = 44100
        val pcm = FloatArray(sampleRate * 3)
        val tone = sine(440.0, 1.0, sampleRate)
        tone.copyInto(pcm, 0)
        tone.copyInto(pcm, sampleRate * 2)
        val silences = AudioDsp.detectSilences(pcm, sampleRate)
        assertEquals(1, silences.size)
        assertTrue(silences.first().startSec in 0.9f..1.2f)
        assertTrue(silences.first().endSec in 1.8f..2.1f)
    }

    @Test
    fun audioLinkMapping() {
        val link = AudioLink(
            audioClipId = "a", targetClipId = "t",
            targetProperty = AnimProperty.SCALE, band = AudioBand.BASS,
            outputMin = 0f, outputMax = 0.3f,
        )
        assertEquals(0f, link.mapAmplitude(0f), 0.001f)
        assertEquals(0.3f, link.mapAmplitude(1f), 0.001f)
        assertEquals(0.15f, link.mapAmplitude(0.5f), 0.001f)
        assertEquals(0.3f, link.mapAmplitude(2f), 0.001f)
    }

    // --- JSON v3 ---

    @Test
    fun jsonV3RoundTrip() {
        val inner = Composition(
            id = "inner", name = "Inner",
            clips = listOf(clip("deep")),
        )
        val main = clip("main").copy(
            parentId = "n1",
            matteType = MatteType.LUMA_INVERTED,
            matteSourceId = "deep",
            mask = MaskPath(
                vertices = listOf(
                    MaskVertex(0.1f, 0.1f, feather = 0.3f),
                    MaskVertex(0.9f, 0.1f),
                    MaskVertex(0.5f, 0.9f),
                ),
                expansion = 0.05f,
                keyframes = listOf(
                    MaskKeyframe(
                        1f,
                        listOf(
                            MaskVertex(0.2f, 0.1f), MaskVertex(0.9f, 0.1f),
                            MaskVertex(0.5f, 0.9f),
                        ),
                    )
                ),
            ),
            expressions = mapOf("POS_X" to "wiggle(2, 0.05)"),
        )
        val proj = project(
            clips = listOf(
                main,
                clip("pre", LayerKind.PRECOMP, compId = "inner"),
            ),
            comps = listOf(inner),
        ).copy(
            expressionLinks = listOf(
                ExpressionLink("pre", AnimProperty.SCALE, "main", AnimProperty.SCALE)
            ),
            audioLinks = listOf(
                AudioLink(
                    id = "al1", audioClipId = "aud", targetClipId = "main",
                    targetProperty = AnimProperty.SCALE, band = AudioBand.BASS,
                    outputMax = 0.3f,
                )
            ),
            beatMarkers = listOf(
                com.vortexae.editor.model.BeatMarker(0.5f, 0.9f),
                com.vortexae.editor.model.BeatMarker(1.0f, 0.8f),
            ),
        )
        val restored = ProjectJson.deserialize(ProjectJson.serialize(proj))
        assertEquals(1, restored.compositions.size)
        assertEquals("deep", restored.compositions.first().clips.first().id)
        val restoredMain = restored.clips.first { it.id == "main" }
        assertEquals("n1", restoredMain.parentId)
        assertEquals(MatteType.LUMA_INVERTED, restoredMain.matteType)
        assertEquals("deep", restoredMain.matteSourceId)
        assertEquals(3, restoredMain.mask.vertices.size)
        assertEquals(0.3f, restoredMain.mask.vertices.first().feather, 0.001f)
        assertEquals(1, restoredMain.mask.keyframes.size)
        assertEquals("wiggle(2, 0.05)", restoredMain.expressions["POS_X"])
        assertEquals(1, restored.expressionLinks.size)
        assertEquals(1, restored.audioLinks.size)
        assertEquals(2, restored.beatMarkers.size)
        assertEquals(
            "inner",
            restored.clips.first { it.id == "pre" }.compId,
        )
    }
}
