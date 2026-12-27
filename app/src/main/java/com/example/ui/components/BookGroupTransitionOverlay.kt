package com.example.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.example.data.local.BookEntity
import com.example.ui.theme.MewcpCaramelDeep
import com.example.ui.theme.MewcpHazeBlue
import com.example.ui.theme.MewcpHazeBlueLight
import com.example.ui.theme.MewcpWarmWood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tuned motion specification for the hybrid Scheme 2 + Scheme 3 bookshelf group transition:
 * - OPEN: Bottom acrylic glass stays strictly underneath the books and morphs upward into a
 *   floating frosted-acrylic panel with a high-velocity momentum overshoot expansion -> settle;
 *   the 3 books fan outward (1->2->3) in 3D showcase perspective and settle into row 1.
 * - CLOSE (independent, NOT reversed): All 3 levels fuse briefly into soft defocus; at the
 *   peak defocus frame (18%), the acrylic panel stealth-swaps from behind to in front of the
 *   books (`zIndex 14f -> 26f`) and shrinks into the resting 46% pocket as blur clears while
 *   the books tuck back in 3->2->1 stacking order.
 */
object BookGroupTransitionConfig {
    // OPEN
    const val OPEN_DURATION_MS: Int = 560
    const val OPEN_STAGGER_MS: Int = 45
    const val OPEN_GLASS_DELAY: Float = 0.00f
    const val OPEN_ROT_Y: Float = 22f
    const val OPEN_ROT_X: Float = 14f
    const val OPEN_Z_LIFT: Float = 0.14f
    const val OPEN_ARC_DP: Float = 24f
    val OPEN_BOOKS_CURVE: Easing = CubicBezierEasing(0.22f, 1.14f, 0.28f, 1.00f)
    val OPEN_GLASS_CURVE: Easing = CubicBezierEasing(0.20f, 0.88f, 0.22f, 1.00f)
    val OPEN_STAGE3D_CURVE: Easing = CubicBezierEasing(0.32f, 0.04f, 0.20f, 1.00f)

    /** High-velocity momentum overshoot when the acrylic glass expands into the floating panel (~4.2% outward burst then settle). */
    const val OPEN_GLASS_OVERSHOOT_SCALE: Float = 0.042f

    // CLOSE (independent choreography)
    const val CLOSE_DURATION_MS: Int = 500
    const val CLOSE_STAGGER_MS: Int = 35
    const val CLOSE_GLASS_DELAY: Float = 0.12f
    const val CLOSE_ROT_Y: Float = -10f
    const val CLOSE_ROT_X: Float = -6f
    const val CLOSE_Z_LIFT: Float = 0.04f
    const val CLOSE_ARC_DP: Float = -10f
    val CLOSE_BOOKS_CURVE: Easing = CubicBezierEasing(0.18f, 0.90f, 0.22f, 1.00f)
    val CLOSE_GLASS_CURVE: Easing = CubicBezierEasing(0.42f, 0.00f, 0.14f, 1.00f)
    val CLOSE_STAGE3D_CURVE: Easing = CubicBezierEasing(0.36f, 0.00f, 0.16f, 1.00f)

    // CLOSE BLUR-SWAP ILLUSION
    const val BLUR_SWAP_ENABLED: Boolean = true
    const val PEAK_BLUR_DP: Float = 9f
    const val SWAP_POINT: Float = 0.18f
    const val BLUR_FADE_END: Float = 0.78f
    const val GLASS_SOFTEN: Float = 0.38f

    // SHARED
    const val BACKDROP_BLUR_DP: Float = 7f
    const val BACKDROP_DIM_MAX_ALPHA: Float = 0.44f
    const val CAMERA_DISTANCE_MULTIPLIER: Float = 12f
    const val POCKET_HEIGHT_FRACTION: Float = 0.46f
}

enum class GroupTransitionPhase {
    CLOSED,
    OPENING,
    OPEN,
    CLOSING
}

internal data class GroupGlassFrameState(
    val rect: Rect,
    val overshootScale: Float,
    val cornerRadiusDp: Float,
    val opacity: Float,
    val zIndex: Float,
    val swappedToFront: Boolean,
    val glassBlurDp: Float,
    val booksBlurDp: Float,
    val backdropBlurDp: Float,
    val backdropScale: Float,
    val scrimAlpha: Float,
    val restingPocketCapAlpha: Float,
    val panelContentAlpha: Float,
    val panelRow2Alpha: Float,
    val panelRow2OffsetYDp: Float,
    val panelRow2RotX: Float,
    val rivetAlpha: Float,
    val rivetRotationDeg: Float,
    val rivetScale: Float
)

internal data class HeroBookFrameState(
    val centerX: Float,
    val centerY: Float,
    val widthPx: Float,
    val heightPx: Float,
    val scale: Float,
    val rotX: Float,
    val rotY: Float,
    val rotZ: Float,
    val elevationDp: Float
)

private fun segmentProgress(t: Float, start: Float, end: Float): Float {
    val span = (end - start).coerceAtLeast(0.0001f)
    return ((t - start) / span).coerceIn(0f, 1f)
}

/**
 * Momentum overshoot pulse for the expanding acrylic panel:
 * kicks in smoothly as the glass nears full size (`u in 0.36..1.00`), peaks around `u ~ 0.66`
 * with a clean outward area burst (`+OPEN_GLASS_OVERSHOOT_SCALE`), and settles cleanly to `1.0f`.
 */
internal fun computeAcrylicOvershootScale(u: Float): Float {
    if (u <= 0.36f || u >= 1f) return 1f
    val local = ((u - 0.36f) / 0.64f).coerceIn(0f, 1f)
    // Skewed bell curve: rapid momentum burst, gentler damped recovery
    val envelope = sin(local * PI).toFloat() * (1f - local * 0.32f)
    return 1f + envelope * BookGroupTransitionConfig.OPEN_GLASS_OVERSHOOT_SCALE
}

internal fun evaluateGroupGlassFrame(
    phase: GroupTransitionPhase,
    u: Float,
    groupCardRect: Rect,
    panelOpenRect: Rect
): GroupGlassFrameState {
    val isClose = phase == GroupTransitionPhase.CLOSING
    val pocketRestRect = Rect(
        left = groupCardRect.left,
        top = groupCardRect.top + groupCardRect.height * (1f - BookGroupTransitionConfig.POCKET_HEIGHT_FRACTION),
        right = groupCardRect.right,
        bottom = groupCardRect.bottom
    )

    val glassDelay = if (isClose) BookGroupTransitionConfig.CLOSE_GLASS_DELAY else BookGroupTransitionConfig.OPEN_GLASS_DELAY
    val glassCurve = if (isClose) BookGroupTransitionConfig.CLOSE_GLASS_CURVE else BookGroupTransitionConfig.OPEN_GLASS_CURVE
    val stage3dCurve = if (isClose) BookGroupTransitionConfig.CLOSE_STAGE3D_CURVE else BookGroupTransitionConfig.OPEN_STAGE3D_CURVE

    val glassRaw = if (isClose) segmentProgress(u, glassDelay, 0.96f) else segmentProgress(u, glassDelay, 0.84f)
    val glassCurved = glassCurve.transform(glassRaw)
    val glassOpen = if (isClose) (1f - glassCurved) else glassCurved
    val glassOpenClamped = glassOpen.coerceIn(0f, 1.06f)

    // Overshoot expansion pulse on OPEN: glass bursts slightly outward from momentum then settles
    val overshootScale = if (!isClose && phase == GroupTransitionPhase.OPENING) {
        computeAcrylicOvershootScale(u)
    } else {
        1f
    }

    // Close Full-Frame Blur-Swap Illusion
    val useBlurSwap = isClose && BookGroupTransitionConfig.BLUR_SWAP_ENABLED
    val swapPt = BookGroupTransitionConfig.SWAP_POINT
    val fadeEnd = BookGroupTransitionConfig.BLUR_FADE_END
    var veilBlurDp = 0f
    var swappedToFront = false
    var softenDip = 0f

    if (useBlurSwap) {
        if (u < swapPt) {
            val rise = segmentProgress(u, 0f, swapPt)
            val easedRise = 1f - (1f - rise).pow(2.2f)
            veilBlurDp = easedRise * BookGroupTransitionConfig.PEAK_BLUR_DP
            swappedToFront = false
            softenDip = easedRise * BookGroupTransitionConfig.GLASS_SOFTEN
        } else {
            swappedToFront = true
            val clearT = segmentProgress(u, swapPt, fadeEnd)
            val easedClear = 1f - (1f - clearT).pow(1.8f)
            veilBlurDp = (1f - easedClear) * BookGroupTransitionConfig.PEAK_BLUR_DP
            softenDip = (1f - easedClear) * BookGroupTransitionConfig.GLASS_SOFTEN
        }
    }

    // Backdrop dim & blur (Level 3)
    val bgRaw = if (isClose) segmentProgress(u, 0.08f, 0.95f) else segmentProgress(u, 0f, 0.82f)
    val bgOpen = (if (isClose) (1f - glassCurve.transform(bgRaw)) else glassCurve.transform(bgRaw)).coerceIn(0f, 1f)
    val effectiveBackdropBlur = maxOf(bgOpen * BookGroupTransitionConfig.BACKDROP_BLUR_DP, veilBlurDp * 0.92f)
    val backdropScale = lerp(1f, 0.965f, bgOpen)
    val scrimAlpha = bgOpen * BookGroupTransitionConfig.BACKDROP_DIM_MAX_ALPHA

    // Morph Layer 2 acrylic glass strictly from bottom edge upward & outward into panelOpenRect
    val gx = lerp(pocketRestRect.left, panelOpenRect.left, glassOpenClamped)
    val gw = lerp(pocketRestRect.width, panelOpenRect.width, glassOpenClamped).coerceAtLeast(12f)
    val gh = lerp(pocketRestRect.height, panelOpenRect.height, glassOpenClamped).coerceAtLeast(12f)
    val gBottom = lerp(pocketRestRect.bottom, panelOpenRect.bottom, glassOpenClamped)
    val gy = gBottom - gh
    val currentGlassRect = Rect(gx, gy, gx + gw, gBottom)

    val cornerDp = lerp(10f, 22f, glassOpen.coerceIn(0f, 1f))
    val restingCapAlpha = when {
        useBlurSwap -> 0f
        isClose -> segmentProgress(u, 0.80f, 1f)
        phase == GroupTransitionPhase.OPEN -> 0f
        else -> 1f - segmentProgress(u, 0f, 0.14f)
    }
    val glassOpacity = when {
        useBlurSwap -> (1f - softenDip).coerceIn(0.32f, 1f)
        phase == GroupTransitionPhase.OPEN -> 1f
        isClose -> 1f - segmentProgress(u, 0.88f, 1f)
        else -> segmentProgress(u, 0f, 0.10f)
    }

    // Rivets unlock -> relock choreography
    val rivetAlpha: Float
    val rivetRot: Float
    if (phase == GroupTransitionPhase.OPEN) {
        rivetAlpha = 1f
        rivetRot = 0f
    } else if (!isClose) {
        val outT = segmentProgress(u, 0f, 0.24f)
        val inT = segmentProgress(u, 0.68f, 1f)
        rivetAlpha = if (u < 0.5f) (1f - outT) else inT
        rivetRot = if (u < 0.5f) (outT * 52f) else ((1f - inT) * -52f)
    } else if (useBlurSwap) {
        val outT = segmentProgress(u, 0f, swapPt)
        val inT = segmentProgress(u, (fadeEnd - 0.28f).coerceAtLeast(swapPt + 0.12f), 1f)
        rivetAlpha = if (u < swapPt) (1f - outT) else inT
        rivetRot = if (u < swapPt) (-outT * 48f) else ((1f - inT) * 48f)
    } else {
        val outT = segmentProgress(u, 0f, 0.22f)
        rivetAlpha = 1f - outT
        rivetRot = -outT * 48f
    }
    val rivetScale = lerp(0.58f, 1f, rivetAlpha)

    // Panel header & row-2 book content choreography
    val panelContentAlpha: Float
    val row2Alpha: Float
    val row2OffsetYDp: Float
    val row2RotX: Float
    if (phase == GroupTransitionPhase.OPEN) {
        panelContentAlpha = 1f
        row2Alpha = 1f
        row2OffsetYDp = 0f
        row2RotX = 0f
    } else if (!isClose) {
        panelContentAlpha = AppMotionSpec.EMPHASIZED_DECEL.transform(segmentProgress(u, 0.42f, 0.92f))
        val r2T = stage3dCurve.transform(segmentProgress(u, 0.52f, 1f)).coerceIn(0f, 1f)
        row2Alpha = r2T
        row2OffsetYDp = (1f - r2T) * 18f
        row2RotX = (1f - r2T) * BookGroupTransitionConfig.OPEN_ROT_X * 1.1f
    } else {
        val cut = if (useBlurSwap) (swapPt * 0.92f).coerceAtLeast(0.10f) else 0.22f
        panelContentAlpha = 1f - segmentProgress(u, 0f, cut)
        val r2Out = segmentProgress(u, 0f, if (useBlurSwap) swapPt.coerceAtLeast(0.12f) else 0.26f)
        row2Alpha = 1f - r2Out
        row2OffsetYDp = r2Out * 12f
        row2RotX = 0f
    }

    return GroupGlassFrameState(
        rect = currentGlassRect,
        overshootScale = overshootScale,
        cornerRadiusDp = cornerDp,
        opacity = glassOpacity,
        zIndex = if (swappedToFront) 26f else 14f,
        swappedToFront = swappedToFront,
        glassBlurDp = veilBlurDp * 0.85f,
        booksBlurDp = veilBlurDp,
        backdropBlurDp = effectiveBackdropBlur,
        backdropScale = backdropScale,
        scrimAlpha = scrimAlpha,
        restingPocketCapAlpha = restingCapAlpha,
        panelContentAlpha = panelContentAlpha,
        panelRow2Alpha = row2Alpha,
        panelRow2OffsetYDp = row2OffsetYDp,
        panelRow2RotX = row2RotX,
        rivetAlpha = rivetAlpha,
        rivetRotationDeg = rivetRot,
        rivetScale = rivetScale
    )
}

internal fun computeRestingBookRect(
    groupCardRect: Rect,
    pose: StackedBookPose
): Rect {
    val bookW = groupCardRect.width * pose.widthFraction
    val bookH = bookW / 0.75f
    val centerX = groupCardRect.center.x + groupCardRect.width * pose.offsetXFraction
    val top = groupCardRect.top + groupCardRect.height * pose.offsetYFraction
    return Rect(
        left = centerX - bookW * 0.5f,
        top = top,
        right = centerX + bookW * 0.5f,
        bottom = top + bookH
    )
}

internal fun evaluateHeroBookFrame(
    phase: GroupTransitionPhase,
    u: Float,
    bookIndex: Int,
    totalCount: Int,
    pose: StackedBookPose,
    groupCardRect: Rect,
    targetSlotRect: Rect,
    arcPxPerDp: Float
): HeroBookFrameState {
    val isClose = phase == GroupTransitionPhase.CLOSING
    val restRect = computeRestingBookRect(groupCardRect, pose)

    val durationMs = if (isClose) BookGroupTransitionConfig.CLOSE_DURATION_MS else BookGroupTransitionConfig.OPEN_DURATION_MS
    val staggerMs = if (isClose) BookGroupTransitionConfig.CLOSE_STAGGER_MS else BookGroupTransitionConfig.OPEN_STAGGER_MS
    val staggerFrac = (staggerMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 0.22f)

    // OPEN: 1st -> 2nd -> 3rd (fan outward); CLOSE: 3rd -> 2nd -> 1st (bottom tucks first, 1st caps top!)
    val rank = if (isClose) (totalCount - 1 - bookIndex).coerceAtLeast(0) else bookIndex
    val start = rank * staggerFrac
    val span = ((if (isClose) 0.88f else 1.0f) - staggerFrac * (totalCount - 1).coerceAtLeast(0)).coerceAtLeast(0.45f)
    val end = (start + span).coerceAtMost(1f)
    val rawT = segmentProgress(u, start, end)

    val booksCurve = if (isClose) BookGroupTransitionConfig.CLOSE_BOOKS_CURVE else BookGroupTransitionConfig.OPEN_BOOKS_CURVE
    val stage3dCurve = if (isClose) BookGroupTransitionConfig.CLOSE_STAGE3D_CURVE else BookGroupTransitionConfig.OPEN_STAGE3D_CURVE

    val moveT = booksCurve.transform(rawT)
    val poseT = stage3dCurve.transform(rawT).coerceIn(0f, 1f)
    // Asymmetric 3D wave: Open builds after detach; Close flattens slightly before final overlap
    val shapedPose = if (isClose) poseT.pow(0.78f) else poseT.pow(1.15f)
    val midWave = sin(shapedPose * PI).toFloat()

    val fromRect = if (isClose) targetSlotRect else restRect
    val toRect = if (isClose) restRect else targetSlotRect
    val fromRotZ = if (isClose) 0f else pose.rotationDeg
    val toRotZ = if (isClose) pose.rotationDeg else 0f

    val arcDp = if (isClose) BookGroupTransitionConfig.CLOSE_ARC_DP else BookGroupTransitionConfig.OPEN_ARC_DP
    val cx = lerp(fromRect.center.x, toRect.center.x, moveT)
    val cy = lerp(fromRect.center.y, toRect.center.y, moveT) - midWave * (arcDp * arcPxPerDp)

    val restScale = (restRect.width / targetSlotRect.width.coerceAtLeast(1f)).coerceIn(0.25f, 1.5f)
    val baseScale = if (isClose) {
        lerp(1f, restScale, moveT.coerceIn(-0.05f, 1.08f))
    } else {
        lerp(restScale, 1f, moveT.coerceIn(-0.05f, 1.12f))
    }
    val zLiftMax = if (isClose) BookGroupTransitionConfig.CLOSE_Z_LIFT else BookGroupTransitionConfig.OPEN_Z_LIFT
    val depthMultiplier = when (bookIndex) {
        0 -> 1.15f
        1 -> 0.92f
        else -> 0.72f
    }
    val finalScale = (baseScale + midWave * zLiftMax * depthMultiplier).coerceAtLeast(0.28f)

    val rotZ = lerp(fromRotZ, toRotZ, moveT.coerceIn(0f, 1.08f))
    val fanSign = when {
        totalCount == 1 -> 0f
        bookIndex == 0 -> 1f
        bookIndex == totalCount - 1 -> -1f
        else -> 0f
    }
    val rotYPeak = if (isClose) BookGroupTransitionConfig.CLOSE_ROT_Y else BookGroupTransitionConfig.OPEN_ROT_Y
    val rotXPeak = if (isClose) BookGroupTransitionConfig.CLOSE_ROT_X else BookGroupTransitionConfig.OPEN_ROT_X
    val rotY = midWave * rotYPeak * fanSign
    val rotX = -midWave * rotXPeak
    val elevationDp = pose.elevationDp + midWave * 14f

    return HeroBookFrameState(
        centerX = cx,
        centerY = cy,
        widthPx = targetSlotRect.width,
        heightPx = targetSlotRect.height,
        scale = finalScale,
        rotX = rotX,
        rotY = rotY,
        rotZ = rotZ,
        elevationDp = elevationDp
    )
}

@Stable
class BookGroupTransitionController(private val scope: CoroutineScope) {
    var activeGroupId by mutableStateOf<String?>(null)
        private set
    var phase by mutableStateOf(GroupTransitionPhase.CLOSED)
        private set
    var originCardRect by mutableStateOf<Rect?>(null)
        private set

    internal val progressAnim = Animatable(0f)
    private var activeJob: Job? = null

    val isVisible: Boolean
        get() = activeGroupId != null && phase != GroupTransitionPhase.CLOSED

    val isAnimating: Boolean
        get() = phase == GroupTransitionPhase.OPENING || phase == GroupTransitionPhase.CLOSING

    val hiddenShelfGroupId: String?
        get() = if (isVisible) activeGroupId else null

    fun openGroup(groupId: String, cardBoundsInRoot: Rect?) {
        activeJob?.cancel()
        activeGroupId = groupId
        originCardRect = cardBoundsInRoot
        phase = GroupTransitionPhase.OPENING
        activeJob = scope.launch {
            progressAnim.snapTo(0f)
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = BookGroupTransitionConfig.OPEN_DURATION_MS,
                    easing = LinearEasing
                )
            )
            phase = GroupTransitionPhase.OPEN
        }
    }

    fun closeGroup(latestCardBoundsInRoot: Rect? = null, onClosed: () -> Unit = {}) {
        if (activeGroupId == null || phase == GroupTransitionPhase.CLOSED) {
            onClosed()
            return
        }
        if (latestCardBoundsInRoot != null) {
            originCardRect = latestCardBoundsInRoot
        }
        activeJob?.cancel()
        phase = GroupTransitionPhase.CLOSING
        activeJob = scope.launch {
            progressAnim.snapTo(0f)
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = BookGroupTransitionConfig.CLOSE_DURATION_MS,
                    easing = LinearEasing
                )
            )
            phase = GroupTransitionPhase.CLOSED
            activeGroupId = null
            onClosed()
        }
    }

    fun resetImmediately() {
        activeJob?.cancel()
        phase = GroupTransitionPhase.CLOSED
        activeGroupId = null
    }
}

@Composable
fun rememberBookGroupTransitionController(): BookGroupTransitionController {
    val scope = rememberCoroutineScope()
    return remember(scope) { BookGroupTransitionController(scope) }
}

/**
 * Full-screen overlay rendering:
 * - Level 3 clickable dim scrim (tap outside floating panel to trigger independent close animation)
 * - Level 2 bottom-to-floating acrylic glass panel with momentum overshoot & corner rivets
 *   (and stealth z-index swap to front during Close full-frame blur peak!)
 * - Level 1 shared-element 3D fanned hero books (zero cross-book clipping, 1->2->3 open / 3->2->1 close)
 */
@Composable
fun BookGroupTransitionOverlay(
    controller: BookGroupTransitionController,
    recentBooks: List<BookEntity>,
    containerBoundsInRoot: Rect?,
    panelOpenRectInContainer: Rect,
    row1TargetSlotRectsInContainer: Map<Int, Rect>,
    onBackdropTapClose: () -> Unit,
    panelContent: @Composable (
        contentAlpha: Float,
        row2Alpha: Float,
        row2OffsetYDp: Float,
        row2RotX: Float,
        hideHeroBooksInGrid: Boolean
    ) -> Unit
) {
    if (!controller.isVisible) return

    val density = LocalDensity.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val phase = controller.phase
    val u = controller.progressAnim.value

    // Convert card bounds from Root coordinates into this overlay's local container coordinates
    val localOriginRect = remember(controller.originCardRect, containerBoundsInRoot, panelOpenRectInContainer) {
        val raw = controller.originCardRect
        val root = containerBoundsInRoot
        if (raw != null && root != null && raw.width > 10f && raw.height > 10f) {
            Rect(
                left = raw.left - root.left,
                top = raw.top - root.top,
                right = raw.right - root.left,
                bottom = raw.bottom - root.top
            )
        } else {
            // Sensible fallback near top-left of shelf if card scrolled off-screen
            val fallbackW = (panelOpenRectInContainer.width / 3.2f).coerceAtLeast(90f)
            val fallbackH = fallbackW / 0.75f
            Rect(
                left = panelOpenRectInContainer.left,
                top = panelOpenRectInContainer.top + 12f,
                right = panelOpenRectInContainer.left + fallbackW,
                bottom = panelOpenRectInContainer.top + 12f + fallbackH
            )
        }
    }

    val glassFrame = evaluateGroupGlassFrame(
        phase = phase,
        u = u,
        groupCardRect = localOriginRect,
        panelOpenRect = panelOpenRectInContainer
    )

    val topThree = remember(recentBooks) { recentBooks.take(3) }
    val poses = remember(topThree.size) { computeStackedBookPoses(topThree.size) }

    // Precompute deterministic fallback Row-1 rects inside panelOpenRect so frame 0 never jumps before grid measures
    val fallbackRow1Rects = remember(panelOpenRectInContainer, density) {
        val hPad = with(density) { 14.dp.toPx() }
        val gap = with(density) { 10.dp.toPx() }
        val topOffset = with(density) { 68.dp.toPx() }
        val colW = ((panelOpenRectInContainer.width - hPad * 2f - gap * 2f) / 3f).coerceAtLeast(48f)
        val colH = colW / 0.75f
        (0..2).associateWith { idx ->
            val left = panelOpenRectInContainer.left + hPad + idx * (colW + gap)
            val top = panelOpenRectInContainer.top + topOffset
            Rect(left, top, left + colW, top + colH)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // LAYER 3 SCRIM: Dimmed backdrop; clicking outside the floating acrylic panel exits group!
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(10f)
                .background(Color(0xFF121822).copy(alpha = glassFrame.scrimAlpha))
                .clickable(
                    enabled = phase == GroupTransitionPhase.OPEN,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBackdropTapClose
                )
                .testTag("group_overlay_backdrop_scrim")
        )

        // LAYER 2: Bottom Acrylic Glass -> Floating Acrylic Panel (with Open Overshoot + Close Stealth Swap)
        val glassShape = RoundedCornerShape(glassFrame.cornerRadiusDp.dp)
        val glassW = with(density) { glassFrame.rect.width.toDp() }
        val glassH = with(density) { glassFrame.rect.height.toDp() }
        val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        Box(
            modifier = Modifier
                .zIndex(glassFrame.zIndex)
                .offset {
                    IntOffset(
                        glassFrame.rect.left.roundToInt(),
                        glassFrame.rect.top.roundToInt()
                    )
                }
                .size(width = glassW, height = glassH)
                .graphicsLayer {
                    // Momentum overshoot expansion around panel center when opening -> settles back to 1.0f!
                    scaleX = glassFrame.overshootScale
                    scaleY = glassFrame.overshootScale
                    alpha = glassFrame.opacity
                }
                .then(
                    if (blurSupported && glassFrame.glassBlurDp > 0.25f) {
                        Modifier.blur(glassFrame.glassBlurDp.dp, BlurredEdgeTreatment.Unbounded)
                    } else {
                        Modifier
                    }
                )
                .shadow(
                    elevation = if (phase == GroupTransitionPhase.OPEN) 14.dp else 10.dp,
                    shape = glassShape,
                    ambientColor = if (isDark) Color.Black else MewcpCaramelDeep.copy(alpha = 0.28f),
                    spotColor = if (isDark) Color.Black else MewcpCaramelDeep.copy(alpha = 0.34f)
                )
                .clip(glassShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {} // Swallow clicks inside the floating acrylic panel so they don't hit backdrop scrim
                )
                .testTag("group_floating_acrylic_panel")
        ) {
            // Translucent warm-neutral acrylic glass surface
            val glassBrush = if (isDark) {
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF3A4757).copy(alpha = 0.86f),
                        Color(0xFF273342).copy(alpha = 0.90f),
                        Color(0xFF1C2532).copy(alpha = 0.94f)
                    )
                )
            } else {
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFFFDF9F3).copy(alpha = 0.86f),
                        Color(0xFFF2E8D8).copy(alpha = 0.90f),
                        Color(0xFFE5D7C2).copy(alpha = 0.94f)
                    )
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(glassBrush)
            )

            // Acrylic sheen, top haze-blue specular rim, border & 4 unlock/relock corner rivets
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cornerPx = glassFrame.cornerRadiusDp.dp.toPx()

                // Soft diagonal glass sheen
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (isDark) 0.14f else 0.32f),
                            MewcpHazeBlueLight.copy(alpha = if (isDark) 0.06f else 0.08f),
                            Color.Transparent
                        ),
                        start = Offset.Zero,
                        end = Offset(w * 0.75f, h * 0.65f)
                    ),
                    cornerRadius = CornerRadius(cornerPx, cornerPx)
                )

                // Top specular bevel line
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            MewcpHazeBlueLight.copy(alpha = if (isDark) 0.45f else 0.48f),
                            Color.White.copy(alpha = if (isDark) 0.35f else 0.72f),
                            Color.Transparent
                        )
                    ),
                    start = Offset(cornerPx * 0.6f, 0.9.dp.toPx()),
                    end = Offset(w - cornerPx * 0.6f, 0.9.dp.toPx()),
                    strokeWidth = 1.1.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // Outer frosted border
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = if (isDark) {
                            listOf(
                                MewcpHazeBlueLight.copy(alpha = 0.38f),
                                Color.White.copy(alpha = 0.12f)
                            )
                        } else {
                            listOf(
                                MewcpHazeBlue.copy(alpha = 0.40f),
                                MewcpWarmWood.copy(alpha = 0.26f)
                            )
                        }
                    ),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = Stroke(width = 1.dp.toPx())
                )

                // Four metallic corner rivets (unlock on leave, relock cleanly on arrival!)
                if (glassFrame.rivetAlpha > 0.02f) {
                    val inset = 9.dp.toPx()
                    val radius = 3.0.dp.toPx() * glassFrame.rivetScale
                    val rad = (glassFrame.rivetRotationDeg + 38f) * (PI / 180.0)
                    val dx = (kotlin.math.cos(rad) * radius * 0.50f).toFloat()
                    val dy = (kotlin.math.sin(rad) * radius * 0.50f).toFloat()
                    val centers = listOf(
                        Offset(inset, inset),
                        Offset(w - inset, inset),
                        Offset(inset, h - inset),
                        Offset(w - inset, h - inset)
                    )
                    for (c in centers) {
                        drawCircle(
                            color = Color.Black.copy(alpha = (if (isDark) 0.44f else 0.22f) * glassFrame.rivetAlpha),
                            radius = radius * 1.24f,
                            center = Offset(c.x, c.y + 0.6.dp.toPx())
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = if (isDark) {
                                    listOf(
                                        Color(0xFFEAF0F5).copy(alpha = glassFrame.rivetAlpha),
                                        MewcpHazeBlueLight.copy(alpha = glassFrame.rivetAlpha),
                                        Color(0xFF4F5E6F).copy(alpha = glassFrame.rivetAlpha)
                                    )
                                } else {
                                    listOf(
                                        Color.White.copy(alpha = glassFrame.rivetAlpha),
                                        Color(0xFFC5D0DA).copy(alpha = glassFrame.rivetAlpha),
                                        MewcpHazeBlue.copy(alpha = glassFrame.rivetAlpha)
                                    )
                                },
                                center = Offset(c.x - radius * 0.28f, c.y - radius * 0.28f),
                                radius = radius * 1.4f
                            ),
                            radius = radius,
                            center = c
                        )
                        drawLine(
                            color = Color(0xFF3E4B59).copy(alpha = 0.58f * glassFrame.rivetAlpha),
                            start = Offset(c.x - dx, c.y - dy),
                            end = Offset(c.x + dx, c.y + dy),
                            strokeWidth = 0.8.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }

            // Inner interactive group content (visible & interactive once opened; fades cleanly during close blur-swap)
            if (!glassFrame.swappedToFront && (phase == GroupTransitionPhase.OPEN || glassFrame.panelContentAlpha > 0.01f)) {
                panelContent(
                    glassFrame.panelContentAlpha,
                    glassFrame.panelRow2Alpha,
                    glassFrame.panelRow2OffsetYDp,
                    glassFrame.panelRow2RotX,
                    controller.isAnimating
                )
            }
        }

        // LAYER 1: Shared-Element 3D Fanned Hero Books (ONLY during OPENING and CLOSING; zero cross-book clipping!)
        if (controller.isAnimating && topThree.isNotEmpty()) {
            val pxPerDp = density.density
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(20f)
                    .then(
                        if (blurSupported && glassFrame.booksBlurDp > 0.25f) {
                            Modifier.blur(glassFrame.booksBlurDp.dp, BlurredEdgeTreatment.Unbounded)
                        } else {
                            Modifier
                        }
                    )
            ) {
                // Draw strictly back-to-front (3rd -> 2nd -> 1st) in Painter's Order — 0% Z-buffer clipping!
                for (rank in topThree.lastIndex downTo 0) {
                    val book = topThree[rank]
                    val pose = poses[rank]
                    val targetRect = row1TargetSlotRectsInContainer[rank] ?: fallbackRow1Rects[rank]!!
                    val frame = evaluateHeroBookFrame(
                        phase = phase,
                        u = u,
                        bookIndex = rank,
                        totalCount = topThree.size,
                        pose = pose,
                        groupCardRect = localOriginRect,
                        targetSlotRect = targetRect,
                        arcPxPerDp = pxPerDp
                    )
                    val bookW = with(density) { frame.widthPx.toDp() }
                    val bookH = with(density) { frame.heightPx.toDp() }
                    val leftPx = frame.centerX - frame.widthPx * 0.5f
                    val topPx = frame.centerY - frame.heightPx * 0.5f

                    BookCoverCard(
                        title = book.title,
                        author = book.author,
                        coverUrl = book.coverUrl,
                        colorSeed = book.coverColorSeed,
                        showWordCountBadge = false,
                        showSourceBadge = false,
                        cornerRadius = 8.dp,
                        preserveAspectRatio = false,
                        showShadow = false,
                        modifier = Modifier
                            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                            .size(width = bookW, height = bookH)
                            .graphicsLayer {
                                cameraDistance = BookGroupTransitionConfig.CAMERA_DISTANCE_MULTIPLIER * density.density
                                scaleX = frame.scale
                                scaleY = frame.scale
                                rotationX = frame.rotX
                                rotationY = frame.rotY
                                rotationZ = frame.rotZ
                                shadowElevation = frame.elevationDp.dp.toPx()
                                shape = RoundedCornerShape(8.dp)
                                clip = true
                            }
                            .border(
                                width = 0.7.dp,
                                color = Color.White.copy(alpha = if (isDark) 0.18f else 0.44f),
                                shape = RoundedCornerShape(8.dp)
                            )
                    )
                }
            }
        }

        // Resting pocket front cap ONLY during the first 14% of OPEN (hands off smoothly as books lift off)
        if (phase == GroupTransitionPhase.OPENING && glassFrame.restingPocketCapAlpha > 0.01f) {
            val pocketTop = localOriginRect.top + localOriginRect.height * (1f - BookGroupTransitionConfig.POCKET_HEIGHT_FRACTION)
            val pocketH = localOriginRect.height * BookGroupTransitionConfig.POCKET_HEIGHT_FRACTION
            val capW = with(density) { localOriginRect.width.toDp() }
            val capH = with(density) { pocketH.toDp() }
            val capShape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .zIndex(28f)
                    .offset { IntOffset(localOriginRect.left.roundToInt(), pocketTop.roundToInt()) }
                    .size(width = capW, height = capH)
                    .graphicsLayer { alpha = glassFrame.restingPocketCapAlpha }
                    .clip(capShape)
                    .background(
                        if (isDark) {
                            Brush.verticalGradient(
                                listOf(
                                    Color(0xFF3E4B5B).copy(alpha = 0.56f),
                                    Color(0xFF1A222D).copy(alpha = 0.80f)
                                )
                            )
                        } else {
                            Brush.verticalGradient(
                                listOf(
                                    Color(0xFFFDF9F3).copy(alpha = 0.64f),
                                    Color(0xFFE0D0BA).copy(alpha = 0.82f)
                                )
                            )
                        }
                    )
                    .border(
                        width = 0.9.dp,
                        color = (if (isDark) MewcpHazeBlueLight else MewcpHazeBlue).copy(alpha = 0.36f),
                        shape = capShape
                    )
            )
        }
    }
}
