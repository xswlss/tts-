package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.CustomTtsPresets
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TtsSettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onOpenAudioStudio: () -> Unit = {}
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val isTestingCustomTts by viewModel.isTestingCustomTts.collectAsStateWithLifecycle()
    val entrance = rememberSecondaryEntranceDriver()

    var azureKey by remember { mutableStateOf(prefs.azureApiKey) }
    var azureRegion by remember { mutableStateOf(prefs.azureRegion) }

    var customName by remember { mutableStateOf(prefs.customTtsName) }
    var customUrl by remember { mutableStateOf(prefs.customTtsUrl) }
    var customMethod by remember { mutableStateOf(prefs.customTtsMethod) }
    var customHeaders by remember { mutableStateOf(prefs.customTtsHeaders) }
    var customBody by remember { mutableStateOf(prefs.customTtsBodyTemplate) }
    var customVoice by remember { mutableStateOf(prefs.customTtsVoice) }
    var customFormat by remember { mutableStateOf(prefs.customTtsResponseFormat) }
    var customJsonField by remember { mutableStateOf(prefs.customTtsJsonAudioField) }
    var customInitialized by remember { mutableStateOf(false) }

    LaunchedEffect(prefs.azureApiKey, prefs.azureRegion) {
        if (azureKey.isEmpty() && prefs.azureApiKey.isNotEmpty()) azureKey = prefs.azureApiKey
        if (azureRegion.isEmpty() && prefs.azureRegion.isNotEmpty()) azureRegion = prefs.azureRegion
    }

    LaunchedEffect(prefs.customTtsUrl, prefs.customTtsName) {
        if (!customInitialized) {
            customName = prefs.customTtsName
            customUrl = prefs.customTtsUrl
            customMethod = prefs.customTtsMethod
            customHeaders = prefs.customTtsHeaders
            customBody = prefs.customTtsBodyTemplate
            customVoice = prefs.customTtsVoice
            customFormat = prefs.customTtsResponseFormat
            customJsonField = prefs.customTtsJsonAudioField
            customInitialized = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("听书引擎与音色") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("tts_settings_back_button")
                    ) {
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Speed adjustment reminder
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 1)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = TomatoRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "播放倍速已放在听书界面底部「倍速」按钮，听书时可随时微调并自动记住。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // 1. Cloud Chapter Audio & 3-Tier Smart Scheduling Card
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.CloudQueue,
                                contentDescription = null,
                                tint = TomatoRed,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "云端章节音频与智能互补",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updateTtsConfig(
                                        preferCloudChapterAudio = !prefs.preferCloudChapterAudio,
                                        silent = true
                                    )
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("优先播放云端精制章节音频", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "AI 或云端 TTS 预生成整章音轨后自动接管播放，并按时间轴逐句同步高亮正文",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = prefs.preferCloudChapterAudio,
                                onCheckedChange = {
                                    viewModel.updateTtsConfig(preferCloudChapterAudio = it, silent = true)
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                                modifier = Modifier.testTag("switch_prefer_cloud_audio")
                            )
                        }

                        if (prefs.preferCloudChapterAudio) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "按进度后台预拉取后续章节",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "${prefs.audioPrefetchChapterCount} 章",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Slider(
                                    value = prefs.audioPrefetchChapterCount.toFloat(),
                                    onValueChange = { v ->
                                        viewModel.updateTtsConfig(
                                            audioPrefetchChapterCount = v.roundToInt().coerceIn(1, 5),
                                            silent = true
                                        )
                                    },
                                    valueRange = 1f..5f,
                                    steps = 3,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("slider_audio_prefetch_count")
                                )
                                Text(
                                    text = "听书时自动缓存接下来几章音频，不占整本存储空间，切章零卡顿",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updateTtsConfig(
                                        autoFallbackToSystemTts = !prefs.autoFallbackToSystemTts,
                                        silent = true
                                    )
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("断网或接口异常自动切系统语音兜底", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "当云端音轨或大厂/自建 API 不可用时无缝回落为本机 TTS，不断句不中断",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = prefs.autoFallbackToSystemTts,
                                onCheckedChange = {
                                    viewModel.updateTtsConfig(autoFallbackToSystemTts = it, silent = true)
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                                modifier = Modifier.testTag("switch_auto_fallback_tts")
                            )
                        }
                    }
                }
            }

            // 1.5 Entry Card to Standalone Audio Synth Studio Dashboard
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 3)
                        .pressScaleFeedback(pressedScale = 0.98f)
                        .clickable { onOpenAudioStudio() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "打开独立「语音压制合成台」仪表盘",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = TomatoRed
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (prefs.isCloudApproved) {
                                    "查看剩余点数、预估可压时长、自动 vLLM 路由与紧急断连"
                                } else {
                                    "需先在「云端连接」通过服务端审批后使用"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onOpenAudioStudio,
                            modifier = Modifier.menuButtonMotion(entrance, index = 4)
                        ) {
                            Text("进入合成台")
                        }
                    }
                }
            }

            // 2. Real-time TTS Engine Selection Card
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 5)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "实时朗读引擎（未命中云端音轨时使用）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )

                        TtsEngineType.entries.forEachIndexed { engineIdx, engine ->
                            val selected = prefs.ttsEngineType == engine
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuButtonMotion(
                                        progressProvider = entrance,
                                        index = 5 + engineIdx,
                                        slideOffsetDp = 10.dp,
                                        pressedScale = 0.98f
                                    )
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        else Color.Transparent
                                    )
                                    .clickable { viewModel.updateTtsConfig(engineType = engine) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp)
                                    .testTag("tts_engine_${engine.name}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { viewModel.updateTtsConfig(engineType = engine) },
                                    colors = RadioButtonDefaults.colors(selectedColor = TomatoRed)
                                )
                                Spacer(Modifier.width(4.dp))
                                Column {
                                    Text(engine.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = engine.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3A. Custom HTTP TTS Engine Full Configuration Card
            if (prefs.ttsEngineType == TtsEngineType.CUSTOM_HTTP) {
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
                                text = "自定义 HTTP TTS 接口配置",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "一键套用常见自建或大厂模板，也可按任意接口文档自由定制：",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                CustomTtsPresets.all.forEachIndexed { presetIdx, preset ->
                                    val isCurrentPreset = customName == preset.name
                                    FilterChip(
                                        selected = isCurrentPreset,
                                        onClick = {
                                            customName = preset.name
                                            customUrl = preset.urlHint
                                            customMethod = preset.method
                                            customHeaders = preset.headersTemplate
                                            customBody = preset.bodyTemplate
                                            customVoice = preset.defaultVoice
                                            customFormat = preset.responseFormat
                                            customJsonField = preset.jsonAudioField
                                        },
                                        label = { Text(preset.name) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TomatoRed,
                                            selectedLabelColor = Color.White
                                        ),
                                        modifier = Modifier
                                            .menuButtonMotion(entrance, index = 6 + presetIdx, slideOffsetDp = 8.dp)
                                            .testTag("custom_tts_preset_${preset.id}")
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = customName,
                                onValueChange = { customName = it },
                                label = { Text("接口显示名称") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("请求方式", style = MaterialTheme.typography.labelLarge)
                                listOf("POST", "GET").forEach { m ->
                                    FilterChip(
                                        selected = customMethod.equals(m, ignoreCase = true),
                                        onClick = { customMethod = m },
                                        label = { Text(m) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TomatoRed,
                                            selectedLabelColor = Color.White
                                        ),
                                        modifier = Modifier.pressScaleFeedback(pressedScale = 0.93f)
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = customUrl,
                                onValueChange = { customUrl = it },
                                label = { Text("接口地址（GET 模式可含 {{text}} / {{voice}}）") },
                                placeholder = { Text("https://api.example.com/v1/audio/speech") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("custom_tts_url_input")
                            )

                            OutlinedTextField(
                                value = customVoice,
                                onValueChange = { customVoice = it },
                                label = { Text("音色 / Speaker ID（对应 {{voice}}）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = customHeaders,
                                onValueChange = { customHeaders = it },
                                label = { Text("请求头（每行一项 Key: Value，或 JSON 对象）") },
                                placeholder = { Text("Authorization: Bearer 你的密钥") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )

                            if (!customMethod.equals("GET", ignoreCase = true)) {
                                OutlinedTextField(
                                    value = customBody,
                                    onValueChange = { customBody = it },
                                    label = { Text("POST 请求体模板（支持 {{text}}、{{voice}}、{{speed}}）") },
                                    minLines = 3,
                                    maxLines = 6,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Text("响应音频解析格式", style = MaterialTheme.typography.labelLarge)
                            val responseFormats = listOf(
                                "audio" to "音频流直出",
                                "json_base64" to "JSON Base64",
                                "json_hex" to "JSON Hex",
                                "json_url" to "JSON 音频链接"
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                responseFormats.forEach { (code, label) ->
                                    FilterChip(
                                        selected = customFormat == code,
                                        onClick = { customFormat = code },
                                        label = { Text(label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TomatoRed,
                                            selectedLabelColor = Color.White
                                        ),
                                        modifier = Modifier.pressScaleFeedback(pressedScale = 0.93f)
                                    )
                                }
                            }

                            if (customFormat != "audio") {
                                OutlinedTextField(
                                    value = customJsonField,
                                    onValueChange = { customJsonField = it },
                                    label = { Text("JSON 字段路径（支持点号嵌套，如 data.audio）") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        viewModel.updateTtsConfig(
                                            engineType = TtsEngineType.CUSTOM_HTTP,
                                            customTtsName = customName,
                                            customTtsUrl = customUrl,
                                            customTtsMethod = customMethod,
                                            customTtsHeaders = customHeaders,
                                            customTtsBodyTemplate = customBody,
                                            customTtsVoice = customVoice,
                                            customTtsResponseFormat = customFormat,
                                            customTtsJsonAudioField = customJsonField
                                        )
                                    },
                                    shape = RoundedCornerShape(22.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .menuButtonMotion(entrance, index = 8)
                                        .testTag("save_custom_tts_button")
                                ) {
                                    Text("仅保存")
                                }

                                Button(
                                    onClick = {
                                        viewModel.saveAndTestCustomTts(
                                            name = customName,
                                            url = customUrl,
                                            method = customMethod,
                                            headers = customHeaders,
                                            bodyTemplate = customBody,
                                            voice = customVoice,
                                            responseFormat = customFormat,
                                            jsonAudioField = customJsonField
                                        )
                                    },
                                    enabled = !isTestingCustomTts,
                                    shape = RoundedCornerShape(22.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                    modifier = Modifier
                                        .weight(1.3f)
                                        .height(48.dp)
                                        .menuButtonMotion(entrance, index = 9, enabled = !isTestingCustomTts)
                                        .testTag("test_custom_tts_button")
                                ) {
                                    if (isTestingCustomTts) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("合成测试中…")
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("保存并试听")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3B. Built-in Microsoft Edge Direct Status Card (Zero External Config)
            if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY) {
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
                                text = "微软 Edge 官方语音（内置免配置）",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "已将微软 Edge 官方神经网络语音直连内置到软件内部，无需部署或填写任何外部代理接口与密钥，联网即可直接朗读，断网时自动切回系统语音兜底。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { viewModel.previewEdgeVoice(prefs.neuralVoiceId) },
                                enabled = !isTestingCustomTts,
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .menuButtonMotion(entrance, index = 8, enabled = !isTestingCustomTts)
                                    .testTag("preview_edge_tts_button")
                            ) {
                                if (isTestingCustomTts) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在连接微软官方语音试听…")
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("试听当前微软官方音色")
                                }
                            }
                        }
                    }
                }
            }

            // 3C. Azure Official Speech Credentials Card (Only when Azure is selected)
            if (prefs.ttsEngineType == TtsEngineType.AZURE_SPEECH) {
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
                                text = "Azure 官方语音配置",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            OutlinedTextField(
                                value = azureKey,
                                onValueChange = { azureKey = it },
                                label = { Text("Azure Speech 密钥") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = azureRegion,
                                onValueChange = { azureRegion = it },
                                label = { Text("服务区域") },
                                placeholder = { Text("例如 eastasia / eastus") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    viewModel.updateTtsConfig(
                                        azureKey = azureKey,
                                        azureRegion = azureRegion
                                    )
                                },
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .menuButtonMotion(entrance, index = 8)
                                    .testTag("save_tts_credentials_button")
                            ) {
                                Text("保存引擎配置")
                            }
                        }
                    }
                }
            }

            // 4. Neural Voice Selection (for Built-in Edge-TTS / Azure)
            if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY ||
                prefs.ttsEngineType == TtsEngineType.AZURE_SPEECH
            ) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "选择微软自然情感音色",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(8.dp))
                            TtsVoicePresets.neuralVoices.forEachIndexed { idx, voice ->
                                val isSelected = prefs.neuralVoiceId == voice.id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuButtonMotion(
                                            progressProvider = entrance,
                                            index = 7 + idx,
                                            slideOffsetDp = 10.dp,
                                            pressedScale = 0.98f
                                        )
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                            else Color.Transparent
                                        )
                                        .clickable { viewModel.updateTtsConfig(neuralVoiceId = voice.id) }
                                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(voice.name, style = MaterialTheme.typography.titleSmall)
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = voice.gender,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (voice.recommended) {
                                                Spacer(Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = TomatoRed
                                                ) {
                                                    Text(
                                                        text = "推荐",
                                                        color = Color.White,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = voice.tomatoTag,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY) {
                                        IconButton(
                                            onClick = {
                                                viewModel.updateTtsConfig(neuralVoiceId = voice.id, silent = true)
                                                viewModel.previewEdgeVoice(voice.id)
                                            },
                                            enabled = !isTestingCustomTts
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.PlayArrow,
                                                contentDescription = "试听${voice.name}",
                                                tint = TomatoRed,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "已选中",
                                            tint = TomatoRed,
                                            modifier = Modifier.padding(end = 6.dp)
                                        )
                                    }
                                }
                                if (idx < TtsVoicePresets.neuralVoices.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
