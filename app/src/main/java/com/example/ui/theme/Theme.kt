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

val MewcpLightColorScheme = lightColorScheme(
    primary = MewcpMidnightBlue,
    onPrimary = MewcpKraftPaper,
    primaryContainer = MewcpLightPrimaryContainer,
    onPrimaryContainer = MewcpLightOnPrimaryContainer,
    secondary = MewcpWarmWood,
    onSecondary = MewcpKraftPaper,
    secondaryContainer = MewcpLightSecondaryContainer,
    onSecondaryContainer = MewcpLightOnSecondaryContainer,
    tertiary = MewcpCatEarBlush,
    onTertiary = MewcpMidnightBlue,
    tertiaryContainer = MewcpLightTertiaryContainer,
    onTertiaryContainer = MewcpLightOnTertiaryContainer,
    background = MewcpKraftPaper,
    onBackground = MewcpMidnightBlue,
    surface = MewcpKraftPaper,
    onSurface = MewcpMidnightBlue,
    surfaceVariant = MewcpLightSurfaceVariant,
    onSurfaceVariant = MewcpLightOnSurfaceVariant,
    surfaceContainerLowest = MewcpLightSurfaceLowest,
    surfaceContainerLow = MewcpLightSurfaceLow,
    surfaceContainer = MewcpLightSurfaceContainer,
    surfaceContainerHigh = MewcpLightSurfaceHigh,
    surfaceContainerHighest = MewcpLightSurfaceHighest,
    outline = MewcpLightOutline,
    outlineVariant = MewcpLightOutlineVariant
)

val MewcpDarkColorScheme = darkColorScheme(
    primary = MewcpBellGold,
    onPrimary = MewcpMidnightBlue,
    primaryContainer = MewcpDarkPrimaryContainer,
    onPrimaryContainer = MewcpDarkOnPrimaryContainer,
    secondary = MewcpCatEarBlush,
    onSecondary = MewcpMidnightBlue,
    secondaryContainer = MewcpDarkSecondaryContainer,
    onSecondaryContainer = MewcpDarkOnSecondaryContainer,
    tertiary = MewcpWarmWood,
    onTertiary = MewcpKraftPaper,
    tertiaryContainer = MewcpDarkTertiaryContainer,
    onTertiaryContainer = MewcpDarkOnTertiaryContainer,
    background = MewcpMidnightBlue,
    onBackground = MewcpKraftPaper,
    surface = MewcpMidnightBlue,
    onSurface = MewcpKraftPaper,
    surfaceVariant = MewcpDarkSurfaceVariant,
    onSurfaceVariant = MewcpDarkOnSurfaceVariant,
    surfaceContainerLowest = MewcpDarkSurfaceLowest,
    surfaceContainerLow = MewcpDarkSurfaceLow,
    surfaceContainer = MewcpDarkSurfaceContainer,
    surfaceContainerHigh = MewcpDarkSurfaceHigh,
    surfaceContainerHighest = MewcpDarkSurfaceHighest,
    outline = MewcpDarkOutline,
    outlineVariant = MewcpDarkOutlineVariant
)

val MewcpShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

// Backwards-compatible shape alias
val TomatoShapes = MewcpShapes

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MewcpDarkColorScheme
        else -> MewcpLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = MewcpShapes,
        content = content
    )
}
