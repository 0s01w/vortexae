package com.vortexae.editor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vortexae.editor.model.AnimProperty
import com.vortexae.editor.model.AnimationMath
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.Keyframe
import com.vortexae.editor.model.PropertyTrack
import kotlin.math.abs

enum class GraphMode { VALUE, SPEED }

/**
 * Interactive Dual Graph Editor:
 * - Value Graph: keyframe values over time, cubic bezier handles draggable
 * - Speed Graph: value/sec curve (derivative), same keyframes
 * - Separate X/Y/Z dimension tracks (+ scale/rotation/opacity)
 * - Tap graph = add keyframe, drag point = move, drag handle = ease shape
 * - Keyframe stretch tool scales all keyframe times proportionally
 */
@Composable
fun GraphEditorDialog(
    clip: Clip,
    playheadSec: Float,
    onClipChange: (Clip) -> Unit,
    onDismiss: () -> Unit,
) {
    var property by remember { mutableStateOf(AnimProperty.POS_X) }
    var mode by remember { mutableStateOf(GraphMode.VALUE) }
    var selectedKeyIndex by remember { mutableIntStateOf(-1) }
    var stretch by remember { mutableFloatStateOf(1f) }

    val track = clip.tracks.firstOrNull { it.property == property }
        ?: PropertyTrack(property)
    val fallback = when (property) {
        AnimProperty.POS_X -> clip.posX
        AnimProperty.POS_Y -> clip.posY
        AnimProperty.POS_Z -> clip.posZ
        AnimProperty.SCALE -> clip.scale
        AnimProperty.ROTATION -> clip.rotationDeg
        AnimProperty.OPACITY -> clip.opacity
    }

    fun updateTrack(newTrack: PropertyTrack) {
        val tracks = clip.tracks.filter { it.property != property } + newTrack
        onClipChange(clip.copy(tracks = tracks))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(EditorColors.Background)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Graph Editor — ${clip.name}",
                        color = EditorColors.TextPrimary, fontSize = 17.sp,
                    )
                    Text(
                        "Tap = add keyframe • drag point/handle • " +
                            "X/Y/Z alag tracks hain",
                        color = EditorColors.TextMuted, fontSize = 11.sp,
                    )
                }
                TransportButton("✕ Close") { onDismiss() }
            }
            Spacer(Modifier.height(10.dp))

            // Property / dimension tabs
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AnimProperty.entries.forEach { prop ->
                    val hasKeys = clip.tracks
                        .firstOrNull { it.property == prop }
                        ?.keyframes?.isNotEmpty() == true
                    TransportButton(
                        (if (prop == property) "● " else "") + prop.label +
                            if (hasKeys) " ◆" else ""
                    ) {
                        property = prop
                        selectedKeyIndex = -1
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TransportButton(
                    if (mode == GraphMode.VALUE) "● Value Graph" else "Value Graph"
                ) { mode = GraphMode.VALUE }
                TransportButton(
                    if (mode == GraphMode.SPEED) "● Speed Graph" else "Speed Graph"
                ) { mode = GraphMode.SPEED }
                Spacer(Modifier.weight(1f))
                TransportButton("◆ Add at playhead") {
                    val local = (playheadSec - clip.startSec)
                        .coerceIn(0f, clip.durationSec)
                    val value = AnimationMath.evaluate(track, local, fallback)
                    updateTrack(
                        AnimationMath.upsertKeyframe(track, Keyframe(local, value))
                    )
                }
                TransportButton("🗑 Key") {
                    if (selectedKeyIndex in track.keyframes.indices) {
                        val sorted = track.keyframes.sortedBy { it.timeSec }
                        updateTrack(
                            track.copy(
                                keyframes = sorted.filterIndexed { i, _ ->
                                    i != selectedKeyIndex
                                }
                            )
                        )
                        selectedKeyIndex = -1
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            GraphCanvas(
                clip = clip,
                track = track,
                fallback = fallback,
                mode = mode,
                playheadSec = playheadSec,
                selectedKeyIndex = selectedKeyIndex,
                onSelectKey = { selectedKeyIndex = it },
                onTrackChange = { updateTrack(it) },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Keyframe stretch ×%.2f".format(stretch),
                    color = EditorColors.TextSecondary, fontSize = 12.sp,
                )
                Slider(
                    value = stretch,
                    onValueChange = { stretch = it },
                    valueRange = 0.25f..4f,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                )
                TransportButton("Apply stretch") {
                    onClipChange(
                        clip.copy(
                            tracks = AnimationMath.stretchTracks(clip.tracks, stretch)
                        )
                    )
                    stretch = 1f
                }
            }
            Text(
                "Stretch saare keyframes ke time ko proportionally scale karta hai " +
                    "(animation lambi/chhoti, shape wahi).",
                color = EditorColors.TextMuted, fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun GraphCanvas(
    clip: Clip,
    track: PropertyTrack,
    fallback: Float,
    mode: GraphMode,
    playheadSec: Float,
    selectedKeyIndex: Int,
    onSelectKey: (Int) -> Unit,
    onTrackChange: (PropertyTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sorted = track.keyframes.sortedBy { it.timeSec }
    val duration = clip.durationSec.coerceAtLeast(0.1f)

    // Value range with padding.
    val values = sorted.map { it.value } + fallback
    var minValue = values.min()
    var maxValue = values.max()
    if (mode == GraphMode.SPEED) {
        val speeds = (0..40).map {
            AnimationMath.speedAt(track, duration * it / 40f, fallback)
        }
        minValue = minOf(minValue, speeds.min())
        maxValue = maxOf(maxValue, speeds.max())
    }
    if (maxValue - minValue < 0.5f) {
        val mid = (maxValue + minValue) / 2f
        minValue = mid - 0.5f
        maxValue = mid + 0.5f
    }
    val pad = (maxValue - minValue) * 0.15f
    minValue -= pad
    maxValue += pad

    var dragTarget by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(EditorColors.Panel)
            .border(1.dp, EditorColors.Border, RoundedCornerShape(8.dp)),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(track, mode, minValue, maxValue) {
                    detectTapGestures { offset ->
                        val time = offset.x / size.width * duration
                        val value = maxValue -
                            offset.y / size.height * (maxValue - minValue)
                        // Near an existing keyframe? Select it. Else add.
                        val nearIndex = sorted.indexOfFirst { key ->
                            val kx = key.timeSec / duration * size.width
                            val ky = (maxValue - key.value) /
                                (maxValue - minValue) * size.height
                            abs(kx - offset.x) < 36f && abs(ky - offset.y) < 36f
                        }
                        if (nearIndex >= 0) {
                            onSelectKey(nearIndex)
                        } else if (mode == GraphMode.VALUE) {
                            onTrackChange(
                                AnimationMath.upsertKeyframe(
                                    track,
                                    Keyframe(
                                        time.coerceIn(0f, duration),
                                        value,
                                    ),
                                )
                            )
                        }
                    }
                }
                .pointerInput(track, mode, minValue, maxValue, selectedKeyIndex) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragTarget = null
                            // Handles of the selected key first.
                            if (selectedKeyIndex in sorted.indices &&
                                mode == GraphMode.VALUE
                            ) {
                                val key = sorted[selectedKeyIndex]
                                val kx = key.timeSec / duration * size.width
                                val ky = (maxValue - key.value) /
                                    (maxValue - minValue) * size.height
                                val outX = (key.timeSec + key.outHandleDx) /
                                    duration * size.width
                                val outY = (maxValue - (key.value + key.outHandleDy)) /
                                    (maxValue - minValue) * size.height
                                val inX = (key.timeSec + key.inHandleDx) /
                                    duration * size.width
                                val inY = (maxValue - (key.value + key.inHandleDy)) /
                                    (maxValue - minValue) * size.height
                                dragTarget = when {
                                    abs(outX - offset.x) < 40f &&
                                        abs(outY - offset.y) < 40f -> "out"
                                    abs(inX - offset.x) < 40f &&
                                        abs(inY - offset.y) < 40f -> "in"
                                    else -> null
                                }
                            }
                            if (dragTarget == null) {
                                val nearIndex = sorted.indexOfFirst { key ->
                                    val kx = key.timeSec / duration * size.width
                                    val ky = (maxValue - key.value) /
                                        (maxValue - minValue) * size.height
                                    abs(kx - offset.x) < 44f && abs(ky - offset.y) < 44f
                                }
                                if (nearIndex >= 0) {
                                    onSelectKey(nearIndex)
                                    dragTarget = "key:$nearIndex"
                                }
                            }
                        },
                        onDragEnd = { dragTarget = null },
                        onDragCancel = { dragTarget = null },
                    ) { change, dragAmount ->
                        change.consume()
                        val target = dragTarget ?: return@detectDragGestures
                        val dTime = dragAmount.x / size.width * duration
                        val dValue = -dragAmount.y / size.height *
                            (maxValue - minValue)
                        when {
                            target.startsWith("key:") -> {
                                val index = target.removePrefix("key:").toInt()
                                if (index in sorted.indices) {
                                    val key = sorted[index]
                                    val moved = key.copy(
                                        timeSec = (key.timeSec + dTime)
                                            .coerceIn(0f, duration),
                                        value = if (mode == GraphMode.VALUE) {
                                            key.value + dValue
                                        } else key.value,
                                    )
                                    onTrackChange(
                                        track.copy(
                                            keyframes = sorted.mapIndexed { i, k ->
                                                if (i == index) moved else k
                                            }
                                        )
                                    )
                                }
                            }
                            target == "out" && selectedKeyIndex in sorted.indices -> {
                                val key = sorted[selectedKeyIndex]
                                val updated = key.copy(
                                    outHandleDx = (key.outHandleDx + dTime)
                                        .coerceAtLeast(0.01f),
                                    outHandleDy = key.outHandleDy + dValue,
                                )
                                onTrackChange(
                                    track.copy(
                                        keyframes = sorted.mapIndexed { i, k ->
                                            if (i == selectedKeyIndex) updated else k
                                        }
                                    )
                                )
                            }
                            target == "in" && selectedKeyIndex in sorted.indices -> {
                                val key = sorted[selectedKeyIndex]
                                val updated = key.copy(
                                    inHandleDx = (key.inHandleDx + dTime)
                                        .coerceAtMost(-0.01f),
                                    inHandleDy = key.inHandleDy + dValue,
                                )
                                onTrackChange(
                                    track.copy(
                                        keyframes = sorted.mapIndexed { i, k ->
                                            if (i == selectedKeyIndex) updated else k
                                        }
                                    )
                                )
                            }
                        }
                    }
                },
        ) {
            fun xFor(time: Float) = time / duration * size.width
            fun yFor(value: Float) =
                (maxValue - value) / (maxValue - minValue) * size.height

            // Grid
            for (i in 0..10) {
                val x = size.width * i / 10f
                drawLine(
                    EditorColors.Border, Offset(x, 0f), Offset(x, size.height),
                    strokeWidth = 1f,
                )
                val y = size.height * i / 10f
                drawLine(
                    EditorColors.Border, Offset(0f, y), Offset(size.width, y),
                    strokeWidth = 1f,
                )
            }
            // Zero line
            if (minValue < 0f && maxValue > 0f) {
                drawLine(
                    EditorColors.TextMuted,
                    Offset(0f, yFor(0f)), Offset(size.width, yFor(0f)),
                    strokeWidth = 1.5f,
                )
            }
            // Curve
            val path = Path()
            val steps = 120
            for (i in 0..steps) {
                val time = duration * i / steps
                val value = if (mode == GraphMode.VALUE) {
                    AnimationMath.evaluate(track, time, fallback)
                } else {
                    AnimationMath.speedAt(track, time, fallback)
                }
                val point = Offset(xFor(time), yFor(value))
                if (i == 0) path.moveTo(point.x, point.y)
                else path.lineTo(point.x, point.y)
            }
            drawPath(
                path,
                color = if (mode == GraphMode.VALUE) {
                    EditorColors.Accent
                } else {
                    EditorColors.AccentPurple
                },
                style = Stroke(width = 3f),
            )
            // Bezier handles for selected key (value graph)
            if (mode == GraphMode.VALUE && selectedKeyIndex in sorted.indices) {
                val key = sorted[selectedKeyIndex]
                val center = Offset(xFor(key.timeSec), yFor(key.value))
                val outPoint = Offset(
                    xFor(key.timeSec + key.outHandleDx),
                    yFor(key.value + key.outHandleDy),
                )
                val inPoint = Offset(
                    xFor(key.timeSec + key.inHandleDx),
                    yFor(key.value + key.inHandleDy),
                )
                drawLine(EditorColors.Warning, center, outPoint, strokeWidth = 2f)
                drawLine(EditorColors.Warning, center, inPoint, strokeWidth = 2f)
                drawCircle(EditorColors.Warning, radius = 9f, center = outPoint)
                drawCircle(EditorColors.Warning, radius = 9f, center = inPoint)
            }
            // Keyframe diamonds
            sorted.forEachIndexed { index, key ->
                val center = Offset(xFor(key.timeSec), yFor(key.value))
                val r = if (index == selectedKeyIndex) 13f else 10f
                val diamond = Path().apply {
                    moveTo(center.x, center.y - r)
                    lineTo(center.x + r, center.y)
                    lineTo(center.x, center.y + r)
                    lineTo(center.x - r, center.y)
                    close()
                }
                drawPath(
                    diamond,
                    color = if (index == selectedKeyIndex) {
                        EditorColors.Warning
                    } else {
                        Color.White
                    },
                )
            }
            // Playhead
            val localPlayhead = playheadSec - clip.startSec
            if (localPlayhead in 0f..duration) {
                drawLine(
                    EditorColors.Accent,
                    Offset(xFor(localPlayhead), 0f),
                    Offset(xFor(localPlayhead), size.height),
                    strokeWidth = 2f,
                )
            }
        }
        Text(
            if (mode == GraphMode.VALUE) {
                "${track.property.label} — value"
            } else {
                "${track.property.label} — speed (value/sec)"
            },
            color = EditorColors.TextMuted, fontSize = 11.sp,
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
        )
    }
}
