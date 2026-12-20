package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.example.data.local.BookEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Centralized tuning knobs for the 3D Hardcover Flip Shared-Element Transition.
 */
object BookTransitionConfig {
    /** Single-trip open/close animation duration in milliseconds (recommended 400..450ms). */
    const val DURATION_MS: Int = 420

    /** Expressive deceleration curve matching physical hardcover momentum. */
    val EASING: CubicBezierEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Strong perspective camera distance multiplier (applied as multiplier * density). */
    const val CAMERA_DISTANCE_MULTIPLIER: Float = 10f

    /** Maximum 3D hardcover Y-axis opening angle (negative swings right edge toward +Z and left). */
    const val MAX_ROTATION_Y: Float = -95f

    /** Start fading out cover backface linearly from this angle to prevent 1px sliver / mirror glitch. */
    const val BACKFACE_FADE_START_DEG: Float = -86f

    /** Completely hide cover at or past -90 degrees. */
    const val BACKFACE_FADE_END_DEG: Float = -90f

    /** Maximum opacity of the pure-black backdrop dim scrim over the stationary bookshelf. */
    const val MAX_SCRIM_ALPHA: Float = 0.6f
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
    /** Single progress driver: 0f = resting on bookshelf slot, 1f = fully opened fullscreen reader. */
    val progress = Animatable(0f)

    var activeRequest by mutableStateOf<BookTransitionRequest?>(null)
        private set

    var isAnimating by mutableStateOf(false)
        private set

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
                        durationMillis = BookTransitionConfig.DURATION_MS,
                        easing = BookTransitionConfig.EASING
                    )
                )
            } finally {
                isAnimating = false
            }
        }
    }

    /**
     * Smoothly reverses from whatever progress is currently active (supports mid-flight interruption)
     * back to the book's bookshelf slot. If slot bounds are no longer valid, falls back cleanly
     * to a centered fade-out collapse.
     */
    fun closeBook(latestBoundsProvider: (bookId: String) -> Rect? = { null }) {
        val current = activeRequest ?: return
        val refreshed = latestBoundsProvider(current.book.id)
            ?.takeIf { it.width > 1f && it.height > 1f }
            ?: current.originBoundsInRoot?.takeIf { it.width > 1f && it.height > 1f }

        if (refreshed != current.originBoundsInRoot) {
            activeRequest = current.copy(originBoundsInRoot = refreshed)
        }

        animationJob?.cancel()
        isAnimating = true
        animationJob = scope.launch {
            try {
                val currentProgress = progress.value.coerceIn(0f, 1f)
                val duration = (BookTransitionConfig.DURATION_MS * currentProgress)
                    .roundToInt()
                    .coerceIn(140, BookTransitionConfig.DURATION_MS)
                progress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = duration,
                        easing = BookTransitionConfig.EASING
                    )
                )
                activeRequest = null
            } finally {
                isAnimating = false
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
 * Layers 2, 3, and 4 of the 4-layer Hardcover 3D Flip Shared-Element Transition:
 * - Layer 1 (outside, beneath): Stationary Bookshelf layer
 * - Layer 2 (here, bottom): Full-screen dim scrim (0f -> 0.6f)
 * - Layer 3 & 4 (here, BookTransitionWrapper with clip = false):
 *     - Child A: Flat 2D Reader content (NO 3D rotation)
 *     - Child B: Rigid 3D Hardcover Book Cover rotating 0f -> -95f around left spine (0f, 0.5f)
 *
 * All per-frame transforms read [BookTransitionController.progress] exclusively inside
 * Draw-phase lambdas (drawBehind / graphicsLayer) for zero-recomposition 60/120fps motion.
 */
@Composable
fun BookTransitionOverlay(
    controller: BookTransitionController,
    rootBoundsInRoot: Rect?,
    latestBoundsProvider: (bookId: String) -> Rect?,
    readerContent: @Composable (request: BookTransitionRequest, onRequestClose: () -> Unit) -> Unit
) {
    val request = controller.activeRequest ?: return
    val density = LocalDensity.current.density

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("book_3d_transition_overlay")
    ) {
        // Layer 2: Pure-black Dim Scrim (Draw-phase only, zero recomposition)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val scrimAlpha = (controller.progress.value * BookTransitionConfig.MAX_SCRIM_ALPHA)
                        .coerceIn(0f, BookTransitionConfig.MAX_SCRIM_ALPHA)
                    if (scrimAlpha > 0.001f) {
                        drawRect(color = Color.Black, alpha = scrimAlpha)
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

        // Parent BookTransitionWrapper: handles FLIP translation + independent scaleX/scaleY from TransformOrigin(0f, 0f)
        // clip = false is mandatory so strong 3D cover perspective corners can extend beyond screen top/bottom cleanly.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = controller.progress.value.coerceIn(0f, 1f)
                    clip = false
                    if (hasValidFlipCoords) {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = lerp(startWidth / rootWidth, 1f, p)
                        scaleY = lerp(startHeight / rootHeight, 1f, p)
                        translationX = lerp(startLeft, 0f, p)
                        translationY = lerp(startTop, 0f, p)
                        alpha = 1f
                    } else {
                        // Graceful degradation if origin shelf item bounds are unavailable
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                        val s = lerp(0.90f, 1f, p)
                        scaleX = s
                        scaleY = s
                        translationX = 0f
                        translationY = 0f
                        alpha = p
                    }
                }
        ) {
            // Layer 3 (Child A): Flat 2D Reader Content Layer — NO 3D rotation
            Box(modifier = Modifier.fillMaxSize()) {
                readerContent(request) {
                    controller.closeBook(latestBoundsProvider)
                }
            }

            // Layer 4 (Child B): Hardcover 3D Book Cover Layer — ONLY layer with 3D rotation around left spine
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = controller.progress.value.coerceIn(0f, 1f)
                        clip = false
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        cameraDistance = BookTransitionConfig.CAMERA_DISTANCE_MULTIPLIER * density

                        val rotY = lerp(0f, BookTransitionConfig.MAX_ROTATION_Y, p)
                        rotationY = rotY

                        // Manual backface hiding: fade out linearly across -86°..-90°, completely hidden <= -90°
                        val fadeStart = BookTransitionConfig.BACKFACE_FADE_START_DEG
                        val fadeEnd = BookTransitionConfig.BACKFACE_FADE_END_DEG
                        alpha = when {
                            rotY <= fadeEnd -> 0f
                            rotY >= fadeStart -> 1f
                            else -> ((rotY - fadeEnd) / (fadeStart - fadeEnd)).coerceIn(0f, 1f)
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
