package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// ==================== 喵CP阅读 (MewCP 书阁) Core Brand Palette ====================
/** 深夜星蓝 (Primary / Dark Background) */
val MewcpMidnightBlue = Color(0xFF1E2A3A)

/** 原木暖棕 (Secondary / Warm Literary Accent) */
val MewcpWarmWood = Color(0xFF8C6239)

/** 柔光铃金 (Dark Primary / Warm Gold Highlight) */
val MewcpBellGold = Color(0xFFE6A954)

/** 牛皮暖纸 (Light Background / Eye-Care Paper Surface) */
val MewcpKraftPaper = Color(0xFFF5EFE4)

/** 浅绯猫耳粉 (Blush Accent / Light Tertiary & Dark Secondary) */
val MewcpCatEarBlush = Color(0xFFE08E79)

// ==================== Light Mode Derived Containers (Soft Kraft Paper Hierarchy) ====================
val MewcpLightSurfaceLowest = Color(0xFFFAF6EE)
val MewcpLightSurfaceLow = Color(0xFFF0E7D8)
val MewcpLightSurfaceContainer = Color(0xFFEBE0CE)
val MewcpLightSurfaceHigh = Color(0xFFE4D6C1)
val MewcpLightSurfaceHighest = Color(0xFFDDD0BC)
val MewcpLightSurfaceVariant = Color(0xFFEAE0D0)
val MewcpLightOnSurfaceVariant = Color(0xFF5A4E43)
val MewcpLightOutline = Color(0xFFCBBBA4)
val MewcpLightOutlineVariant = Color(0xFFDFD3C0)

val MewcpLightPrimaryContainer = Color(0xFFE2E7ED)
val MewcpLightOnPrimaryContainer = MewcpMidnightBlue
val MewcpLightSecondaryContainer = Color(0xFFEDE0CE)
val MewcpLightOnSecondaryContainer = Color(0xFF4A311A)
val MewcpLightTertiaryContainer = Color(0xFFF7E2DB)
val MewcpLightOnTertiaryContainer = Color(0xFF5B2C20)

// ==================== Dark Mode Derived Containers (Deep Starry Night Hierarchy) ====================
val MewcpDarkSurfaceLowest = Color(0xFF17212E)
val MewcpDarkSurfaceLow = Color(0xFF223042)
val MewcpDarkSurfaceContainer = Color(0xFF26364A)
val MewcpDarkSurfaceHigh = Color(0xFF2C3E54)
val MewcpDarkSurfaceHighest = Color(0xFF334760)
val MewcpDarkSurfaceVariant = Color(0xFF29384C)
val MewcpDarkOnSurfaceVariant = Color(0xFFC5BEB2)
val MewcpDarkOutline = Color(0xFF47586E)
val MewcpDarkOutlineVariant = Color(0xFF314257)

val MewcpDarkPrimaryContainer = Color(0xFF3A3224)
val MewcpDarkOnPrimaryContainer = Color(0xFFF5D49B)
val MewcpDarkSecondaryContainer = Color(0xFF412D2E)
val MewcpDarkOnSecondaryContainer = Color(0xFFF6C8BC)
val MewcpDarkTertiaryContainer = Color(0xFF3B2E22)
val MewcpDarkOnTertiaryContainer = Color(0xFFE9D0B8)

// ==================== Semantic Status Colors ====================
val WarmGold = MewcpBellGold
val EmeraldOnline = Color(0xFF2E9E75)
val WarningAmber = MewcpBellGold

// ==================== Brand Gradients & Book Cover Palettes ====================
val MewcpBrandGradientBrush = Brush.horizontalGradient(
    colors = listOf(MewcpMidnightBlue, MewcpWarmWood)
)

// Backwards-compatible aliases harmonized to the MewCP brand palette (no harsh neon reds)
val TomatoRed = MewcpWarmWood
val TomatoOrange = MewcpCatEarBlush
val TomatoDeep = MewcpMidnightBlue
val TomatoSoftBg = MewcpLightSecondaryContainer
val TomatoSoftDarkBg = MewcpDarkTertiaryContainer

val LightBackground = MewcpKraftPaper
val LightSurface = MewcpKraftPaper
val LightSurfaceVariant = MewcpLightSurfaceVariant
val LightOnSurface = MewcpMidnightBlue
val LightOnSurfaceMuted = MewcpLightOnSurfaceVariant
val LightOutline = MewcpLightOutline

val DarkBackground = MewcpMidnightBlue
val DarkSurface = MewcpMidnightBlue
val DarkSurfaceVariant = MewcpDarkSurfaceVariant
val DarkOnSurface = MewcpKraftPaper
val DarkOnSurfaceMuted = MewcpDarkOnSurfaceVariant
val DarkOutline = MewcpDarkOutline

val TomatoGradientBrush = MewcpBrandGradientBrush

val CoverPalettePairs = listOf(
    Pair(MewcpMidnightBlue, Color(0xFF354B66)),
    Pair(MewcpWarmWood, Color(0xFFB38254)),
    Pair(Color(0xFF2D4A44), Color(0xFF4C7A70)),
    Pair(Color(0xFF6B3E4B), MewcpCatEarBlush),
    Pair(Color(0xFF4A3B2C), Color(0xFF9E7B4F)),
    Pair(Color(0xFF313B4D), Color(0xFF566882))
)
