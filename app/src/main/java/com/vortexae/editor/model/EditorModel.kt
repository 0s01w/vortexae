package com.vortexae.editor.model

/** Responsive layout modes: phone portrait / phone landscape & small tablet / tablet & DeX. */
enum class LayoutMode { COMPACT, MEDIUM, EXPANDED }

fun layoutModeForWidth(widthDp: Float): LayoutMode = when {
    widthDp < 600f -> LayoutMode.COMPACT
    widthDp < 840f -> LayoutMode.MEDIUM
    else -> LayoutMode.EXPANDED
}

fun formatTimecode(seconds: Float, fps: Int = 30): String {
    val totalFrames = (seconds.coerceAtLeast(0f) * fps).toInt()
    val frames = totalFrames % fps
    val totalSec = totalFrames / fps
    val s = totalSec % 60
    val m = (totalSec / 60) % 60
    val h = totalSec / 3600
    return "%02d:%02d:%02d:%02d".format(h, m, s, frames)
}
