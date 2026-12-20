package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.network.AudioSynthJobDto
import com.example.data.network.ColabUsageStatusDto
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import java.util.Locale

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
    val isLoading by viewModel.isLoadingAudioJobs.collectAsStateWithLifecycle()
    val isCreating by viewModel.isCreatingAudioJob.collectAsStateWithLifecycle()
    val isStopping by viewModel.isStoppingColab.collectAsStateWithLifecycle()

    var selectedBookId by remember { mutableStateOf("") }
    var batchSize by remember { mutableStateOf(5) }
    var enginePreference by remember { mutableStateOf("auto") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val isApproved = prefs.isCloudApproved
    val hasActiveJob = jobs.any { it.status == "pending" || it.status == "running" }
    val isWarmStandby = colabStatus?.warmSessionActive == true && !hasActiveJob

    LaunchedEffect(isApproved) {
        if (isApproved) {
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

    // 1s ticker for hot-standby countdown display
    LaunchedEffect(isWarmStandby, colabStatus?.idleShutdownAt) {
        while (isWarmStandby && (colabStatus?.idleShutdownAt ?: 0L) > System.currentTimeMillis()) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    LaunchedEffect(books) {
        if (selectedBookId.isBlank() && books.isNotEmpty()) {
            val firstCloudBook = books.firstOrNull { !it.id.startsWith("builtin_") } ?: books.first()
            selectedBookId = firstCloudBook.id
        }
    }

    val selectedBook = books.firstOrNull { it.id == selectedBookId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("语音压制合成台", fontWeight = FontWeight.Bold)
                        Text(
                            text = "Colab T4 无头算力仪表盘 · CosyVoice 2",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (isApproved) {
                        IconButton(
                            onClick = { viewModel.refreshAudioJobs(refreshFromDrive = false) },
                            enabled = !isLoading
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
                    onEmergencyStop = { viewModel.stopColabNow() }
                )
            }

            // 2. Smart Dispatch & Engine Auto-Routing Card
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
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

                        if (books.none { !it.id.startsWith("builtin_") }) {
                            Text(
                                text = "书架暂无云端书籍，请先导入或同步小说后再发起压制。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = "1. 选择书籍",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                books.filterNot { it.id.startsWith("builtin_") }.take(8).forEach { book ->
                                    FilterChip(
                                        selected = book.id == selectedBookId,
                                        onClick = { selectedBookId = book.id },
                                        label = {
                                            Text(
                                                text = book.title,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MewcpWarmWood.copy(alpha = 0.16f),
                                            selectedLabelColor = MewcpWarmWood
                                        )
                                    )
                                }
                            }

                            Text(
                                text = "2. 选择压制章数（从当前阅读章起）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(1, 3, 5, 10, 20, 50).forEach { count ->
                                    FilterChip(
                                        selected = batchSize == count,
                                        onClick = { batchSize = count },
                                        label = { Text("$count 章") },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MewcpWarmWood.copy(alpha = 0.16f),
                                            selectedLabelColor = MewcpWarmWood
                                        )
                                    )
                                }
                            }

                            Text(
                                text = "3. 推理加速策略",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    "auto" to "自动三档（推荐）",
                                    "fast_1x" to "单进程极速",
                                    "fast_2x" to "双进程并行",
                                    "vllm" to "vLLM 加速"
                                ).forEach { (key, label) ->
                                    FilterChip(
                                        selected = enginePreference == key,
                                        onClick = { enginePreference = key },
                                        label = { Text(label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = MewcpMidnightBlue.copy(alpha = 0.14f),
                                            selectedLabelColor = MewcpMidnightBlue
                                        )
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = when (enginePreference) {
                                        "auto" -> "三档自动规则：< 800 字走单进程极速；800–8,000 字走双进程并行（1.22×实时）；≥ 8,000 字走 vLLM 加速（不兼容自动降级双进程）。高档热机 3 分钟内向下兼容复用。"
                                        "fast_1x" -> "单进程极速：仅加载 1 份模型，启动最快，适合序言/极短试听。"
                                        "fast_2x" -> "双进程并行：T4 双子进程并发压制，吞吐提升 ~65%，适合 1–2 章日常追更。"
                                        else -> "vLLM 长任务加速：适合 ≥ 3 章大批量屯粮，效率最高最省 CU（不兼容自动降级双进程）。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }

                            Button(
                                onClick = {
                                    val book = selectedBook ?: return@Button
                                    val start = book.currentChapterIndex.coerceAtLeast(0)
                                    val maxIdx = (book.totalChapters - 1).coerceAtLeast(start)
                                    val end = (start + batchSize - 1).coerceAtMost(maxIdx)
                                    viewModel.createAudioJob(
                                        bookId = book.id,
                                        chapterStart = start,
                                        chapterEnd = end,
                                        enginePreference = enginePreference
                                    ) { }
                                },
                                enabled = selectedBook != null && !isCreating,
                                colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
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
                                    Text("启动无人值守后台压制", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            // 3. Live Synthesis Queue Section Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "实时压制任务监控 (${jobs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (hasActiveJob) {
                        Text(
                            text = "每 10 秒自动刷新",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldOnline
                        )
                    }
                }
            }

            if (jobs.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "暂无压制记录。在上方选书并点击启动后，这里会实时显示每章进度、引擎模式与完成状态。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(jobs, key = { it.jobId }) { job ->
                    StudioJobCard(
                        job = job,
                        isStopping = isStopping,
                        onStopJob = { viewModel.stopColabNow() }
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardTelemetryHeroCard(
    status: ColabUsageStatusDto?,
    hasActiveJob: Boolean,
    nowMs: Long,
    isStopping: Boolean,
    onEmergencyStop: () -> Unit
) {
    val balance = status?.balanceUnits
    val progress = ((balance ?: 0.0) / 200.0).toFloat().coerceIn(0f, 1f)
    val activeGpus = status?.activeAssignments ?: 0
    val isBusy = status?.dispatcherBusy == true
    val isWarm = status?.warmSessionActive == true && !isBusy
    val idleRemainSec = ((status?.idleShutdownAt ?: 0L) - nowMs).coerceAtLeast(0L) / 1000L
    val canEmergencyStop = activeGpus > 0 || isBusy || hasActiveJob || isWarm

    val estFastHours = status?.estimatedHoursFast ?: balance?.let { it / 1.08 }
    val estVllmHours = status?.estimatedHoursVllm ?: balance?.let { it / 0.55 }

    Box(
        modifier = Modifier
            .fillMaxWidth()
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
                    Text(
                        text = when {
                            isBusy -> "T4 运行中 · ${String.format(Locale.US, "%.2f", status?.usageRatePerHr ?: 1.32)} CU/hr"
                            isWarm -> "热机复用待命 · ${idleRemainSec}s 后自动关机"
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
                                "vllm" -> "vLLM 加速"
                                "fast_2x" -> "双进程并行"
                                "fast_1x" -> "单进程极速"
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

            // Dual Estimated Audio Duration Gauges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.09f),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Timer, contentDescription = null, tint = EmeraldOnline, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("双进程模式可压", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f))
                        }
                        Text(
                            text = estFastHours?.let { String.format(Locale.US, "≈ %.1f 小时", it) } ?: "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = estFastHours?.let { "约 ${(it * 1.74).toInt()} 万字" } ?: "实时预估",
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
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Bolt, contentDescription = null, tint = MewcpBellGold, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("vLLM 加速可压", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f))
                        }
                        Text(
                            text = estVllmHours?.let { String.format(Locale.US, "≈ %.1f 小时", it) } ?: "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MewcpBellGold
                        )
                        Text(
                            text = estVllmHours?.let { "约 ${(it * 1.74).toInt()} 万字" } ?: "长任务自动启用",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f)
                        )
                    }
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
            ) {
                Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = when {
                        isStopping -> "正在紧急断开并释放 T4..."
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
                        "vllm" -> "vLLM 加速"
                        "fast_2x" -> "双进程并行"
                        "fast_1x", "fast" -> "单进程极速"
                        else -> "自动三档"
                    }
                    val charsStr = job.estimatedChars?.let { " · ${it} 字" } ?: ""
                    Text(
                        text = "${job.completedChapters}/${job.totalChapters} 章 · $engineBadge$charsStr",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                        enabled = !isStopping
                    ) {
                        Text("断开", color = DangerRed)
                    }
                }
            }
        }
    }
}
