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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.MaskKeyframe
import com.vortexae.editor.model.MaskPath
import com.vortexae.editor.model.MaskVertex
import kotlin.math.hypot

/**
 * Interactive Bezier pen mask tool: tap to add vertices, drag vertices to
 * move, per-vertex feather slider, expansion slider, invert toggle, and
 * mask-path keyframing at the playhead.
 */
@Composable
fun MaskEditorDialog(
    clip: Clip,
    playheadSec: Float,
    canvasAspect: Float,
    onDismiss: () -> Unit,
    onSave: (MaskPath) -> Unit,
) {
    var mask by remember(clip.id) { mutableStateOf(clip.mask) }
    var selectedVertex by remember { mutableStateOf(-1) }
    val localTime = playheadSec - clip.startSec
    val vertices = mask.verticesAt(localTime)

    fun updateVertices(newVertices: List<MaskVertex>) {
        mask = if (mask.keyframes.isEmpty()) {
            mask.copy(vertices = newVertices)
        } else {
            val existing = mask.keyframes.indexOfFirst {
                kotlin.math.abs(it.timeSec - localTime) < 0.01f
            }
            val updated = if (existing >= 0) {
                mask.keyframes.toMutableList().also {
                    it[existing] = MaskKeyframe(localTime, newVertices)
                }
            } else {
                mask.keyframes + MaskKeyframe(localTime, newVertices)
            }
            mask.copy(keyframes = updated.sortedBy { it.timeSec })
        }
    }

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
                "✒ Pen Mask — ${clip.name}",
                color = EditorColors.TextPrimary, fontSize = 16.sp,
            )
            Text(
                "Tap = point add • point drag = move • kam se kam 3 points",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
            Spacer(Modifier.height(10.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(canvasAspect)
                    .background(Color(0xFF1A1D26), RoundedCornerShape(8.dp))
                    .border(1.dp, EditorColors.Border, RoundedCornerShape(8.dp))
                    .pointerInput(vertices) {
                        detectTapGestures { offset ->
                            val nx = offset.x / size.width
                            val ny = offset.y / size.height
                            val nearIndex = vertices.indexOfFirst { vertex ->
                                hypot(
                                    vertex.x * size.width - offset.x,
                                    vertex.y * size.height - offset.y,
                                ) < 36f
                            }
                            if (nearIndex >= 0) {
                                selectedVertex = nearIndex
                            } else {
                                val newVertices = vertices + MaskVertex(nx, ny)
                                selectedVertex = newVertices.lastIndex
                                updateVertices(newVertices)
                            }
                        }
                    }
                    .pointerInput(vertices) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val index = vertices.indexOfFirst { vertex ->
                                hypot(
                                    vertex.x * size.width - change.position.x,
                                    vertex.y * size.height - change.position.y,
                                ) < 48f
                            }
                            if (index >= 0) {
                                selectedVertex = index
                                val moved = vertices.toMutableList()
                                val vertex = moved[index]
                                moved[index] = vertex.copy(
                                    x = (vertex.x + dragAmount.x / size.width)
                                        .coerceIn(0f, 1f),
                                    y = (vertex.y + dragAmount.y / size.height)
                                        .coerceIn(0f, 1f),
                                )
                                updateVertices(moved)
                            }
                        }
                    },
            ) {
                if (vertices.size >= 2) {
                    val path = Path()
                    val first = vertices.first()
                    path.moveTo(first.x * size.width, first.y * size.height)
                    for (i in vertices.indices) {
                        val current = vertices[i]
                        val next = vertices[(i + 1) % vertices.size]
                        if (current.outDx == 0f && current.outDy == 0f &&
                            next.inDx == 0f && next.inDy == 0f
                        ) {
                            path.lineTo(next.x * size.width, next.y * size.height)
                        } else {
                            path.cubicTo(
                                (current.x + current.outDx) * size.width,
                                (current.y + current.outDy) * size.height,
                                (next.x + next.inDx) * size.width,
                                (next.y + next.inDy) * size.height,
                                next.x * size.width, next.y * size.height,
                            )
                        }
                    }
                    if (vertices.size >= 3) path.close()
                    drawPath(
                        path,
                        color = EditorColors.Accent.copy(alpha = 0.25f),
                    )
                    drawPath(
                        path,
                        color = EditorColors.Accent,
                        style = Stroke(width = 2.5f),
                    )
                }
                vertices.forEachIndexed { index, vertex ->
                    val center = Offset(
                        vertex.x * size.width, vertex.y * size.height,
                    )
                    drawCircle(
                        color = if (index == selectedVertex) {
                            Color(0xFFFFC312)
                        } else Color.White,
                        radius = if (index == selectedVertex) 11f else 8f,
                        center = center,
                    )
                    // Feather ring
                    drawCircle(
                        color = Color.White.copy(alpha = 0.35f),
                        radius = 8f + vertex.feather * 60f,
                        center = center,
                        style = Stroke(width = 1.5f),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (selectedVertex in vertices.indices) {
                val vertex = vertices[selectedVertex]
                Text(
                    "Point ${selectedVertex + 1} feather: " +
                        "${(vertex.feather * 100).toInt()}%",
                    color = EditorColors.TextSecondary, fontSize = 11.sp,
                )
                Slider(
                    value = vertex.feather,
                    onValueChange = { value ->
                        val updated = vertices.toMutableList()
                        updated[selectedVertex] = vertex.copy(feather = value)
                        updateVertices(updated)
                    },
                    valueRange = 0f..1f,
                )
                Row {
                    TransportButton("Curve handles +") {
                        val updated = vertices.toMutableList()
                        updated[selectedVertex] = vertex.copy(
                            outDx = 0.08f, outDy = 0f,
                            inDx = -0.08f, inDy = 0f,
                        )
                        updateVertices(updated)
                    }
                    Spacer(Modifier.width(6.dp))
                    TransportButton("Point delete") {
                        updateVertices(
                            vertices.filterIndexed { i, _ -> i != selectedVertex }
                        )
                        selectedVertex = -1
                    }
                }
            }
            Text(
                "Mask expansion: ${(mask.expansion * 100).toInt()}%",
                color = EditorColors.TextSecondary, fontSize = 11.sp,
            )
            Slider(
                value = mask.expansion,
                onValueChange = { mask = mask.copy(expansion = it) },
                valueRange = -0.2f..0.2f,
            )
            Row {
                TransportButton(
                    if (mask.inverted) "✓ Inverted" else "Invert",
                ) { mask = mask.copy(inverted = !mask.inverted) }
                Spacer(Modifier.width(6.dp))
                TransportButton(
                    "◆ Mask keyframe @ ${"%.2f".format(localTime)}s",
                ) {
                    val key = MaskKeyframe(localTime, vertices)
                    val updated = mask.keyframes
                        .filterNot { kotlin.math.abs(it.timeSec - localTime) < 0.01f } +
                        key
                    mask = mask.copy(
                        keyframes = updated.sortedBy { it.timeSec },
                    )
                }
                Spacer(Modifier.width(6.dp))
                TransportButton("Clear") {
                    mask = MaskPath()
                    selectedVertex = -1
                }
            }
            Text(
                "Mask keyframes: ${mask.keyframes.size} • " +
                    "points: ${vertices.size}",
                color = EditorColors.TextMuted, fontSize = 10.sp,
            )
            Spacer(Modifier.weight(1f))
            Row {
                TransportButton("Cancel") { onDismiss() }
                Spacer(Modifier.weight(1f))
                TransportButton("💾 Mask save karo") { onSave(mask) }
            }
        }
    }
}
