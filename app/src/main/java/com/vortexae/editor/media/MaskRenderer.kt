package com.vortexae.editor.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.vortexae.editor.model.MaskPath
import com.vortexae.editor.model.MaskVertex
import kotlin.math.max

/**
 * Rasterizes a bezier pen mask into an alpha bitmap for the GPU:
 * filled path, expansion via stroke, feather via layered soft strokes
 * (per-vertex feather averaged for the edge falloff).
 */
object MaskRenderer {

    fun render(mask: MaskPath, timeSec: Float, width: Int, height: Int): Bitmap? {
        val vertices = mask.verticesAt(timeSec)
        if (vertices.size < 3 || width <= 0 || height <= 0) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (mask.inverted) {
            canvas.drawColor(Color.WHITE)
        }
        val path = buildPath(vertices, width, height)
        val averageFeather = vertices.map { it.feather }.average().toFloat()
        val featherPx = averageFeather * max(width, height) * 0.25f
        val expansionPx = mask.expansion * max(width, height)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (mask.inverted) Color.TRANSPARENT else Color.WHITE
            style = Paint.Style.FILL
            if (mask.inverted) {
                xfermode = android.graphics.PorterDuffXfermode(
                    android.graphics.PorterDuff.Mode.CLEAR
                )
            }
        }
        canvas.drawPath(path, fillPaint)

        // Expansion / contraction edge + feather falloff strokes.
        val steps = 6
        for (step in steps downTo 1) {
            val fraction = step.toFloat() / steps
            val strokeWidth = (featherPx * fraction + expansionPx * 2f)
                .coerceAtLeast(0f)
            if (strokeWidth <= 0f) continue
            val alpha = ((1f - fraction) * 0.5f + 0.1f).coerceIn(0f, 1f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(
                    (alpha * 255).toInt(), 255, 255, 255,
                )
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                strokeJoin = Paint.Join.ROUND
                if (mask.inverted) {
                    xfermode = android.graphics.PorterDuffXfermode(
                        android.graphics.PorterDuff.Mode.CLEAR
                    )
                }
            }
            canvas.drawPath(path, paint)
        }
        if (expansionPx > 0f) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = expansionPx * 2f
                strokeJoin = Paint.Join.ROUND
                if (mask.inverted) {
                    xfermode = android.graphics.PorterDuffXfermode(
                        android.graphics.PorterDuff.Mode.CLEAR
                    )
                }
            }
            canvas.drawPath(path, paint)
        }
        return bitmap
    }

    fun buildPath(vertices: List<MaskVertex>, width: Int, height: Int): Path {
        val path = Path()
        if (vertices.isEmpty()) return path
        val first = vertices.first()
        path.moveTo(first.x * width, first.y * height)
        for (i in vertices.indices) {
            val current = vertices[i]
            val next = vertices[(i + 1) % vertices.size]
            val control1X = (current.x + current.outDx) * width
            val control1Y = (current.y + current.outDy) * height
            val control2X = (next.x + next.inDx) * width
            val control2Y = (next.y + next.inDy) * height
            if (current.outDx == 0f && current.outDy == 0f &&
                next.inDx == 0f && next.inDy == 0f
            ) {
                path.lineTo(next.x * width, next.y * height)
            } else {
                path.cubicTo(
                    control1X, control1Y, control2X, control2Y,
                    next.x * width, next.y * height,
                )
            }
        }
        path.close()
        return path
    }
}
