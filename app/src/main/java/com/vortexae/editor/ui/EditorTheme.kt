package com.vortexae.editor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** After Effects-inspired dark palette: neutral greys, one accent, no gradients. */
object EditorColors {
    val Background = Color(0xFF161616)
    val Panel = Color(0xFF1E1E1E)
    val PanelRaised = Color(0xFF262626)
    val PanelHeader = Color(0xFF2D2D2D)
    val Border = Color(0xFF3A3A3A)
    val TextPrimary = Color(0xFFE8E8E8)
    val TextSecondary = Color(0xFFA8A8A8)
    val TextMuted = Color(0xFF767676)
    val Accent = Color(0xFF4CC9F0)
    val AccentPurple = Color(0xFF7B61FF)
    val Warning = Color(0xFFFFB454)
    val ClipVideo = Color(0xFF2E5E8C)
    val ClipVideoAlt = Color(0xFF5B4A8A)
    val ClipAudio = Color(0xFF2E7D5B)
    val ClipText = Color(0xFF8A6D2E)
}

@Composable
fun EditorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = EditorColors.Accent,
            secondary = EditorColors.AccentPurple,
            background = EditorColors.Background,
            surface = EditorColors.Panel,
            surfaceVariant = EditorColors.PanelRaised,
            onBackground = EditorColors.TextPrimary,
            onSurface = EditorColors.TextPrimary,
            onSurfaceVariant = EditorColors.TextSecondary,
            outline = EditorColors.Border,
        ),
        typography = Typography(
            titleMedium = TextStyle(
                fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            ),
            labelMedium = TextStyle(
                fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
            ),
            bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp),
        ),
        content = content,
    )
}
