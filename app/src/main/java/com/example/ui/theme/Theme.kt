package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = ForestPrimary,
    onPrimary = ForestOnPrimary,
    primaryContainer = ForestPrimaryContainer,
    onPrimaryContainer = ForestOnPrimaryContainer,
    secondary = MossSecondary,
    onSecondary = MossOnSecondary,
    secondaryContainer = MossSecondaryContainer,
    onSecondaryContainer = MossOnSecondaryContainer,
    tertiary = TrailTertiary,
    onTertiary = TrailOnTertiary,
    tertiaryContainer = TrailTertiaryContainer,
    onTertiaryContainer = TrailOnTertiaryContainer,
    background = MeadowBackground,
    onBackground = PineInk,
    surface = WarmParchmentSurface,
    onSurface = PineInk,
    surfaceVariant = SageSurfaceVariant,
    onSurfaceVariant = MutedMossText,
    surfaceContainerLowest = WarmParchmentSurface,
    surfaceContainerLow = ChatBubbleSurface,
    surfaceContainer = NavStatusSurface,
    surfaceContainerHigh = BadgeSurface,
    surfaceContainerHighest = ForestPrimaryContainer,
    outline = SageOutline,
    outlineVariant = SoftLeafBorder,
    error = AlertCoral,
    onError = AlertOnCoral,
    errorContainer = AlertCoralContainer,
    onErrorContainer = AlertOnCoralContainer,
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkForestPrimary,
    onPrimary = DarkForestOnPrimary,
    primaryContainer = DarkForestPrimaryContainer,
    onPrimaryContainer = DarkForestOnPrimaryContainer,
    secondary = DarkMossSecondary,
    onSecondary = DarkMossOnSecondary,
    secondaryContainer = DarkMossSecondaryContainer,
    onSecondaryContainer = DarkMossOnSecondaryContainer,
    tertiary = DarkTrailTertiary,
    onTertiary = DarkTrailOnTertiary,
    tertiaryContainer = DarkTrailTertiaryContainer,
    onTertiaryContainer = DarkTrailOnTertiaryContainer,
    background = DarkWoodlandBackground,
    onBackground = DarkWoodlandOnSurface,
    surface = DarkWoodlandSurface,
    onSurface = DarkWoodlandOnSurface,
    surfaceVariant = DarkWoodlandSurfaceVariant,
    onSurfaceVariant = DarkWoodlandOnSurfaceVariant,
    surfaceContainerLowest = DarkWoodlandBackground,
    surfaceContainerLow = DarkWoodlandSurface,
    surfaceContainer = DarkWoodlandSurfaceVariant,
    surfaceContainerHigh = DarkWoodlandSurfaceHigh,
    surfaceContainerHighest = DarkForestPrimaryContainer,
    outline = DarkWoodlandOutline,
    outlineVariant = DarkWoodlandOutlineVariant,
    error = DarkAlertCoral,
    onError = DarkAlertOnCoral,
    errorContainer = DarkAlertCoralContainer,
    onErrorContainer = DarkAlertOnCoralContainer,
)

val BosBuddyShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

@Composable
fun BosBuddyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = BosBuddyShapes,
        content = content,
    )
}
