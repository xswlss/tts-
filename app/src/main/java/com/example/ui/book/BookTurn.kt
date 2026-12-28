package com.example.ui.book

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs

internal const val BookTurnCameraDistance = 11f
internal const val BookTurnDuration = 640

private val OldFlightCurve = CubicBezierEasing(.32f, 0f, .16f, 1f)
private val OldHingeCurve = CubicBezierEasing(.38f, 0f, .14f, 1f)

internal data class BookTurnPose(val travel: Float, val rotationY: Float, val coverAlpha: Float)

internal fun bookTurnPose(progress: Float): BookTurnPose {
    val travel = OldFlightCurve.transform((progress / .94f).coerceIn(0f, 1f))
    val swing = OldHingeCurve.transform(((progress - .06f) / .78f).coerceIn(0f, 1f))
    val rotation = lerp(0f, -102f, swing)
    return BookTurnPose(travel, rotation, ((rotation + 91f) / 7f).coerceIn(0f, 1f))
}

internal enum class BookSwipe { Read, Listen }

internal fun bookSwipe(delta: Offset, threshold: Float, listenZone: Boolean): BookSwipe? = when {
    delta.x >= threshold && delta.x >= abs(delta.y) * 1.45f -> BookSwipe.Read
    listenZone && -delta.y >= threshold && -delta.y >= abs(delta.x) * 1.45f -> BookSwipe.Listen
    else -> null
}

/** Horizontal within the detail surface; upward from the toolbar or artwork; body scrolling keeps its vertical drag. */
internal fun Modifier.bookDetailSwipes(
    toolbarBottom: Float,
    coverZone: Rect?,
    enabled: Boolean,
    onSwipe: (BookSwipe) -> Unit,
): Modifier = composed {
    val latestCallback by rememberUpdatedState(onSwipe)
    val latestToolbarBottom by rememberUpdatedState(toolbarBottom)
    val latestCoverZone by rememberUpdatedState(coverZone)
    val density = LocalDensity.current
    val edge = with(density) { 24.dp.toPx() }
    val threshold = with(density) { 64.dp.toPx() }
    if (!enabled) {
        this
    } else {
        pointerInput(edge, threshold) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // Leave edge-started drags to Android's system Back gesture.
                if (first.position.x <= edge || first.position.x >= size.width - edge) return@awaitEachGesture
                val allowListen = first.position.y <= latestToolbarBottom || latestCoverZone?.contains(first.position) == true
                var direction: BookSwipe? = null
                while (true) {
                    val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                    val change = changes.firstOrNull { it.id == first.id } ?: break
                    if (change.isConsumed || changes.any { it.id != first.id && it.pressed }) break
                    val delta = change.position - first.position
                    if (!change.pressed) {
                        if (direction != null && bookSwipe(delta, threshold, allowListen) == direction) {
                            change.consume()
                            latestCallback(direction)
                        }
                        break
                    }
                    if (direction == null) {
                        direction = bookSwipe(delta, viewConfiguration.touchSlop, allowListen)
                        // Leave scroll and ambiguous diagonals to their existing child handlers.
                        if (direction == null && delta.getDistance() > viewConfiguration.touchSlop * 2) break
                    }
                    if (direction != null) change.consume()
                }
            }
        }
    }
}
