package com.example.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

object AppSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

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
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

// Backwards-compatible shape alias
val TomatoShapes = MewcpShapes

@Composable
private fun animateColorScheme(target: ColorScheme): ColorScheme {
    val spec = tween<androidx.compose.ui.graphics.Color>(durationMillis = 260)
    return target.copy(
        primary = animateColorAsState(target.primary, spec, label = "cs_primary").value,
        onPrimary = animateColorAsState(target.onPrimary, spec, label = "cs_onPrimary").value,
        primaryContainer = animateColorAsState(target.primaryContainer, spec, label = "cs_primaryContainer").value,
        onPrimaryContainer = animateColorAsState(target.onPrimaryContainer, spec, label = "cs_onPrimaryContainer").value,
        secondary = animateColorAsState(target.secondary, spec, label = "cs_secondary").value,
        onSecondary = animateColorAsState(target.onSecondary, spec, label = "cs_onSecondary").value,
        secondaryContainer = animateColorAsState(target.secondaryContainer, spec, label = "cs_secondaryContainer").value,
        onSecondaryContainer = animateColorAsState(target.onSecondaryContainer, spec, label = "cs_onSecondaryContainer").value,
        tertiary = animateColorAsState(target.tertiary, spec, label = "cs_tertiary").value,
        background = animateColorAsState(target.background, spec, label = "cs_background").value,
        onBackground = animateColorAsState(target.onBackground, spec, label = "cs_onBackground").value,
        surface = animateColorAsState(target.surface, spec, label = "cs_surface").value,
        onSurface = animateColorAsState(target.onSurface, spec, label = "cs_onSurface").value,
        surfaceVariant = animateColorAsState(target.surfaceVariant, spec, label = "cs_surfaceVariant").value,
        onSurfaceVariant = animateColorAsState(target.onSurfaceVariant, spec, label = "cs_onSurfaceVariant").value,
        surfaceContainerLowest = animateColorAsState(target.surfaceContainerLowest, spec, label = "cs_scLowest").value,
        surfaceContainerLow = animateColorAsState(target.surfaceContainerLow, spec, label = "cs_scLow").value,
        surfaceContainer = animateColorAsState(target.surfaceContainer, spec, label = "cs_sc").value,
        surfaceContainerHigh = animateColorAsState(target.surfaceContainerHigh, spec, label = "cs_scHigh").value,
        surfaceContainerHighest = animateColorAsState(target.surfaceContainerHighest, spec, label = "cs_scHighest").value,
        outline = animateColorAsState(target.outline, spec, label = "cs_outline").value,
        outlineVariant = animateColorAsState(target.outlineVariant, spec, label = "cs_outlineVariant").value
    )
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val targetColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MewcpDarkColorScheme
        else -> MewcpLightColorScheme
    }
    val colorScheme = animateColorScheme(targetColorScheme)

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = MewcpShapes,
        content = content
    )
}
