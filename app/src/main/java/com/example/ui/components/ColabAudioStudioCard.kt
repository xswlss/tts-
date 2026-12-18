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
import androidx.compose.material.icons.filled.OpenInBrowser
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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.network.AudioSynthJobDto
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel

/**
 * Opens the Colab Notebook inside the App via Chrome Custom Tabs so Google OAuth
 * works seamlessly without leaving the app or hitting WebView 403 disallowed_useragent.
 */
fun openColabInApp(context: Context, url: String): Boolean {
    val clean = url.trim()
    if (clean.isBlank()) return false
    return runCatching {
        val customTabsIntent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        customTabsIntent.launchUrl(context, Uri.parse(clean))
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
    val context = LocalContext.current
    val books by viewModel.books.collectAsStateWithLifecycle()
    val jobs by viewModel.audioJobs.collectAsStateWithLifecycle()
    val savedColabUrl by viewModel.colabNotebookUrl.collectAsStateWithLifecycle()
    val isLoadingJobs by viewModel.isLoadingAudioJobs.collectAsStateWithLifecycle()
    val isCreatingJob by viewModel.isCreatingAudioJob.collectAsStateWithLifecycle()

    var colabUrlInput by remember { mutableStateOf("") }
    var selectedBookId by remember { mutableStateOf("") }
    var batchSize by remember { mutableStateOf(10) }

    LaunchedEffect(Unit) {
        viewModel.refreshAudioJobs(refreshFromDrive = true)
    }

    LaunchedEffect(savedColabUrl) {
        if (colabUrlInput.isBlank() && savedColabUrl.isNotBlank()) {
            colabUrlInput = savedColabUrl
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
                        text = "Colab 精制音轨工坊（应用内直达）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshAudioJobs(refreshFromDrive = true) },
                    enabled = !isLoadingJobs
                ) {
                    if (isLoadingJobs) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = TomatoRed)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新任务进度", tint = TomatoRed)
                    }
                }
            }

            Text(
                text = "点击「制作音频」自动向 Google Drive 建单并在 App 内拉起你的 Colab Notebook；压制完成后自动回传 Drive 并释放 T4 显卡，防空烧 CU。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Colab Notebook URL config
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = colabUrlInput,
                    onValueChange = { colabUrlInput = it },
                    label = { Text("Colab Notebook 固定链接") },
                    placeholder = { Text("https://colab.research.google.com/drive/...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { viewModel.saveColabNotebookUrl(colabUrlInput) },
                    enabled = colabUrlInput.isNotBlank()
                ) {
                    Text("保存")
                }
            }

            // Book selector
            if (books.isNotEmpty()) {
                Text(
                    text = "选择要制作音轨的书籍",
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

                // Batch window selector
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(5, 10, 20, 50).forEach { count ->
                        FilterChip(
                            selected = batchSize == count,
                            onClick = { batchSize = count },
                            label = { Text("从当前章起做 $count 章") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                selectedLabelColor = TomatoRed
                            )
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val book = selectedBook ?: return@Button
                            val start = book.currentChapterIndex.coerceAtLeast(0)
                            val maxIdx = (book.totalChapters - 1).coerceAtLeast(start)
                            val end = (start + batchSize - 1).coerceAtMost(maxIdx)
                            viewModel.createAudioJob(book.id, start, end) { result ->
                                result.onSuccess { resp ->
                                    val targetUrl = resp.colabNotebookUrl.ifBlank { colabUrlInput.trim() }
                                    if (targetUrl.isNotBlank()) {
                                        openColabInApp(context, targetUrl)
                                    }
                                }
                            }
                        },
                        enabled = selectedBook != null && !isCreatingJob,
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isCreatingJob) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("建单中...")
                        } else {
                            Text("制作音频并内嵌打开 Colab")
                        }
                    }

                    if (colabUrlInput.isNotBlank()) {
                        OutlinedButton(
                            onClick = { openColabInApp(context, colabUrlInput) }
                        ) {
                            Icon(Icons.Filled.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("控制台")
                        }
                    }
                }
            }

            // Active / recent jobs with anti-CU-burn heartbeat monitoring
            if (jobs.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Text(
                    text = "制作队列与实时防空烧监控",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                jobs.take(5).forEach { job ->
                    AudioJobStatusRow(
                        job = job,
                        onOpenColab = {
                            val target = savedColabUrl.ifBlank { colabUrlInput.trim() }
                            if (target.isNotBlank()) openColabInApp(context, target)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioJobStatusRow(
    job: AudioSynthJobDto,
    onOpenColab: () -> Unit
) {
    val isStalled = job.status == "stalled"
    val statusText = when (job.status) {
        "pending" -> "待启动 Colab"
        "running" -> "压制中"
        "completed" -> "已完成·已同步"
        "failed" -> "失败"
        "stalled" -> "超时无心跳·防空烧告警"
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
                        (job.currentChapterTitle?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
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
                        OutlinedButton(onClick = onOpenColab) {
                            Text("立即检查 Colab", color = Color(0xFFC62828))
                        }
                    }
                }
            }
        }
    }
}
