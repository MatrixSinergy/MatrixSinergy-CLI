package com.matrixsinergy.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val MatrixBg = Color(0xFF0A0F0C)
val MatrixSurface = Color(0xFF111A14)
val MatrixCard = Color(0xFF16221A)
val MatrixGreen = Color(0xFF4CFF7A)
val MatrixGreenDim = Color(0xFF4D8A5E)
val MatrixBorder = Color(0xFF1F4D2E)
val MatrixText = Color(0xFFE6F5EA)
val MatrixError = Color(0xFFFF6B6B)

private val MatrixColors = darkColorScheme(
    primary = MatrixGreen,
    onPrimary = MatrixBg,
    secondary = MatrixGreenDim,
    background = MatrixBg,
    surface = MatrixSurface,
    surfaceVariant = MatrixCard,
    onBackground = MatrixText,
    onSurface = MatrixText,
    error = MatrixError,
)

@Composable
fun MatrixTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MatrixColors,
        content = content
    )
}
