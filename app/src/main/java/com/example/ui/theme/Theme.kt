package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ZeroShieldDarkScheme = darkColorScheme(
    primary = CyberMint,
    onPrimary = OnCyberMint,
    primaryContainer = CyberMintContainer,
    onPrimaryContainer = OnCyberMintContainer,
    secondary = SkyCyan,
    onSecondary = OnSkyCyan,
    secondaryContainer = SkyCyanContainer,
    onSecondaryContainer = OnSkyCyanContainer,
    tertiary = AmberAlert,
    error = CrimsonBlock,
    onError = OnCrimsonBlock,
    errorContainer = CrimsonContainer,
    onErrorContainer = OnCrimsonContainer,
    background = ObsidianBg,
    onBackground = TextPrimaryDark,
    surface = ObsidianSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutline.copy(alpha = 0.55f)
)

private val ZeroShieldLightScheme = lightColorScheme(
    primary = EmeraldLight,
    onPrimary = OnEmeraldLight,
    primaryContainer = EmeraldLightContainer,
    onPrimaryContainer = OnEmeraldLightContainer,
    secondary = CyanLight,
    onSecondary = OnCyanLight,
    secondaryContainer = CyanLightContainer,
    onSecondaryContainer = OnCyanLightContainer,
    tertiary = AmberAlert,
    error = CrimsonBlock,
    onError = OnCrimsonBlock,
    background = LightBg,
    onBackground = TextPrimaryLight,
    surface = LightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = LightOutline,
    outlineVariant = LightOutline.copy(alpha = 0.6f)
)

val ZeroShieldShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun ZeroShieldTheme(
    darkTheme: Boolean = true, // Tactical Obsidian default; supports system light toggle if passed
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) ZeroShieldDarkScheme else ZeroShieldLightScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = ZeroShieldTypography,
        shapes = ZeroShieldShapes,
        content = content
    )
}
