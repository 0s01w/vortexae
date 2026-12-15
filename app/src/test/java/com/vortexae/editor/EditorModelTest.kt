package com.vortexae.editor

import com.vortexae.editor.model.LayoutMode
import com.vortexae.editor.model.formatTimecode
import com.vortexae.editor.model.layoutModeForWidth
import com.vortexae.editor.storage.LocalProjectStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EditorModelTest {

    @get:Rule val tempFolder = TemporaryFolder()

    @Test
    fun `layout breakpoints cover phone tablet and DeX`() {
        assertEquals(LayoutMode.COMPACT, layoutModeForWidth(360f))
        assertEquals(LayoutMode.MEDIUM, layoutModeForWidth(600f))
        assertEquals(LayoutMode.EXPANDED, layoutModeForWidth(840f))
        assertEquals(LayoutMode.EXPANDED, layoutModeForWidth(1920f))
    }

    @Test
    fun `timecode formats at 30fps`() {
        assertEquals("00:00:00:00", formatTimecode(0f))
        assertEquals("00:01:05:15", formatTimecode(65.5f))
        assertEquals("01:00:00:00", formatTimecode(3600f))
    }

    @Test
    fun `local store creates VortexAE layout on disk`() {
        val store = LocalProjectStore.fromRoot(File(tempFolder.root, "VortexAE"))
        assertTrue(store.projectsDir.isDirectory)
        assertTrue(store.trashDir.isDirectory)
        assertTrue(store.cacheDir.isDirectory)
        assertTrue(store.exportsDir.isDirectory)
    }
}
