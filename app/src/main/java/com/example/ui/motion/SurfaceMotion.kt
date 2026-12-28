package com.example.ui.motion

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.MotionDurationScale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import com.example.ui.components.AppMotionSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

internal const val MiniPose = 0f
internal const val PreviewPose = 0.52f
internal const val FullPose = 1f

internal fun playbackAnchor(position: Float, velocity: Float): Float {
    val anchors = listOf(MiniPose, PreviewPose, FullPose)
    return when {
        velocity > 650f -> anchors.firstOrNull { it > position + 0.025f } ?: FullPose
        velocity < -650f -> anchors.lastOrNull { it < position - 0.025f } ?: MiniPose
        else -> anchors.minBy { abs(it - position) }
    }
}

@Stable
internal class SurfaceMotion(private val scope: CoroutineScope, initial: Float = MiniPose) {
    var position by mutableFloatStateOf(initial)
        private set

    var destination by mutableFloatStateOf(initial)
        private set

    private var animation: Job? = null

    fun stop() {
        animation?.cancel()
        animation = null
        destination = position
    }

    fun dragBy(delta: Float) {
        if (animation != null) stop()
        position = (position + delta).coerceIn(0f, 1f)
    }

    fun settle(
        target: Float,
        immediate: Boolean = false,
        durationMillis: Int = 280,
        easing: Easing = AppMotionSpec.STANDARD_EASING,
    ) {
        animation?.cancel()
        destination = target
        if (immediate) {
            position = target
        } else {
            animation = scope.launch {
                animate(position, target, animationSpec = tween(durationMillis, easing = easing)) {
                    value, _ -> position = value
                }
            }
        }
    }
}

@Composable
internal fun surfaceMotionScale(): Float =
    rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
