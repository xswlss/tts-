package com.example.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale

@OptIn(ExperimentalSharedTransitionApi::class)
internal class PlayerSharedElements(
    private val scope: SharedTransitionScope,
    private val visibility: AnimatedVisibilityScope,
    private val originBookId: String?
) {
    private val motion = BoundsTransform { _, _ -> tween(280, easing = AppMotionSpec.STANDARD_EASING) }

    @Composable
    fun cover(modifier: Modifier, bookId: String): Modifier = with(scope) {
        if (bookId.isBlank() || bookId != originBookId || playerMotionScale() == 0f) return modifier
        modifier.sharedElement(
            rememberSharedContentState("player-cover" to bookId), visibility,
            boundsTransform = motion, zIndexInOverlay = 1f
        )
    }

    @Composable
    fun title(modifier: Modifier, bookId: String): Modifier = with(scope) {
        if (bookId.isBlank() || bookId != originBookId || playerMotionScale() == 0f) return modifier
        modifier.sharedBounds(
            rememberSharedContentState("player-title" to bookId), visibility,
            boundsTransform = motion, zIndexInOverlay = 2f
        )
    }
}

@Composable
internal fun playerMotionScale(): Float =
    rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
