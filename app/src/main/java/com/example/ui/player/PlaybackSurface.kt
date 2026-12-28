package com.example.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.motion.FullPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.PreviewPose
import com.example.ui.motion.SurfaceMotion
import com.example.ui.motion.playbackAnchor
import com.example.ui.motion.surfaceMotionScale
import kotlin.math.roundToInt

internal val PlaybackDockHeight = 84.dp

/** One measured surface, with an independently draggable top edge. */
@Composable
internal fun PlaybackSurface(
    motion: SurfaceMotion,
    dockInset: Dp,
    content: @Composable (position: Float, onExpand: () -> Unit, handle: Modifier) -> Unit
) = PlaybackSurface(
    motion = motion,
    dockInsetProvider = { dockInset },
    content = content,
)

@Composable
internal fun PlaybackSurface(
    motion: SurfaceMotion,
    dockInsetProvider: () -> Dp,
    content: @Composable (position: Float, onExpand: () -> Unit, handle: Modifier) -> Unit
) {
    val reduced = surfaceMotionScale() == 0f
    val position = motion.position
    fun minimize() = motion.settle(MiniPose, reduced)

    BackHandler(enabled = position > 0.01f || motion.destination > MiniPose) { minimize() }

    val density = LocalDensity.current
    var containerHeightPx by remember { mutableIntStateOf(0) }
    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val drag = rememberDraggableState { delta ->
        val dockPx = with(density) { PlaybackDockHeight.toPx() }
        val maxH = containerHeightPx.toFloat().coerceAtLeast(dockPx + 1f)
        val safeDockPx = with(density) { dockInsetProvider().toPx() }
            .coerceIn(0f, (maxH - dockPx).coerceAtLeast(0f))
        val travel = (maxH - dockPx - safeDockPx).coerceAtLeast(1f)
        motion.dragBy(-delta / travel)
    }
    val inFlight = position != motion.destination
    val handle = remember(drag, motion, reduced, inFlight) {
        Modifier.draggable(
            state = drag,
            orientation = Orientation.Vertical,
            onDragStarted = { motion.stop() },
            startDragImmediately = inFlight,
            onDragStopped = { velocity -> motion.settle(playbackAnchor(motion.position, -velocity), reduced) }
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { if (containerHeightPx != it.height) containerHeightPx = it.height }
    ) {
        if (position > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind { drawRect(Color.Black.copy(alpha = motion.position * 0.32f)) }
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = ::minimize)
                    .clearAndSetSemantics {}
            )
        }

        val corner = 22.dp * (1f - position)
        val surfaceShape = if (corner <= 0.1.dp) RectangleShape else RoundedCornerShape(corner)
        Box(
            Modifier.layout { measurable, constraints ->
                val maxW = constraints.maxWidth
                val maxH = constraints.maxHeight
                val dockPx = PlaybackDockHeight.toPx()
                val safeDockPx = dockInsetProvider().toPx()
                    .coerceIn(0f, (maxH - dockPx).coerceAtLeast(0f))
                val pos = position
                val rawHeight = dockPx + (maxH - dockPx) * pos - safeDockPx * pos * (1f - pos)
                val targetH = rawHeight.roundToInt().coerceIn(1, maxH.coerceAtLeast(1))
                val horizPadPx = (8.dp.toPx() * (1f - pos)).roundToInt().coerceAtLeast(0)
                val bottomPadPx = (safeDockPx * (1f - pos)).roundToInt().coerceAtLeast(0)
                val targetW = (maxW - horizPadPx * 2).coerceAtLeast(1)
                val placeable = measurable.measure(Constraints.fixed(targetW, targetH))
                layout(maxW, maxH) {
                    placeable.placeRelative(
                        x = horizPadPx,
                        y = (maxH - targetH - bottomPadPx).coerceAtLeast(0),
                    )
                }
            }
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(surfaceShape)
                    .testTag("playback_surface")
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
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
}
