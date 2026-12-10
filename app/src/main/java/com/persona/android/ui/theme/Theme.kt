package com.persona.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

data class LuminaPalette(
    val background: Color,
    val sidebar: Color,
    val elevated: Color,
    val card: Color,
    val composer: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val soft: Color,
    val muted: Color,
    val accent: Color,
    val accentCyan: Color,
    val accentWarm: Color,
    val success: Color,
    val warn: Color,
    val danger: Color
)

val LuminaDarkPalette = LuminaPalette(
    background = Color(0xFF15151B),
    sidebar = Color(0xFF111116),
    elevated = Color(0xFF1B1B23),
    card = Color(0xFF1E1E28),
    composer = Color(0xEB14141B),
    border = Color(0x14FFFFFF),
    borderStrong = Color(0x26FFFFFF),
    text = Color(0xFFF3F3F7),
    soft = Color(0xC7F3F3F7),
    muted = Color(0x7AF3F3F7),
    accent = Color(0xFFA892FF),
    accentCyan = Color(0xFF6FD0F5),
    accentWarm = Color(0xFFFF8A5C),
    success = Color(0xFF34D399),
    warn = Color(0xFFFBBF24),
    danger = Color(0xFFF87171)
)

val LuminaOledPalette = LuminaDarkPalette.copy(
    background = Color(0xFF000000),
    sidebar = Color(0xFF050508),
    elevated = Color(0xFF0C0C11),
    card = Color(0xFF101016),
    composer = Color(0xF208080C)
)

val LocalLumina = staticCompositionLocalOf { LuminaOledPalette }

fun nodeTypeColor(type: String): Color = when (type.lowercase()) {
    "self" -> Color(0xFFFFFFFF)
    "person" -> Color(0xFFFBBF24)
    "channel" -> Color(0xFFF472B6)
    "concept", "memory" -> Color(0xFFC084FC)
    "rule", "capability" -> Color(0xFF2DD4BF)
    "project" -> Color(0xFF34D399)
    "tool", "organization" -> Color(0xFFFB923C)
    "skill", "location" -> Color(0xFFA3E635)
    "event" -> Color(0xFFF87171)
    "preference" -> Color(0xFFF472B6)
    "topic" -> Color(0xFF8B8FA3)
    else -> Color(0xFF60A5FA)
}

private val LuminaTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun PersonaTheme(
    oledBlack: Boolean = true,
    content: @Composable () -> Unit
) {
    val palette = if (oledBlack) LuminaOledPalette else LuminaDarkPalette
    val colorScheme = darkColorScheme(
        primary = palette.accent,
        secondary = palette.accentCyan,
        tertiary = palette.accentWarm,
        background = palette.background,
        surface = palette.elevated,
        surfaceVariant = palette.card,
        onBackground = palette.text,
        onSurface = palette.text,
        onSurfaceVariant = palette.soft,
        outline = palette.borderStrong,
        error = palette.danger
    )

    CompositionLocalProvider(LocalLumina provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = LuminaTypography,
            content = content
        )
    }
}
