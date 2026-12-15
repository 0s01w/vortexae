package com.vortexae.editor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.editor.model.Clip
import com.vortexae.editor.model.EditorProject
import com.vortexae.editor.model.LayerKind
import com.vortexae.editor.model.TimelineMath
import com.vortexae.editor.model.Tracks
import com.vortexae.editor.model.formatTimecode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Multi-track timeline: video/image/audio/text layers with drag-to-move,
 * edge trim handles, split at playhead, snap-to-playhead, and a precision
 * scrub bar (slide finger away from the bar to drop sensitivity to 0.01x).
 */
@Composable
fun TimelineDock(
    project: EditorProject,
    playheadSec: Float,
    playing: Boolean,
    selectedClipId: String?,
    onPlayPause: () -> Unit,
    onSeek: (Float) -> Unit,
    onSelectClip: (String?) -> Unit,
    onMoveClip: (Clip, Float) -> Unit,
    onTrimStart: (Clip, Float) -> Unit,
    onTrimEnd: (Clip, Float) -> Unit,
    onSplitSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onDuplicateSelected: () -> Unit,
    onAddLayer: (LayerKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pxPerSec by remember { mutableFloatStateOf(56f) }
    val density = LocalDensity.current
    val duration = project.durationSec
    val contentWidthDp = (duration * pxPerSec + 240f)

    Column(
        modifier = modifier
            .background(EditorColors.Panel)
            .border(1.dp, EditorColors.Border),
    ) {
        // Transport + edit actions
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TransportButton(if (playing) "❚❚" else "▶") { onPlayPause() }
            TransportButton("⏮") { onSeek(0f) }
            Text(
                formatTimecode(playheadSec, project.preset.fps),
                color = EditorColors.TextPrimary, fontSize = 12.sp,
            )
            Spacer(Modifier.weight(1f))
            TransportButton("✂ Split") { onSplitSelected() }
            TransportButton("⧉") { onDuplicateSelected() }
            TransportButton("🗑") { onDeleteSelected() }
            TransportButton("−") { pxPerSec = (pxPerSec * 0.8f).coerceAtLeast(14f) }
            TransportButton("+") { pxPerSec = (pxPerSec * 1.25f).coerceAtMost(240f) }
        }

        // Add-layer row
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Add:", color = EditorColors.TextMuted, fontSize = 11.sp)
            TransportButton("🎬 Video") { onAddLayer(LayerKind.VIDEO) }
            TransportButton("🖼 Image") { onAddLayer(LayerKind.IMAGE) }
            TransportButton("🎵 Audio") { onAddLayer(LayerKind.AUDIO) }
            TransportButton("T Text") { onAddLayer(LayerKind.TEXT) }
            TransportButton("⬢ Null") { onAddLayer(LayerKind.NULL) }
            TransportButton("◐ Adjustment") { onAddLayer(LayerKind.ADJUSTMENT) }
            TransportButton("▣ Pre-comp") { onAddLayer(LayerKind.PRECOMP) }
        }

        PrecisionScrubBar(
            playheadSec = playheadSec,
            durationSec = duration,
            pxPerSec = pxPerSec * density.density,
            onSeek = onSeek,
        )

        // Tracks (horizontally scrollable)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            Column(modifier = Modifier.width(contentWidthDp.dp)) {
                Ruler(
                    durationSec = duration,
                    pxPerSec = pxPerSec,
                    onSeek = onSeek,
                    beatMarkers = project.beatMarkers,
                )
                Box {
                    Column {
                        for (track in Tracks.ALL) {
                            TrackRow(
                                label = track.label,
                                clips = project.clips.filter { it.trackIndex == track.index },
                                pxPerSec = pxPerSec,
                                selectedClipId = selectedClipId,
                                onSelectClip = onSelectClip,
                                onMoveClip = onMoveClip,
                                onTrimStart = onTrimStart,
                                onTrimEnd = onTrimEnd,
                            )
                        }
                    }
                    // Playhead
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (44.dp.toPx() + playheadSec * pxPerSec * density.density)
                                        .roundToInt(), 0,
                                )
                            }
                            .width(2.dp)
                            .height((Tracks.ALL.size * 44).dp)
                            .background(EditorColors.Accent),
                    )
                }
            }
        }
    }
}

@Composable
private fun PrecisionScrubBar(
    playheadSec: Float,
    durationSec: Float,
    pxPerSec: Float,
    onSeek: (Float) -> Unit,
) {
    var sensitivity by remember { mutableFloatStateOf(1f) }
    var scrubbing by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(EditorColors.PanelRaised)
            .border(1.dp, EditorColors.Border, RoundedCornerShape(6.dp))
            .pointerInput(durationSec, pxPerSec) {
                var startY = 0f
                var currentY = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        startY = offset.y
                        currentY = offset.y
                        scrubbing = true
                    },
                    onDragEnd = { scrubbing = false; sensitivity = 1f },
                    onDragCancel = { scrubbing = false; sensitivity = 1f },
                ) { change, dragAmount ->
                    change.consume()
                    currentY += dragAmount.y
                    val perpendicular = abs(currentY - startY)
                    sensitivity = TimelineMath.scrubSensitivity(perpendicular)
                    val delta = TimelineMath.scrubDeltaSec(
                        dragAmount.x, perpendicular, pxPerSec,
                    )
                    onSeek((playheadSec + delta).coerceIn(0f, durationSec))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Progress fill
        val fraction = if (durationSec > 0) playheadSec / durationSec else 0f
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .align(Alignment.CenterStart)
                .background(EditorColors.Accent.copy(alpha = 0.25f)),
        )
        Text(
            if (scrubbing) {
                "Precision scrub • ${(sensitivity * 100).roundToInt()}% sensitivity " +
                    "(slide finger away for finer control)"
            } else {
                "◀  scrub  ▶   (slide finger up/down while scrubbing = precision)"
            },
            color = EditorColors.TextSecondary, fontSize = 10.sp,
        )
    }
}

@Composable
private fun Ruler(
    durationSec: Float,
    pxPerSec: Float,
    onSeek: (Float) -> Unit,
    beatMarkers: List<com.vortexae.editor.model.BeatMarker> = emptyList(),
) {
    val density = LocalDensity.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .padding(start = 44.dp)
            .pointerInput(pxPerSec) {
                detectTapGestures { offset ->
                    onSeek((offset.x / (pxPerSec * density.density)).coerceAtLeast(0f))
                }
            }
            .pointerInput(pxPerSec) {
                detectDragGestures { change, _ ->
                    change.consume()
                    onSeek(
                        (change.position.x / (pxPerSec * density.density))
                            .coerceAtLeast(0f)
                    )
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(22.dp)) {
            val stepPx = pxPerSec * density.density
            var sec = 0
            while (sec <= durationSec.toInt() + 1) {
                val x = sec * stepPx
                val tall = sec % 5 == 0
                drawLine(
                    color = EditorColors.TextMuted,
                    start = Offset(x, if (tall) 4f else 12f),
                    end = Offset(x, size.height),
                    strokeWidth = 1f,
                )
                sec++
            }
            // Beat-sync markers
            for (marker in beatMarkers) {
                val x = marker.timeSec * stepPx
                drawLine(
                    color = androidx.compose.ui.graphics.Color(0xFFFFC312),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 2f,
                )
                drawCircle(
                    color = androidx.compose.ui.graphics.Color(0xFFFFC312),
                    radius = 3f,
                    center = Offset(x, 3f),
                )
            }
        }
    }
}

@Composable
private fun TrackRow(
    label: String,
    clips: List<Clip>,
    pxPerSec: Float,
    selectedClipId: String?,
    onSelectClip: (String?) -> Unit,
    onMoveClip: (Clip, Float) -> Unit,
    onTrimStart: (Clip, Float) -> Unit,
    onTrimEnd: (Clip, Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(44.dp).fillMaxHeight()
                .background(EditorColors.PanelHeader)
                .border(0.5.dp, EditorColors.Border),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = EditorColors.TextSecondary, fontSize = 11.sp,
                fontWeight = FontWeight.Bold)
        }
        Box(modifier = Modifier.fillMaxHeight().weight(1f)) {
            for (clip in clips) {
                ClipBlock(
                    clip = clip,
                    pxPerSec = pxPerSec,
                    selected = clip.id == selectedClipId,
                    onSelect = { onSelectClip(clip.id) },
                    onMove = { newStart -> onMoveClip(clip, newStart) },
                    onTrimStart = { delta -> onTrimStart(clip, delta) },
                    onTrimEnd = { delta -> onTrimEnd(clip, delta) },
                )
            }
        }
    }
}

@Composable
private fun ClipBlock(
    clip: Clip,
    pxPerSec: Float,
    selected: Boolean,
    onSelect: () -> Unit,
    onMove: (Float) -> Unit,
    onTrimStart: (Float) -> Unit,
    onTrimEnd: (Float) -> Unit,
) {
    val density = LocalDensity.current
    var dragAccumPx by remember(clip.id) { mutableFloatStateOf(0f) }
    val baseColor = Color(clip.colorArgb)
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (clip.startSec * pxPerSec * density.density + dragAccumPx).roundToInt(), 4,
                )
            }
            .width((clip.durationSec * pxPerSec).dp)
            .height(36.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(baseColor)
            .border(
                if (selected) 2.dp else 0.5.dp,
                if (selected) EditorColors.Accent else EditorColors.Border,
                RoundedCornerShape(5.dp),
            )
            .pointerInput(clip.id, pxPerSec) {
                detectDragGestures(
                    onDragStart = { onSelect() },
                    onDragEnd = {
                        val deltaSec = dragAccumPx / (pxPerSec * density.density)
                        onMove(clip.startSec + deltaSec)
                        dragAccumPx = 0f
                    },
                    onDragCancel = { dragAccumPx = 0f },
                ) { change, dragAmount ->
                    change.consume()
                    dragAccumPx += dragAmount.x
                }
            }
            .clickable { onSelect() },
    ) {
        Text(
            text = clip.name,
            color = Color.White, fontSize = 10.sp, maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp),
        )
        // Trim handles
        TrimHandle(
            alignment = Alignment.CenterStart,
            pxPerSec = pxPerSec,
            onTrim = onTrimStart,
            onSelect = onSelect,
        )
        TrimHandle(
            alignment = Alignment.CenterEnd,
            pxPerSec = pxPerSec,
            onTrim = onTrimEnd,
            onSelect = onSelect,
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.TrimHandle(
    alignment: Alignment,
    pxPerSec: Float,
    onTrim: (Float) -> Unit,
    onSelect: () -> Unit,
) {
    val density = LocalDensity.current
    var accumPx by remember { mutableFloatStateOf(0f) }
    Box(
        modifier = Modifier
            .align(alignment)
            .width(14.dp)
            .fillMaxHeight()
            .background(Color.White.copy(alpha = 0.28f))
            .pointerInput(pxPerSec) {
                detectDragGestures(
                    onDragStart = { onSelect() },
                    onDragEnd = {
                        onTrim(accumPx / (pxPerSec * density.density))
                        accumPx = 0f
                    },
                    onDragCancel = { accumPx = 0f },
                ) { change, dragAmount ->
                    change.consume()
                    accumPx += dragAmount.x
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text("⋮", color = Color.White, fontSize = 10.sp)
    }
}

@Composable
fun TransportButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(EditorColors.PanelRaised)
            .border(0.5.dp, EditorColors.Border, RoundedCornerShape(5.dp))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = EditorColors.TextPrimary, fontSize = 12.sp)
    }
}
