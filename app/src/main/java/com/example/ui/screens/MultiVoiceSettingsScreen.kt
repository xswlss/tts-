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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.example.audio.multivoice.MultiVoiceRecognitionMode
import com.example.audio.multivoice.VoiceRoleProfile
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel

private val ROLE_VOICE_OPTIONS = listOf(
    "zh-CN-YunxiNeural" to "云希（青年男）",
    "zh-CN-XiaoxiaoNeural" to "晓晓（温柔女）",
    "zh-CN-YunyangNeural" to "云扬（沉稳男）",
    "zh-CN-XiaoyiNeural" to "晓伊（清亮女）",
    "zh-CN-YunjianNeural" to "云健（故事男）",
    "zh-CN-XiaochenNeural" to "晓辰（柔和女）"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiVoiceSettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val config = prefs.multiVoiceConfig
    val activeBookId = audioState.bookId.ifBlank { "default_book" }
    val activeVoiceOptions = remember(prefs.ttsEngineType) {
        if (prefs.ttsEngineType == com.example.data.local.TtsEngineType.LOCAL_NEURAL_TTS) {
            com.example.audio.localneural.LocalNeuralModelCatalog.PRESETS.map { it.id to it.label }
        } else {
            ROLE_VOICE_OPTIONS
        }
    }

    var roles by remember { mutableStateOf<List<VoiceRoleProfile>>(emptyList()) }
    var editingRole by remember { mutableStateOf<VoiceRoleProfile?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showAddRoleDialog by remember { mutableStateOf(false) }
    var newRoleName by remember { mutableStateOf("") }
    var newRoleVoiceId by remember(activeVoiceOptions) { mutableStateOf(activeVoiceOptions.first().first) }
    var renameText by remember { mutableStateOf("") }
    var aliasText by remember { mutableStateOf("") }
    var currentChapterHash by remember { mutableStateOf("") }
    var dialogueUtterances by remember { mutableStateOf<List<com.example.audio.multivoice.MultiVoiceUtterance>>(emptyList()) }
    var overridingUtterance by remember { mutableStateOf<com.example.audio.multivoice.MultiVoiceUtterance?>(null) }

    LaunchedEffect(activeBookId, audioState.chapterIndex, config) {
        roles = viewModel.loadMultiVoiceRoles(activeBookId)
        if (audioState.bookId.isNotBlank()) {
            val (hash, utts) = viewModel.loadCurrentChapterMultiVoiceUtterances(activeBookId, audioState.chapterIndex)
            currentChapterHash = hash
            dialogueUtterances = utts.filter { it.isDialogue }.take(30)
        } else {
            currentChapterHash = ""
            dialogueUtterances = emptyList()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI 多角色有声书") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showResetConfirm = true }) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = "重置本书角色")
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
            // 1. Master Toggle & Per-Book Toggle
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("启用多角色配音", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text("默认关闭，可随时一键切回单音色", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = config.enabled,
                                onCheckedChange = { viewModel.updateMultiVoiceConfig(config.copy(enabled = it)) },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                            )
                        }
                        if (config.enabled && audioState.bookId.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("当前书籍启用多角色", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = config.isEnabledForBook(activeBookId),
                                    onCheckedChange = { viewModel.updateMultiVoiceConfig(config.withBookEnabled(activeBookId, it)) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Recognition Mode & AI Consent
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("角色识别模式", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MultiVoiceRecognitionMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = config.recognitionMode == mode,
                                    onClick = { viewModel.updateMultiVoiceConfig(config.copy(recognitionMode = mode)) },
                                    label = { Text(if (mode == MultiVoiceRecognitionMode.LOCAL_RULES) "本地规则" else "AI 辅助") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                        selectedLabelColor = TomatoRed
                                    )
                                )
                            }
                        }
                        if (config.recognitionMode == MultiVoiceRecognitionMode.AI_ASSISTED) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("允许发送章节文本至已配置 LLM", style = MaterialTheme.typography.bodySmall)
                                    Text("独立无工具调用，失败自动回退本地规则", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = config.aiConsentGranted,
                                    onCheckedChange = { viewModel.updateMultiVoiceConfig(config.copy(aiConsentGranted = it)) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Roles & Voices
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "本书角色音色表 (${roles.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        newRoleName = ""
                        showAddRoleDialog = true
                    }) {
                        Text("添加角色", color = TomatoRed, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            items(roles, key = { it.roleId }) { role ->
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
                            Text(role.canonicalName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            val aliasLabel = if (role.aliases.isNotEmpty()) "别名: ${role.aliases.joinToString("、")} · " else ""
                            val voiceLabel = if (prefs.ttsEngineType == com.example.data.local.TtsEngineType.LOCAL_NEURAL_TTS) {
                                com.example.audio.localneural.LocalNeuralModelCatalog.labelForVoiceId(
                                    role.voiceId,
                                    prefs.localNeuralModelId,
                                    prefs.localNeuralSpeakerId
                                )
                            } else {
                                activeVoiceOptions.firstOrNull { it.first == role.voiceId }?.second ?: role.voiceId
                            }
                            Text(
                                text = "$aliasLabel$voiceLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { viewModel.auditionRoleVoice(role) }) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "试听", tint = TomatoRed)
                        }
                        Spacer(Modifier.width(4.dp))
                        OutlinedButton(onClick = {
                            renameText = role.canonicalName
                            aliasText = ""
                            editingRole = role
                        }) {
                            Text("管理")
                        }
                    }
                }
            }

            if (dialogueUtterances.isNotEmpty() && currentChapterHash.isNotBlank()) {
                item {
                    Text(
                        "当前章节对白角色纠错 (${dialogueUtterances.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                items(dialogueUtterances, key = { it.segment.segmentIndex }) { utt ->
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
                                    text = utt.segment.text.take(40),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2
                                )
                                Text(
                                    text = "当前：${utt.speakerName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TomatoRed
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = { overridingUtterance = utt }) {
                                Text("改角色")
                            }
                        }
                    }
                }
            }
        }
    }

    val target = editingRole
    if (target != null) {
        AlertDialog(
            onDismissRequest = { editingRole = null },
            title = { Text("管理「${target.canonicalName}」") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!target.isNarrator && !target.isUnknownDialogue) {
                        androidx.compose.material3.OutlinedTextField(
                            value = renameText,
                            onValueChange = { renameText = it },
                            label = { Text("重命名角色") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(
                            onClick = {
                                val clean = renameText.trim()
                                if (clean.isNotEmpty() && clean != target.canonicalName) {
                                    viewModel.renameMultiVoiceRole(activeBookId, target.roleId, clean)
                                    roles = roles.map { if (it.roleId == target.roleId) it.copy(canonicalName = clean) else it }
                                    editingRole = target.copy(canonicalName = clean)
                                }
                            },
                            modifier = Modifier.align(Alignment.End)
                        ) { Text("保存新名称", color = TomatoRed) }
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = aliasText,
                        onValueChange = { aliasText = it },
                        label = { Text("合并别名（如：小舟）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = {
                            val clean = aliasText.trim()
                            if (clean.isNotEmpty()) {
                                viewModel.mergeMultiVoiceAlias(activeBookId, target.roleId, clean)
                                roles = roles.map {
                                    if (it.roleId == target.roleId && clean !in it.aliases) {
                                        it.copy(aliases = it.aliases + clean)
                                    } else it
                                }
                                aliasText = ""
                            }
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) { Text("添加别名", color = TomatoRed) }
                    activeVoiceOptions.forEach { (voiceId, label) ->
                        TextButton(
                            onClick = {
                                viewModel.updateMultiVoiceRoleVoice(activeBookId, target.roleId, voiceId)
                                roles = roles.map { if (it.roleId == target.roleId) it.copy(voiceId = voiceId) else it }
                                editingRole = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (target.voiceId == voiceId) "✓ $label" else label,
                                color = if (target.voiceId == voiceId) TomatoRed else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editingRole = null }) { Text("关闭") }
            }
        )
    }

    if (showAddRoleDialog) {
        AlertDialog(
            onDismissRequest = { showAddRoleDialog = false },
            title = { Text("添加角色") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedTextField(
                        value = newRoleName,
                        onValueChange = { newRoleName = it },
                        label = { Text("角色名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    activeVoiceOptions.forEach { (voiceId, label) ->
                        TextButton(
                            onClick = { newRoleVoiceId = voiceId },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (newRoleVoiceId == voiceId) "✓ $label" else label,
                                color = if (newRoleVoiceId == voiceId) TomatoRed else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = newRoleName.trim()
                        if (clean.isNotEmpty()) {
                            viewModel.addMultiVoiceRole(activeBookId, clean, newRoleVoiceId)
                            showAddRoleDialog = false
                        }
                    }
                ) { Text("添加", color = TomatoRed) }
            },
            dismissButton = {
                TextButton(onClick = { showAddRoleDialog = false }) { Text("取消") }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("重置本书角色表？") },
            text = { Text("将清除本书的角色音色与人工修正缓存，不影响原文和其他书籍。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.resetMultiVoiceRoles(activeBookId)
                        showResetConfirm = false
                    }
                ) { Text("重置", color = TomatoRed) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("取消") }
            }
        )
    }

    val targetUtt = overridingUtterance
    if (targetUtt != null && currentChapterHash.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { overridingUtterance = null },
            title = { Text("指定本句说话人") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = targetUtt.segment.text.take(60),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    roles.forEach { role ->
                        TextButton(
                            onClick = {
                                viewModel.setManualSpeakerOverride(
                                    bookId = activeBookId,
                                    chapterHash = currentChapterHash,
                                    segmentId = targetUtt.segment.segmentIndex,
                                    roleId = role.roleId
                                )
                                dialogueUtterances = dialogueUtterances.map {
                                    if (it.segment.segmentIndex == targetUtt.segment.segmentIndex) {
                                        it.copy(roleId = role.roleId, speakerName = role.canonicalName, voiceId = role.voiceId)
                                    } else it
                                }
                                overridingUtterance = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (targetUtt.roleId == role.roleId) "✓ ${role.canonicalName}" else role.canonicalName,
                                color = if (targetUtt.roleId == role.roleId) TomatoRed else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { overridingUtterance = null }) { Text("关闭") }
            }
        )
    }
}
