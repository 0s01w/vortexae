package com.vortexae.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.AudioBand
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.ExpressionLink
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.MatteType
import kotlin.math.roundToInt

/** Compositing controls: parent (null), track matte, mask entry. */
@Composable
fun CompositingPanel(
    clip: Clip,
    project: EditorProject,
    onClipChange: (Clip) -> Unit,
    onOpenMaskEditor: () -> Unit,
) {
    Text("Parent (Null)", color = EditorColors.TextSecondary, fontSize = 11.sp)
    Row {
        TransportButton("None") { onClipChange(clip.copy(parentId = null)) }
        Spacer(Modifier.width(6.dp))
        for (candidate in project.clips.filter {
            it.kind == LayerKind.NULL && it.id != clip.id
        }.take(4)) {
            TransportButton(
                if (clip.parentId == candidate.id) "✓ ${candidate.name}"
                else candidate.name,
            ) { onClipChange(clip.copy(parentId = candidate.id)) }
            Spacer(Modifier.width(6.dp))
        }
    }
    if (project.clips.none { it.kind == LayerKind.NULL }) {
        Text(
            "Null layer add karo (timeline ke upar + Null), phir parent banao.",
            color = EditorColors.TextMuted, fontSize = 10.sp,
        )
    }
    Spacer(Modifier.height(8.dp))
    Text("Track Matte", color = EditorColors.TextSecondary, fontSize = 11.sp)
    Row {
        for (type in MatteType.entries) {
            TransportButton(
                if (clip.matteType == type) "✓ ${type.label}" else type.label,
            ) { onClipChange(clip.copy(matteType = type)) }
            Spacer(Modifier.width(4.dp))
        }
    }
    if (clip.matteType != MatteType.NONE) {
        Spacer(Modifier.height(4.dp))
        Text("Matte source layer:", color = EditorColors.TextMuted, fontSize = 10.sp)
        Row {
            for (candidate in project.clips.filter {
                it.id != clip.id && it.kind != LayerKind.AUDIO
            }.take(5)) {
                TransportButton(
                    if (clip.matteSourceId == candidate.id) {
                        "✓ ${candidate.name.take(10)}"
                    } else candidate.name.take(10),
                ) { onClipChange(clip.copy(matteSourceId = candidate.id)) }
                Spacer(Modifier.width(4.dp))
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row {
        TransportButton(
            if (clip.mask.isEmpty) "✒ Pen Mask banao"
            else "✒ Mask edit (${clip.mask.vertices.size} points)",
        ) { onOpenMaskEditor() }
        if (!clip.mask.isEmpty) {
            Spacer(Modifier.width(6.dp))
            TransportButton("Mask hatao") {
                onClipChange(clip.copy(mask = com.vortexae.editor.model.MaskPath()))
            }
        }
    }
    if (clip.kind == LayerKind.PRECOMP) {
        val comp = project.compositions.firstOrNull { it.id == clip.compId }
        Text(
            "Pre-comp: ${comp?.name ?: "?"} (${comp?.clips?.size ?: 0} layers nested)",
            color = EditorColors.TextMuted, fontSize = 10.sp,
        )
    }
    if (clip.kind == LayerKind.ADJUSTMENT) {
        Text(
            "Adjustment layer: iske VFX neeche wali saari layers par lagenge.",
            color = EditorColors.TextMuted, fontSize = 10.sp,
        )
    }
}

/**
 * Expressions editor + visual Touch Pick-Whip:
 * drag the ◎ whip from a property and drop it on a target layer row to
 * link this property to that layer's same property. Circular links are
 * rejected by the caller with a message.
 */
@Composable
fun ExpressionsPanel(
    clip: Clip,
    project: EditorProject,
    onClipChange: (Clip) -> Unit,
    onPickWhip: (ExpressionLink) -> Unit,
    expressionError: String?,
) {
    var selectedProperty by remember { mutableStateOf(AnimProperty.POS_X) }
    var draft by remember(clip.id, selectedProperty) {
        mutableStateOf(clip.expressions[selectedProperty.name] ?: "")
    }
    Text(
        "Property chuno, expression likho ya pick-whip drag karo:",
        color = EditorColors.TextMuted, fontSize = 10.sp,
    )
    Row {
        for (property in AnimProperty.entries) {
            TransportButton(
                if (selectedProperty == property) "✓ ${property.label}"
                else property.label,
            ) { selectedProperty = property }
            Spacer(Modifier.width(4.dp))
        }
    }
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it },
        label = { Text("Expression (wiggle, time, loopOut…)") },
        modifier = Modifier.fillMaxWidth(),
        textStyle = androidx.compose.ui.text.TextStyle(
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            fontSize = 12.sp,
            color = EditorColors.TextPrimary,
        ),
    )
    Row {
        TransportButton("Apply expression") {
            val updated = clip.expressions.toMutableMap()
            if (draft.isBlank()) updated.remove(selectedProperty.name)
            else updated[selectedProperty.name] = draft
            onClipChange(clip.copy(expressions = updated))
        }
        Spacer(Modifier.width(6.dp))
        TransportButton("wiggle(2, 0.05)") { draft = "wiggle(2, 0.05)" }
        Spacer(Modifier.width(6.dp))
        TransportButton("loopOut()") { draft = "loopOut()" }
    }
    if (expressionError != null) {
        Text(
            "⚠ $expressionError",
            color = Color(0xFFFF6B6B), fontSize = 10.sp,
        )
    }
    val links = project.expressionLinks.filter { it.toClipId == clip.id }
    if (links.isNotEmpty()) {
        Text(
            "Pick-whip links: " + links.joinToString { link ->
                val source = project.clips.firstOrNull { it.id == link.fromClipId }
                "${link.toProperty.label} ← ${source?.name ?: "?"}." +
                    link.fromProperty.label
            },
            color = EditorColors.Accent, fontSize = 10.sp,
        )
    }
    Spacer(Modifier.height(8.dp))
    PickWhipArea(
        clip = clip,
        project = project,
        property = selectedProperty,
        onPickWhip = onPickWhip,
    )
}

@Composable
private fun PickWhipArea(
    clip: Clip,
    project: EditorProject,
    property: AnimProperty,
    onPickWhip: (ExpressionLink) -> Unit,
) {
    val targets = project.clips.filter { it.id != clip.id }
    if (targets.isEmpty()) {
        Text(
            "Pick-whip ke liye doosri layer chahiye.",
            color = EditorColors.TextMuted, fontSize = 10.sp,
        )
        return
    }
    var dragOffset by remember { mutableStateOf<Offset?>(null) }
    var whipPosition by remember { mutableStateOf(Offset.Zero) }
    val rowPositions = remember { HashMap<String, Offset>() }
    val rowHeights = remember { HashMap<String, Int>() }

    Text(
        "◎ ko drag karke layer par chhoro — ${property.label} link ho jayegi:",
        color = EditorColors.TextSecondary, fontSize = 11.sp,
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(EditorColors.PanelRaised, RoundedCornerShape(6.dp))
            .border(1.dp, EditorColors.Border, RoundedCornerShape(6.dp))
            .padding(8.dp),
    ) {
        Column {
            Row {
                Box(
                    modifier = Modifier
                        .onGloballyPositioned { whipPosition = it.positionInParent() }
                        .background(EditorColors.Accent, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .pointerInput(clip.id, property) {
                            detectDragGestures(
                                onDragStart = { dragOffset = it },
                                onDragEnd = {
                                    val end = dragOffset
                                    if (end != null) {
                                        val dropY = whipPosition.y + end.y
                                        val target = targets.firstOrNull { candidate ->
                                            val pos = rowPositions[candidate.id]
                                            val h = rowHeights[candidate.id] ?: 0
                                            pos != null && dropY >= pos.y &&
                                                dropY <= pos.y + h
                                        }
                                        if (target != null) {
                                            onPickWhip(
                                                ExpressionLink(
                                                    fromClipId = target.id,
                                                    fromProperty = property,
                                                    toClipId = clip.id,
                                                    toProperty = property,
                                                )
                                            )
                                        }
                                    }
                                    dragOffset = null
                                },
                                onDragCancel = { dragOffset = null },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffset = (dragOffset ?: Offset.Zero) + dragAmount
                                },
                            )
                        },
                ) {
                    Text("◎ whip", color = Color.White, fontSize = 12.sp)
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "${clip.name}.${property.label}",
                    color = EditorColors.TextPrimary, fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(8.dp))
            for (target in targets.take(6)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned {
                            rowPositions[target.id] = it.positionInParent()
                            rowHeights[target.id] = it.size.height
                        }
                        .background(
                            EditorColors.Background, RoundedCornerShape(4.dp),
                        )
                        .border(1.dp, EditorColors.Border, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text(
                        "⬢ ${target.name}  (${target.kind.name})",
                        color = EditorColors.TextPrimary, fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
        val currentDrag = dragOffset
        if (currentDrag != null) {
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (whipPosition.x + currentDrag.x).roundToInt(),
                            (whipPosition.y + currentDrag.y).roundToInt(),
                        )
                    }
                    .background(Color(0xFFFFC312), RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("◎", color = Color.Black, fontSize = 12.sp)
            }
        }
    }
}

/** Audio panel: analyze, Sound Keys links, beat markers, cut silences. */
@Composable
fun AudioPanel(
    clip: Clip,
    project: EditorProject,
    analyzed: Boolean,
    analyzing: Boolean,
    beatCount: Int,
    onAnalyze: () -> Unit,
    onAutoBeats: () -> Unit,
    onCutSilences: () -> Unit,
    onAddAudioLink: (AudioBand, AnimProperty) -> Unit,
    onRemoveAudioLink: (String) -> Unit,
) {
    if (clip.kind != LayerKind.AUDIO) {
        Text(
            "Audio layer select karo — FFT analysis, beat-sync aur " +
                "Sound Keys yahan milenge.",
            color = EditorColors.TextMuted, fontSize = 10.sp,
        )
        return
    }
    Row {
        TransportButton(
            when {
                analyzing -> "Analyzing…"
                analyzed -> "✓ Analyzed (dobara)"
                else -> "🎵 FFT Analyze"
            },
        ) { if (!analyzing) onAnalyze() }
        Spacer(Modifier.width(6.dp))
        TransportButton("🥁 Auto Beat-Sync") { onAutoBeats() }
    }
    Spacer(Modifier.height(6.dp))
    Row {
        TransportButton("✂ Cut Silences") { onCutSilences() }
        Spacer(Modifier.width(8.dp))
        Text(
            "Beat markers: $beatCount",
            color = EditorColors.TextSecondary, fontSize = 11.sp,
        )
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "Sound Keys — band ko selected visual layer ki property se joro " +
            "(pehle visual layer select karke wapas aao, ya yahan se target chuno):",
        color = EditorColors.TextMuted, fontSize = 10.sp,
    )
    var band by remember { mutableStateOf(AudioBand.BASS) }
    var property by remember { mutableStateOf(AnimProperty.SCALE) }
    Row {
        for (candidate in AudioBand.entries) {
            TransportButton(
                if (band == candidate) "✓ ${candidate.name}" else candidate.name,
            ) { band = candidate }
            Spacer(Modifier.width(4.dp))
        }
    }
    Row {
        for (candidate in AnimProperty.entries) {
            TransportButton(
                if (property == candidate) "✓ ${candidate.label}"
                else candidate.label,
            ) { property = candidate }
            Spacer(Modifier.width(4.dp))
        }
    }
    TransportButton("＋ Link band → property (top visual layer)") {
        onAddAudioLink(band, property)
    }
    val links = project.audioLinks.filter { it.audioClipId == clip.id }
    for (link in links) {
        val target = project.clips.firstOrNull { it.id == link.targetClipId }
        Row {
            Text(
                "${link.band.name} → ${target?.name ?: "?"}." +
                    "${link.targetProperty.label} " +
                    "(${link.outputMin}..${link.outputMax})",
                color = EditorColors.Accent, fontSize = 10.sp,
            )
            Spacer(Modifier.width(6.dp))
            TransportButton("✕") { onRemoveAudioLink(link.id) }
        }
    }
}
