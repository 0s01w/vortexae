package com.vortexae.editor

import com.vortexae.editor.importer.EffectMapping
import com.vortexae.editor.importer.PresetBundle
import com.vortexae.editor.importer.ProjectImporter
import com.vortexae.editor.media.ModelLoader
import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.Camera3D
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.Homography
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.Light3D
import com.vortexae.editor.model.LightType
import com.vortexae.editor.model.OpticalFlow
import com.vortexae.editor.model.PlanarTracker
import com.vortexae.editor.model.PuppetPin
import com.vortexae.editor.model.PuppetWarp
import com.vortexae.editor.model.Scene3D
import com.vortexae.editor.model.ViewMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4Test {

    // --- 3D math ---

    @Test
    fun perspectiveProjectionCenterAndScale() {
        val camera = Camera3D(z = -2.2f)
        val mvp = Scene3D.layerMvp(
            ViewMode.ACTIVE_CAMERA, camera, 16f / 9f,
            0f, 0f, 0f, 0f, 0f, 0f, 1f,
        )
        val center = Scene3D.projectPoint(mvp, 0f, 0f, 0f)
        assertEquals(0f, center[0], 0.01f)
        assertEquals(0f, center[1], 0.01f)
        // Moving layer right moves projection right.
        val rightMvp = Scene3D.layerMvp(
            ViewMode.ACTIVE_CAMERA, camera, 16f / 9f,
            0.25f, 0f, 0f, 0f, 0f, 0f, 1f,
        )
        assertTrue(Scene3D.projectPoint(rightMvp, 0f, 0f, 0f)[0] > 0.1f)
        // Closer layer (z toward camera) projects larger.
        val nearMvp = Scene3D.layerMvp(
            ViewMode.ACTIVE_CAMERA, camera, 16f / 9f,
            0f, 0f, 1f, 0f, 0f, 0f, 1f,
        )
        val farEdge = Scene3D.projectPoint(mvp, 1f, 0f, 0f)[0]
        val nearEdge = Scene3D.projectPoint(nearMvp, 1f, 0f, 0f)[0]
        assertTrue(nearEdge > farEdge)
    }

    @Test
    fun orthoViewsAndDof() {
        val camera = Camera3D(dofEnabled = true, focusDistance = 2.2f, aperture = 1.4f)
        for (mode in ViewMode.entries) {
            val vp = Scene3D.viewProjection(mode, camera, 1.78f)
            assertEquals(16, vp.size)
        }
        assertEquals(0f, Scene3D.dofBlur(camera, 0f), 0.001f)
        assertTrue(Scene3D.dofBlur(camera, 1.5f) > 0f)
        assertEquals(
            0f,
            Scene3D.dofBlur(camera.copy(dofEnabled = false), 1.5f),
            0.001f,
        )
    }

    @Test
    fun lightingPointSpotAmbient() {
        val ambient = Scene3D.lightingAt(
            listOf(Light3D(type = LightType.AMBIENT, intensity = 1f)),
            0f, 0f, 0f, 0f, 0f,
        )
        assertTrue(ambient.r > 0.5f)
        val point = Scene3D.lightingAt(
            listOf(Light3D(type = LightType.POINT, x = 0f, y = 0f, z = -1f)),
            0f, 0f, 0f, 0f, 0f,
        )
        assertTrue(point.r > 0.3f)
        assertTrue(point.shadowStrength > 0f)
        // Spot pointing away gives less than spot pointing at layer.
        val spotAt = Scene3D.lightingAt(
            listOf(
                Light3D(
                    type = LightType.SPOT, x = 0f, y = 0f, z = -1f,
                    dirX = 0f, dirY = 0f, dirZ = 1f,
                )
            ),
            0f, 0f, 0f, 0f, 0f,
        )
        val spotAway = Scene3D.lightingAt(
            listOf(
                Light3D(
                    type = LightType.SPOT, x = 0f, y = 0f, z = -1f,
                    dirX = 1f, dirY = 0f, dirZ = 0f,
                )
            ),
            0f, 0f, 0f, 0f, 0f,
        )
        assertTrue(spotAt.r > spotAway.r)
    }

    // --- Model loader ---

    @Test
    fun objLoaderParsesCube() {
        val obj = """
            v -1 -1 -1
            v 1 -1 -1
            v 1 1 -1
            v -1 1 -1
            v -1 -1 1
            v 1 -1 1
            v 1 1 1
            v -1 1 1
            vn 0 0 1
            f 5//1 6//1 7//1 8//1
            f 2//1 1//1 4//1 3//1
            f 1//1 5//1 8//1 4//1
            f 6//1 2//1 3//1 7//1
            f 8//1 7//1 3//1 4//1
            f 1//1 2//1 6//1 5//1
        """.trimIndent()
        val mesh = ModelLoader.parseObj(obj)
        assertNotNull(mesh)
        assertEquals(12, mesh!!.triangleCount)
        assertTrue(mesh.vertices.isNotEmpty())
    }

    @Test
    fun extrudedTextMeshHasDepth() {
        val alpha = IntArray(10 * 10) { 255 }
        val mesh = ModelLoader.extrudedTextMesh(alpha, 10, 10, 0.3f)
        assertTrue(mesh.triangleCount > 0)
        val zValues = mesh.vertices.filterIndexed { index, _ -> index % 8 == 2 }
        assertTrue(zValues.max() > 0.1f)
        assertTrue(zValues.min() < -0.1f)
    }

    // --- Puppet / homography / tracker / flow ---

    @Test
    fun puppetWarpMovesVertices() {
        val pins = listOf(
            PuppetPin(restX = 0.5f, restY = 0.5f, x = 0.7f, y = 0.5f),
            PuppetPin(restX = 0.1f, restY = 0.1f),
            PuppetPin(restX = 0.9f, restY = 0.9f),
        )
        val warped = PuppetWarp.warp(pins)
        val (rest, indices) = PuppetWarp.gridMesh()
        assertEquals(rest.size, warped.size)
        assertTrue(indices.isNotEmpty())
        // Center vertex moved right.
        val centerIndex = (6 * 13 + 6) * 2
        assertTrue(warped[centerIndex] > rest[centerIndex] + 0.05f)
        // Border anchored.
        assertEquals(rest[0], warped[0], 0.001f)
    }

    @Test
    fun homographyMapsCorners() {
        val src = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        val dst = floatArrayOf(0.1f, 0.1f, 0.9f, 0.2f, 0.8f, 0.9f, 0.2f, 0.8f)
        val h = Homography.solve(src, dst)
        assertNotNull(h)
        for (i in 0 until 4) {
            val mapped = Homography.apply(h!!, src[i * 2], src[i * 2 + 1])
            assertEquals(dst[i * 2], mapped[0], 0.001f)
            assertEquals(dst[i * 2 + 1], mapped[1], 0.001f)
        }
    }

    @Test
    fun planarTrackerFollowsMovingPatch() {
        val width = 160
        val height = 120
        fun frame(offsetX: Int): IntArray {
            val pixels = IntArray(width * height) { 30 }
            for (y in 40 until 80) {
                for (x in 40 + offsetX until 80 + offsetX) {
                    pixels[y * width + x] =
                        80 + ((x - offsetX) * 3 + y * 5) % 140
                }
            }
            return pixels
        }
        val frames = listOf(frame(0), frame(4), frame(8))
        val corners = floatArrayOf(
            50f / width, 50f / height,
            70f / width, 50f / height,
            70f / width, 70f / height,
            50f / width, 70f / height,
        )
        val result = PlanarTracker.track(frames, width, height, corners)
        val last = result.cornersPerFrame.last()
        assertTrue(last[0] > corners[0] + 0.02f)
        assertTrue(result.confidence > 0.5f)
        assertEquals(3, result.homographies.size)
    }

    @Test
    fun opticalFlowConfigFallbackAndInterpolation() {
        val lowEnd = OpticalFlow.configFor(3840, 2L shl 30, "Mali-G52")
        assertTrue(lowEnd.downscaled)
        assertTrue(lowEnd.analysisWidth <= 640)
        val highEnd = OpticalFlow.configFor(1920, 12L shl 30, "Adreno 740")
        assertEquals(1920, highEnd.analysisWidth)

        val width = 64
        val height = 48
        fun argbFrame(offsetX: Int): IntArray {
            val pixels = IntArray(width * height) { 0xFF101010.toInt() }
            for (y in 16 until 32) {
                for (x in 16 + offsetX until 32 + offsetX) {
                    pixels[y * width + x] = 0xFFFFFFFF.toInt()
                }
            }
            return pixels
        }
        fun gray(pixels: IntArray) = IntArray(pixels.size) {
            (pixels[it] shr 16) and 0xFF
        }
        val a = argbFrame(0)
        val b = argbFrame(8)
        val config = OpticalFlow.FlowConfig(64, 16, 12, false)
        val mid = OpticalFlow.interpolate(
            a, b, gray(a), gray(b), width, height, 0.5f, config,
        )
        assertEquals(width * height, mid.size)
        // Midpoint frame has bright pixels between the two positions.
        val brightBetween = (20 until 28).any { x ->
            ((mid[24 * width + x] shr 16) and 0xFF) > 100
        }
        assertTrue(brightBetween)
    }

    // --- Effect mapping ---

    @Test
    fun effectMappingKnownAndFallback() {
        val glow = EffectMapping.mapEffect(
            "S_Glow", mapOf("brightness" to 1.5f),
        )
        assertTrue(glow.mapped)
        assertEquals("glow", glow.instance?.type)

        val aeGlow = EffectMapping.mapEffect(
            "Glow", mapOf("Glow Threshold" to 60f, "Glow Radius" to 20f),
        )
        assertTrue(aeGlow.mapped)
        assertEquals(0.6f, aeGlow.instance!!.params["threshold"]!!, 0.001f)

        val bcc = EffectMapping.mapEffect("BCC Chromatic Aberration")
        assertTrue(bcc.mapped)
        assertEquals("chromatic_vhs", bcc.instance?.type)

        val unknown = EffectMapping.mapEffect("Trapcode Particular")
        assertTrue(!unknown.mapped)
        assertNull(unknown.instance)
        assertTrue(unknown.note.contains("glsl"))
    }

    // --- Alight XML ---

    @Test
    fun alightXmlImport() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <scene title="My Edit" width="1080" height="1920" fps="30">
              <video label="clip.mp4" startTime="0" endTime="5000" uri="clip.mp4">
                <transform>
                  <location x="540" y="960">
                    <keyframe t="0" v="540" easing="0.42,0,0.58,1"/>
                    <keyframe t="1000" v="700"/>
                  </location>
                  <scale x="1.2"/>
                  <rotation value="15"/>
                </transform>
                <effect id="glow">
                  <property name="intensity" value="1.5"/>
                </effect>
                <effect id="unknownPluginX"/>
              </video>
              <text label="Title" text="Hello" startTime="500" endTime="3000"/>
              <shape label="Rect" startTime="0" endTime="2000"/>
              <audio label="song.mp3" startTime="0" endTime="5000" uri="song.mp3"/>
            </scene>
        """.trimIndent()
        val result = ProjectImporter.importAlightXml(
            xml.toByteArray(), "edit.xml",
        )
        assertNotNull(result)
        val project = result!!.project
        assertEquals("My Edit", project.name)
        assertEquals(1080, project.preset.width)
        assertEquals(4, project.clips.size)
        val video = project.clips.first { it.kind == LayerKind.VIDEO }
        assertEquals(5f, video.durationSec, 0.01f)
        assertEquals(15f, video.rotationDeg, 0.01f)
        assertTrue(video.tracks.any { it.property == AnimProperty.POS_X })
        assertTrue(video.effects.any { it.type == "glow" })
        assertTrue(result.report.unsupported.contains("unknownPluginX"))
        assertTrue(result.report.mappedEffects.isNotEmpty())
    }

    // --- AEPX ---

    @Test
    fun aepxImport() {
        val xml = """
            <?xml version="1.0"?>
            <afterEffectsProject>
              <comp name="Main" width="1920" height="1080" frameRate="30">
                <layer name="Camera 1" type="camera" focalLength="50"
                       depthOfField="true" focusDistance="3" aperture="1.8"/>
                <layer name="Spot" type="spot light" intensity="150" coneAngle="40"/>
                <layer name="Hero" type="footage" startTime="0" duration="6"
                       file="hero.mp4" threeD="true">
                  <property name="Position X" value="960">
                    <keyframe time="0" value="960"/>
                    <keyframe time="2" value="1200"/>
                  </property>
                  <property name="Opacity" value="80">
                    <expression>wiggle(2, 10)</expression>
                  </property>
                  <property name="X Rotation" value="30"/>
                  <mask expansion="5">
                    <vertex x="100" y="100" feather="20"/>
                    <vertex x="1800" y="100"/>
                    <vertex x="960" y="900"/>
                  </mask>
                  <effect name="S_Glow">
                    <property name="brightness" value="1.2"/>
                  </effect>
                  <effect name="Trapcode Particular"/>
                </layer>
                <layer name="Null 1" type="null" duration="6"/>
              </comp>
              <comp name="Nested" width="1920" height="1080" frameRate="30">
                <layer name="Inner Text" type="text" duration="4" text="Hi"/>
              </comp>
            </afterEffectsProject>
        """.trimIndent()
        val result = ProjectImporter.importAepx(xml.toByteArray(), "proj.aepx")
        assertNotNull(result)
        val project = result!!.project
        assertEquals(50f, project.camera.focalLengthMm, 0.01f)
        assertTrue(project.camera.dofEnabled)
        assertEquals(1, project.lights.size)
        assertEquals(LightType.SPOT, project.lights.first().type)
        assertEquals(1, project.compositions.size)
        val hero = project.clips.first { it.name == "Hero" }
        assertTrue(hero.is3D)
        assertEquals(30f, hero.rotXDeg, 0.01f)
        assertEquals(3, hero.mask.vertices.size)
        assertEquals("wiggle(2, 10)", hero.expressions["OPACITY"])
        assertTrue(hero.effects.any { it.type == "glow" })
        assertTrue(
            result.report.unsupported.contains("Trapcode Particular")
        )
    }

    // --- RIFX ---

    @Test
    fun rifxPartialImport() {
        val bytes = buildRifx()
        val chunks = ProjectImporter.parseRifx(bytes)
        assertTrue(chunks.isNotEmpty())
        val result = ProjectImporter.importRifx(bytes, "old.aep")
        assertNotNull(result)
        assertTrue(result!!.project.clips.any { it.name == "hero.mp4" })
        assertTrue(result.report.missingMedia.contains("hero.mp4"))
    }

    private fun buildRifx(): ByteArray {
        fun chunk(id: String, data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(id.toByteArray())
            out.write(
                byteArrayOf(
                    (data.size shr 24).toByte(),
                    (data.size shr 16).toByte(),
                    (data.size shr 8).toByte(),
                    data.size.toByte(),
                )
            )
            out.write(data)
            if (data.size % 2 == 1) out.write(0)
            return out.toByteArray()
        }
        val inner = ByteArrayOutputStream()
        inner.write("cdta".toByteArray())
        inner.write(chunk("name", "hero.mp4".toByteArray()))
        inner.write(chunk("name", "ADBE Glow".toByteArray()))
        val list = chunk("LIST", inner.toByteArray())
        val out = ByteArrayOutputStream()
        out.write("RIFX".toByteArray())
        val formSize = 4 + list.size
        out.write(
            byteArrayOf(
                (formSize shr 24).toByte(),
                (formSize shr 16).toByte(),
                (formSize shr 8).toByte(),
                formSize.toByte(),
            )
        )
        out.write("Egg!".toByteArray())
        out.write(list)
        return out.toByteArray()
    }

    // --- ZIP relink ---

    @Test
    fun zipRelinkResolution() {
        val resolved = ProjectImporter.resolveRelink(
            listOf("hero.mp4", "Song.MP3", "logo.png", "gone.mov"),
            listOf(
                "/extracted/Footage/hero.mp4",
                "/extracted/audio/song.mp3",
                "/extracted/logo.jpg",
            ),
        )
        assertEquals("/extracted/Footage/hero.mp4", resolved["hero.mp4"])
        assertEquals("/extracted/audio/song.mp3", resolved["Song.MP3"])
        assertEquals("/extracted/logo.jpg", resolved["logo.png"])
        assertNull(resolved["gone.mov"])
    }

    @Test
    fun collectZipImportRelinks() {
        val aepx = """
            <afterEffectsProject>
              <comp name="Main" width="1920" height="1080" frameRate="30">
                <layer name="hero.mp4" type="footage" duration="5"
                       file="Footage/hero.mp4"/>
                <layer name="missing.mov" type="footage" duration="5"
                       file="Footage/missing.mov"/>
              </comp>
            </afterEffectsProject>
        """.trimIndent()
        val zipBytes = ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use { zip ->
                zip.putNextEntry(ZipEntry("project.aepx"))
                zip.write(aepx.toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("Footage/hero.mp4"))
                zip.write(byteArrayOf(1, 2, 3, 4))
                zip.closeEntry()
            }
        }.toByteArray()
        val extractDir = File(
            System.getProperty("java.io.tmpdir"),
            "vortexae-test-${System.nanoTime()}",
        )
        val result = ProjectImporter.importCollectZip(
            zipBytes, "collect.zip", extractDir,
        )
        assertNotNull(result)
        val hero = result!!.project.clips.first { it.name == "hero.mp4" }
        assertTrue(hero.uri!!.startsWith("file://"))
        assertTrue(File(hero.uri!!.removePrefix("file://")).exists())
        assertTrue(result.report.relinkedMedia.isNotEmpty())
        assertTrue(result.report.missingMedia.contains("missing.mov"))
        extractDir.deleteRecursively()
    }

    // --- Preset bundle ---

    @Test
    fun presetBundleRoundTrip() {
        val clip = Clip(
            kind = LayerKind.TEXT, name = "Title", text = "Hi",
            trackIndex = 0, startSec = 0f, durationSec = 2f,
            colorArgb = 0xFF000000,
            effects = listOf(
                com.vortexae.editor.model.EffectInstance(
                    type = "glow", params = mapOf("intensity" to 2f),
                ),
                com.vortexae.editor.model.EffectInstance(
                    type = "custom", stringParam = "myShader",
                ),
            ),
        )
        val bundle = PresetBundle.fromClip(clip) { name ->
            if (name == "myShader") "void main() { fragColor = vec4(1.0); }"
            else null
        }
        val text = PresetBundle.serialize(bundle)
        assertTrue(text.contains(PresetBundle.FORMAT))
        val restored = PresetBundle.deserialize(text)
        assertNotNull(restored)
        assertEquals(1, restored!!.layerPresets.size)
        assertTrue(
            restored.layerPresets.first().effects.any { it.type == "glow" }
        )
        assertTrue(restored.shaders.containsKey("myShader"))
    }
}
