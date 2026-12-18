package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val TomatoLightColorScheme = lightColorScheme(
    primary = TomatoRed,
    onPrimary = Color.White,
    primaryContainer = TomatoSoftBg,
    onPrimaryContainer = TomatoDeep,
    secondary = TomatoOrange,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFF3ED),
    onSecondaryContainer = Color(0xFF7A2810),
    tertiary = WarmGold,
    onTertiary = Color.White,
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceMuted,
    outline = LightOutline,
    outlineVariant = Color(0xFFEAECEF)
)

private val TomatoDarkColorScheme = darkColorScheme(
    primary = TomatoOrange,
    onPrimary = Color.White,
    primaryContainer = TomatoSoftDarkBg,
    onPrimaryContainer = Color(0xFFFFB4A1),
    secondary = TomatoRed,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF2E1E19),
    onSecondaryContainer = Color(0xFFFFC5B5),
    tertiary = WarmGold,
    onTertiary = Color.Black,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceMuted,
    outline = DarkOutline,
    outlineVariant = Color(0xFF28282C)
)

val TomatoShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) TomatoDarkColorScheme else TomatoLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = TomatoShapes,
        content = content
    )
}
