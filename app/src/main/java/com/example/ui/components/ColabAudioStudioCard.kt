package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.network.AudioSynthJobDto
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import java.util.Locale

fun openColabInApp(context: Context, url: String): Boolean {
    val clean = url.trim()
    if (clean.isBlank()) return false
    return runCatching {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(clean))
        true
    }.getOrElse {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(clean)))
            true
        }.getOrDefault(false)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColabAudioStudioCard(viewModel: MainViewModel) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val jobs by viewModel.audioJobs.collectAsStateWithLifecycle()
    val colabStatus by viewModel.colabStatus.collectAsStateWithLifecycle()
    val isLoadingJobs by viewModel.isLoadingAudioJobs.collectAsStateWithLifecycle()
    val isCreatingJob by viewModel.isCreatingAudioJob.collectAsStateWithLifecycle()
    val isStoppingColab by viewModel.isStoppingColab.collectAsStateWithLifecycle()

    var selectedBookId by remember { mutableStateOf("") }
    var batchSize by remember { mutableStateOf(5) }

    val hasActiveJob = jobs.any { it.status == "pending" || it.status == "running" }

    LaunchedEffect(Unit) {
        viewModel.refreshAudioJobs(refreshFromDrive = false)
    }

    // Auto-poll progress every 15s while a headless Colab job is running
    LaunchedEffect(hasActiveJob) {
        while (hasActiveJob) {
            delay(15_000L)
            viewModel.refreshAudioJobs(refreshFromDrive = false)
        }
    }

    LaunchedEffect(books) {
        if (selectedBookId.isBlank() && books.isNotEmpty()) {
            val firstCloudBook = books.firstOrNull { !it.id.startsWith("builtin_") } ?: books.first()
            selectedBookId = firstCloudBook.id
        }
    }

    val selectedBook = books.firstOrNull { it.id == selectedBookId }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = TomatoRed,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Colab 全自动云端音轨工坊",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshAudioJobs(refreshFromDrive = false) },
                    enabled = !isLoadingJobs
                ) {
                    if (isLoadingJobs) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = TomatoRed)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新状态", tint = TomatoRed)
                    }
                }
            }

            Text(
                text = "无需打开网页、锁屏切后台不断连：点击制作后由 VPS 后台自动开机拉起 Colab T4，每压完一章立刻回传 Google Drive 并入库，结束后自动关机释放显卡。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Live Colab CU & GPU Status Monitor + Emergency Stop
            colabStatus?.let { st ->
                val isGpuOn = st.activeAssignments > 0 || st.dispatcherBusy
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isGpuOn) TomatoRed.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val balStr = st.balanceUnits?.let { String.format(Locale.US, "%.2f CU", it) } ?: "--"
                            val rateStr = st.usageRatePerHr?.let { String.format(Locale.US, "%.2f/hr", it) } ?: "--"
                            Text(
                                text = "Colab 余额：$balStr · 显卡占用：${st.activeAssignments} 台",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isGpuOn) TomatoRed else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (st.dispatcherBusy) "VPS 正在后台调度压制中（当前消耗 $rateStr）"
                                else if (st.activeAssignments > 0) "检测到显卡在线（$rateStr），看门狗将自动检查并释放"
                                else "空闲待命（0 消耗）· 5 分钟防空烧看门狗运行中",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isGpuOn) {
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = { viewModel.stopColabNow() },
                                enabled = !isStoppingColab
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PowerSettingsNew,
                                    contentDescription = null,
                                    tint = Color(0xFFC62828),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (isStoppingColab) "停机中" else "急停", color = Color(0xFFC62828))
                            }
                        }
                    }
                }
            }

            // Book selector
            if (books.isNotEmpty()) {
                Text(
                    text = "选择书籍与压制章数",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    books.filterNot { it.id.startsWith("builtin_") }.take(6).forEach { book ->
                        val selected = book.id == selectedBookId
                        FilterChip(
                            selected = selected,
                            onClick = { selectedBookId = book.id },
                            label = {
                                Text(
                                    text = book.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                selectedLabelColor = TomatoRed
                            )
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1, 3, 5, 10, 20).forEach { count ->
                        FilterChip(
                            selected = batchSize == count,
                            onClick = { batchSize = count },
                            label = { Text("当前起 $count 章") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                selectedLabelColor = TomatoRed
                            )
                        )
                    }
                }

                Button(
                    onClick = {
                        val book = selectedBook ?: return@Button
                        val start = book.currentChapterIndex.coerceAtLeast(0)
                        val maxIdx = (book.totalChapters - 1).coerceAtLeast(start)
                        val end = (start + batchSize - 1).coerceAtMost(maxIdx)
                        viewModel.createAudioJob(book.id, start, end) { }
                    },
                    enabled = selectedBook != null && !isCreatingJob,
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isCreatingJob) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在通知 VPS 启动 Colab T4...")
                    } else {
                        Text("一键后台制作音频（自动开机/关机）")
                    }
                }
            }

            // Recent jobs progress list
            if (jobs.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Text(
                    text = "后台压制任务进度",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                jobs.take(5).forEach { job ->
                    AudioJobStatusRow(
                        job = job,
                        onForceStop = { viewModel.stopColabNow() }
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioJobStatusRow(
    job: AudioSynthJobDto,
    onForceStop: () -> Unit
) {
    val isStalled = job.status == "stalled"
    val statusText = when (job.status) {
        "pending" -> "排队中·等待 VPS 开机"
        "running" -> "T4 压制中"
        "completed" -> "已完成·已同步"
        "failed" -> "已停止/失败"
        "stalled" -> "超时无心跳·可急停"
        else -> job.status
    }
    val statusColor = when (job.status) {
        "completed" -> Color(0xFF2E7D32)
        "running" -> TomatoRed
        "stalled", "failed" -> Color(0xFFC62828)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val progress = if (job.totalChapters > 0) {
        (job.completedChapters.toFloat() / job.totalChapters.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isStalled) Color(0xFFFFEBEE) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${job.bookTitle} (第 ${job.chapterStart + 1}-${job.chapterEnd + 1} 章)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    fontWeight = FontWeight.SemiBold
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                color = statusColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "进度：${job.completedChapters}/${job.totalChapters} 章" +
                        (job.currentChapterTitle?.let { " · $it" } ?: "") +
                        (job.error?.let { " ($it)" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isStalled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = Color(0xFFC62828),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        OutlinedButton(onClick = onForceStop) {
                            Text("强制关机", color = Color(0xFFC62828))
                        }
                    }
                }
            }
        }
    }
}
