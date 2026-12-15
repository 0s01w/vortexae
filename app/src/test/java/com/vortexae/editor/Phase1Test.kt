package com.vortexae.editor

import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.TimelineMath
import com.vortexae.editor.storage.ProjectJson
import com.vortexae.editor.storage.ProjectManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase1Test {

    @get:Rule val tempFolder = TemporaryFolder()

    private fun sampleProject(name: String = "Café Vlog \"Final\" — اردو") = EditorProject(
        id = "proj-1",
        name = name,
        createdAtMs = 1000,
        modifiedAtMs = 2000,
        favorite = true,
        clips = listOf(
            Clip(id = "c1", kind = LayerKind.VIDEO, name = "intro.mp4",
                uri = "content://media/external/video/42", trackIndex = 1,
                startSec = 0f, durationSec = 8.5f, sourceStartSec = 1.25f,
                opacity = 0.9f, scale = 1.5f, rotationDeg = -12f),
            Clip(id = "c2", kind = LayerKind.TEXT, name = "Title", text = "Line1\nLine2",
                trackIndex = 2, startSec = 1f, durationSec = 5f),
            Clip(id = "c3", kind = LayerKind.AUDIO, name = "music.mp3",
                uri = "content://media/external/audio/7", trackIndex = 3,
                startSec = 0f, durationSec = 20f, volume = 0.5f),
        ),
        palette = listOf(0xFF112233, 0xFF445566),
    )

    @Test
    fun `project JSON round-trips losslessly`() {
        val original = sampleProject()
        val restored = ProjectJson.deserialize(ProjectJson.serialize(original))
        assertEquals(original, restored)
    }

    @Test
    fun `presets JSON round-trips`() {
        val manager = ProjectManager(File(tempFolder.root, "VortexAE"))
        val presets = manager.toggleFavoritePreset("2k30")
        assertTrue(presets.first { it.id == "2k30" }.favorite)
        val reloaded = ProjectManager(File(tempFolder.root, "VortexAE")).loadPresets()
        assertEquals(presets, reloaded)
    }

    @Test
    fun `search is case and accent insensitive`() {
        val manager = ProjectManager(File(tempFolder.root, "VortexAE"))
        manager.save(sampleProject())
        manager.save(sampleProject("Beach Trip").copy(id = "proj-2"))
        assertEquals(1, manager.search("cafe").size)
        assertEquals(1, manager.search("CAFÉ").size)
        assertEquals(1, manager.search("beach").size)
        assertEquals(2, manager.search("").size)
        assertEquals(0, manager.search("mountain").size)
    }

    @Test
    fun `trash soft-deletes restores and purges after 30 days`() {
        val manager = ProjectManager(File(tempFolder.root, "VortexAE"))
        val now = 1_700_000_000_000L
        manager.save(sampleProject())

        assertTrue(manager.deleteToTrash("proj-1", now))
        assertNull(manager.load("proj-1"))
        val trash = manager.listTrash(now)
        assertEquals(1, trash.size)
        assertEquals(30L, trash[0].daysRemaining)

        // Restore brings it back intact.
        assertTrue(manager.restoreFromTrash("proj-1"))
        assertNotNull(manager.load("proj-1"))
        assertTrue(manager.listTrash(now).isEmpty())

        // Delete again; after 31 days it is purged for good.
        assertTrue(manager.deleteToTrash("proj-1", now))
        val later = now + 31 * ProjectManager.DAY_MS
        assertEquals(1, manager.purgeExpired(later))
        assertFalse(manager.restoreFromTrash("proj-1"))
        assertTrue(manager.listTrash(later).isEmpty())
    }

    @Test
    fun `timeline move snaps edges to playhead`() {
        val clip = Clip(kind = LayerKind.VIDEO, name = "a", trackIndex = 1,
            startSec = 0f, durationSec = 4f)
        // Start edge within threshold of playhead -> snaps exactly.
        assertEquals(5f, TimelineMath.moveClip(clip, 5.2f, playheadSec = 5f).startSec, 0.001f)
        // End edge snaps: start lands at playhead - duration.
        assertEquals(6f, TimelineMath.moveClip(clip, 6.15f, playheadSec = 10f).startSec, 0.001f)
        // Far from playhead: no snap. Never negative.
        assertEquals(2f, TimelineMath.moveClip(clip, 2f, playheadSec = 10f).startSec, 0.001f)
        assertEquals(0f, TimelineMath.moveClip(clip, -3f, playheadSec = 10f).startSec, 0.001f)
    }

    @Test
    fun `trim start moves source offset and respects limits`() {
        val clip = Clip(kind = LayerKind.VIDEO, name = "a", trackIndex = 1,
            startSec = 2f, durationSec = 6f, sourceStartSec = 1f)
        val trimmed = TimelineMath.trimStart(clip, 2f, playheadSec = 100f)
        assertEquals(4f, trimmed.startSec, 0.001f)
        assertEquals(4f, trimmed.durationSec, 0.001f)
        assertEquals(3f, trimmed.sourceStartSec, 0.001f)
        // Cannot trim back past source start.
        val extended = TimelineMath.trimStart(clip, -5f, playheadSec = 100f)
        assertEquals(0f, extended.sourceStartSec, 0.001f)
        assertEquals(1f, extended.startSec, 0.001f)
        // Cannot trim below minimum duration.
        val tiny = TimelineMath.trimEnd(clip, -100f, playheadSec = 100f)
        assertEquals(TimelineMath.MIN_CLIP_SEC, tiny.durationSec, 0.001f)
    }

    @Test
    fun `split creates two clips with correct source offsets`() {
        val clip = Clip(kind = LayerKind.VIDEO, name = "a", trackIndex = 1,
            startSec = 2f, durationSec = 10f, sourceStartSec = 3f)
        val (left, right) = TimelineMath.splitClip(clip, atSec = 6f)!!
        assertEquals(4f, left.durationSec, 0.001f)
        assertEquals(6f, right.startSec, 0.001f)
        assertEquals(6f, right.durationSec, 0.001f)
        assertEquals(7f, right.sourceStartSec, 0.001f)
        assertTrue(left.id != right.id)
        // Too close to edges: no split.
        assertNull(TimelineMath.splitClip(clip, atSec = 2.05f))
        assertNull(TimelineMath.splitClip(clip, atSec = 11.95f))
    }

    @Test
    fun `precision scrub sensitivity scales down to 0_01x`() {
        assertEquals(1f, TimelineMath.scrubSensitivity(0f), 0.001f)
        assertTrue(TimelineMath.scrubSensitivity(200f) < 0.2f)
        assertEquals(0.01f, TimelineMath.scrubSensitivity(100_000f), 0.001f)
        // 100px at 50px/sec, full sensitivity = 2s; far finger = much less.
        assertEquals(2f, TimelineMath.scrubDeltaSec(100f, 0f, 50f), 0.001f)
        assertTrue(TimelineMath.scrubDeltaSec(100f, 400f, 50f) < 0.2f)
    }

    @Test
    fun `palette reorder clamps indices`() {
        val palette = listOf(1L, 2L, 3L, 4L)
        assertEquals(listOf(2L, 3L, 1L, 4L), TimelineMath.movePaletteColor(palette, 0, 2))
        assertEquals(listOf(1L, 2L, 4L, 3L), TimelineMath.movePaletteColor(palette, 2, 99))
        assertEquals(palette, TimelineMath.movePaletteColor(palette, 9, 0))
    }
}
