package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 标题字体（Heading）：目标字体为 Noto Serif SC（思源宋体）
 * 用于书名、启动页标题、章节大标题（display* / headline* / titleLarge）。
 *
 * 当前 app/src/main/res/font/ 尚未放入思源宋体 .ttf，暂安全回退至系统 Serif（Android 中文默认即 Noto Serif CJK）。
 * 如需内置离线字体，可将以下文件放入 app/src/main/res/font/ 后替换为 FontFamily(Font(...))：
 * - noto_serif_sc_regular.ttf (FontWeight.Normal)
 * - noto_serif_sc_semibold.ttf (FontWeight.SemiBold)
 * - noto_serif_sc_bold.ttf (FontWeight.Bold)
 */
val MewcpHeadingFontFamily: FontFamily = FontFamily.Serif

/**
 * 正文 / 界面字体（Body）：目标字体为 Noto Sans SC（思源黑体）
 * 用于界面控件与默认阅读正文（titleMedium / titleSmall / body* / labelLarge）。
 *
 * 当前 app/src/main/res/font/ 尚未放入思源黑体 .ttf，暂安全回退至系统 SansSerif（Android 中文默认即 Noto Sans CJK，避免 APK 膨胀）。
 * 如需内置离线字体，可将以下文件放入 app/src/main/res/font/ 后替换为 FontFamily(Font(...))：
 * - noto_sans_sc_regular.ttf (FontWeight.Normal)
 * - noto_sans_sc_medium.ttf (FontWeight.Medium)
 * - noto_sans_sc_semibold.ttf (FontWeight.SemiBold)
 */
val MewcpBodyFontFamily: FontFamily = FontFamily.SansSerif

/**
 * 点缀字体（Accent）：目标字体为 ZCOOL XiaoWei（站酷小薇体）
 * 仅用于 labelMedium / labelSmall、猫娘提示语与精致徽章；严禁用于大段正文。
 *
 * 当前 app/src/main/res/font/ 尚未放入站酷小薇体 .ttf，暂安全回退至系统 Serif。
 * 如需启用站酷小薇体，请将以下文件放入 app/src/main/res/font/ 后改为：
 * `FontFamily(Font(R.font.zcool_xiaowei_regular, FontWeight.Normal))`
 * - zcool_xiaowei_regular.ttf
 */
val MewcpAccentFontFamily: FontFamily = FontFamily.Serif

// Backwards-compatible alias
val BrandDisplayFont: FontFamily = MewcpHeadingFontFamily

val Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.25).sp
    ),
    displayMedium = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 40.sp
    ),
    displaySmall = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 34.sp
    ),
    headlineLarge = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 32.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 28.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 26.sp
    ),
    titleLarge = TextStyle(
        fontFamily = MewcpHeadingFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 25.sp
    ),
    titleMedium = TextStyle(
        fontFamily = MewcpBodyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = MewcpBodyFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = MewcpBodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 23.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = MewcpBodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = MewcpBodyFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = MewcpBodyFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp
    ),
    labelMedium = TextStyle(
        fontFamily = MewcpAccentFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp
    ),
    labelSmall = TextStyle(
        fontFamily = MewcpAccentFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.25.sp
    )
)
