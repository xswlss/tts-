package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agent.AgentPromptConfig
import com.example.agent.AgentPromptDefaults
import com.example.agent.LegadoRuleEngine
import com.example.agent.LlmProviderRegistry
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.AgentViewModel
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AgentSettingsScreen(
    viewModel: AgentViewModel,
    onBack: () -> Unit
) {
    val cfg by viewModel.config.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val localBookCount by viewModel.localBookCount.collectAsStateWithLifecycle()
    val bookSources by viewModel.bookSources.collectAsStateWithLifecycle()
    val blockedDomainCount by viewModel.blockedDomainCount.collectAsStateWithLifecycle()
    val isImportingSources by viewModel.isImportingSources.collectAsStateWithLifecycle()
    val toastMsg by viewModel.toastMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val entrance = rememberSecondaryEntranceDriver()

    var providerId by remember(cfg.providerId) { mutableStateOf(cfg.providerId) }
    var apiKey by remember(cfg.apiKey, cfg.providerId) { mutableStateOf(cfg.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var baseUrl by remember(cfg.baseUrl, cfg.providerId) { mutableStateOf(cfg.baseUrl) }
    var model by remember(cfg.model, cfg.providerId) {
        mutableStateOf(LlmProviderRegistry.resolveEffectiveModel(cfg.providerId, cfg.model))
    }
    var streamEnabled by remember(cfg.streamEnabled) { mutableStateOf(cfg.streamEnabled) }
    var thinkingEnabled by remember(cfg.thinkingEnabled) { mutableStateOf(cfg.thinkingEnabled) }
    var reasoningEffort by remember(cfg.reasoningEffort) { mutableStateOf(cfg.reasoningEffort) }
    var useDeepSeekSearchApi by remember(cfg.useDeepSeekSearchApi) { mutableStateOf(cfg.useDeepSeekSearchApi) }
    var temperature by remember(cfg.temperature) { mutableFloatStateOf(cfg.temperature) }
    var maxToolSteps by remember(cfg.maxToolSteps) { mutableIntStateOf(cfg.maxToolSteps) }

    var personaPrompt by remember(cfg.prompts.personaPrompt) { mutableStateOf(cfg.prompts.personaPrompt) }
    var bookSearchPrompt by remember(cfg.prompts.bookSearchPrompt) { mutableStateOf(cfg.prompts.bookSearchPrompt) }
    var toolRulesPrompt by remember(cfg.prompts.toolRulesPrompt) { mutableStateOf(cfg.prompts.toolRulesPrompt) }
    var outputStylePrompt by remember(cfg.prompts.outputStylePrompt) { mutableStateOf(cfg.prompts.outputStylePrompt) }

    var showAssembledPreview by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showImportSourceDialog by remember { mutableStateOf(false) }
    var showSourceListExpanded by remember { mutableStateOf(false) }
    var importSourceInput by remember { mutableStateOf("") }
    var newPresetName by remember { mutableStateOf("") }
    var newPresetDesc by remember { mutableStateOf("") }

    val selectedProvider = remember(providerId) { LlmProviderRegistry.findById(providerId) }
    val isModelLocked = selectedProvider.lockToDefaultModel
    val supportsThinkingToggle = selectedProvider.supportsThinkingToggle
    val isReasoning = remember(model, supportsThinkingToggle, thinkingEnabled) {
        LlmProviderRegistry.isReasoningModel(model) || (supportsThinkingToggle && thinkingEnabled)
    }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    val allPresets = remember(cfg.customPresets) {
        AgentPromptDefaults.builtInPresets + cfg.customPresets
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Agent 多模型与提示词管理", fontWeight = FontWeight.Bold)
                        Text(
                            text = "多供应商 SSE 流式 · 17 项官方搜索/精准封面/按标签找书与书源",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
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
            // 1. Multi-Provider LLM API Configuration Card
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 1)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = null,
                                tint = TomatoRed,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "模型供应商与 API 接入（仅存本机）",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Text(
                            text = "选择模型供应商（每个供应商独立记住密钥与模型）",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LlmProviderRegistry.providers.forEachIndexed { idx, p ->
                                val hasSavedKey = !cfg.providerProfiles[p.id]?.apiKey.isNullOrBlank() ||
                                    (cfg.providerId == p.id && cfg.apiKey.isNotBlank())
                                FilterChip(
                                    selected = providerId == p.id,
                                    onClick = {
                                        providerId = p.id
                                        val saved = cfg.providerProfiles[p.id]
                                        apiKey = saved?.apiKey ?: if (cfg.providerId == p.id) cfg.apiKey else ""
                                        baseUrl = saved?.baseUrl?.takeIf { it.isNotBlank() } ?: p.defaultBaseUrl
                                        model = LlmProviderRegistry.resolveEffectiveModel(p.id, saved?.model)
                                    },
                                    label = {
                                        Text(if (hasSavedKey) "${p.shortName} ✓" else p.shortName)
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TomatoRed,
                                        selectedLabelColor = Color.White
                                    ),
                                    modifier = Modifier.menuButtonMotion(entrance, index = 2 + idx.coerceAtMost(5), slideOffsetDp = 8.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("${selectedProvider.name} API Key") },
                            placeholder = { Text(selectedProvider.apiKeyPlaceholder) },
                            singleLine = true,
                            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showApiKey = !showApiKey },
                                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.88f)
                                ) {
                                    Icon(
                                        imageVector = if (showApiKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (showApiKey) "隐藏密钥" else "显示密钥"
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (isModelLocked) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MewcpMidnightBlue.copy(alpha = 0.08f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = null,
                                        tint = MewcpMidnightBlue,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "已锁定最新模型：${LlmProviderRegistry.DEEPSEEK_LATEST_MODEL_NAME}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MewcpMidnightBlue
                                        )
                                        Text(
                                            text = "官方 API 模型 ID：${selectedProvider.defaultModel}（1M 上下文 · 仅允许接入最新模型，已禁用旧版 V3 / R1）",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = selectedProvider.defaultModel,
                                onValueChange = {},
                                readOnly = true,
                                enabled = false,
                                label = { Text("模型名称 Model ID（已锁定最新）") },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = "已锁定最新模型"
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            if (selectedProvider.suggestedModels.isNotEmpty()) {
                                Text(
                                    text = "快捷模型预设（下方输入框也可填任意模型 ID）",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    selectedProvider.suggestedModels.forEach { (mId, label) ->
                                        FilterChip(
                                            selected = model == mId,
                                            onClick = { model = mId },
                                            label = { Text(label) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = MewcpMidnightBlue,
                                                selectedLabelColor = Color.White
                                            )
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = model,
                                onValueChange = { model = it },
                                label = { Text("模型名称 Model ID") },
                                placeholder = { Text(selectedProvider.defaultModel) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (supportsThinkingToggle) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = "深度思考模式（Thinking Mode）",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "默认开启，先推理再调工具并自动回传思考上下文；关闭后切为极速非思考模式",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = thinkingEnabled,
                                    onCheckedChange = { thinkingEnabled = it },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = MewcpMidnightBlue
                                    )
                                )
                            }

                            AnimatedVisibility(
                                visible = thinkingEnabled,
                                enter = expandVertically(tween(180)) + fadeIn(),
                                exit = shrinkVertically(tween(150)) + fadeOut()
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "思考强度（reasoning_effort）",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        LlmProviderRegistry.THINKING_EFFORT_OPTIONS.forEach { (effortId, label) ->
                                            FilterChip(
                                                selected = reasoningEffort == effortId,
                                                onClick = { reasoningEffort = effortId },
                                                label = { Text(label) },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = MewcpMidnightBlue,
                                                    selectedLabelColor = Color.White
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (providerId == LlmProviderRegistry.DEEPSEEK_PROVIDER_ID) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = "优先使用 DeepSeek 官方搜索 / 抓取 API",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "调用自研搜索引擎与云端抓页（¥5/千次，无结果或失败不扣费），显著减少分词污染与抓页拦截；关闭后回退必应/搜狗",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = useDeepSeekSearchApi,
                                    onCheckedChange = { useDeepSeekSearchApi = it },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = MewcpMidnightBlue
                                    )
                                )
                            }
                        }

                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            label = { Text("API Base URL（OpenAI 兼容地址）") },
                            placeholder = { Text(selectedProvider.defaultBaseUrl) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // SSE Streaming Toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "SSE 流式逐字输出",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "实时逐字输出回复与深度思考过程（若少数中转站不兼容流式工具调用可关闭）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = streamEnabled,
                                onCheckedChange = { streamEnabled = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = TomatoRed
                                )
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("单轮最大工具调用步数", style = MaterialTheme.typography.bodyMedium)
                            Text("$maxToolSteps 步", color = TomatoRed, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = maxToolSteps.toFloat(),
                            onValueChange = { maxToolSteps = it.roundToInt().coerceIn(2, 20) },
                            valueRange = 2f..20f,
                            colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed)
                        )

                        if (!isReasoning) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("回复随机度 Temperature", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    String.format(Locale.US, "%.2f", temperature),
                                    color = TomatoRed,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Slider(
                                value = temperature,
                                onValueChange = { temperature = it },
                                valueRange = 0f..1.3f,
                                colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed)
                            )
                        }

                        Button(
                            onClick = {
                                viewModel.saveApiSettings(
                                    providerId = providerId,
                                    apiKey = apiKey,
                                    baseUrl = baseUrl,
                                    model = if (isModelLocked) selectedProvider.defaultModel else model,
                                    streamEnabled = streamEnabled,
                                    thinkingEnabled = thinkingEnabled,
                                    reasoningEffort = reasoningEffort,
                                    useDeepSeekSearchApi = useDeepSeekSearchApi,
                                    temperature = temperature,
                                    maxToolSteps = maxToolSteps
                                )
                            },
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .menuButtonMotion(entrance, index = 4)
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("保存 ${selectedProvider.shortName} 配置并启用", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // 1B. Custom Legado Book Sources & Anti-Crawl Domain Blocklist Card
            item {
                val enabledCount = bookSources.count { it.enabled }
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 4)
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
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(
                                    imageVector = Icons.Filled.MenuBook,
                                    contentDescription = null,
                                    tint = MewcpMidnightBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "自定义书源与域名黑名单",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (bookSources.isNotEmpty()) {
                                TextButton(
                                    onClick = { showSourceListExpanded = !showSourceListExpanded },
                                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.92f)
                                ) {
                                    Text(if (showSourceListExpanded) "收起列表" else "管理 (${bookSources.size})")
                                }
                            }
                        }

                        Text(
                            text = "兼容「阅读 Legado」JSON 书源（含站内搜索与分类标签发现页）；AI 找书与按标签搜书时会优先走已导入书源，并自动屏蔽失效/反爬域名避免反复试错。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MewcpMidnightBlue.copy(alpha = 0.08f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text(
                                        text = "已导入书源",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "$enabledCount / ${bookSources.size} 启用",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MewcpMidnightBlue
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = TomatoRed.copy(alpha = 0.08f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text(
                                        text = "已屏蔽失效域名",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "$blockedDomainCount 个冷却中",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = TomatoRed
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    importSourceInput = ""
                                    showImportSourceDialog = true
                                },
                                enabled = !isImportingSources,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MewcpMidnightBlue),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isImportingSources) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                } else {
                                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                                }
                                Spacer(Modifier.width(5.dp))
                                Text("导入 Legado 书源", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }

                            OutlinedButton(
                                onClick = { viewModel.clearBlockedDomains() },
                                enabled = blockedDomainCount > 0,
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("清黑名单")
                            }
                        }

                        AnimatedVisibility(
                            visible = showSourceListExpanded && bookSources.isNotEmpty(),
                            enter = expandVertically(tween(200)) + fadeIn(),
                            exit = shrinkVertically(tween(160)) + fadeOut()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                bookSources.take(25).forEach { src ->
                                    val tagCount = remember(src.exploreUrl) {
                                        LegadoRuleEngine.parseExploreCategories(src).size
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = src.bookSourceName,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${src.bookSourceUrl}${if (tagCount > 0) " · $tagCount 个标签分类" else ""}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Switch(
                                                checked = src.enabled,
                                                onCheckedChange = { viewModel.toggleBookSource(src.bookSourceUrl, it) },
                                                colors = SwitchDefaults.colors(
                                                    checkedThumbColor = Color.White,
                                                    checkedTrackColor = MewcpMidnightBlue
                                                )
                                            )
                                            IconButton(
                                                onClick = { viewModel.deleteBookSource(src.bookSourceUrl) },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.DeleteOutline,
                                                    contentDescription = "删除书源",
                                                    tint = Color(0xFFD32F2F),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                if (bookSources.size > 25) {
                                    Text(
                                        text = "仅展示前 25 个（共 ${bookSources.size} 个书源已生效）",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(
                                    onClick = { viewModel.clearAllBookSources() },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text("清空全部书源", color = Color(0xFFD32F2F))
                                }
                            }
                        }
                    }
                }
            }

            // 2. Prompt Preset Manager Card
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 5)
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
                                    tint = MewcpWarmWood,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "提示词预设管理系统",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            TextButton(
                                onClick = { viewModel.resetAllPromptsToDefault() },
                                modifier = Modifier.pressScaleFeedback(pressedScale = 0.92f)
                            ) {
                                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("全部还原", color = TomatoRed)
                            }
                        }

                        Text(
                            text = "一键切换内置人设或管理自定义方案；默认已开启全网任意站点找书、遇反爬/VIP自动换源策略，下方 4 块提示词均可自由编辑。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            allPresets.forEachIndexed { idx, preset ->
                                val selected = cfg.prompts.activePresetId == preset.id
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.applyPreset(preset) },
                                    label = { Text(preset.name) },
                                    trailingIcon = if (!preset.isBuiltIn) {
                                        {
                                            IconButton(
                                                onClick = { viewModel.deleteCustomPreset(preset.id) },
                                                modifier = Modifier.size(20.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.DeleteOutline,
                                                    contentDescription = "删除预设",
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        }
                                    } else null,
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MewcpMidnightBlue,
                                        selectedLabelColor = Color.White
                                    ),
                                    modifier = Modifier.menuButtonMotion(entrance, index = 6 + idx, slideOffsetDp = 8.dp)
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                newPresetName = ""
                                newPresetDesc = ""
                                showSavePresetDialog = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuButtonMotion(entrance, index = 8)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("将当前 4 项提示词另存为新预设")
                        }
                    }
                }
            }

            // 3. Four Modular Prompt Editors
            item {
                PromptEditorCard(
                    title = "1. 人设与性格提示词（默认：找书猫娘）",
                    hint = "定义 AI 的说话风格、称呼与性格",
                    value = personaPrompt,
                    onValueChange = { personaPrompt = it },
                    onRestoreDefault = { personaPrompt = AgentPromptDefaults.CATGIRL_PERSONA },
                    modifier = Modifier.staggeredMenuEntrance(entrance, index = 6)
                )
            }

            item {
                PromptEditorCard(
                    title = "2. 全网找书与自动换源策略提示词",
                    hint = "控制全站检索、遇反爬/VIP/全文保护自动换第三方镜像站及爬书策略",
                    value = bookSearchPrompt,
                    onValueChange = { bookSearchPrompt = it },
                    onRestoreDefault = { bookSearchPrompt = AgentPromptDefaults.BOOK_SEARCH_STRATEGY },
                    modifier = Modifier.staggeredMenuEntrance(entrance, index = 7)
                )
            }

            item {
                PromptEditorCard(
                    title = "3. 工具调用与服务器权限规则",
                    hint = "约束本地书架、跨站抓取与 VPS 受限下载/目录管理工具的使用规范",
                    value = toolRulesPrompt,
                    onValueChange = { toolRulesPrompt = it },
                    onRestoreDefault = { toolRulesPrompt = AgentPromptDefaults.TOOL_AND_SERVER_RULES },
                    modifier = Modifier.staggeredMenuEntrance(entrance, index = 8)
                )
            }

            item {
                PromptEditorCard(
                    title = "4. 回复与汇报格式提示词",
                    hint = "定义候选书源清单、换源说明与下载完成后的汇报模板",
                    value = outputStylePrompt,
                    onValueChange = { outputStylePrompt = it },
                    onRestoreDefault = { outputStylePrompt = AgentPromptDefaults.OUTPUT_STYLE },
                    modifier = Modifier.staggeredMenuEntrance(entrance, index = 9)
                )
            }

            // 4. Save All Prompts + Live System Prompt Inspector
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            viewModel.savePrompts(
                                AgentPromptConfig(
                                    activePresetId = cfg.prompts.activePresetId,
                                    personaPrompt = personaPrompt,
                                    bookSearchPrompt = bookSearchPrompt,
                                    toolRulesPrompt = toolRulesPrompt,
                                    outputStylePrompt = outputStylePrompt
                                )
                            )
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .menuButtonMotion(entrance, index = 10)
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("保存全部提示词更改", fontWeight = FontWeight.Bold)
                    }

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "预览最终注入给模型的完整 System Prompt",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { showAssembledPreview = !showAssembledPreview },
                                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.88f)
                                ) {
                                    Icon(
                                        imageVector = if (showAssembledPreview) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                        contentDescription = "展开预览"
                                    )
                                }
                            }
                            AnimatedVisibility(
                                visible = showAssembledPreview,
                                enter = expandVertically(tween(220, easing = AppMotionSpec.EMPHASIZED_DECEL)) + fadeIn(),
                                exit = shrinkVertically(tween(180)) + fadeOut()
                            ) {
                                val assembled = remember(
                                    personaPrompt,
                                    bookSearchPrompt,
                                    toolRulesPrompt,
                                    outputStylePrompt,
                                    localBookCount,
                                    prefs.isCloudApproved
                                ) {
                                    AgentPromptDefaults.assembleSystemPrompt(
                                        prompts = AgentPromptConfig(
                                            personaPrompt = personaPrompt,
                                            bookSearchPrompt = bookSearchPrompt,
                                            toolRulesPrompt = toolRulesPrompt,
                                            outputStylePrompt = outputStylePrompt
                                        ),
                                        localBookCount = localBookCount,
                                        serverConnected = prefs.isCloudApproved
                                    )
                                }
                                Column {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = assembled,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            modifier = Modifier.padding(10.dp)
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

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text("另存为自定义提示词预设") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newPresetName,
                        onValueChange = { newPresetName = it },
                        label = { Text("预设名称（例如：傲娇御姐找书官）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newPresetDesc,
                        onValueChange = { newPresetDesc = it },
                        label = { Text("简短说明（选填）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.savePrompts(
                            AgentPromptConfig(
                                activePresetId = cfg.prompts.activePresetId,
                                personaPrompt = personaPrompt,
                                bookSearchPrompt = bookSearchPrompt,
                                toolRulesPrompt = toolRulesPrompt,
                                outputStylePrompt = outputStylePrompt
                            )
                        )
                        viewModel.saveCurrentAsCustomPreset(newPresetName, newPresetDesc)
                        showSavePresetDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("保存预设")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showImportSourceDialog) {
        AlertDialog(
            onDismissRequest = { showImportSourceDialog = false },
            title = { Text("导入自定义书源（Legado JSON）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "直接粘贴 Legado 书源 JSON（单个对象或数组），或粘贴书源 JSON 订阅链接（https://...）：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = importSourceInput,
                        onValueChange = { importSourceInput = it },
                        placeholder = { Text("https://.../bookSource.json 或 [{ \"bookSourceName\": ... }]") },
                        minLines = 5,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importBookSources(importSourceInput)
                        showImportSourceDialog = false
                    },
                    enabled = importSourceInput.isNotBlank() && !isImportingSources,
                    colors = ButtonDefaults.buttonColors(containerColor = MewcpMidnightBlue)
                ) {
                    Text("导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportSourceDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun PromptEditorCard(
    title: String,
    hint: String,
    value: String,
    onValueChange: (String) -> Unit,
    onRestoreDefault: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = "$hint · ${value.length} 字",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = onRestoreDefault,
                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.92f)
                ) {
                    Text("恢复默认", color = TomatoRed, style = MaterialTheme.typography.labelMedium)
                }
            }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                minLines = 4,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
