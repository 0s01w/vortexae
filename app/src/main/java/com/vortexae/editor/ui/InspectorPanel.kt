package com.vortexae.editor.ui

import androidx.compose.foundation.layout.width

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.engine.EngineNative
import com.vortexae.engine.GpuCaps
import com.vortexae.engine.SafeModeReport
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.storage.LocalProjectStore

@Composable
fun InspectorPanel(
    project: EditorProject,
    selectedClip: Clip?,
    onClipChange: (Clip) -> Unit,
    onPaletteChange: (List<Long>) -> Unit,
    gpuCaps: GpuCaps?,
    safeMode: SafeModeReport?,
    storage: LocalProjectStore?,
    modifier: Modifier = Modifier,
    onOpenGraphEditor: () -> Unit = {},
    lutNames: List<String> = emptyList(),
    shaderNames: List<String> = emptyList(),
    onImportLut: () -> Unit = {},
    onExportLut: () -> Unit = {},
    onOpenShaderEditor: () -> Unit = {},
    userLayerPresets: List<com.vortexae.editor.model.LayerPreset> = emptyList(),
    onSaveLayerPreset: (com.vortexae.editor.model.LayerPreset) -> Unit = {},
    scopeData: com.vortexae.editor.media.ScopeData? = null,
    scopesEnabled: Boolean = false,
    onToggleScopes: () -> Unit = {},
    onOpenMaskEditor: () -> Unit = {},
    onPickWhip: (com.vortexae.editor.model.ExpressionLink) -> Unit = {},
    expressionError: String? = null,
    audioAnalyzed: Boolean = false,
    audioAnalyzing: Boolean = false,
    onAnalyzeAudio: () -> Unit = {},
    onAutoBeats: () -> Unit = {},
    onCutSilences: () -> Unit = {},
    onAddAudioLink: (
        com.vortexae.editor.model.AudioBand,
        com.vortexae.editor.model.AnimProperty,
    ) -> Unit = { _, _ -> },
    onRemoveAudioLink: (String) -> Unit = {},
    viewMode: com.vortexae.editor.model.ViewMode =
        com.vortexae.editor.model.ViewMode.ACTIVE_CAMERA,
    onViewMode: (com.vortexae.editor.model.ViewMode) -> Unit = {},
    onProjectChange: (EditorProject) -> Unit = {},
    onImportModel: () -> Unit = {},
    onOpenPuppetEditor: () -> Unit = {},
    onPlanarTrack: () -> Unit = {},
    onOpticalFlowSlowMo: () -> Unit = {},
    vfxStatus: String? = null,
    onImportProject: () -> Unit = {},
    onExportPresetBundle: () -> Unit = {},
    onImportPresetBundle: () -> Unit = {},
    onSharePresetBundle: () -> Unit = {},
) {
    Column(
        modifier = modifier
            .background(EditorColors.Panel)
            .border(1.dp, EditorColors.Border)
            .verticalScroll(rememberScrollState()),
    ) {
        PanelHeader("Inspector")

        Section("Clip") {
            if (selectedClip == null) {
                MutedText("Timeline par koi clip select karo.")
            } else {
                LabelValue("Name", selectedClip.name)
                LabelValue("Kind", selectedClip.kind.name)
                LabelValue(
                    "Range",
                    "%.2fs – %.2fs".format(selectedClip.startSec, selectedClip.endSec),
                )
                if (selectedClip.kind == LayerKind.TEXT) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = selectedClip.text ?: "",
                        onValueChange = { onClipChange(selectedClip.copy(text = it)) },
                        label = { Text("Text") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(8.dp))
                PropertySlider("Position X", selectedClip.posX, -1f..1f) {
                    onClipChange(selectedClip.copy(posX = it))
                }
                PropertySlider("Position Y", selectedClip.posY, -1f..1f) {
                    onClipChange(selectedClip.copy(posY = it))
                }
                PropertySlider("Position Z", selectedClip.posZ, -0.9f..3f) {
                    onClipChange(selectedClip.copy(posZ = it))
                }
                PropertySlider("Opacity", selectedClip.opacity, 0f..1f) {
                    onClipChange(selectedClip.copy(opacity = it))
                }
                PropertySlider("Scale", selectedClip.scale, 0.25f..3f) {
                    onClipChange(selectedClip.copy(scale = it))
                }
                PropertySlider("Rotation", selectedClip.rotationDeg, -180f..180f) {
                    onClipChange(selectedClip.copy(rotationDeg = it))
                }
                if (selectedClip.kind == LayerKind.AUDIO) {
                    PropertySlider("Volume", selectedClip.volume, 0f..1.5f) {
                        onClipChange(selectedClip.copy(volume = it))
                    }
                }
            }
        }

        if (selectedClip != null) {
            Section("Animation") {
                val keyCount = selectedClip.tracks.sumOf { it.keyframes.size }
                MutedText(
                    if (keyCount == 0) {
                        "Koi keyframe nahi — graph editor mein X/Y/Z animate karo."
                    } else {
                        "$keyCount keyframes • " +
                            selectedClip.tracks.joinToString(", ") {
                                "${it.property.label} ◆${it.keyframes.size}"
                            }
                    }
                )
                Spacer(Modifier.height(6.dp))
                TransportButton("📈 Graph Editor (Value + Speed)") {
                    onOpenGraphEditor()
                }
            }
            Section("VFX Effects") {
                EffectsPanel(
                    clip = selectedClip,
                    lutNames = lutNames,
                    shaderNames = shaderNames,
                    onClipChange = onClipChange,
                    onImportLut = onImportLut,
                    onExportLut = onExportLut,
                    onOpenShaderEditor = onOpenShaderEditor,
                    onSaveLayerPreset = onSaveLayerPreset,
                    userLayerPresets = userLayerPresets,
                )
            }
        }

        Section("Compositing") {
            if (selectedClip == null) {
                MutedText("Layer select karo — parent, matte, mask yahan hain.")
            } else {
                CompositingPanel(
                    clip = selectedClip,
                    project = project,
                    onClipChange = onClipChange,
                    onOpenMaskEditor = onOpenMaskEditor,
                )
            }
        }

        Section("Expressions & Pick-Whip") {
            if (selectedClip == null) {
                MutedText("Layer select karo — wiggle/loopOut/pick-whip yahan.")
            } else {
                ExpressionsPanel(
                    clip = selectedClip,
                    project = project,
                    onClipChange = onClipChange,
                    onPickWhip = onPickWhip,
                    expressionError = expressionError,
                )
            }
        }

        Section("Audio Beat-Sync") {
            if (selectedClip == null) {
                MutedText("Audio layer select karo.")
            } else {
                AudioPanel(
                    clip = selectedClip,
                    project = project,
                    analyzed = audioAnalyzed,
                    analyzing = audioAnalyzing,
                    beatCount = project.beatMarkers.size,
                    onAnalyze = onAnalyzeAudio,
                    onAutoBeats = onAutoBeats,
                    onCutSilences = onCutSilences,
                    onAddAudioLink = onAddAudioLink,
                    onRemoveAudioLink = onRemoveAudioLink,
                )
            }
        }

        Section("3D Workspace") {
            Scene3DPanel(
                clip = selectedClip,
                project = project,
                viewMode = viewMode,
                onViewMode = onViewMode,
                onClipChange = onClipChange,
                onProjectChange = onProjectChange,
                onImportModel = onImportModel,
            )
        }

        Section("VFX Tools") {
            VfxToolsPanel(
                clip = selectedClip,
                status = vfxStatus,
                onOpenPuppetEditor = onOpenPuppetEditor,
                onPlanarTrack = onPlanarTrack,
                onOpticalFlowSlowMo = onOpticalFlowSlowMo,
                onClearCornerPin = {
                    selectedClip?.let {
                        onClipChange(it.copy(cornerPin = emptyList()))
                    }
                },
            )
        }

        Section("Import & Preset Sharing") {
            MutedText(
                "Alight .xml • AE .aepx/.aep/.ffx • Collect Files .zip"
            )
            TransportButton("📥 Project import karo") { onImportProject() }
            Spacer(Modifier.height(6.dp))
            MutedText(
                "Preset bundle (.vaepreset/.json) — WhatsApp/Telegram/Discord"
            )
            Row {
                TransportButton("Export bundle") { onExportPresetBundle() }
                Spacer(Modifier.width(6.dp))
                TransportButton("Share") { onSharePresetBundle() }
                Spacer(Modifier.width(6.dp))
                TransportButton("Import bundle") { onImportPresetBundle() }
            }
        }

        Section("Color Scopes") {
            TransportButton(
                if (scopesEnabled) "● Scopes ON" else "Scopes OFF"
            ) { onToggleScopes() }
            if (scopesEnabled) {
                Spacer(Modifier.height(8.dp))
                ScopesView(scopeData)
            }
        }

        Section("Color") {
            ColorPalette(
                palette = project.palette,
                currentColor = selectedClip?.colorArgb ?: project.preset.backgroundColorArgb,
                onApply = { color ->
                    selectedClip?.let { onClipChange(it.copy(colorArgb = color)) }
                },
                onSaveCurrent = {
                    val color = selectedClip?.colorArgb ?: return@ColorPalette
                    if (color !in project.palette) {
                        onPaletteChange(project.palette + color)
                    }
                },
                onReorder = { from, to ->
                    onPaletteChange(
                        com.vortexae.editor.model.TimelineMath
                            .movePaletteColor(project.palette, from, to)
                    )
                },
                onDelete = { index ->
                    onPaletteChange(
                        project.palette.filterIndexed { i, _ -> i != index }
                    )
                },
            )
        }

        Section("GPU & Auto-Safe Mode") {
            if (gpuCaps == null) {
                MutedText("Probing GPU…")
            } else {
                LabelValue("Vendor", gpuCaps.vendorKind)
                LabelValue("Renderer", gpuCaps.renderer.ifBlank { "—" })
                LabelValue("Max texture", "${gpuCaps.maxTextureSize}px")
                LabelValue(
                    "highp fragment",
                    if (gpuCaps.highpFragmentSupported) {
                        "yes (${gpuCaps.highpFragmentPrecisionBits} bits)"
                    } else "no",
                )
                LabelValue("Engine", EngineNative.engineVersion())
            }
            if (safeMode != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (safeMode.enabled) "⚠ Auto-Safe Mode ON" else "✓ Full quality",
                    color = if (safeMode.enabled) {
                        EditorColors.Warning
                    } else {
                        EditorColors.Accent
                    },
                    fontSize = 12.sp,
                )
                safeMode.reasons.forEach { MutedText("• $it") }
            }
        }

        Section("Local Storage") {
            if (storage == null) {
                MutedText("—")
            } else {
                MutedText("Documents/VortexAE/Projects")
                LabelValue("Projects", storage.projectsDir.absolutePath)
                LabelValue("Exports", storage.exportsDir.absolutePath)
                MutedText("100% local-first • no account • no INTERNET permission")
                MutedText("Cloud/AI (future): BYOK — your own API key only.")
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun PanelHeader(title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(EditorColors.PanelHeader)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(title, color = EditorColors.TextPrimary, fontSize = 13.sp)
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
        Text(title, color = EditorColors.TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun LabelValue(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label, color = EditorColors.TextMuted, fontSize = 11.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            value, color = EditorColors.TextPrimary, fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun MutedText(text: String) {
    Text(text, color = EditorColors.TextMuted, fontSize = 11.sp)
}

@Composable
private fun PropertySlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, color = EditorColors.TextSecondary, fontSize = 11.sp,
                modifier = Modifier.weight(1f))
            Text("%.2f".format(value), color = EditorColors.TextPrimary, fontSize = 11.sp)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
