package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.AudioSynthRecommender
import com.example.data.local.BookEntity
import com.example.data.local.CloudTtsModels
import com.example.data.network.ColabUsageStatusDto
import com.example.data.repository.BookRepository
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.AudioOrderTab
import com.example.ui.components.BookCoverCard
import com.example.ui.components.ChapterAudioWorkbenchSheet
import com.example.ui.components.ColabTelemetryDetailSheet
import com.example.ui.components.ModelAndEnginePickerSheet
import com.example.ui.components.OrderStyleJobCard
import com.example.ui.components.SlidingSegmentedControl
import com.example.ui.components.StudioBookPickerSheet
import com.example.ui.components.matchesOrderTab
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private val DangerRed = Color(0xFFD32F2F)
private val Qwen3Accent = Color(0xFF2E7D32)
private val CosyAccent = Color(0xFF3949AB)

private enum class StudioPrimaryTab(val label: String) {
    CREATE("制作音频"),
    QUEUE("任务队列")
}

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

    var primaryTab by remember { mutableStateOf(StudioPrimaryTab.CREATE) }
    var selectedBookId by remember { mutableStateOf("") }
    var startChapterIndex by remember { mutableIntStateOf(0) }
    var desiredCount by remember { mutableIntStateOf(20) }
    var initializedRecBookId by remember { mutableStateOf("") }
    // Non-null when user hand-picked arbitrary chapters inside the Scheme C Workbench
    var customSelectedIndices by remember { mutableStateOf<Set<Int>?>(null) }

    var selectedTtsModel by remember(prefs.cloudTtsModel) { mutableStateOf(prefs.cloudTtsModel) }
    var enginePreference by remember { mutableStateOf("auto") }
    var selectedOrderTab by remember { mutableStateOf(AudioOrderTab.ALL) }

    // Clean bottom sheets
    var showBookPicker by remember { mutableStateOf(false) }
    var showChapterWorkbench by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showTelemetrySheet by remember { mutableStateOf(false) }
    var showCustomCountDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val isApproved = prefs.isCloudApproved
    val runningJobsCount = remember(jobs) {
        jobs.count { it.status == "pending" || it.status == "running" || it.status == "stalled" }
    }
    val hasActiveJob = runningJobsCount > 0
    val isWarmStandby = colabStatus?.warmSessionActive == true && !hasActiveJob

    LaunchedEffect(isApproved) {
        if (isApproved) {
            viewModel.syncLibrarySilently()
            viewModel.refreshAudioJobs(refreshFromDrive = false)
        }
    }

    LaunchedEffect(isApproved, hasActiveJob, isWarmStandby) {
        while (isApproved && (hasActiveJob || isWarmStandby)) {
            delay(10_000L)
            viewModel.refreshAudioJobs(refreshFromDrive = false)
        }
    }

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
        customSelectedIndices = null
        if (isApproved) {
            viewModel.refreshBookAudioStatus(book.id, refreshRemote = true)
        }
    }

    val selectedAudioStatus = selectedBook?.let { audioStatusMap[it.id] }
    val existingAudioIndices = remember(selectedAudioStatus) {
        selectedAudioStatus?.allDownloadedOrSynthesized ?: emptySet()
    }
    val activeQueuedIndices = remember(jobs, selectedBook?.id) {
        val id = selectedBook?.id ?: return@remember emptySet()
        AudioSynthRecommender.collectActiveQueuedChapters(jobs, id)
    }

    val recommendation = remember(
        selectedBook?.id,
        selectedBook?.totalChapters,
        selectedBook?.totalWordCount,
        sessions,
        prefs.ttsSpeechRate,
        existingAudioIndices,
        activeQueuedIndices,
        startChapterIndex,
        colabStatus?.balanceUnits
    ) {
        val book = selectedBook
        if (book == null) {
            AudioSynthRecommender.recommendSweetSpot(
                book = BookEntity(id = "", title = ""),
                sessions = emptyList(),
                speechRate = 1.0f,
                existingAudioIndices = emptySet(),
                activeQueuedIndices = emptySet(),
                startChapterIndex = 0,
                remainingCuBalance = null
            )
        } else {
            AudioSynthRecommender.recommendSweetSpot(
                book = book,
                sessions = sessions,
                speechRate = prefs.ttsSpeechRate,
                existingAudioIndices = existingAudioIndices,
                activeQueuedIndices = activeQueuedIndices,
                startChapterIndex = startChapterIndex,
                remainingCuBalance = colabStatus?.balanceUnits
            )
        }
    }

    LaunchedEffect(selectedBook?.id, recommendation.recommendedCount) {
        val book = selectedBook ?: return@LaunchedEffect
        if (initializedRecBookId != book.id && recommendation.recommendedCount > 0) {
            initializedRecBookId = book.id
            desiredCount = recommendation.recommendedCount
        }
    }

    val rangeBatchPlan = remember(
        selectedBook?.totalChapters,
        startChapterIndex,
        desiredCount,
        existingAudioIndices,
        activeQueuedIndices
    ) {
        val total = max(1, selectedBook?.totalChapters ?: 1)
        AudioSynthRecommender.computeChapterBatchPlan(
            totalChapters = total,
            startChapterIndex = startChapterIndex,
            desiredCount = desiredCount,
            existingAudioIndices = existingAudioIndices,
            activeQueuedIndices = activeQueuedIndices
        )
    }

    // Effective chapter targets: either custom picked in Scheme C workbench OR rangeBatchPlan
    val effectiveTargets: List<Int> = remember(customSelectedIndices, rangeBatchPlan, existingAudioIndices, activeQueuedIndices) {
        val custom = customSelectedIndices
        if (custom != null) {
            custom.filter { it !in existingAudioIndices && it !in activeQueuedIndices }.sorted()
        } else {
            rangeBatchPlan.targetIndices
        }
    }

    val activeModelOpt = remember(selectedTtsModel) { CloudTtsModels.optionFor(selectedTtsModel) }
    val estimatedCuForTargets = remember(effectiveTargets.size, selectedBook?.totalWordCount, selectedBook?.totalChapters, selectedTtsModel) {
        val count = effectiveTargets.size
        if (count <= 0) 0.0
        else {
            val avgWords = if (selectedBook != null && selectedBook.totalChapters > 0 && selectedBook.totalWordCount > 0L) {
                (selectedBook.totalWordCount.toDouble() / selectedBook.totalChapters.toDouble()).coerceIn(800.0, 8000.0)
            } else 2800.0
            val audioHours = (count * avgWords) / 17400.0
            val cuPerAudioHr = if (selectedTtsModel == CloudTtsModels.QWEN3_TTS) 0.28 else 0.58
            audioHours * cuPerAudioHr + 0.02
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

    fun submitTargets(targets: List<Int>) {
        val book = selectedBook ?: return
        if (targets.isEmpty()) return
        viewModel.createAudioJob(
            bookId = book.id,
            chapterStart = targets.first(),
            chapterEnd = targets.last(),
            ttsModel = activeModelOpt.id,
            enginePreference = if (activeModelOpt.id == CloudTtsModels.QWEN3_TTS) "qwen3_t4" else enginePreference,
            targetChapterIndices = targets
        ) { res ->
            if (res.isSuccess) {
                customSelectedIndices = null
                showChapterWorkbench = false
                primaryTab = StudioPrimaryTab.QUEUE
                selectedOrderTab = AudioOrderTab.RUNNING
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("语音合成台", fontWeight = FontWeight.Bold)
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
                            onClick = {
                                viewModel.refreshAudioJobs(refreshFromDrive = false)
                                selectedBook?.let { viewModel.refreshBookAudioStatus(it.id, refreshRemote = true) }
                            },
                            enabled = !isLoading
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MewcpWarmWood
                                )
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = "刷新状态")
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            if (isApproved && primaryTab == StudioPrimaryTab.CREATE && selectedBook != null) {
                StudioStickyDispatchBar(
                    modelShort = activeModelOpt.shortBadge,
                    isQwen3 = activeModelOpt.id == CloudTtsModels.QWEN3_TTS,
                    targetCount = effectiveTargets.size,
                    estimatedCu = estimatedCuForTargets,
                    isCreating = isCreating,
                    onOpenModelPicker = { showModelPicker = true },
                    onSubmit = { submitTargets(effectiveTargets) }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
        ) {
            if (!isApproved) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = null, tint = MewcpWarmWood, modifier = Modifier.size(36.dp))
                            Text("合成台已锁定（需服务端审批）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                text = "请先前往「我的 → 云端连接」绑定你的 VPS 并完成 SSH 设备审批，即可远程调度 Colab 显卡压制语音。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                return@Column
            }

            // 1. Compact Single-Row Colab Status Pill (replaces bulky hero dashboard!)
            CompactColabStatusBar(
                status = colabStatus,
                hasActiveJob = hasActiveJob,
                nowMs = nowMs,
                isStopping = isStopping,
                onOpenDetails = { showTelemetrySheet = true },
                onEmergencyStop = { viewModel.stopColabNow() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )

            Spacer(Modifier.height(10.dp))

            // 2. Scheme A Dual Segmented Tabs: [制作音频] | [任务队列]
            StudioSegmentedTabs(
                selectedTab = primaryTab,
                runningJobsCount = runningJobsCount,
                totalJobsCount = jobs.size,
                onSelectTab = { primaryTab = it },
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            Spacer(Modifier.height(12.dp))

            // 3. Tab Body
            AnimatedContent(
                targetState = primaryTab,
                transitionSpec = {
                    val forward = targetState.ordinal > initialState.ordinal
                    (slideInHorizontally(
                        animationSpec = tween(AppMotionSpec.TAB_SWITCH_MS, easing = AppMotionSpec.EMPHASIZED_DECEL),
                        initialOffsetX = { w -> ((if (forward) 1 else -1) * w * 0.08f).roundToInt() }
                    ) + fadeIn(tween(AppMotionSpec.TAB_SWITCH_MS))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(180, easing = AppMotionSpec.EMPHASIZED_ACCEL),
                            targetOffsetX = { w -> ((if (forward) -1 else 1) * w * 0.05f).roundToInt() }
                        ) + fadeOut(tween(150)))
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                label = "studio_tab_content"
            ) { currentTab ->
                when (currentTab) {
                    StudioPrimaryTab.CREATE -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (cloudBooks.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "暂无云端书籍",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(18.dp)
                                    )
                                }
                            } else if (selectedBook != null) {
                                // Card 1: Clean Book Card with per-model progress bar
                                CompactBookHeroCard(
                                    book = selectedBook,
                                    audioStatus = selectedAudioStatus,
                                    onChangeBook = { showBookPicker = true }
                                )

                                // Card 2: Chapter Range Card + Scheme C Chapter Workbench Entry
                                CompactChapterSelectionCard(
                                    book = selectedBook,
                                    audioStatus = selectedAudioStatus,
                                    startChapterIndex = startChapterIndex,
                                    desiredCount = desiredCount,
                                    recommendationCount = recommendation.recommendedCount,
                                    remainingMissingCount = rangeBatchPlan.remainingMissingCount,
                                    skippedInRangeCount = rangeBatchPlan.skippedInRange.size,
                                    effectiveTargets = effectiveTargets,
                                    isCustomMode = customSelectedIndices != null,
                                    isLoadingStatus = isLoadingAudioStatus,
                                    onSelectPresetCount = { cnt ->
                                        customSelectedIndices = null
                                        desiredCount = cnt
                                    },
                                    onResetCustom = { customSelectedIndices = null },
                                    onOpenCustomCountDialog = { showCustomCountDialog = true },
                                    onOpenWorkbench = { showChapterWorkbench = true }
                                )

                                // Card 3: Single-Line Model & Voice Card (opens clean picker sheet)
                                CompactModelSummaryCard(
                                    selectedTtsModel = selectedTtsModel,
                                    enginePreference = enginePreference,
                                    onClick = { showModelPicker = true }
                                )
                            }

                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    StudioPrimaryTab.QUEUE -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding()
                        ) {
                            // Filter row + Clear button
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    AudioOrderTab.entries.forEach { tab ->
                                        val count = tabCounts[tab] ?: 0
                                        val isSel = selectedOrderTab == tab
                                        FilterChip(
                                            selected = isSel,
                                            onClick = { selectedOrderTab = tab },
                                            label = {
                                                Text(
                                                    text = "${tab.label} $count",
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium
                                                )
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = MewcpMidnightBlue,
                                                selectedLabelColor = Color.White
                                            ),
                                            modifier = Modifier.height(34.dp)
                                        )
                                    }
                                }
                                if (clearableCount > 0) {
                                    IconButton(onClick = { showClearDialog = true }) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteSweep,
                                            contentDescription = "清理记录",
                                            tint = DangerRed,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(8.dp))

                            if (filteredJobs.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = when (selectedOrderTab) {
                                            AudioOrderTab.RUNNING -> "暂无运行中任务"
                                            AudioOrderTab.COMPLETED -> "暂无已完成记录"
                                            AudioOrderTab.FAILED -> "暂无失败记录"
                                            AudioOrderTab.ALL -> "暂无压制记录"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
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
                                    item { Spacer(Modifier.height(12.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ==================== Bottom Sheets & Dialogs ====================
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

    if (showChapterWorkbench && selectedBook != null) {
        ChapterAudioWorkbenchSheet(
            book = selectedBook,
            audioStatus = selectedAudioStatus,
            activeQueuedIndices = activeQueuedIndices,
            recommendation = recommendation,
            rangeBatchPlan = rangeBatchPlan,
            startChapterIndex = startChapterIndex,
            desiredCount = desiredCount,
            customSelectedIndices = customSelectedIndices,
            selectedTtsModel = selectedTtsModel,
            isLoadingAudioStatus = isLoadingAudioStatus,
            isDeletingAudio = isDeletingAudio,
            isCreatingJob = isCreating,
            onStartChapterChange = { startChapterIndex = it },
            onDesiredCountChange = { desiredCount = it },
            onCustomSelectedChange = { customSelectedIndices = it },
            onOpenModelPicker = { showModelPicker = true },
            onRefreshAudioStatus = { viewModel.refreshBookAudioStatus(selectedBook.id, refreshRemote = true) },
            onDeleteChapterAudios = { indices, deleteCloud ->
                viewModel.deleteChapterAudios(selectedBook.id, indices, deleteCloudToo = deleteCloud)
            },
            onDirectSubmit = { targets -> submitTargets(targets) },
            onDismiss = { showChapterWorkbench = false }
        )
    }

    if (showModelPicker) {
        ModelAndEnginePickerSheet(
            selectedTtsModel = selectedTtsModel,
            enginePreference = enginePreference,
            vllmCacheReady = colabStatus?.vllmCacheReady == true,
            onSelectModel = { modelId ->
                selectedTtsModel = modelId
                viewModel.setCloudTtsModel(modelId)
            },
            onSelectEngine = { enginePreference = it },
            onDismiss = { showModelPicker = false }
        )
    }

    if (showTelemetrySheet) {
        ColabTelemetryDetailSheet(
            status = colabStatus,
            hasActiveJob = hasActiveJob,
            nowMs = nowMs,
            isStopping = isStopping,
            onEmergencyStop = { viewModel.stopColabNow() },
            onDismiss = { showTelemetrySheet = false }
        )
    }

    if (showCustomCountDialog) {
        var input by remember { mutableStateOf(desiredCount.toString()) }
        AlertDialog(
            onDismissRequest = { showCustomCountDialog = false },
            title = { Text("自定义压制章数") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter { c -> c.isDigit() }.take(4) },
                    label = { Text("从第 ${startChapterIndex + 1} 章起新压章数") },
                    suffix = { Text("章") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val n = input.toIntOrNull()
                        if (n != null && n > 0) {
                            customSelectedIndices = null
                            desiredCount = n.coerceAtMost(max(1, rangeBatchPlan.remainingMissingCount))
                        }
                        showCustomCountDialog = false
                    }
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showCustomCountDialog = false }) { Text("取消") }
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清理历史压制记录") },
            text = {
                Text("确定清空当前分栏下 $clearableCount 条历史记录吗？（仅删除任务日志，已压制好的音频不会受影响）")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearAudioJobs(clearableStatuses)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) { Text("确认清理") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun CompactColabStatusBar(
    status: ColabUsageStatusDto?,
    hasActiveJob: Boolean,
    nowMs: Long,
    isStopping: Boolean,
    onOpenDetails: () -> Unit,
    onEmergencyStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val balance = status?.balanceUnits
    val activeGpus = status?.activeAssignments ?: 0
    val isBusy = status?.dispatcherBusy == true
    val isWarm = status?.warmSessionActive == true && !isBusy
    val idleRemainSec = ((status?.idleShutdownAt ?: 0L) - nowMs).coerceAtLeast(0L) / 1000L
    val canStop = activeGpus > 0 || isBusy || hasActiveJob || isWarm
    val estQwen3Hours = status?.estimatedHoursQwen3T4 ?: balance?.let { it / 0.277 }

    val dotColor = when {
        isBusy -> MewcpBellGold
        isWarm -> MewcpCatEarBlush
        activeGpus > 0 -> DangerRed
        else -> EmeraldOnline
    }
    val statusText = when {
        isBusy -> {
            val rateStr = String.format(Locale.US, "%.2f/hr", status?.usageRatePerHr ?: status?.lastT4Rate ?: 1.32)
            val balStr = balance?.let { String.format(Locale.US, " · 余 %.1f CU", it) } ?: ""
            "压制中 · $rateStr$balStr"
        }
        isWarm -> {
            val balStr = balance?.let { String.format(Locale.US, " · 余 %.1f CU", it) } ?: ""
            "热机复用 ${idleRemainSec}s$balStr"
        }
        balance != null -> {
            val hrsStr = estQwen3Hours?.let { String.format(Locale.US, " · 约 %.0fh", it) } ?: ""
            String.format(Locale.US, "%.2f CU%s", balance, hrsStr)
        }
        else -> "正在连接算力状态…"
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .pressScaleFeedback(pressedScale = 0.98f)
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.horizontalGradient(listOf(MewcpMidnightBlue, Color(0xFF283B52))))
            .clickable(onClick = onOpenDetails)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("compact_colab_status_bar")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (canStop) {
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = DangerRed,
                    modifier = Modifier.clickable(enabled = !isStopping, onClick = onEmergencyStop)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (isStopping) "断开中" else "断卡",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "详情",
                style = MaterialTheme.typography.labelSmall,
                color = MewcpBellGold,
                fontWeight = FontWeight.SemiBold
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "算力详情",
                tint = MewcpBellGold,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun StudioSegmentedTabs(
    selectedTab: StudioPrimaryTab,
    runningJobsCount: Int,
    totalJobsCount: Int,
    onSelectTab: (StudioPrimaryTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val queueBadge = if (runningJobsCount > 0) runningJobsCount else totalJobsCount
    SlidingSegmentedControl(
        items = StudioPrimaryTab.entries.map { it.label },
        selectedIndex = selectedTab.ordinal,
        onSelect = { onSelectTab(StudioPrimaryTab.entries[it]) },
        height = 42.dp,
        outerPadding = 4.dp,
        cornerRadius = 12.dp,
        selectedTextColor = MewcpMidnightBlue,
        badgeCounts = listOf(0, queueBadge),
        badgeActiveColor = if (runningJobsCount > 0) Qwen3Accent else MaterialTheme.colorScheme.outlineVariant,
        itemTestTags = StudioPrimaryTab.entries.map { "studio_primary_tab_${it.name.lowercase()}" },
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
private fun CompactBookHeroCard(
    book: BookEntity,
    audioStatus: BookRepository.BookAudioStatusSnapshot?,
    onChangeBook: () -> Unit
) {
    val existing = audioStatus?.allDownloadedOrSynthesized ?: emptySet()
    val totalChapters = max(1, book.totalChapters)
    val doneCount = if (audioStatus != null) existing.size else book.audioChaptersCount
    val modelCounts = remember(audioStatus, existing) {
        var q3 = 0
        var c2 = 0
        for (idx in existing) {
            if (CloudTtsModels.isQwen3(
                    audioStatus?.chapterModelIds?.get(idx),
                    audioStatus?.chapterModelLabels?.get(idx),
                    audioStatus?.chapterVoiceLabels?.get(idx)
                )
            ) q3++ else c2++
        }
        q3 to c2
    }
    val q3Frac by animateFloatAsState(
        targetValue = (modelCounts.first.toFloat() / totalChapters).coerceIn(0f, 1f),
        animationSpec = tween(450, easing = AppMotionSpec.EMPHASIZED_DECEL),
        label = "studio_q3_frac"
    )
    val c2Frac by animateFloatAsState(
        targetValue = (modelCounts.second.toFloat() / totalChapters).coerceIn(0f, 1f - (modelCounts.first.toFloat() / totalChapters).coerceIn(0f, 1f)),
        animationSpec = tween(450, easing = AppMotionSpec.EMPHASIZED_DECEL),
        label = "studio_c2_frac"
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .pressScaleFeedback(pressedScale = 0.98f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onChangeBook)
            .testTag("studio_select_book_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = book.coverColorSeed,
                modifier = Modifier.size(width = 48.dp, height = 64.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${book.author.ifBlank { "佚名" }} · 读至第 ${book.currentChapterIndex + 1} 章",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // Multi-model audio coverage progress bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    if (q3Frac > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight(q3Frac)
                                .background(Qwen3Accent)
                        )
                    }
                    if (c2Frac > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight(c2Frac)
                                .background(CosyAccent)
                        )
                    }
                    val rest = (1f - q3Frac - c2Frac).coerceAtLeast(0f)
                    if (rest > 0f) {
                        Spacer(modifier = Modifier.weight(rest))
                    }
                }
                Text(
                    text = "已压 $doneCount/$totalChapters 章" +
                        if (doneCount > 0) "（Qwen3 ${modelCounts.first} · Cosy2 ${modelCounts.second}）" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MewcpWarmWood,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MewcpWarmWood.copy(alpha = 0.13f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.SwapHoriz, contentDescription = null, tint = MewcpWarmWood, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("换书", style = MaterialTheme.typography.labelMedium, color = MewcpWarmWood, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactChapterSelectionCard(
    book: BookEntity,
    audioStatus: BookRepository.BookAudioStatusSnapshot?,
    startChapterIndex: Int,
    desiredCount: Int,
    recommendationCount: Int,
    remainingMissingCount: Int,
    skippedInRangeCount: Int,
    effectiveTargets: List<Int>,
    isCustomMode: Boolean,
    isLoadingStatus: Boolean,
    onSelectPresetCount: (Int) -> Unit,
    onResetCustom: () -> Unit,
    onOpenCustomCountDialog: () -> Unit,
    onOpenWorkbench: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header row + Prominent Scheme C Chapter Workbench entry
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "压制章节",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isCustomMode) "自由多选模式" else "从第 ${startChapterIndex + 1} 章向后续压",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MewcpMidnightBlue.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, MewcpMidnightBlue.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenWorkbench)
                        .testTag("open_chapter_workbench_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.GridView, contentDescription = null, tint = MewcpMidnightBlue, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "章节地图 · 选章",
                            style = MaterialTheme.typography.labelMedium,
                            color = MewcpMidnightBlue,
                            fontWeight = FontWeight.Bold
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MewcpMidnightBlue,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Clean one-row quick chapter presets
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (recommendationCount > 0) {
                    val sel = !isCustomMode && desiredCount == recommendationCount
                    FilterChip(
                        selected = sel,
                        onClick = { onSelectPresetCount(recommendationCount) },
                        label = {
                            Text(
                                text = "推荐 ${recommendationCount} 章",
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = if (sel) Color.White else MewcpBellGold,
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MewcpWarmWood,
                            selectedLabelColor = Color.White
                        )
                    )
                }
                listOf(20, 50, 100).forEach { cnt ->
                    if (cnt != recommendationCount && cnt < remainingMissingCount) {
                        val sel = !isCustomMode && desiredCount == cnt
                        FilterChip(
                            selected = sel,
                            onClick = { onSelectPresetCount(cnt) },
                            label = { Text("$cnt 章") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MewcpWarmWood,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
                if (remainingMissingCount > 0) {
                    val sel = !isCustomMode && desiredCount >= remainingMissingCount
                    FilterChip(
                        selected = sel,
                        onClick = { onSelectPresetCount(remainingMissingCount) },
                        label = { Text("全压($remainingMissingCount)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MewcpWarmWood,
                            selectedLabelColor = Color.White
                        )
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = onOpenCustomCountDialog,
                    label = { Text("自定义") }
                )
            }

            // Single concise selection summary bar
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (effectiveTargets.isEmpty()) {
                    MewcpCatEarBlush.copy(alpha = 0.14f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isLoadingStatus) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    val summary = when {
                        effectiveTargets.isEmpty() -> "第 ${startChapterIndex + 1} 章起均已就绪"
                        isCustomMode -> "已选 ${effectiveTargets.size} 章（第 ${effectiveTargets.first() + 1} ~ ${effectiveTargets.last() + 1} 章）"
                        else -> {
                            val skipPart = if (skippedInRangeCount > 0) " · 跳过 $skippedInRangeCount 章" else ""
                            "新压 ${effectiveTargets.size} 章（第 ${effectiveTargets.first() + 1} ~ ${effectiveTargets.last() + 1} 章）$skipPart"
                        }
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    if (isCustomMode) {
                        TextButton(
                            onClick = onResetCustom,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text("重置", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactModelSummaryCard(
    selectedTtsModel: String,
    enginePreference: String,
    onClick: () -> Unit
) {
    val opt = remember(selectedTtsModel) { CloudTtsModels.optionFor(selectedTtsModel) }
    val isQwen3 = opt.id == CloudTtsModels.QWEN3_TTS
    val accent = if (isQwen3) Qwen3Accent else CosyAccent
    val engineSub = if (isQwen3) {
        "甜美桃子 2.0 · 标准 T4 秒抢 · 0.26 CU/h"
    } else {
        val tier = when (enginePreference) {
            "t4_vllm" -> "T4 vLLM"
            "t4_2x" -> "T4 双进程"
            "t4_1x" -> "T4 单进程"
            "l4_4x" -> "L4 四进程"
            else -> "四档动态最优"
        }
        "甜美少女音 · $tier"
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .pressScaleFeedback(pressedScale = 0.98f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("studio_model_summary_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = accent.copy(alpha = 0.13f)
            ) {
                Text(
                    text = if (isQwen3) "Q3" else "CV2",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = accent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = opt.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (opt.recommended) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = Qwen3Accent.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "推荐",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Qwen3Accent,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Text(
                    text = engineSub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "切换",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                fontWeight = FontWeight.SemiBold
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "切换模型",
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun StudioStickyDispatchBar(
    modelShort: String,
    isQwen3: Boolean,
    targetCount: Int,
    estimatedCu: Double,
    isCreating: Boolean,
    onOpenModelPicker: () -> Unit,
    onSubmit: () -> Unit
) {
    val accent = if (isQwen3) Qwen3Accent else CosyAccent
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenModelPicker)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "$modelShort ▾",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                    Text(
                        text = if (targetCount > 0) String.format(Locale.US, "预估 %.2f CU", estimatedCu) else "无需消耗",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Button(
                    onClick = onSubmit,
                    enabled = targetCount > 0 && !isCreating,
                    colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .pressScaleFeedback(enabled = targetCount > 0 && !isCreating, pressedScale = 0.97f)
                        .testTag("studio_submit_job_button")
                ) {
                    if (isCreating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在派发任务...")
                    } else {
                        Icon(Icons.Filled.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        AnimatedContent(
                            targetState = targetCount,
                            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                            label = "studio_submit_count_text"
                        ) { count ->
                            Text(
                                text = if (count == 0) "所选章节均已压制" else "开始压制 $count 章",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}
