package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

val TomatoRed = Color(0xFFFA4B2A)
val TomatoOrange = Color(0xFFFF5F2E)
val TomatoDeep = Color(0xFFD93617)
val TomatoSoftBg = Color(0xFFFFEFEA)
val TomatoSoftDarkBg = Color(0xFF3A1D17)

val LightBackground = Color(0xFFF6F7F9)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFEEEFF2)
val LightOnSurface = Color(0xFF1A1C1E)
val LightOnSurfaceMuted = Color(0xFF6B7280)
val LightOutline = Color(0xFFE5E7EB)

val DarkBackground = Color(0xFF121212)
val DarkSurface = Color(0xFF1E1E1E)
val DarkSurfaceVariant = Color(0xFF2A2A2D)
val DarkOnSurface = Color(0xFFF2F3F5)
val DarkOnSurfaceMuted = Color(0xFF9CA3AF)
val DarkOutline = Color(0xFF323236)

val WarmGold = Color(0xFFF59E0B)
val EmeraldOnline = Color(0xFF10B981)
val WarningAmber = Color(0xFFEAB308)

val TomatoGradientBrush = Brush.horizontalGradient(
    colors = listOf(TomatoRed, TomatoOrange)
)

val CoverPalettePairs = listOf(
    Pair(Color(0xFFFA4B2A), Color(0xFFFF7A45)),
    Pair(Color(0xFF1E3A5F), Color(0xFF35639B)),
    Pair(Color(0xFF2D4F43), Color(0xFF4B846E)),
    Pair(Color(0xFF5C2D46), Color(0xFF9E4770)),
    Pair(Color(0xFF4A3728), Color(0xFF8C6239)),
    Pair(Color(0xFF2F3542), Color(0xFF57606F))
)
