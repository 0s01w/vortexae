package com.vortexae.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.ProjectPreset
import com.vortexae.editor.storage.LocalProjectStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local Project Manager: portable JSON projects in Documents/VortexAE/Projects,
 * case/accent-insensitive search, favorite presets, 30-day trash.
 */
@Composable
fun ProjectManagerScreen(
    store: LocalProjectStore,
    onOpenProject: (EditorProject) -> Unit,
    onNewProject: (String, ProjectPreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    var refreshTick by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var showTrash by remember { mutableStateOf(false) }
    var showNewDialog by remember { mutableStateOf(false) }

    val projects = remember(refreshTick, query) { store.manager.search(query) }
    val trash = remember(refreshTick, showTrash) {
        if (showTrash) store.manager.listTrash() else emptyList()
    }
    val presets = remember(refreshTick) { store.manager.loadPresets() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(EditorColors.Background)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "VortexAE", color = EditorColors.TextPrimary,
                    fontSize = 26.sp, fontWeight = FontWeight.Bold,
                )
                Text(
                    "Vortex Animation Engine — Desktop-grade VFX on Mobile",
                    color = EditorColors.TextMuted, fontSize = 12.sp,
                )
            }
            TransportButton("+ New Project") { showNewDialog = true }
        }
        Spacer(Modifier.height(14.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search projects (accents optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TransportButton(if (showTrash) "📁 Projects" else "🗑 Trash (30 days)") {
                showTrash = !showTrash
            }
            Text(
                if (showTrash) {
                    "${trash.size} in trash — auto-deleted after 30 days"
                } else {
                    "${projects.size} project(s) on this phone"
                },
                color = EditorColors.TextMuted, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
        Spacer(Modifier.height(10.dp))

        if (!showTrash) {
            // Favorite presets quick row
            val favorites = presets.filter { it.favorite }
            if (favorites.isNotEmpty()) {
                Text("★ Favorite presets", color = EditorColors.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    favorites.forEach { preset ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(EditorColors.PanelRaised)
                                .border(1.dp, EditorColors.Border, RoundedCornerShape(6.dp))
                                .clickable {
                                    onNewProject("Untitled ${preset.name}", preset)
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                preset.label, color = EditorColors.TextPrimary,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (projects.isEmpty()) {
                EmptyHint(
                    if (query.isBlank()) {
                        "Abhi koi project nahi. + New Project se shuru karo."
                    } else {
                        "\"$query\" se koi project nahi mila."
                    }
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(projects, key = { it.id }) { project ->
                    ProjectRow(
                        project = project,
                        onOpen = { onOpenProject(project) },
                        onToggleFavorite = {
                            store.manager.save(project.copy(favorite = !project.favorite))
                            refreshTick++
                        },
                        onDelete = {
                            store.manager.deleteToTrash(project.id)
                            refreshTick++
                        },
                    )
                }
            }
        } else {
            if (trash.isEmpty()) EmptyHint("Trash khaali hai.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(trash, key = { it.project.id }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(EditorColors.Panel)
                            .border(1.dp, EditorColors.Border, RoundedCornerShape(8.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                entry.project.name,
                                color = EditorColors.TextPrimary, fontSize = 14.sp,
                            )
                            Text(
                                "${entry.daysRemaining} din baqi — phir hamesha ke liye delete",
                                color = EditorColors.Warning, fontSize = 11.sp,
                            )
                        }
                        TransportButton("↩ Restore") {
                            store.manager.restoreFromTrash(entry.project.id)
                            refreshTick++
                        }
                    }
                }
            }
        }
    }

    if (showNewDialog) {
        NewProjectDialog(
            presets = presets,
            onDismiss = { showNewDialog = false },
            onCreate = { name, preset ->
                showNewDialog = false
                onNewProject(name, preset)
            },
            onToggleFavoritePreset = { preset ->
                store.manager.toggleFavoritePreset(preset.id)
                refreshTick++
            },
        )
    }
}

@Composable
private fun ProjectRow(
    project: EditorProject,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(EditorColors.Panel)
            .border(1.dp, EditorColors.Border, RoundedCornerShape(8.dp))
            .clickable { onOpen() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(project.preset.backgroundColorArgb))
                .border(1.dp, EditorColors.Border, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("🎬", fontSize = 16.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                project.name, color = EditorColors.TextPrimary,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(
                "${project.preset.label} • ${project.clips.size} layers • " +
                    dateFormat.format(Date(project.modifiedAtMs)),
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
        }
        TransportButton(if (project.favorite) "★" else "☆") { onToggleFavorite() }
        Spacer(Modifier.width(6.dp))
        TransportButton("🗑") { onDelete() }
    }
}

@Composable
private fun NewProjectDialog(
    presets: List<ProjectPreset>,
    onDismiss: () -> Unit,
    onCreate: (String, ProjectPreset) -> Unit,
    onToggleFavoritePreset: (ProjectPreset) -> Unit,
) {
    var name by remember { mutableStateOf("Untitled Project") }
    var selected by remember { mutableStateOf(presets.firstOrNull()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Project") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text("Preset (resolution • fps • background)", fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                presets.forEach { preset ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (preset.id == selected?.id) {
                                    EditorColors.PanelRaised
                                } else {
                                    Color.Transparent
                                }
                            )
                            .clickable { selected = preset }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(20.dp)
                                .height(20.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(preset.backgroundColorArgb))
                                .border(1.dp, EditorColors.Border, RoundedCornerShape(4.dp)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(preset.label, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TransportButton(if (preset.favorite) "★" else "☆") {
                            onToggleFavoritePreset(preset)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { selected?.let { onCreate(name.ifBlank { "Untitled" }, it) } },
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun EmptyHint(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = EditorColors.TextMuted, fontSize = 13.sp)
    }
}
