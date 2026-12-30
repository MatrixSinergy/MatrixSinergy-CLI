package com.matrixsinergy.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.storage.AppThemeMode

data class MatrixPalette(
    val bg: Color,
    val surface: Color,
    val card: Color,
    val userBubble: Color,
    val codeBg: Color,
    val accent: Color,
    val accentStrong: Color,
    val muted: Color,
    val border: Color,
    val text: Color,
    val amber: Color,
    val error: Color,
    val isLight: Boolean,
)

private val PaletteMatrix = MatrixPalette(
    bg = Color(0xFF090D0B),
    surface = Color(0xFF101714),
    card = Color(0xFF15201B),
    userBubble = Color(0xFF132D22),
    codeBg = Color(0xFF0B120E),
    accent = Color(0xFF34D399),
    accentStrong = Color(0xFF10B981),
    muted = Color(0xFF7FA08E),
    border = Color(0xFF1E3A2C),
    text = Color(0xFFECF6F1),
    amber = Color(0xFFF59E0B),
    error = Color(0xFFF87171),
    isLight = false,
)

// Negro Puro OLED (#000000 real, sin gris simulado)
private val PaletteOledBlack = MatrixPalette(
    bg = Color(0xFF000000),
    surface = Color(0xFF000000),
    card = Color(0xFF0A0A0A),
    userBubble = Color(0xFF121F18),
    codeBg = Color(0xFF080808),
    accent = Color(0xFF34D399),
    accentStrong = Color(0xFF10B981),
    muted = Color(0xFF8A9A91),
    border = Color(0xFF1C1C1C),
    text = Color(0xFFFFFFFF),
    amber = Color(0xFFF59E0B),
    error = Color(0xFFF87171),
    isLight = false,
)

// Blanco Claro real (#FFFFFF limpio estilo Edge Gallery)
private val PaletteLight = MatrixPalette(
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFF7F9F8),
    card = Color(0xFFF0F4F2),
    userBubble = Color(0xFFE3F5EC),
    codeBg = Color(0xFFEEF2F0),
    accent = Color(0xFF059669),
    accentStrong = Color(0xFF047857),
    muted = Color(0xFF52665C),
    border = Color(0xFFD6E2DC),
    text = Color(0xFF101914),
    amber = Color(0xFFD97706),
    error = Color(0xFFDC2626),
    isLight = true,
)

val LocalMatrixPalette = staticCompositionLocalOf { PaletteMatrix }

private val MatrixTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun MatrixTheme(
    mode: AppThemeMode = AppThemeMode.MATRIX,
    content: @Composable () -> Unit,
) {
    val pal = when (mode) {
        AppThemeMode.MATRIX -> PaletteMatrix
        AppThemeMode.OLED_BLACK -> PaletteOledBlack
        AppThemeMode.LIGHT -> PaletteLight
    }

    val scheme = if (pal.isLight) {
        lightColorScheme(
            primary = pal.accentStrong,
            onPrimary = Color.White,
            primaryContainer = pal.userBubble,
            onPrimaryContainer = pal.text,
            secondary = pal.accent,
            onSecondary = Color.White,
            background = pal.bg,
            onBackground = pal.text,
            surface = pal.surface,
            onSurface = pal.text,
            surfaceVariant = pal.card,
            onSurfaceVariant = pal.muted,
            outline = pal.border,
            error = pal.error,
            onError = Color.White,
        )
    } else {
        darkColorScheme(
            primary = pal.accent,
            onPrimary = Color.Black,
            primaryContainer = pal.userBubble,
            onPrimaryContainer = pal.text,
            secondary = pal.accentStrong,
            onSecondary = Color.Black,
            background = pal.bg,
            onBackground = pal.text,
            surface = pal.surface,
            onSurface = pal.text,
            surfaceVariant = pal.card,
            onSurfaceVariant = pal.muted,
            outline = pal.border,
            error = pal.error,
            onError = Color.Black,
        )
    }

    CompositionLocalProvider(LocalMatrixPalette provides pal) {
        MaterialTheme(
            colorScheme = scheme,
            typography = MatrixTypography,
            content = content
        )
    }
}
