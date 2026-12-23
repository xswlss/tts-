package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.audio.AudioPlaybackState
import com.example.ui.theme.CoverPalettePairs
import com.example.ui.theme.TomatoRed
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Tomato Novel-style draggable floating audiobook orb:
 * - Collapsed: 58.dp circular orb displaying the book's cover preview with live playback ring.
 *   Draggable anywhere vertically/horizontally and snaps smoothly to the nearest screen edge.
 * - Expanded: Frosted cover-tinted capsule with a marquee-scrolling full novel title (`basicMarquee`),
 *   chapter subtitle, play/pause toggle, collapse handle, and close button.
 *   Tapping the expanded novel title or cover directly opens the full AudioPlayerScreen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingAudioOrbOverlay(
    state: AudioPlaybackState,
    bottomReservedHeight: Dp,
    topSafePadding: Dp = 84.dp,
    onOpenPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.isActive) return

    val adaptiveTheme = rememberCoverAdaptiveTheme(state.coverUrl, state.coverColorSeed)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var isExpanded by remember { mutableStateOf(false) }
    var dockedRight by remember { mutableStateOf(true) }

    // Only tick infinite animations while actively playing (0 wakeups & 0 recompositions when paused)
    val spinAngleState = if (state.isPlaying) {
        val infiniteTransition = rememberInfiniteTransition(label = "orbSpin")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 12_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "discRotation"
        )
    } else {
        null
    }
    val pulseAlphaState = if (state.isPlaying) {
        val infiniteTransition = rememberInfiniteTransition(label = "orbPulse")
        infiniteTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_100),
                repeatMode = RepeatMode.Reverse
            ),
            label = "ringPulse"
        )
    } else {
        null
    }
    val rotationProvider: () -> Float = remember(spinAngleState) {
        { spinAngleState?.value ?: 0f }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerWidthPx = with(density) { maxWidth.toPx() }
        val containerHeightPx = with(density) { maxHeight.toPx() }
        val edgeMarginPx = with(density) { 12.dp.toPx() }
        val orbSizeDp = 58.dp
        val orbSizePx = with(density) { orbSizeDp.toPx() }
        val expandedWidthDp = (maxWidth - 24.dp).coerceAtMost(324.dp)
        val expandedWidthPx = with(density) { expandedWidthDp.toPx() }
        val expandedHeightPx = with(density) { 62.dp.toPx() }

        val minY = with(density) { topSafePadding.toPx() }
        val maxY = (containerHeightPx - with(density) { bottomReservedHeight.toPx() } - expandedHeightPx - edgeMarginPx)
            .coerceAtLeast(minY)

        val defaultX = (containerWidthPx - orbSizePx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val defaultY = (maxY - with(density) { 18.dp.toPx() }).coerceIn(minY, maxY)

        val offsetX = remember { Animatable(defaultX) }
        val offsetY = remember { Animatable(defaultY) }
        var initialized by remember { mutableStateOf(false) }

        LaunchedEffect(containerWidthPx, containerHeightPx, isExpanded, dockedRight) {
            val activeWidth = if (isExpanded) expandedWidthPx else orbSizePx
            val targetX = if (dockedRight) {
                (containerWidthPx - activeWidth - edgeMarginPx).coerceAtLeast(edgeMarginPx)
            } else {
                edgeMarginPx
            }
            val clampedY = offsetY.value.coerceIn(minY, maxY)
            if (!initialized) {
                initialized = true
                offsetX.snapTo(targetX)
                offsetY.snapTo(defaultY)
            } else {
                launch {
                    offsetX.animateTo(
                        targetX,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.82f)
                    )
                }
                if (clampedY != offsetY.value) {
                    launch { offsetY.animateTo(clampedY) }
                }
            }
        }

        val capsuleBrush = remember(adaptiveTheme.topColor, adaptiveTheme.bottomColor) {
            Brush.horizontalGradient(
                listOf(
                    adaptiveTheme.topColor.copy(alpha = 0.96f),
                    adaptiveTheme.bottomColor.copy(alpha = 0.96f)
                )
            )
        }
        val ringBrush = remember(adaptiveTheme.accentColor) {
            Brush.sweepGradient(listOf(TomatoRed, adaptiveTheme.accentColor, TomatoRed))
        }

        Box(
            modifier = Modifier
                .graphicsLayer {
                    translationX = offsetX.value
                    translationY = offsetY.value
                }
                .pointerInput(isExpanded, containerWidthPx, minY, maxY) {
                    detectDragGestures(
                        onDragEnd = {
                            val activeW = if (isExpanded) expandedWidthPx else orbSizePx
                            val centerX = offsetX.value + activeW / 2f
                            val snapRight = centerX >= containerWidthPx / 2f
                            dockedRight = snapRight
                            val targetX = if (snapRight) {
                                (containerWidthPx - activeW - edgeMarginPx).coerceAtLeast(edgeMarginPx)
                            } else {
                                edgeMarginPx
                            }
                            scope.launch {
                                offsetX.animateTo(
                                    targetX,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.8f)
                                )
                            }
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        val activeW = if (isExpanded) expandedWidthPx else orbSizePx
                        val nextX = (offsetX.value + dragAmount.x)
                            .coerceIn(edgeMarginPx, (containerWidthPx - activeW - edgeMarginPx).coerceAtLeast(edgeMarginPx))
                        val nextY = (offsetY.value + dragAmount.y).coerceIn(minY, maxY)
                        scope.launch {
                            offsetX.snapTo(nextX)
                            offsetY.snapTo(nextY)
                        }
                    }
                }
        ) {
            AnimatedContent(
                targetState = isExpanded,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(initialScale = 0.9f, animationSpec = tween(200))) togetherWith
                        (fadeOut(tween(140)) + scaleOut(targetScale = 0.9f, animationSpec = tween(150)))
                },
                label = "floatingAudioOrbState"
            ) { expanded ->
                if (!expanded) {
                    // Collapsed Circular Tomato Orb with Cover Preview (Draw-phase pulsing ring)
                    Box(
                        modifier = Modifier
                            .size(orbSizeDp)
                            .pressScaleFeedback(pressedScale = 0.92f)
                            .shadow(elevation = 10.dp, shape = CircleShape)
                            .clip(CircleShape)
                            .background(adaptiveTheme.bottomColor)
                            .drawWithContent {
                                drawContent()
                                val ringAlpha = pulseAlphaState?.value ?: 0.7f
                                val strokePx = 2.5.dp.toPx()
                                drawCircle(
                                    brush = ringBrush,
                                    radius = (size.minDimension - strokePx) * 0.5f,
                                    alpha = ringAlpha,
                                    style = Stroke(width = strokePx)
                                )
                            }
                            .clickable { isExpanded = true }
                            .testTag("floating_audio_orb"),
                        contentAlignment = Alignment.Center
                    ) {
                        OrbCoverThumbnail(
                            title = state.bookTitle,
                            coverUrl = state.coverUrl,
                            colorSeed = state.coverColorSeed,
                            size = 50.dp,
                            rotationProvider = rotationProvider
                        )

                        // Subtle center vinyl spindle & live wave badge
                        if (state.isPlaying) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 4.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.58f))
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                            ) {
                                AnimatedAudioWave(
                                    isPlaying = true,
                                    barColor = Color.White,
                                    modifier = Modifier.size(width = 18.dp, height = 11.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.55f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "展开听书悬浮球",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                } else {
                    // Expanded Tomato Capsule with Marquee Full Book Title
                    Surface(
                        shape = RoundedCornerShape(31.dp),
                        color = Color.Transparent,
                        shadowElevation = 12.dp,
                        modifier = Modifier
                            .width(expandedWidthDp)
                            .clip(RoundedCornerShape(31.dp))
                            .background(capsuleBrush)
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(31.dp)
                            )
                            .testTag("floating_audio_orb_expanded")
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Cover + Marquee Title area -> Tap opens full Audiobook Player!
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(24.dp))
                                    .clickable {
                                        isExpanded = false
                                        onOpenPlayer()
                                    }
                                    .padding(end = 6.dp)
                                    .testTag("floating_orb_open_player"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .border(1.5.dp, Color.White.copy(alpha = 0.4f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    OrbCoverThumbnail(
                                        title = state.bookTitle,
                                        coverUrl = state.coverUrl,
                                        colorSeed = state.coverColorSeed,
                                        size = 44.dp,
                                        rotationProvider = rotationProvider
                                    )
                                }

                                Spacer(Modifier.width(10.dp))

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = state.bookTitle.ifBlank { "正在听书" },
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .basicMarquee(
                                                iterations = Int.MAX_VALUE,
                                                initialDelayMillis = 400,
                                                velocity = 34.dp
                                            )
                                            .testTag("floating_orb_marquee_title")
                                    )
                                    Text(
                                        text = state.chapterTitle.ifBlank { "点此进入听书界面" },
                                        color = Color.White.copy(alpha = 0.72f),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Play / Pause
                            IconButton(
                                onClick = onTogglePlayPause,
                                modifier = Modifier
                                    .pressScaleFeedback(pressedScale = 0.88f)
                                    .testTag("floating_orb_play_pause")
                            ) {
                                if (state.isBuffering) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = if (state.isPlaying) "暂停听书" else "继续听书",
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }

                            // Collapse back to circular orb
                            IconButton(
                                onClick = { isExpanded = false },
                                modifier = Modifier
                                    .pressScaleFeedback(pressedScale = 0.88f)
                                    .testTag("floating_orb_collapse")
                            ) {
                                Icon(
                                    imageVector = if (dockedRight) {
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight
                                    } else {
                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft
                                    },
                                    contentDescription = "收起悬浮球",
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            // Close & stop playback
                            IconButton(
                                onClick = {
                                    isExpanded = false
                                    onClose()
                                },
                                modifier = Modifier
                                    .pressScaleFeedback(pressedScale = 0.88f)
                                    .testTag("floating_orb_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "关闭听书",
                                    tint = Color.White.copy(alpha = 0.75f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrbCoverThumbnail(
    title: String,
    coverUrl: String?,
    colorSeed: Int,
    size: Dp,
    rotationProvider: () -> Float
) {
    val palette = CoverPalettePairs[abs(colorSeed) % CoverPalettePairs.size]
    val bgBrush = remember(palette.first, palette.second) {
        Brush.linearGradient(listOf(palette.first, palette.second))
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .graphicsLayer { rotationZ = rotationProvider() }
            .background(bgBrush),
        contentAlignment = Alignment.Center
    ) {
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = title,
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
