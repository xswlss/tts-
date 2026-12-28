package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Shared low-overhead motion curves and timing tokens for MewCP.
 *
 * Every animation primitive here executes exclusively in the GPU Draw phase
 * (`graphicsLayer` / `Canvas`) so 60/120fps motion triggers ZERO recompositions
 * and ZERO layout passes.
 */
object AppMotionSpec {
    /** Expressive deceleration for page pushes, drawers, and staggered button entrances. */
    val EMPHASIZED_DECEL: Easing = CubicBezierEasing(0.18f, 0.90f, 0.22f, 1.00f)

    /** Crisp acceleration for exits. */
    val EMPHASIZED_ACCEL: Easing = CubicBezierEasing(0.32f, 0.00f, 0.80f, 0.16f)

    /** Balanced S-curve for morphing overlays. */
    val STANDARD_EASING: Easing = CubicBezierEasing(0.24f, 0.00f, 0.18f, 1.00f)

    const val NAV_ENTER_MS: Int = 320
    const val NAV_EXIT_MS: Int = 250
    const val SECONDARY_ENTRANCE_MS: Int = 520
    const val TAB_SWITCH_MS: Int = 240

    val SPRING_SNAPPY = spring<Float>(dampingRatio = 0.72f, stiffness = 520f)
    val SPRING_GENTLE = spring<Float>(dampingRatio = 0.82f, stiffness = 320f)
    val SPRING_DP_SNAPPY = spring<Dp>(dampingRatio = 0.78f, stiffness = 420f)
}

/**
 * Rounded-rectangle [Shape] with independent X/Y corner radii in pixels.
 * Counter-compensates non-uniform scaleX/scaleY so corners remain truly circular
 * in screen space throughout shared-element FLIP animations.
 */
internal data class CompensatedRoundedShape(
    val radiusX: Float,
    val radiusY: Float
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val rx = radiusX.coerceIn(0f, size.width * 0.5f)
        val ry = radiusY.coerceIn(0f, size.height * 0.5f)
        val corner = if (abs(rx - ry) < 0.25f) CornerRadius(rx, rx) else CornerRadius(rx, ry)
        return Outline.Rounded(
            RoundRect(
                left = 0f,
                top = 0f,
                right = size.width,
                bottom = size.height,
                cornerRadius = corner
            )
        )
    }
}

/**
 * Single shared timeline driver for an entire secondary screen or menu panel.
 *
 * Instead of spawning 20+ independent coroutines/Animatables for staggered buttons,
 * ONE single Animatable drives every button and card on the screen purely in Draw phase.
 */
@Composable
fun rememberSecondaryEntranceDriver(
    triggerKey: Any = Unit,
    durationMs: Int = AppMotionSpec.SECONDARY_ENTRANCE_MS
): () -> Float {
    val anim = remember(triggerKey) { Animatable(0f) }
    LaunchedEffect(triggerKey) {
        anim.snapTo(0f)
        anim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = durationMs, easing = LinearEasing)
        )
    }
    return remember(anim) { { anim.value } }
}

/**
 * Pure Draw-phase staggered entrance modifier driven by [rememberSecondaryEntranceDriver].
 * Zero recompositions, zero layout passes, fast-paths cleanly once settled.
 */
fun Modifier.staggeredMenuEntrance(
    progressProvider: () -> Float,
    index: Int,
    slideOffsetDp: Dp = 14.dp,
    scaleFrom: Float = 0.94f
): Modifier = this.graphicsLayer {
    val p = progressProvider()
    if (p >= 0.999f) {
        alpha = 1f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        return@graphicsLayer
    }
    val clampedIdx = index.coerceAtLeast(0)
    val start = (clampedIdx * 0.048f).coerceAtMost(0.42f)
    val end = (start + 0.58f).coerceAtMost(1.0f)
    val raw = ((p - start) / (end - start)).coerceIn(0f, 1f)
    val eased = AppMotionSpec.EMPHASIZED_DECEL.transform(raw)
    alpha = eased
    translationY = (1f - eased) * slideOffsetDp.toPx()
    val s = lerp(scaleFrom, 1f, eased)
    scaleX = s
    scaleY = s
}

/**
 * Pure Draw-phase tactile spring press feedback.
 * Non-consuming pointer observer: works transparently with Button, OutlinedButton,
 * IconButton, FilterChip, Surface(onClick), and Modifier.clickable without blocking ripples or scrolling.
 */
@Composable
fun Modifier.pressScaleFeedback(
    enabled: Boolean = true,
    pressedScale: Float = 0.95f
): Modifier {
    if (!enabled) return this
    val pressAnim = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    return this
        .graphicsLayer {
            val s = pressAnim.value
            scaleX = s
            scaleY = s
        }
        .pointerInput(pressedScale) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                val downJob = scope.launch {
                    pressAnim.animateTo(
                        targetValue = pressedScale,
                        animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing)
                    )
                }
                waitForUpOrCancellation()
                downJob.cancel()
                scope.launch {
                    pressAnim.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(dampingRatio = 0.62f, stiffness = 700f)
                    )
                }
            }
        }
}

/**
 * Combined single-RenderNode modifier for secondary menu buttons & chips:
 * staggered entrance wave + crisp tactile spring press feedback in ONE `graphicsLayer`.
 */
@Composable
fun Modifier.menuButtonMotion(
    progressProvider: () -> Float,
    index: Int,
    enabled: Boolean = true,
    slideOffsetDp: Dp = 12.dp,
    scaleFrom: Float = 0.92f,
    pressedScale: Float = 0.94f
): Modifier {
    val pressAnim = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()

    val layerMod = this.graphicsLayer {
        val p = progressProvider()
        val pressS = pressAnim.value
        if (p >= 0.999f) {
            alpha = 1f
            translationY = 0f
            scaleX = pressS
            scaleY = pressS
            return@graphicsLayer
        }
        val clampedIdx = index.coerceAtLeast(0)
        val start = (clampedIdx * 0.048f).coerceAtMost(0.42f)
        val end = (start + 0.58f).coerceAtMost(1.0f)
        val raw = ((p - start) / (end - start)).coerceIn(0f, 1f)
        val eased = AppMotionSpec.EMPHASIZED_DECEL.transform(raw)
        val combinedScale = lerp(scaleFrom, 1f, eased) * pressS
        alpha = eased
        translationY = (1f - eased) * slideOffsetDp.toPx()
        scaleX = combinedScale
        scaleY = combinedScale
    }

    if (!enabled) return layerMod

    return layerMod.pointerInput(pressedScale) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            val downJob = scope.launch {
                pressAnim.animateTo(
                    targetValue = pressedScale,
                    animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing)
                )
            }
            waitForUpOrCancellation()
            downJob.cancel()
            scope.launch {
                pressAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(dampingRatio = 0.62f, stiffness = 700f)
                )
            }
        }
    }
}

/**
 * Spring-driven sliding segmented control with optional per-tab numeric badges.
 */
@Composable
fun SlidingSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 38.dp,
    outerPadding: Dp = 3.dp,
    cornerRadius: Dp = 12.dp,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
    indicatorColor: Color = MaterialTheme.colorScheme.surface,
    selectedTextColor: Color = MaterialTheme.colorScheme.onSurface,
    unselectedTextColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    badgeCounts: List<Int> = emptyList(),
    badgeActiveColor: Color = MaterialTheme.colorScheme.primary,
    itemTestTags: List<String> = emptyList(),
    exposeTabSelection: Boolean = false
) {
    if (items.isEmpty()) return
    val clampedIndex = selectedIndex.coerceIn(0, items.lastIndex)
    val outerShape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val innerShape = remember(cornerRadius, outerPadding) {
        RoundedCornerShape((cornerRadius - outerPadding).coerceAtLeast(4.dp))
    }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val indicatorIndexState = animateFloatAsState(
        targetValue = clampedIndex.toFloat(),
        animationSpec = AppMotionSpec.SPRING_SNAPPY,
        visibilityThreshold = 0.001f,
        label = "segmented_indicator_index"
    )

    Box(
        modifier = modifier
            .height(height)
            .clip(outerShape)
            .background(containerColor)
            .padding(outerPadding)
    ) {
        Surface(
            shape = innerShape,
            color = indicatorColor,
            shadowElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth(1f / items.size)
                .fillMaxHeight()
                .graphicsLayer {
                    val direction = if (isRtl) -1f else 1f
                    translationX = direction * indicatorIndexState.value * size.width
                }
                .testTag("segmented_control_indicator")
        ) {}

        Row(modifier = Modifier.fillMaxSize()) {
            items.forEachIndexed { index, label ->
                val isSelected = index == clampedIndex
                val badge = badgeCounts.getOrNull(index) ?: 0
                val tag = itemTestTags.getOrNull(index)
                val interactionSource = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(innerShape)
                        .then(if (!tag.isNullOrBlank()) Modifier.testTag(tag) else Modifier)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = if (exposeTabSelection) Role.Tab else null,
                            onClick = { onSelect(index) }
                        )
                        .then(if (exposeTabSelection) Modifier.semantics { selected = isSelected } else Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) selectedTextColor else unselectedTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (badge > 0) {
                            Spacer(Modifier.width(5.dp))
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (isSelected) badgeActiveColor else MaterialTheme.colorScheme.outlineVariant)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = badge.toString(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Smooth 180-degree rotating chevron for collapsible cards and disclosures.
 */
@Composable
fun AnimatedExpandChevron(
    expanded: Boolean,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = AppMotionSpec.SPRING_SNAPPY,
        label = "expand_chevron_rotation"
    )
    Icon(
        imageVector = Icons.Filled.ExpandMore,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier
            .size(18.dp)
            .graphicsLayer { rotationZ = rotation }
    )
}

/**
 * Lightweight Draw-phase entrance for newly added chat message bubbles.
 */
@Composable
fun Modifier.bubbleEnterMotion(
    key: Any,
    offsetDp: Dp = 10.dp
): Modifier {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 220, easing = AppMotionSpec.EMPHASIZED_DECEL)
        )
    }
    return this.graphicsLayer {
        val p = progress.value
        if (p >= 0.999f) {
            alpha = 1f
            translationY = 0f
        } else {
            alpha = p
            translationY = (1f - p) * offsetDp.toPx()
        }
    }
}
