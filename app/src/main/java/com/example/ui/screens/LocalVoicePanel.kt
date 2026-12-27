package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.localneural.LocalNeuralModelCatalog as Catalog
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalVoicePanel(viewModel: MainViewModel) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val installed by viewModel.isKokoroModelInstalled.collectAsStateWithLifecycle()
    val download by viewModel.localModelDownloadState.collectAsStateWithLifecycle()
    val preview by viewModel.localPreview.collectAsStateWithLifecycle()
    val deleting by viewModel.deletingLocalModel.collectAsStateWithLifecycle()
    val chooseArchive = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.downloadKokoroModel(uri) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val model = Catalog.modelById(prefs.localNeuralModelId)
    val ready = model.isBuiltInAsset || installed
    val max = model.numSpeakers - 1
    val current = prefs.localNeuralSpeakerId.coerceIn(0, max)
    var draft by rememberSaveable(model.id, current) { mutableIntStateOf(current) }
    var sample by rememberSaveable { mutableStateOf("窗外的雨停了，远处传来一阵清脆的钟声。") }
    var confirmDelete by remember { mutableStateOf(false) }
    val heading = MaterialTheme.typography.titleMedium
    val note = MaterialTheme.typography.bodySmall
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant
    val inactive = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    val enabled = ready && !deleting

    Card(shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("本地朗读", style = heading, fontWeight = FontWeight.Bold)
            Text("当前使用 ${if (model.isBuiltInAsset) "VITS" else "Kokoro"} · #$current",
                color = TomatoRed, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Catalog.MODELS.forEach { item ->
                    FilterChip(selected = model.id == item.id,
                        enabled = !deleting && (item.isBuiltInAsset || installed),
                        onClick = { viewModel.selectLocalNeuralModel(item.id) },
                        label = { Text(if (item.isBuiltInAsset) "VITS · 内置" else "Kokoro · 高清") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = TomatoRed.copy(alpha = 0.08f),
                            selectedLabelColor = TomatoRed, containerColor = inactive))
                }
            }
            if (!ready) {
                Text("高清模型缺少文件，请选择内置 VITS 或重新下载。", color = MaterialTheme.colorScheme.error)
            } else {
                Text(if (model.isBuiltInAsset) "中文离线朗读，首次使用会准备模型。"
                    else "中英混读，合成更耗时。长篇听书卡顿时可以切回 VITS。", style = note, color = subtle)
            }
            Text("选择音色  #$draft", fontWeight = FontWeight.SemiBold)
            Text("共 ${model.numSpeakers} 个音色。可先试听，满意后再应用。", style = note, color = subtle)
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(enabled = draft > 0, onClick = { draft-- }) { Text("上一个", color = TomatoRed) }
                Slider(value = draft.toFloat(), onValueChange = { draft = it.roundToInt().coerceIn(0,max) },
                    modifier = Modifier.weight(1f), valueRange = 0f..max.toFloat(), steps = max - 1,
                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed))
                TextButton(enabled = draft < max, onClick = { draft++ }) { Text("下一个", color = TomatoRed) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Catalog.PRESETS.forEach { preset ->
                    val sid = Catalog.resolveSpeakerId(preset.id, model.id)
                    FilterChip(selected = draft == sid, onClick = { draft = sid },
                        label = { Text("${preset.label.substringBefore(" ·")} #$sid") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = TomatoRed.copy(alpha = 0.08f),
                            selectedLabelColor = TomatoRed))
                }
            }
            OutlinedTextField(value = sample, onValueChange = { sample = it.take(80) },
                label = { Text("试听文字") }, minLines = 2, maxLines = 3, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = {
                    if (preview.busy) viewModel.stopAudition()
                    else viewModel.previewLocalSpeaker(model.id, draft, sample)
                }, enabled = enabled || preview.busy, modifier = Modifier.weight(1f)) {
                    if (!preview.busy) Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp), tint = TomatoRed)
                    Text(if (preview.busy) "停止试听" else "试听", color = TomatoRed)
                }
                Button(enabled = enabled && draft != current, onClick = { viewModel.selectLocalNeuralSpeaker(draft) },
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)) {
                    Text(if (draft == current) "已应用" else "使用 #$draft")
                }
            }
            if (preview.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = TomatoRed)
            if (preview.message.isNotBlank()) {
                Text(preview.message, style = note, color = if (preview.failed) MaterialTheme.colorScheme.error else subtle)
            }
            HorizontalDivider()
            Text("Kokoro 高清模型", fontWeight = FontWeight.SemiBold)
            if (download.isDownloading) {
                LinearProgressIndicator(progress = { download.progress }, modifier = Modifier.fillMaxWidth(), color = TomatoRed)
                Text(download.statusText, style = note, color = subtle)
                TextButton(onClick = viewModel::cancelKokoroDownload) { Text("取消安装", color = TomatoRed) }
            } else if (installed) {
                TextButton(enabled = !deleting, onClick = { confirmDelete = true }) {
                    Text(if (deleting) "正在删除…" else "删除高清模型", color = TomatoRed)
                }
            } else {
                Text("可选下载约 140 MB，安装前请预留 450 MB。", style = note, color = subtle)
                (download.error ?: download.statusText).takeIf { it.isNotBlank() }?.let {
                    Text(it, style = note, color = if (download.error != null) MaterialTheme.colorScheme.error else subtle)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !deleting, onClick = { viewModel.downloadKokoroModel() }) {
                        Text(if (download.error == null) "下载高清模型" else "重新下载", color = TomatoRed)
                    }
                    TextButton(enabled = !deleting, onClick = {
                        try {
                            chooseArchive.launch(arrayOf("*/*"))
                        } catch (_: android.content.ActivityNotFoundException) {
                            android.widget.Toast.makeText(context, "无法打开系统文件选择器，请尝试在线下载",
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }) { Text("从文件导入", color = TomatoRed) }
                }
                Text("可直接选择 kokoro-int8-multi-lang-v1_1.tar.bz2，无需解压。",
                    style = note, color = subtle)
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text("删除高清模型？") },
            text = { Text("正在使用 Kokoro 时会暂停朗读并切回 VITS。保留书籍和已下载的章节音频。") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; viewModel.deleteKokoroModel() }) {
                Text("删除", color = TomatoRed)
            } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
    }
}
