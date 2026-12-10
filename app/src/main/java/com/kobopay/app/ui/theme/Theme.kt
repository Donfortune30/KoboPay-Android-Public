package com.kobopay.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = KoboGreen,
    onPrimary = Color.White,
    primaryContainer = KoboGreenContainer,
    onPrimaryContainer = KoboGreenDark,
    secondary = KoboGreenDark,
    onSecondary = Color.White,
    secondaryContainer = KoboGreenContainer,
    onSecondaryContainer = KoboGreenDark,
    background = SurfaceLight,
    onBackground = InkDark,
    surface = Color.White,
    onSurface = InkDark,
    surfaceVariant = Color(0xFFE9F0EC),
    onSurfaceVariant = InkMuted,
    outline = Color(0xFFC9D6CF),
    error = ErrorRed,
    onError = Color.White
)

private val DarkColors = darkColorScheme(
    primary = KoboGreenLight,
    onPrimary = Color(0xFF003822),
    primaryContainer = Color(0xFF005233),
    onPrimaryContainer = Color(0xFFB8F1D2),
    secondary = KoboGreenLight,
    onSecondary = Color(0xFF003822),
    background = Color(0xFF0E1512),
    onBackground = Color(0xFFE1E9E4),
    surface = Color(0xFF151D19),
    onSurface = Color(0xFFE1E9E4),
    surfaceVariant = Color(0xFF22332B),
    onSurfaceVariant = Color(0xFFB7C7BE),
    outline = Color(0xFF3C4B43),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005)
)

@Composable
fun KoboPayTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = KoboPayTypography,
        content = content
    )
}