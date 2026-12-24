package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SelectAll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.AudioSynthRecommender
import com.example.audio.ChapterBatchPlan
import com.example.audio.SynthRecommendation
import com.example.data.local.BookEntity
import com.example.data.local.CloudTtsModels
import com.example.data.local.ReadingActivitySessionEntity
import com.example.data.network.AudioSynthJobDto
import com.example.data.repository.BookRepository
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.viewmodel.MainViewModel
import kotlin.math.max
import kotlin.math.min

private const val CHAPTER_PAGE_SIZE = 50

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioSynthChapterSection(
    book: BookEntity,
    audioStatus: BookRepository.BookAudioStatusSnapshot?,
    isLoadingAudioStatus: Boolean,
    isDeletingAudio: Boolean,
    activeJobs: List<AudioSynthJobDto>,
    sessions: List<ReadingActivitySessionEntity>,
    speechRate: Float,
    remainingCuBalance: Double?,
    startChapterIndex: Int,
    onStartChapterChange: (Int) -> Unit,
    desiredCount: Int,
    onDesiredCountChange: (Int) -> Unit,
    onRefreshAudioStatus: () -> Unit,
    onDeleteChapterAudios: (chapterIndices: List<Int>, deleteCloudToo: Boolean) -> Unit,
    onPlanUpdated: (ChapterBatchPlan, SynthRecommendation) -> Unit
) {
    val totalChapters = max(1, book.totalChapters)
    val existingAudioIndices = remember(audioStatus) {
        audioStatus?.allDownloadedOrSynthesized ?: emptySet()
    }
    val localCachedIndices = remember(audioStatus) {
        audioStatus?.localCachedIndices ?: emptySet()
    }
    val activeQueuedIndices = remember(activeJobs, book.id) {
        AudioSynthRecommender.collectActiveQueuedChapters(activeJobs, book.id)
    }

    val recommendation = remember(
        book.id,
        book.totalChapters,
        book.totalWordCount,
        sessions,
        speechRate,
        existingAudioIndices,
        activeQueuedIndices,
        startChapterIndex,
        remainingCuBalance
    ) {
        AudioSynthRecommender.recommendSweetSpot(
            book = book,
            sessions = sessions,
            speechRate = speechRate,
            existingAudioIndices = existingAudioIndices,
            activeQueuedIndices = activeQueuedIndices,
            startChapterIndex = startChapterIndex,
            remainingCuBalance = remainingCuBalance
        )
    }

    val batchPlan = remember(
        totalChapters,
        startChapterIndex,
        desiredCount,
        existingAudioIndices,
        activeQueuedIndices
    ) {
        AudioSynthRecommender.computeChapterBatchPlan(
            totalChapters = totalChapters,
            startChapterIndex = startChapterIndex,
            desiredCount = desiredCount,
            existingAudioIndices = existingAudioIndices,
            activeQueuedIndices = activeQueuedIndices
        )
    }

    LaunchedEffect(batchPlan, recommendation) {
        onPlanUpdated(batchPlan, recommendation)
    }

    var customInputText by remember(book.id) { mutableStateOf(desiredCount.toString()) }
    LaunchedEffect(desiredCount) {
        if (customInputText.toIntOrNull() != desiredCount) {
            customInputText = if (desiredCount > 0) desiredCount.toString() else ""
        }
    }

    var chapterGridExpanded by rememberSaveable(book.id) { mutableStateOf(false) }
    var deleteManageMode by remember(book.id) { mutableStateOf(false) }
    var selectedToDelete by remember(book.id) { mutableStateOf<Set<Int>>(emptySet()) }
    var inspectedChapterIdx by remember(book.id) { mutableStateOf<Int?>(null) }
    var showDeleteConfirmDialog by remember(book.id) { mutableStateOf(false) }
    val modelCounts = remember(audioStatus, existingAudioIndices) {
        var qwen3 = 0
        var cosy = 0
        for (idx in existingAudioIndices) {
            val mId = audioStatus?.chapterModelIds?.get(idx)
            val mLbl = audioStatus?.chapterModelLabels?.get(idx)
            val vLbl = audioStatus?.chapterVoiceLabels?.get(idx)
            if (CloudTtsModels.isQwen3(mId, mLbl, vLbl)) qwen3++ else cosy++
        }
        qwen3 to cosy
    }
    var currentPage by remember(book.id) {
        mutableIntStateOf((startChapterIndex / CHAPTER_PAGE_SIZE).coerceAtLeast(0))
    }

    // Keep selected deletion set clean if audio inventory changes
    LaunchedEffect(existingAudioIndices) {
        selectedToDelete = selectedToDelete.intersect(existingAudioIndices)
        if (existingAudioIndices.isEmpty() && deleteManageMode) {
            deleteManageMode = false
        }
    }

    val presets = remember(recommendation.recommendedCount, batchPlan.remainingMissingCount) {
        val list = mutableListOf<Pair<String, Int>>()
        if (recommendation.recommendedCount > 0) {
            list += "✨ 推荐 ${recommendation.recommendedCount} 章" to recommendation.recommendedCount
        }
        listOf(10, 30, 50, 100).forEach { cnt ->
            if (cnt != recommendation.recommendedCount && cnt < batchPlan.remainingMissingCount) {
                list += "$cnt 章" to cnt
            }
        }
        if (batchPlan.remainingMissingCount > 0) {
            list += "剩余全部 (${batchPlan.remainingMissingCount}章)" to batchPlan.remainingMissingCount
        }
        list
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Personalized Sweet-Spot Recommendation Banner
        if (recommendation.recommendedCount > 0) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, MewcpBellGold.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDesiredCountChange(recommendation.recommendedCount) }
                    .testTag("synth_sweet_spot_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MewcpBellGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "甜品点推荐：${recommendation.recommendedCount} 章",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = recommendation.reasonText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (desiredCount == recommendation.recommendedCount) {
                        Text(
                            text = "已选中",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // 2. Quick Presets + Unlimited Custom Chapter Count
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { (label, cnt) ->
                val selected = desiredCount == cnt
                FilterChip(
                    selected = selected,
                    onClick = { onDesiredCountChange(cnt) },
                    label = {
                        Text(
                            text = label,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("synth_preset_$cnt")
                )
            }
        }

        // Custom numeric count + Start chapter chip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = customInputText,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(4)
                    customInputText = digits
                    val parsed = digits.toIntOrNull()
                    if (parsed != null && parsed > 0) {
                        onDesiredCountChange(parsed.coerceAtMost(max(1, batchPlan.remainingMissingCount)))
                    }
                },
                label = { Text("自定义章数（不限上限）") },
                suffix = { Text("章") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("synth_custom_count_input")
            )

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .clickable {
                        onStartChapterChange(book.currentChapterIndex.coerceIn(0, totalChapters - 1))
                    }
                    .testTag("synth_start_chapter_chip")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "起始章",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "第 ${startChapterIndex + 1} 章",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 3. Anti-Duplicate Target Preview Strip
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (batchPlan.targetIndices.isEmpty()) {
                MewcpCatEarBlush.copy(alpha = 0.16f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (batchPlan.targetIndices.isEmpty()) Icons.Filled.CheckCircle else Icons.Filled.GraphicEq,
                    contentDescription = null,
                    tint = if (batchPlan.targetIndices.isEmpty()) MewcpCatEarBlush else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                val summary = if (batchPlan.targetIndices.isEmpty()) {
                    "第 ${startChapterIndex + 1} 章起的所有章节均已压制或正在队列中，已防重拦截喵~"
                } else {
                    val firstNum = batchPlan.targetIndices.first() + 1
                    val lastNum = batchPlan.targetIndices.last() + 1
                    val skipPart = if (batchPlan.skippedInRange.isNotEmpty()) {
                        " · 自动跳过 ${batchPlan.skippedInRange.size} 章已压"
                    } else ""
                    "本次新压 ${batchPlan.targetIndices.size} 章（第 $firstNum ~ $lastNum 章）$skipPart"
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        // 4. Visualized Downloaded / Synthesized Chapters Panel + Selective Audio Delete
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { chapterGridExpanded = !chapterGridExpanded }
                            .padding(vertical = 4.dp)
                            .testTag("toggle_chapter_audio_grid"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DownloadDone,
                            contentDescription = null,
                            tint = Color(0xFF2E7D32),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "已压/已下 ${existingAudioIndices.size} / $totalChapters 章",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (isLoadingAudioStatus) {
                            Spacer(Modifier.width(6.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                strokeWidth = 1.8.dp
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = if (chapterGridExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (chapterGridExpanded) "收起章节分布" else "展开查看已下章节",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = onRefreshAudioStatus,
                        modifier = Modifier.testTag("refresh_chapter_audio_status")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "刷新已压章节状态",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    if (existingAudioIndices.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                deleteManageMode = !deleteManageMode
                                if (deleteManageMode) {
                                    chapterGridExpanded = true
                                } else {
                                    selectedToDelete = emptySet()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("toggle_delete_audio_mode")
                        ) {
                            Icon(
                                imageVector = if (deleteManageMode) Icons.Filled.Close else Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                tint = if (deleteManageMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = if (deleteManageMode) "完成" else "管理音频",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (deleteManageMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = chapterGridExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Legend & per-model inventory summary
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ChapterLegendChip(color = Color(0xFF2E7D32), label = "Qwen3 1.7B (${modelCounts.first})")
                            ChapterLegendChip(color = Color(0xFF3949AB), label = "CosyVoice2 (${modelCounts.second})")
                            ChapterLegendChip(color = MewcpBellGold, label = "本次将压")
                            ChapterLegendChip(color = Color(0xFF1976D2), label = "排队中")
                        }
                        Text(
                            text = if (deleteManageMode) "点击已下章节勾选删除" else "点已压章节可查看生成模型 · 点未压章可设起点",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Inspected downloaded chapter model detail bar
                        val inspIdx = inspectedChapterIdx
                        if (!deleteManageMode && inspIdx != null && inspIdx in existingAudioIndices) {
                            val chTitle = audioStatus?.chapterTitles?.get(inspIdx)?.takeIf { it.isNotBlank() } ?: "第 ${inspIdx + 1} 章"
                            val chModelId = audioStatus?.chapterModelIds?.get(inspIdx)
                            val chModelLabel = CloudTtsModels.fullLabel(
                                chModelId,
                                audioStatus?.chapterModelLabels?.get(inspIdx),
                                audioStatus?.chapterVoiceLabels?.get(inspIdx)
                            )
                            val chVoice = audioStatus?.chapterVoiceLabels?.get(inspIdx)?.takeIf { it.isNotBlank() }
                                ?: CloudTtsModels.optionFor(chModelId).defaultVoiceLabel
                            val isLocalCached = inspIdx in localCachedIndices
                            val isQwen3Tile = CloudTtsModels.isQwen3(chModelId, chModelLabel, chVoice)
                            val accent = if (isQwen3Tile) Color(0xFF2E7D32) else Color(0xFF3949AB)
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = accent.copy(alpha = 0.10f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("inspected_chapter_model_card")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "第 ${inspIdx + 1} 章 · $chTitle",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "下载模型：$chModelLabel · $chVoice · ${if (isLocalCached) "本机已缓存" else "云端已压制"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = accent,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { inspectedChapterIdx = null },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "关闭详情",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Delete mode toolbar
                        if (deleteManageMode) {
                            val pageStart = currentPage * CHAPTER_PAGE_SIZE
                            val pageEnd = min(totalChapters - 1, pageStart + CHAPTER_PAGE_SIZE - 1)
                            val pageDownloaded = (pageStart..pageEnd).filter { it in existingAudioIndices }

                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "已选 ${selectedToDelete.size} 章",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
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
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        modifier = Modifier.testTag("select_page_downloaded_audio")
                                    ) {
                                        Text("本页已下", style = MaterialTheme.typography.labelSmall)
                                    }
                                    TextButton(
                                        onClick = {
                                            selectedToDelete = if (selectedToDelete.size == existingAudioIndices.size) {
                                                emptySet()
                                            } else {
                                                existingAudioIndices
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        modifier = Modifier.testTag("select_all_downloaded_audio")
                                    ) {
                                        Icon(Icons.Filled.SelectAll, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(2.dp))
                                        Text("全选", style = MaterialTheme.typography.labelSmall)
                                    }
                                    Button(
                                        onClick = { showDeleteConfirmDialog = true },
                                        enabled = selectedToDelete.isNotEmpty() && !isDeletingAudio,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error,
                                            contentColor = MaterialTheme.colorScheme.onError
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 34.dp)
                                            .testTag("confirm_delete_selected_audio_button")
                                    ) {
                                        if (isDeletingAudio) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onError
                                            )
                                        } else {
                                            Text("删除", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                        }

                        // Page selector for large books (50 chapters per page)
                        val totalPages = ((totalChapters - 1) / CHAPTER_PAGE_SIZE) + 1
                        if (totalPages > 1) {
                            val clampedPage = currentPage.coerceIn(0, totalPages - 1)
                            if (clampedPage != currentPage) currentPage = clampedPage
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                for (p in 0 until totalPages) {
                                    val pStart = p * CHAPTER_PAGE_SIZE + 1
                                    val pEnd = min(totalChapters, (p + 1) * CHAPTER_PAGE_SIZE)
                                    val pDownloadedCount = ((p * CHAPTER_PAGE_SIZE) until pEnd).count { it in existingAudioIndices }
                                    val selected = p == currentPage
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 34.dp)
                                            .clickable { currentPage = p }
                                            .testTag("chapter_page_tab_$p")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "$pStart-$pEnd",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onPrimary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                }
                                            )
                                            if (pDownloadedCount > 0) {
                                                Spacer(Modifier.width(3.dp))
                                                Text(
                                                    text = "✓$pDownloadedCount",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (selected) MewcpBellGold else Color(0xFF2E7D32),
                                                    fontSize = 10.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 5-column chapter pills for current page
                        val pageStart = currentPage * CHAPTER_PAGE_SIZE
                        val pageEndExclusive = min(totalChapters, pageStart + CHAPTER_PAGE_SIZE)
                        val targetSet = remember(batchPlan.targetIndices) { batchPlan.targetIndices.toSet() }
                        val pageIndices = remember(pageStart, pageEndExclusive) {
                            (pageStart until pageEndExclusive).toList()
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            pageIndices.chunked(5).forEach { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    rowItems.forEach { chIdx ->
                                        val isDownloaded = chIdx in existingAudioIndices
                                        val isQueued = chIdx in activeQueuedIndices
                                        val isPlanned = chIdx in targetSet
                                        val isCheckedDelete = chIdx in selectedToDelete
                                        val isInspected = !deleteManageMode && inspectedChapterIdx == chIdx
                                        val isQwen3Chapter = isDownloaded && CloudTtsModels.isQwen3(
                                            audioStatus?.chapterModelIds?.get(chIdx),
                                            audioStatus?.chapterModelLabels?.get(chIdx),
                                            audioStatus?.chapterVoiceLabels?.get(chIdx)
                                        )
                                        val downloadedColor = if (isQwen3Chapter) Color(0xFF2E7D32) else Color(0xFF3949AB)
                                        val downloadedTextColor = if (isQwen3Chapter) Color(0xFF1B5E20) else Color(0xFF283593)

                                        val bgColor = when {
                                            deleteManageMode && isCheckedDelete -> MaterialTheme.colorScheme.error.copy(alpha = 0.2f)
                                            isDownloaded -> downloadedColor.copy(alpha = if (isInspected) 0.24f else 0.14f)
                                            isQueued -> Color(0xFF1976D2).copy(alpha = 0.14f)
                                            isPlanned -> MewcpBellGold.copy(alpha = 0.22f)
                                            else -> MaterialTheme.colorScheme.surface
                                        }
                                        val borderColor = when {
                                            deleteManageMode && isCheckedDelete -> MaterialTheme.colorScheme.error
                                            isInspected -> downloadedColor
                                            isPlanned -> MewcpBellGold
                                            isDownloaded -> downloadedColor.copy(alpha = 0.45f)
                                            isQueued -> Color(0xFF1976D2).copy(alpha = 0.45f)
                                            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(9.dp),
                                            color = bgColor,
                                            border = BorderStroke(
                                                width = if (isPlanned || isCheckedDelete || isInspected) 1.5.dp else 1.dp,
                                                color = borderColor
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 42.dp)
                                                .clickable {
                                                    if (deleteManageMode) {
                                                        if (isDownloaded) {
                                                            selectedToDelete = if (isCheckedDelete) {
                                                                selectedToDelete - chIdx
                                                            } else {
                                                                selectedToDelete + chIdx
                                                            }
                                                        }
                                                    } else if (isDownloaded) {
                                                        inspectedChapterIdx = if (inspectedChapterIdx == chIdx) null else chIdx
                                                    } else if (!isQueued) {
                                                        onStartChapterChange(chIdx)
                                                    }
                                                }
                                                .testTag("chapter_audio_tile_$chIdx")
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
                                                    if (deleteManageMode && isCheckedDelete) {
                                                        Icon(
                                                            imageVector = Icons.Filled.DeleteOutline,
                                                            contentDescription = "已选待删除",
                                                            tint = MaterialTheme.colorScheme.error,
                                                            modifier = Modifier.size(11.dp)
                                                        )
                                                        Spacer(Modifier.width(2.dp))
                                                    } else if (isDownloaded) {
                                                        Icon(
                                                            imageVector = if (chIdx in localCachedIndices) {
                                                                Icons.Filled.DownloadDone
                                                            } else {
                                                                Icons.Filled.CloudDone
                                                            },
                                                            contentDescription = "已压制音频",
                                                            tint = downloadedColor,
                                                            modifier = Modifier.size(11.dp)
                                                        )
                                                        Spacer(Modifier.width(2.dp))
                                                    } else if (isQueued) {
                                                        Icon(
                                                            imageVector = Icons.Filled.Schedule,
                                                            contentDescription = "排队压制中",
                                                            tint = Color(0xFF1976D2),
                                                            modifier = Modifier.size(11.dp)
                                                        )
                                                        Spacer(Modifier.width(2.dp))
                                                    }
                                                    Text(
                                                        text = "${chIdx + 1}",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = if (isPlanned || isDownloaded) FontWeight.Bold else FontWeight.Normal,
                                                        color = when {
                                                            deleteManageMode && isCheckedDelete -> MaterialTheme.colorScheme.error
                                                            isDownloaded -> downloadedTextColor
                                                            else -> MaterialTheme.colorScheme.onSurface
                                                        },
                                                        maxLines = 1,
                                                        textAlign = TextAlign.Center
                                                    )
                                                }
                                                if (isDownloaded) {
                                                    Text(
                                                        text = if (isQwen3Chapter) "Q3" else "CV2",
                                                        fontSize = 9.sp,
                                                        lineHeight = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = downloadedTextColor.copy(alpha = 0.85f),
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    repeat(5 - rowItems.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Selective Delete Confirmation Dialog
    if (showDeleteConfirmDialog && selectedToDelete.isNotEmpty()) {
        val sortedTargets = selectedToDelete.sorted()
        val hasLocalInSelection = sortedTargets.any { it in localCachedIndices }
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text("删除所选 ${sortedTargets.size} 章音频？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "将删除已选章节的语音音轨（不影响小说原文），删除后可随时重新压制喵~",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (hasLocalInSelection) {
                        Text(
                            text = "提示：若仅想释放手机存储空间，可选择「仅删本地缓存」保留云端音轨。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmDialog = false
                        onDeleteChapterAudios(sortedTargets, true)
                        selectedToDelete = emptySet()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("dialog_delete_cloud_and_local_audio")
                ) {
                    Text("删云端+本地")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hasLocalInSelection) {
                        TextButton(
                            onClick = {
                                showDeleteConfirmDialog = false
                                onDeleteChapterAudios(sortedTargets, false)
                                selectedToDelete = emptySet()
                            },
                            modifier = Modifier.testTag("dialog_delete_local_audio_only")
                        ) {
                            Text("仅删本地缓存")
                        }
                    }
                    TextButton(onClick = { showDeleteConfirmDialog = false }) {
                        Text("取消")
                    }
                }
            }
        )
    }
}

@Composable
private fun ChapterLegendChip(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Lightweight Quick Voice Synthesis Bottom Sheet for Bookshelf Detail & Audio Player.
 * Locked to the current book, forces enginePreference = "auto" (auto 3-tier routing),
 * hides telemetry/engine toggles for maximum clarity, with a shortcut to the full Studio dashboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAudioSynthBottomSheet(
    book: BookEntity,
    viewModel: MainViewModel,
    initialChapterIndex: Int = book.currentChapterIndex,
    onDismiss: () -> Unit,
    onOpenFullStudio: (() -> Unit)? = null
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val audioJobs by viewModel.audioJobs.collectAsStateWithLifecycle()
    val colabStatus by viewModel.colabStatus.collectAsStateWithLifecycle()
    val sessions by viewModel.allActivitySessions.collectAsStateWithLifecycle()
    val audioStatusMap by viewModel.bookAudioStatusMap.collectAsStateWithLifecycle()
    val isLoadingAudioStatus by viewModel.isLoadingBookAudioStatus.collectAsStateWithLifecycle()
    val isDeletingAudio by viewModel.isDeletingAudio.collectAsStateWithLifecycle()
    val isCreatingJob by viewModel.isCreatingAudioJob.collectAsStateWithLifecycle()

    val audioStatus = audioStatusMap[book.id]
    val totalChapters = max(1, book.totalChapters)
    var startChapterIndex by remember(book.id, initialChapterIndex) {
        mutableIntStateOf(initialChapterIndex.coerceIn(0, totalChapters - 1))
    }
    var desiredCount by remember(book.id) { mutableIntStateOf(10) }
    var initializedByRec by remember(book.id) { mutableStateOf(false) }
    var latestPlan by remember(book.id) { mutableStateOf<ChapterBatchPlan?>(null) }
    var quickTtsModel by remember(prefs.cloudTtsModel) { mutableStateOf(prefs.cloudTtsModel) }
    val activeQuickModelOpt = remember(quickTtsModel) { CloudTtsModels.optionFor(quickTtsModel) }

    LaunchedEffect(book.id, prefs.isCloudApproved) {
        viewModel.refreshBookAudioStatus(book.id, refreshRemote = true)
        if (prefs.isCloudApproved) {
            viewModel.refreshAudioJobs(refreshFromDrive = false)
            if (book.isLocal && !book.id.startsWith("builtin_")) {
                viewModel.syncLibrarySilently()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .testTag("quick_audio_synth_sheet")
        ) {
            // Top bar: Title + Studio shortcut
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "压制精制语音",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${book.title} · 当前模型：${activeQuickModelOpt.shortBadge}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onOpenFullStudio != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenFullStudio()
                        },
                        modifier = Modifier.testTag("quick_synth_open_studio_button")
                    ) {
                        Text("算力台", style = MaterialTheme.typography.labelLarge)
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "进入完整算力仪表盘",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CloudTtsModels.all.forEach { opt ->
                    val selected = quickTtsModel == opt.id
                    FilterChip(
                        selected = selected,
                        onClick = {
                            quickTtsModel = opt.id
                            viewModel.setCloudTtsModel(opt.id)
                        },
                        label = {
                            Text(
                                text = if (opt.recommended) "${opt.shortBadge}（推荐）" else opt.shortBadge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = if (opt.id == CloudTtsModels.QWEN3_TTS) Color(0xFF2E7D32) else MaterialTheme.colorScheme.primary,
                            selectedLabelColor = Color.White
                        ),
                        modifier = Modifier.testTag("quick_synth_model_${opt.id}")
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(14.dp))

            AudioSynthChapterSection(
                book = book,
                audioStatus = audioStatus,
                isLoadingAudioStatus = isLoadingAudioStatus,
                isDeletingAudio = isDeletingAudio,
                activeJobs = audioJobs,
                sessions = sessions,
                speechRate = prefs.ttsSpeechRate,
                remainingCuBalance = colabStatus?.balanceUnits,
                startChapterIndex = startChapterIndex,
                onStartChapterChange = { startChapterIndex = it },
                desiredCount = desiredCount,
                onDesiredCountChange = { desiredCount = it },
                onRefreshAudioStatus = { viewModel.refreshBookAudioStatus(book.id, refreshRemote = true) },
                onDeleteChapterAudios = { indices, deleteCloud ->
                    viewModel.deleteChapterAudios(book.id, indices, deleteCloudToo = deleteCloud)
                },
                onPlanUpdated = { plan, rec ->
                    latestPlan = plan
                    if (!initializedByRec && rec.recommendedCount > 0) {
                        desiredCount = rec.recommendedCount
                        initializedByRec = true
                    }
                }
            )

            Spacer(Modifier.height(18.dp))

            val targetIndices = latestPlan?.targetIndices.orEmpty()
            val isRemoteBook = !book.id.startsWith("builtin_") && (
                !book.isLocal ||
                    book.audioChaptersCount > 0 ||
                    audioStatus?.cloudBackedOnServer == true ||
                    audioStatus?.cloudAudioIndices?.isNotEmpty() == true
                )
            val canSubmit = prefs.isCloudApproved && isRemoteBook && targetIndices.isNotEmpty() && !isCreatingJob

            if (!prefs.isCloudApproved) {
                Text(
                    text = "请先在「云端连接」绑定并审批服务端后，即可后台压制 CosyVoice2 精制语音喵~",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(8.dp))
            } else if (!isRemoteBook && isLoadingAudioStatus) {
                Text(
                    text = "正在校验该书云端同步状态…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
            } else if (!isRemoteBook) {
                Text(
                    text = "该书为纯本地导入书籍，请先同步或上传至云端书库后再压制云端语音喵~",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("quick_synth_cancel_button"),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("稍后再说")
                }
                Button(
                    onClick = {
                        if (targetIndices.isEmpty()) return@Button
                        viewModel.createAudioJob(
                            bookId = book.id,
                            chapterStart = targetIndices.first(),
                            chapterEnd = targetIndices.last(),
                            ttsModel = activeQuickModelOpt.id,
                            enginePreference = if (activeQuickModelOpt.id == CloudTtsModels.QWEN3_TTS) "qwen3_t4" else "auto",
                            targetChapterIndices = targetIndices
                        ) { res ->
                            if (res.isSuccess) {
                                onDismiss()
                            }
                        }
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("quick_synth_submit_button"),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    if (isCreatingJob) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在派发...")
                    } else {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (targetIndices.isEmpty()) "无需压制" else "开始后台压制 (${targetIndices.size}章)",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}
