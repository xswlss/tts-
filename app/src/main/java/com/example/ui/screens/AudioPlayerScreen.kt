package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.audio.TtsPlaybackController
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import com.example.ui.components.AnimatedAudioWave
import com.example.ui.components.BookCoverCard
import com.example.ui.theme.CoverPalettePairs
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoOrange
import com.example.ui.theme.TomatoRed
import java.io.File
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioPlayerScreen(
    controller: TtsPlaybackController,
    onBack: () -> Unit,
    onViewOriginal: (bookId: String, chapterIndex: Int, paragraphIndex: Int) -> Unit
) {
    val state by controller.state.collectAsStateWithLifecycle()

    var showFollowAlongView by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTimerSheet by remember { mutableStateOf(false) }

    val followListState = rememberLazyListState()

    // Smoothly keep spoken paragraph centered in follow-along view
    LaunchedEffect(state.currentParagraphIndex, showFollowAlongView) {
        if (showFollowAlongView && state.paragraphs.isNotEmpty()) {
            val target = (state.currentParagraphIndex - 1).coerceAtLeast(0)
            followListState.animateScrollToItem(target)
        }
    }

    val palette = CoverPalettePairs[abs(state.coverColorSeed) % CoverPalettePairs.size]

    Box(modifier = Modifier.fillMaxSize()) {
        // Blurred Book Cover Backdrop
        val coverModel: Any? = remember(state.coverUrl) {
            when {
                state.coverUrl.isNullOrBlank() -> null
                state.coverUrl!!.startsWith("http") -> state.coverUrl
                else -> File(state.coverUrl!!).takeIf { it.exists() }
            }
        }
        if (coverModel != null) {
            AsyncImage(
                model = coverModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(28.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                palette.first.copy(alpha = 0.92f),
                                Color(0xFF1A1416),
                                Color(0xFF0E0D10)
                            )
                        )
                    )
            )
        }

        // Rich dark readability scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.56f),
                            Color.Black.copy(alpha = 0.68f),
                            Color(0xEE111114)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            // Top Bar + Cover / Follow-along Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("player_minimize_button")) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "收起听书页",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }

                // Segmented View Switcher
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.White.copy(alpha = 0.14f)
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        listOf(false to "封面", true to "正文跟读").forEach { (isFollow, label) ->
                            val selected = showFollowAlongView == isFollow
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (selected) TomatoRed else Color.Transparent)
                                    .clickable { showFollowAlongView = isFollow }
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .testTag(if (isFollow) "player_mode_lyrics" else "player_mode_cover")
                            ) {
                                Text(
                                    text = label,
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.width(48.dp))
            }

            Spacer(Modifier.height(10.dp))

            // Book & Chapter Heading
            Text(
                text = state.bookTitle.ifBlank { "AI 自由听书" },
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = state.chapterTitle.ifBlank { "第 ${state.chapterIndex + 1} 章" },
                color = Color.White.copy(alpha = 0.78f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            // Error / Quick Fallback Banner
            state.errorMessage?.let { err ->
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xCC3B1814),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = err,
                            color = Color(0xFFFFD5CC),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        if (state.engineType != TtsEngineType.SYSTEM_TTS) {
                            TextButton(
                                onClick = {
                                    controller.switchEngineAndReplay(TtsEngineType.SYSTEM_TTS)
                                }
                            ) {
                                Text("切回系统 TTS", color = TomatoOrange)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Center Content: Cover View vs Live Follow-Along Text View
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (!showFollowAlongView) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        BookCoverCard(
                            title = state.bookTitle,
                            author = state.bookAuthor,
                            coverUrl = state.coverUrl,
                            colorSeed = state.coverColorSeed,
                            cornerRadius = 14.dp,
                            modifier = Modifier.width(188.dp)
                        )
                        Spacer(Modifier.height(18.dp))

                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = Color.White.copy(alpha = 0.12f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AnimatedAudioWave(isPlaying = state.isPlaying, barColor = TomatoOrange)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${state.engineType.displayName} · ${state.voiceDisplayName}",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(Modifier.height(16.dp))

                        val activeLine = state.paragraphs.getOrNull(state.currentParagraphIndex).orEmpty()
                        if (activeLine.isNotBlank()) {
                            Text(
                                text = activeLine,
                                color = Color.White.copy(alpha = 0.9f),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 22.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { showFollowAlongView = true }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = followListState,
                        contentPadding = PaddingValues(vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(state.paragraphs) { index, para ->
                            val isSpeaking = index == state.currentParagraphIndex
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSpeaking) TomatoRed.copy(alpha = 0.24f) else Color.Transparent,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { controller.jumpToParagraph(index) }
                                    .testTag("follow_paragraph_$index")
                            ) {
                                Text(
                                    text = para,
                                    color = if (isSpeaking) Color.White else Color.White.copy(alpha = 0.56f),
                                    fontSize = if (isSpeaking) 18.sp else 15.5.sp,
                                    fontWeight = if (isSpeaking) FontWeight.SemiBold else FontWeight.Normal,
                                    lineHeight = 27.sp,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Paragraph Progress Indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "第 ${state.currentParagraphIndex + 1} / ${state.paragraphs.size.coerceAtLeast(1)} 段",
                    color = Color.White.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.labelSmall
                )
                Text(
                    text = "第 ${state.chapterIndex + 1} / ${state.totalChapters.coerceAtLeast(1)} 章",
                    color = Color.White.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.labelSmall
                )
            }
            if (state.paragraphs.size > 1) {
                Slider(
                    value = state.currentParagraphIndex.toFloat(),
                    onValueChange = { controller.jumpToParagraph(it.toInt()) },
                    valueRange = 0f..(state.paragraphs.lastIndex).toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = TomatoOrange,
                        activeTrackColor = TomatoRed,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                    )
                )
            }

            // Main Transport Controls: Prev Chapter, Prev Para, Play/Pause, Next Para, Next Chapter
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(
                    onClick = { controller.previousChapter() },
                    modifier = Modifier.testTag("player_prev_chapter")
                ) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "上一章", tint = Color.White, modifier = Modifier.size(30.dp))
                }
                IconButton(
                    onClick = { controller.stepParagraph(-1) },
                    modifier = Modifier.testTag("player_prev_paragraph")
                ) {
                    Icon(Icons.Filled.FastRewind, contentDescription = "快退一段", tint = Color.White, modifier = Modifier.size(28.dp))
                }

                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(TomatoGradientBrush)
                        .clickable { controller.togglePlayPause() }
                        .testTag("player_toggle_play"),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isBuffering) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(28.dp)
                        )
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (state.isPlaying) "暂停" else "播放",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                }

                IconButton(
                    onClick = { controller.stepParagraph(1) },
                    modifier = Modifier.testTag("player_next_paragraph")
                ) {
                    Icon(Icons.Filled.FastForward, contentDescription = "快进一段", tint = Color.White, modifier = Modifier.size(28.dp))
                }
                IconButton(
                    onClick = { controller.nextChapter() },
                    modifier = Modifier.testTag("player_next_chapter")
                ) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "下一章", tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }

            Spacer(Modifier.height(6.dp))

            // Quick Action Row: Voice, Speed, Sleep Timer, View Original
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                PlayerQuickTool(
                    icon = Icons.Filled.RecordVoiceOver,
                    label = "音色",
                    onClick = { showVoiceSheet = true },
                    testTag = "player_voice_button"
                )
                PlayerQuickTool(
                    icon = Icons.Filled.Speed,
                    label = String.format(Locale.US, "%.1fx", state.speechRate),
                    onClick = { showSpeedSheet = true },
                    testTag = "player_speed_button"
                )
                val timerLabel = when {
                    state.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER -> "播完本章"
                    state.sleepRemainingSeconds > 0 -> "${(state.sleepRemainingSeconds + 59) / 60}分"
                    else -> "定时"
                }
                PlayerQuickTool(
                    icon = Icons.Filled.Timer,
                    label = timerLabel,
                    active = state.sleepTimerMode != SleepTimerMode.OFF,
                    onClick = { showTimerSheet = true },
                    testTag = "player_timer_button"
                )
                PlayerQuickTool(
                    icon = Icons.AutoMirrored.Filled.MenuBook,
                    label = "查看原文",
                    onClick = {
                        if (state.bookId.isNotBlank()) {
                            onViewOriginal(state.bookId, state.chapterIndex, state.currentParagraphIndex)
                        }
                    },
                    testTag = "player_view_original_button"
                )
            }
        }
    }

    // Voice Picker Bottom Sheet
    if (showVoiceSheet) {
        ModalBottomSheet(onDismissRequest = { showVoiceSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("选择听书引擎与音色", style = MaterialTheme.typography.titleLarge)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TtsEngineType.entries.forEach { engine ->
                        FilterChip(
                            selected = state.engineType == engine,
                            onClick = { controller.switchEngineAndReplay(engine) },
                            label = {
                                Text(
                                    when (engine) {
                                        TtsEngineType.SYSTEM_TTS -> "系统 TTS"
                                        TtsEngineType.EDGE_TTS_PROXY -> "Edge 代理"
                                        TtsEngineType.AZURE_SPEECH -> "Azure"
                                    }
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = TomatoRed,
                                selectedLabelColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (state.engineType == TtsEngineType.SYSTEM_TTS) {
                    Text(
                        "Android 原生系统 TTS（支持系统内置语音及 TTS Server 插件）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(modifier = Modifier.height(260.dp)) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        controller.switchEngineAndReplay(TtsEngineType.SYSTEM_TTS, systemVoice = "")
                                        showVoiceSheet = false
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.voiceDisplayName == "系统默认语音",
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(selectedColor = TomatoRed)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("跟随系统默认中文语音")
                            }
                        }
                        itemsIndexed(state.availableSystemVoices) { _, voice ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        controller.switchEngineAndReplay(TtsEngineType.SYSTEM_TTS, systemVoice = voice.name)
                                        showVoiceSheet = false
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.voiceDisplayName == voice.displayName,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(selectedColor = TomatoRed)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(voice.displayName, style = MaterialTheme.typography.bodyMedium)
                                    Text(voice.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "精选微软 Neural 音色（自动开启 2~3 段零停顿预加载）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(modifier = Modifier.height(280.dp)) {
                        itemsIndexed(TtsVoicePresets.neuralVoices) { _, preset ->
                            val selected = state.voiceId == preset.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        controller.switchEngineAndReplay(state.engineType, neuralVoiceId = preset.id)
                                        showVoiceSheet = false
                                    }
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(selectedColor = TomatoRed)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("${preset.name}（${preset.gender}）", style = MaterialTheme.typography.titleSmall)
                                        if (preset.recommended) {
                                            Spacer(Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = TomatoRed
                                            ) {
                                                Text(
                                                    text = "主力推荐",
                                                    color = Color.White,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        preset.tomatoTag,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Speed Selector Bottom Sheet
    if (showSpeedSheet) {
        ModalBottomSheet(onDismissRequest = { showSpeedSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("倍速调节 (0.5x ~ 3.0x)", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = String.format(Locale.US, "%.1fx", state.speechRate),
                        style = MaterialTheme.typography.headlineSmall,
                        color = TomatoRed
                    )
                }
                Slider(
                    value = state.speechRate,
                    onValueChange = { controller.updateSpeechRate(it) },
                    valueRange = 0.5f..3.0f,
                    steps = 24,
                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    listOf(0.8f, 1.0f, 1.2f, 1.5f, 2.0f, 2.5f).forEach { speed ->
                        FilterChip(
                            selected = abs(state.speechRate - speed) < 0.05f,
                            onClick = { controller.updateSpeechRate(speed) },
                            label = { Text("${speed}x") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = TomatoRed,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }

    // Sleep Timer Bottom Sheet
    if (showTimerSheet) {
        ModalBottomSheet(onDismissRequest = { showTimerSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("定时关闭", style = MaterialTheme.typography.titleLarge)
                SleepTimerMode.entries.forEach { mode ->
                    val selected = state.sleepTimerMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                controller.setSleepTimer(mode)
                                showTimerSheet = false
                            }
                            .padding(vertical = 12.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) TomatoRed else MaterialTheme.colorScheme.onSurface
                        )
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = TomatoRed)
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

@Composable
private fun PlayerQuickTool(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    testTag: String
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) TomatoOrange else Color.White.copy(alpha = 0.88f),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            color = if (active) TomatoOrange else Color.White.copy(alpha = 0.82f),
            style = MaterialTheme.typography.labelSmall
        )
    }
}
