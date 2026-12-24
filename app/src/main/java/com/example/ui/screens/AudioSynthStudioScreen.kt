package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.ChapterBatchPlan
import com.example.data.local.CloudTtsModels
import com.example.data.network.AudioSynthJobDto
import com.example.data.network.ColabUsageStatusDto
import com.example.ui.components.AudioOrderTab
import com.example.ui.components.AudioSynthChapterSection
import com.example.ui.components.BookCoverCard
import com.example.ui.components.OrderStyleJobCard
import com.example.ui.components.StudioBookPickerSheet
import com.example.ui.components.matchesOrderTab
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.max

private val DangerRed = Color(0xFFD32F2F)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioSynthStudioScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val books by viewModel.books.collectAsStateWithLifecycle()
    val jobs by viewModel.audioJobs.collectAsStateWithLifecycle()
    val colabStatus by viewModel.colabStatus.collectAsStateWithLifecycle()
    val sessions by viewModel.allActivitySessions.collectAsStateWithLifecycle()
    val audioStatusMap by viewModel.bookAudioStatusMap.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoadingAudioJobs.collectAsStateWithLifecycle()
    val isLoadingAudioStatus by viewModel.isLoadingBookAudioStatus.collectAsStateWithLifecycle()
    val isDeletingAudio by viewModel.isDeletingAudio.collectAsStateWithLifecycle()
    val isCreating by viewModel.isCreatingAudioJob.collectAsStateWithLifecycle()
    val isStopping by viewModel.isStoppingColab.collectAsStateWithLifecycle()
    val entrance = rememberSecondaryEntranceDriver()

    val cloudBooks = remember(books) {
        books.filter { (!it.isLocal || it.audioChaptersCount > 0) && !it.id.startsWith("builtin_") }
    }

    var selectedBookId by remember { mutableStateOf("") }
    var showBookPicker by remember { mutableStateOf(false) }
    var startChapterIndex by remember { mutableIntStateOf(0) }
    var desiredCount by remember { mutableIntStateOf(10) }
    var initializedRecBookId by remember { mutableStateOf("") }
    var latestPlan by remember { mutableStateOf<ChapterBatchPlan?>(null) }
    var selectedTtsModel by remember(prefs.cloudTtsModel) { mutableStateOf(prefs.cloudTtsModel) }
    var enginePreference by remember { mutableStateOf("auto") }
    var selectedOrderTab by remember { mutableStateOf(AudioOrderTab.RUNNING) }
    var showClearDialog by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val isApproved = prefs.isCloudApproved
    val hasActiveJob = jobs.any { it.status == "pending" || it.status == "running" }
    val isWarmStandby = colabStatus?.warmSessionActive == true && !hasActiveJob

    LaunchedEffect(isApproved) {
        if (isApproved) {
            viewModel.syncLibrarySilently()
            viewModel.refreshAudioJobs(refreshFromDrive = false)
        }
    }

    // 10s live telemetry polling while active or warm-standby
    LaunchedEffect(isApproved, hasActiveJob, isWarmStandby) {
        while (isApproved && (hasActiveJob || isWarmStandby)) {
            delay(10_000L)
            viewModel.refreshAudioJobs(refreshFromDrive = false)
        }
    }

    // Refresh clock whenever status updates; tick 1s during warm standby or 15s during L4 cooldown
    LaunchedEffect(isWarmStandby, colabStatus?.idleShutdownAt, colabStatus?.l4CooldownUntil) {
        nowMs = System.currentTimeMillis()
        while (true) {
            val cur = System.currentTimeMillis()
            val warmActive = isWarmStandby && (colabStatus?.idleShutdownAt ?: 0L) > cur
            val coolActive = (colabStatus?.l4CooldownUntil ?: 0L) > cur
            if (!warmActive && !coolActive) break
            nowMs = cur
            delay(if (warmActive) 1_000L else 15_000L)
        }
        nowMs = System.currentTimeMillis()
    }

    LaunchedEffect(cloudBooks) {
        if (selectedBookId.isBlank() && cloudBooks.isNotEmpty()) {
            val preferred = cloudBooks.maxByOrNull { it.lastReadTime } ?: cloudBooks.first()
            selectedBookId = preferred.id
            startChapterIndex = preferred.currentChapterIndex.coerceAtLeast(0)
        }
    }

    val selectedBook = cloudBooks.firstOrNull { it.id == selectedBookId }

    LaunchedEffect(selectedBook?.id, isApproved) {
        val book = selectedBook ?: return@LaunchedEffect
        val maxIdx = max(0, book.totalChapters - 1)
        startChapterIndex = book.currentChapterIndex.coerceIn(0, maxIdx)
        initializedRecBookId = ""
        if (isApproved) {
            viewModel.refreshBookAudioStatus(book.id, refreshRemote = true)
        }
    }

    val filteredJobs = remember(jobs, selectedOrderTab) {
        jobs.filter { it.matchesOrderTab(selectedOrderTab) }
    }
    val tabCounts = remember(jobs) {
        AudioOrderTab.entries.associateWith { tab -> jobs.count { it.matchesOrderTab(tab) } }
    }
    val clearableStatuses = when (selectedOrderTab) {
        AudioOrderTab.COMPLETED -> listOf("completed")
        AudioOrderTab.FAILED -> listOf("failed", "stalled")
        AudioOrderTab.ALL -> listOf("completed", "failed", "stalled")
        AudioOrderTab.RUNNING -> emptyList()
    }
    val clearableCount = remember(jobs, clearableStatuses) {
        val set = clearableStatuses.toSet()
        jobs.count { it.status in set }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("语音压制合成台", fontWeight = FontWeight.Bold)
                        Text(
                            text = "Colab 极速压制 · 支持 Qwen3-TTS 1.7B / CosyVoice2 切换",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (isApproved) {
                        IconButton(
                            onClick = { viewModel.refreshAudioJobs(refreshFromDrive = false) },
                            enabled = !isLoading,
                            modifier = Modifier.menuButtonMotion(
                                progressProvider = entrance,
                                index = 1,
                                enabled = !isLoading,
                                slideOffsetDp = 8.dp,
                                pressedScale = 0.88f
                            )
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MewcpWarmWood
                                )
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = "刷新仪表盘")
                            }
                        }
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Security Auth Guard
            if (!isApproved) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = MewcpWarmWood,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "合成台已锁定（需通过服务端审批）",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "为保护你的 Google Colab 算力点数不被未授权设备消耗，请先前往「我的 → 云端连接」绑定你的 VPS 并完成 SSH 设备审批。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                return@LazyColumn
            }

            // 1. Telemetry Hero Dashboard Card (CU Balance + Estimated Audio Hours + Emergency Stop)
            item {
                DashboardTelemetryHeroCard(
                    status = colabStatus,
                    hasActiveJob = hasActiveJob,
                    nowMs = nowMs,
                    isStopping = isStopping,
                    entrance = entrance,
                    onEmergencyStop = { viewModel.stopColabNow() }
                )
            }

            // 2. Smart Dispatch & Engine Auto-Routing Card
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 3)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = MewcpWarmWood,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "新建压制任务",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (cloudBooks.isEmpty()) {
                            Text(
                                text = "书架暂无云端书籍，请先在书架同步云端小说后再发起压制。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            // 1. Searchable Book Selector Card (handles 100+ books cleanly)
                            Text(
                                text = "1. 选择书籍（共 ${cloudBooks.size} 本云端书）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { showBookPicker = true }
                                    .testTag("studio_select_book_card")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (selectedBook != null) {
                                        BookCoverCard(
                                            title = selectedBook.title,
                                            author = selectedBook.author,
                                            coverUrl = selectedBook.coverUrl,
                                            colorSeed = selectedBook.coverColorSeed,
                                            modifier = Modifier.size(width = 44.dp, height = 60.dp)
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Text(
                                                text = selectedBook.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${selectedBook.author.ifBlank { "未知作者" }} · 共 ${selectedBook.totalChapters} 章",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val curAudioCount = audioStatusMap[selectedBook.id]
                                                ?.allDownloadedOrSynthesized?.size
                                                ?: selectedBook.audioChaptersCount
                                            Text(
                                                text = "读至第 ${selectedBook.currentChapterIndex + 1} 章 · 已压制 $curAudioCount 章",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MewcpWarmWood,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = "点击选择要压制的书籍",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MewcpWarmWood.copy(alpha = 0.14f)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.SwapHoriz,
                                                contentDescription = "更换书籍",
                                                tint = MewcpWarmWood,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = "换书",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MewcpWarmWood,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }

                            // 2. Smart Chapter Sweet-Spot Recommender + Visualized Chapter Audio Map + Deletion
                            if (selectedBook != null) {
                                AudioSynthChapterSection(
                                    book = selectedBook,
                                    audioStatus = audioStatusMap[selectedBook.id],
                                    isLoadingAudioStatus = isLoadingAudioStatus,
                                    isDeletingAudio = isDeletingAudio,
                                    activeJobs = jobs,
                                    sessions = sessions,
                                    speechRate = prefs.ttsSpeechRate,
                                    remainingCuBalance = colabStatus?.balanceUnits,
                                    startChapterIndex = startChapterIndex,
                                    onStartChapterChange = { startChapterIndex = it },
                                    desiredCount = desiredCount,
                                    onDesiredCountChange = { desiredCount = it },
                                    onRefreshAudioStatus = {
                                        viewModel.refreshBookAudioStatus(selectedBook.id, refreshRemote = true)
                                    },
                                    onDeleteChapterAudios = { indices, deleteCloudToo ->
                                        viewModel.deleteChapterAudios(selectedBook.id, indices, deleteCloudToo)
                                    },
                                    onPlanUpdated = { plan, rec ->
                                        latestPlan = plan
                                        if (initializedRecBookId != selectedBook.id) {
                                            initializedRecBookId = selectedBook.id
                                            desiredCount = rec.recommendedCount
                                        }
                                    }
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                            // 2.5 Cloud TTS Model Selector (Qwen3-TTS 1.7B vs CosyVoice2-0.5B)
                            Text(
                                text = "2. 选择云端语音模型（可随时切换）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CloudTtsModels.all.forEach { modelOpt ->
                                    val isSelected = selectedTtsModel == modelOpt.id
                                    val accent = if (modelOpt.id == CloudTtsModels.QWEN3_TTS) EmeraldOnline else MewcpMidnightBlue
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isSelected) accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        border = BorderStroke(
                                            width = if (isSelected) 1.5.dp else 1.dp,
                                            color = if (isSelected) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                selectedTtsModel = modelOpt.id
                                                viewModel.setCloudTtsModel(modelOpt.id)
                                            }
                                            .testTag("studio_model_${modelOpt.id}")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = modelOpt.label,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isSelected) accent else MaterialTheme.colorScheme.onSurface
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                if (modelOpt.recommended) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = EmeraldOnline.copy(alpha = 0.18f)
                                                    ) {
                                                        Text(
                                                            text = "主力推荐",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = Color(0xFF1B5E20),
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(Modifier.weight(1f))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                                                ) {
                                                    Text(
                                                        text = modelOpt.speedHighlight,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = accent,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = modelOpt.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }

                            if (selectedTtsModel == CloudTtsModels.QWEN3_TTS) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = EmeraldOnline.copy(alpha = 0.08f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Qwen3-TTS 1.7B 专属极速通道：固定使用常年有货的标准 T4（1.32 CU/hr，不抢 L4），复用系统 PyTorch 44s 极速冷启 + 预烘焙甜美桃子 2.0 音色 + Length-Bucketed Batch=16（实测 RTF≈0.20，约 0.26 CU/音频小时）。连续压制时 3 分钟热机 0 秒复开。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            } else {
                                Text(
                                    text = "3. CosyVoice2 推理加速策略（四档动态算力调度）",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        "auto" to "动态最优（推荐）",
                                        "t4_1x" to "T4 单进程",
                                        "t4_2x" to "T4 双进程",
                                        "t4_vllm" to "T4 vLLM",
                                        "l4_4x" to "L4 四进程"
                                    ).forEachIndexed { idx, (key, label) ->
                                        FilterChip(
                                            selected = enginePreference == key,
                                            onClick = { enginePreference = key },
                                            label = { Text(label) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = MewcpMidnightBlue.copy(alpha = 0.14f),
                                                selectedLabelColor = MewcpMidnightBlue
                                            ),
                                            modifier = Modifier.menuButtonMotion(entrance, index = 6 + idx, slideOffsetDp = 8.dp)
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val vllmHint = if (colabStatus?.vllmCacheReady == true) "vLLM 快照已就绪" else "待建 vLLM 快照时自动回落双进程"
                                    Text(
                                        text = when (enginePreference) {
                                            "auto" -> "动态最优：按实测费率与 RTF 计算预期 CU；极短单走 T4 单进程；长单优先对比 L4 与 T4 vLLM，L4 抢卡超时 60s 或开机 5s 高价即熔断切回 T4 最优档（$vllmHint）。3 分钟热机向下兼容复用。"
                                            "t4_1x" -> "T4 单进程 FP16：仅加载 1 份模型，启动最快、空闲成本最低，适合 < 800 字或短试听。"
                                            "t4_2x" -> "T4 双进程 FP16：双子进程并发压制（~6.5GB VRAM），零依赖风险的稳健主力。"
                                            "t4_vllm" -> "T4 vLLM（py3.11 隔离快照）：长任务 T4 最优备胎，若快照未就绪或加载异常自动无感回落 T4 双进程。"
                                            else -> "L4 四进程 BF16：四子进程并发（~13GB/22.5GB VRAM），有卡且划算时的长任务最高效率档；60s 抢不到自动切回 T4 最优档。"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }

                            val targetIndices = latestPlan?.targetIndices.orEmpty()
                            val canSubmit = selectedBook != null && targetIndices.isNotEmpty() && !isCreating
                            val activeModelOpt = remember(selectedTtsModel) { CloudTtsModels.optionFor(selectedTtsModel) }

                            Button(
                                onClick = {
                                    val book = selectedBook ?: return@Button
                                    val plan = latestPlan ?: return@Button
                                    if (plan.targetIndices.isEmpty()) return@Button
                                    viewModel.createAudioJob(
                                        bookId = book.id,
                                        chapterStart = plan.targetIndices.first(),
                                        chapterEnd = plan.targetIndices.last(),
                                        ttsModel = activeModelOpt.id,
                                        enginePreference = if (activeModelOpt.id == CloudTtsModels.QWEN3_TTS) "qwen3_t4" else enginePreference,
                                        targetChapterIndices = plan.targetIndices
                                    ) { res ->
                                        if (res.isSuccess) {
                                            selectedOrderTab = AudioOrderTab.RUNNING
                                        }
                                    }
                                },
                                enabled = canSubmit,
                                colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("studio_submit_job_button")
                                    .menuButtonMotion(
                                        progressProvider = entrance,
                                        index = 8,
                                        enabled = canSubmit
                                    )
                            ) {
                                if (isCreating) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在向 VPS 派发任务...")
                                } else {
                                    Icon(Icons.Filled.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = if (targetIndices.isEmpty()) {
                                            "所选区间均已压制完成"
                                        } else {
                                            "用 ${activeModelOpt.shortBadge} 压制（${targetIndices.size} 章未压）"
                                        },
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Order-Style Task Monitor Header + Tabs (运行中 / 已完成 / 失败 / 全部)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "压制任务订单中心",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (hasActiveJob) {
                                Text(
                                    text = "运行中任务每 10 秒自动同步进度",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldOnline
                                )
                            }
                        }
                        if (clearableCount > 0) {
                            TextButton(
                                onClick = { showClearDialog = true },
                                modifier = Modifier.testTag("studio_clear_orders_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteSweep,
                                    contentDescription = "清理记录",
                                    tint = DangerRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "清空(${clearableCount})",
                                    color = DangerRed,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AudioOrderTab.entries.forEach { tab ->
                            val count = tabCounts[tab] ?: 0
                            val isSelected = selectedOrderTab == tab
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedOrderTab = tab },
                                label = {
                                    Text(
                                        text = "${tab.label} ($count)",
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MewcpMidnightBlue,
                                    selectedLabelColor = Color.White
                                ),
                                modifier = Modifier.testTag("studio_order_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            if (filteredJobs.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = when (selectedOrderTab) {
                                AudioOrderTab.RUNNING -> "当前没有运行中或排队的压制任务。已完成和失败的记录已自动归类到对应分栏。"
                                AudioOrderTab.COMPLETED -> "暂无已完成的压制记录。"
                                AudioOrderTab.FAILED -> "暂无失败或中断的任务记录，运行很顺利喵~"
                                AudioOrderTab.ALL -> "暂无压制订单记录。在上方选书并点击启动后，这里会实时显示每章进度与算力状态。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(filteredJobs, key = { it.jobId }) { job ->
                    OrderStyleJobCard(
                        job = job,
                        isStopping = isStopping,
                        onStopJob = if (job.status == "running" || job.status == "pending" || job.status == "stalled") {
                            { viewModel.stopColabNow() }
                        } else null,
                        onDeleteJob = { viewModel.deleteAudioJob(job.jobId) }
                    )
                }
            }
        }
    }

    if (showBookPicker) {
        StudioBookPickerSheet(
            books = cloudBooks,
            selectedBookId = selectedBookId,
            onSelectBook = { picked ->
                selectedBookId = picked.id
                showBookPicker = false
            },
            onDismiss = { showBookPicker = false }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清理历史压制记录") },
            text = {
                Text(
                    "确定要清空当前分栏下 $clearableCount 条历史记录吗？（仅删除任务订单日志，已压制好的云端和本地音频不会被删除）"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearAudioJobs(clearableStatuses)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("确认清理")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun DashboardTelemetryHeroCard(
    status: ColabUsageStatusDto?,
    hasActiveJob: Boolean,
    nowMs: Long,
    isStopping: Boolean,
    entrance: () -> Float,
    onEmergencyStop: () -> Unit
) {
    val balance = status?.balanceUnits
    val progress = ((balance ?: 0.0) / 200.0).toFloat().coerceIn(0f, 1f)
    val activeGpus = status?.activeAssignments ?: 0
    val isBusy = status?.dispatcherBusy == true
    val isWarm = status?.warmSessionActive == true && !isBusy
    val idleRemainSec = ((status?.idleShutdownAt ?: 0L) - nowMs).coerceAtLeast(0L) / 1000L
    val canEmergencyStop = activeGpus > 0 || isBusy || hasActiveJob || isWarm

    val activeGpu = status?.activeGpuType ?: when (status?.activeEngineMode) {
        "l4_4x" -> "L4"
        else -> "T4"
    }
    val estQwen3Hours = status?.estimatedHoursQwen3T4 ?: balance?.let { it / 0.277 }
    val estT4VllmHours = status?.estimatedHoursT4Vllm ?: status?.estimatedHoursVllm ?: balance?.let { it / 0.56 }
    val estL4Hours = status?.estimatedHoursL4 ?: balance?.let { it / 1.35 }
    val lastT4Rate = status?.lastT4Rate ?: 1.32
    val lastL4Rate = status?.lastL4Rate ?: 2.73
    val l4CooldownRemainMin = ((status?.l4CooldownUntil ?: 0L) - nowMs).coerceAtLeast(0L) / 60_000L
    val isL4Cooling = (status?.l4CooldownUntil ?: 0L) > nowMs

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .staggeredMenuEntrance(entrance, index = 2)
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(MewcpMidnightBlue, Color(0xFF283B52))
                )
            )
            .padding(18.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Top Status Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isBusy -> MewcpBellGold
                                    isWarm -> MewcpCatEarBlush
                                    activeGpus > 0 -> DangerRed
                                    else -> EmeraldOnline
                                }
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    val fallbackBusyRate = if (activeGpu == "L4") lastL4Rate else lastT4Rate
                    Text(
                        text = when {
                            isBusy -> "$activeGpu 运行中 · ${String.format(Locale.US, "%.2f", status?.usageRatePerHr ?: fallbackBusyRate)} CU/hr"
                            isWarm -> "$activeGpu 热机复用 · ${idleRemainSec}s 后关机"
                            activeGpus > 0 -> "检测到 $activeGpus 台显卡在线"
                            else -> "显卡空闲 · 0.00 CU/hr"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.92f),
                        fontWeight = FontWeight.Medium
                    )
                }

                status?.activeEngineMode?.let { mode ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MewcpBellGold.copy(alpha = 0.22f)
                    ) {
                        Text(
                            text = when (mode) {
                                "qwen3_t4" -> "Qwen3 1.7B · T4"
                                "l4_4x" -> "L4 四进程"
                                "t4_vllm", "vllm" -> "T4 vLLM"
                                "t4_2x", "fast_2x" -> "T4 双进程"
                                "t4_1x", "fast_1x" -> "T4 单进程"
                                else -> mode
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MewcpBellGold,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Big CU Balance Metric
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Google Colab 剩余算力点数",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.68f)
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = balance?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                        fontSize = 34.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MewcpBellGold
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "CU / 200.00",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.padding(bottom = 5.dp)
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    color = MewcpBellGold,
                    trackColor = Color.White.copy(alpha = 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            }

            // Triple Estimated Audio Duration Gauges + Measured Rates
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.09f),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = EmeraldOnline, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Qwen3 1.7B", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.85f), maxLines = 1)
                        }
                        Text(
                            text = estQwen3Hours?.let { String.format(Locale.US, "≈%.0fh", it) } ?: "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldOnline
                        )
                        Text(
                            text = "T4 必有货",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.65f)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.09f),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Bolt, contentDescription = null, tint = MewcpBellGold, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("T4 vLLM", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.78f), maxLines = 1)
                        }
                        Text(
                            text = estT4VllmHours?.let { String.format(Locale.US, "≈%.0fh", it) } ?: "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MewcpBellGold
                        )
                        Text(
                            text = if (status?.vllmCacheReady == true) "快照已就绪" else "待建快照",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.09f),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Speed, contentDescription = null, tint = MewcpCatEarBlush, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("L4 四进程", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.78f), maxLines = 1)
                        }
                        Text(
                            text = estL4Hours?.let { String.format(Locale.US, "≈%.0fh", it) } ?: "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MewcpCatEarBlush
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f/hr", lastL4Rate),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f)
                        )
                    }
                }
            }

            if (isL4Cooling) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MewcpBellGold.copy(alpha = 0.16f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "L4 冷却保护中（剩 ${l4CooldownRemainMin + 1} 分钟）：${status?.l4CooldownReason ?: "缺卡或费率偏高"}，期间自动切回 T4 最优档。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MewcpBellGold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            // Emergency Disconnect / Kill GPU Button
            Button(
                onClick = onEmergencyStop,
                enabled = canEmergencyStop && !isStopping,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DangerRed,
                    disabledContainerColor = Color.White.copy(alpha = 0.12f),
                    disabledContentColor = Color.White.copy(alpha = 0.45f)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .menuButtonMotion(
                        progressProvider = entrance,
                        index = 3,
                        enabled = canEmergencyStop && !isStopping
                    )
            ) {
                Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = when {
                        isStopping -> "正在紧急断开并释放显卡..."
                        canEmergencyStop -> "紧急断开运行中任务 & 释放显卡"
                        else -> "当前无运行任务（5 分钟防空烧看门狗守护中）"
                    },
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun StudioJobCard(
    job: AudioSynthJobDto,
    isStopping: Boolean,
    onStopJob: () -> Unit
) {
    val isActive = job.status == "running" || job.status == "pending"
    val statusText = when (job.status) {
        "pending" -> "排队中"
        "running" -> "压制中"
        "completed" -> "已完成·已同步"
        "failed" -> "已停止/失败"
        "stalled" -> "超时无心跳"
        else -> job.status
    }
    val statusColor = when (job.status) {
        "completed" -> EmeraldOnline
        "running" -> MewcpWarmWood
        "failed", "stalled" -> DangerRed
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val progress = if (job.totalChapters > 0) {
        (job.completedChapters.toFloat() / job.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${job.bookTitle} · 第 ${job.chapterStart + 1}-${job.chapterEnd + 1} 章",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    fontWeight = FontWeight.Bold
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                color = statusColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val engineBadge = when (job.resolvedEngine) {
                        "l4_4x" -> "L4 四进程"
                        "t4_vllm", "vllm" -> "T4 vLLM"
                        "t4_2x", "fast_2x" -> "T4 双进程"
                        "t4_1x", "fast_1x", "fast" -> "T4 单进程"
                        else -> "动态最优"
                    }
                    val charsStr = job.estimatedChars?.let { " · ${it} 字" } ?: ""
                    Text(
                        text = "${job.completedChapters}/${job.totalChapters} 章 · $engineBadge$charsStr",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!job.fallbackReason.isNullOrBlank()) {
                        Text(
                            text = "降级说明：${job.fallbackReason}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MewcpBellGold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val detail = job.error ?: job.currentChapterTitle
                    if (!detail.isNullOrBlank()) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (job.error != null) DangerRed else MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (isActive || job.status == "stalled") {
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onStopJob,
                        enabled = !isStopping,
                        modifier = Modifier.pressScaleFeedback(enabled = !isStopping, pressedScale = 0.93f)
                    ) {
                        Text("断开", color = DangerRed)
                    }
                }
            }
        }
    }
}
