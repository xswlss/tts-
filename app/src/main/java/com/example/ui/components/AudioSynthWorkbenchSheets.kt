package com.example.ui.components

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Speed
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.ChapterBatchPlan
import com.example.audio.SynthRecommendation
import com.example.data.local.BookEntity
import com.example.data.local.CloudTtsModels
import com.example.data.network.ColabUsageStatusDto
import com.example.data.repository.BookRepository
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

private const val WORKBENCH_PAGE_SIZE = 50
private val Qwen3Green = Color(0xFF2E7D32)
private val Qwen3DarkGreen = Color(0xFF1B5E20)
private val CosyIndigo = Color(0xFF3949AB)
private val CosyDarkIndigo = Color(0xFF283593)
private val QueuedBlue = Color(0xFF1976D2)
private val StopRed = Color(0xFFD32F2F)

/**
 * Scheme C Chapter Audio Workbench Sheet:
 * Full-height visual chapter selector & audio inventory manager.
 * Supports:
 *  - Grid (50/page) & Directory List views with search
 *  - Quick range presets OR free multi-select of any missing chapters
 *  - Per-chapter model inspection (Qwen3 1.7B vs CosyVoice2) & selective deletion
 *  - Sticky bottom action bar with model switcher & direct dispatch
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChapterAudioWorkbenchSheet(
    book: BookEntity,
    audioStatus: BookRepository.BookAudioStatusSnapshot?,
    activeQueuedIndices: Set<Int>,
    recommendation: SynthRecommendation,
    rangeBatchPlan: ChapterBatchPlan,
    startChapterIndex: Int,
    desiredCount: Int,
    customSelectedIndices: Set<Int>?,
    selectedTtsModel: String,
    isLoadingAudioStatus: Boolean,
    isDeletingAudio: Boolean,
    isCreatingJob: Boolean,
    onStartChapterChange: (Int) -> Unit,
    onDesiredCountChange: (Int) -> Unit,
    onCustomSelectedChange: (Set<Int>?) -> Unit,
    onOpenModelPicker: () -> Unit,
    onRefreshAudioStatus: () -> Unit,
    onDeleteChapterAudios: (List<Int>, Boolean) -> Unit,
    onDirectSubmit: (List<Int>) -> Unit,
    onDismiss: () -> Unit
) {
    val totalChapters = max(1, book.totalChapters)
    val existingIndices = remember(audioStatus) { audioStatus?.allDownloadedOrSynthesized ?: emptySet() }
    val localCachedIndices = remember(audioStatus) { audioStatus?.localCachedIndices ?: emptySet() }

    val modelCounts = remember(audioStatus, existingIndices) {
        var qwen3 = 0
        var cosy = 0
        for (idx in existingIndices) {
            if (CloudTtsModels.isQwen3(
                    audioStatus?.chapterModelIds?.get(idx),
                    audioStatus?.chapterModelLabels?.get(idx),
                    audioStatus?.chapterVoiceLabels?.get(idx)
                )
            ) {
                qwen3++
            } else {
                cosy++
            }
        }
        qwen3 to cosy
    }

    var isDirectoryView by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isFreeSelectMode by remember { mutableStateOf(customSelectedIndices != null) }
    var deleteMode by remember { mutableStateOf(false) }
    var selectedToDelete by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var inspectedChapterIdx by remember { mutableStateOf<Int?>(null) }
    var showCustomCountDialog by remember { mutableStateOf(false) }
    var currentPage by remember(book.id) {
        mutableIntStateOf((startChapterIndex / WORKBENCH_PAGE_SIZE).coerceAtLeast(0))
    }

    LaunchedEffect(existingIndices) {
        selectedToDelete = selectedToDelete.intersect(existingIndices)
        if (existingIndices.isEmpty() && deleteMode) deleteMode = false
        if (customSelectedIndices != null) {
            val cleaned = customSelectedIndices.filter { it !in existingIndices && it !in activeQueuedIndices }.toSet()
            if (cleaned.size != customSelectedIndices.size) {
                onCustomSelectedChange(cleaned.takeIf { it.isNotEmpty() })
            }
        }
    }

    val effectiveTargets: List<Int> = remember(isFreeSelectMode, customSelectedIndices, rangeBatchPlan) {
        if (isFreeSelectMode && customSelectedIndices != null) {
            customSelectedIndices.sorted()
        } else {
            rangeBatchPlan.targetIndices
        }
    }
    val effectiveTargetSet = remember(effectiveTargets) { effectiveTargets.toSet() }
    val activeModelOpt = remember(selectedTtsModel) { CloudTtsModels.optionFor(selectedTtsModel) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
                .navigationBarsPadding()
                .testTag("chapter_audio_workbench_sheet")
        ) {
            // 1. Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "章节压制工作台",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${book.title} · 已压 ${existingIndices.size}/$totalChapters 章",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onRefreshAudioStatus) {
                    if (isLoadingAudioStatus) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新章节状态", modifier = Modifier.size(20.dp))
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭")
                }
            }

            // 2. View Switch + Mode Switch + Model Inventory Legend
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ) {
                    Row(modifier = Modifier.padding(2.dp)) {
                        WorkbenchSmallTab(
                            selected = !isDirectoryView,
                            icon = Icons.Filled.GridView,
                            label = "网格",
                            onClick = { isDirectoryView = false }
                        )
                        WorkbenchSmallTab(
                            selected = isDirectoryView,
                            icon = Icons.Filled.FormatListBulleted,
                            label = "目录",
                            onClick = { isDirectoryView = true }
                        )
                    }
                }

                if (!deleteMode) {
                    FilterChip(
                        selected = isFreeSelectMode,
                        onClick = {
                            if (isFreeSelectMode) {
                                isFreeSelectMode = false
                                onCustomSelectedChange(null)
                            } else {
                                isFreeSelectMode = true
                                onCustomSelectedChange(effectiveTargets.toSet())
                            }
                        },
                        label = { Text(if (isFreeSelectMode) "自由多选中" else "自由多选", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MewcpBellGold.copy(alpha = 0.24f),
                            selectedLabelColor = Color(0xFF795500)
                        ),
                        modifier = Modifier.height(34.dp)
                    )
                }

                Spacer(Modifier.weight(1f))

                if (existingIndices.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            deleteMode = !deleteMode
                            if (!deleteMode) selectedToDelete = emptySet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = if (deleteMode) Icons.Filled.Check else Icons.Filled.DeleteOutline,
                            contentDescription = null,
                            tint = if (deleteMode) Qwen3Green else StopRed,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (deleteMode) "完成" else "删音频",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (deleteMode) Qwen3Green else StopRed,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Legend row
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LegendDot(Qwen3Green, "Qwen3 (${modelCounts.first})")
                LegendDot(CosyIndigo, "Cosy2 (${modelCounts.second})")
                LegendDot(MewcpBellGold, "待压 (${effectiveTargets.size})")
                if (activeQueuedIndices.isNotEmpty()) {
                    LegendDot(QueuedBlue, "排队 (${activeQueuedIndices.size})")
                }
            }

            Spacer(Modifier.height(8.dp))

            // 3. Context Toolbar: Delete Bar OR Quick Presets + Search
            if (deleteMode) {
                val pageStart = currentPage * WORKBENCH_PAGE_SIZE
                val pageEnd = min(totalChapters - 1, pageStart + WORKBENCH_PAGE_SIZE - 1)
                val pageDownloaded = (pageStart..pageEnd).filter { it in existingIndices }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "已选 ${selectedToDelete.size} 章",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                selectedToDelete = if (pageDownloaded.all { it in selectedToDelete }) {
                                    selectedToDelete - pageDownloaded.toSet()
                                } else {
                                    selectedToDelete + pageDownloaded
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) { Text("本页已压", style = MaterialTheme.typography.labelSmall) }
                        TextButton(
                            onClick = {
                                selectedToDelete = if (selectedToDelete.size == existingIndices.size) emptySet() else existingIndices
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Icon(Icons.Filled.SelectAll, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(2.dp))
                            Text("全选", style = MaterialTheme.typography.labelSmall)
                        }
                        Button(
                            onClick = { showDeleteConfirm = true },
                            enabled = selectedToDelete.isNotEmpty() && !isDeletingAudio,
                            colors = ButtonDefaults.buttonColors(containerColor = StopRed),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            if (isDeletingAudio) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                            } else {
                                Text("删除", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            } else {
                // Quick续压 presets row
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (recommendation.recommendedCount > 0) {
                        val sel = !isFreeSelectMode && desiredCount == recommendation.recommendedCount
                        QuickCountPill(
                            label = "推荐 ${recommendation.recommendedCount} 章",
                            selected = sel,
                            onClick = {
                                isFreeSelectMode = false
                                onCustomSelectedChange(null)
                                onDesiredCountChange(recommendation.recommendedCount)
                            }
                        )
                    }
                    listOf(20, 50, 100).forEach { cnt ->
                        if (cnt != recommendation.recommendedCount && cnt < rangeBatchPlan.remainingMissingCount) {
                            QuickCountPill(
                                label = "$cnt 章",
                                selected = !isFreeSelectMode && desiredCount == cnt,
                                onClick = {
                                    isFreeSelectMode = false
                                    onCustomSelectedChange(null)
                                    onDesiredCountChange(cnt)
                                }
                            )
                        }
                    }
                    if (rangeBatchPlan.remainingMissingCount > 0) {
                        QuickCountPill(
                            label = "剩余全压(${rangeBatchPlan.remainingMissingCount})",
                            selected = !isFreeSelectMode && desiredCount >= rangeBatchPlan.remainingMissingCount,
                            onClick = {
                                isFreeSelectMode = false
                                onCustomSelectedChange(null)
                                onDesiredCountChange(rangeBatchPlan.remainingMissingCount)
                            }
                        )
                    }
                    QuickCountPill(
                        label = "自定义数",
                        selected = false,
                        onClick = { showCustomCountDialog = true }
                    )
                    if (isFreeSelectMode && effectiveTargets.isNotEmpty()) {
                        QuickCountPill(
                            label = "清空已选",
                            selected = false,
                            onClick = { onCustomSelectedChange(emptySet()) }
                        )
                    }
                }
            }

            // Inspected downloaded chapter detail banner
            val inspIdx = inspectedChapterIdx
            if (!deleteMode && inspIdx != null && inspIdx in existingIndices) {
                val chTitle = audioStatus?.chapterTitles?.get(inspIdx)?.takeIf { it.isNotBlank() } ?: "第 ${inspIdx + 1} 章"
                val mId = audioStatus?.chapterModelIds?.get(inspIdx)
                val mLabel = CloudTtsModels.fullLabel(
                    mId,
                    audioStatus?.chapterModelLabels?.get(inspIdx),
                    audioStatus?.chapterVoiceLabels?.get(inspIdx)
                )
                val vLabel = audioStatus?.chapterVoiceLabels?.get(inspIdx)?.takeIf { it.isNotBlank() }
                    ?: CloudTtsModels.optionFor(mId).defaultVoiceLabel
                val isQ3 = CloudTtsModels.isQwen3(mId, mLabel, vLabel)
                val accent = if (isQ3) Qwen3Green else CosyIndigo
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accent.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "第 ${inspIdx + 1} 章 · $chTitle",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "模型：$mLabel · $vLabel · ${if (inspIdx in localCachedIndices) "本机已缓存" else "云端已压制"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { inspectedChapterIdx = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "关闭", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // 4. Main Content Area: Grid View OR Directory List View
            if (isDirectoryView) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索章节号或标题...", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "清空", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    val filteredIndices = remember(totalChapters, searchQuery, audioStatus) {
                        val q = searchQuery.trim().lowercase()
                        if (q.isEmpty()) {
                            (0 until totalChapters).toList()
                        } else {
                            (0 until totalChapters).filter { idx ->
                                val title = audioStatus?.chapterTitles?.get(idx).orEmpty().lowercase()
                                "${idx + 1}".contains(q) || title.contains(q)
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredIndices, key = { it }) { chIdx ->
                            val isDownloaded = chIdx in existingIndices
                            val isQueued = chIdx in activeQueuedIndices
                            val isPlanned = chIdx in effectiveTargetSet
                            val isCheckedDel = chIdx in selectedToDelete
                            val chTitle = audioStatus?.chapterTitles?.get(chIdx)?.takeIf { it.isNotBlank() } ?: "第 ${chIdx + 1} 章"
                            val isQ3 = isDownloaded && CloudTtsModels.isQwen3(
                                audioStatus?.chapterModelIds?.get(chIdx),
                                audioStatus?.chapterModelLabels?.get(chIdx),
                                audioStatus?.chapterVoiceLabels?.get(chIdx)
                            )
                            val modelShort = if (isQ3) "Qwen3 1.7B" else "CosyVoice2"
                            val dlColor = if (isQ3) Qwen3Green else CosyIndigo

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = when {
                                    deleteMode && isCheckedDel -> StopRed.copy(alpha = 0.14f)
                                    isPlanned -> MewcpBellGold.copy(alpha = 0.18f)
                                    isDownloaded -> dlColor.copy(alpha = 0.07f)
                                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f)
                                },
                                border = if (isPlanned || (deleteMode && isCheckedDel)) {
                                    BorderStroke(1.2.dp, if (deleteMode) StopRed else MewcpBellGold)
                                } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        handleTileTap(
                                            chIdx = chIdx,
                                            isDownloaded = isDownloaded,
                                            isQueued = isQueued,
                                            deleteMode = deleteMode,
                                            isFreeSelectMode = isFreeSelectMode,
                                            selectedToDelete = selectedToDelete,
                                            onSelectedToDeleteChange = { selectedToDelete = it },
                                            inspectedChapterIdx = inspectedChapterIdx,
                                            onInspectedChange = { inspectedChapterIdx = it },
                                            customSelected = customSelectedIndices,
                                            onCustomSelectedChange = onCustomSelectedChange,
                                            onStartChapterChange = onStartChapterChange
                                        )
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${chIdx + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(36.dp)
                                    )
                                    Text(
                                        text = chTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    when {
                                        deleteMode && isCheckedDel -> SmallStatusPill("待删", StopRed)
                                        isDownloaded -> SmallStatusPill(
                                            text = if (chIdx in localCachedIndices) "$modelShort·已下" else modelShort,
                                            color = dlColor
                                        )
                                        isQueued -> SmallStatusPill("排队中", QueuedBlue)
                                        isPlanned -> SmallStatusPill("本次压制", Color(0xFF9C6F00))
                                        else -> Text(
                                            text = if (isFreeSelectMode) "点击勾选" else "未压",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Grid View (50 chapters per page, 5 columns)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = when {
                            deleteMode -> "点击已压章节勾选删除"
                            isFreeSelectMode -> "自由多选模式：点任意未压章节单独勾选/取消；点已压章查看模型"
                            else -> "点未压章节设为起点（当前从第 ${startChapterIndex + 1} 章起）· 点已压章查看模型"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val totalPages = ((totalChapters - 1) / WORKBENCH_PAGE_SIZE) + 1
                    if (totalPages > 1) {
                        val clamped = currentPage.coerceIn(0, totalPages - 1)
                        if (clamped != currentPage) currentPage = clamped
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            for (p in 0 until totalPages) {
                                val pStart = p * WORKBENCH_PAGE_SIZE + 1
                                val pEnd = min(totalChapters, (p + 1) * WORKBENCH_PAGE_SIZE)
                                val pDone = ((p * WORKBENCH_PAGE_SIZE) until pEnd).count { it in existingIndices }
                                val sel = p == currentPage
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (sel) MewcpMidnightBlue else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.clickable { currentPage = p }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "$pStart-$pEnd",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                            color = if (sel) Color.White else MaterialTheme.colorScheme.onSurface
                                        )
                                        if (pDone > 0) {
                                            Spacer(Modifier.width(3.dp))
                                            Text(
                                                text = "✓$pDone",
                                                fontSize = 10.sp,
                                                color = if (sel) MewcpBellGold else Qwen3Green
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val pageStart = currentPage * WORKBENCH_PAGE_SIZE
                    val pageEndExclusive = min(totalChapters, pageStart + WORKBENCH_PAGE_SIZE)
                    val pageIndices = remember(pageStart, pageEndExclusive) { (pageStart until pageEndExclusive).toList() }

                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        pageIndices.chunked(5).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                rowItems.forEach { chIdx ->
                                    val isDownloaded = chIdx in existingIndices
                                    val isQueued = chIdx in activeQueuedIndices
                                    val isPlanned = chIdx in effectiveTargetSet
                                    val isCheckedDel = chIdx in selectedToDelete
                                    val isInspected = !deleteMode && inspectedChapterIdx == chIdx
                                    val isQ3 = isDownloaded && CloudTtsModels.isQwen3(
                                        audioStatus?.chapterModelIds?.get(chIdx),
                                        audioStatus?.chapterModelLabels?.get(chIdx),
                                        audioStatus?.chapterVoiceLabels?.get(chIdx)
                                    )
                                    val dlColor = if (isQ3) Qwen3Green else CosyIndigo
                                    val dlTextColor = if (isQ3) Qwen3DarkGreen else CosyDarkIndigo

                                    val bgColor = when {
                                        deleteMode && isCheckedDel -> StopRed.copy(alpha = 0.2f)
                                        isDownloaded -> dlColor.copy(alpha = if (isInspected) 0.24f else 0.13f)
                                        isQueued -> QueuedBlue.copy(alpha = 0.14f)
                                        isPlanned -> MewcpBellGold.copy(alpha = 0.24f)
                                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                    }
                                    val borderColor = when {
                                        deleteMode && isCheckedDel -> StopRed
                                        isInspected -> dlColor
                                        isPlanned -> MewcpBellGold
                                        isDownloaded -> dlColor.copy(alpha = 0.45f)
                                        isQueued -> QueuedBlue.copy(alpha = 0.45f)
                                        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = bgColor,
                                        border = BorderStroke(if (isPlanned || isCheckedDel || isInspected) 1.5.dp else 1.dp, borderColor),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 44.dp)
                                            .clickable {
                                                handleTileTap(
                                                    chIdx = chIdx,
                                                    isDownloaded = isDownloaded,
                                                    isQueued = isQueued,
                                                    deleteMode = deleteMode,
                                                    isFreeSelectMode = isFreeSelectMode,
                                                    selectedToDelete = selectedToDelete,
                                                    onSelectedToDeleteChange = { selectedToDelete = it },
                                                    inspectedChapterIdx = inspectedChapterIdx,
                                                    onInspectedChange = { inspectedChapterIdx = it },
                                                    customSelected = customSelectedIndices,
                                                    onCustomSelectedChange = onCustomSelectedChange,
                                                    onStartChapterChange = onStartChapterChange
                                                )
                                            }
                                            .testTag("workbench_tile_$chIdx")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 3.dp, vertical = 4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Row(
                                                horizontalArrangement = Arrangement.Center,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (deleteMode && isCheckedDel) {
                                                    Icon(Icons.Filled.DeleteOutline, null, tint = StopRed, modifier = Modifier.size(11.dp))
                                                    Spacer(Modifier.width(2.dp))
                                                } else if (isDownloaded) {
                                                    Icon(
                                                        imageVector = if (chIdx in localCachedIndices) Icons.Filled.DownloadDone else Icons.Filled.CloudDone,
                                                        contentDescription = null,
                                                        tint = dlColor,
                                                        modifier = Modifier.size(11.dp)
                                                    )
                                                    Spacer(Modifier.width(2.dp))
                                                } else if (isQueued) {
                                                    Icon(Icons.Filled.Schedule, null, tint = QueuedBlue, modifier = Modifier.size(11.dp))
                                                    Spacer(Modifier.width(2.dp))
                                                }
                                                Text(
                                                    text = "${chIdx + 1}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = if (isPlanned || isDownloaded) FontWeight.Bold else FontWeight.Normal,
                                                    color = when {
                                                        deleteMode && isCheckedDel -> StopRed
                                                        isDownloaded -> dlTextColor
                                                        else -> MaterialTheme.colorScheme.onSurface
                                                    },
                                                    maxLines = 1,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                            if (isDownloaded) {
                                                Text(
                                                    text = if (isQ3) "Q3" else "CV2",
                                                    fontSize = 9.sp,
                                                    lineHeight = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = dlTextColor.copy(alpha = 0.85f),
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                                repeat(5 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }

            // 5. Scheme C Sticky Bottom Action Bar: Model Switcher + Confirm / Direct Dispatch
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val modelAccent = if (activeModelOpt.id == CloudTtsModels.QWEN3_TTS) Qwen3Green else CosyIndigo
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = modelAccent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, modelAccent.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .height(44.dp)
                        .clickable { onOpenModelPicker() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${activeModelOpt.shortBadge} ▾",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = modelAccent
                        )
                    }
                }

                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.height(44.dp)
                ) {
                    Text("选好了", style = MaterialTheme.typography.labelMedium)
                }

                Button(
                    onClick = {
                        if (effectiveTargets.isNotEmpty()) {
                            onDirectSubmit(effectiveTargets)
                        }
                    },
                    enabled = effectiveTargets.isNotEmpty() && !isCreatingJob,
                    colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    if (isCreatingJob) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Icon(Icons.Filled.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (effectiveTargets.isEmpty()) "无待压章节" else "直接压 ${effectiveTargets.size} 章",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }

    if (showCustomCountDialog) {
        var input by remember { mutableStateOf(desiredCount.toString()) }
        AlertDialog(
            onDismissRequest = { showCustomCountDialog = false },
            title = { Text("输入要压制的章数") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter { c -> c.isDigit() }.take(4) },
                    label = { Text("章数（不限上限，连续产出不中断）") },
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
                            isFreeSelectMode = false
                            onCustomSelectedChange(null)
                            onDesiredCountChange(n.coerceAtMost(max(1, rangeBatchPlan.remainingMissingCount)))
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

    if (showDeleteConfirm && selectedToDelete.isNotEmpty()) {
        val sortedTargets = selectedToDelete.sorted()
        val hasLocal = sortedTargets.any { it in localCachedIndices }
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除所选 ${sortedTargets.size} 章音频？") },
            text = { Text("仅删除语音音轨（不影响小说正文），删除后可随时使用任意模型重新压制。") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteChapterAudios(sortedTargets, true)
                        selectedToDelete = emptySet()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StopRed)
                ) { Text("删云端+本地") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hasLocal) {
                        TextButton(
                            onClick = {
                                showDeleteConfirm = false
                                onDeleteChapterAudios(sortedTargets, false)
                                selectedToDelete = emptySet()
                            }
                        ) { Text("仅删本地缓存") }
                    }
                    TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
                }
            }
        )
    }
}

private fun handleTileTap(
    chIdx: Int,
    isDownloaded: Boolean,
    isQueued: Boolean,
    deleteMode: Boolean,
    isFreeSelectMode: Boolean,
    selectedToDelete: Set<Int>,
    onSelectedToDeleteChange: (Set<Int>) -> Unit,
    inspectedChapterIdx: Int?,
    onInspectedChange: (Int?) -> Unit,
    customSelected: Set<Int>?,
    onCustomSelectedChange: (Set<Int>?) -> Unit,
    onStartChapterChange: (Int) -> Unit
) {
    if (deleteMode) {
        if (isDownloaded) {
            onSelectedToDeleteChange(if (chIdx in selectedToDelete) selectedToDelete - chIdx else selectedToDelete + chIdx)
        }
        return
    }
    if (isDownloaded) {
        onInspectedChange(if (inspectedChapterIdx == chIdx) null else chIdx)
        return
    }
    if (isQueued) return
    if (isFreeSelectMode) {
        val cur = customSelected ?: emptySet()
        onCustomSelectedChange(if (chIdx in cur) cur - chIdx else cur + chIdx)
    } else {
        onStartChapterChange(chIdx)
    }
}

/**
 * Clean Model & Engine Picker Bottom Sheet (keeps main tab clutter-free).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelAndEnginePickerSheet(
    selectedTtsModel: String,
    enginePreference: String,
    vllmCacheReady: Boolean,
    onSelectModel: (String) -> Unit,
    onSelectEngine: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .testTag("model_and_engine_picker_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("选择云端语音模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "切换后立即生效，并同步保存为默认压制模型",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭")
                }
            }

            CloudTtsModels.all.forEach { opt ->
                val isSelected = selectedTtsModel == opt.id
                val accent = if (opt.id == CloudTtsModels.QWEN3_TTS) Qwen3Green else CosyIndigo
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) accent.copy(alpha = 0.11f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectModel(opt.id) }
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = opt.label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) accent else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.width(6.dp))
                            if (opt.recommended) {
                                SmallStatusPill("主力推荐", Qwen3Green)
                            }
                            Spacer(Modifier.weight(1f))
                            if (isSelected) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                            }
                        }
                        Text(
                            text = opt.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = opt.speedHighlight,
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (selectedTtsModel == CloudTtsModels.COSYVOICE2) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Text(
                    text = "CosyVoice2 算力档位",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "auto" to "动态最优",
                        "t4_vllm" to "T4 vLLM",
                        "t4_2x" to "T4 双进程",
                        "t4_1x" to "T4 单进程",
                        "l4_4x" to "L4 四进程"
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = enginePreference == key,
                            onClick = { onSelectEngine(key) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CosyIndigo.copy(alpha = 0.14f),
                                selectedLabelColor = CosyIndigo
                            )
                        )
                    }
                }
                val vllmHint = if (vllmCacheReady) "vLLM 快照已就绪" else "未建快照时自动回落双进程"
                Text(
                    text = "当前策略：$vllmHint · L4 缺卡 60s 自动切回 T4。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = MewcpMidnightBlue),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Text("确认使用", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/**
 * Full Colab Telemetry & Emergency Stop Detail Drawer (opened from the top compact status pill).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColabTelemetryDetailSheet(
    status: ColabUsageStatusDto?,
    hasActiveJob: Boolean,
    nowMs: Long,
    isStopping: Boolean,
    onEmergencyStop: () -> Unit,
    onDismiss: () -> Unit
) {
    val balance = status?.balanceUnits
    val progress = ((balance ?: 0.0) / 200.0).toFloat().coerceIn(0f, 1f)
    val activeGpus = status?.activeAssignments ?: 0
    val isBusy = status?.dispatcherBusy == true
    val isWarm = status?.warmSessionActive == true && !isBusy
    val idleRemainSec = ((status?.idleShutdownAt ?: 0L) - nowMs).coerceAtLeast(0L) / 1000L
    val canEmergencyStop = activeGpus > 0 || isBusy || hasActiveJob || isWarm
    val estQwen3Hours = status?.estimatedHoursQwen3T4 ?: balance?.let { it / 0.277 }
    val estT4VllmHours = status?.estimatedHoursT4Vllm ?: status?.estimatedHoursVllm ?: balance?.let { it / 0.56 }
    val estL4Hours = status?.estimatedHoursL4 ?: balance?.let { it / 1.35 }
    val lastT4Rate = status?.lastT4Rate ?: 1.32
    val lastL4Rate = status?.lastL4Rate ?: 2.73
    val l4CooldownRemainMin = ((status?.l4CooldownUntil ?: 0L) - nowMs).coerceAtLeast(0L) / 60_000L
    val isL4Cooling = (status?.l4CooldownUntil ?: 0L) > nowMs

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Brush.linearGradient(listOf(MewcpMidnightBlue, Color(0xFF283B52))))
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Google Colab 算力详情",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                isBusy -> "显卡压制中"
                                isWarm -> "热机待命 ${idleRemainSec}s"
                                activeGpus > 0 -> "在线 $activeGpus 卡"
                                else -> "空闲 0.00/hr"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isBusy || isWarm) MewcpBellGold else EmeraldOnline,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = balance?.let { String.format(Locale.US, "%.2f", it) } ?: "--",
                            fontSize = 32.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MewcpBellGold
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "CU / 200.00",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.72f),
                            modifier = Modifier.padding(bottom = 4.dp)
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TelemetryMiniBox(
                            icon = Icons.Filled.AutoAwesome,
                            tint = EmeraldOnline,
                            title = "Qwen3 1.7B",
                            value = estQwen3Hours?.let { String.format(Locale.US, "≈%.0fh", it) } ?: "--",
                            sub = String.format(Locale.US, "T4 %.2f/hr", lastT4Rate),
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMiniBox(
                            icon = Icons.Filled.Bolt,
                            tint = MewcpBellGold,
                            title = "Cosy vLLM",
                            value = estT4VllmHours?.let { String.format(Locale.US, "≈%.0fh", it) } ?: "--",
                            sub = if (status?.vllmCacheReady == true) "快照就绪" else "待建快照",
                            modifier = Modifier.weight(1f)
                        )
                        TelemetryMiniBox(
                            icon = Icons.Filled.Speed,
                            tint = MewcpCatEarBlush,
                            title = "Cosy L4",
                            value = estL4Hours?.let { String.format(Locale.US, "≈%.0fh", it) } ?: "--",
                            sub = String.format(Locale.US, "%.2f/hr", lastL4Rate),
                            modifier = Modifier.weight(1f)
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
                        text = "L4 冷却中（剩 ${l4CooldownRemainMin + 1} 分钟）：${status?.l4CooldownReason ?: "缺卡或费率高"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF8C6200),
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Text(
                text = "保护机制：任务持续产出新章节时不会中途掐断；仅在 15 分钟无有效产出、连续失败或空闲 5 分钟后自动断开显卡防空烧。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    onEmergencyStop()
                    onDismiss()
                },
                enabled = canEmergencyStop && !isStopping,
                colors = ButtonDefaults.buttonColors(containerColor = StopRed),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (canEmergencyStop) "紧急断开任务并释放显卡" else "当前无显卡占用",
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun WorkbenchSmallTab(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
        shadowElevation = if (selected) 1.dp else 0.dp,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MewcpMidnightBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MewcpMidnightBlue else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(4.dp))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun QuickCountPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MewcpWarmWood else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun SmallStatusPill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.14f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun TelemetryMiniBox(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    title: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.09f),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text(title, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.85f), maxLines = 1)
            }
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = tint)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f), maxLines = 1)
        }
    }
}
