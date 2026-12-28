package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agent.AgentPromptDefaults
import com.example.agent.AgentToolTrace
import com.example.agent.AgentUiMessage
import com.example.agent.LlmProviderRegistry
import com.example.ui.components.AnimatedExpandChevron
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.pressScaleFeedback
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.MewcpBellGold
import com.example.ui.theme.MewcpMidnightBlue
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.AgentViewModel
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AgentChatScreen(
    viewModel: AgentViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenResearch: () -> Unit
) {
    val cfg by viewModel.config.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val isRunning by viewModel.isRunning.collectAsStateWithLifecycle()
    val liveSnapshot by viewModel.liveSnapshot.collectAsStateWithLifecycle()
    val toastMsg by viewModel.toastMessage.collectAsStateWithLifecycle()
    val pendingDraft by viewModel.pendingDraft.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val listState = key(activeSessionId) { rememberLazyListState() }
    val showLatest by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val coroutineScope = rememberCoroutineScope()
    val view = LocalView.current

    // Ensure IME insets resize cleanly across all Android versions & OEM ROMs while on Chat screen
    DisposableEffect(view) {
        val window = view.context.findHostActivity()?.window
        val previousMode = window?.attributes?.softInputMode
        @Suppress("DEPRECATION")
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose {
            if (window != null && previousMode != null) {
                window.setSoftInputMode(previousMode)
            }
        }
    }

    var drafts by rememberSaveable { mutableStateOf(hashMapOf<String, String>()) }
    val draftKey = activeSessionId.orEmpty()
    val inputText = drafts[draftKey].orEmpty()
    fun updateDraft(value: String) {
        drafts = HashMap(drafts).apply {
            if (value.isEmpty()) remove(draftKey) else put(draftKey, value)
        }
    }
    LaunchedEffect(pendingDraft, draftKey) {
        val draft = pendingDraft ?: return@LaunchedEffect
        updateDraft(if (inputText.isBlank()) draft else "$inputText\n\n$draft")
        viewModel.consumePendingDraft(draft)
    }
    var showSessionsDialog by remember { mutableStateOf(false) }

    // Self-contained API Balance lookup state (Chat UI only)
    var showBalanceDialog by remember { mutableStateOf(false) }
    var isFetchingBalance by remember { mutableStateOf(false) }
    var balanceResult by remember(cfg.providerId, cfg.apiKey, cfg.baseUrl) { mutableStateOf<ApiBalanceResult?>(null) }
    var balanceError by remember(cfg.providerId, cfg.apiKey, cfg.baseUrl) { mutableStateOf<String?>(null) }
    val balanceHttpClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val messages = activeSession?.takeIf { it.id == activeSessionId }?.messages.orEmpty()
    val activeProvider = remember(cfg.providerId) { LlmProviderRegistry.findById(cfg.providerId) }
    val activePresetName = remember(cfg.prompts.activePresetId, cfg.customPresets) {
        (AgentPromptDefaults.builtInPresets + cfg.customPresets)
            .firstOrNull { it.id == cfg.prompts.activePresetId }?.name ?: "自定义提示词"
    }

    fun fetchApiBalance() {
        val apiKey = cfg.apiKey.trim()
        if (apiKey.isEmpty()) {
            balanceResult = null
            balanceError = "尚未配置 ${activeProvider.name} API Key，请先点击右上角设置填入密钥。"
            return
        }
        val endpointSpec = resolveApiBalanceEndpoint(cfg.providerId, cfg.baseUrl)
        if (endpointSpec == null) {
            balanceResult = null
            balanceError = "${activeProvider.name} 暂未提供公开 API 余额查询接口，请前往对应开放平台控制台查看余额。"
            return
        }
        val (url, parserType) = endpointSpec
        isFetchingBalance = true
        balanceError = null
        coroutineScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("Authorization", "Bearer $apiKey")
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    balanceHttpClient.newCall(req).execute().use { resp ->
                        val bodyStr = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            val apiErr = runCatching {
                                JsonParser.parseString(bodyStr).asJsonObject
                                    .getAsJsonObject("error")?.get("message")?.asString
                                    ?: JsonParser.parseString(bodyStr).asJsonObject.get("message")?.asString
                            }.getOrNull()
                            val detail = apiErr?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                            error("查询失败：$detail")
                        }
                        parseApiBalanceResponse(parserType, bodyStr)
                    }
                }
            }
            outcome.fold(
                onSuccess = { res ->
                    balanceResult = res
                    balanceError = null
                },
                onFailure = { err ->
                    balanceError = err.message ?: "余额查询失败，请检查网络或密钥权限"
                }
            )
            isFetchingBalance = false
        }
    }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    val modelBadge = LlmProviderRegistry.formatModelBadge(cfg.providerId, cfg.model)
    val modeSuffix = if (activeProvider.supportsThinkingToggle) {
        if (cfg.thinkingEnabled) "(思考)" else "(极速)"
    } else {
        ""
    }
    val quickBalanceLabel = remember(balanceResult, isFetchingBalance) {
        when {
            isFetchingBalance -> "查询中..."
            balanceResult != null -> balanceResult!!.compactSummary
            else -> "查余额"
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "找书对话",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$activePresetName · ${if (prefs.isCloudApproved) "已授权云端" else "仅本地"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSessionsDialog = true }
                    ) {
                        Icon(Icons.Filled.Forum, contentDescription = "会话列表")
                    }
                    IconButton(
                        onClick = { viewModel.createNewSession() }
                    ) {
                        Icon(Icons.Filled.AddComment, contentDescription = "新建对话")
                    }
                    IconButton(
                        onClick = { viewModel.clearCurrentSession() }
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "清空对话")
                    }
                    IconButton(
                        onClick = onOpenSettings
                    ) {
                        Icon(Icons.Filled.Tune, contentDescription = "多模型与提示词设置", tint = TomatoRed)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            // Adaptive IME-aware Bottom Input Composer Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .animateContentSize(animationSpec = tween(160))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = ::updateDraft,
                        placeholder = { Text("输入书名、作者或想核对的来源") },
                        minLines = 1,
                        maxLines = 5,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    val canSend = inputText.isNotBlank()
                    Surface(
                        onClick = {
                            if (isRunning) {
                                viewModel.stopRunning()
                            } else if (canSend) {
                                val toSend = inputText
                                updateDraft("")
                                viewModel.sendMessage(toSend)
                            }
                        },
                        enabled = isRunning || canSend,
                        shape = CircleShape,
                        color = when {
                            isRunning -> MaterialTheme.colorScheme.error
                            canSend -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isRunning) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send,
                                contentDescription = if (isRunning) "停止当前回复" else "发送",
                                tint = when {
                                    isRunning -> MaterialTheme.colorScheme.onError
                                    canSend -> MaterialTheme.colorScheme.onPrimary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            // Compact Model + API Balance Status Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = "${activeProvider.shortName} · $modelBadge$modeSuffix",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                Spacer(Modifier.width(8.dp))

                Surface(
                    onClick = {
                        showBalanceDialog = true
                        fetchApiBalance()
                    },
                    shape = RoundedCornerShape(50),
                    color = MewcpMidnightBlue.copy(alpha = 0.10f),
                    border = BorderStroke(0.6.dp, MewcpMidnightBlue.copy(alpha = 0.22f)),
                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.94f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isFetchingBalance) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.6.dp,
                                color = MewcpMidnightBlue
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.AccountBalanceWallet,
                                contentDescription = "查看 API 余额",
                                tint = MewcpMidnightBlue,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = quickBalanceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MewcpMidnightBlue,
                            maxLines = 1
                        )
                    }
                }
            }

            TextButton(onClick = onOpenResearch, modifier = Modifier.align(Alignment.End).padding(end = 12.dp)) {
                Text("深度研究")
            }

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
                        Text(
                            text = "尚未配置 ${activeProvider.shortName} API Key，点此设置",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (showLatest) {
                TextButton(
                    onClick = { coroutineScope.launch { listState.scrollToItem(0) } },
                    modifier = Modifier.align(Alignment.End).padding(end = 12.dp)
                ) { Text("回到最新消息") }
            }
            // The newest item starts at the bottom. Stable message keys let the list
            // preserve a reader's position as replies are streamed or inserted.
            LazyColumn(
                state = listState,
                reverseLayout = messages.isNotEmpty() || isRunning,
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
                                .padding(top = 18.dp),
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
                                text = "想找哪本书？",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )

                            val quickPrompts = listOf(
                                "按书名和作者核对版本",
                                "比较两个公开书目来源",
                                "查找书架里的同名书"
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                            ) {
                                quickPrompts.forEach { prompt ->
                                    Surface(
                                        onClick = {
                                            updateDraft(if (inputText.isBlank()) prompt else "$inputText\n\n$prompt")
                                        },
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        shadowElevation = 1.dp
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
                }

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
                                        text = snap?.statusLine?.ifBlank { "正在回复…" } ?: "正在回复…",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = TomatoRed,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (snap != null && snap.assistantText.isNotBlank()) {
                                    AgentMarkdownContent(
                                        rawText = if (snap.isStreamingText) "${snap.assistantText}▍" else snap.assistantText,
                                        selectable = false
                                    )
                                }
                                if (snap != null && snap.reasoningText.isNotBlank()) {
                                    ReasoningBlock(
                                        reasoning = snap.reasoningText,
                                        blockKey = "live_reasoning",
                                        isLive = snap.assistantText.isBlank()
                                    )
                                }
                                if (snap != null && snap.toolTraces.isNotEmpty()) {
                                    ToolTracesPanel(
                                        traces = snap.toolTraces,
                                        blockKey = "live_tools"
                                    )
                                }
                            }
                        }
                    }
                }
                items(messages.asReversed(), key = { it.id }) { msg ->
                    AgentMessageBubble(message = msg)
                }
            }
        }
    }

    if (showBalanceDialog) {
        ApiBalanceDialog(
            providerName = activeProvider.name,
            isLoading = isFetchingBalance,
            result = balanceResult,
            errorMessage = balanceError,
            isConfigured = cfg.isConfigured,
            onRefresh = { fetchApiBalance() },
            onOpenSettings = {
                showBalanceDialog = false
                onOpenSettings()
            },
            onDismiss = { showBalanceDialog = false }
        )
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
private fun ApiBalanceDialog(
    providerName: String,
    isLoading: Boolean,
    result: ApiBalanceResult?,
    errorMessage: String?,
    isConfigured: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.AccountBalanceWallet,
                contentDescription = null,
                tint = MewcpMidnightBlue
            )
        },
        title = {
            Text(
                text = "$providerName API 余额",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    isLoading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = TomatoRed
                            )
                            Text("正在查询最新余额...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    errorMessage != null -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    result != null -> {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (result.isAvailable) {
                                EmeraldOnline.copy(alpha = 0.14f)
                            } else {
                                Color(0xFFD32F2F).copy(alpha = 0.14f)
                            }
                        ) {
                            Text(
                                text = if (result.isAvailable) "账户状态：可用" else "账户状态：余额不足",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (result.isAvailable) EmeraldOnline else Color(0xFFD32F2F),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }

                        result.items.forEach { item ->
                            val symbol = currencySymbol(item.currency)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "总可用余额 (${item.currency})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "$symbol${item.totalBalance}",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MewcpMidnightBlue
                                    )
                                    if (!item.toppedUpBalance.isNullOrBlank() || !item.grantedBalance.isNullOrBlank()) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(vertical = 4.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            item.toppedUpBalance?.takeIf { it.isNotBlank() }?.let {
                                                Text(
                                                    text = "充值余额：$symbol$it",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            item.grantedBalance?.takeIf { it.isNotBlank() }?.let {
                                                Text(
                                                    text = "赠送余额：$symbol$it",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    item.detailNote?.takeIf { it.isNotBlank() }?.let { note ->
                                        Text(
                                            text = note,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!isConfigured) {
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("去配置密钥")
                }
            } else {
                Button(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = MewcpMidnightBlue)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("刷新")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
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
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = message.content,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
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
                modifier = Modifier.fillMaxWidth(0.95f)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (message.content.isNotBlank()) {
                        AgentMarkdownContent(
                            rawText = message.content,
                            selectable = true
                        )
                    }
                    if (message.reasoning.isNotBlank()) {
                        ReasoningBlock(
                            reasoning = message.reasoning,
                            blockKey = "${message.id}_reasoning"
                        )
                    }
                    if (message.toolTraces.isNotEmpty()) {
                        ToolTracesPanel(
                            traces = message.toolTraces,
                            blockKey = "${message.id}_tools"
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
    blockKey: String,
    isLive: Boolean = false
) {
    // Always collapsed by default; user taps to expand/collapse
    var expanded by rememberSaveable(blockKey) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Psychology, contentDescription = null, tint = MewcpWarmWood, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isLive) {
                        "思考中（${reasoning.length} 字）"
                    } else {
                        "回复说明"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (expanded) "收起" else "展开",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(2.dp))
                AnimatedExpandChevron(
                    expanded = expanded,
                    contentDescription = if (expanded) "收起思考" else "展开思考"
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
                exit = shrinkVertically(tween(160))
            ) {
                Text(
                    text = reasoning,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun ToolTracesPanel(
    traces: List<AgentToolTrace>,
    blockKey: String
) {
    // Always collapsed by default; user taps to expand/collapse
    var expanded by rememberSaveable(blockKey) { mutableStateOf(false) }
    val runningCount = traces.count { it.status == "running" }
    val errorCount = traces.count { it.status == "error" }
    val statusSuffix = when {
        runningCount > 0 -> " · 执行中"
        errorCount > 0 -> " · $errorCount 项异常"
        else -> " · 已完成"
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MewcpMidnightBlue.copy(alpha = 0.08f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (runningCount > 0) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.8.dp,
                        color = TomatoRed
                    )
                } else {
                    Icon(Icons.Filled.Build, contentDescription = null, tint = MewcpMidnightBlue, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "工具调用记录（${traces.size} 步$statusSuffix）",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (expanded) "收起" else "展开",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(2.dp))
                AnimatedExpandChevron(
                    expanded = expanded,
                    contentDescription = if (expanded) "收起工具记录" else "展开工具记录"
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
                exit = shrinkVertically(tween(160))
            ) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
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
                                    )
                                }
                                if (t.resultPreview.isNotBlank()) {
                                    Text(
                                        text = t.resultPreview,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (t.status == "error") MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant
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

// ============================================================================
// Rich Markdown & Table Auto-Formatting Renderer (Chat UI)
// ============================================================================

@Composable
private fun AgentMarkdownContent(
    rawText: String,
    selectable: Boolean
) {
    val blocks = remember(rawText) { parseChatMarkdownBlocks(rawText) }
    val codeBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
    val accent = MewcpMidnightBlue

    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            blocks.forEach { block ->
                when (block) {
                    is ChatMdBlock.Heading -> {
                        val headingStyle = when (block.level) {
                            1 -> MaterialTheme.typography.titleMedium
                            2 -> MaterialTheme.typography.titleSmall
                            else -> MaterialTheme.typography.bodyLarge
                        }
                        val annotated = remember(block.text, codeBg, accent) {
                            parseInlineChatMarkdown(block.text, codeBg, accent)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp)
                        ) {
                            if (block.level <= 2) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(16.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(if (block.level == 1) TomatoRed else MewcpWarmWood)
                                )
                                Spacer(Modifier.width(7.dp))
                            }
                            Text(
                                text = annotated,
                                style = headingStyle,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    ChatMdBlock.Divider -> {
                        HorizontalDivider(
                            thickness = 0.8.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }

                    is ChatMdBlock.Table -> {
                        ChatFormattedTable(
                            headers = block.headers,
                            rows = block.rows,
                            codeBg = codeBg,
                            accent = accent
                        )
                    }

                    is ChatMdBlock.BulletList -> {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            block.items.forEach { item ->
                                val annotated = remember(item, codeBg, accent) {
                                    parseInlineChatMarkdown(item, codeBg, accent)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "•",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = TomatoRed,
                                        modifier = Modifier.padding(end = 7.dp)
                                    )
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyMedium,
                                        lineHeight = 22.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    is ChatMdBlock.OrderedList -> {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            block.items.forEach { (marker, item) ->
                                val annotated = remember(item, codeBg, accent) {
                                    parseInlineChatMarkdown(item, codeBg, accent)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = marker,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MewcpMidnightBlue,
                                        modifier = Modifier.padding(end = 6.dp)
                                    )
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyMedium,
                                        lineHeight = 22.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    is ChatMdBlock.Blockquote -> {
                        val joined = block.lines.joinToString("\n")
                        val annotated = remember(joined, codeBg, accent) {
                            parseInlineChatMarkdown(joined, codeBg, accent)
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MewcpWarmWood.copy(alpha = 0.08f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .background(MewcpWarmWood)
                                )
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    is ChatMdBlock.CodeBlock -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                if (block.language.isNotBlank()) {
                                    Text(
                                        text = block.language.uppercase(Locale.US),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(bottom = 4.dp)
                                    )
                                }
                                Text(
                                    text = block.code,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        lineHeight = 18.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())
                                )
                            }
                        }
                    }

                    is ChatMdBlock.Paragraph -> {
                        val annotated = remember(block.text, codeBg, accent) {
                            parseInlineChatMarkdown(block.text, codeBg, accent)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 22.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }

    if (selectable) {
        SelectionContainer { content() }
    } else {
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatFormattedTable(
    headers: List<String>,
    rows: List<List<String>>,
    codeBg: Color,
    accent: Color
) {
    val maxCellLen = remember(headers, rows) {
        (headers + rows.flatten()).maxOfOrNull { stripInlineMarkersForMeasure(it).length } ?: 0
    }
    val useCompactGrid = headers.size in 1..3 && maxCellLen <= 16

    if (useCompactGrid) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
            border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MewcpMidnightBlue.copy(alpha = 0.08f))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    headers.forEach { h ->
                        Text(
                            text = parseInlineChatMarkdown(h, codeBg, accent),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MewcpMidnightBlue,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                rows.forEachIndexed { idx, row ->
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (idx % 2 == 1) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)
                                else Color.Transparent
                            )
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        headers.indices.forEach { colIdx ->
                            val cell = row.getOrElse(colIdx) { "" }
                            Text(
                                text = parseInlineChatMarkdown(cell, codeBg, accent),
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Mobile-optimized structured card list for wide multi-column tables (e.g. book rankings)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val firstHeader = headers.firstOrNull()?.trim().orEmpty()
            val hasLeadingIndexCol = headers.size >= 2 && (
                firstHeader == "#" ||
                    firstHeader.equals("no", ignoreCase = true) ||
                    firstHeader.equals("no.", ignoreCase = true) ||
                    firstHeader == "序号" ||
                    firstHeader == "排名" ||
                    rows.all { it.firstOrNull()?.trim()?.length in 1..3 && it.firstOrNull()?.trim()?.all { ch -> ch.isDigit() } == true }
                )

            rows.forEach { row ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val badgeText = if (hasLeadingIndexCol) row.getOrNull(0)?.trim().orEmpty() else ""
                        val titleIdx = if (hasLeadingIndexCol) 1 else 0
                        val titleRaw = row.getOrNull(titleIdx)?.trim().orEmpty()
                        val remainingStart = titleIdx + 1

                        if (badgeText.isNotEmpty() || titleRaw.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (badgeText.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = TomatoRed.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = if (badgeText.all { it.isDigit() }) "#$badgeText" else badgeText,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = TomatoRed,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(7.dp))
                                }
                                if (titleRaw.isNotEmpty()) {
                                    Text(
                                        text = parseInlineChatMarkdown(titleRaw, codeBg, accent),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        val shortTags = mutableListOf<Pair<String, String>>()
                        val longFields = mutableListOf<Pair<String, String>>()
                        for (colIdx in remainingStart until maxOf(headers.size, row.size)) {
                            val label = headers.getOrNull(colIdx)?.trim().orEmpty()
                            val value = row.getOrNull(colIdx)?.trim().orEmpty()
                            if (value.isEmpty() || value == "-" || value == "—") continue
                            if (stripInlineMarkersForMeasure(value).length <= 24) {
                                shortTags.add(label to value)
                            } else {
                                longFields.add(label to value)
                            }
                        }

                        if (shortTags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                shortTags.forEach { (label, value) ->
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                                    ) {
                                        Text(
                                            text = parseInlineChatMarkdown(
                                                if (label.isNotEmpty()) "$label：$value" else value,
                                                codeBg,
                                                accent
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }

                        longFields.forEach { (label, value) ->
                            val combined = if (label.isNotEmpty()) "**$label：**$value" else value
                            Text(
                                text = parseInlineChatMarkdown(combined, codeBg, accent),
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 20.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// Pure Testable Parsers (Markdown Blocks, Inline Styles, API Balance)
// ============================================================================

internal sealed class ChatMdBlock {
    data class Heading(val level: Int, val text: String) : ChatMdBlock()
    data object Divider : ChatMdBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>) : ChatMdBlock()
    data class BulletList(val items: List<String>) : ChatMdBlock()
    data class OrderedList(val items: List<Pair<String, String>>) : ChatMdBlock()
    data class Blockquote(val lines: List<String>) : ChatMdBlock()
    data class CodeBlock(val language: String, val code: String) : ChatMdBlock()
    data class Paragraph(val text: String) : ChatMdBlock()
}

private val HEADING_REGEX = Regex("""^(#{1,6})(?:\s+|(?=[📖🔥📚✨🎯📌【\u4e00-\u9fff]))(.+?)\s*#*$""")
private val HORIZONTAL_RULE_REGEX = Regex("""^(\s*[-*_═━—=]\s*){3,}$""")
private val TABLE_SEP_CELL_REGEX = Regex("""^:?-{2,}:?$""")
private val BULLET_REGEX = Regex("""^\s*[-*•·]\s+(.+)$""")
private val ORDERED_LIST_REGEX = Regex("""^\s*(\d+[.)、])\s+(.+)$""")
private val BLOCKQUOTE_REGEX = Regex("""^\s*>\s?(.*)$""")

private fun splitTableCells(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|")) s = s.substring(0, s.length - 1)
    return s.split("|").map { it.trim() }
}

private fun isTableSeparatorLine(line: String): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains("|")) return false
    val cells = splitTableCells(trimmed)
    return cells.isNotEmpty() && cells.all { it.isNotEmpty() && TABLE_SEP_CELL_REGEX.matches(it) }
}

private fun looksLikeTableRow(line: String): Boolean {
    val trimmed = line.trim()
    return trimmed.contains("|") && splitTableCells(trimmed).size >= 2
}

internal fun parseChatMarkdownBlocks(raw: String): List<ChatMdBlock> {
    val lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    val blocks = mutableListOf<ChatMdBlock>()
    val paragraphBuffer = mutableListOf<String>()

    fun flushParagraph() {
        if (paragraphBuffer.isNotEmpty()) {
            val joined = paragraphBuffer.joinToString("\n").trim()
            if (joined.isNotEmpty()) {
                blocks.add(ChatMdBlock.Paragraph(joined))
            }
            paragraphBuffer.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }

        // 1. Fenced code block
        if (trimmed.startsWith("```")) {
            flushParagraph()
            val lang = trimmed.removePrefix("```").trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size && lines[i].trim().startsWith("```")) {
                i++
            }
            blocks.add(ChatMdBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n")))
            continue
        }

        // 2. Markdown table (header + separator + data rows)
        if (i + 1 < lines.size && looksLikeTableRow(trimmed) && isTableSeparatorLine(lines[i + 1])) {
            flushParagraph()
            val headers = splitTableCells(trimmed)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size) {
                val rowTrimmed = lines[i].trim()
                if (rowTrimmed.isEmpty() || !rowTrimmed.contains("|") || isTableSeparatorLine(rowTrimmed)) {
                    break
                }
                rows.add(splitTableCells(rowTrimmed))
                i++
            }
            if (rows.isNotEmpty()) {
                blocks.add(ChatMdBlock.Table(headers = headers, rows = rows))
            } else {
                // Streaming partial table header before rows arrive
                blocks.add(ChatMdBlock.Paragraph(headers.joinToString(" · ")))
            }
            continue
        }

        // Stray table separator line (e.g. broken separator) -> render as divider
        if (isTableSeparatorLine(trimmed)) {
            flushParagraph()
            blocks.add(ChatMdBlock.Divider)
            i++
            continue
        }

        // 3. Horizontal rule (---, ***, ___, ===, ━━━)
        if (HORIZONTAL_RULE_REGEX.matches(trimmed)) {
            flushParagraph()
            blocks.add(ChatMdBlock.Divider)
            i++
            continue
        }

        // 4. Heading (# .. ######)
        val headingMatch = HEADING_REGEX.matchEntire(trimmed)
        if (headingMatch != null) {
            val hashes = headingMatch.groupValues[1]
            val title = headingMatch.groupValues[2].trim()
            if (title.isNotEmpty() && !title.startsWith("#")) {
                flushParagraph()
                blocks.add(ChatMdBlock.Heading(level = hashes.length, text = title))
                i++
                continue
            }
        }

        // 5. Blockquote
        if (BLOCKQUOTE_REGEX.matches(line)) {
            flushParagraph()
            val quoteLines = mutableListOf<String>()
            while (i < lines.size) {
                val m = BLOCKQUOTE_REGEX.matchEntire(lines[i]) ?: break
                quoteLines.add(m.groupValues[1].trim())
                i++
            }
            blocks.add(ChatMdBlock.Blockquote(quoteLines))
            continue
        }

        // 6. Bullet list (make sure **bold** is NOT treated as bullet)
        if (!trimmed.startsWith("**") && BULLET_REGEX.matches(line)) {
            flushParagraph()
            val items = mutableListOf<String>()
            while (i < lines.size) {
                val curTrimmed = lines[i].trim()
                if (curTrimmed.startsWith("**")) break
                val m = BULLET_REGEX.matchEntire(lines[i]) ?: break
                items.add(m.groupValues[1].trim())
                i++
            }
            blocks.add(ChatMdBlock.BulletList(items))
            continue
        }

        // 7. Ordered list
        if (ORDERED_LIST_REGEX.matches(line)) {
            flushParagraph()
            val items = mutableListOf<Pair<String, String>>()
            while (i < lines.size) {
                val m = ORDERED_LIST_REGEX.matchEntire(lines[i]) ?: break
                items.add(m.groupValues[1] to m.groupValues[2].trim())
                i++
            }
            blocks.add(ChatMdBlock.OrderedList(items))
            continue
        }

        // 8. Normal paragraph text
        paragraphBuffer.add(line)
        i++
    }
    flushParagraph()
    return blocks
}

private fun stripInlineMarkersForMeasure(text: String): String = text
    .replace("**", "")
    .replace("__", "")
    .replace("~~", "")
    .replace("`", "")
    .trim()

internal fun parseInlineChatMarkdown(
    raw: String,
    codeBgColor: Color,
    accentColor: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val len = raw.length
    while (i < len) {
        // Inline code: `...`
        if (raw[i] == '`') {
            val end = raw.indexOf('`', i + 1)
            if (end > i + 1) {
                val codeText = raw.substring(i + 1, end)
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBgColor,
                        fontSize = 13.sp
                    )
                ) {
                    append(" $codeText ")
                }
                i = end + 1
                continue
            }
        }

        // Bold: **...** or __...__ (tolerates stray inner whitespace like "**🔥 榜单 **")
        if (i + 1 < len && ((raw[i] == '*' && raw[i + 1] == '*') || (raw[i] == '_' && raw[i + 1] == '_'))) {
            val delim = raw.substring(i, i + 2)
            val end = raw.indexOf(delim, i + 2)
            if (end > i + 2) {
                val inner = raw.substring(i + 2, end).trim()
                if (inner.isNotEmpty()) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(inner)
                    }
                    i = end + 2
                    continue
                }
            }
        }

        // Strikethrough: ~~...~~
        if (i + 1 < len && raw[i] == '~' && raw[i + 1] == '~') {
            val end = raw.indexOf("~~", i + 2)
            if (end > i + 2) {
                val inner = raw.substring(i + 2, end)
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    append(inner)
                }
                i = end + 2
                continue
            }
        }

        // Markdown link: [label](url)
        if (raw[i] == '[') {
            val closeBracket = raw.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < len && raw[closeBracket + 1] == '(') {
                val closeParen = raw.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = raw.substring(i + 1, closeBracket)
                    withStyle(
                        SpanStyle(
                            color = accentColor,
                            fontWeight = FontWeight.Medium,
                            textDecoration = TextDecoration.Underline
                        )
                    ) {
                        append(label)
                    }
                    i = closeParen + 1
                    continue
                }
            }
        }

        // Italic: *...* (only when not surrounded by whitespace to avoid math multiplication)
        if (raw[i] == '*' && i + 1 < len && !raw[i + 1].isWhitespace()) {
            val end = raw.indexOf('*', i + 1)
            if (end > i + 1 && !raw[end - 1].isWhitespace()) {
                val inner = raw.substring(i + 1, end)
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(inner)
                }
                i = end + 1
                continue
            }
        }

        append(raw[i])
        i++
    }
}

// ============================================================================
// API Balance Query Helpers (Self-contained in Chat UI)
// ============================================================================

internal data class ApiBalanceItem(
    val currency: String,
    val totalBalance: String,
    val toppedUpBalance: String? = null,
    val grantedBalance: String? = null,
    val detailNote: String? = null
)

internal data class ApiBalanceResult(
    val isAvailable: Boolean,
    val items: List<ApiBalanceItem>
) {
    val compactSummary: String
        get() {
            val first = items.firstOrNull() ?: return if (isAvailable) "余额可用" else "余额不足"
            return "${currencySymbol(first.currency)}${first.totalBalance}"
        }
}

private fun currencySymbol(currency: String): String = when (currency.uppercase(Locale.US)) {
    "CNY", "RMB" -> "¥"
    "USD" -> "$"
    "EUR" -> "€"
    else -> "$currency "
}

internal fun resolveApiBalanceEndpoint(providerId: String, rawBaseUrl: String): Pair<String, String>? {
    val base = rawBaseUrl.trim().trimEnd('/')
    val lowerBase = base.lowercase(Locale.US)
    val origin = base
        .replace(Regex("/chat/completions$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("/v\\d+(?:beta\\d*)?(?:/openai)?$", RegexOption.IGNORE_CASE), "")
        .trimEnd('/')

    return when {
        providerId == LlmProviderRegistry.DEEPSEEK_PROVIDER_ID || lowerBase.contains("deepseek.com") -> {
            val host = origin.ifBlank { "https://api.deepseek.com" }
            "$host/user/balance" to "deepseek"
        }
        providerId == "openrouter" || lowerBase.contains("openrouter.ai") -> {
            val host = origin.ifBlank { "https://openrouter.ai/api" }
            val url = if (host.endsWith("/api", ignoreCase = true)) "$host/v1/credits" else "$host/api/v1/credits"
            url to "openrouter"
        }
        providerId == "siliconflow" || lowerBase.contains("siliconflow.cn") || lowerBase.contains("siliconflow.com") -> {
            val host = origin.ifBlank { "https://api.siliconflow.cn" }
            "$host/v1/user/info" to "siliconflow"
        }
        providerId == "custom" && origin.isNotBlank() -> {
            "$origin/user/balance" to "deepseek"
        }
        else -> null
    }
}

internal fun parseApiBalanceResponse(parserType: String, rawJson: String): ApiBalanceResult {
    val root = JsonParser.parseString(rawJson).asJsonObject
    return when (parserType) {
        "deepseek" -> {
            val available = root.get("is_available")?.takeIf { !it.isJsonNull }?.asBoolean ?: true
            val infos = root.getAsJsonArray("balance_infos")
            val items = mutableListOf<ApiBalanceItem>()
            if (infos != null) {
                for (el in infos) {
                    val obj = el.asJsonObject
                    items.add(
                        ApiBalanceItem(
                            currency = obj.get("currency")?.takeIf { !it.isJsonNull }?.asString ?: "CNY",
                            totalBalance = obj.get("total_balance")?.takeIf { !it.isJsonNull }?.asString ?: "0.00",
                            toppedUpBalance = obj.get("topped_up_balance")?.takeIf { !it.isJsonNull }?.asString,
                            grantedBalance = obj.get("granted_balance")?.takeIf { !it.isJsonNull }?.asString
                        )
                    )
                }
            }
            if (items.isEmpty()) {
                items.add(ApiBalanceItem(currency = "CNY", totalBalance = "0.00"))
            }
            ApiBalanceResult(isAvailable = available, items = items)
        }
        "openrouter" -> {
            val data = root.getAsJsonObject("data") ?: root
            val totalCredits = data.get("total_credits")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
            val totalUsage = data.get("total_usage")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
            val remaining = (totalCredits - totalUsage).coerceAtLeast(0.0)
            ApiBalanceResult(
                isAvailable = remaining > 0.0,
                items = listOf(
                    ApiBalanceItem(
                        currency = "USD",
                        totalBalance = String.format(Locale.US, "%.4f", remaining),
                        detailNote = String.format(
                            Locale.US,
                            "总额度：$%.4f · 已消耗：$%.4f",
                            totalCredits,
                            totalUsage
                        )
                    )
                )
            )
        }
        "siliconflow" -> {
            val data = root.getAsJsonObject("data") ?: root
            val total = data.get("totalBalance")?.takeIf { !it.isJsonNull }?.asString
                ?: data.get("balance")?.takeIf { !it.isJsonNull }?.asString
                ?: "0.00"
            val charge = data.get("chargeBalance")?.takeIf { !it.isJsonNull }?.asString
            val granted = data.get("balance")?.takeIf { !it.isJsonNull }?.asString
            val numericTotal = total.toDoubleOrNull() ?: 0.0
            ApiBalanceResult(
                isAvailable = numericTotal > 0.0,
                items = listOf(
                    ApiBalanceItem(
                        currency = "CNY",
                        totalBalance = total,
                        toppedUpBalance = charge,
                        grantedBalance = if (granted != total) granted else null
                    )
                )
            )
        }
        else -> error("不支持的余额响应格式")
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
