package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.data.local.AppPreferences
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import com.example.ui.components.formatDurationZh
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import java.util.Locale

@Composable
fun MeScreen(
    viewModel: MainViewModel,
    bottomContentPadding: Dp = 0.dp
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val bookCount by viewModel.bookCount.collectAsStateWithLifecycle()
    val cacheBytes by viewModel.cacheSizeBytes.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    var azureKey by remember(prefs.azureApiKey) { mutableStateOf(prefs.azureApiKey) }
    var azureRegion by remember(prefs.azureRegion) { mutableStateOf(prefs.azureRegion) }
    var edgeUrl by remember(prefs.edgeProxyUrl) { mutableStateOf(prefs.edgeProxyUrl) }
    var edgeKey by remember(prefs.edgeProxyApiKey) { mutableStateOf(prefs.edgeProxyApiKey) }
    var txtRegex by remember(prefs.txtChapterRegex) { mutableStateOf(prefs.txtChapterRegex) }
    var preCacheCount by remember(prefs.preCacheChapterCount) { mutableIntStateOf(prefs.preCacheChapterCount) }
    var speechRate by remember(prefs.ttsSpeechRate) { mutableFloatStateOf(prefs.ttsSpeechRate) }

    LaunchedEffect(Unit) {
        viewModel.refreshCacheSize()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = 16.dp + bottomContentPadding
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Tomato Stats Hero Card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(TomatoGradientBrush)
                    .padding(18.dp)
            ) {
                Column {
                    Text(
                        text = "我的阅读与听书档案",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "所有数据本地 Room 持久化存储，安全私密",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.88f)
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatPillItem(
                            value = formatDurationZh(stats.totalReadingSeconds),
                            label = "累计阅读时长",
                            modifier = Modifier.weight(1f)
                        )
                        StatPillItem(
                            value = formatDurationZh(stats.totalListeningSeconds),
                            label = "累计听书时长",
                            modifier = Modifier.weight(1f)
                        )
                        StatPillItem(
                            value = "${bookCount} 本",
                            label = "书架藏书数",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Theme Appearance Card
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.DarkMode, contentDescription = null, tint = TomatoRed)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("深色模式", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "全局切换 #121212 夜间暗黑界面",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = prefs.darkMode,
                        onCheckedChange = { viewModel.setDarkMode(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                        modifier = Modifier.testTag("dark_mode_switch")
                    )
                }
            }
        }

        // TTS Engine & Voice Management Card
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, tint = TomatoRed)
                        Spacer(Modifier.width(8.dp))
                        Text("TTS 听书引擎与音色管理", style = MaterialTheme.typography.titleMedium)
                    }

                    TtsEngineType.entries.forEach { engine ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = prefs.ttsEngineType == engine,
                                onClick = { viewModel.updateTtsConfig(engineType = engine) },
                                colors = RadioButtonDefaults.colors(selectedColor = TomatoRed)
                            )
                            Column(modifier = Modifier.padding(start = 4.dp)) {
                                Text(engine.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    engine.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    when (prefs.ttsEngineType) {
                        TtsEngineType.SYSTEM_TTS -> {
                            Text(
                                text = "已检测到 ${audioState.availableSystemVoices.size} 个系统语音（默认开箱即用，兼容 TTS Server）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TtsEngineType.EDGE_TTS_PROXY -> {
                            OutlinedTextField(
                                value = edgeUrl,
                                onValueChange = { edgeUrl = it },
                                label = { Text("Edge-TTS 代理接口 URL (/v1/audio/speech)") },
                                placeholder = { Text("http://192.168.1.100:5050/v1/audio/speech") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = edgeKey,
                                onValueChange = { edgeKey = it },
                                label = { Text("代理 API Key（可选）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        TtsEngineType.AZURE_SPEECH -> {
                            OutlinedTextField(
                                value = azureKey,
                                onValueChange = { azureKey = it },
                                label = { Text("Azure Speech Subscription Key") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = azureRegion,
                                onValueChange = { azureRegion = it },
                                label = { Text("Azure Region（如 eastasia / eastus）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (prefs.ttsEngineType != TtsEngineType.SYSTEM_TTS) {
                        Text("主力 Neural 音色预设", style = MaterialTheme.typography.labelMedium)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TtsVoicePresets.neuralVoices.forEach { preset ->
                                FilterChip(
                                    selected = prefs.neuralVoiceId == preset.id,
                                    onClick = { viewModel.updateTtsConfig(neuralVoiceId = preset.id) },
                                    label = {
                                        Text("${preset.name}（${preset.tomatoTag}）")
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = TomatoRed
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        Button(
                            onClick = {
                                viewModel.updateTtsConfig(
                                    azureKey = azureKey,
                                    azureRegion = azureRegion,
                                    edgeProxyUrl = edgeUrl,
                                    edgeProxyKey = edgeKey
                                )
                            },
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("save_tts_config_button")
                        ) {
                            Text("保存 Neural TTS 接口配置")
                        }
                    }

                    // Speech Rate Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("默认朗读倍速", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = String.format(Locale.US, "%.1fx", speechRate),
                            style = MaterialTheme.typography.titleSmall,
                            color = TomatoRed
                        )
                    }
                    Slider(
                        value = speechRate,
                        onValueChange = { speechRate = (Math.round(it * 10f) / 10f).coerceIn(0.5f, 3.0f) },
                        onValueChangeFinished = { viewModel.updateTtsConfig(speechRate = speechRate) },
                        valueRange = 0.5f..3.0f,
                        steps = 24,
                        colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed)
                    )
                }
            }
        }

        // TXT Regex & Online Pre-Cache Settings Card
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Tune, contentDescription = null, tint = TomatoRed)
                        Spacer(Modifier.width(8.dp))
                        Text("导入分章正则与在线预缓存", style = MaterialTheme.typography.titleMedium)
                    }

                    OutlinedTextField(
                        value = txtRegex,
                        onValueChange = { txtRegex = it },
                        label = { Text("默认 TXT 分章正则表达式") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("在线静默预缓存章数：$preCacheCount 章", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { if (preCacheCount > 1) preCacheCount-- },
                                modifier = Modifier.height(48.dp)
                            ) { Text("-1") }
                            OutlinedButton(
                                onClick = { if (preCacheCount < 20) preCacheCount++ },
                                modifier = Modifier.height(48.dp)
                            ) { Text("+1") }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(
                            onClick = {
                                txtRegex = AppPreferences.DEFAULT_TXT_CHAPTER_REGEX
                                preCacheCount = 5
                            }
                        ) {
                            Text("恢复默认")
                        }
                        Button(
                            onClick = { viewModel.updateImportAndCacheSettings(txtRegex, preCacheCount) },
                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                            shape = RoundedCornerShape(22.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("保存解析与缓存设置")
                        }
                    }
                }
            }
        }

        // Local Cache Cleanup Card
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.CleaningServices, contentDescription = null, tint = TomatoRed)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("本地缓存清理", style = MaterialTheme.typography.titleSmall)
                            val mb = cacheBytes / (1024.0 * 1024.0)
                            Text(
                                text = String.format(Locale.US, "在线章节与 TTS 音频缓存：%.2f MB", mb),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { viewModel.clearLocalCaches() },
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("clear_cache_button")
                    ) {
                        Text("清理缓存", color = TomatoRed)
                    }
                }
            }
        }

        // App Version & In-App Update Card
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = TomatoRed)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("应用版本与更新", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "当前版本：v${BuildConfig.VERSION_NAME}（支持应用内下载与服务端更新推送）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { viewModel.checkAppUpdate(manual = true) },
                        enabled = !updateState.isChecking,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("check_update_button")
                    ) {
                        if (updateState.isChecking) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("检查更新", color = TomatoRed)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatPillItem(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.86f)
        )
    }
}
