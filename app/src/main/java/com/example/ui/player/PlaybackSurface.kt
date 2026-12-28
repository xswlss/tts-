package com.example.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.motion.surfaceMotionScale
import com.example.ui.motion.FullPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.PreviewPose
import com.example.ui.motion.SurfaceMotion
import com.example.ui.motion.playbackAnchor

internal val PlaybackDockHeight = 84.dp

/** One measured surface, with an independently draggable top edge. */
@Composable
internal fun PlaybackSurface(
    motion: SurfaceMotion,
    dockInset: Dp,
    content: @Composable (position: Float, onExpand: () -> Unit, handle: Modifier) -> Unit
) {
    val reduced = surfaceMotionScale() == 0f
    val position = motion.position
    fun minimize() = motion.settle(MiniPose, reduced)

    BackHandler(enabled = position > 0.01f || motion.destination > MiniPose) { minimize() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val safeDock = dockInset.coerceIn(0.dp, (maxHeight - PlaybackDockHeight).coerceAtLeast(0.dp))
        val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val height = PlaybackDockHeight + (maxHeight - PlaybackDockHeight) * position -
            safeDock * position * (1f - position)
        val travel = with(LocalDensity.current) {
            (maxHeight - PlaybackDockHeight - safeDock).toPx().coerceAtLeast(1f)
        }
        val drag = rememberDraggableState { delta -> motion.dragBy(-delta / travel) }
        val handle = Modifier.draggable(
            state = drag,
            orientation = Orientation.Vertical,
            onDragStarted = { motion.stop() },
            startDragImmediately = motion.position != motion.destination,
            onDragStopped = { velocity -> motion.settle(playbackAnchor(motion.position, -velocity), reduced) }
        )

        if (position > 0.01f) {
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = position * 0.32f))
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = ::minimize)
                    .clearAndSetSemantics {}
            )
        }

        val corner = 22.dp * (1f - position)
        Box(
            Modifier.align(Alignment.BottomCenter)
                .padding(bottom = safeDock * (1f - position))
                .padding(horizontal = 8.dp * (1f - position))
                .fillMaxWidth()
                .height(height.coerceAtMost(maxHeight))
                .clip(RoundedCornerShape(corner))
                .testTag("playback_surface")
        ) {
            Box(
                Modifier.fillMaxSize()
                    .padding(top = statusInset * position, bottom = navInset * position)
            ) {
                content(
                    position,
                    {
                        val next = if (motion.destination >= PreviewPose) FullPose else PreviewPose
                        motion.settle(next, reduced)
                    },
                    handle
                )
            }
        }
    }
}
