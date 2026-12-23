package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agent.AgentPromptDefaults
import com.example.agent.AgentToolTrace
import com.example.agent.AgentUiMessage
import com.example.agent.LlmProviderRegistry
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.AgentViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AgentChatScreen(
    viewModel: AgentViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val cfg by viewModel.config.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val isRunning by viewModel.isRunning.collectAsStateWithLifecycle()
    val liveSnapshot by viewModel.liveSnapshot.collectAsStateWithLifecycle()
    val toastMsg by viewModel.toastMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val entrance = rememberSecondaryEntranceDriver()

    var inputText by remember { mutableStateOf("") }
    var showSessionsDialog by remember { mutableStateOf(false) }

    val messages = activeSession?.messages.orEmpty()
    val activeProvider = remember(cfg.providerId) { LlmProviderRegistry.findById(cfg.providerId) }
    val activePresetName = remember(cfg.prompts.activePresetId, cfg.customPresets) {
        (AgentPromptDefaults.builtInPresets + cfg.customPresets)
            .firstOrNull { it.id == cfg.prompts.activePresetId }?.name ?: "自定义提示词"
    }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    // Smooth auto-scroll on new messages, tool steps, and streaming text chunks (bucketed every 48 chars)
    val streamScrollBucket = ((liveSnapshot?.assistantText?.length ?: 0) + (liveSnapshot?.reasoningText?.length ?: 0)) / 48
    LaunchedEffect(messages.size, liveSnapshot?.toolTraces?.size, liveSnapshot?.statusLine, streamScrollBucket) {
        val totalItems = messages.size + (if (isRunning) 1 else 0)
        if (totalItems > 0) {
            listState.scrollToItem((totalItems - 1).coerceAtLeast(0))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("喵CP 找书猫娘", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val modelBadge = LlmProviderRegistry.formatModelBadge(cfg.providerId, cfg.model)
                        val modeSuffix = if (activeProvider.supportsThinkingToggle) {
                            if (cfg.thinkingEnabled) "(思考)" else "(极速)"
                        } else {
                            ""
                        }
                        Text(
                            text = "${activeProvider.shortName}/$modelBadge$modeSuffix · $activePresetName · ${if (prefs.isCloudApproved) "VPS在线" else "仅本地"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                actions = {
                    IconButton(
                        onClick = { showSessionsDialog = true },
                        modifier = Modifier.menuButtonMotion(entrance, index = 1, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                    ) {
                        Icon(Icons.Filled.Forum, contentDescription = "会话列表")
                    }
                    IconButton(
                        onClick = { viewModel.createNewSession() },
                        modifier = Modifier.menuButtonMotion(entrance, index = 2, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                    ) {
                        Icon(Icons.Filled.AddComment, contentDescription = "新建对话")
                    }
                    IconButton(
                        onClick = { viewModel.clearCurrentSession() },
                        modifier = Modifier.menuButtonMotion(entrance, index = 3, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "清空对话")
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.menuButtonMotion(entrance, index = 4, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                    ) {
                        Icon(Icons.Filled.Tune, contentDescription = "多模型与提示词设置", tint = TomatoRed)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Setup banner when active provider API Key is missing
            if (!cfg.isConfigured) {
                Surface(
                    onClick = onOpenSettings,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .pressScaleFeedback(pressedScale = 0.98f)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Key, contentDescription = null, tint = TomatoRed, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("尚未填入 ${activeProvider.name} API Key", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                text = "点此配置 DeepSeek / OpenAI / OpenRouter / 硅基流动 / 智谱 / Gemini 等供应商并自定义提示词喵~",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Chat Messages List OR Empty Welcome Panel
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (messages.isEmpty() && !isRunning) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 18.dp)
                                .staggeredMenuEntrance(entrance, index = 2),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(listOf(MewcpMidnightBlue, MewcpWarmWood))
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MewcpBellGold,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                            Text(
                                text = "主人好呀，小喵全网找书 Agent 就绪喵~",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "SSE 实时流式响应 · 多模型切换 · 内置 13 项工具与常见小说站点定制规则：支持全网任意站点找书爬书，遇番茄/起点等反爬、VIP 或字体加密自动换源寻找同名镜像站与 TXT 直链入库。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )

                            val quickPrompts = listOf(
                                "查看我本地书架和服务器书架里都有哪些书",
                                "帮我全网找《十日终焉》的可读完整书源（如番茄抓不了就自动换其他免费/镜像站），先抓取前 20 章到本地书架",
                                "把我本地最新的书上传到服务器并备份到云盘",
                                "帮我给书架里的书补充 AI 标签和一句话简评"
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                            ) {
                                quickPrompts.forEachIndexed { idx, prompt ->
                                    Surface(
                                        onClick = { viewModel.sendMessage(prompt) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        shadowElevation = 1.dp,
                                        modifier = Modifier.menuButtonMotion(entrance, index = 4 + idx, slideOffsetDp = 10.dp)
                                    ) {
                                        Text(
                                            text = prompt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(messages, key = { it.id }) { msg ->
                        AgentMessageBubble(message = msg)
                    }
                }

                // Live SSE streaming card (reasoning + tool traces + incremental token output)
                if (isRunning) {
                    item(key = "live_agent_running") {
                        val snap = liveSnapshot
                        Card(
                            shape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp,
                                        color = TomatoRed
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = snap?.statusLine?.ifBlank { "小喵正在处理中..." } ?: "小喵思考中...",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!snap?.reasoningText.isNullOrBlank()) {
                                    ReasoningBlock(
                                        reasoning = snap!!.reasoningText,
                                        defaultExpanded = snap.assistantText.isBlank()
                                    )
                                }
                                if (!snap?.toolTraces.isNullOrEmpty()) {
                                    ToolTracesPanel(traces = snap!!.toolTraces, defaultExpanded = true)
                                }
                                if (!snap?.assistantText.isNullOrBlank()) {
                                    Text(
                                        text = if (snap!!.isStreamingText) "${snap.assistantText}▍" else snap.assistantText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Input Composer Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text("发书名或网址，小喵全网找书/换源/爬书/入库...") },
                        maxLines = 4,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    if (isRunning) {
                        Surface(
                            onClick = { viewModel.stopRunning() },
                            shape = CircleShape,
                            color = Color(0xFFD32F2F),
                            modifier = Modifier
                                .size(48.dp)
                                .pressScaleFeedback(pressedScale = 0.88f)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Stop, contentDescription = "停止生成", tint = Color.White)
                            }
                        }
                    } else {
                        val canSend = inputText.isNotBlank()
                        Surface(
                            onClick = {
                                if (canSend) {
                                    val toSend = inputText
                                    inputText = ""
                                    viewModel.sendMessage(toSend)
                                }
                            },
                            shape = CircleShape,
                            color = if (canSend) TomatoRed else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .size(48.dp)
                                .pressScaleFeedback(enabled = canSend, pressedScale = 0.88f)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "发送",
                                    tint = if (canSend) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSessionsDialog) {
        AlertDialog(
            onDismissRequest = { showSessionsDialog = false },
            title = { Text("历史找书对话 (${sessions.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sessions.take(12).forEach { s ->
                        val isCurrent = s.id == activeSession?.id
                        Surface(
                            onClick = {
                                viewModel.selectSession(s.id)
                                showSessionsDialog = false
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = s.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${s.messages.size} 条消息",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (sessions.size > 1) {
                                    TextButton(onClick = { viewModel.deleteSession(s.id) }) {
                                        Text("删除", color = Color(0xFFD32F2F))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createNewSession()
                        showSessionsDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("新建对话")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSessionsDialog = false }) {
                    Text("关闭")
                }
            }
        )
    }
}

@Composable
private fun AgentMessageBubble(message: AgentUiMessage) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (isUser) {
            Box(
                modifier = Modifier
                    .widthIn(max = 290.dp)
                    .clip(RoundedCornerShape(18.dp, 4.dp, 18.dp, 18.dp))
                    .background(TomatoGradientBrush)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = message.content,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            Card(
                shape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (message.isError) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.widthIn(max = 330.dp)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (message.reasoning.isNotBlank()) {
                        ReasoningBlock(reasoning = message.reasoning, defaultExpanded = false)
                    }
                    if (message.toolTraces.isNotEmpty()) {
                        ToolTracesPanel(traces = message.toolTraces, defaultExpanded = false)
                    }
                    if (message.content.isNotBlank()) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReasoningBlock(
    reasoning: String,
    defaultExpanded: Boolean = false
) {
    var expanded by remember(defaultExpanded) { mutableStateOf(defaultExpanded) }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Psychology, contentDescription = null, tint = MewcpWarmWood, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "深度思考过程（${reasoning.length} 字）",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)) + fadeIn(),
                exit = shrinkVertically(tween(160)) + fadeOut()
            ) {
                Text(
                    text = reasoning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun ToolTracesPanel(
    traces: List<AgentToolTrace>,
    defaultExpanded: Boolean
) {
    var expanded by remember(defaultExpanded) { mutableStateOf(defaultExpanded) }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MewcpMidnightBlue.copy(alpha = 0.08f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Build, contentDescription = null, tint = MewcpMidnightBlue, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "工具调用记录（${traces.size} 步）",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)) + fadeIn(),
                exit = shrinkVertically(tween(160)) + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    traces.forEach { t ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top
                        ) {
                            when (t.status) {
                                "running" -> CircularProgressIndicator(
                                    modifier = Modifier.padding(top = 2.dp).size(13.dp),
                                    strokeWidth = 1.8.dp,
                                    color = TomatoRed
                                )
                                "error" -> Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = Color(0xFFD32F2F),
                                    modifier = Modifier.size(15.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = EmeraldOnline,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = t.displayLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                if (t.argsSummary.isNotBlank()) {
                                    Text(
                                        text = t.argsSummary,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (t.resultPreview.isNotBlank()) {
                                    Text(
                                        text = t.resultPreview,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (t.status == "error") Color(0xFFD32F2F) else EmeraldOnline,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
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
