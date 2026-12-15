package com.vortexae.editor.storage

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Local-first storage root: Documents/VortexAE (Projects, Trash, Exports, Cache).
 *
 * Android scoped storage: the public Documents folder is not directly
 * writable without a user-picked SAF folder, so the app uses its
 * app-specific external Documents directory
 * (Android/data/<pkg>/files/Documents/VortexAE) — still plain files on the
 * phone, visible in file managers, no permission or account needed.
 * Project JSON files are portable: copy them anywhere and they reopen.
 */
class LocalProjectStore private constructor(val rootDir: File) {

    val manager = ProjectManager(rootDir)
    val projectsDir: File get() = manager.projectsDir
    val trashDir: File get() = manager.trashDir
    val cacheDir: File get() = manager.cacheDir
    val exportsDir: File get() = manager.exportsDir
    val lutsDir: File = File(rootDir, "LUTs").apply { mkdirs() }
    val shadersDir: File = File(rootDir, "Shaders").apply { mkdirs() }

    companion object {
        fun fromContext(context: Context): LocalProjectStore {
            val documents = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                ?: File(context.filesDir, "Documents")
            return LocalProjectStore(File(documents, "VortexAE"))
        }

        /** For unit tests / desktop tooling. */
        fun fromRoot(root: File): LocalProjectStore = LocalProjectStore(root)
    }
}
