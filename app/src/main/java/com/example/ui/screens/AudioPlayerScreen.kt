package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.AudioPlaybackMode
import com.example.audio.AudioPlaybackState
import com.example.data.local.CloudTtsModels
import com.example.audio.ChapterCraftAudioState
import com.example.audio.ChapterCraftInfo
import com.example.audio.TtsPlaybackController
import com.example.data.local.ChapterEntity
import com.example.data.local.EdgeTtsStylePreset
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import kotlin.math.roundToInt
import com.example.ui.components.AnimatedAudioWave
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.BookCoverCard
import com.example.ui.motion.surfaceMotionScale
import com.example.ui.symbols.MorphingIcon
import com.example.ui.symbols.MorphingSymbol
import com.example.ui.components.SlidingSegmentedControl
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberCoverAdaptiveTheme
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.theme.TomatoRed
import kotlinx.coroutines.launch
import java.util.Locale

private val PLAYER_MODE_ITEMS = listOf("封面", "跟读")
private val PLAYER_MODE_TEST_TAGS = listOf("player_mode_cover", "player_mode_lyrics")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun AudioPlayerScreen(
    controller: TtsPlaybackController,
    onCollapse: () -> Unit,
    position: Float = 1f,
    onExpand: (() -> Unit)? = null,
    dragHandle: Modifier = Modifier,
    onQuickSynthAudio: ((bookId: String, chapterIndex: Int) -> Unit)? = null,
    positionProvider: (() -> Float)? = null,
    compositionProbe: (() -> Unit)? = null,
    onViewOriginalText: (bookId: String, chapterIndex: Int, paragraphIndex: Int) -> Unit
) {
    if (compositionProbe != null) {
        androidx.compose.runtime.SideEffect(compositionProbe)
    }
    val state by controller.state.collectAsStateWithLifecycle()
    val adaptiveTheme = rememberCoverAdaptiveTheme(state.coverUrl, state.coverColorSeed)
    val motionScale = surfaceMotionScale()
    val coroutineScope = rememberCoroutineScope()
    val embedded = onExpand != null
    val latestPositionState = androidx.compose.runtime.rememberUpdatedState(position)
    val latestPositionProviderState = androidx.compose.runtime.rememberUpdatedState(positionProvider)
    val clampedPositionProvider: () -> Float = remember {
        { (latestPositionProviderState.value?.invoke() ?: latestPositionState.value).coerceIn(0f, 1f) }
    }
    val controlsHeightFraction: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.08f, 0.44f) }
        } else {
            { 1f }
        }
    }
    val controlsAlpha: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.14f, 0.38f) }
        } else {
            { 1f }
        }
    }
    val controlsInteractive by remember(embedded, clampedPositionProvider) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            !embedded || clampedPositionProvider() >= 0.36f
        }
    }

    val topBarHeightFraction: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.54f, 0.92f) }
        } else {
            { 1f }
        }
    }
    val topBarAlpha: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.64f, 0.92f) }
        } else {
            { 1f }
        }
    }
    val topBarInteractive by remember(embedded, clampedPositionProvider) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            !embedded || clampedPositionProvider() >= 0.84f
        }
    }

    val utilityHeightFraction: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.54f, 0.92f) }
        } else {
            { 1f }
        }
    }
    val utilityAlpha: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.64f, 0.92f) }
        } else {
            { 1f }
        }
    }
    val utilityInteractive by remember(embedded, clampedPositionProvider) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            !embedded || clampedPositionProvider() >= 0.84f
        }
    }

    val expandSlotFraction: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { 1f - playerSmoothRamp(clampedPositionProvider(), 0.62f, 0.96f) }
        } else {
            { 0f }
        }
    }
    val expandSlotAlpha: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { 1f - playerSmoothRamp(clampedPositionProvider(), 0.62f, 0.86f) }
        } else {
            { 0f }
        }
    }
    val expandInteractive by remember(embedded, clampedPositionProvider) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            embedded && clampedPositionProvider() < 0.66f
        }
    }

    val centerStageAlpha: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { playerSmoothRamp(clampedPositionProvider(), 0.66f, 0.94f) }
        } else {
            { 1f }
        }
    }
    val centerStageInteractive by remember(embedded, clampedPositionProvider) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            !embedded || clampedPositionProvider() >= 0.84f
        }
    }
    val showCenterStage by remember(centerStageAlpha) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            centerStageAlpha() > 0.001f
        }
    }
    val miniProgressAlpha: () -> Float = remember(embedded, clampedPositionProvider) {
        if (embedded) {
            { 1f - playerSmoothRamp(clampedPositionProvider(), 0.04f, 0.24f) }
        } else {
            { 0f }
        }
    }
    val showMiniProgress by remember(miniProgressAlpha) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            miniProgressAlpha() > 0.001f
        }
    }

    val isChapterAudio = state.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && state.audioDurationMs > 0L
    val duration = state.audioDurationMs.coerceAtLeast(1L).toFloat()
    val totalParas = state.paragraphs.size.coerceAtLeast(1)

    var showFollowAlongLyrics by rememberSaveable(state.bookId) { mutableStateOf(false) }
    val followScroll = key(state.bookId) { rememberSaveableStateHolder() }
    BackHandler(enabled = embedded && topBarInteractive && showFollowAlongLyrics) {
        showFollowAlongLyrics = false
    }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTimerSheet by remember { mutableStateOf(false) }
    var showChapterSheet by remember { mutableStateOf(false) }
    var bookChapters by remember(state.bookId) { mutableStateOf<List<ChapterEntity>>(emptyList()) }
    var chapterCraftInfo by remember(state.bookId, state.chapterIndex) { mutableStateOf(ChapterCraftInfo()) }
    var isCheckingCraftInfo by remember { mutableStateOf(false) }
    var isDownloadingCraftAudio by remember { mutableStateOf(false) }
    var craftActionError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(showChapterSheet, state.bookId) {
        if (showChapterSheet && state.bookId.isNotBlank()) {
            bookChapters = controller.getCurrentBookChapters()
        }
    }

    LaunchedEffect(showVoiceSheet, state.bookId, state.chapterIndex) {
        if (showVoiceSheet && state.bookId.isNotBlank()) {
            isCheckingCraftInfo = true
            craftActionError = null
            chapterCraftInfo = runCatching {
                controller.inspectCurrentChapterCraftInfo(refreshRemote = true)
            }.getOrDefault(ChapterCraftInfo())
            isCheckingCraftInfo = false
        }
    }

    val backgroundBrush = remember(adaptiveTheme.topColor, adaptiveTheme.midColor, adaptiveTheme.bottomColor) {
        Brush.verticalGradient(
            colors = listOf(
                adaptiveTheme.topColor,
                adaptiveTheme.midColor,
                adaptiveTheme.bottomColor
            )
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .then(if (embedded) Modifier else Modifier.statusBarsPadding().navigationBarsPadding())
            .padding(horizontal = if (embedded) 12.dp else 20.dp)
            .testTag("tomato_audio_player_screen")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Top Bar: smoothly expands into reserved height across 54%..92% with zero jump at 84%
            CollapsibleSlot(
                fraction = topBarHeightFraction,
                alpha = topBarAlpha,
                interactive = topBarInteractive,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { if (topBarInteractive) onCollapse() },
                        modifier = Modifier
                            .testTag("player_collapse_button")
                    ) {
                        DeferredExpandCollapseIcon(
                            active = true,
                            contentDescription = "收起播放器",
                            tint = Color.White,
                            reducedMotion = motionScale < 1f,
                            positionProvider = clampedPositionProvider
                        )
                    }

                    // Center Mode Switch Pill (Cover <-> Lyrics)
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        SlidingSegmentedControl(
                            items = PLAYER_MODE_ITEMS,
                            selectedIndex = if (showFollowAlongLyrics) 1 else 0,
                            onSelect = { if (topBarInteractive) showFollowAlongLyrics = (it == 1) },
                            height = 54.dp,
                            outerPadding = 3.dp,
                            cornerRadius = 18.dp,
                            containerColor = Color.White.copy(alpha = 0.14f),
                            indicatorColor = Color.White.copy(alpha = 0.28f),
                            selectedTextColor = Color.White,
                            unselectedTextColor = Color.White.copy(alpha = 0.68f),
                            itemTestTags = PLAYER_MODE_TEST_TAGS,
                            exposeTabSelection = true,
                            modifier = Modifier
                                .width(148.dp)
                        )
                    }

                    if (onQuickSynthAudio != null && state.bookId.isNotBlank() && !state.bookId.startsWith("builtin_")) {
                        IconButton(
                            onClick = { if (topBarInteractive) onQuickSynthAudio(state.bookId, state.chapterIndex) },
                            modifier = Modifier
                                .testTag("player_quick_synth_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = "压制本章喵音",
                                tint = MewcpBellGold,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            if (topBarInteractive) {
                                controller.stopAndDismiss()
                                onCollapse()
                            }
                        },
                        modifier = Modifier
                            .testTag("player_stop_dismiss_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "停止并关闭听书",
                            tint = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Column(Modifier.weight(1f).fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().then(dragHandle),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PlayerIdentity(
                        state = state,
                        lyrics = showFollowAlongLyrics,
                        expansion = clampedPositionProvider,
                        onExpand = onExpand.takeUnless { topBarInteractive },
                        modifier = Modifier.weight(1f)
                    )
                    PlaybackButton(state, motionScale) { controller.togglePlayPause() }
                    if (onExpand != null) {
                        HorizontalCollapsibleSlot(
                            fraction = expandSlotFraction,
                            alpha = expandSlotAlpha,
                            interactive = expandInteractive,
                        ) {
                            IconButton(
                                onClick = { if (expandInteractive) onExpand() },
                                modifier = Modifier.size(48.dp).testTag("playback_expand")
                            ) {
                                DeferredExpandCollapseIcon(
                                    active = false,
                                    contentDescription = "展开播放器",
                                    tint = Color.White,
                                    reducedMotion = motionScale < 1f,
                                    positionProvider = clampedPositionProvider
                                )
                            }
                        }
                    }
                }
                if (showCenterStage) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds()
                            .graphicsLayer { alpha = centerStageAlpha() }
                            .then(if (centerStageInteractive) Modifier else Modifier.clearAndSetSemantics {})
                    ) {
                        if (showFollowAlongLyrics) {
                            followScroll.SaveableStateProvider("follow") {
                                TomatoFollowAlongLyricsStage(
                                    state = state,
                                    accentColor = adaptiveTheme.accentColor,
                                    onJumpParagraph = { if (centerStageInteractive) controller.jumpToParagraph(it) },
                                    onBackToCover = { if (centerStageInteractive) showFollowAlongLyrics = false },
                                    reducedMotion = motionScale < 1f
                                )
                            }
                        } else {
                            TomatoCoverCenterStage(
                                state = state,
                                accentColor = adaptiveTheme.accentColor,
                                onOpenVoicePicker = { if (centerStageInteractive) showVoiceSheet = true },
                                onOpenLyrics = { if (centerStageInteractive) showFollowAlongLyrics = true },
                                reducedMotion = motionScale < 1f
                            )
                        }
                    }
                }
            }

            // Optional status banners smoothly expand with utility ramp so active banners never jump at 84%
            val hasAnyBanner = (state.multiVoiceActive && !state.activeSpeakerName.isNullOrBlank()) ||
                state.cloudAudioCleanupNotice != null ||
                state.errorMessage != null
            if (hasAnyBanner) {
                CollapsibleSlot(
                    fraction = utilityHeightFraction,
                    alpha = utilityAlpha,
                    interactive = utilityInteractive,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (state.multiVoiceActive && !state.activeSpeakerName.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("player_multivoice_speaker_badge")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "当前角色：${state.activeSpeakerName}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = { if (utilityInteractive) controller.switchToSingleVoice() }
                                    ) {
                                        Text("切回单音色", color = MewcpBellGold, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        state.cloudAudioCleanupNotice?.let { notice ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .border(1.dp, MewcpBellGold.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                    .testTag("player_cloud_cleanup_notice")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = notice,
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = { if (utilityInteractive) controller.switchToRealtimeCleanupPlayback() }
                                    ) {
                                        Text("切实时净化", color = MewcpBellGold, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        state.errorMessage?.let { err ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = TomatoRed.copy(alpha = 0.25f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .border(1.dp, TomatoRed.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = err,
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (state.engineType != TtsEngineType.SYSTEM_TTS) {
                                        TextButton(
                                            onClick = { if (utilityInteractive) controller.switchEngineAndReplay(TtsEngineType.SYSTEM_TTS) }
                                        ) {
                                            Text("切系统TTS", color = Color.White, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3 & 4. Progress Slider + Primary Transport Controls: smoothly expand across 8%..44% with zero jump at 32%
            var draggingAudioPosMs by remember(state.bookId, state.chapterIndex, state.playbackMode) { mutableStateOf<Float?>(null) }
            var previewParagraph by remember(state.bookId, state.chapterIndex, state.playbackMode, totalParas) { mutableStateOf<Int?>(null) }
            CollapsibleSlot(
                fraction = controlsHeightFraction,
                alpha = controlsAlpha,
                interactive = controlsInteractive,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (isChapterAudio) {
                        val maxMs = duration
                        val displayedPosMs = (draggingAudioPosMs ?: state.audioPositionMs.toFloat()).coerceIn(0f, maxMs)
                        Slider(
                            value = displayedPosMs,
                            enabled = controlsInteractive,
                            onValueChange = { if (controlsInteractive) draggingAudioPosMs = it },
                            onValueChangeFinished = {
                                val target = draggingAudioPosMs?.toLong()
                                draggingAudioPosMs = null
                                if (controlsInteractive && target != null) {
                                    controller.seekAudioPosition(target)
                                }
                            },
                            valueRange = 0f..maxMs,
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color.White,
                                inactiveTrackColor = Color.White.copy(alpha = 0.24f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("player_audio_time_slider")
                        )
                    } else {
                        Slider(
                            value = (previewParagraph ?: state.currentParagraphIndex).toFloat().coerceIn(0f, (totalParas - 1).toFloat()),
                            enabled = controlsInteractive && totalParas > 1,
                            onValueChange = { if (controlsInteractive) previewParagraph = it.roundToInt().coerceIn(0, totalParas - 1) },
                            onValueChangeFinished = {
                                if (controlsInteractive) previewParagraph?.let(controller::jumpToParagraph)
                                previewParagraph = null
                            },
                            valueRange = 0f..(totalParas - 1).coerceAtLeast(1).toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color.White,
                                inactiveTrackColor = Color.White.copy(alpha = 0.24f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("player_paragraph_slider")
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isChapterAudio) {
                                val shownMs = draggingAudioPosMs?.toLong() ?: state.audioPositionMs
                                "${formatDurationMs(shownMs)} / ${formatDurationMs(state.audioDurationMs)}"
                            } else {
                                "第 ${(previewParagraph ?: state.currentParagraphIndex) + 1} / $totalParas 段"
                            },
                            color = Color.White.copy(alpha = 0.72f),
                            style = MaterialTheme.typography.labelSmall
                        )
                        val chapterDisplay = if (state.totalChapters > 0) {
                            "第 ${state.chapterIndex + 1} / ${state.totalChapters} 章"
                        } else {
                            "第 ${state.chapterIndex + 1} 章"
                        }
                        Text(
                            text = chapterDisplay,
                            color = Color.White.copy(alpha = 0.72f),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { if (controlsInteractive) controller.previousChapter() },
                            modifier = Modifier
                                .testTag("player_prev_chapter")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipPrevious,
                                contentDescription = "上一章",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                if (controlsInteractive) {
                                    if (isChapterAudio) controller.stepAudioSeconds(-15)
                                    else controller.stepParagraph(-1)
                                }
                            },
                            modifier = Modifier
                                .testTag("player_prev_para")
                        ) {
                            if (isChapterAudio) {
                                Text("−15", color = Color.White, modifier = Modifier.clearAndSetSemantics {
                                    contentDescription = "后退 15 秒"
                                })
                            } else {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "回退一段", tint = Color.White)
                            }
                        }

                        IconButton(
                            onClick = {
                                if (controlsInteractive) {
                                    if (isChapterAudio) controller.stepAudioSeconds(15)
                                    else controller.stepParagraph(1)
                                }
                            },
                            modifier = Modifier
                                .testTag("player_next_para")
                        ) {
                            if (isChapterAudio) {
                                Text("+15", color = Color.White, modifier = Modifier.clearAndSetSemantics {
                                    contentDescription = "快进 15 秒"
                                })
                            } else {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "快进一段", tint = Color.White)
                            }
                        }

                        IconButton(
                            onClick = { if (controlsInteractive) controller.nextChapter() },
                            modifier = Modifier
                                .testTag("player_next_chapter")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipNext,
                                contentDescription = "下一章",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }

            // 5. Bottom 5-Action Utility Bar: smoothly expands across 54%..92% with zero jump at 84%
            CollapsibleSlot(
                fraction = utilityHeightFraction,
                alpha = utilityAlpha,
                interactive = utilityInteractive,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TomatoUtilityButton(
                        icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                        label = "目录",
                        highlighted = false,
                        accentColor = adaptiveTheme.accentColor,
                        onClick = { if (utilityInteractive) showChapterSheet = true },
                        testTag = "player_toc_button",
                    )
                    TomatoUtilityButton(
                        icon = Icons.Filled.Speed,
                        label = String.format(Locale.US, "%.1fx", state.speechRate),
                        highlighted = state.speechRate != 1.0f,
                        accentColor = adaptiveTheme.accentColor,
                        onClick = { if (utilityInteractive) showSpeedSheet = true },
                        testTag = "player_speed_button",
                    )
                    TomatoUtilityButton(
                        icon = Icons.Filled.RecordVoiceOver,
                        label = "音色",
                        highlighted = false,
                        accentColor = adaptiveTheme.accentColor,
                        onClick = { if (utilityInteractive) showVoiceSheet = true },
                        testTag = "player_voice_button",
                    )
                    val timerLabel = when {
                        state.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER -> "播完本章"
                        state.sleepRemainingSeconds > 0 -> {
                            val m = state.sleepRemainingSeconds / 60
                            val s = state.sleepRemainingSeconds % 60
                            String.format(Locale.US, "%02d:%02d", m, s)
                        }
                        else -> "定时"
                    }
                    TomatoUtilityButton(
                        icon = Icons.Filled.Bedtime,
                        label = timerLabel,
                        highlighted = state.sleepTimerMode != SleepTimerMode.OFF,
                        accentColor = adaptiveTheme.accentColor,
                        onClick = { if (utilityInteractive) showTimerSheet = true },
                        testTag = "player_timer_button",
                    )
                    TomatoUtilityButton(
                        icon = Icons.AutoMirrored.Filled.MenuBook,
                        label = "原文",
                        highlighted = false,
                        accentColor = adaptiveTheme.accentColor,
                        onClick = {
                            if (utilityInteractive && state.bookId.isNotBlank()) {
                                onViewOriginalText(state.bookId, state.chapterIndex, state.currentParagraphIndex)
                            }
                        },
                        testTag = "player_view_original_button",
                    )
                }
            }
        }

        // Mini-mode bottom hairline progress bar overlaid cleanly so fading it out never shifts Column layout
        if (showMiniProgress) {
            val fraction = if (isChapterAudio) state.audioPositionMs / duration
            else state.currentParagraphIndex.toFloat() / (totalParas - 1).coerceAtLeast(1)
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .height(3.dp)
                    .graphicsLayer { alpha = miniProgressAlpha() },
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.24f)
            )
        }
    }

    // Inline Chapter Directory Sheet (Jump chapters without leaving the player!)
    if (showChapterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showChapterSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            PlayerChapterListSheet(
                bookTitle = state.bookTitle,
                chapters = bookChapters,
                currentChapterIndex = state.chapterIndex,
                onSelectChapter = { idx ->
                    controller.jumpToChapter(idx)
                    showChapterSheet = false
                }
            )
        }
    }

    // Voice & Engine Picker Sheet
    if (showVoiceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showVoiceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            VoiceAndEnginePickerSheet(
                state = state,
                craftInfo = chapterCraftInfo,
                isCheckingCraftInfo = isCheckingCraftInfo,
                isDownloadingCraftAudio = isDownloadingCraftAudio,
                craftActionError = craftActionError,
                onRefreshCraftInfo = {
                    coroutineScope.launch {
                        isCheckingCraftInfo = true
                        craftActionError = null
                        chapterCraftInfo = runCatching {
                            controller.inspectCurrentChapterCraftInfo(refreshRemote = true)
                        }.getOrDefault(chapterCraftInfo)
                        isCheckingCraftInfo = false
                    }
                },
                onSwitchToCraftAudio = {
                    controller.switchToChapterCraftAudio { ok ->
                        if (ok) {
                            showVoiceSheet = false
                        } else {
                            craftActionError = "切换本章臻音失败，请尝试重新缓存喵~"
                        }
                    }
                },
                onDownloadCraftAudio = {
                    if (!isDownloadingCraftAudio) {
                        coroutineScope.launch {
                            isDownloadingCraftAudio = true
                            craftActionError = null
                            controller.downloadCurrentChapterCraftAudio()
                                .onSuccess { updated ->
                                    chapterCraftInfo = updated
                                }
                                .onFailure { err ->
                                    craftActionError = err.message ?: "缓存本章臻音失败喵~"
                                }
                            isDownloadingCraftAudio = false
                        }
                    }
                },
                onOpenCraftSynth = if (onQuickSynthAudio != null && state.bookId.isNotBlank()) {
                    {
                        showVoiceSheet = false
                        onQuickSynthAudio(state.bookId, state.chapterIndex)
                    }
                } else null,
                onSelectEngine = { controller.switchEngineAndReplay(it) },
                onSelectNeuralVoice = { voiceId ->
                    val targetEngine = if (state.engineType == TtsEngineType.SYSTEM_TTS) {
                        TtsEngineType.EDGE_TTS_PROXY
                    } else state.engineType
                    controller.switchEngineAndReplay(targetEngine, neuralVoiceId = voiceId)
                    showVoiceSheet = false
                },
                onSelectSystemVoice = { voiceName ->
                    controller.switchEngineAndReplay(TtsEngineType.SYSTEM_TTS, systemVoice = voiceName)
                    showVoiceSheet = false
                },
                onUpdateEdgeTuning = { style, intensity, ratePct, pitchHz, volPct ->
                    controller.updateEdgeVoiceTuning(
                        style = style,
                        styleIntensity = intensity,
                        ratePercent = ratePct,
                        pitchHz = pitchHz,
                        volumePercent = volPct,
                        replayNow = true
                    )
                },
                onResetEdgeTuning = {
                    controller.resetEdgeVoiceTuning(replayNow = true)
                }
            )
        }
    }

    // Playback Speed Sheet (Primary home for speed adjustment — auto-persisted!)
    if (showSpeedSheet) {
        ModalBottomSheet(onDismissRequest = { showSpeedSheet = false }) {
            SpeedAdjustSheet(
                currentRate = state.speechRate,
                onChangeRate = { controller.updateSpeechRate(it) },
                onDone = { showSpeedSheet = false }
            )
        }
    }

    // Sleep Timer Sheet
    if (showTimerSheet) {
        ModalBottomSheet(onDismissRequest = { showTimerSheet = false }) {
            SleepTimerSheet(
                currentMode = state.sleepTimerMode,
                onSelect = { mode ->
                    controller.setSleepTimer(mode)
                    showTimerSheet = false
                }
            )
        }
    }
}

@Composable
private fun PlaybackButton(state: AudioPlaybackState, motionScale: Float, onClick: () -> Unit) {
    IconButton(
        onClick,
        Modifier.size(48.dp).semantics {
            contentDescription = if (state.isPlaying) "暂停朗读" else "开始朗读"
            if (state.isBuffering) stateDescription = "正在缓冲"
        }.testTag("player_play_pause_button")
    ) {
        if (state.isBuffering && motionScale >= 1f) {
            CircularProgressIndicator(Modifier.size(23.dp).clearAndSetSemantics {}, color = Color.White, strokeWidth = 2.dp)
        } else {
            if (state.isBuffering) {
                Icon(Icons.Filled.HourglassEmpty, null, tint = Color.White)
            } else {
                MorphingIcon(MorphingSymbol.PLAY_PAUSE, state.isPlaying, null,
                    tint = Color.White, modifier = Modifier.size(28.dp), reducedMotion = motionScale < 1f)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayerIdentity(
    state: AudioPlaybackState,
    lyrics: Boolean,
    expansion: () -> Float,
    onExpand: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val fraction = animateFloatAsState(
        if (lyrics) 1f else 0f,
        tween(250, easing = AppMotionSpec.STANDARD_EASING),
        label = "player identity"
    )
    val allowMarquee = surfaceMotionScale() >= 1f
    Layout(
        modifier = modifier.fillMaxWidth().then(
            if (onExpand != null) Modifier.clickable(onClickLabel = "展开播放器", onClick = onExpand)
                .testTag("playback_open_player") else Modifier
        ),
        content = {
            BookCoverCard(
                state.bookTitle.ifBlank { "喵CP阅读" },
                state.bookAuthor,
                state.coverUrl,
                state.coverColorSeed,
                modifier = Modifier.testTag("player_book_artwork").clearAndSetSemantics {},
                showShadow = false,
                cornerRadius = 12.dp,
                preserveAspectRatio = false
            )
            Text(
                state.bookTitle.ifBlank { "未在播放" },
                modifier = Modifier.then(if (allowMarquee) Modifier.basicMarquee(initialDelayMillis = 1200) else Modifier)
                    .testTag("player_book_title"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    ) { children, constraints ->
        val progress = 1f - expansion() * (1f - fraction.value)
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val thumbnail = minOf(42.dp.roundToPx(), width, (height * 0.75f).roundToInt()).coerceAtLeast(1)
        val hero = minOf(
            184.dp.roundToPx(),
            width,
            ((height - minOf(height / 2, 138.dp.roundToPx())) * 0.66f).roundToInt()
        ).coerceAtLeast(thumbnail)
        val artWidth = lerp(hero, thumbnail, progress).coerceAtLeast(1)
        val artHeight = (artWidth / 0.75f).roundToInt().coerceAtMost(height).coerceAtLeast(1)
        val art = children[0].measure(Constraints.fixed(artWidth, artHeight))
        val compactX = thumbnail + 10.dp.roundToPx()
        val name = children[1].measure(
            Constraints(maxWidth = lerp(width, (width - compactX).coerceAtLeast(0), progress), maxHeight = height)
        )
        val heroTitleY = (hero / 0.75f).roundToInt() + 8.dp.roundToPx()
        val compactHeight = maxOf((thumbnail / 0.75f).roundToInt(), name.height)
        val headerHeight = lerp(heroTitleY + name.height + 4.dp.roundToPx(), compactHeight, progress).coerceIn(constraints.minHeight, height)
        layout(width, headerHeight) {
            art.placeRelative(lerp((width - hero) / 2, 0, progress), 0)
            name.placeRelative(
                lerp((width - name.width) / 2, compactX, progress),
                lerp(heroTitleY, (compactHeight - name.height) / 2, progress)
            )
        }
    }
}

private fun playerSmoothRamp(value: Float, start: Float, end: Float): Float =
    ((value - start) / (end - start)).coerceIn(0f, 1f)

@Composable
private fun CollapsibleSlot(
    fraction: () -> Float,
    alpha: () -> Float,
    interactive: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier
            .clipToBounds()
            .graphicsLayer { this.alpha = alpha().coerceIn(0f, 1f) }
            .then(if (interactive) Modifier else Modifier.clearAndSetSemantics {})
    ) { measurables, constraints ->
        val currentFraction = fraction()
        if (currentFraction <= 0.001f || measurables.isEmpty()) {
            layout(constraints.maxWidth, 0) {}
        } else {
            val loose = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
            val placeables = measurables.map { it.measure(loose) }
            val naturalHeight = placeables.maxOfOrNull { it.height } ?: 0
            val visibleHeight = (naturalHeight * currentFraction.coerceIn(0f, 1f))
                .roundToInt()
                .coerceIn(0, constraints.maxHeight)
            layout(constraints.maxWidth, visibleHeight) {
                placeables.forEach { it.placeRelative(0, 0) }
            }
        }
    }
}

@Composable
private fun HorizontalCollapsibleSlot(
    fraction: () -> Float,
    alpha: () -> Float,
    interactive: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier
            .clipToBounds()
            .graphicsLayer { this.alpha = alpha().coerceIn(0f, 1f) }
            .then(if (interactive) Modifier else Modifier.clearAndSetSemantics {})
    ) { measurables, constraints ->
        val currentFraction = fraction()
        if (currentFraction <= 0.001f || measurables.isEmpty()) {
            layout(0, 0) {}
        } else {
            val loose = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0)
            val placeables = measurables.map { it.measure(loose) }
            val naturalWidth = placeables.maxOfOrNull { it.width } ?: 0
            val naturalHeight = placeables.maxOfOrNull { it.height } ?: 0
            val visibleWidth = (naturalWidth * currentFraction.coerceIn(0f, 1f))
                .roundToInt()
                .coerceIn(0, constraints.maxWidth)
            layout(visibleWidth, naturalHeight.coerceAtMost(constraints.maxHeight)) {
                placeables.forEach { it.placeRelative(0, 0) }
            }
        }
    }
}

@Composable
private fun DeferredExpandCollapseIcon(
    active: Boolean,
    contentDescription: String?,
    tint: Color,
    reducedMotion: Boolean,
    positionProvider: () -> Float
) {
    MorphingIcon(
        symbol = MorphingSymbol.EXPAND_COLLAPSE,
        active = active,
        contentDescription = contentDescription,
        tint = tint,
        reducedMotion = reducedMotion,
        gestureProgress = positionProvider()
    )
}

@Composable
private fun TomatoCoverCenterStage(
    state: AudioPlaybackState,
    accentColor: Color,
    onOpenVoicePicker: () -> Unit,
    onOpenLyrics: () -> Unit,
    reducedMotion: Boolean
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = buildString {
                    if (state.bookAuthor.isNotBlank()) append("${state.bookAuthor} · ")
                    append(state.chapterTitle.ifBlank { "准备就绪" })
                },
                color = Color.White.copy(alpha = 0.72f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            Spacer(Modifier.height(10.dp))

            // Tomato Voice / Cloud Audio Source Pill with Live Waveform
            val pillLabel = if (state.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && state.activeSourceBadge.isNotBlank()) {
                state.activeSourceBadge
            } else if (state.activeSourceBadge.contains("兜底")) {
                state.activeSourceBadge
            } else {
                "${state.voiceDisplayName} ▾"
            }
            Surface(
                onClick = onOpenVoicePicker,
                shape = RoundedCornerShape(20.dp),
                color = if (state.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO) {
                    accentColor.copy(alpha = 0.24f)
                } else {
                    Color.White.copy(alpha = 0.14f)
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .pressScaleFeedback(enabled = !reducedMotion, pressedScale = 0.94f)
                    .testTag("player_voice_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.isPlaying && !reducedMotion) {
                        AnimatedAudioWave(
                            isPlaying = true,
                            barColor = accentColor,
                            modifier = Modifier.size(width = 18.dp, height = 14.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = pillLabel,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Tomato Live Subtitle Preview Box (Highlights exact spoken sentence with zero drift)
        val currentText = state.paragraphs.getOrNull(state.currentParagraphIndex)
            ?: "点击下方播放按钮，开启沉浸式 AI 听书之旅"
        val nextText = state.paragraphs.getOrNull(state.currentParagraphIndex + 1)
        val hasSubSpan = state.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO &&
            state.activeHighlightEnd > state.activeHighlightStart &&
            state.activeHighlightEnd <= currentText.length

        val displaySubtitle = if (hasSubSpan) {
            val hStart = state.activeHighlightStart.coerceIn(0, currentText.length)
            val hEnd = state.activeHighlightEnd.coerceIn(hStart, currentText.length)
            buildAnnotatedString {
                if (hStart > 0) {
                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.48f))) {
                        append(currentText.substring(0, hStart))
                    }
                }
                withStyle(
                    SpanStyle(
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        background = accentColor.copy(alpha = 0.28f)
                    )
                ) {
                    append(currentText.substring(hStart, hEnd))
                }
                if (hEnd < currentText.length) {
                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.52f))) {
                        append(currentText.substring(hEnd))
                    }
                }
            }
        } else {
            buildAnnotatedString {
                withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Medium)) {
                    append(currentText)
                }
            }
        }

        Surface(
            onClick = onOpenLyrics,
            shape = RoundedCornerShape(16.dp),
            color = Color.White.copy(alpha = 0.09f),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                .testTag("player_subtitle_preview_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 23.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                if (!nextText.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = nextText,
                        color = Color.White.copy(alpha = 0.45f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun TomatoFollowAlongLyricsStage(
    state: AudioPlaybackState,
    accentColor: Color,
    onJumpParagraph: (Int) -> Unit,
    onBackToCover: () -> Unit,
    reducedMotion: Boolean
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (state.currentParagraphIndex - 2).coerceIn(0, state.paragraphs.lastIndex.coerceAtLeast(0))
    )

    var lastAnchor by rememberSaveable { mutableStateOf<String?>(null) }
    val anchor = "${state.chapterIndex}:${state.currentParagraphIndex}:${state.paragraphs.size}"
    LaunchedEffect(anchor, reducedMotion) {
        if (state.paragraphs.isNotEmpty() && lastAnchor != anchor) {
            val target = (state.currentParagraphIndex - 2).coerceIn(0, state.paragraphs.lastIndex)
            if (reducedMotion) listState.scrollToItem(target) else listState.animateScrollToItem(target)
            lastAnchor = anchor
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.chapterTitle.ifBlank { "准备就绪" },
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO) {
                    Text(
                        text = if (state.isExactTimelineAligned) "精准对齐" else "语速对齐",
                        color = Color.White.copy(alpha = 0.62f),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            TextButton(onClick = onBackToCover) {
                Text("返回封面", color = accentColor)
            }
        }

        if (state.paragraphs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "暂无可跟读的正文段落",
                    color = Color.White.copy(alpha = 0.6f)
                )
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(state.paragraphs) { idx, para ->
                    val isCurrent = idx == state.currentParagraphIndex
                    val isFiltered = idx in state.filteredParagraphIndices
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isCurrent) Color.White.copy(alpha = 0.14f) else Color.Transparent
                            )
                            .clickable(enabled = !isFiltered) { onJumpParagraph(idx) }
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        if (isFiltered) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "已净化",
                                    color = MewcpBellGold.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = para,
                                    color = Color.White.copy(alpha = 0.30f),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else if (isCurrent &&
                            state.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO &&
                            state.activeHighlightEnd > state.activeHighlightStart &&
                            state.activeHighlightEnd <= para.length
                        ) {
                            val hStart = state.activeHighlightStart.coerceIn(0, para.length)
                            val hEnd = state.activeHighlightEnd.coerceIn(hStart, para.length)
                            val annotated = buildAnnotatedString {
                                if (hStart > 0) {
                                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.56f))) {
                                        append(para.substring(0, hStart))
                                    }
                                }
                                withStyle(
                                    SpanStyle(
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        background = accentColor.copy(alpha = 0.34f)
                                    )
                                ) {
                                    append(para.substring(hStart, hEnd))
                                }
                                if (hEnd < para.length) {
                                    withStyle(SpanStyle(color = Color.White.copy(alpha = 0.56f))) {
                                        append(para.substring(hEnd))
                                    }
                                }
                            }
                            Text(
                                text = annotated,
                                fontSize = 17.sp,
                                lineHeight = 28.sp
                            )
                        } else {
                            Text(
                                text = para,
                                color = if (isCurrent) Color.White else Color.White.copy(alpha = 0.5f),
                                fontSize = if (isCurrent) 17.sp else 15.sp,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                lineHeight = if (isCurrent) 27.sp else 24.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TomatoUtilityButton(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(testTag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) accentColor else Color.White.copy(alpha = 0.88f),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            color = if (highlighted) accentColor else Color.White.copy(alpha = 0.78f),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@Composable
private fun PlayerChapterListSheet(
    bookTitle: String,
    chapters: List<ChapterEntity>,
    currentChapterIndex: Int,
    onSelectChapter: (Int) -> Unit
) {
    var searchKeyword by remember { mutableStateOf("") }
    var reverseOrder by remember { mutableStateOf(false) }

    val filtered = remember(chapters, searchKeyword, reverseOrder) {
        val base = if (reverseOrder) chapters.reversed() else chapters
        val q = searchKeyword.trim()
        if (q.isEmpty()) base else base.filter { it.title.contains(q, ignoreCase = true) }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(chapters.size, reverseOrder, searchKeyword) {
        if (searchKeyword.isBlank() && filtered.isNotEmpty()) {
            val pos = filtered.indexOfFirst { it.chapterIndex == currentChapterIndex }
            if (pos >= 0) listState.scrollToItem((pos - 2).coerceAtLeast(0))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.72f)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "章节目录",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "$bookTitle · 共 ${chapters.size} 章",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { reverseOrder = !reverseOrder }) {
                Icon(
                    imageVector = Icons.Filled.SwapVert,
                    contentDescription = if (reverseOrder) "正序排列" else "倒序排列",
                    tint = TomatoRed
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        TextField(
            value = searchKeyword,
            onValueChange = { searchKeyword = it },
            placeholder = { Text("快速查找章节") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            singleLine = true,
            shape = RoundedCornerShape(22.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("未找到匹配章节", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f)
            ) {
                items(filtered, key = { it.chapterIndex }) { chapter ->
                    val isCurrent = chapter.chapterIndex == currentChapterIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                else Color.Transparent
                            )
                            .clickable { onSelectChapter(chapter.chapterIndex) }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = chapter.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            color = if (isCurrent) TomatoRed else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (chapter.lastAudioPositionMs >= 1_000L) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = "已听 ${formatDurationMs(chapter.lastAudioPositionMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        } else if (chapter.lastAudioParagraphIndex > 0) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = "已听 第${chapter.lastAudioParagraphIndex + 1}段",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (chapter.hasCloudAudio) {
                            Spacer(Modifier.width(8.dp))
                            val isQwen3Ch = CloudTtsModels.isQwen3(
                                chapter.audioTtsModel,
                                chapter.audioTtsModelLabel,
                                chapter.audioVoiceLabel
                            )
                            val modelShort = CloudTtsModels.shortBadge(
                                chapter.audioTtsModel,
                                chapter.audioTtsModelLabel,
                                chapter.audioVoiceLabel
                            )
                            val isLocalAudio = !chapter.audioLocalPath.isNullOrBlank()
                            val badgeColor = if (isQwen3Ch) Color(0xFF2E7D32) else TomatoRed
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = badgeColor.copy(alpha = 0.12f)
                            ) {
                                Text(
                                    text = if (isLocalAudio) "$modelShort · 已下" else modelShort,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = badgeColor,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (isCurrent) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "正在听",
                                style = MaterialTheme.typography.labelSmall,
                                color = TomatoRed,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedAdjustSheet(
    currentRate: Float,
    onChangeRate: (Float) -> Unit,
    onDone: () -> Unit
) {
    val presets = listOf(0.8f, 1.0f, 1.2f, 1.5f, 1.8f, 2.0f, 2.5f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("播放语速", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    text = "调整后会自动保存，下次听书直接沿用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = String.format(Locale.US, "%.1fx", currentRate),
                style = MaterialTheme.typography.headlineSmall,
                color = TomatoRed,
                fontWeight = FontWeight.ExtraBold
            )
        }

        Spacer(Modifier.height(14.dp))

        // Quick 1-tap Tomato speed chips
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            presets.forEach { preset ->
                val selected = kotlin.math.abs(currentRate - preset) < 0.05f
                FilterChip(
                    selected = selected,
                    onClick = { onChangeRate(preset) },
                    label = {
                        Text(
                            text = if (preset == 1.0f) "1.0x 原速" else String.format(Locale.US, "%.1fx", preset),
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = TomatoRed,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Fine stepper + slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { onChangeRate((currentRate - 0.1f).coerceAtLeast(0.5f)) },
                modifier = Modifier.height(48.dp)
            ) {
                Text("-0.1x")
            }
            Slider(
                value = currentRate,
                onValueChange = { onChangeRate(it) },
                valueRange = 0.5f..3.0f,
                colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { onChangeRate((currentRate + 0.1f).coerceAtMost(3.0f)) },
                modifier = Modifier.height(48.dp)
            ) {
                Text("+0.1x")
            }
        }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onDone,
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("完成")
        }
        Spacer(Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceAndEnginePickerSheet(
    state: AudioPlaybackState,
    craftInfo: ChapterCraftInfo,
    isCheckingCraftInfo: Boolean,
    isDownloadingCraftAudio: Boolean,
    craftActionError: String?,
    onRefreshCraftInfo: () -> Unit,
    onSwitchToCraftAudio: () -> Unit,
    onDownloadCraftAudio: () -> Unit,
    onOpenCraftSynth: (() -> Unit)?,
    onSelectEngine: (TtsEngineType) -> Unit,
    onSelectNeuralVoice: (String) -> Unit,
    onSelectSystemVoice: (String) -> Unit,
    onUpdateEdgeTuning: (style: String?, intensity: Float?, ratePct: Int?, pitchHz: Int?, volPct: Int?) -> Unit,
    onResetEdgeTuning: () -> Unit
) {
    val isCurrentlyPlayingCraft = state.isCraftChapterAudio
    var showCraftPanel by remember(state.bookId, state.chapterIndex, isCurrentlyPlayingCraft) {
        mutableStateOf(isCurrentlyPlayingCraft)
    }
    val visibleEngines = state.availableEngines.ifEmpty {
        listOf(TtsEngineType.EDGE_TTS_PROXY, TtsEngineType.SYSTEM_TTS)
    }
    val displayedEngine = if (state.engineType in visibleEngines) state.engineType else TtsEngineType.EDGE_TTS_PROXY

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Text("选择朗读引擎与音色", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            // Featured MewCP Pre-synthesized Studio Voice Chip
            FilterChip(
                selected = showCraftPanel,
                onClick = { showCraftPanel = true },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = "喵音精制",
                        fontWeight = if (showCraftPanel) FontWeight.Bold else FontWeight.Medium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MewcpWarmWood,
                    selectedLabelColor = Color.White,
                    selectedLeadingIconColor = MewcpBellGold
                ),
                modifier = Modifier.testTag("voice_engine_craft_audio_chip")
            )

            visibleEngines.forEach { engine ->
                val selected = !showCraftPanel && displayedEngine == engine
                FilterChip(
                    selected = selected,
                    onClick = {
                        showCraftPanel = false
                        onSelectEngine(engine)
                    },
                    label = {
                        Text(
                            when (engine) {
                                TtsEngineType.LOCAL_NEURAL_TTS -> "内置神经"
                                TtsEngineType.EDGE_TTS_PROXY -> "微软 Edge"
                                TtsEngineType.SYSTEM_TTS -> "系统 TTS"
                                TtsEngineType.AZURE_SPEECH -> "Azure 官方"
                                TtsEngineType.CUSTOM_HTTP -> "自定义接口"
                            }
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = TomatoRed,
                        selectedLabelColor = Color.White
                    ),
                    modifier = Modifier.testTag("voice_engine_${engine.name.lowercase()}_chip")
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        if (showCraftPanel) {
            CraftAudioChapterPanel(
                state = state,
                craftInfo = craftInfo,
                isChecking = isCheckingCraftInfo,
                isDownloading = isDownloadingCraftAudio,
                errorText = craftActionError,
                isCurrentlyPlayingCraft = isCurrentlyPlayingCraft,
                onRefresh = onRefreshCraftInfo,
                onSwitchToCraft = onSwitchToCraftAudio,
                onDownloadCraft = onDownloadCraftAudio,
                onOpenCraftSynth = onOpenCraftSynth
            )
            Spacer(Modifier.height(14.dp))
        } else if (displayedEngine == TtsEngineType.LOCAL_NEURAL_TTS) {
            val catalog = com.example.audio.localneural.LocalNeuralModelCatalog
            val model = catalog.modelById(state.localNeuralModelId)
            val selected = catalog.resolveSpeakerId(state.voiceId, model.id)
            Text("${model.displayName} · ${model.numSpeakers} 个音色",
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(if (state.multiVoiceActive) "多角色朗读使用书内角色表。切回单音色后使用下方选择。"
                else "选择后从当前段落朗读。可在听书设置中试听或切换模型。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val names = remember(model.id) {
                catalog.PRESETS.associate { catalog.resolveSpeakerId(it.id, model.id) to it.label.substringBefore(" ·") }
            }
            val listState = androidx.compose.foundation.lazy.rememberLazyListState(
                initialFirstVisibleItemIndex = selected.coerceAtLeast(0))
            LazyColumn(modifier = Modifier.height(260.dp), state = listState) {
                items(model.numSpeakers) { sid ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectNeuralVoice("local_sid_$sid") }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${names[sid] ?: "音色"}  #$sid", modifier = Modifier.weight(1f),
                            color = if (sid == selected) TomatoRed else MaterialTheme.colorScheme.onSurface)
                        if (sid == selected) Icon(Icons.Filled.Check, "当前音色", tint = TomatoRed)
                    }
                }
            }
        } else if (displayedEngine == TtsEngineType.SYSTEM_TTS) {
            Text(
                text = "已检测本机系统中文语音（若安装了第三方离线语音插件也会自动显示）：",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            if (state.availableSystemVoices.isEmpty()) {
                Text(
                    text = "当前使用系统默认语音引擎（开箱即用）",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.height(240.dp)) {
                    itemsIndexed(state.availableSystemVoices) { _, voice ->
                        val isSelected = state.voiceDisplayName == voice.displayName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectSystemVoice(voice.name) }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(voice.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    voice.locale,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(Icons.Filled.Check, contentDescription = "已选中", tint = TomatoRed)
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        } else if (displayedEngine == TtsEngineType.CUSTOM_HTTP) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "当前自定义接口：${state.voiceDisplayName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "支持 GPT-SoVITS、Fish-Speech、CosyVoice、OpenAI、MiniMax、ElevenLabs 及任意自建云端 HTTP TTS，可在「我的 → 听书引擎与音色」修改模板并试听。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        } else {
            val activeStyle = EdgeTtsStylePreset.fromName(state.edgeTtsStyle)
            var localIntensity by remember(state.edgeTtsStyleIntensity) { mutableStateOf(state.edgeTtsStyleIntensity) }
            var localRate by remember(state.edgeTtsRatePercent) { mutableStateOf(state.edgeTtsRatePercent.toFloat()) }
            var localPitch by remember(state.edgeTtsPitchHz) { mutableStateOf(state.edgeTtsPitchHz.toFloat()) }
            var localVolume by remember(state.edgeTtsVolumePercent) { mutableStateOf(state.edgeTtsVolumePercent.toFloat()) }
            val resolvedProsody = ResolvedEdgeProsody.resolve(
                styleName = activeStyle.name,
                styleIntensity = localIntensity,
                ratePercent = localRate.roundToInt(),
                pitchHz = localPitch.roundToInt(),
                volumePercent = localVolume.roundToInt()
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(430.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item(key = "edge_tuning_section") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "语气感情与声线微调",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${activeStyle.displayName} · 语速 ${resolvedProsody.rateAttr} · 音调 ${resolvedProsody.pitchAttr} · 音量 ${resolvedProsody.volumeAttr}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TomatoRed
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        localIntensity = 1.0f
                                        localRate = 0f
                                        localPitch = 0f
                                        localVolume = 0f
                                        onResetEdgeTuning()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("重置", color = TomatoRed, style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                EdgeTtsStylePreset.entries.forEach { preset ->
                                    val selected = activeStyle == preset
                                    FilterChip(
                                        selected = selected,
                                        onClick = { onUpdateEdgeTuning(preset.name, null, null, null, null) },
                                        label = { Text(preset.displayName, style = MaterialTheme.typography.labelMedium) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TomatoRed,
                                            selectedLabelColor = Color.White
                                        )
                                    )
                                }
                            }

                            if (activeStyle != EdgeTtsStylePreset.DEFAULT) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("强度", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(42.dp))
                                    Slider(
                                        value = localIntensity,
                                        onValueChange = { localIntensity = (it * 10f).roundToInt() / 10f },
                                        onValueChangeFinished = {
                                            onUpdateEdgeTuning(null, localIntensity, null, null, null)
                                        },
                                        valueRange = 0.5f..2.0f,
                                        colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.1fx", localIntensity),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(44.dp),
                                        textAlign = TextAlign.End
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("语速", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(42.dp))
                                Slider(
                                    value = localRate,
                                    onValueChange = { localRate = (it / 5f).roundToInt() * 5f },
                                    onValueChangeFinished = {
                                        onUpdateEdgeTuning(null, null, localRate.roundToInt(), null, null)
                                    },
                                    valueRange = -50f..100f,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier.weight(1f)
                                )
                                val rInt = localRate.roundToInt()
                                Text(
                                    text = "${if (rInt >= 0) "+" else ""}$rInt%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TomatoRed,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(44.dp),
                                    textAlign = TextAlign.End
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("音调", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(42.dp))
                                Slider(
                                    value = localPitch,
                                    onValueChange = { localPitch = (it / 2f).roundToInt() * 2f },
                                    onValueChangeFinished = {
                                        onUpdateEdgeTuning(null, null, null, localPitch.roundToInt(), null)
                                    },
                                    valueRange = -40f..40f,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier.weight(1f)
                                )
                                val pInt = localPitch.roundToInt()
                                Text(
                                    text = "${if (pInt >= 0) "+" else ""}${pInt}Hz",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TomatoRed,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(44.dp),
                                    textAlign = TextAlign.End
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("音量", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(42.dp))
                                Slider(
                                    value = localVolume,
                                    onValueChange = { localVolume = (it / 5f).roundToInt() * 5f },
                                    onValueChangeFinished = {
                                        onUpdateEdgeTuning(null, null, null, null, localVolume.roundToInt())
                                    },
                                    valueRange = -50f..50f,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier.weight(1f)
                                )
                                val vInt = localVolume.roundToInt()
                                Text(
                                    text = "${if (vInt >= 0) "+" else ""}$vInt%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TomatoRed,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(44.dp),
                                    textAlign = TextAlign.End
                                )
                            }
                        }
                    }
                }

                item(key = "neural_voice_header") {
                    Text(
                        text = if (displayedEngine == TtsEngineType.EDGE_TTS_PROXY) {
                            "内置微软 Edge 自然音色（支持直连与服务器极速中转）："
                        } else {
                            "微软 Azure 官方自然情感音色："
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                    )
                }

                itemsIndexed(TtsVoicePresets.neuralVoices) { _, preset ->
                    val isSelected = state.voiceId == preset.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                else Color.Transparent
                            )
                            .clickable { onSelectNeuralVoice(preset.id) }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(preset.name, style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    preset.gender,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (preset.recommended) {
                                    Spacer(Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = TomatoRed
                                    ) {
                                        Text(
                                            "主力推荐",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = preset.tomatoTag,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isSelected) {
                            Icon(Icons.Filled.Check, contentDescription = "已选中", tint = TomatoRed)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun CraftAudioChapterPanel(
    state: AudioPlaybackState,
    craftInfo: ChapterCraftInfo,
    isChecking: Boolean,
    isDownloading: Boolean,
    errorText: String?,
    isCurrentlyPlayingCraft: Boolean,
    onRefresh: () -> Unit,
    onSwitchToCraft: () -> Unit,
    onDownloadCraft: () -> Unit,
    onOpenCraftSynth: (() -> Unit)?
) {
    val chapterLabel = state.chapterTitle.ifBlank { "第 ${state.chapterIndex + 1} 章" }
    val statusBadgeText = when {
        isChecking -> "正在探查本章臻音..."
        craftInfo.state == ChapterCraftAudioState.READY_LOCAL -> "本机臻音已就绪"
        craftInfo.state == ChapterCraftAudioState.CLOUD_ONLY -> "云端已备 · 待缓存"
        else -> "本章尚未炼制"
    }
    val statusBadgeColor = when {
        isChecking -> MaterialTheme.colorScheme.onSurfaceVariant
        craftInfo.state == ChapterCraftAudioState.READY_LOCAL -> Color(0xFF2E7D32)
        craftInfo.state == ChapterCraftAudioState.CLOUD_ONLY -> MewcpBellGold
        else -> MewcpWarmWood
    }
    val statusIcon = when (craftInfo.state) {
        ChapterCraftAudioState.READY_LOCAL -> Icons.Filled.DownloadDone
        ChapterCraftAudioState.CLOUD_ONLY -> Icons.Filled.CloudDone
        ChapterCraftAudioState.NOT_CRAFTED -> Icons.Filled.AutoAwesome
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("craft_audio_chapter_panel")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MewcpWarmWood.copy(alpha = 0.14f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = statusBadgeColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = craftInfo.voiceLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = statusBadgeColor.copy(alpha = 0.15f)
                        ) {
                            Text(
                                text = statusBadgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusBadgeColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "当前章节：$chapterLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val resolvedModelLabel = craftInfo.ttsModelLabel.ifBlank {
                        CloudTtsModels.fullLabel(craftInfo.ttsModelId, null, craftInfo.voiceLabel)
                    }
                    val isQwen3Craft = CloudTtsModels.isQwen3(craftInfo.ttsModelId, resolvedModelLabel, craftInfo.voiceLabel)
                    val modelTint = if (isQwen3Craft) Color(0xFF2E7D32) else Color(0xFF3949AB)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (craftInfo.state == ChapterCraftAudioState.NOT_CRAFTED) "默认压制模型：" else "本章下载模型：",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = modelTint.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = resolvedModelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = modelTint,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !isChecking && !isDownloading,
                    modifier = Modifier.testTag("craft_audio_refresh_button")
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MewcpWarmWood
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "刷新本章臻音状态",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Text(
                text = when {
                    isChecking -> "正在核对本机与云端书阁的本章音轨状态，请稍候喵~"
                    craftInfo.state == ChapterCraftAudioState.READY_LOCAL && isCurrentlyPlayingCraft ->
                        "当前正以「喵音精制」母带音质伴读，拥有更自然的停顿、气口与逐句时间轴同步。"
                    craftInfo.state == ChapterCraftAudioState.READY_LOCAL ->
                        "本章「喵音精制」音轨已缓存在本机，随时可从当前段落无缝切换聆听。"
                    craftInfo.state == ChapterCraftAudioState.CLOUD_ONLY ->
                        "云端书阁已备好本章「喵音精制」母带音轨，缓存至本机后即可一键切换为精制音色。"
                    craftInfo.isLocalOnlyBook ->
                        "当前为本机导入或内置指南书籍，暂仅支持云端书架书籍发起云端喵音炼制。"
                    !craftInfo.isCloudApproved ->
                        "请先前往「云端连接」绑定并审批服务端后，即可为本章开启喵音精制。"
                    else ->
                        "本章尚未在云端炼制「喵音精制」母带音轨，点击下方即可一键加入炼制队列。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!errorText.isNullOrBlank()) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (!isChecking) {
                when (craftInfo.state) {
                    ChapterCraftAudioState.READY_LOCAL -> {
                        if (isCurrentlyPlayingCraft) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF2E7D32).copy(alpha = 0.14f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("craft_audio_active_badge")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = Color(0xFF2E7D32),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "正在聆听喵音精制",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF2E7D32)
                                    )
                                }
                            }
                        } else {
                            Button(
                                onClick = onSwitchToCraft,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("craft_audio_switch_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.GraphicEq,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "切换至喵音精制",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    ChapterCraftAudioState.CLOUD_ONLY -> {
                        Button(
                            onClick = onDownloadCraft,
                            enabled = !isDownloading,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MewcpBellGold,
                                contentColor = Color(0xFF1E2A3A)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("craft_audio_download_button")
                        ) {
                            if (isDownloading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF1E2A3A)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "正在缓存本章臻音...",
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.CloudDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "缓存本章臻音",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    ChapterCraftAudioState.NOT_CRAFTED -> {
                        val canLaunchCraft = !craftInfo.isLocalOnlyBook &&
                            craftInfo.isCloudApproved &&
                            onOpenCraftSynth != null
                        Button(
                            onClick = { onOpenCraftSynth?.invoke() },
                            enabled = canLaunchCraft,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("craft_audio_open_synth_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = when {
                                    craftInfo.isLocalOnlyBook -> "仅支持云端书架炼制"
                                    !craftInfo.isCloudApproved -> "请先完成云端审批"
                                    else -> "前往炼制本章"
                                },
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SleepTimerSheet(
    currentMode: SleepTimerMode,
    onSelect: (SleepTimerMode) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        Text("睡眠定时关闭", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        SleepTimerMode.entries.forEach { mode ->
            val selected = currentMode == mode
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        else Color.Transparent
                    )
                    .clickable { onSelect(mode) }
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) TomatoRed else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (selected) {
                    Icon(Icons.Filled.Check, contentDescription = "已选中", tint = TomatoRed)
                }
            }
            HorizontalDivider()
        }
        Spacer(Modifier.height(10.dp))
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
