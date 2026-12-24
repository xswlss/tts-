package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.PageTurnMode
import com.example.data.local.ReaderBackgroundTexture
import com.example.data.local.ReaderFontStyle
import com.example.data.local.ReaderThemeMode
import com.example.ui.theme.TomatoRed
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun ReaderFontStyle.toFontFamily(): FontFamily = when (this) {
    ReaderFontStyle.SYSTEM -> FontFamily.Default
    ReaderFontStyle.SERIF -> FontFamily.Serif
    ReaderFontStyle.SANS -> FontFamily.SansSerif
    ReaderFontStyle.MONOSPACE -> FontFamily.Monospace
}

/**
 * Lightweight, zero-bitmap procedural Canvas background textures for the reader canvas
 * and the texture picker cards.
 */
@Composable
fun ReaderBackgroundTextureCanvas(
    texture: ReaderBackgroundTexture,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    if (texture == ReaderBackgroundTexture.NONE) return

    val inkColor = if (isDark) Color(0xFFE6E9F0) else Color(0xFF2B2A27)
    val accentTint = if (isDark) Color(0xFF8FA8C8) else Color(0xFF5D6B5E)

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        when (texture) {
            ReaderBackgroundTexture.NONE -> Unit

            ReaderBackgroundTexture.BAMBOO -> {
                val stalkColor = inkColor.copy(alpha = if (isDark) 0.08f else 0.065f)
                val leafColor = accentTint.copy(alpha = if (isDark) 0.13f else 0.10f)
                // Graceful bamboo stalks along the right edge
                val stalkX1 = w * 0.84f
                val stalkX2 = w * 0.92f
                drawLine(
                    color = stalkColor,
                    start = Offset(stalkX1, h),
                    end = Offset(stalkX1 - w * 0.04f, h * 0.12f),
                    strokeWidth = (w * 0.012f).coerceIn(2f, 8f),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = stalkColor,
                    start = Offset(stalkX2, h),
                    end = Offset(stalkX2 + w * 0.02f, h * 0.25f),
                    strokeWidth = (w * 0.009f).coerceIn(1.5f, 6f),
                    cap = StrokeCap.Round
                )
                // Bamboo leaf clusters
                val leafAnchors = listOf(
                    Triple(stalkX1 - w * 0.01f, h * 0.22f, -2.55f),
                    Triple(stalkX1 - w * 0.02f, h * 0.28f, -2.15f),
                    Triple(stalkX1 - w * 0.01f, h * 0.44f, -2.70f),
                    Triple(stalkX2, h * 0.36f, -2.40f),
                    Triple(stalkX2, h * 0.56f, -2.20f)
                )
                leafAnchors.forEach { (ax, ay, angle) ->
                    val len = (w * 0.16f).coerceIn(18f, 140f)
                    val tipX = ax + cos(angle) * len
                    val tipY = ay + sin(angle) * len
                    val ctrlX = (ax + tipX) * 0.5f - sin(angle) * len * 0.18f
                    val ctrlY = (ay + tipY) * 0.5f + cos(angle) * len * 0.18f
                    val path = Path().apply {
                        moveTo(ax, ay)
                        quadraticTo(ctrlX, ctrlY, tipX, tipY)
                        quadraticTo(
                            (ax + tipX) * 0.5f + sin(angle) * len * 0.06f,
                            (ay + tipY) * 0.5f - cos(angle) * len * 0.06f,
                            ax,
                            ay
                        )
                        close()
                    }
                    drawPath(path = path, color = leafColor)
                }
            }

            ReaderBackgroundTexture.INK_MOUNTAIN -> {
                // Soft layered Chinese ink-wash mountain silhouettes at bottom
                val farPeak = Path().apply {
                    moveTo(0f, h)
                    lineTo(0f, h * 0.78f)
                    quadraticTo(w * 0.22f, h * 0.64f, w * 0.46f, h * 0.74f)
                    quadraticTo(w * 0.72f, h * 0.58f, w, h * 0.72f)
                    lineTo(w, h)
                    close()
                }
                drawPath(
                    path = farPeak,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            inkColor.copy(alpha = if (isDark) 0.10f else 0.06f),
                            Color.Transparent
                        ),
                        startY = h * 0.58f,
                        endY = h
                    )
                )

                val nearPeak = Path().apply {
                    moveTo(0f, h)
                    lineTo(0f, h * 0.86f)
                    quadraticTo(w * 0.30f, h * 0.75f, w * 0.58f, h * 0.85f)
                    quadraticTo(w * 0.82f, h * 0.76f, w, h * 0.84f)
                    lineTo(w, h)
                    close()
                }
                drawPath(
                    path = nearPeak,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            inkColor.copy(alpha = if (isDark) 0.14f else 0.085f),
                            inkColor.copy(alpha = if (isDark) 0.03f else 0.02f)
                        ),
                        startY = h * 0.74f,
                        endY = h
                    )
                )
            }

            ReaderBackgroundTexture.SILK_WAVE -> {
                // Delicate silk / cloud flowing ribbons across upper and lower canvas
                val stroke = Stroke(width = (w * 0.005f).coerceIn(1.2f, 3.2f), cap = StrokeCap.Round)
                val waveColor = inkColor.copy(alpha = if (isDark) 0.09f else 0.06f)
                for (band in 0..3) {
                    val baseY = h * (0.18f + band * 0.22f)
                    val amp = (h * 0.028f).coerceIn(4f, 24f)
                    val path = Path().apply {
                        moveTo(0f, baseY)
                        val steps = 24
                        for (i in 1..steps) {
                            val x = w * i / steps
                            val phase = (i.toFloat() / steps) * 2f * PI.toFloat() + band * 0.9f
                            val y = baseY + sin(phase) * amp
                            lineTo(x, y)
                        }
                    }
                    drawPath(path = path, color = waveColor, style = stroke)
                }
            }

            ReaderBackgroundTexture.STARLIGHT -> {
                // Subtle celestial glow & scattered pinpoints
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentTint.copy(alpha = if (isDark) 0.16f else 0.09f),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.82f, h * 0.16f),
                        radius = w * 0.65f
                    )
                )
                val starColor = inkColor.copy(alpha = if (isDark) 0.24f else 0.13f)
                val stars = listOf(
                    Triple(0.14f, 0.12f, 1.8f),
                    Triple(0.28f, 0.20f, 1.3f),
                    Triple(0.42f, 0.09f, 1.6f),
                    Triple(0.66f, 0.15f, 2.2f),
                    Triple(0.84f, 0.11f, 1.5f),
                    Triple(0.91f, 0.24f, 1.9f),
                    Triple(0.20f, 0.78f, 1.4f),
                    Triple(0.76f, 0.82f, 1.8f),
                    Triple(0.88f, 0.70f, 1.2f),
                    Triple(0.54f, 0.90f, 1.5f)
                )
                stars.forEach { (sx, sy, radiusScale) ->
                    val r = (w * 0.0035f * radiusScale).coerceIn(1.2f, 4.2f)
                    drawCircle(color = starColor, radius = r, center = Offset(w * sx, h * sy))
                }
            }
        }
    }
}

@Composable
fun ReaderTypographySheet(
    brightness: Float,
    eyeCareMode: Boolean,
    fontSizeSp: Float,
    fontStyle: ReaderFontStyle,
    lineHeight: Float,
    paragraphSpacingDp: Float,
    horizontalPaddingDp: Float,
    firstLineIndent: Boolean,
    themeMode: ReaderThemeMode,
    bgTexture: ReaderBackgroundTexture,
    pageTurnMode: PageTurnMode,
    isAutoReading: Boolean,
    onChangeBrightness: (Float) -> Unit,
    onToggleEyeCare: (Boolean) -> Unit,
    onChangeFontSize: (Float) -> Unit,
    onSelectFontStyle: (ReaderFontStyle) -> Unit,
    onChangeLineHeight: (Float) -> Unit,
    onChangeParagraphSpacing: (Float) -> Unit,
    onChangeHorizontalPadding: (Float) -> Unit,
    onToggleIndent: (Boolean) -> Unit,
    onResetSpacingDefaults: () -> Unit,
    onSelectTheme: (ReaderThemeMode) -> Unit,
    onSelectBgTexture: (ReaderBackgroundTexture) -> Unit,
    onSelectPageTurn: (PageTurnMode) -> Unit,
    onToggleAutoRead: () -> Unit
) {
    val panelEntrance = rememberSecondaryEntranceDriver(durationMs = 360)
    var showFontPicker by remember { mutableStateOf(false) }
    var showSpacingPanel by remember { mutableStateOf(false) }

    val pillContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f)
    val selectedPillColor = MaterialTheme.colorScheme.primaryContainer
    val mutedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface

    val sliderBrightnessValue = if (brightness < 0f) 0.55f else brightness.coerceIn(0.05f, 1.0f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Row 1: 亮度 + 护眼模式
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "亮度",
                style = MaterialTheme.typography.labelLarge,
                color = mutedLabelColor,
                modifier = Modifier.width(42.dp)
            )
            Slider(
                value = sliderBrightnessValue,
                onValueChange = { onChangeBrightness(it.coerceIn(0.05f, 1.0f)) },
                valueRange = 0.05f..1.0f,
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.onSurface,
                    activeTrackColor = TomatoRed,
                    inactiveTrackColor = pillContainerColor
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("reader_brightness_slider")
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                onClick = { onToggleEyeCare(!eyeCareMode) },
                shape = RoundedCornerShape(20.dp),
                color = if (eyeCareMode) TomatoRed.copy(alpha = 0.16f) else Color.Transparent,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .height(48.dp)
                    .testTag("reader_eyecare_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "护眼模式",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (eyeCareMode) TomatoRed else onSurfaceColor
                    )
                    Icon(
                        imageVector = Icons.Filled.Visibility,
                        contentDescription = "护眼模式",
                        tint = if (eyeCareMode) TomatoRed else mutedLabelColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Row 2: 字号 (A- / size / A+) + 字体选择 pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "字号",
                style = MaterialTheme.typography.labelLarge,
                color = mutedLabelColor,
                modifier = Modifier.width(42.dp)
            )
            Surface(
                onClick = { onChangeFontSize((fontSizeSp - 1f).coerceAtLeast(14f)) },
                shape = RoundedCornerShape(24.dp),
                color = pillContainerColor,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .menuButtonMotion(panelEntrance, index = 0, slideOffsetDp = 8.dp)
                    .testTag("reader_font_decrease")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "A-",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = onSurfaceColor
                    )
                }
            }
            Text(
                text = fontSizeSp.toInt().toString(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = onSurfaceColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(38.dp)
            )
            Surface(
                onClick = { onChangeFontSize((fontSizeSp + 1f).coerceAtMost(32f)) },
                shape = RoundedCornerShape(24.dp),
                color = pillContainerColor,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .menuButtonMotion(panelEntrance, index = 1, slideOffsetDp = 8.dp)
                    .testTag("reader_font_increase")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "A+",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = onSurfaceColor
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Surface(
                onClick = {
                    showFontPicker = !showFontPicker
                    if (showFontPicker) showSpacingPanel = false
                },
                shape = RoundedCornerShape(24.dp),
                color = if (showFontPicker) selectedPillColor else pillContainerColor,
                modifier = Modifier
                    .weight(1.45f)
                    .height(48.dp)
                    .menuButtonMotion(panelEntrance, index = 2, slideOffsetDp = 8.dp)
                    .testTag("reader_font_picker_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = fontStyle.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (showFontPicker) TomatoRed else onSurfaceColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "切换字体",
                        tint = if (showFontPicker) TomatoRed else mutedLabelColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Expandable Font Style Picker
        AnimatedVisibility(
            visible = showFontPicker,
            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(170)) + fadeOut(tween(120))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 42.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReaderFontStyle.entries.forEach { style ->
                    val selected = fontStyle == style
                    Surface(
                        onClick = { onSelectFontStyle(style) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) TomatoRed.copy(alpha = 0.14f) else pillContainerColor,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .border(
                                width = if (selected) 1.5.dp else 0.dp,
                                color = if (selected) TomatoRed else Color.Transparent,
                                shape = RoundedCornerShape(14.dp)
                            )
                            .testTag("reader_font_style_${style.name.lowercase(Locale.US)}")
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Text(
                                text = style.label,
                                fontFamily = style.toFontFamily(),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) TomatoRed else onSurfaceColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Row 3: 颜色 (7 circular theme swatches)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "颜色",
                style = MaterialTheme.typography.labelLarge,
                color = mutedLabelColor,
                modifier = Modifier.width(42.dp)
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReaderThemeMode.entries.forEachIndexed { idx, mode ->
                    val selected = themeMode == mode
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable { onSelectTheme(mode) }
                            .menuButtonMotion(panelEntrance, index = 3 + idx, slideOffsetDp = 6.dp, pressedScale = 0.90f)
                            .testTag("reader_theme_${mode.name.lowercase(Locale.US)}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(mode.bgHex))
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) TomatoRed else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = mode.displayName,
                                    tint = TomatoRed,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Row 4: 背景 (Texture cards with live Canvas preview)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "背景",
                style = MaterialTheme.typography.labelLarge,
                color = mutedLabelColor,
                modifier = Modifier.width(42.dp)
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReaderBackgroundTexture.entries.forEach { texture ->
                    val selected = bgTexture == texture
                    Box(
                        modifier = Modifier
                            .width(74.dp)
                            .height(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(themeMode.bgHex))
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) TomatoRed else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable { onSelectBgTexture(texture) }
                            .testTag("reader_bg_${texture.name.lowercase(Locale.US)}")
                    ) {
                        ReaderBackgroundTextureCanvas(
                            texture = texture,
                            isDark = themeMode.isDark
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(
                                    if (themeMode.isDark) Color.Black.copy(alpha = 0.45f)
                                    else Color.White.copy(alpha = 0.55f)
                                )
                                .padding(vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = texture.label,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) TomatoRed else Color(themeMode.textHex),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Row 5: 翻页 (Segmented 5-option pill bar: 仿真 / 覆盖 / 平移 / 上下 / 无动画)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "翻页",
                style = MaterialTheme.typography.labelLarge,
                color = mutedLabelColor,
                modifier = Modifier.width(42.dp)
            )
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = pillContainerColor,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PageTurnMode.entries.forEach { mode ->
                        val selected = pageTurnMode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clip(RoundedCornerShape(21.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.surface
                                    else Color.Transparent
                                )
                                .border(
                                    width = if (selected) 1.dp else 0.dp,
                                    color = if (selected) TomatoRed.copy(alpha = 0.45f) else Color.Transparent,
                                    shape = RoundedCornerShape(21.dp)
                                )
                                .clickable { onSelectPageTurn(mode) }
                                .testTag("reader_pageturn_${mode.name.lowercase(Locale.US)}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) TomatoRed else onSurfaceColor,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Row 6: 其他 (间距设置 + 系统亮度)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "其他",
                style = MaterialTheme.typography.labelLarge,
                color = mutedLabelColor,
                modifier = Modifier.width(42.dp)
            )
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = {
                        showSpacingPanel = !showSpacingPanel
                        if (showSpacingPanel) showFontPicker = false
                    },
                    shape = RoundedCornerShape(24.dp),
                    color = if (showSpacingPanel) selectedPillColor else pillContainerColor,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("reader_spacing_settings_toggle")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = "间距设置",
                            tint = if (showSpacingPanel) TomatoRed else mutedLabelColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "间距设置",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (showSpacingPanel) TomatoRed else onSurfaceColor
                        )
                    }
                }

                val isSystemBrightness = brightness < 0f
                Surface(
                    onClick = { onChangeBrightness(-1f) },
                    shape = RoundedCornerShape(24.dp),
                    color = if (isSystemBrightness) TomatoRed.copy(alpha = 0.14f) else pillContainerColor,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("reader_system_brightness_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BrightnessAuto,
                            contentDescription = "跟随系统亮度",
                            tint = if (isSystemBrightness) TomatoRed else mutedLabelColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isSystemBrightness) "系统亮度" else "恢复系统亮度",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSystemBrightness) TomatoRed else onSurfaceColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Expandable Spacing Sub-Panel (行距 / 段距 / 左右边距 / 首行缩进 / 恢复默认)
        AnimatedVisibility(
            visible = showSpacingPanel,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(120))
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = pillContainerColor.copy(alpha = 0.72f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 42.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SpacingStepperRow(
                        label = "行距",
                        valueText = String.format(Locale.US, "%.2fx", lineHeight),
                        decreaseLabel = "紧",
                        increaseLabel = "松",
                        onDecrease = { onChangeLineHeight((lineHeight - 0.1f).coerceAtLeast(1.2f)) },
                        onIncrease = { onChangeLineHeight((lineHeight + 0.1f).coerceAtMost(2.4f)) }
                    )
                    SpacingStepperRow(
                        label = "段距",
                        valueText = "${paragraphSpacingDp.toInt()}dp",
                        decreaseLabel = "窄",
                        increaseLabel = "宽",
                        onDecrease = { onChangeParagraphSpacing((paragraphSpacingDp - 2f).coerceAtLeast(4f)) },
                        onIncrease = { onChangeParagraphSpacing((paragraphSpacingDp + 2f).coerceAtMost(28f)) }
                    )
                    SpacingStepperRow(
                        label = "边距",
                        valueText = "${horizontalPaddingDp.toInt()}dp",
                        decreaseLabel = "窄",
                        increaseLabel = "宽",
                        onDecrease = { onChangeHorizontalPadding((horizontalPaddingDp - 2f).coerceAtLeast(10f)) },
                        onIncrease = { onChangeHorizontalPadding((horizontalPaddingDp + 2f).coerceAtMost(36f)) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("首行缩进", style = MaterialTheme.typography.labelLarge, color = onSurfaceColor)
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = firstLineIndent,
                                onCheckedChange = onToggleIndent,
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                                modifier = Modifier.testTag("reader_indent_switch")
                            )
                        }
                        Surface(
                            onClick = onResetSpacingDefaults,
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("reader_reset_spacing_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.RestartAlt,
                                    contentDescription = "恢复默认间距",
                                    tint = mutedLabelColor,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text("默认", style = MaterialTheme.typography.labelMedium, color = mutedLabelColor)
                            }
                        }
                    }
                }
            }
        }

        // Bottom CTA: 开启自动阅读 ▷
        Surface(
            onClick = onToggleAutoRead,
            shape = RoundedCornerShape(14.dp),
            color = if (isAutoReading) TomatoRed.copy(alpha = 0.14f) else Color.Transparent,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("reader_auto_read_toggle")
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = if (isAutoReading) "停止自动阅读" else "开启自动阅读",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (isAutoReading) TomatoRed else onSurfaceColor
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (isAutoReading) Icons.Filled.PauseCircleOutline else Icons.Filled.PlayArrow,
                    contentDescription = if (isAutoReading) "停止自动阅读" else "开启自动阅读",
                    tint = if (isAutoReading) TomatoRed else mutedLabelColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SpacingStepperRow(
    label: String,
    valueText: String,
    decreaseLabel: String,
    increaseLabel: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = onDecrease,
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .width(52.dp)
                    .height(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(decreaseLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(46.dp)
            )
            Surface(
                onClick = onIncrease,
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .width(52.dp)
                    .height(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(increaseLabel, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
