package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
