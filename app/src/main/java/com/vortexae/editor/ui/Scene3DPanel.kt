package com.vortexae.editor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vortexae.editor.importer.ImportReport
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.Light3D
import com.vortexae.editor.model.LightType
import com.vortexae.editor.model.PuppetPin
import com.vortexae.editor.model.ViewMode
import kotlin.math.hypot

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Text(
        "$label: ${"%.2f".format(value)}",
        color = EditorColors.TextSecondary, fontSize = 11.sp,
    )
    Slider(value = value, onValueChange = onChange, valueRange = range)
}

/** 3D workspace controls: layer 3D, camera + DOF, lights, material. */
@Composable
fun Scene3DPanel(
    clip: Clip?,
    project: EditorProject,
    viewMode: ViewMode,
    onViewMode: (ViewMode) -> Unit,
    onClipChange: (Clip) -> Unit,
    onProjectChange: (EditorProject) -> Unit,
    onImportModel: () -> Unit,
) {
    Text("View:", color = EditorColors.TextSecondary, fontSize = 11.sp)
    Row {
        for (mode in ViewMode.entries) {
            TransportButton(
                if (viewMode == mode) "✓ ${mode.label}" else mode.label,
            ) { onViewMode(mode) }
            Spacer(Modifier.width(4.dp))
        }
    }
    Spacer(Modifier.height(6.dp))
    if (clip != null) {
        Row {
            TransportButton(
                if (clip.is3D) "✓ 3D Layer ON" else "3D Layer banao",
            ) { onClipChange(clip.copy(is3D = !clip.is3D)) }
            Spacer(Modifier.width(6.dp))
            TransportButton("🧊 .glb/.obj model") { onImportModel() }
        }
        if (clip.is3D || clip.kind.name == "MODEL3D") {
            LabeledSlider("Rotation X°", clip.rotXDeg, -180f..180f) {
                onClipChange(clip.copy(rotXDeg = it))
            }
            LabeledSlider("Rotation Y°", clip.rotYDeg, -180f..180f) {
                onClipChange(clip.copy(rotYDeg = it))
            }
            LabeledSlider("Position Z", clip.posZ, -2f..2f) {
                onClipChange(clip.copy(posZ = it))
            }
        }
        if (clip.kind.name == "TEXT") {
            LabeledSlider("Extrude depth (3D text)", clip.extrudeDepth, 0f..0.6f) {
                onClipChange(clip.copy(extrudeDepth = it))
            }
        }
        LabeledSlider("PBR Metallic", clip.material.metallic, 0f..1f) {
            onClipChange(
                clip.copy(material = clip.material.copy(metallic = it))
            )
        }
        LabeledSlider("PBR Roughness", clip.material.roughness, 0f..1f) {
            onClipChange(
                clip.copy(material = clip.material.copy(roughness = it))
            )
        }
        Row {
            Text("Base color:", color = EditorColors.TextMuted, fontSize = 10.sp)
            Spacer(Modifier.width(6.dp))
            for (color in listOf(
                0xFF4CC9F0, 0xFFFFC312, 0xFFFF6B6B, 0xFF2ED573, 0xFFFFFFFF,
            )) {
                TransportButton(if (clip.material.baseColorArgb == color) "✓" else "●") {
                    onClipChange(
                        clip.copy(
                            material = clip.material.copy(baseColorArgb = color)
                        )
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Text("🎥 Camera", color = EditorColors.TextSecondary, fontSize = 12.sp)
    val camera = project.camera
    LabeledSlider("Focal length mm", camera.focalLengthMm, 14f..135f) {
        onProjectChange(
            project.copy(camera = camera.copy(focalLengthMm = it))
        )
    }
    LabeledSlider("Camera Z", camera.z, -5f..-0.5f) {
        onProjectChange(project.copy(camera = camera.copy(z = it)))
    }
    LabeledSlider("Camera Rot X°", camera.rotXDeg, -60f..60f) {
        onProjectChange(project.copy(camera = camera.copy(rotXDeg = it)))
    }
    LabeledSlider("Camera Rot Y°", camera.rotYDeg, -60f..60f) {
        onProjectChange(project.copy(camera = camera.copy(rotYDeg = it)))
    }
    Row {
        TransportButton(
            if (camera.dofEnabled) "✓ Depth of Field ON" else "Depth of Field",
        ) {
            onProjectChange(
                project.copy(camera = camera.copy(dofEnabled = !camera.dofEnabled))
            )
        }
    }
    if (camera.dofEnabled) {
        LabeledSlider("Focus distance", camera.focusDistance, 0.5f..5f) {
            onProjectChange(
                project.copy(camera = camera.copy(focusDistance = it))
            )
        }
        LabeledSlider("Aperture f/", camera.aperture, 0.7f..16f) {
            onProjectChange(
                project.copy(camera = camera.copy(aperture = it))
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text("💡 Lights (${project.lights.size})", color = EditorColors.TextSecondary, fontSize = 12.sp)
    Row {
        TransportButton("＋ Point") {
            onProjectChange(
                project.copy(
                    lights = project.lights + Light3D(
                        name = "Point ${project.lights.size + 1}",
                        type = LightType.POINT,
                    )
                )
            )
        }
        Spacer(Modifier.width(4.dp))
        TransportButton("＋ Spot") {
            onProjectChange(
                project.copy(
                    lights = project.lights + Light3D(
                        name = "Spot ${project.lights.size + 1}",
                        type = LightType.SPOT,
                    )
                )
            )
        }
        Spacer(Modifier.width(4.dp))
        TransportButton("＋ Ambient") {
            onProjectChange(
                project.copy(
                    lights = project.lights + Light3D(
                        name = "Ambient ${project.lights.size + 1}",
                        type = LightType.AMBIENT, intensity = 0.5f,
                    )
                )
            )
        }
    }
    for (light in project.lights) {
        Row {
            Text(
                "${light.name} (${light.type.name})",
                color = EditorColors.TextPrimary, fontSize = 11.sp,
            )
            Spacer(Modifier.width(6.dp))
            TransportButton(
                if (light.castsShadow) "✓ Shadow" else "Shadow",
            ) {
                onProjectChange(
                    project.copy(
                        lights = project.lights.map {
                            if (it.id == light.id) {
                                it.copy(castsShadow = !it.castsShadow)
                            } else it
                        }
                    )
                )
            }
            Spacer(Modifier.width(4.dp))
            TransportButton("✕") {
                onProjectChange(
                    project.copy(
                        lights = project.lights.filter { it.id != light.id }
                    )
                )
            }
        }
        LabeledSlider("${light.name} intensity", light.intensity, 0f..3f) { value ->
            onProjectChange(
                project.copy(
                    lights = project.lights.map {
                        if (it.id == light.id) it.copy(intensity = value) else it
                    }
                )
            )
        }
        if (light.type != LightType.AMBIENT) {
            LabeledSlider("${light.name} X", light.x, -1f..1f) { value ->
                onProjectChange(
                    project.copy(
                        lights = project.lights.map {
                            if (it.id == light.id) it.copy(x = value) else it
                        }
                    )
                )
            }
            LabeledSlider("${light.name} Y", light.y, -1f..1f) { value ->
                onProjectChange(
                    project.copy(
                        lights = project.lights.map {
                            if (it.id == light.id) it.copy(y = value) else it
                        }
                    )
                )
            }
        }
        if (light.type == LightType.SPOT) {
            LabeledSlider("${light.name} cone°", light.coneAngleDeg, 5f..90f) { value ->
                onProjectChange(
                    project.copy(
                        lights = project.lights.map {
                            if (it.id == light.id) {
                                it.copy(coneAngleDeg = value)
                            } else it
                        }
                    )
                )
            }
        }
    }
}

/** VFX tools: puppet pins, planar tracker, optical flow. */
@Composable
fun VfxToolsPanel(
    clip: Clip?,
    status: String?,
    onOpenPuppetEditor: () -> Unit,
    onPlanarTrack: () -> Unit,
    onOpticalFlowSlowMo: () -> Unit,
    onClearCornerPin: () -> Unit,
) {
    if (clip == null) {
        Text(
            "Layer select karo — puppet, planar track, slow-mo yahan hain.",
            color = EditorColors.TextMuted, fontSize = 10.sp,
        )
        return
    }
    Row {
        TransportButton(
            if (clip.puppetPins.isEmpty()) "📌 Puppet Pins"
            else "📌 Pins (${clip.puppetPins.size})",
        ) { onOpenPuppetEditor() }
    }
    Spacer(Modifier.height(6.dp))
    Row {
        TransportButton("🎯 Planar Track (corner pin)") { onPlanarTrack() }
        if (clip.cornerPin.size == 8) {
            Spacer(Modifier.width(4.dp))
            TransportButton("Corner pin hatao") { onClearCornerPin() }
        }
    }
    Text(
        "Video layer par chalega: 4 corners track karke is layer ko " +
            "surface par chipka dega.",
        color = EditorColors.TextMuted, fontSize = 10.sp,
    )
    Spacer(Modifier.height(6.dp))
    TransportButton("🐌 Optical Flow Slow-Mo (2x frames)") {
        onOpticalFlowSlowMo()
    }
    Text(
        "Twixtor-style: beech wale frames flow se bante hain. " +
            "Low-RAM/Mali par auto downscale.",
        color = EditorColors.TextMuted, fontSize = 10.sp,
    )
    if (status != null) {
        Text(status, color = EditorColors.Accent, fontSize = 10.sp)
    }
}

/** Puppet pin editor: tap add pin, drag to warp. */
@Composable
fun PuppetEditorDialog(
    clip: Clip,
    canvasAspect: Float,
    onDismiss: () -> Unit,
    onSave: (List<PuppetPin>) -> Unit,
) {
    var pins by remember(clip.id) { mutableStateOf(clip.puppetPins) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(EditorColors.Background)
                .padding(16.dp),
        ) {
            Text(
                "📌 Puppet Pins — ${clip.name}",
                color = EditorColors.TextPrimary, fontSize = 16.sp,
            )
            Text(
                "Tap = pin lagao • pin drag = mesh warp (character/hair/cloth)",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
            Spacer(Modifier.height(10.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(canvasAspect)
                    .background(Color(0xFF1A1D26), RoundedCornerShape(8.dp))
                    .border(1.dp, EditorColors.Border, RoundedCornerShape(8.dp))
                    .pointerInput(pins) {
                        detectTapGestures { offset ->
                            val nx = offset.x / size.width
                            val ny = offset.y / size.height
                            val near = pins.any { pin ->
                                hypot(
                                    pin.x * size.width - offset.x,
                                    pin.y * size.height - offset.y,
                                ) < 40f
                            }
                            if (!near) {
                                pins = pins + PuppetPin(restX = nx, restY = ny)
                            }
                        }
                    }
                    .pointerInput(pins) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val index = pins.indexOfFirst { pin ->
                                hypot(
                                    pin.x * size.width - change.position.x,
                                    pin.y * size.height - change.position.y,
                                ) < 56f
                            }
                            if (index >= 0) {
                                val updated = pins.toMutableList()
                                val pin = updated[index]
                                updated[index] = pin.copy(
                                    x = (pin.x + dragAmount.x / size.width)
                                        .coerceIn(0f, 1f),
                                    y = (pin.y + dragAmount.y / size.height)
                                        .coerceIn(0f, 1f),
                                )
                                pins = updated
                            }
                        }
                    },
            ) {
                // Mesh grid preview
                val grid = 12
                for (i in 0..grid) {
                    val x = size.width * i / grid
                    drawLine(
                        Color.White.copy(alpha = 0.12f),
                        Offset(x, 0f), Offset(x, size.height), 1f,
                    )
                    val y = size.height * i / grid
                    drawLine(
                        Color.White.copy(alpha = 0.12f),
                        Offset(0f, y), Offset(size.width, y), 1f,
                    )
                }
                for (pin in pins) {
                    val rest = Offset(pin.restX * size.width, pin.restY * size.height)
                    val moved = Offset(pin.x * size.width, pin.y * size.height)
                    drawLine(EditorColors.Accent, rest, moved, 2f)
                    drawCircle(Color.White.copy(alpha = 0.5f), 7f, rest)
                    drawCircle(Color(0xFFFFC312), 11f, moved)
                    drawCircle(Color.Black, 4f, moved)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Pins: ${pins.size}",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
            Row {
                TransportButton("Reset positions") {
                    pins = pins.map { it.copy(x = it.restX, y = it.restY) }
                }
                Spacer(Modifier.width(6.dp))
                TransportButton("Saare pins hatao") { pins = emptyList() }
            }
            Spacer(Modifier.weight(1f))
            Row {
                TransportButton("Cancel") { onDismiss() }
                Spacer(Modifier.weight(1f))
                TransportButton("💾 Pins save karo") { onSave(pins) }
            }
        }
    }
}

/** Import compatibility report dialog. */
@Composable
fun ImportReportDialog(
    report: ImportReport,
    onDismiss: () -> Unit,
    onRelinkMissing: () -> Unit,
    onReplaceWithShader: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .background(EditorColors.Panel, RoundedCornerShape(10.dp))
                .padding(16.dp),
        ) {
            Text(
                "📥 Import Report — ${report.sourceName}",
                color = EditorColors.TextPrimary, fontSize = 15.sp,
            )
            Text(
                report.summary,
                color = EditorColors.Accent, fontSize = 11.sp,
            )
            Spacer(Modifier.height(8.dp))
            if (report.nativeItems.isNotEmpty()) {
                Text("✓ Natively imported:", color = EditorColors.TextSecondary, fontSize = 12.sp)
                for (item in report.nativeItems.take(12)) {
                    Text("• $item", color = EditorColors.TextMuted, fontSize = 10.sp)
                }
                if (report.nativeItems.size > 12) {
                    Text(
                        "… aur ${report.nativeItems.size - 12}",
                        color = EditorColors.TextMuted, fontSize = 10.sp,
                    )
                }
            }
            if (report.mappedEffects.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("🎛 GLSL-mapped effects:", color = EditorColors.TextSecondary, fontSize = 12.sp)
                for (item in report.mappedEffects.distinct().take(10)) {
                    Text("• $item", color = EditorColors.TextMuted, fontSize = 10.sp)
                }
            }
            if (report.relinkedMedia.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("🔗 Auto-relinked:", color = EditorColors.TextSecondary, fontSize = 12.sp)
                for (item in report.relinkedMedia.take(8)) {
                    Text("• $item", color = EditorColors.TextMuted, fontSize = 10.sp)
                }
            }
            if (report.missingMedia.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "⚠ Missing media (${report.missingMedia.size}):",
                    color = Color(0xFFFFB454), fontSize = 12.sp,
                )
                for (item in report.missingMedia.take(8)) {
                    Text("• $item", color = EditorColors.TextMuted, fontSize = 10.sp)
                }
                TransportButton("🖼 Gallery se relink karo") { onRelinkMissing() }
            }
            if (report.unsupported.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "✕ Unsupported plugins (${report.unsupported.size}):",
                    color = Color(0xFFFF6B6B), fontSize = 12.sp,
                )
                for (item in report.unsupported.take(10)) {
                    Text("• $item", color = EditorColors.TextMuted, fontSize = 10.sp)
                }
                TransportButton("Custom .glsl shader se replace karo") {
                    onReplaceWithShader()
                }
            }
            Spacer(Modifier.height(10.dp))
            Row {
                Spacer(Modifier.weight(1f))
                TransportButton("Theek hai") { onDismiss() }
            }
        }
    }
}
