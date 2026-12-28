package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.audio.AudioPlaybackState
import com.example.ui.theme.CoverPalettePairs

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FloatingAudioOrbOverlay(
    state: AudioPlaybackState,
    bottomReservedHeight: Dp,
    topSafePadding: Dp = 84.dp,
    onOpenPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    sharedElements: PlayerSharedElements? = null
) {
    if (!state.isActive) return
    val theme = rememberCoverAdaptiveTheme(state.coverUrl, state.coverColorSeed)
    val density = LocalDensity.current
    val allowMarquee = playerMotionScale() >= 1f
    var expanded by rememberSaveable { mutableStateOf(false) }
    var dockRight by rememberSaveable { mutableStateOf(true) }
    var savedY by rememberSaveable { mutableStateOf<Float?>(null) }

    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        val windowWidth = maxWidth
        val edge = minOf(12.dp, ((windowWidth - 58.dp) / 2).coerceAtLeast(0.dp))
        val capsuleWidth = minOf(324.dp, windowWidth - edge * 2)
        val stacked = capsuleWidth < 254.dp
        val panelHeight = if (stacked) 110.dp else 62.dp
        val motion = AppMotionSpec.STANDARD_EASING
        val width by animateDpAsState(if (expanded) capsuleWidth else minOf(58.dp, capsuleWidth), tween(250, easing = motion), label = "orb width")
        val height by animateDpAsState(if (expanded) panelHeight else 58.dp, tween(250, easing = motion), label = "orb height")
        val coverSize by animateDpAsState(if (expanded) 46.dp else 50.dp, tween(250, easing = motion), label = "orb cover")
        val minY = minOf(topSafePadding, (maxHeight - height).coerceAtLeast(0.dp))
        val maxY = (maxHeight - bottomReservedHeight - height - 12.dp).coerceAtLeast(minY)
        val rightX = (windowWidth - width - edge).coerceAtLeast(edge)
        val dockX = if (dockRight) rightX else edge
        val dockY = (savedY?.dp ?: maxY - 18.dp).coerceIn(minY, maxY)
        var dragX by remember { mutableStateOf<Dp?>(null) }
        var settle by remember { mutableStateOf<Pair<Dp, Animatable<Float, AnimationVector1D>>?>(null) }
        val settling = settle
        LaunchedEffect(settling) {
            if (settling != null) settling.second.animateTo(1f, tween(190, easing = motion))
        }
        val currentX by rememberUpdatedState {
            val x = dragX ?: settling?.let { dockX + (it.first - dockX) * (1f - it.second.value) } ?: dockX
            x.coerceIn(edge, rightX)
        }
        val dragBounds by rememberUpdatedState(DragBounds(width, rightX, dockY, minY, maxY))
        val capsuleReady = expanded && width >= capsuleWidth - 1.dp && height >= panelHeight - 1.dp
        val shape = RoundedCornerShape(30.dp)

        Box(
            Modifier
                .graphicsLayer {
                    translationX = currentX().toPx()
                    translationY = dockY.toPx()
                }
                .size(width, height)
                .pointerInput(windowWidth, edge, density) {
                    fun finishDrag() {
                        val x = dragX ?: return
                        dockRight = x + dragBounds.width / 2 >= windowWidth / 2
                        settle = x to Animatable(0f)
                        dragX = null
                    }
                    detectDragGestures(
                        onDragStart = {
                            dragX = currentX()
                            settle = null
                        },
                        onDragEnd = ::finishDrag,
                        onDragCancel = ::finishDrag
                    ) { change, delta ->
                        change.consume()
                        with(density) {
                            dragX = ((dragX ?: currentX()) + delta.x.toDp()).coerceIn(edge, dragBounds.right)
                            savedY = ((savedY?.dp ?: dragBounds.y) + delta.y.toDp())
                                .coerceIn(dragBounds.minY, dragBounds.maxY).value
                        }
                    }
                }
                .shadow(10.dp, shape)
                .clip(shape)
                .background(Brush.horizontalGradient(listOf(theme.topColor, theme.bottomColor)))
                .border(1.dp, theme.accentColor.copy(alpha = 0.7f), shape)
                .then(if (expanded) {
                    Modifier.testTag("floating_audio_orb_expanded")
                } else {
                    Modifier.clickable(role = Role.Button, onClickLabel = "展开悬浮听书") { expanded = true }
                        .semantics {
                            contentDescription = state.bookTitle.ifBlank { "听书悬浮球" }
                            stateDescription = when {
                                state.isBuffering -> "正在缓冲"
                                state.isPlaying -> "正在播放"
                                else -> "已暂停"
                            }
                        }
                        .testTag("floating_audio_orb")
                })
        ) {
            val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr

            @Composable
            fun OpenArea(modifier: Modifier) {
                Column(
                    modifier.heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = "打开完整播放器", onClick = onOpenPlayer)
                        .padding(start = if (ltr) 58.dp else 4.dp, end = if (ltr) 4.dp else 58.dp)
                        .testTag("floating_orb_open_player"),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        state.bookTitle.ifBlank { "正在听书" },
                        modifier = (sharedElements?.title(Modifier, state.bookId) ?: Modifier)
                            .then(if (allowMarquee) Modifier.basicMarquee(initialDelayMillis = 700) else Modifier)
                            .testTag("floating_orb_marquee_title"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        state.chapterTitle.ifBlank { "点此进入听书界面" },
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            @Composable
            fun Actions() {
                val label = if (state.isPlaying) "暂停听书" else "继续听书"
                IconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(48.dp).semantics {
                        contentDescription = label
                        if (state.isBuffering) stateDescription = "正在缓冲"
                    }.testTag("floating_orb_play_pause")
                ) {
                    Icon(when {
                        state.isBuffering -> Icons.Filled.HourglassEmpty
                        state.isPlaying -> Icons.Filled.Pause
                        else -> Icons.Filled.PlayArrow
                    }, null, tint = Color.White)
                }
                IconButton({ expanded = false }, Modifier.size(48.dp).testTag("floating_orb_collapse")) {
                    val arrow = if (dockRight == ltr) Icons.AutoMirrored.Filled.KeyboardArrowRight
                        else Icons.AutoMirrored.Filled.KeyboardArrowLeft
                    Icon(arrow, "收起悬浮球", tint = Color.White)
                }
                IconButton(
                    {
                        expanded = false
                        onClose()
                    },
                    Modifier.size(48.dp).testTag("floating_orb_close")
                ) {
                    Icon(Icons.Filled.Close, "关闭听书", tint = Color.White)
                }
            }

            if (capsuleReady) {
                if (stacked) {
                    OpenArea(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = 7.dp))
                    Row(Modifier.align(Alignment.BottomCenter)) { Actions() }
                } else {
                    Row(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ltr) {
                            OpenArea(Modifier.weight(1f))
                            Actions()
                        } else {
                            Actions()
                            OpenArea(Modifier.weight(1f))
                        }
                    }
                }
            }

            Box(
                Modifier.align(AbsoluteAlignment.TopLeft).size(58.dp, minOf(height, 62.dp)),
                contentAlignment = Alignment.Center
            ) {
                OrbCoverThumbnail(
                    state.bookTitle, state.coverUrl, state.coverColorSeed, coverSize,
                    (sharedElements?.cover(Modifier, state.bookId) ?: Modifier)
                        .testTag("floating_orb_artwork").clearAndSetSemantics {}
                )
                if (!expanded) {
                    Icon(
                        if (state.isPlaying) Icons.Filled.GraphicEq else Icons.Filled.PlayArrow,
                        null, tint = Color.White,
                        modifier = Modifier.size(24.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp)
                    )
                }
            }
        }
    }
}

private data class DragBounds(val width: Dp, val right: Dp, val y: Dp, val minY: Dp, val maxY: Dp)

@Composable
private fun OrbCoverThumbnail(
    title: String,
    coverUrl: String?,
    colorSeed: Int,
    size: Dp,
    modifier: Modifier = Modifier
) {
    val palette = CoverPalettePairs[colorSeed.mod(CoverPalettePairs.size)]
    val bgBrush = remember(palette.first, palette.second) {
        Brush.linearGradient(listOf(palette.first, palette.second))
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bgBrush),
        contentAlignment = Alignment.Center
    ) {
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Crisp typographic book cover preview inside the orb
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(4.dp)
            ) {
                Text(
                    text = title.trim().take(2).ifBlank { "听" },
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = if (size >= 48.dp) 14.sp else 12.sp,
                    maxLines = 1
                )
            }
        }
    }
}
