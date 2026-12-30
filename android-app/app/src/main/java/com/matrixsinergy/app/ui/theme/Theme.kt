package com.matrixsinergy.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val MatrixBg = Color(0xFF090D0B)
val MatrixSurface = Color(0xFF101714)
val MatrixCard = Color(0xFF15201B)
val MatrixUserBubble = Color(0xFF132D22)
val MatrixAccent = Color(0xFF34D399)
val MatrixAccentStrong = Color(0xFF10B981)
val MatrixMuted = Color(0xFF7FA08E)
val MatrixBorder = Color(0xFF1E3A2C)
val MatrixText = Color(0xFFECF6F1)
val MatrixAmber = Color(0xFFF59E0B)
val MatrixError = Color(0xFFF87171)

private val MatrixColors = darkColorScheme(
    primary = MatrixAccent,
    onPrimary = MatrixBg,
    primaryContainer = MatrixUserBubble,
    onPrimaryContainer = MatrixText,
    secondary = MatrixAccentStrong,
    onSecondary = MatrixBg,
    background = MatrixBg,
    onBackground = MatrixText,
    surface = MatrixSurface,
    onSurface = MatrixText,
    surfaceVariant = MatrixCard,
    onSurfaceVariant = MatrixMuted,
    outline = MatrixBorder,
    error = MatrixError,
    onError = MatrixBg,
)

private val MatrixTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun MatrixTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MatrixColors,
        typography = MatrixTypography,
        content = content
    )
}
