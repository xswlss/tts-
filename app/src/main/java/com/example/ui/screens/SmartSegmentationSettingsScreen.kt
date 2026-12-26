package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.EdgeChapterPlanner
import com.example.audio.cleanup.PauseStrength
import com.example.audio.cleanup.ProsodyStyle
import com.example.audio.cleanup.SegmentationEngineCompatibility
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.SpokenUtteranceSegment
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val DEFAULT_SEG_SAMPLE = listOf(
    "“等等……别走！”他说。此时时钟刚好指向12:30，温度计停在3.14度，系统提示v1.2.3更新完成。",
    "山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。山雨欲来风满楼。"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SmartSegmentationSettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val entrance = rememberSecondaryEntranceDriver()
    val config = prefs.smartSegmentationConfig

    var previewParagraphs by remember { mutableStateOf(DEFAULT_SEG_SAMPLE) }
    var useSample by remember { mutableStateOf(false) }
    var hasChapter by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(audioState.bookId, audioState.chapterIndex) {
        val (_, _, loadedParas) = viewModel.loadPreviewChapterForCleanup(
            preferredBookId = audioState.bookId.takeIf { it.isNotBlank() },
            preferredChapterIndex = audioState.chapterIndex.takeIf { audioState.bookId.isNotBlank() }
        )
        if (loadedParas.isNotEmpty()) {
            previewParagraphs = loadedParas
            hasChapter = true
            useSample = false
        } else {
            previewParagraphs = DEFAULT_SEG_SAMPLE
            hasChapter = false
            useSample = true
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopAudition()
        }
    }

    val pipeline = remember { SpeechTextPipeline() }
    val effectiveParas = if (useSample) DEFAULT_SEG_SAMPLE else previewParagraphs
    var previewSegments by remember { mutableStateOf<List<SpokenUtteranceSegment>>(emptyList()) }
    var chunkCount by remember { mutableStateOf(0) }
    var firstChunkChars by remember { mutableStateOf(0) }

    LaunchedEffect(
        effectiveParas,
        config,
        prefs.textCleanupConfig,
        prefs.pronunciationConfig,
        audioState.bookId
    ) {
        val (segs, chunks, firstChars) = withContext(Dispatchers.Default) {
            val evalCfg = if (config.enabled) config else config.copy(enabled = true)
            val prepared = pipeline.prepareChapter(
                rawTitle = audioState.chapterTitle.ifBlank { "预览章节" },
                rawParagraphs = effectiveParas.take(12),
                config = prefs.textCleanupConfig,
                bookId = audioState.bookId.ifBlank { "preview" },
                pronunciationConfig = prefs.pronunciationConfig,
                segmentationConfig = evalCfg
            )
            val allSegs = prepared.utteranceSegments
            val plan = EdgeChapterPlanner.buildPlanFromSegments(
                segments = allSegs,
                firstMaxChars = evalCfg.firstChunkMaxChars,
                secondMaxChars = evalCfg.secondChunkMaxChars,
                steadyMaxChars = evalCfg.steadyChunkMaxChars
            )
            Triple(allSegs.take(16), plan.size, plan.firstOrNull()?.charCount ?: 0)
        }
        previewSegments = segs
        chunkCount = chunks
        firstChunkChars = firstChars
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("智能断句与停顿") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("seg_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showResetConfirm = true },
                        modifier = Modifier.testTag("seg_reset_button")
                    ) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = "恢复默认")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Master Toggle & Engine Compatibility
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 1)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updateSmartSegmentationConfig(config.copy(enabled = !config.enabled))
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "启用智能断句与自然停顿",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = config.enabled,
                                onCheckedChange = {
                                    viewModel.updateSmartSegmentationConfig(config.copy(enabled = it))
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                                modifier = Modifier.testTag("switch_seg_master")
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = SegmentationEngineCompatibility.formatBadge(prefs.ttsEngineType),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            // 2. Pause & Prosody Controls
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "停顿强度",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PauseStrength.entries.forEach { strength ->
                                FilterChip(
                                    selected = config.pauseStrength == strength,
                                    onClick = {
                                        viewModel.updateSmartSegmentationConfig(config.copy(pauseStrength = strength))
                                    },
                                    label = { Text("${strength.label} (${strength.sentencePauseMs}ms)") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                        selectedLabelColor = TomatoRed
                                    )
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        Text(
                            text = "语气节奏",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ProsodyStyle.entries.forEach { style ->
                                FilterChip(
                                    selected = config.prosodyStyle == style,
                                    onClick = {
                                        viewModel.updateSmartSegmentationConfig(config.copy(prosodyStyle = style))
                                    },
                                    label = { Text(style.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                        selectedLabelColor = TomatoRed
                                    )
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updateSmartSegmentationConfig(
                                        config.copy(optimizeDialogueBreaks = !config.optimizeDialogueBreaks)
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "对白后独立断句",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = config.optimizeDialogueBreaks,
                                onCheckedChange = {
                                    viewModel.updateSmartSegmentationConfig(config.copy(optimizeDialogueBreaks = it))
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                            )
                        }
                    }
                }
            }

            // 3. Preview & Isolated Audition
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 3)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "断句预览",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (hasChapter) {
                                TextButton(onClick = { useSample = !useSample }) {
                                    Text(if (useSample) "切当前章" else "切示例")
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "预计分块 $chunkCount 块 · 首块 $firstChunkChars 字",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = TomatoRed,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }

                        previewSegments.forEachIndexed { idx, seg ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                        RoundedCornerShape(8.dp)
                                    )
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${idx + 1}. ${seg.text}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${seg.pauseAfterMs}ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TomatoRed
                                )
                            }
                        }

                        Button(
                            onClick = {
                                val sampleSegs = previewSegments.take(3)
                                if (sampleSegs.isNotEmpty()) {
                                    viewModel.auditionSegmentedText(sampleSegs)
                                } else {
                                    viewModel.auditionPronunciationText(DEFAULT_SEG_SAMPLE.first())
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("试听断句效果")
                        }
                    }
                }
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("恢复默认断句设置") },
            text = { Text("将关闭智能断句开关并还原默认停顿与节奏参数。") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.resetSmartSegmentationConfig()
                        showResetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("确定恢复")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}
