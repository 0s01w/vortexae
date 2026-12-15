package com.vortexae.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/**
 * Alight-style custom color palette:
 * - tap a swatch to apply it
 * - "+" saves the current color
 * - long-press + drag reorders swatches
 * - drag a swatch onto the trash zone to delete it
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPalette(
    palette: List<Long>,
    currentColor: Long,
    onApply: (Long) -> Unit,
    onSaveCurrent: () -> Unit,
    onReorder: (fromIndex: Int, toIndex: Int) -> Unit,
    onDelete: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val swatchDp = 34.dp
    val swatchPx = with(density) { swatchDp.toPx() }
    val spacingPx = with(density) { 8.dp.toPx() }

    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var trashBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var paletteOrigin by remember { mutableStateOf(Offset.Zero) }
    var overTrash by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Palette", color = EditorColors.TextSecondary, fontSize = 12.sp)
            Text(
                "long-press drag = reorder • drag to 🗑 = delete",
                color = EditorColors.TextMuted, fontSize = 10.sp,
            )
        }
        Row(
            modifier = Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier
                    .weight(1f)
                    .onGloballyPositioned { paletteOrigin = it.positionInRoot() },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                palette.forEachIndexed { index, argb ->
                    val isDragging = index == dragIndex
                    Box(
                        modifier = Modifier
                            .zIndex(if (isDragging) 2f else 0f)
                            .offset {
                                if (isDragging) {
                                    IntOffset(
                                        dragOffset.x.roundToInt(),
                                        dragOffset.y.roundToInt(),
                                    )
                                } else IntOffset.Zero
                            }
                            .size(swatchDp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                if (argb == currentColor) 2.dp else 1.dp,
                                if (argb == currentColor) {
                                    EditorColors.Accent
                                } else {
                                    EditorColors.Border
                                },
                                CircleShape,
                            )
                            .clickable { onApply(argb) }
                            .pointerInput(index, palette.size) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        dragIndex = index
                                        dragOffset = Offset.Zero
                                    },
                                    onDragEnd = {
                                        val origin = paletteOrigin
                                        val cell = swatchPx + spacingPx
                                        val cols = 6
                                        val fromCol = index % cols
                                        val fromRow = index / cols
                                        val dropX = origin.x + fromCol * cell +
                                            dragOffset.x + swatchPx / 2
                                        val dropY = origin.y + fromRow * cell +
                                            dragOffset.y + swatchPx / 2
                                        val trash = trashBounds
                                        if (trash != null &&
                                            dropX in trash.left..trash.right &&
                                            dropY in trash.top..trash.bottom
                                        ) {
                                            onDelete(index)
                                        } else {
                                            val toCol = ((dropX - origin.x) / cell)
                                                .toInt().coerceIn(0, cols - 1)
                                            val toRow = ((dropY - origin.y) / cell)
                                                .toInt().coerceAtLeast(0)
                                            val target = (toRow * cols + toCol)
                                                .coerceIn(0, palette.lastIndex)
                                            if (target != index) onReorder(index, target)
                                        }
                                        dragIndex = -1
                                        dragOffset = Offset.Zero
                                        overTrash = false
                                    },
                                    onDragCancel = {
                                        dragIndex = -1
                                        dragOffset = Offset.Zero
                                        overTrash = false
                                    },
                                ) { change, dragAmount ->
                                    change.consume()
                                    dragOffset += dragAmount
                                    val trash = trashBounds
                                    if (trash != null) {
                                        val cell = swatchPx + spacingPx
                                        val cols = 6
                                        val dropX = paletteOrigin.x +
                                            (index % cols) * cell +
                                            dragOffset.x + swatchPx / 2
                                        val dropY = paletteOrigin.y +
                                            (index / cols) * cell +
                                            dragOffset.y + swatchPx / 2
                                        overTrash = dropX in trash.left..trash.right &&
                                            dropY in trash.top..trash.bottom
                                    }
                                }
                            },
                    )
                }
                // Save current color
                Box(
                    modifier = Modifier
                        .size(swatchDp)
                        .clip(CircleShape)
                        .background(EditorColors.PanelRaised)
                        .border(1.dp, EditorColors.Border, CircleShape)
                        .clickable { onSaveCurrent() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("+", color = EditorColors.TextPrimary, fontSize = 18.sp)
                }
            }

            // Trash zone
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (overTrash) {
                            Color(0xFF8C2E2E)
                        } else {
                            EditorColors.PanelRaised
                        }
                    )
                    .border(
                        1.dp,
                        if (overTrash) Color(0xFFFF5D5D) else EditorColors.Border,
                        RoundedCornerShape(8.dp),
                    )
                    .onGloballyPositioned {
                        val pos = it.positionInRoot()
                        trashBounds = androidx.compose.ui.geometry.Rect(
                            pos.x, pos.y,
                            pos.x + it.size.width, pos.y + it.size.height,
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text("🗑", fontSize = 20.sp)
            }
        }
    }
}
