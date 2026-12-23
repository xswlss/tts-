package com.example.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

/**
 * Centralized tuning parameters for the Push-Down Pull-to-Refresh container
 * and Plan A minimalist flip-book Canvas indicator.
 */
object PullRefreshConfig {
    /** Initial rubber-band damping factor when pulling down from the top of the bookshelf. */
    const val INITIAL_DAMPING: Float = 0.48f

    /** Asymptotic maximum downward push distance. */
    val MAX_PULL_OFFSET: Dp = 110.dp

    /** Pull distance threshold that triggers haptic feedback and commits refresh on release. */
    val TRIGGER_THRESHOLD: Dp = 64.dp

    /** Fixed slot hover height while server synchronization is in progress. */
    val REFRESH_HOVER_HEIGHT: Dp = 60.dp

    /** Minimum time (ms) the hover animation stays visible to prevent visual flicker on fast responses. */
    const val MIN_REFRESH_DURATION_MS: Long = 600L

    /** Smooth collapse duration (ms) when returning the bookshelf flush under the top bar. */
    const val SETTLE_DURATION_MS: Int = 260

    /** Single page-flip loop duration (ms) during active refreshing. */
    const val FLIP_CYCLE_DURATION_MS: Int = 720

    /** Indicator width and height (expanded cleanly for peeking cat ears above the open book). */
    val INDICATOR_WIDTH: Dp = 38.dp
    val INDICATOR_HEIGHT: Dp = 36.dp

    /** Canvas stroke width for minimalist open-book & outer cat-ear contours. */
    val INDICATOR_STROKE_WIDTH: Dp = 2.dp

    /** Canvas stroke width for inner cat-ear triangle detail. */
    val INNER_EAR_STROKE_WIDTH: Dp = 1.3.dp
}

@Stable
class PushDownRefreshState(
    private val scope: CoroutineScope
) {
    /** Current vertical push-down displacement of the bookshelf content in pixels. */
    val offsetAnimatable = Animatable(0f)

    var isRefreshing by mutableStateOf(false)
        private set

    var isSettling by mutableStateOf(false)
        private set

    var isPulling by mutableStateOf(false)
        internal set

    /** True while the slot is actively moving or syncing (used to guard accidental book clicks). */
    val isInteractionBusy: Boolean
        get() = isPulling || isRefreshing || isSettling

    internal var rawPullPx by mutableFloatStateOf(0f)
    internal var hasTriggeredHaptic: Boolean = false
    private var activeJob: Job? = null

    /**
     * Programmatically expands the refresh slot to hover height and runs [onRefresh],
     * reusing the exact same 4-stage state machine (hover -> min 600ms -> smooth settle).
     */
    fun triggerProgrammaticRefresh(
        hoverHeightPx: Float,
        onRefresh: suspend () -> String?,
        onFinished: (String?) -> Unit
    ) {
        if (isRefreshing || isSettling) return
        startRefreshCycle(hoverHeightPx, onRefresh, onFinished)
    }

    internal fun startRefreshCycle(
        hoverHeightPx: Float,
        onRefresh: suspend () -> String?,
        onFinished: (String?) -> Unit
    ) {
        if (isRefreshing) return
        activeJob?.cancel()
        isPulling = false
        isSettling = false
        isRefreshing = true
        rawPullPx = 0f
        hasTriggeredHaptic = false

        activeJob = scope.launch {
            var feedbackMessage: String? = null
            val startedAt = SystemClock.elapsedRealtime()
            val hoverJob = launch {
                offsetAnimatable.animateTo(
                    targetValue = hoverHeightPx,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
            try {
                feedbackMessage = onRefresh()
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                val remaining = PullRefreshConfig.MIN_REFRESH_DURATION_MS - elapsed
                if (remaining > 0L) {
                    delay(remaining)
                }
                hoverJob.join()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                feedbackMessage = "同步失败，请检查网络"
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                val remaining = PullRefreshConfig.MIN_REFRESH_DURATION_MS - elapsed
                if (remaining > 0L) {
                    delay(remaining)
                }
            } finally {
                hoverJob.cancel()
                withContext(NonCancellable) {
                    isSettling = true
                    try {
                        offsetAnimatable.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = PullRefreshConfig.SETTLE_DURATION_MS,
                                easing = FastOutSlowInEasing
                            )
                        )
                    } finally {
                        rawPullPx = 0f
                        isPulling = false
                        isRefreshing = false
                        isSettling = false
                    }
                }
                if (!feedbackMessage.isNullOrBlank()) {
                    onFinished(feedbackMessage)
                }
            }
        }
    }

    internal fun snapOffset(targetPx: Float) {
        activeJob?.cancel()
        activeJob = scope.launch {
            offsetAnimatable.snapTo(targetPx)
        }
    }

    internal fun cancelPullAndSpringBack() {
        rawPullPx = 0f
        hasTriggeredHaptic = false
        isPulling = false
        activeJob?.cancel()
        activeJob = scope.launch {
            offsetAnimatable.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        }
    }
}

@Composable
fun rememberPushDownRefreshState(): PushDownRefreshState {
    val scope = rememberCoroutineScope()
    return remember(scope) { PushDownRefreshState(scope) }
}

/**
 * Push-Down Reveal-Slot Pull-to-Refresh Container.
 *
 * - Keeps the top navigation/toolbar completely stationary above this container.
 * - Translates the entire bookshelf content downward (`graphicsLayer { translationY = ... }`)
 *   to reveal a clean background slot holding [BookFlipRefreshIndicator] with zero text clutter.
 * - Preserves exact `boundsInRoot()` coordinates when resting (`offset == 0f`) and never interferes
 *   with sibling 3D hardcover flip overlays.
 */
@Composable
fun PushDownRefreshLayout(
    state: PushDownRefreshState,
    isAtTop: () -> Boolean,
    onRefresh: suspend () -> String?,
    onRefreshFinished: (String?) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    val maxPullPx = with(density) { PullRefreshConfig.MAX_PULL_OFFSET.toPx() }
    val triggerThresholdPx = with(density) { PullRefreshConfig.TRIGGER_THRESHOLD.toPx() }
    val hoverHeightPx = with(density) { PullRefreshConfig.REFRESH_HOVER_HEIGHT.toPx() }

    val latestIsAtTop by rememberUpdatedState(isAtTop)
    val latestOnRefresh by rememberUpdatedState(onRefresh)
    val latestOnFinished by rememberUpdatedState(onRefreshFinished)
    val latestEnabled by rememberUpdatedState(enabled)

    // If disabled mid-pull (e.g. entering manage mode), bounce cleanly back to 0
    LaunchedEffect(enabled) {
        if (!enabled && state.isPulling && !state.isRefreshing) {
            state.cancelPullAndSpringBack()
        }
    }

    val nestedScrollConnection = remember(
        state,
        maxPullPx,
        triggerThresholdPx,
        hoverHeightPx,
        haptic
    ) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (state.isRefreshing || state.isSettling) return Offset.Zero

                // If user already pulled the slot open and now drags back upward, retract 1:1 first
                if (state.rawPullPx > 0f && available.y < 0f) {
                    val currentOffset = state.offsetAnimatable.value
                    val newOffset = (currentOffset + available.y).coerceAtLeast(0f)
                    val consumedY = newOffset - currentOffset
                    if (newOffset <= 0.5f) {
                        state.rawPullPx = 0f
                        state.isPulling = false
                        state.hasTriggeredHaptic = false
                        state.snapOffset(0f)
                    } else {
                        val ratio = (newOffset / maxPullPx).coerceIn(0f, 0.995f)
                        state.rawPullPx = -(maxPullPx / PullRefreshConfig.INITIAL_DAMPING) * ln(1f - ratio)
                        state.snapOffset(newOffset)
                    }
                    return Offset(0f, consumedY)
                }

                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (!latestEnabled || state.isRefreshing || state.isSettling) return Offset.Zero

                if (available.y > 0f && latestIsAtTop()) {
                    state.isPulling = true
                    state.rawPullPx = (state.rawPullPx + available.y).coerceAtLeast(0f)
                    val dampedOffset = maxPullPx * (
                        1f - exp(-(state.rawPullPx * PullRefreshConfig.INITIAL_DAMPING) / maxPullPx)
                        )
                    state.snapOffset(dampedOffset)

                    if (!state.hasTriggeredHaptic && dampedOffset >= triggerThresholdPx) {
                        state.hasTriggeredHaptic = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    return Offset(0f, available.y)
                }

                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!state.isRefreshing && !state.isSettling && (state.rawPullPx > 0f || state.offsetAnimatable.value > 0.5f)) {
                    val reachedThreshold = state.offsetAnimatable.value >= triggerThresholdPx
                    if (reachedThreshold && latestEnabled) {
                        state.startRefreshCycle(
                            hoverHeightPx = hoverHeightPx,
                            onRefresh = { latestOnRefresh() },
                            onFinished = { msg -> latestOnFinished(msg) }
                        )
                    } else {
                        state.cancelPullAndSpringBack()
                    }
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    // Coarse visibility gate: changes ONLY on pull start / settle end (ZERO per-frame recompositions!)
    val showRefreshSlot by remember(state) {
        derivedStateOf { state.offsetAnimatable.value > 0.5f || state.isRefreshing }
    }
    val indicatorHeightPx = with(density) { PullRefreshConfig.INDICATOR_HEIGHT.toPx() }
    val offsetProvider: () -> Float = remember(state) { { state.offsetAnimatable.value } }
    val settlingProvider: () -> Boolean = remember(state) { { state.isSettling } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(nestedScrollConnection)
            .then(if (showRefreshSlot) Modifier.clipToBounds() else Modifier)
            .testTag("push_down_refresh_layout")
    ) {
        // Revealed background slot centered dynamically in Draw phase (zero per-frame height relayouts!)
        if (showRefreshSlot) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PullRefreshConfig.MAX_PULL_OFFSET)
                    .align(Alignment.TopCenter),
                contentAlignment = Alignment.TopCenter
            ) {
                BookFlipRefreshIndicator(
                    offsetProvider = offsetProvider,
                    triggerThresholdPx = triggerThresholdPx,
                    hoverHeightPx = hoverHeightPx,
                    isRefreshing = state.isRefreshing,
                    isSettlingProvider = settlingProvider,
                    modifier = Modifier.graphicsLayer {
                        val curOffset = state.offsetAnimatable.value.coerceAtLeast(0f)
                        translationY = (curOffset - indicatorHeightPx) * 0.5f
                    }
                )
            }
        }

        // Entire bookshelf content translates smoothly downward as a single unit
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = state.offsetAnimatable.value
                }
        ) {
            content()
        }
    }
}

/**
 * Plan A+: Minimalist Flip-Book with Peeking Cat Ears Refresh Indicator (Pure Compose Canvas).
 *
 * All per-frame pull progress, settling alpha, flip progress, and ear twitch angles are read
 * exclusively inside Draw-phase lambdas (`graphicsLayer` / `Canvas`) for zero-recomposition 120fps motion.
 */
@Composable
fun BookFlipRefreshIndicator(
    offsetProvider: () -> Float,
    triggerThresholdPx: Float,
    hoverHeightPx: Float,
    isRefreshing: Boolean,
    isSettlingProvider: () -> Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    maskColor: Color = MaterialTheme.colorScheme.background
) {
    val flipProgressState = if (isRefreshing) {
        val infiniteTransition = rememberInfiniteTransition(label = "book_flip_refresh")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = PullRefreshConfig.FLIP_CYCLE_DURATION_MS,
                    easing = FastOutSlowInEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "book_flip_progress"
        )
    } else {
        null
    }

    // Stage 2: Alert right-ear twitch the moment pull crosses threshold (derivedStateOf avoids per-pixel recomposition)
    val isReady by remember(isRefreshing, triggerThresholdPx) {
        derivedStateOf { !isRefreshing && offsetProvider() >= triggerThresholdPx }
    }
    val rightEarTwitchDeg = remember { Animatable(0f) }

    LaunchedEffect(isReady) {
        if (isReady) {
            rightEarTwitchDeg.snapTo(0f)
            rightEarTwitchDeg.animateTo(16f, tween(durationMillis = 95, easing = FastOutSlowInEasing))
            rightEarTwitchDeg.animateTo(-6f, tween(durationMillis = 105, easing = FastOutSlowInEasing))
            rightEarTwitchDeg.animateTo(0f, tween(durationMillis = 80, easing = FastOutSlowInEasing))
        }
    }

    // Stage 3: Occasional playful right-ear micro-twitch every ~2.7s while refreshing
    LaunchedEffect(isRefreshing) {
        if (isRefreshing) {
            while (true) {
                delay(2700L)
                rightEarTwitchDeg.animateTo(12f, tween(durationMillis = 110, easing = FastOutSlowInEasing))
                rightEarTwitchDeg.animateTo(0f, tween(durationMillis = 140, easing = FastOutSlowInEasing))
            }
        } else if (!isReady) {
            rightEarTwitchDeg.snapTo(0f)
        }
    }

    val density = LocalDensity.current
    val strokePx = with(density) { PullRefreshConfig.INDICATOR_STROKE_WIDTH.toPx() }
    val innerEarStrokePx = with(density) { PullRefreshConfig.INNER_EAR_STROKE_WIDTH.toPx() }
    val strokeStyle = remember(strokePx) {
        Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
    val innerEarStrokeStyle = remember(innerEarStrokePx) {
        Stroke(width = innerEarStrokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }

    val leftEarOuterPath = remember { Path() }
    val leftEarInnerPath = remember { Path() }
    val rightEarOuterPath = remember { Path() }
    val rightEarInnerPath = remember { Path() }
    val bookMaskPath = remember { Path() }
    val leftPagePath = remember { Path() }
    val rightPagePath = remember { Path() }
    val baseCoverPath = remember { Path() }
    val flipPagePath = remember { Path() }

    Canvas(
        modifier = modifier
            .size(
                width = PullRefreshConfig.INDICATOR_WIDTH,
                height = PullRefreshConfig.INDICATOR_HEIGHT
            )
            .graphicsLayer {
                val curOffset = offsetProvider()
                val clampedPull = (curOffset / triggerThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val clampedSettle = if (isSettlingProvider() && hoverHeightPx > 1f) {
                    (curOffset / hoverHeightPx).coerceIn(0f, 1f)
                } else {
                    1f
                }
                val overallAlpha = if (isRefreshing) {
                    clampedSettle
                } else {
                    ((clampedPull - 0.15f) / 0.60f).coerceIn(0f, 1f)
                }
                val overallScale = if (isRefreshing) {
                    lerp(0.65f, 1f, clampedSettle)
                } else {
                    lerp(0.65f, 1f, clampedPull)
                }
                alpha = overallAlpha
                scaleX = overallScale
                scaleY = overallScale
            }
            .testTag("book_flip_refresh_indicator")
    ) {
        val curOffset = offsetProvider()
        val clampedPull = (curOffset / triggerThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val clampedSettle = if (isSettlingProvider() && hoverHeightPx > 1f) {
            (curOffset / hoverHeightPx).coerceIn(0f, 1f)
        } else {
            1f
        }
        val overallAlpha = if (isRefreshing) {
            clampedSettle
        } else {
            ((clampedPull - 0.15f) / 0.60f).coerceIn(0f, 1f)
        }
        if (overallAlpha <= 0.005f) return@Canvas

        val spreadFactor = if (isRefreshing) 1f else lerp(0.28f, 1f, clampedPull)
        val earPeek = if (isRefreshing) 1f else ((clampedPull - 0.15f) / 0.85f).coerceIn(0f, 1f)
        val flipProgress = flipProgressState?.value ?: 0f

        val w = size.width
        val h = size.height
        val cx = w * 0.5f

        // Book occupies the lower ~62% of the canvas; upper ~38% gives peeking ears + twitch headroom
        val maxHalfW = w * 0.40f
        val halfW = maxHalfW * spreadFactor
        val spineTopY = h * 0.52f
        val spineBottomY = h * 0.87f
        val outerTopY = h * 0.47f
        val outerBottomY = h * 0.82f
        val gentleCrown = h * 0.045f * spreadFactor

        // ==================== LAYER 1: Peeking Cat Ears (Drawn FIRST behind book) ====================
        val earAlpha = earPeek
        if (earAlpha > 0.01f) {
            val earScale = lerp(0.70f, 1f, earPeek)
            val earPeekTranslateY = lerp(h * 0.26f, 0f, earPeek)
            val breathWave = if (isRefreshing) sin(flipProgress * 2f * PI.toFloat()) else 0f
            val breathBobPx = -breathWave * 1.2.dp.toPx()
            val swayDeg = breathWave * 3f
            val rightTwitch = rightEarTwitchDeg.value

            val earSpreadX = lerp(0.60f, 1f, earPeek)
            val earBaseY = spineTopY + h * 0.03f
            val earTipY = h * 0.16f

            // Clip only below spineBottomY so tucked ears never peek out beneath the book bottom
            clipRect(left = 0f, top = 0f, right = w, bottom = spineBottomY) {
                withTransform({
                    translate(top = earPeekTranslateY + breathBobPx)
                    scale(scaleX = earScale, scaleY = earScale, pivot = Offset(cx, spineTopY))
                }) {
                    // Left Cat Ear (pivots around left ear root for subtle outward sway)
                    val leftPivot = Offset(cx - w * 0.19f * earSpreadX, earBaseY - h * 0.02f)
                    rotate(degrees = -swayDeg, pivot = leftPivot) {
                        val lOuterX = cx - w * 0.32f * earSpreadX
                        val lTipX = cx - w * 0.26f * earSpreadX
                        val lInnerX = cx - w * 0.08f * earSpreadX

                        leftEarOuterPath.reset()
                        leftEarOuterPath.moveTo(lOuterX, earBaseY)
                        leftEarOuterPath.quadraticTo(
                            lOuterX - w * 0.01f,
                            earBaseY - h * 0.19f,
                            lTipX - w * 0.015f,
                            earTipY + h * 0.01f
                        )
                        leftEarOuterPath.quadraticTo(
                            lTipX + w * 0.015f,
                            earTipY - h * 0.02f,
                            lTipX + w * 0.045f,
                            earTipY + h * 0.03f
                        )
                        leftEarOuterPath.quadraticTo(
                            cx - w * 0.14f * earSpreadX,
                            earBaseY - h * 0.14f,
                            lInnerX,
                            earBaseY + h * 0.02f
                        )
                        drawPath(
                            path = leftEarOuterPath,
                            color = color.copy(alpha = earAlpha),
                            style = strokeStyle
                        )

                        // Left inner ear triangle contour (35% opacity for cute small-size legibility)
                        leftEarInnerPath.reset()
                        leftEarInnerPath.moveTo(cx - w * 0.265f * earSpreadX, earBaseY - h * 0.065f)
                        leftEarInnerPath.quadraticTo(
                            cx - w * 0.25f * earSpreadX,
                            earTipY + h * 0.11f,
                            cx - w * 0.225f * earSpreadX,
                            earTipY + h * 0.115f
                        )
                        leftEarInnerPath.lineTo(cx - w * 0.15f * earSpreadX, earBaseY - h * 0.055f)
                        leftEarInnerPath.close()
                        drawPath(
                            path = leftEarInnerPath,
                            color = color.copy(alpha = 0.10f * earAlpha),
                            style = Fill
                        )
                        drawPath(
                            path = leftEarInnerPath,
                            color = color.copy(alpha = 0.35f * earAlpha),
                            style = innerEarStrokeStyle
                        )
                    }

                    // Right Cat Ear (pivots around right ear root for sway + alert/playful twitch)
                    val rightPivot = Offset(cx + w * 0.19f * earSpreadX, earBaseY - h * 0.02f)
                    rotate(degrees = swayDeg + rightTwitch, pivot = rightPivot) {
                        val rOuterX = cx + w * 0.32f * earSpreadX
                        val rTipX = cx + w * 0.26f * earSpreadX
                        val rInnerX = cx + w * 0.08f * earSpreadX

                        rightEarOuterPath.reset()
                        rightEarOuterPath.moveTo(rOuterX, earBaseY)
                        rightEarOuterPath.quadraticTo(
                            rOuterX + w * 0.01f,
                            earBaseY - h * 0.19f,
                            rTipX + w * 0.015f,
                            earTipY + h * 0.01f
                        )
                        rightEarOuterPath.quadraticTo(
                            rTipX - w * 0.015f,
                            earTipY - h * 0.02f,
                            rTipX - w * 0.045f,
                            earTipY + h * 0.03f
                        )
                        rightEarOuterPath.quadraticTo(
                            cx + w * 0.14f * earSpreadX,
                            earBaseY - h * 0.14f,
                            rInnerX,
                            earBaseY + h * 0.02f
                        )
                        drawPath(
                            path = rightEarOuterPath,
                            color = color.copy(alpha = earAlpha),
                            style = strokeStyle
                        )

                        // Right inner ear triangle contour
                        rightEarInnerPath.reset()
                        rightEarInnerPath.moveTo(cx + w * 0.265f * earSpreadX, earBaseY - h * 0.065f)
                        rightEarInnerPath.quadraticTo(
                            cx + w * 0.25f * earSpreadX,
                            earTipY + h * 0.11f,
                            cx + w * 0.225f * earSpreadX,
                            earTipY + h * 0.115f
                        )
                        rightEarInnerPath.lineTo(cx + w * 0.15f * earSpreadX, earBaseY - h * 0.055f)
                        rightEarInnerPath.close()
                        drawPath(
                            path = rightEarInnerPath,
                            color = color.copy(alpha = 0.10f * earAlpha),
                            style = Fill
                        )
                        drawPath(
                            path = rightEarInnerPath,
                            color = color.copy(alpha = 0.35f * earAlpha),
                            style = innerEarStrokeStyle
                        )
                    }
                }
            }
        }

        // ==================== LAYER 2: Solid Background Occlusion Mask ====================
        // Matches slot background identically in light & dark themes so ear roots tuck cleanly behind the pages.
        bookMaskPath.reset()
        bookMaskPath.moveTo(cx, spineTopY)
        bookMaskPath.quadraticTo(
            cx - halfW * 0.46f,
            outerTopY - gentleCrown,
            cx - halfW,
            outerTopY
        )
        bookMaskPath.lineTo(cx - halfW, outerBottomY)
        bookMaskPath.quadraticTo(
            cx - halfW * 0.46f,
            outerBottomY - gentleCrown * 0.45f,
            cx,
            spineBottomY
        )
        bookMaskPath.quadraticTo(
            cx + halfW * 0.46f,
            outerBottomY - gentleCrown * 0.45f,
            cx + halfW,
            outerBottomY
        )
        bookMaskPath.lineTo(cx + halfW, outerTopY)
        bookMaskPath.quadraticTo(
            cx + halfW * 0.46f,
            outerTopY - gentleCrown,
            cx,
            spineTopY
        )
        bookMaskPath.close()
        drawPath(
            path = bookMaskPath,
            color = maskColor,
            style = Fill
        )

        // ==================== LAYER 3: Minimalist Open Book & Flipping Page ====================
        // 1. Subtle hardcover cradle line at bottom (35% opacity)
        val coverHalfW = halfW + strokePx * 0.80f * spreadFactor
        val coverDrop = strokePx * 1.25f
        baseCoverPath.reset()
        baseCoverPath.moveTo(cx - coverHalfW, outerBottomY + coverDrop * 0.72f)
        baseCoverPath.quadraticTo(
            cx - coverHalfW * 0.45f,
            outerBottomY + coverDrop * 0.90f,
            cx,
            spineBottomY + coverDrop
        )
        baseCoverPath.quadraticTo(
            cx + coverHalfW * 0.45f,
            outerBottomY + coverDrop * 0.90f,
            cx + coverHalfW,
            outerBottomY + coverDrop * 0.72f
        )
        drawPath(
            path = baseCoverPath,
            color = color.copy(alpha = 0.35f),
            style = strokeStyle
        )

        // 2. Left open page
        leftPagePath.reset()
        leftPagePath.moveTo(cx, spineTopY)
        leftPagePath.quadraticTo(
            cx - halfW * 0.46f,
            outerTopY - gentleCrown,
            cx - halfW,
            outerTopY
        )
        leftPagePath.lineTo(cx - halfW, outerBottomY)
        leftPagePath.quadraticTo(
            cx - halfW * 0.46f,
            outerBottomY - gentleCrown * 0.45f,
            cx,
            spineBottomY
        )
        drawPath(
            path = leftPagePath,
            color = color,
            style = strokeStyle
        )

        // 3. Right open page
        rightPagePath.reset()
        rightPagePath.moveTo(cx, spineTopY)
        rightPagePath.quadraticTo(
            cx + halfW * 0.46f,
            outerTopY - gentleCrown,
            cx + halfW,
            outerTopY
        )
        rightPagePath.lineTo(cx + halfW, outerBottomY)
        rightPagePath.quadraticTo(
            cx + halfW * 0.46f,
            outerBottomY - gentleCrown * 0.45f,
            cx,
            spineBottomY
        )
        drawPath(
            path = rightPagePath,
            color = color,
            style = strokeStyle
        )

        // 4. Center book spine crease
        drawLine(
            color = color,
            start = Offset(cx, spineTopY),
            end = Offset(cx, spineBottomY),
            strokeWidth = strokePx * 0.92f,
            cap = StrokeCap.Round
        )

        // 5. Active refreshing loop: single turning page sweeping smoothly from right (+1) to left (-1)
        if (isRefreshing) {
            val theta = flipProgress * PI.toFloat()
            val xFactor = cos(theta)
            val yLift = sin(theta)

            // Seamless fade-in (0..0.08) and fade-out (0.92..1.0)
            val fadeIn = (flipProgress / 0.08f).coerceIn(0f, 1f)
            val fadeOut = ((1f - flipProgress) / 0.08f).coerceIn(0f, 1f)
            val pageAlpha = min(fadeIn, fadeOut)

            if (pageAlpha > 0.01f) {
                val bookHeight = spineBottomY - outerTopY
                val liftPx = yLift * bookHeight * 0.22f
                val outerX = cx + maxHalfW * xFactor
                val ctrlX = cx + maxHalfW * xFactor * 0.50f
                val pageOuterTopY = outerTopY - liftPx
                val pageOuterBottomY = outerBottomY - liftPx * 0.80f
                val pageCtrlTopY = (spineTopY + pageOuterTopY) * 0.5f - liftPx * 0.42f
                val pageCtrlBottomY = (spineBottomY + pageOuterBottomY) * 0.5f - liftPx * 0.32f

                flipPagePath.reset()
                flipPagePath.moveTo(cx, spineTopY)
                flipPagePath.quadraticTo(ctrlX, pageCtrlTopY, outerX, pageOuterTopY)
                flipPagePath.lineTo(outerX, pageOuterBottomY)
                flipPagePath.quadraticTo(ctrlX, pageCtrlBottomY, cx, spineBottomY)
                flipPagePath.close()

                drawPath(
                    path = flipPagePath,
                    color = color.copy(alpha = 0.10f * pageAlpha),
                    style = Fill
                )
                drawPath(
                    path = flipPagePath,
                    color = color.copy(alpha = pageAlpha),
                    style = strokeStyle
                )
            }
        }
    }
}
