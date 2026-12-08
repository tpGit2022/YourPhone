package com.seeksky.yourdevice

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFF385B90),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E5FF),
    onPrimaryContainer = Color(0xFF16375F),
    secondary = Color(0xFF4B6076),
    secondaryContainer = Color(0xFFDEE9F8),
    onSecondaryContainer = Color(0xFF24384D),
    tertiary = Color(0xFF2D6856),
    tertiaryContainer = Color(0xFFBCEBDA),
    onTertiaryContainer = Color(0xFF174A3B),
    background = Color(0xFFF7F8FC),
    onBackground = Color(0xFF191E2A),
    surface = Color(0xFFF7F8FC),
    onSurface = Color(0xFF191E2A),
    surfaceContainerLow = Color(0xFFF0F3FA),
    surfaceContainer = Color(0xFFE9EEF7),
    surfaceContainerHigh = Color(0xFFE3E9F4),
    onSurfaceVariant = Color(0xFF4A566A),
    outline = Color(0xFF778399),
    outlineVariant = Color(0xFFC9D2E0),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA9C8FF),
    onPrimary = Color(0xFF18355F),
    primaryContainer = Color(0xFF294677),
    onPrimaryContainer = Color(0xFFDDE8FF),
    secondary = Color(0xFFB5C7E1),
    secondaryContainer = Color(0xFF303E53),
    onSecondaryContainer = Color(0xFFDCE8FB),
    tertiary = Color(0xFFA4DEC8),
    tertiaryContainer = Color(0xFF244C42),
    onTertiaryContainer = Color(0xFFC3FAE6),
    background = Color(0xFF121722),
    onBackground = Color(0xFFE4EAF7),
    surface = Color(0xFF121722),
    onSurface = Color(0xFFE4EAF7),
    surfaceContainerLow = Color(0xFF171D2A),
    surfaceContainer = Color(0xFF1D2434),
    surfaceContainerHigh = Color(0xFF263044),
    onSurfaceVariant = Color(0xFFBBC8DE),
    outline = Color(0xFF8896AE),
    outlineVariant = Color(0xFF3C485C),
)

private val DeviceShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
internal fun YourDeviceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = DeviceShapes,
        content = content,
    )
}
