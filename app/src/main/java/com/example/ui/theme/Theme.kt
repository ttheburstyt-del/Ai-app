package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = TerracottaPrimary,
    onPrimary = OnTerracottaPrimary,
    primaryContainer = TerracottaContainer,
    onPrimaryContainer = OnTerracottaContainer,
    secondary = TwilightIndigoSecondary,
    onSecondary = OnTwilightIndigoSecondary,
    secondaryContainer = TwilightIndigoContainer,
    onSecondaryContainer = OnTwilightIndigoContainer,
    tertiary = MarigoldTertiary,
    onTertiary = OnMarigoldTertiary,
    tertiaryContainer = MarigoldContainer,
    onTertiaryContainer = OnMarigoldContainer,
    background = ParchmentBackground,
    onBackground = EspressoOnBackground,
    surface = ParchmentSurface,
    onSurface = EspressoOnBackground,
    surfaceVariant = ParchmentSurfaceVariant,
    onSurfaceVariant = WarmTaupeOnSurfaceVariant,
    outline = WarmOutline,
    outlineVariant = WarmOutlineVariant,
    surfaceContainerLow = WarmSurfaceContainerLow,
    surfaceContainer = WarmSurfaceContainer,
    surfaceContainerHigh = WarmSurfaceContainerHigh,
    error = ErrorLight,
    onError = OnErrorLight,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight
)

private val DarkColors = darkColorScheme(
    primary = CoralGlowPrimaryDark,
    onPrimary = OnCoralGlowPrimaryDark,
    primaryContainer = CoralGlowContainerDark,
    onPrimaryContainer = OnCoralGlowContainerDark,
    secondary = LavenderTwilightSecondaryDark,
    onSecondary = OnLavenderTwilightSecondaryDark,
    secondaryContainer = LavenderTwilightContainerDark,
    onSecondaryContainer = OnLavenderTwilightContainerDark,
    tertiary = SaffronSparkTertiaryDark,
    onTertiary = OnSaffronSparkTertiaryDark,
    tertiaryContainer = SaffronSparkContainerDark,
    onTertiaryContainer = OnSaffronSparkContainerDark,
    background = ObsidianBackgroundDark,
    onBackground = WarmCreamOnBackgroundDark,
    surface = ObsidianSurfaceDark,
    onSurface = WarmCreamOnBackgroundDark,
    surfaceVariant = PlumSurfaceVariantDark,
    onSurfaceVariant = SoftTaupeOnSurfaceVariantDark,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    error = ErrorDark,
    onError = OnErrorDark,
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark
)

val CompanionShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun CompanionTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CompanionTypography,
        shapes = CompanionShapes,
        content = content
    )
}
