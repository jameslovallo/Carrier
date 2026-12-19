package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val FallbackDarkColorScheme = darkColorScheme(
    primary = DayfeedDarkPrimary,
    onPrimary = DayfeedDarkOnPrimary,
    primaryContainer = DayfeedDarkPrimaryContainer,
    onPrimaryContainer = DayfeedDarkOnPrimaryContainer,
    secondary = DayfeedDarkSecondary,
    onSecondary = DayfeedDarkOnSecondary,
    secondaryContainer = DayfeedDarkSecondaryContainer,
    onSecondaryContainer = DayfeedDarkOnSecondaryContainer,
    tertiary = DayfeedDarkTertiary,
    onTertiary = DayfeedDarkOnTertiary,
    tertiaryContainer = DayfeedDarkTertiaryContainer,
    onTertiaryContainer = DayfeedDarkOnTertiaryContainer,
    background = DayfeedDarkBackground,
    onBackground = DayfeedDarkOnBackground,
    surface = DayfeedDarkSurface,
    onSurface = DayfeedDarkOnSurface,
    surfaceVariant = DayfeedDarkSurfaceVariant,
    onSurfaceVariant = DayfeedDarkOnSurfaceVariant,
    surfaceContainerLowest = DayfeedDarkSurfaceContainerLowest,
    surfaceContainerLow = DayfeedDarkSurfaceContainerLow,
    surfaceContainer = DayfeedDarkSurfaceContainer,
    surfaceContainerHigh = DayfeedDarkSurfaceContainerHigh,
    surfaceContainerHighest = DayfeedDarkSurfaceContainerHighest,
    outline = DayfeedDarkOutline,
    outlineVariant = DayfeedDarkOutlineVariant,
)

private val FallbackLightColorScheme = lightColorScheme(
    primary = DayfeedLightPrimary,
    onPrimary = DayfeedLightOnPrimary,
    primaryContainer = DayfeedLightPrimaryContainer,
    onPrimaryContainer = DayfeedLightOnPrimaryContainer,
    secondary = DayfeedLightSecondary,
    onSecondary = DayfeedLightOnSecondary,
    secondaryContainer = DayfeedLightSecondaryContainer,
    onSecondaryContainer = DayfeedLightOnSecondaryContainer,
    tertiary = DayfeedLightTertiary,
    onTertiary = DayfeedLightOnTertiary,
    tertiaryContainer = DayfeedLightTertiaryContainer,
    onTertiaryContainer = DayfeedLightOnTertiaryContainer,
    background = DayfeedLightBackground,
    onBackground = DayfeedLightOnBackground,
    surface = DayfeedLightSurface,
    onSurface = DayfeedLightOnSurface,
    surfaceVariant = DayfeedLightSurfaceVariant,
    onSurfaceVariant = DayfeedLightOnSurfaceVariant,
    surfaceContainerLowest = DayfeedLightSurfaceContainerLowest,
    surfaceContainerLow = DayfeedLightSurfaceContainerLow,
    surfaceContainer = DayfeedLightSurfaceContainer,
    surfaceContainerHigh = DayfeedLightSurfaceContainerHigh,
    surfaceContainerHighest = DayfeedLightSurfaceContainerHighest,
    outline = DayfeedLightOutline,
    outlineVariant = DayfeedLightOutlineVariant,
)

val DayfeedShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun DayfeedTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> FallbackDarkColorScheme
        else -> FallbackLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = DayfeedShapes,
        typography = DayfeedTypography,
        content = content,
    )
}
