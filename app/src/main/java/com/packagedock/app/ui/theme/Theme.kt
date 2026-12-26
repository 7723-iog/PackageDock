package com.packagedock.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F5F4A),
    onPrimary = Color.White,
    secondary = Color(0xFF52655C),
    background = Color(0xFFF8F9FA),
    surface = Color(0xFFF8F9FA),
    surfaceVariant = Color(0xFFE8EEE9),
    outline = Color(0xFFB7C2BB),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FD4B8),
    secondary = Color(0xFFB9CCBF),
)

@Composable
fun PackageDockTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
