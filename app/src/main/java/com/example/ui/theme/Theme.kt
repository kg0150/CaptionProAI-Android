package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CaptionProDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = StudioObsidian,
    primaryContainer = Color(0xFF003844),
    onPrimaryContainer = ElectricCyan,
    secondary = NeonEmerald,
    onSecondary = StudioObsidian,
    secondaryContainer = Color(0xFF0B3A1D),
    onSecondaryContainer = NeonEmerald,
    tertiary = StudioGold,
    onTertiary = StudioObsidian,
    background = StudioObsidian,
    onBackground = TextPrimary,
    surface = StudioDeepSlate,
    onSurface = TextPrimary,
    surfaceVariant = StudioCardSurface,
    onSurfaceVariant = TextSecondary,
    surfaceContainerHigh = StudioElevatedSurface,
    outline = StudioBorderSubtle,
    error = ErrorCrimson,
    onError = StudioObsidian
)

@Composable
fun CaptionProTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CaptionProDarkColorScheme,
        typography = CaptionProTypography,
        content = content
    )
}
