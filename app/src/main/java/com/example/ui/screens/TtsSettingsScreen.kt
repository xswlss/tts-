package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.CustomTtsPresets
import com.example.data.local.EdgeTtsStylePreset
import com.example.data.local.ResolvedEdgeProsody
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
    onOpenAudioStudio: () -> Unit = {},
    onOpenTextCleanup: () -> Unit = {},
    onOpenPronunciation: () -> Unit = {},
    onOpenSmartSegmentation: () -> Unit = {}
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val isTestingCustomTts by viewModel.isTestingCustomTts.collectAsStateWithLifecycle()
    val localDownloadState by viewModel.localModelDownloadState.collectAsStateWithLifecycle()
    val isKokoroInstalled by viewModel.isKokoroModelInstalled.collectAsStateWithLifecycle()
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
    var showCustomHelpDialog by remember { mutableStateOf(false) }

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
            // 1. Cloud Chapter Audio Card
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 1)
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
                                text = "云端章节音频",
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
                            Text(
                                text = "优先播放云端章节音频",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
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
                                        text = "后台预拉取",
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
                            Text(
                                text = "异常自动切系统语音",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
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

            // 1.5 Compact Entry Row to Audio Synth Studio
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                        .pressScaleFeedback(pressedScale = 0.98f)
                        .clickable { onOpenAudioStudio() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "语音压制合成台",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = TomatoRed,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (prefs.isCloudApproved) "已就绪" else "未授权",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "进入合成台",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 1.6 Compact Entry Row to Speech Text Cleanup Settings
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                        .pressScaleFeedback(pressedScale = 0.98f)
                        .clickable { onOpenTextCleanup() }
                        .testTag("tts_settings_open_cleanup_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "朗读文本净化",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = prefs.textCleanupConfig.activeRuleSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (prefs.textCleanupConfig.enabled) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "进入朗读文本净化",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 1.7 Compact Entry Row to Pronunciation Dictionary Settings
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                        .pressScaleFeedback(pressedScale = 0.98f)
                        .clickable { onOpenPronunciation() }
                        .testTag("tts_settings_open_pronunciation_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "发音词典与多音字",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = prefs.pronunciationConfig.activeRuleSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (prefs.pronunciationConfig.enabled) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "进入发音词典与多音字",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 1.8 Compact Entry Row to Smart Segmentation Settings
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                        .pressScaleFeedback(pressedScale = 0.98f)
                        .clickable { onOpenSmartSegmentation() }
                        .testTag("tts_settings_open_segmentation_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "智能断句与停顿",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = prefs.smartSegmentationConfig.activeSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (prefs.smartSegmentationConfig.enabled) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "进入智能断句与停顿",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
                        .staggeredMenuEntrance(entrance, index = 3)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "实时朗读引擎",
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

            // 3. Animated Engine-Specific Configuration Card
            item {
                AnimatedContent(
                    targetState = prefs.ttsEngineType,
                    transitionSpec = {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(150))
                    },
                    label = "tts_engine_detail_panel"
                ) { activeEngine ->
                    when (activeEngine) {
                        TtsEngineType.CUSTOM_HTTP -> {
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
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "自定义 HTTP 接口",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        IconButton(
                                            onClick = { showCustomHelpDialog = true },
                                            modifier = Modifier
                                                .size(32.dp)
                                                .pressScaleFeedback(pressedScale = 0.88f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.HelpOutline,
                                                contentDescription = "占位符说明",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }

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
                                        label = { Text("显示名称") },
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
                                        label = { Text("接口地址") },
                                        placeholder = { Text("https://api.example.com/v1/audio/speech") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("custom_tts_url_input")
                                    )

                                    OutlinedTextField(
                                        value = customVoice,
                                        onValueChange = { customVoice = it },
                                        label = { Text("音色 ID") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    OutlinedTextField(
                                        value = customHeaders,
                                        onValueChange = { customHeaders = it },
                                        label = { Text("请求头") },
                                        placeholder = { Text("Authorization: Bearer KEY") },
                                        minLines = 2,
                                        maxLines = 4,
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    if (!customMethod.equals("GET", ignoreCase = true)) {
                                        OutlinedTextField(
                                            value = customBody,
                                            onValueChange = { customBody = it },
                                            label = { Text("请求体模板") },
                                            minLines = 3,
                                            maxLines = 6,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    Text("响应格式", style = MaterialTheme.typography.labelLarge)
                                    val responseFormats = listOf(
                                        "audio" to "音频流",
                                        "json_base64" to "Base64",
                                        "json_hex" to "Hex",
                                        "json_url" to "音频链接"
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
                                            label = { Text("JSON 音频字段") },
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
                                                Text("测试中…")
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

                        TtsEngineType.LOCAL_NEURAL_TTS -> {
                            val activeModelId = prefs.localNeuralModelId
                            val activeSpec = com.example.audio.localneural.LocalNeuralModelCatalog.modelById(activeModelId)
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = "内置神经语音与模型管理",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    // Model selector cards
                                    com.example.audio.localneural.LocalNeuralModelCatalog.MODELS.forEach { spec ->
                                        val isSelected = activeModelId == spec.id
                                        val isKokoro = spec.id == com.example.audio.localneural.LocalNeuralModelCatalog.KOKORO_V1_1_ID
                                        val ready = !isKokoro || isKokoroInstalled
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) TomatoRed.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable {
                                                    if (ready) viewModel.selectLocalNeuralModel(spec.id)
                                                }
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = spec.displayName,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (isSelected) TomatoRed else MaterialTheme.colorScheme.onSurface
                                                        )
                                                        Text(
                                                            text = spec.subtitle,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                    if (isSelected) {
                                                        Icon(Icons.Filled.Check, contentDescription = "已选中", tint = TomatoRed)
                                                    }
                                                }
                                                if (isKokoro) {
                                                    if (localDownloadState.isDownloading) {
                                                        androidx.compose.material3.LinearProgressIndicator(
                                                            progress = { localDownloadState.progress.coerceIn(0f, 1f) },
                                                            modifier = Modifier.fillMaxWidth(),
                                                            color = TomatoRed
                                                        )
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Text(
                                                                text = localDownloadState.statusText,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                modifier = Modifier.weight(1f)
                                                            )
                                                            TextButton(onClick = { viewModel.cancelKokoroDownload() }) {
                                                                Text("取消", color = TomatoRed)
                                                            }
                                                        }
                                                    } else if (isKokoroInstalled) {
                                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            if (!isSelected) {
                                                                Button(
                                                                    onClick = { viewModel.selectLocalNeuralModel(spec.id) },
                                                                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                                                                ) { Text("启用") }
                                                            }
                                                            OutlinedButton(onClick = { viewModel.deleteKokoroModel() }) {
                                                                Text("删除模型")
                                                            }
                                                        }
                                                    } else {
                                                        Button(
                                                            onClick = { viewModel.downloadKokoroModel() },
                                                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                                                        ) { Text("下载高清包 (~${spec.approxSizeMb}MB)") }
                                                        localDownloadState.error?.let { err ->
                                                            Text(
                                                                text = err,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.error
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                    Text(
                                        text = "推荐角色音色（点按切换并试听）",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        com.example.audio.localneural.LocalNeuralModelCatalog.PRESETS.forEach { preset ->
                                            val isSelected = prefs.neuralVoiceId == preset.id
                                            val sid = if (activeModelId == com.example.audio.localneural.LocalNeuralModelCatalog.KOKORO_V1_1_ID) {
                                                preset.kokoroSid
                                            } else {
                                                preset.aishell3Sid
                                            }
                                            FilterChip(
                                                selected = isSelected,
                                                onClick = {
                                                    viewModel.selectLocalNeuralSpeaker(sid, preset.id)
                                                    viewModel.auditionLocalVoice(preset.id, preset.label)
                                                },
                                                label = { Text(preset.label) },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                                    selectedLabelColor = TomatoRed
                                                )
                                            )
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                    val maxSid = (activeSpec.numSpeakers - 1).coerceAtLeast(1)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "自定义说话人编号：#${prefs.localNeuralSpeakerId.coerceIn(0, maxSid)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = {
                                                val s = prefs.localNeuralSpeakerId.coerceIn(0, maxSid)
                                                viewModel.auditionLocalVoice("local_sid_$s", "音色 #$s")
                                            }
                                        ) {
                                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp), tint = TomatoRed)
                                            Spacer(Modifier.width(2.dp))
                                            Text("试听", color = TomatoRed)
                                        }
                                    }
                                    Slider(
                                        value = prefs.localNeuralSpeakerId.coerceIn(0, maxSid).toFloat(),
                                        onValueChange = { value ->
                                            viewModel.selectLocalNeuralSpeaker(value.roundToInt().coerceIn(0, maxSid))
                                        },
                                        valueRange = 0f..maxSid.toFloat(),
                                        colors = SliderDefaults.colors(
                                            thumbColor = TomatoRed,
                                            activeTrackColor = TomatoRed
                                        )
                                    )
                                }
                            }
                        }

                        TtsEngineType.EDGE_TTS_PROXY -> {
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
                                        text = "微软 Edge 语音",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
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
                                            Text("试听中…")
                                        } else {
                                            Icon(
                                                imageVector = Icons.Filled.PlayArrow,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text("试听当前音色")
                                        }
                                    }
                                }
                            }
                        }

                        TtsEngineType.AZURE_SPEECH -> {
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
                                        text = "Azure 语音配置",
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
                                        placeholder = { Text("eastasia / eastus") },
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
                                        Text("保存配置")
                                    }
                                }
                            }
                        }

                        TtsEngineType.SYSTEM_TTS -> {
                            // No extra configuration needed for System TTS
                        }
                    }
                }
            }

            // 3.5 Edge / Azure Emotion, Tone, Speed, Pitch & Volume Tuning Card
            if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY ||
                prefs.ttsEngineType == TtsEngineType.AZURE_SPEECH
            ) {
                item {
                    val activeStyle = EdgeTtsStylePreset.fromName(prefs.edgeTtsStyle)
                    var localIntensity by remember(prefs.edgeTtsStyleIntensity) { mutableStateOf(prefs.edgeTtsStyleIntensity) }
                    var localRate by remember(prefs.edgeTtsRatePercent) { mutableStateOf(prefs.edgeTtsRatePercent.toFloat()) }
                    var localPitch by remember(prefs.edgeTtsPitchHz) { mutableStateOf(prefs.edgeTtsPitchHz.toFloat()) }
                    var localVolume by remember(prefs.edgeTtsVolumePercent) { mutableStateOf(prefs.edgeTtsVolumePercent.toFloat()) }
                    val resolved = ResolvedEdgeProsody.resolve(
                        styleName = activeStyle.name,
                        styleIntensity = localIntensity,
                        ratePercent = localRate.roundToInt(),
                        pitchHz = localPitch.roundToInt(),
                        volumePercent = localVolume.roundToInt()
                    )

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edge_prosody_tuning_card")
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
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "语气感情与声线微调",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${activeStyle.displayName} · 语速 ${resolved.rateAttr} · 音调 ${resolved.pitchAttr} · 音量 ${resolved.volumeAttr}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TomatoRed
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        localIntensity = 1.0f
                                        localRate = 0f
                                        localPitch = 0f
                                        localVolume = 0f
                                        viewModel.updateTtsConfig(
                                            edgeTtsStyle = EdgeTtsStylePreset.DEFAULT.name,
                                            edgeTtsStyleIntensity = 1.0f,
                                            edgeTtsRatePercent = 0,
                                            edgeTtsPitchHz = 0,
                                            edgeTtsVolumePercent = 0,
                                            silent = true
                                        )
                                    }
                                ) {
                                    Text("恢复默认", color = TomatoRed)
                                }
                            }

                            Text(
                                text = "选择语气与情感风格（${activeStyle.description}）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                EdgeTtsStylePreset.entries.forEach { preset ->
                                    val selected = activeStyle == preset
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            viewModel.updateTtsConfig(
                                                edgeTtsStyle = preset.name,
                                                silent = true
                                            )
                                        },
                                        label = { Text(preset.displayName) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = TomatoRed,
                                            selectedLabelColor = Color.White
                                        ),
                                        modifier = Modifier
                                            .pressScaleFeedback(pressedScale = 0.94f)
                                            .testTag("edge_style_chip_${preset.name.lowercase()}")
                                    )
                                }
                            }

                            if (activeStyle != EdgeTtsStylePreset.DEFAULT) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("情感语气强度", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = String.format(java.util.Locale.US, "%.1fx", localIntensity),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = TomatoRed,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Slider(
                                        value = localIntensity,
                                        onValueChange = { localIntensity = (it * 10f).roundToInt() / 10f },
                                        onValueChangeFinished = {
                                            viewModel.updateTtsConfig(
                                                edgeTtsStyleIntensity = localIntensity,
                                                silent = true
                                            )
                                        },
                                        valueRange = 0.5f..2.0f,
                                        colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("神经原生语速微调", style = MaterialTheme.typography.bodyMedium)
                                    val rInt = localRate.roundToInt()
                                    Text(
                                        text = "${if (rInt >= 0) "+" else ""}$rInt%",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Slider(
                                    value = localRate,
                                    onValueChange = { localRate = (it / 5f).roundToInt() * 5f },
                                    onValueChangeFinished = {
                                        viewModel.updateTtsConfig(
                                            edgeTtsRatePercent = localRate.roundToInt(),
                                            silent = true
                                        )
                                    },
                                    valueRange = -50f..100f,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("声线音调高低（Pitch）", style = MaterialTheme.typography.bodyMedium)
                                    val pInt = localPitch.roundToInt()
                                    Text(
                                        text = "${if (pInt >= 0) "+" else ""}${pInt}Hz",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Slider(
                                    value = localPitch,
                                    onValueChange = { localPitch = (it / 2f).roundToInt() * 2f },
                                    onValueChangeFinished = {
                                        viewModel.updateTtsConfig(
                                            edgeTtsPitchHz = localPitch.roundToInt(),
                                            silent = true
                                        )
                                    },
                                    valueRange = -40f..40f,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("人声音量增益", style = MaterialTheme.typography.bodyMedium)
                                    val vInt = localVolume.roundToInt()
                                    Text(
                                        text = "${if (vInt >= 0) "+" else ""}$vInt%",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Slider(
                                    value = localVolume,
                                    onValueChange = { localVolume = (it / 5f).roundToInt() * 5f },
                                    onValueChangeFinished = {
                                        viewModel.updateTtsConfig(
                                            edgeTtsVolumePercent = localVolume.roundToInt(),
                                            silent = true
                                        )
                                    },
                                    valueRange = -50f..50f,
                                    colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY) {
                                OutlinedButton(
                                    onClick = { viewModel.previewEdgeVoice(prefs.neuralVoiceId) },
                                    enabled = !isTestingCustomTts,
                                    shape = RoundedCornerShape(22.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                        tint = TomatoRed,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (isTestingCustomTts) "合成试听中…" else "按当前语气与声线试听",
                                        color = TomatoRed
                                    )
                                }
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

    if (showCustomHelpDialog) {
        AlertDialog(
            onDismissRequest = { showCustomHelpDialog = false },
            title = { Text("自定义 HTTP 接口说明", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "• GET 地址或 POST 请求体均支持占位符：{{text}}、{{voice}}、{{speed}}。\n" +
                        "• 请求头支持每行 Key: Value 或标准 JSON 对象。\n" +
                        "• 若响应为 JSON 格式，字段路径支持点号嵌套（例如 data.audio）。",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                TextButton(onClick = { showCustomHelpDialog = false }) {
                    Text("知道了")
                }
            }
        )
    }
}
