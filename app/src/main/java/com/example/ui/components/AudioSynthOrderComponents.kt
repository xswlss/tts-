package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.BookEntity
import com.example.data.local.CloudTtsModels
import com.example.data.network.AudioSynthJobDto
import com.example.ui.theme.MewcpBellGold
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AudioOrderTab(val label: String) {
    RUNNING("运行中"),
    COMPLETED("已完成"),
    FAILED("失败"),
    ALL("全部")
}

fun AudioSynthJobDto.matchesOrderTab(tab: AudioOrderTab): Boolean = when (tab) {
    AudioOrderTab.RUNNING -> status == "running" || status == "pending" || status == "stalled"
    AudioOrderTab.COMPLETED -> status == "completed"
    AudioOrderTab.FAILED -> status == "failed"
    AudioOrderTab.ALL -> true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioBookPickerSheet(
    books: List<BookEntity>,
    selectedBookId: String?,
    onSelectBook: (BookEntity) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var onlyNotFullAudio by remember { mutableStateOf(false) }

    val filteredBooks = remember(books, searchQuery, onlyNotFullAudio) {
        val q = searchQuery.trim().lowercase()
        books
            .sortedByDescending { it.lastReadTime }
            .filter { book ->
                val matchesQuery = q.isEmpty() ||
                    book.title.lowercase().contains(q) ||
                    book.author.lowercase().contains(q)
                val matchesAudioFilter = !onlyNotFullAudio ||
                    book.totalChapters <= 0 ||
                    book.audioChaptersCount < book.totalChapters
                matchesQuery && matchesAudioFilter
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
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .testTag("studio_book_picker_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "选择要压制的云端书籍",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "共 ${books.size} 本云端书，按最近阅读排序",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭选书弹窗")
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索书名或作者...") },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "清空搜索", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_book_picker_search")
            )

            Spacer(Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !onlyNotFullAudio,
                    onClick = { onlyNotFullAudio = false },
                    label = { Text("全部云端书 (${books.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("studio_book_filter_all")
                )
                FilterChip(
                    selected = onlyNotFullAudio,
                    onClick = { onlyNotFullAudio = true },
                    label = { Text("未压满") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("studio_book_filter_incomplete")
                )
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp, max = 460.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (filteredBooks.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "没有找到匹配的云端书籍喵~",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    items(filteredBooks, key = { it.id }) { book ->
                        val isSelected = book.id == selectedBookId
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            border = if (isSelected) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            } else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectBook(book)
                                    onDismiss()
                                }
                                .testTag("studio_book_picker_item_${book.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BookCoverCard(
                                    title = book.title,
                                    author = book.author,
                                    coverUrl = book.coverUrl,
                                    colorSeed = book.coverColorSeed,
                                    wordCount = 0L,
                                    sourceBadge = null,
                                    modifier = Modifier.width(42.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = book.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "${book.author.ifBlank { "佚名" }} · 读至第 ${book.currentChapterIndex + 1}/${book.totalChapters.coerceAtLeast(1)} 章",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.DownloadDone,
                                            contentDescription = null,
                                            tint = if (book.audioChaptersCount > 0) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "已压 ${book.audioChaptersCount} / ${book.totalChapters.coerceAtLeast(1)} 章",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (book.audioChaptersCount > 0) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = "当前已选",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun OrderStyleJobCard(
    job: AudioSynthJobDto,
    isStopping: Boolean = false,
    onStopJob: (() -> Unit)? = null,
    onDeleteJob: () -> Unit
) {
    val isRunning = job.status == "running"
    val isPending = job.status == "pending"
    val isCompleted = job.status == "completed"
    val isStalled = job.status == "stalled"
    val canDelete = !isRunning

    val statusColor = when {
        isCompleted -> Color(0xFF2E7D32)
        isRunning -> Color(0xFF1976D2)
        isStalled -> Color(0xFFE65100)
        isPending -> MewcpBellGold
        else -> MaterialTheme.colorScheme.error
    }

    val statusLabel = when {
        isCompleted -> "已完成"
        isRunning -> "压制中"
        isStalled -> "心跳超时"
        isPending -> "排队中"
        else -> "已失败"
    }

    val statusIcon = when {
        isCompleted -> Icons.Filled.CheckCircle
        isRunning -> Icons.Filled.PlayCircleOutline
        isStalled -> Icons.Filled.WarningAmber
        isPending -> Icons.Filled.HourglassTop
        else -> Icons.Filled.ErrorOutline
    }

    val modelBadge = CloudTtsModels.shortBadge(
        ttsModel = job.ttsModel,
        ttsModelLabel = job.ttsModelLabel,
        voiceLabel = job.voiceLabel
    )
    val isQwen3Job = CloudTtsModels.isQwen3(job.ttsModel, job.ttsModelLabel, job.voiceLabel) ||
        job.resolvedEngine == "qwen3_t4" || job.enginePreference == "qwen3_t4"

    val engineBadge = when (job.resolvedEngine ?: job.enginePreference) {
        "qwen3_t4" -> "T4 Batch16"
        "l4_4x" -> "L4 四进程"
        "t4_vllm", "vllm" -> "T4 vLLM"
        "t4_2x", "fast_2x", "fast" -> "T4 双进程"
        "t4_1x", "fast_1x" -> "T4 单进程"
        else -> "动态最优"
    }

    val progress = if (job.totalChapters > 0) {
        (job.completedChapters.toFloat() / job.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val timeFormatted = remember(job.createdAt) {
        if (job.createdAt > 0L) {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(job.createdAt))
        } else ""
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.25f)),
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("order_job_card_${job.jobId}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Order Header: Status Pill + Engine Badge + Timestamp + Delete button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColor.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor
                        )
                    }
                }

                Spacer(Modifier.width(6.dp))

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isQwen3Job) Color(0xFF2E7D32).copy(alpha = 0.14f) else Color(0xFF3949AB).copy(alpha = 0.14f)
                ) {
                    Text(
                        text = modelBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isQwen3Job) Color(0xFF1B5E20) else Color(0xFF283593),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                Spacer(Modifier.width(6.dp))

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = engineBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                Spacer(Modifier.weight(1f))

                if (timeFormatted.isNotEmpty()) {
                    Text(
                        text = timeFormatted,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (canDelete) {
                    IconButton(
                        onClick = onDeleteJob,
                        modifier = Modifier.testTag("delete_order_${job.jobId}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "删除任务记录",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = job.bookTitle.ifBlank { job.bookId },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(Modifier.height(4.dp))

                    val skipHint = if (job.skippedExistingCount > 0) {
                        " · 已跳过 ${job.skippedExistingCount} 章已压"
                    } else ""
                    val charsHint = job.estimatedChars?.let { " · ${it}字" } ?: ""
                    val cuHint = job.estimatedCu?.let { String.format(Locale.US, " · 约%.2f CU", it) } ?: ""
                    Text(
                        text = "第 ${job.chapterStart + 1} ~ ${job.chapterEnd + 1} 章（共 ${job.totalChapters} 章）$skipHint$charsHint$cuHint",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if ((isRunning || isPending || isStalled) && onStopJob != null) {
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.material3.OutlinedButton(
                        onClick = onStopJob,
                        enabled = !isStopping,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("stop_order_${job.jobId}")
                    ) {
                        Text("断开", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (isRunning || isPending || isStalled || isCompleted) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(CircleShape),
                        color = statusColor,
                        trackColor = statusColor.copy(alpha = 0.16f)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "${job.completedChapters}/${job.totalChapters}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = statusColor
                    )
                }
            }

            if (!job.fallbackReason.isNullOrBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = "调度说明：${job.fallbackReason}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MewcpBellGold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!job.currentChapterTitle.isNullOrBlank() && (isRunning || isPending)) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = job.currentChapterTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!job.error.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = job.error,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}
