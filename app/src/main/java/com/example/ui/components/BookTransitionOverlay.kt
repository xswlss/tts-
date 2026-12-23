package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.example.data.local.BookEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Centralized tuning knobs for the 3D Hardcover Flip Shared-Element Transition.
 *
 * Uses separate multi-track choreographies for opening vs. closing so:
 * - Opening has tactile launch cushion -> expressive mid-flight hardcover swing -> silky settle.
 * - Closing folds the rounded hardcover shut BEFORE the final cushioned landing onto the shelf.
 * - Screen-space corner radius seamlessly morphs between the bookshelf's 8.dp rounded card
 *   and the fullscreen 0.dp reader without square-to-round popping or AA halo fringes.
 */
object BookTransitionConfig {
    /** Deliberate, cushioned opening duration (ms). */
    const val OPEN_DURATION_MS: Int = 640

    /** Brisk yet cushioned closing duration (ms) with dedicated cover-shut -> magnetic settle rhythm. */
    const val CLOSE_DURATION_MS: Int = 540

    /** Bookshelf BookCoverCard corner radius (must match BookCoverCard default = 8.dp). */
    const val SHELF_CORNER_RADIUS_DP: Float = 8f

    /** Bookshelf BookCoverCard resting elevation (must match BookCoverCard shadow = 3.dp). */
    const val SHELF_RESTING_ELEVATION_DP: Float = 3f

    /** Peak floating elevation mid-flight as the hardcover lifts off the shelf. */
    const val FLIGHT_PEAK_ELEVATION_DP: Float = 18f

    /** Perspective camera distance multiplier (applied as multiplier * density). */
    const val CAMERA_DISTANCE_MULTIPLIER: Float = 11f

    /** Maximum 3D hardcover Y-axis opening angle (negative swings right edge toward +Z and left). */
    const val MAX_ROTATION_Y: Float = -102f

    /** Start fading out cover backface linearly from this angle to prevent 1px sliver / mirror glitch. */
    const val BACKFACE_FADE_START_DEG: Float = -84f

    /** Completely hide cover at or past this angle. */
    const val BACKFACE_FADE_END_DEG: Float = -91f

    /** Maximum opacity of the backdrop dim scrim over the stationary bookshelf. */
    const val MAX_SCRIM_ALPHA: Float = 0.58f

    // --- Phased Velocity Curves ---

    /** Opening position & scale: cushioned lift-off (zero initial jolt) -> fluid sweep -> long settle. */
    val OPEN_GEO_EASING: Easing = CubicBezierEasing(0.32f, 0.00f, 0.16f, 1.00f)

    /** Opening 3D hardcover flip: gentle hardcover inertia -> crisp swing -> smooth coast out. */
    val OPEN_FLIP_EASING: Easing = CubicBezierEasing(0.38f, 0.00f, 0.14f, 1.00f)

    /** Closing position & scale: gentle edge detach -> confident return glide -> magnetic shelf landing. */
    val CLOSE_GEO_EASING: Easing = CubicBezierEasing(0.26f, 0.00f, 0.14f, 1.00f)

    /** Closing 3D hardcover fold: folds cleanly over pages and seals shut before final landing. */
    val CLOSE_FLIP_EASING: Easing = CubicBezierEasing(0.24f, 0.00f, 0.18f, 1.00f)

    /** Smooth corner-radius morphing curve. */
    val CORNER_MORPH_EASING: Easing = CubicBezierEasing(0.22f, 0.00f, 0.20f, 1.00f)

    /** Backdrop scrim curve. */
    val SCRIM_EASING: Easing = CubicBezierEasing(0.25f, 0.00f, 0.20f, 1.00f)
}

/**
 * Rounded-rectangle [Shape] with independent X/Y corner radii in pixels.
 * Counter-compensates non-uniform scaleX/scaleY so corners remain truly circular
 * in screen space throughout the entire shared-element transition.
 */
private data class CompensatedRoundedShape(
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

private data class BookTransitionPose(
    val geo: Float,
    val rotY: Float,
    val coverAlpha: Float,
    val readerRevealAlpha: Float,
    val cornerRadiusDp: Float,
    val elevationDp: Float,
    val scrimAlpha: Float,
    val coverShadeAlpha: Float,
    val pageShadowAlpha: Float,
    val spineCreaseAlpha: Float
)

private fun segmentProgress(t: Float, start: Float, end: Float, easing: Easing): Float {
    if (end <= start) return if (t >= end) 1f else 0f
    val raw = ((t - start) / (end - start)).coerceIn(0f, 1f)
    return easing.transform(raw)
}

private fun evaluateBookPose(rawT: Float, isClosingChoreography: Boolean): BookTransitionPose {
    val t = rawT.coerceIn(0f, 1f)

    val geo: Float
    val flip: Float
    val cornerDp: Float
    val elevationDp: Float
    val scrimAlpha: Float

    if (!isClosingChoreography) {
        // OPENING CHOREOGRAPHY (t: 0 -> 1)
        // Beat 1 (0.00..0.14): Book lifts gently off shelf (shadow rises, cover starts with 38ms anticipation)
        // Beat 2 (0.14..0.72): Expressive mid-flight sweep & hardcover swing past -90°
        // Beat 3 (0.72..1.00): Hardcover gone, Reader glides smoothly into final fullscreen settle
        geo = segmentProgress(t, 0.00f, 0.94f, BookTransitionConfig.OPEN_GEO_EASING)
        flip = segmentProgress(t, 0.06f, 0.84f, BookTransitionConfig.OPEN_FLIP_EASING)

        val cornerT = segmentProgress(geo, 0.00f, 0.86f, BookTransitionConfig.CORNER_MORPH_EASING)
        cornerDp = lerp(BookTransitionConfig.SHELF_CORNER_RADIUS_DP, 0f, cornerT)

        elevationDp = if (t < 0.34f) {
            val lift = segmentProgress(t, 0.00f, 0.34f, BookTransitionConfig.SCRIM_EASING)
            lerp(BookTransitionConfig.SHELF_RESTING_ELEVATION_DP, BookTransitionConfig.FLIGHT_PEAK_ELEVATION_DP, lift)
        } else {
            val settle = segmentProgress(t, 0.34f, 0.92f, BookTransitionConfig.SCRIM_EASING)
            lerp(BookTransitionConfig.FLIGHT_PEAK_ELEVATION_DP, 0f, settle)
        }

        val scrimT = segmentProgress(t, 0.00f, 0.78f, BookTransitionConfig.SCRIM_EASING)
        scrimAlpha = scrimT * BookTransitionConfig.MAX_SCRIM_ALPHA
    } else {
        // CLOSING CHOREOGRAPHY (u = 1 - t goes 0 -> 1)
        // Beat 1 (u: 0.00..0.78): Reader detaches with rounded corners immediately emerging; cover folds back & seals shut
        // Beat 2 (u: 0.78..1.00): Closed rounded-corner book glides the final pixels with soft deceleration into shelf slot
        val u = 1f - t
        val geoU = segmentProgress(u, 0.00f, 0.96f, BookTransitionConfig.CLOSE_GEO_EASING)
        geo = 1f - geoU

        val flipU = segmentProgress(u, 0.06f, 0.78f, BookTransitionConfig.CLOSE_FLIP_EASING)
        flip = 1f - flipU

        // Reach full 8.dp shelf roundness by mid-flight (u = 0.48) so closing book is clearly rounded before landing
        val cornerU = segmentProgress(u, 0.00f, 0.48f, BookTransitionConfig.CORNER_MORPH_EASING)
        cornerDp = lerp(0f, BookTransitionConfig.SHELF_CORNER_RADIUS_DP, cornerU)

        elevationDp = if (u < 0.36f) {
            val lift = segmentProgress(u, 0.00f, 0.36f, BookTransitionConfig.SCRIM_EASING)
            lerp(0f, BookTransitionConfig.FLIGHT_PEAK_ELEVATION_DP, lift)
        } else {
            val land = segmentProgress(u, 0.36f, 0.98f, BookTransitionConfig.CLOSE_GEO_EASING)
            lerp(BookTransitionConfig.FLIGHT_PEAK_ELEVATION_DP, BookTransitionConfig.SHELF_RESTING_ELEVATION_DP, land)
        }

        val scrimU = segmentProgress(u, 0.08f, 0.92f, BookTransitionConfig.SCRIM_EASING)
        scrimAlpha = (1f - scrimU) * BookTransitionConfig.MAX_SCRIM_ALPHA
    }

    val rotY = lerp(0f, BookTransitionConfig.MAX_ROTATION_Y, flip)
    val absRot = abs(rotY)

    // Backface hiding across -84°..-91°
    val fadeStart = BookTransitionConfig.BACKFACE_FADE_START_DEG
    val fadeEnd = BookTransitionConfig.BACKFACE_FADE_END_DEG
    val coverAlpha = when {
        rotY <= fadeEnd -> 0f
        rotY >= fadeStart -> 1f
        else -> ((rotY - fadeEnd) / (fadeStart - fadeEnd)).coerceIn(0f, 1f)
    }

    // Hide flat Reader behind completely closed cover (|rotY| < 0.35°) to prevent Skia AA white edge halo
    val readerRevealAlpha = ((absRot - 0.35f) / 3.65f).coerceIn(0f, 1f)

    // Subtle physical lighting cues
    val angleRad = (absRot.coerceIn(0f, 90f) * PI / 180.0).toFloat()
    val sinAngle = sin(angleRad)
    val coverShadeAlpha = sinAngle * 0.26f * coverAlpha
    val pageShadowAlpha = (1f - (absRot / 82f).coerceIn(0f, 1f)) * 0.17f * readerRevealAlpha
    val spineCreaseAlpha = (1f - segmentProgress(geo, 0.55f, 1.00f, LinearEasing)) * 0.20f * readerRevealAlpha

    return BookTransitionPose(
        geo = geo,
        rotY = rotY,
        coverAlpha = coverAlpha,
        readerRevealAlpha = readerRevealAlpha,
        cornerRadiusDp = cornerDp,
        elevationDp = elevationDp,
        scrimAlpha = scrimAlpha,
        coverShadeAlpha = coverShadeAlpha,
        pageShadowAlpha = pageShadowAlpha,
        spineCreaseAlpha = spineCreaseAlpha
    )
}

@Stable
data class BookTransitionRequest(
    val book: BookEntity,
    val originBoundsInRoot: Rect?,
    val overrideChapter: Int? = null,
    val overrideParagraph: Int? = null,
    val showCoverBadges: Boolean = true,
    val sessionToken: Long = System.nanoTime()
)

@Stable
class BookTransitionController(
    private val scope: CoroutineScope
) {
    /** Linear normalized timeline: 0f = resting on bookshelf slot, 1f = fully opened fullscreen reader. */
    val progress = Animatable(0f)

    var activeRequest by mutableStateOf<BookTransitionRequest?>(null)
        private set

    var isAnimating by mutableStateOf(false)
        private set

    /** Selects opening vs. dedicated closing multi-track choreography. */
    var isClosingChoreography by mutableStateOf(false)
        private set

    private var isClosingInFlight: Boolean = false
    private var animationJob: Job? = null

    /** ID of the book whose bookshelf slot cover must stay alpha = 0f while open/animating. */
    val hiddenShelfBookId: String?
        get() = activeRequest?.book?.id

    fun openBook(
        book: BookEntity,
        originBoundsInRoot: Rect?,
        overrideChapter: Int? = null,
        overrideParagraph: Int? = null,
        showCoverBadges: Boolean = true
    ) {
        if (isAnimating && activeRequest != null) return
        animationJob?.cancel()
        isClosingInFlight = false
        isClosingChoreography = false
        activeRequest = BookTransitionRequest(
            book = book,
            originBoundsInRoot = originBoundsInRoot?.takeIf { it.width > 1f && it.height > 1f },
            overrideChapter = overrideChapter,
            overrideParagraph = overrideParagraph,
            showCoverBadges = showCoverBadges
        )
        isAnimating = true
        animationJob = scope.launch {
            try {
                progress.snapTo(0f)
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = BookTransitionConfig.OPEN_DURATION_MS,
                        easing = LinearEasing
                    )
                )
            } finally {
                isAnimating = false
            }
        }
    }

    /**
     * Smoothly closes back onto the book's bookshelf slot.
     * - When closing from a fully opened reader, uses the dedicated closing choreography
     *   (rounded cover closes shut first, then glides smoothly into the shelf slot).
     * - When interrupted mid-opening, reverses cleanly along the opening tracks with zero pose jump.
     */
    fun closeBook(latestBoundsProvider: (bookId: String) -> Rect? = { null }) {
        val current = activeRequest ?: return
        if (isClosingInFlight) return

        val refreshed = latestBoundsProvider(current.book.id)
            ?.takeIf { it.width > 1f && it.height > 1f }
            ?: current.originBoundsInRoot?.takeIf { it.width > 1f && it.height > 1f }

        if (refreshed != current.originBoundsInRoot) {
            activeRequest = current.copy(originBoundsInRoot = refreshed)
        }

        val currentProgress = progress.value.coerceIn(0f, 1f)
        val useDedicatedClose = currentProgress >= 0.96f
        isClosingChoreography = useDedicatedClose
        isClosingInFlight = true

        animationJob?.cancel()
        isAnimating = true
        animationJob = scope.launch {
            try {
                if (useDedicatedClose) {
                    progress.snapTo(1f)
                    progress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = BookTransitionConfig.CLOSE_DURATION_MS,
                            easing = LinearEasing
                        )
                    )
                } else {
                    val duration = (420f * currentProgress).roundToInt().coerceIn(180, 420)
                    progress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = duration,
                            easing = FastOutSlowInEasing
                        )
                    )
                }
                activeRequest = null
            } finally {
                isAnimating = false
                isClosingInFlight = false
            }
        }
    }
}

@Composable
fun rememberBookTransitionController(): BookTransitionController {
    val scope = rememberCoroutineScope()
    return remember(scope) { BookTransitionController(scope) }
}

/**
 * Multi-layer Hardcover 3D Flip Shared-Element Transition:
 * - Layer 1 (outside, beneath): Stationary Bookshelf layer
 * - Layer 2: Full-screen dim scrim
 * - Layer 2.5: Rounded floating elevation shadow matching shelf resting 3.dp -> flight 18.dp -> 0.dp
 * - Layer 3: Flat 2D Reader content with compensated circular rounded corners + inner spine shadow
 * - Layer 4: Rigid 3D Hardcover Book Cover laid out at exact shelf cover dimensions (pixel-identical
 *            typography/badges/image cache & circular 8.dp -> 0.dp corner morph) rotating around left spine
 *
 * All per-frame transforms read [BookTransitionController.progress] exclusively inside
 * Draw-phase lambdas (drawBehind / drawWithContent / graphicsLayer) for zero-recomposition 60/120fps motion.
 */
@Composable
fun BookTransitionOverlay(
    controller: BookTransitionController,
    rootBoundsInRoot: Rect?,
    latestBoundsProvider: (bookId: String) -> Rect?,
    readerContent: @Composable (request: BookTransitionRequest, onRequestClose: () -> Unit) -> Unit
) {
    val request = controller.activeRequest ?: return
    val densityObj = LocalDensity.current
    val density = densityObj.density

    // Intercept system back gesture / button to smoothly close the hardcover back onto the shelf
    BackHandler(enabled = true) {
        controller.closeBook(latestBoundsProvider)
    }

    val rootRect = rootBoundsInRoot
    val originRect = request.originBoundsInRoot
    val hasValidFlipCoords = rootRect != null &&
        originRect != null &&
        rootRect.width > 1f &&
        rootRect.height > 1f &&
        originRect.width > 1f &&
        originRect.height > 1f &&
        originRect.overlaps(rootRect)

    val startLeft = if (hasValidFlipCoords) originRect!!.left - rootRect!!.left else 0f
    val startTop = if (hasValidFlipCoords) originRect!!.top - rootRect!!.top else 0f
    val startWidth = if (hasValidFlipCoords) originRect!!.width else 0f
    val startHeight = if (hasValidFlipCoords) originRect!!.height else 0f
    val rootWidth = if (hasValidFlipCoords) rootRect!!.width else 1f
    val rootHeight = if (hasValidFlipCoords) rootRect!!.height else 1f
    val startWidthDp = with(densityObj) { startWidth.toDp() }
    val startHeightDp = with(densityObj) { startHeight.toDp() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("book_3d_transition_overlay")
    ) {
        // Layer 2: Backdrop Dim Scrim (Draw-phase only)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                    if (pose.scrimAlpha > 0.001f) {
                        drawRect(color = Color.Black, alpha = pose.scrimAlpha)
                    }
                }
                // Consume touches underneath so the stationary bookshelf cannot be accidentally tapped
                .pointerInput(Unit) {
                    awaitEachGesture {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        )

        // Layer 2.5: Book Floating Elevation Shadow (matches shelf 3.dp -> flight 18.dp -> fullscreen 0.dp)
        if (hasValidFlipCoords) {
            Box(
                modifier = Modifier
                    .size(startWidthDp, startHeightDp)
                    .graphicsLayer {
                        val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                        val elevPx = pose.elevationDp * density
                        if (elevPx <= 0.1f) {
                            shadowElevation = 0f
                            alpha = 0f
                            clip = false
                        } else {
                            val curW = lerp(startWidth, rootWidth, pose.geo)
                            val curH = lerp(startHeight, rootHeight, pose.geo)
                            val sx = (curW / startWidth).coerceAtLeast(0.05f)
                            val sy = (curH / startHeight).coerceAtLeast(0.05f)
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = sx
                            scaleY = sy
                            translationX = lerp(startLeft, 0f, pose.geo)
                            translationY = lerp(startTop, 0f, pose.geo)
                            val rPx = pose.cornerRadiusDp * density
                            shape = if (rPx > 0.25f) {
                                CompensatedRoundedShape(rPx / sx, rPx / sy)
                            } else {
                                RectangleShape
                            }
                            clip = rPx > 0.25f
                            shadowElevation = elevPx
                            alpha = 1f
                        }
                    }
                    .drawBehind {
                        // Minimal non-empty draw command ensures HWUI always renders the RenderNode shadow outline
                        val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                        if (pose.elevationDp > 0.1f) {
                            drawRect(color = Color.Black, alpha = 0.004f)
                        }
                    }
            )
        }

        // Layer 3: Flat 2D Reader Content Layer (compensated circular rounded corners + inner page lighting)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                    if (hasValidFlipCoords) {
                        val curW = lerp(startWidth, rootWidth, pose.geo)
                        val curH = lerp(startHeight, rootHeight, pose.geo)
                        val sx = (curW / rootWidth).coerceAtLeast(0.05f)
                        val sy = (curH / rootHeight).coerceAtLeast(0.05f)
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = sx
                        scaleY = sy
                        translationX = lerp(startLeft, 0f, pose.geo)
                        translationY = lerp(startTop, 0f, pose.geo)
                        alpha = pose.readerRevealAlpha

                        val rPx = pose.cornerRadiusDp * density
                        if (rPx > 0.25f) {
                            shape = CompensatedRoundedShape(rPx / sx, rPx / sy)
                            clip = true
                        } else {
                            shape = RectangleShape
                            clip = false
                        }
                    } else {
                        // Graceful degradation if origin shelf item bounds are unavailable
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                        val s = lerp(0.92f, 1f, pose.geo)
                        scaleX = s
                        scaleY = s
                        translationX = 0f
                        translationY = 0f
                        alpha = pose.geo
                        val rPx = lerp(16f, 0f, pose.geo) * density
                        if (rPx > 0.25f) {
                            shape = CompensatedRoundedShape(rPx / s, rPx / s)
                            clip = true
                        } else {
                            shape = RectangleShape
                            clip = false
                        }
                    }
                }
                .drawWithContent {
                    drawContent()
                    if (hasValidFlipCoords) {
                        val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                        // Soft ambient shadow cast by hardcover onto pages while opening/closing
                        if (pose.pageShadowAlpha > 0.002f) {
                            drawRect(color = Color.Black, alpha = pose.pageShadowAlpha)
                        }
                        // Left spine crease gradient that softens as the book opens flat
                        if (pose.spineCreaseAlpha > 0.002f) {
                            val creaseW = size.width * 0.14f
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = pose.spineCreaseAlpha),
                                        Color.Transparent
                                    ),
                                    startX = 0f,
                                    endX = creaseW
                                ),
                                topLeft = Offset.Zero,
                                size = Size(creaseW, size.height)
                            )
                        }
                    }
                }
        ) {
            readerContent(request) {
                controller.closeBook(latestBoundsProvider)
            }
        }

        // Layer 4: Rigid 3D Hardcover Book Cover laid out at exact shelf dimensions for 1:1 visual continuity
        if (hasValidFlipCoords) {
            Box(
                modifier = Modifier
                    .size(startWidthDp, startHeightDp)
                    .graphicsLayer {
                        val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                        if (pose.coverAlpha <= 0.001f) {
                            alpha = 0f
                            clip = false
                        } else {
                            val curLeft = lerp(startLeft, 0f, pose.geo)
                            val curTop = lerp(startTop, 0f, pose.geo)
                            val curW = lerp(startWidth, rootWidth, pose.geo)
                            val curH = lerp(startHeight, rootHeight, pose.geo)
                            val sx = (curW / startWidth).coerceAtLeast(0.05f)
                            val sy = (curH / startHeight).coerceAtLeast(0.05f)

                            // Pivot at left spine vertical center; translate so scaled top-left locks onto (curLeft, curTop)
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            scaleX = sx
                            scaleY = sy
                            translationX = curLeft
                            translationY = curTop + (curH - startHeight) * 0.5f
                            cameraDistance = BookTransitionConfig.CAMERA_DISTANCE_MULTIPLIER * density
                            rotationY = pose.rotY
                            alpha = pose.coverAlpha

                            val rPx = pose.cornerRadiusDp * density
                            if (rPx > 0.25f) {
                                shape = CompensatedRoundedShape(rPx / sx, rPx / sy)
                                clip = true
                            } else {
                                shape = RectangleShape
                                clip = false
                            }
                        }
                    }
                    .drawWithContent {
                        drawContent()
                        val pose = evaluateBookPose(controller.progress.value, controller.isClosingChoreography)
                        if (pose.coverShadeAlpha > 0.002f) {
                            // Subtle directional shading as cover turns away from front light
                            drawRect(color = Color.Black, alpha = pose.coverShadeAlpha)
                            // Tactile spine hinge highlight along left edge
                            val hingeW = (2.5f * density).coerceAtMost(size.width * 0.06f)
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = pose.coverShadeAlpha * 0.55f),
                                        Color.Transparent
                                    ),
                                    startX = 0f,
                                    endX = hingeW
                                ),
                                topLeft = Offset.Zero,
                                size = Size(hingeW, size.height)
                            )
                        }
                    }
            ) {
                BookCoverCard(
                    title = request.book.title,
                    author = request.book.author,
                    coverUrl = request.book.coverUrl,
                    colorSeed = request.book.coverColorSeed,
                    wordCount = if (request.showCoverBadges) request.book.totalWordCount else 0L,
                    sourceBadge = sourceBadgeLabel(request.book.sourceType),
                    cornerRadius = 0.dp,
                    preserveAspectRatio = false,
                    showShadow = false,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Prevent stray taps inside the animating reader/bookshelf during the open/close flight
        // (System BackHandler remains active so closing mid-flight is always interruptible.)
        if (controller.isAnimating) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
            )
        }
    }
}
