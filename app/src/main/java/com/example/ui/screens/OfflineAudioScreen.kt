package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.offline.CacheBreakdown
import com.example.audio.offline.OfflinePackageStatus
import com.example.audio.offline.OfflineTaskStatus
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineAudioScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val tasks by viewModel.offlineTasks.collectAsStateWithLifecycle()
    val packages by viewModel.offlinePackages.collectAsStateWithLifecycle()
    val breakdown by viewModel.cacheBreakdown.collectAsStateWithLifecycle()
    val isQueuePaused by viewModel.isOfflineQueuePaused.collectAsStateWithLifecycle()

    var wifiOnly by remember { mutableStateOf(true) }
    var showEnqueueConfirm by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var showRangeDialog by remember { mutableStateOf(false) }
    var rangeStartText by remember { mutableStateOf("1") }
    var rangeEndText by remember { mutableStateOf("10") }

    LaunchedEffect(Unit) {
        viewModel.refreshCacheSize()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("离线听书与缓存") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
            // 1. Storage Breakdown
            item {
                StorageBreakdownCard(
                    breakdown = breakdown,
                    onClearTemp = { viewModel.clearLocalCaches() }
                )
            }

            // 2. Quick Enqueue for Active Book
            if (audioState.bookId.isNotBlank()) {
                item {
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
                            Text(
                                text = "当前书籍：${audioState.bookTitle.ifBlank { audioState.bookId }}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "引擎：${prefs.ttsEngineType.displayName} · 预生成不影响当前阅读进度",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("仅 Wi-Fi 下载", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = wifiOnly,
                                    onCheckedChange = { wifiOnly = it },
                                    colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { showEnqueueConfirm = "chapter" to 1 },
                                    modifier = Modifier.weight(1f)
                                ) { Text("本章") }
                                OutlinedButton(
                                    onClick = { showEnqueueConfirm = "next" to 5 },
                                    modifier = Modifier.weight(1f)
                                ) { Text("后 5 章") }
                                OutlinedButton(
                                    onClick = {
                                        rangeStartText = (audioState.chapterIndex + 1).toString()
                                        rangeEndText = (audioState.chapterIndex + 10).coerceAtMost(audioState.totalChapters.coerceAtLeast(1)).toString()
                                        showRangeDialog = true
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("范围") }
                                Button(
                                    onClick = { showEnqueueConfirm = "book" to audioState.totalChapters.coerceAtLeast(1) },
                                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                    modifier = Modifier.weight(1f)
                                ) { Text("整本") }
                            }
                            if (audioState.isCraftChapterAudio) {
                                OutlinedButton(
                                    onClick = { viewModel.saveAuthorizedCraftAudioOffline(audioState.bookId, audioState.chapterIndex) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("保存当前精制音频到离线") }
                            }
                        }
                    }
                }
            }

            // 3. Queue Controls
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "下载队列 (${tasks.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.toggleOfflineQueuePause() }) {
                            Icon(
                                if (isQueuePaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                contentDescription = if (isQueuePaused) "恢复队列" else "暂停队列",
                                tint = TomatoRed
                            )
                        }
                        IconButton(onClick = { viewModel.retryFailedOfflineTasks() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "重试失败项")
                        }
                    }
                }
            }

            items(tasks, key = { it.taskId }) { task ->
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = task.chapterTitle.ifBlank { "第 ${task.chapterIndex + 1} 章" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = when (task.status) {
                                    OfflineTaskStatus.COMPLETED.name -> "已完成"
                                    OfflineTaskStatus.RUNNING.name -> "生成中"
                                    OfflineTaskStatus.PAUSED.name -> "已暂停"
                                    OfflineTaskStatus.FAILED.name -> "失败"
                                    OfflineTaskStatus.CANCELLED.name -> "已取消"
                                    else -> "排队中"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (task.status == OfflineTaskStatus.FAILED.name) MaterialTheme.colorScheme.error else TomatoRed
                            )
                            if (task.status == OfflineTaskStatus.QUEUED.name ||
                                task.status == OfflineTaskStatus.RUNNING.name ||
                                task.status == OfflineTaskStatus.PAUSED.name
                            ) {
                                TextButton(onClick = { viewModel.cancelOfflineTask(task.taskId) }) {
                                    Text("取消", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        if (task.progressTotal > 0) {
                            LinearProgressIndicator(
                                progress = { (task.progressCurrent.toFloat() / task.progressTotal.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                                color = TomatoRed
                            )
                        }
                        if (!task.errorMessage.isNullOrBlank()) {
                            Text(
                                text = task.errorMessage.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            // 4. Saved Offline Packages
            item {
                Text(
                    text = "已保存离线音频 (${packages.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            items(packages, key = { it.packageKey }) { pkg ->
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pkg.chapterTitle.ifBlank { "第 ${pkg.chapterIndex + 1} 章" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "${formatOfflineBytes(pkg.totalBytes)} · ${pkg.chunkCount} 块 · ${
                                    when (pkg.status) {
                                        OfflinePackageStatus.READY.name -> "可用"
                                        OfflinePackageStatus.STALE.name -> "配置已变更(旧版)"
                                        OfflinePackageStatus.PARTIAL.name -> "待修复"
                                        else -> "异常"
                                    }
                                }",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { viewModel.deleteOfflinePackage(pkg.packageKey) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除离线包")
                        }
                    }
                }
            }
        }
    }

    val confirm = showEnqueueConfirm
    if (confirm != null) {
        val (scope, count) = confirm
        val desc = when (scope) {
            "chapter" -> "当前章节（1 章）"
            "next" -> "后续 $count 章"
            else -> "整本书（共 $count 章）"
        }
        AlertDialog(
            onDismissRequest = { showEnqueueConfirm = null },
            title = { Text("确认加入离线队列") },
            text = {
                Text("将使用「${prefs.ttsEngineType.displayName}」预生成 $desc，${if (wifiOnly) "仅在 Wi-Fi 下执行" else "允许移动网络执行"}。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (scope) {
                            "chapter" -> viewModel.enqueueOfflineChapter(audioState.bookId, audioState.chapterIndex, wifiOnly)
                            "next" -> viewModel.enqueueOfflineNextN(audioState.bookId, audioState.chapterIndex, count, wifiOnly)
                            else -> viewModel.enqueueOfflineFullBook(audioState.bookId, wifiOnly)
                        }
                        showEnqueueConfirm = null
                    }
                ) { Text("开始", color = TomatoRed) }
            },
            dismissButton = {
                TextButton(onClick = { showEnqueueConfirm = null }) { Text("取消") }
            }
        )
    }

    if (showRangeDialog) {
        val maxCh = audioState.totalChapters.coerceAtLeast(1)
        AlertDialog(
            onDismissRequest = { showRangeDialog = false },
            title = { Text("指定章节范围离线") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedTextField(
                        value = rangeStartText,
                        onValueChange = { rangeStartText = it.filter(Char::isDigit) },
                        label = { Text("起始章 (1-$maxCh)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = rangeEndText,
                        onValueChange = { rangeEndText = it.filter(Char::isDigit) },
                        label = { Text("结束章 (1-$maxCh)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val sIdx = ((rangeStartText.toIntOrNull() ?: 1).coerceIn(1, maxCh)) - 1
                        val eIdx = ((rangeEndText.toIntOrNull() ?: (sIdx + 1)).coerceIn(sIdx + 1, maxCh)) - 1
                        viewModel.enqueueOfflineRange(audioState.bookId, sIdx, eIdx, wifiOnly)
                        showRangeDialog = false
                    }
                ) { Text("加入队列", color = TomatoRed) }
            },
            dismissButton = {
                TextButton(onClick = { showRangeDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun StorageBreakdownCard(
    breakdown: CacheBreakdown,
    onClearTemp: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "存储空间明细",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            StorageRow("离线听书（受保护）", breakdown.offlineAudioBytes, TomatoRed)
            StorageRow("Edge 临时缓存", breakdown.edgeCacheBytes)
            StorageRow("TTS 临时音频", breakdown.tempTtsCacheBytes)
            StorageRow("精制音轨缓存", breakdown.craftAudioBytes)
            StorageRow("章节文本缓存", breakdown.textCacheBytes)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "可清理临时缓存：${formatOfflineBytes(breakdown.temporaryTotalBytes)}",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onClearTemp) {
                    Text("清理临时", color = TomatoRed, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun StorageRow(label: String, bytes: Long, accent: androidx.compose.ui.graphics.Color? = null) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = accent ?: MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = formatOfflineBytes(bytes),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = accent ?: MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatOfflineBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
