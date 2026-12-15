package com.vortexae.editor.storage

import com.vortexae.editor.model.BuiltInPresets
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.ProjectPreset
import java.io.File
import java.text.Normalizer

data class TrashEntry(
    val project: EditorProject,
    val deletedAtMs: Long,
    val daysRemaining: Long,
)

/**
 * Local Project Manager. Layout under [rootDir] (Documents/VortexAE):
 *   Projects/<id>.vae   portable project files (JSON inside)
 *   Trash/<id>.vae + <id>.trash.json   soft-deleted, purged after 30 days
 *   presets.vaepreset    user presets + favorites
 *   Exports/  Cache/
 */
class ProjectManager(val rootDir: File) {
    val projectsDir = File(rootDir, "Projects")
    val trashDir = File(rootDir, "Trash")
    val exportsDir = File(rootDir, "Exports")
    val cacheDir = File(rootDir, "Cache")
    private val presetsFile = File(rootDir, "presets.$PRESET_EXTENSION")

    init {
        listOf(projectsDir, trashDir, exportsDir, cacheDir).forEach { it.mkdirs() }
    }

    // ---- Projects -------------------------------------------------------
    fun save(project: EditorProject): EditorProject {
        val saved = project.copy(modifiedAtMs = System.currentTimeMillis())
        projectFile(saved.id).writeText(ProjectJson.serialize(saved))
        return saved
    }

    fun load(id: String): EditorProject? {
        val file = projectFile(id)
        if (!file.isFile) return null
        return runCatching { ProjectJson.deserialize(file.readText()) }.getOrNull()
    }

    fun listProjects(): List<EditorProject> =
        projectsDir.listFiles { f -> f.extension == PROJECT_EXTENSION }
            ?.mapNotNull { runCatching { ProjectJson.deserialize(it.readText()) }.getOrNull() }
            ?.sortedWith(compareByDescending<EditorProject> { it.favorite }
                .thenByDescending { it.modifiedAtMs })
            ?: emptyList()

    /** Case- and accent-insensitive search ("cafe" finds "Café Vlog"). */
    fun search(query: String): List<EditorProject> {
        val needle = normalize(query)
        if (needle.isBlank()) return listProjects()
        return listProjects().filter { normalize(it.name).contains(needle) }
    }

    // ---- Trash (30-day soft delete) ------------------------------------
    fun deleteToTrash(id: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val source = projectFile(id)
        if (!source.isFile) return false
        val target = File(trashDir, "$id.$PROJECT_EXTENSION")
        source.copyTo(target, overwrite = true)
        source.delete()
        File(trashDir, "$id.trash.json").writeText(
            """{"deletedAtMs": $nowMs}""" + "\n"
        )
        return true
    }

    fun listTrash(nowMs: Long = System.currentTimeMillis()): List<TrashEntry> {
        purgeExpired(nowMs)
        return trashDir.listFiles { f -> f.extension == PROJECT_EXTENSION }?.mapNotNull { file ->
            val project = runCatching {
                ProjectJson.deserialize(file.readText())
            }.getOrNull() ?: return@mapNotNull null
            val deletedAt = readDeletedAt(project.id)
            val remainingMs = deletedAt + TRASH_RETENTION_MS - nowMs
            TrashEntry(project, deletedAt, (remainingMs / DAY_MS).coerceAtLeast(0))
        }?.sortedByDescending { it.deletedAtMs } ?: emptyList()
    }

    fun restoreFromTrash(id: String): Boolean {
        val source = File(trashDir, "$id.$PROJECT_EXTENSION")
        if (!source.isFile) return false
        source.copyTo(projectFile(id), overwrite = true)
        source.delete()
        File(trashDir, "$id.trash.json").delete()
        return true
    }

    /** Permanently delete trash entries older than 30 days. Returns count. */
    fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int {
        var purged = 0
        trashDir.listFiles { f -> f.name.endsWith(".trash.json") }?.forEach { meta ->
            val id = meta.name.removeSuffix(".trash.json")
            if (readDeletedAt(id) + TRASH_RETENTION_MS <= nowMs) {
                File(trashDir, "$id.$PROJECT_EXTENSION").delete()
                meta.delete()
                purged++
            }
        }
        return purged
    }

    private fun readDeletedAt(id: String): Long {
        val meta = File(trashDir, "$id.trash.json")
        if (!meta.isFile) return 0L
        val match = Regex("\"deletedAtMs\"\\s*:\\s*(\\d+)").find(meta.readText())
        return match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    }

    // ---- Presets ---------------------------------------------------------
    fun loadPresets(): List<ProjectPreset> {
        if (!presetsFile.isFile) return BuiltInPresets.ALL
        val loaded = runCatching {
            ProjectJson.deserializePresets(presetsFile.readText())
        }.getOrDefault(emptyList())
        return loaded.ifEmpty { BuiltInPresets.ALL }
    }

    fun savePresets(presets: List<ProjectPreset>) {
        presetsFile.writeText(ProjectJson.serializePresets(presets))
    }

    fun toggleFavoritePreset(presetId: String): List<ProjectPreset> {
        val updated = loadPresets().map {
            if (it.id == presetId) it.copy(favorite = !it.favorite) else it
        }
        savePresets(updated)
        return updated
    }

    fun addPreset(preset: ProjectPreset): List<ProjectPreset> {
        val updated = loadPresets().filter { it.id != preset.id } + preset
        savePresets(updated)
        return updated
    }

    private fun projectFile(id: String): File {
        require(id.matches(ID_REGEX)) { "Invalid project id: $id" }
        return File(projectsDir, "$id.$PROJECT_EXTENSION")
    }

    companion object {
        /** VortexAE project file extension (portable JSON inside). */
        const val PROJECT_EXTENSION = "vae"
        /** VortexAE preset file extension. */
        const val PRESET_EXTENSION = "vaepreset"
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val TRASH_RETENTION_MS = 30 * DAY_MS
        private val ID_REGEX = Regex("[A-Za-z0-9_-]{1,80}")

        /** Lowercase + strip accents/diacritics for forgiving search. */
        fun normalize(text: String): String {
            val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
            return decomposed.replace(Regex("\\p{Mn}+"), "").lowercase().trim()
        }
    }
}
