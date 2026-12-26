package com.example.ui.screens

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.cleanup.BuiltinPronunciationPresets
import com.example.audio.cleanup.NovelPronunciationEngine
import com.example.audio.cleanup.PreparedSpeechChapter
import com.example.audio.cleanup.PronunciationEngineCompatibility
import com.example.audio.cleanup.PronunciationRule
import com.example.audio.cleanup.RuleScopeHelper
import com.example.audio.cleanup.RuleScopeSelection
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

private const val DEFAULT_PRON_SAMPLE = "单于派尉迟将军与长孙无忌前往阿房宫，令狐冲在旁听着行长吩咐。"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PronunciationSettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val entrance = rememberSecondaryEntranceDriver()
    val config = prefs.pronunciationConfig

    var previewBookId by remember { mutableStateOf<String?>(null) }
    var previewTitle by remember { mutableStateOf("") }
    var previewParagraphs by remember { mutableStateOf<List<String>>(emptyList()) }
    var sampleSentence by remember { mutableStateOf(DEFAULT_PRON_SAMPLE) }
    var ruleScopeFilter by remember { mutableIntStateOf(0) } // 0: 全部, 1: 全局, 2: 本书
    var showBuiltinList by remember { mutableStateOf(false) }

    var editingRule by remember { mutableStateOf<PronunciationRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(audioState.bookId, audioState.chapterIndex) {
        val (loadedBookId, loadedTitle, loadedParas) = viewModel.loadPreviewChapterForCleanup(
            preferredBookId = audioState.bookId.takeIf { it.isNotBlank() },
            preferredChapterIndex = audioState.chapterIndex.takeIf { audioState.bookId.isNotBlank() }
        )
        previewBookId = loadedBookId
        previewTitle = loadedTitle
        previewParagraphs = loadedParas
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopAudition()
        }
    }

    val pronEngine = remember { NovelPronunciationEngine() }
    val pipeline = remember { SpeechTextPipeline() }
    val sentencePreview = remember(sampleSentence, config, previewBookId) {
        pronEngine.previewSentence(sampleSentence, config, previewBookId)
    }

    var chapterHits by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(previewTitle, previewParagraphs, config, previewBookId) {
        if (previewParagraphs.isEmpty() || !config.enabled) {
            chapterHits = emptyList()
            return@LaunchedEffect
        }
        val computed: PreparedSpeechChapter = withContext(Dispatchers.Default) {
            pipeline.prepareChapter(
                rawTitle = previewTitle,
                rawParagraphs = previewParagraphs,
                config = TextCleanupConfig(enabled = false),
                bookId = previewBookId,
                pronunciationConfig = config
            )
        }
        val diffs = ArrayList<Pair<String, String>>()
        for (entry in computed.entries) {
            if (!entry.filteredOut && entry.spokenText != entry.rawText) {
                diffs.add(entry.rawText to entry.spokenText)
                if (diffs.size >= 15) break
            }
        }
        chapterHits = diffs
    }

    val displayedRules = remember(config.rules, ruleScopeFilter, previewBookId) {
        when (ruleScopeFilter) {
            1 -> config.rules.filter { it.bookId.isNullOrBlank() }
            2 -> config.rules.filter { !it.bookId.isNullOrBlank() && (previewBookId == null || it.bookId == previewBookId) }
            else -> config.rules
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("发音词典与多音字") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("pron_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showResetConfirm = true },
                        modifier = Modifier.testTag("pron_reset_button")
                    ) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = "恢复默认")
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
            // 1. Master Toggle + Engine Compatibility Badge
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
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updatePronunciationConfig(config.copy(enabled = !config.enabled))
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "启用发音词典",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = config.enabled,
                                onCheckedChange = {
                                    viewModel.updatePronunciationConfig(config.copy(enabled = it))
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                                modifier = Modifier.testTag("switch_pron_master")
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = PronunciationEngineCompatibility.formatBadge(prefs.ttsEngineType),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updatePronunciationConfig(
                                        config.copy(enableBuiltinNames = !config.enableBuiltinNames)
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "内置常见小说人名/专词（${BuiltinPronunciationPresets.entries.size}）",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = config.enableBuiltinNames,
                                onCheckedChange = {
                                    viewModel.updatePronunciationConfig(config.copy(enableBuiltinNames = it))
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showBuiltinList = !showBuiltinList }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (showBuiltinList) "收起内置词条" else "查看内置词条",
                                style = MaterialTheme.typography.labelMedium,
                                color = TomatoRed,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showBuiltinList) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = TomatoRed
                            )
                        }

                        if (showBuiltinList) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                BuiltinPronunciationPresets.entries.forEach { preset ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    ) {
                                        Text(
                                            text = "${preset.term}→${preset.spokenAlias} (${preset.pinyinNote})",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Custom Rules Management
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "自定义词条",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    editingRule = PronunciationRule(
                                        id = UUID.randomUUID().toString().take(12),
                                        bookId = if (ruleScopeFilter == 2) previewBookId else null
                                    )
                                    showRuleDialog = true
                                },
                                modifier = Modifier.testTag("btn_add_pron_rule")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("新增")
                            }
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("全部", "全局", "当前书").forEachIndexed { idx, label ->
                                FilterChip(
                                    selected = ruleScopeFilter == idx,
                                    onClick = { ruleScopeFilter = idx },
                                    label = { Text(label) }
                                )
                            }
                        }

                        if (displayedRules.isEmpty()) {
                            Text(
                                text = "暂无自定义词条",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            displayedRules.forEach { rule ->
                                PronunciationRuleRow(
                                    rule = rule,
                                    onToggle = { enabled ->
                                        val updated = config.rules.map {
                                            if (it.id == rule.id) it.copy(enabled = enabled) else it
                                        }
                                        viewModel.updatePronunciationConfig(config.copy(rules = updated))
                                    },
                                    onEdit = {
                                        editingRule = rule
                                        showRuleDialog = true
                                    },
                                    onDelete = {
                                        val updated = config.rules.filterNot { it.id == rule.id }
                                        viewModel.updatePronunciationConfig(config.copy(rules = updated))
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 3. Live Sentence Comparison & Audition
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
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "句型对比与试听",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedTextField(
                            value = sampleSentence,
                            onValueChange = { sampleSentence = it },
                            label = { Text("测试句") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = sentencePreview.spokenText.ifBlank { "（空）" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (sentencePreview.changed) TomatoRed else MaterialTheme.colorScheme.onSurface
                                )
                                if (sentencePreview.hits.isNotEmpty()) {
                                    Text(
                                        text = sentencePreview.hits.joinToString(" · ") { it.reasonLabel },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.auditionPronunciationText(sampleSentence) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("原句试听")
                            }
                            Button(
                                onClick = { viewModel.auditionPronunciationText(sentencePreview.spokenText) },
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("纠音试听")
                            }
                        }
                    }
                }
            }

            // 4. Current Chapter Hit Preview
            if (chapterHits.isNotEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .staggeredMenuEntrance(entrance, index = 4)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "当前章节命中（${chapterHits.size}）",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            chapterHits.forEach { (raw, spoken) ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        text = raw,
                                        style = MaterialTheme.typography.bodySmall,
                                        textDecoration = TextDecoration.LineThrough,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = spoken,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRuleDialog && editingRule != null) {
        PronunciationRuleDialog(
            initialRule = editingRule!!,
            currentBookId = previewBookId,
            onDismiss = {
                showRuleDialog = false
                editingRule = null
            },
            onSave = { saved ->
                val exists = config.rules.any { it.id == saved.id }
                val updated = if (exists) {
                    config.rules.map { if (it.id == saved.id) saved else it }
                } else {
                    config.rules + saved
                }
                viewModel.updatePronunciationConfig(config.copy(rules = updated))
                showRuleDialog = false
                editingRule = null
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("恢复默认发音设置") },
            text = { Text("将关闭发音词典开关、关闭内置词条并清空自定义词条。") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.resetPronunciationConfig()
                        showResetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("确定恢复")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun PronunciationRuleRow(
    rule: PronunciationRule,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${rule.term} → ${rule.spokenAlias}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val tags = buildList {
                    if (rule.pinyinNote.isNotBlank()) add(rule.pinyinNote)
                    add(if (rule.isBookScoped) "本书" else "全局")
                }.joinToString(" · ")
                Text(
                    text = tags,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
            )
            IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = "编辑词条", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "删除词条",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PronunciationRuleDialog(
    initialRule: PronunciationRule,
    currentBookId: String?,
    onDismiss: () -> Unit,
    onSave: (PronunciationRule) -> Unit
) {
    var term by remember { mutableStateOf(initialRule.term) }
    var spokenAlias by remember { mutableStateOf(initialRule.spokenAlias) }
    var pinyinNote by remember { mutableStateOf(initialRule.pinyinNote) }
    var scopeSelection by remember(initialRule.id, currentBookId) {
        mutableStateOf(RuleScopeHelper.initialScopeSelection(initialRule.bookId, currentBookId))
    }
    val valid = term.trim().isNotEmpty() && spokenAlias.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialRule.term.isEmpty()) "新增发音词条" else "编辑发音词条") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = term,
                    onValueChange = { term = it },
                    label = { Text("原词组") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = spokenAlias,
                    onValueChange = { spokenAlias = it },
                    label = { Text("替读文本（通用发音）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pinyinNote,
                    onValueChange = { pinyinNote = it },
                    label = { Text("拼音备注（可选，仅展示）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = scopeSelection == RuleScopeSelection.GLOBAL,
                        onClick = { scopeSelection = RuleScopeSelection.GLOBAL },
                        label = { Text("全局") }
                    )
                    if (!initialRule.bookId.isNullOrBlank() && initialRule.bookId != currentBookId) {
                        FilterChip(
                            selected = scopeSelection == RuleScopeSelection.ORIGINAL_BOOK,
                            onClick = { scopeSelection = RuleScopeSelection.ORIGINAL_BOOK },
                            label = { Text("保留原书") }
                        )
                    }
                    FilterChip(
                        selected = scopeSelection == RuleScopeSelection.CURRENT_BOOK,
                        enabled = RuleScopeHelper.canUseCurrentBookScope(currentBookId),
                        onClick = { scopeSelection = RuleScopeSelection.CURRENT_BOOK },
                        label = { Text("当前书") }
                    )
                }
                if (term.isNotBlank() && spokenAlias.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(8.dp)
                    ) {
                        Text(
                            text = "朗读时将「${term.trim()}」替读为「${spokenAlias.trim()}」",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    onSave(
                        initialRule.copy(
                            term = term.trim(),
                            spokenAlias = spokenAlias.trim(),
                            pinyinNote = pinyinNote.trim(),
                            bookId = RuleScopeHelper.resolveSavedBookId(
                                originalBookId = initialRule.bookId,
                                currentPreviewBookId = currentBookId,
                                selection = scopeSelection
                            )
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}
