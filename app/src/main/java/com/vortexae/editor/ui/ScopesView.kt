package com.vortexae.editor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vortexae.editor.media.ColorScopes
import com.vortexae.editor.media.ScopeData

/** Waveform + RGB Parade + histogram color scopes. */
@Composable
fun ScopesView(scopeData: ScopeData?, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row {
            Text("Waveform", color = EditorColors.TextSecondary, fontSize = 11.sp,
                modifier = Modifier.weight(1f))
            Text("RGB Parade", color = EditorColors.TextSecondary, fontSize = 11.sp,
                modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black)
                .border(1.dp, EditorColors.Border, RoundedCornerShape(6.dp)),
        ) {
            val data = scopeData ?: return@Canvas
            val half = size.width / 2f
            // Waveform (left half)
            drawScopeGrid(0f, half)
            val colW = half / data.columns
            val levelH = size.height / ColorScopes.LEVELS
            for (column in 0 until data.columns) {
                for (level in 0 until ColorScopes.LEVELS) {
                    val density = data.waveform[column * ColorScopes.LEVELS + level]
                    if (density <= 0.01f) continue
                    drawRect(
                        color = Color(0.35f, 1f, 0.45f, density.coerceIn(0f, 1f)),
                        topLeft = Offset(
                            column * colW,
                            size.height - (level + 1) * levelH,
                        ),
                        size = Size(colW + 1f, levelH + 1f),
                    )
                }
            }
            // RGB Parade (right half, 3 channel strips)
            drawScopeGrid(half, half)
            val stripW = half / 3f
            val channelColors = listOf(
                Color(1f, 0.3f, 0.3f), Color(0.3f, 1f, 0.4f), Color(0.35f, 0.55f, 1f),
            )
            for (channel in 0..2) {
                val stripX = half + channel * stripW
                val paradeColW = stripW / data.columns
                for (column in 0 until data.columns) {
                    for (level in 0 until ColorScopes.LEVELS) {
                        val density = data.parade[channel][
                            column * ColorScopes.LEVELS + level
                        ]
                        if (density <= 0.01f) continue
                        val base = channelColors[channel]
                        drawRect(
                            color = base.copy(alpha = density.coerceIn(0f, 1f)),
                            topLeft = Offset(
                                stripX + column * paradeColW,
                                size.height - (level + 1) * levelH,
                            ),
                            size = Size(paradeColW + 1f, levelH + 1f),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Histogram", color = EditorColors.TextSecondary, fontSize = 11.sp)
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black)
                .border(1.dp, EditorColors.Border, RoundedCornerShape(6.dp)),
        ) {
            val data = scopeData ?: return@Canvas
            val channelColors = listOf(
                Color(1f, 0.3f, 0.3f, 0.55f),
                Color(0.3f, 1f, 0.4f, 0.55f),
                Color(0.35f, 0.55f, 1f, 0.55f),
            )
            val barW = size.width / 256f
            for (channel in 0..2) {
                for (i in 0 until 256) {
                    val h = data.histogram[channel][i] * size.height
                    if (h < 1f) continue
                    drawRect(
                        color = channelColors[channel],
                        topLeft = Offset(i * barW, size.height - h),
                        size = Size(barW + 0.5f, h),
                    )
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawScopeGrid(
    xOffset: Float,
    width: Float,
) {
    for (i in 0..4) {
        val y = size.height * i / 4f
        drawLine(
            Color(0xFF333333),
            Offset(xOffset, y), Offset(xOffset + width, y),
            strokeWidth = 1f,
        )
    }
}
