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
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agent.AgentPromptConfig
import com.example.agent.AgentPromptDefaults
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
    val toastMsg by viewModel.toastMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val entrance = rememberSecondaryEntranceDriver()

    var apiKey by remember(cfg.apiKey) { mutableStateOf(cfg.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var baseUrl by remember(cfg.baseUrl) { mutableStateOf(cfg.baseUrl) }
    var model by remember(cfg.model) { mutableStateOf(cfg.model) }
    var temperature by remember(cfg.temperature) { mutableFloatStateOf(cfg.temperature) }
    var maxToolSteps by remember(cfg.maxToolSteps) { mutableIntStateOf(cfg.maxToolSteps) }

    var personaPrompt by remember(cfg.prompts.personaPrompt) { mutableStateOf(cfg.prompts.personaPrompt) }
    var bookSearchPrompt by remember(cfg.prompts.bookSearchPrompt) { mutableStateOf(cfg.prompts.bookSearchPrompt) }
    var toolRulesPrompt by remember(cfg.prompts.toolRulesPrompt) { mutableStateOf(cfg.prompts.toolRulesPrompt) }
    var outputStylePrompt by remember(cfg.prompts.outputStylePrompt) { mutableStateOf(cfg.prompts.outputStylePrompt) }

    var showAssembledPreview by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }
    var newPresetDesc by remember { mutableStateOf("") }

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
                        Text("Agent API 与提示词管理", fontWeight = FontWeight.Bold)
                        Text(
                            text = "DeepSeek Harness · 12 项找书与受限服务器工具",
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
            // 1. DeepSeek API Configuration Card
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
                                text = "DeepSeek API 接入（仅存本机私有目录）",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("DeepSeek API Key (sk-...)") },
                            placeholder = { Text("前往 platform.deepseek.com 创建密钥") },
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

                        Text("选择 DeepSeek 模型", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "deepseek-chat" to "DeepSeek-V3（推荐 · 工具快）",
                                "deepseek-reasoner" to "DeepSeek-R1（深度思考）"
                            ).forEachIndexed { idx, (mId, label) ->
                                FilterChip(
                                    selected = model == mId,
                                    onClick = { model = mId },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TomatoRed,
                                        selectedLabelColor = Color.White
                                    ),
                                    modifier = Modifier.menuButtonMotion(entrance, index = 2 + idx, slideOffsetDp = 8.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            label = { Text("API Base URL（默认官方地址）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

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
                            onValueChange = { maxToolSteps = it.roundToInt().coerceIn(2, 15) },
                            valueRange = 2f..15f,
                            colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed)
                        )

                        if (model != "deepseek-reasoner") {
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
                                    apiKey = apiKey,
                                    baseUrl = baseUrl,
                                    model = model,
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
                            Text("保存 DeepSeek API 配置", fontWeight = FontWeight.SemiBold)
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
                            text = "一键切换内置人设或管理你保存的自定义方案；下方 4 块模块化提示词均可单独微调。",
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
                    title = "2. 找书与爬书策略提示词",
                    hint = "控制搜索关键词构造、目录过滤与直链/爬书优先级",
                    value = bookSearchPrompt,
                    onValueChange = { bookSearchPrompt = it },
                    onRestoreDefault = { bookSearchPrompt = AgentPromptDefaults.BOOK_SEARCH_STRATEGY },
                    modifier = Modifier.staggeredMenuEntrance(entrance, index = 7)
                )
            }

            item {
                PromptEditorCard(
                    title = "3. 工具调用与服务器权限规则",
                    hint = "约束本地书架与 VPS 受限下载/目录管理工具的使用规范",
                    value = toolRulesPrompt,
                    onValueChange = { toolRulesPrompt = it },
                    onRestoreDefault = { toolRulesPrompt = AgentPromptDefaults.TOOL_AND_SERVER_RULES },
                    modifier = Modifier.staggeredMenuEntrance(entrance, index = 8)
                )
            }

            item {
                PromptEditorCard(
                    title = "4. 回复与汇报格式提示词",
                    hint = "定义找书结果清单与下载完成后的汇报模板",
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
                                    text = "预览最终注入给 DeepSeek 的完整 System Prompt",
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
