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
import androidx.compose.material.icons.filled.RestartAlt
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.cleanup.CustomCleanupRule
import com.example.audio.cleanup.NovelTextCleanupEngine
import com.example.audio.cleanup.PreparedSpeechChapter
import com.example.audio.cleanup.RuleScopeHelper
import com.example.audio.cleanup.RuleScopeSelection
import com.example.audio.cleanup.SafeRegexRunner
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.audio.cleanup.TextCleanupPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.staggeredMenuEntrance
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import java.util.UUID

private val DEFAULT_SAMPLE_TITLE = "第三百二十一章 绝境（求月票！！！）"
private val DEFAULT_SAMPLE_PARAGRAPHS = listOf(
    "第三百二十一章 绝境（求月票！！！）",
    "本章由XX小说网提供，最新网址：https://www.example-novel.com/123",
    "林凡缓缓睁开了双眼，屋内一片寂静。",
    "他向众人求推荐票一般抱了抱拳，沉声道：“此战必胜。”",
    "======================",
    "（求月票！求推荐票！兄弟们支持一下！）",
    "作者有话说：今天晚点还有一更，感谢打赏。",
    "（本章未完，请翻页继续阅读）"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TextCleanupSettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val audioState by viewModel.audioState.collectAsStateWithLifecycle()
    val entrance = rememberSecondaryEntranceDriver()
    val config = prefs.textCleanupConfig

    var previewBookId by remember { mutableStateOf<String?>(null) }
    var previewTitle by remember { mutableStateOf(DEFAULT_SAMPLE_TITLE) }
    var previewParagraphs by remember { mutableStateOf(DEFAULT_SAMPLE_PARAGRAPHS) }
    var useBuiltinSample by remember { mutableStateOf(false) }
    var previewMode by remember { mutableIntStateOf(0) } // 0: 对比, 1: 净化后, 2: 原文
    var ruleScopeFilter by remember { mutableIntStateOf(0) } // 0: 全部, 1: 全局, 2: 本书

    var editingRule by remember { mutableStateOf<CustomCleanupRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(audioState.bookId, audioState.chapterIndex) {
        val (loadedBookId, loadedTitle, loadedParas) = viewModel.loadPreviewChapterForCleanup(
            preferredBookId = audioState.bookId.takeIf { it.isNotBlank() },
            preferredChapterIndex = audioState.chapterIndex.takeIf { audioState.bookId.isNotBlank() }
        )
        if (loadedParas.isNotEmpty()) {
            previewBookId = loadedBookId
            previewTitle = loadedTitle
            previewParagraphs = loadedParas
            useBuiltinSample = false
        } else {
            previewBookId = null
            previewTitle = DEFAULT_SAMPLE_TITLE
            previewParagraphs = DEFAULT_SAMPLE_PARAGRAPHS
            useBuiltinSample = true
        }
    }

    val effectivePreviewTitle = if (useBuiltinSample) DEFAULT_SAMPLE_TITLE else previewTitle
    val effectivePreviewParas = if (useBuiltinSample) DEFAULT_SAMPLE_PARAGRAPHS else previewParagraphs
    val effectivePreviewBookId = if (useBuiltinSample) null else previewBookId
    val pipeline = remember { SpeechTextPipeline() }
    var preparedPreview by remember {
        mutableStateOf(
            PreparedSpeechChapter(
                rawTitle = effectivePreviewTitle,
                spokenTitle = effectivePreviewTitle,
                titleModified = false,
                titleHits = emptyList(),
                rawParagraphs = emptyList(),
                spokenParagraphsAligned = emptyList(),
                entries = emptyList(),
                spokenItems = emptyList(),
                rawToSpokenIndex = IntArray(0),
                spokenToRawIndex = IntArray(0),
                rawContentFingerprint = null,
                spokenContentFingerprint = null,
                configSignature = "",
                filteredParagraphCount = 0,
                modifiedParagraphCount = 0,
                removedCharCount = 0,
                hitsByReason = emptyMap()
            )
        )
    }
    LaunchedEffect(effectivePreviewTitle, effectivePreviewParas, config, effectivePreviewBookId) {
        val computed = withContext(Dispatchers.Default) {
            pipeline.prepareChapter(
                rawTitle = effectivePreviewTitle,
                rawParagraphs = effectivePreviewParas,
                config = config,
                bookId = effectivePreviewBookId
            )
        }
        preparedPreview = computed
    }

    val displayedRules = remember(config.customRules, ruleScopeFilter, effectivePreviewBookId) {
        when (ruleScopeFilter) {
            1 -> config.customRules.filter { it.bookId.isNullOrBlank() }
            2 -> config.customRules.filter { !it.bookId.isNullOrBlank() && (effectivePreviewBookId == null || it.bookId == effectivePreviewBookId) }
            else -> config.customRules
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("朗读文本净化") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("cleanup_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showResetConfirm = true },
                        modifier = Modifier.testTag("cleanup_reset_button")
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
            // 1. Master Toggle & Preset Mode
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.updateTextCleanupConfig(config.copy(enabled = !config.enabled))
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "启用朗读文本净化",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = config.enabled,
                                onCheckedChange = {
                                    viewModel.updateTextCleanupConfig(config.copy(enabled = it))
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed),
                                modifier = Modifier.testTag("switch_cleanup_master")
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            TextCleanupPreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = config.preset == preset,
                                    onClick = {
                                        viewModel.updateTextCleanupConfig(config.withPreset(preset))
                                    },
                                    label = { Text(preset.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TomatoRed.copy(alpha = 0.14f),
                                        selectedLabelColor = TomatoRed
                                    ),
                                    modifier = Modifier.testTag("chip_cleanup_preset_${preset.name}")
                                )
                            }
                        }
                    }
                }
            }

            // 2. Built-in Rule Toggles
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredMenuEntrance(entrance, index = 2)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            text = "内置净化规则",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))

                        CleanupToggleRow("求票与推广宣传", config.filterPromoTickets, highRisk = false) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterPromoTickets = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("网站广告与网址", config.filterSiteAdsAndUrls, highRisk = false) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterSiteAdsAndUrls = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("导航与翻页提示", config.filterNavigationText, highRisk = false) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterNavigationText = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("标题求票后缀", config.filterTitlePromo, highRisk = false) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterTitlePromo = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("无意义装饰符号", config.filterDecorativeSymbols, highRisk = false) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterDecorativeSymbols = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("重复章节标题", config.filterDuplicateChapterTitle, highRisk = false) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterDuplicateChapterTitle = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("作者感言 / PS", config.filterAuthorNotes, highRisk = true) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterAuthorNotes = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                        CleanupDivider()
                        CleanupToggleRow("高置信重复段落", config.filterDuplicateParagraphs, highRisk = true) {
                            viewModel.updateTextCleanupConfig(
                                config.copy(filterDuplicateParagraphs = it, preset = TextCleanupPreset.CUSTOM)
                            )
                        }
                    }
                }
            }

            // 3. Custom Rules Management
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "自定义规则",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    editingRule = CustomCleanupRule(
                                        id = UUID.randomUUID().toString().take(12),
                                        bookId = if (ruleScopeFilter == 2) effectivePreviewBookId else null
                                    )
                                    showRuleDialog = true
                                },
                                modifier = Modifier.testTag("btn_add_custom_cleanup_rule")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("新增")
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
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
                                text = "暂无规则",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        } else {
                            displayedRules.forEach { rule ->
                                CustomRuleRow(
                                    rule = rule,
                                    onToggle = { enabled ->
                                        val updated = config.customRules.map {
                                            if (it.id == rule.id) it.copy(enabled = enabled) else it
                                        }
                                        viewModel.updateTextCleanupConfig(config.copy(customRules = updated))
                                    },
                                    onEdit = {
                                        editingRule = rule
                                        showRuleDialog = true
                                    },
                                    onDelete = {
                                        val updated = config.customRules.filterNot { it.id == rule.id }
                                        viewModel.updateTextCleanupConfig(config.copy(customRules = updated))
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 4. Live Chapter Preview & Diff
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
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "净化预览",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (previewBookId != null) {
                                TextButton(onClick = { useBuiltinSample = !useBuiltinSample }) {
                                    Text(if (useBuiltinSample) "切当前章" else "切示例")
                                }
                            }
                        }

                        // Compact stats row
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "过滤 ${preparedPreview.filteredParagraphCount} 段 · 修改 ${preparedPreview.modifiedParagraphCount} 段 · 净化 ${preparedPreview.removedCharCount} 字",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (preparedPreview.hasAnyEffect) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }

                        if (preparedPreview.hitsByReason.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                preparedPreview.hitsByReason.forEach { (reason, count) ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = TomatoRed.copy(alpha = 0.12f)
                                    ) {
                                        Text(
                                            text = "$reason ×$count",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TomatoRed,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (preparedPreview.ruleWarnings.isNotEmpty()) {
                            preparedPreview.ruleWarnings.forEach { warn ->
                                Text(
                                    text = warn,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("对比", "净化后", "原文").forEachIndexed { idx, label ->
                                FilterChip(
                                    selected = previewMode == idx,
                                    onClick = { previewMode = idx },
                                    label = { Text(label) }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        // Title preview
                        if (previewMode == 0 && preparedPreview.titleModified) {
                            Text(
                                text = "标题：${preparedPreview.rawTitle}",
                                style = MaterialTheme.typography.bodySmall,
                                textDecoration = TextDecoration.LineThrough,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "朗读：${preparedPreview.spokenTitle}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = TomatoRed
                            )
                        } else {
                            Text(
                                text = if (previewMode == 2) preparedPreview.rawTitle else preparedPreview.spokenTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        val previewSlice = preparedPreview.entries.take(40)
                        previewSlice.forEach { entry ->
                            when (previewMode) {
                                1 -> if (!entry.filteredOut && entry.spokenText.isNotBlank()) {
                                    Text(
                                        text = entry.spokenText,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                2 -> Text(
                                    text = entry.rawText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                else -> {
                                    if (entry.filteredOut) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(
                                                    TomatoRed.copy(alpha = 0.08f),
                                                    RoundedCornerShape(8.dp)
                                                )
                                                .padding(8.dp)
                                        ) {
                                            Text(
                                                text = entry.hits.joinToString(" · ") { it.reasonLabel }.ifBlank { "已过滤" },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = TomatoRed,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = entry.rawText,
                                                style = MaterialTheme.typography.bodySmall,
                                                textDecoration = TextDecoration.LineThrough,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    } else if (entry.modified) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                                                    RoundedCornerShape(8.dp)
                                                )
                                                .padding(8.dp)
                                        ) {
                                            Text(
                                                text = entry.rawText,
                                                style = MaterialTheme.typography.bodySmall,
                                                textDecoration = TextDecoration.LineThrough,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = entry.spokenText,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = entry.rawText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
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

    if (showRuleDialog && editingRule != null) {
        CustomCleanupRuleDialog(
            initialRule = editingRule!!,
            currentBookId = effectivePreviewBookId,
            onDismiss = {
                showRuleDialog = false
                editingRule = null
            },
            onSave = { saved ->
                val exists = config.customRules.any { it.id == saved.id }
                val updated = if (exists) {
                    config.customRules.map { if (it.id == saved.id) saved else it }
                } else {
                    config.customRules + saved
                }
                viewModel.updateTextCleanupConfig(config.copy(customRules = updated))
                showRuleDialog = false
                editingRule = null
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("恢复默认净化设置") },
            text = { Text("将关闭净化开关、还原内置保守规则，并清空自定义规则。") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.resetTextCleanupConfig()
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
private fun CleanupDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun CleanupToggleRow(
    title: String,
    checked: Boolean,
    highRisk: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        if (highRisk) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Text(
                    text = "高风险",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
        )
    }
}

@Composable
private fun CustomRuleRow(
    rule: CustomCleanupRule,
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
                    text = rule.displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val tags = buildList {
                    add(if (rule.isRegex) "正则" else "关键词")
                    add(if (rule.replacement.isEmpty()) "删除" else "→${rule.replacement.take(8)}")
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
                Icon(Icons.Filled.Edit, contentDescription = "编辑规则", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "删除规则",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomCleanupRuleDialog(
    initialRule: CustomCleanupRule,
    currentBookId: String?,
    onDismiss: () -> Unit,
    onSave: (CustomCleanupRule) -> Unit
) {
    var name by remember { mutableStateOf(initialRule.name) }
    var pattern by remember { mutableStateOf(initialRule.pattern) }
    var replacement by remember { mutableStateOf(initialRule.replacement) }
    var isRegex by remember { mutableStateOf(initialRule.isRegex) }
    var wholeParagraph by remember { mutableStateOf(initialRule.matchWholeParagraph) }
    var scopeSelection by remember(initialRule.id, currentBookId) {
        mutableStateOf(RuleScopeHelper.initialScopeSelection(initialRule.bookId, currentBookId))
    }
    var sampleText by remember { mutableStateOf("本章由测试站点提供，主角转身离去。") }

    val validation = remember(pattern, isRegex) {
        SafeRegexRunner.validatePattern(pattern, isRegex)
    }
    val engine = remember { NovelTextCleanupEngine() }
    val testResult = remember(sampleText, pattern, replacement, isRegex, wholeParagraph) {
        if (pattern.isEmpty()) null
        else engine.testSingleRule(
            sampleText = sampleText,
            rule = CustomCleanupRule(
                id = initialRule.id,
                name = name,
                pattern = pattern,
                replacement = replacement,
                isRegex = isRegex,
                enabled = true,
                matchWholeParagraph = wholeParagraph
            )
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialRule.pattern.isEmpty()) "新增净化规则" else "编辑净化规则") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("规则名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(if (isRegex) "正则表达式" else "匹配关键词") },
                    isError = pattern.isNotEmpty() && !validation.valid,
                    supportingText = if (pattern.isNotEmpty() && !validation.valid) {
                        { Text(validation.errorMessage.orEmpty()) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text("替换为（留空即删除）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = isRegex,
                        onClick = { isRegex = !isRegex },
                        label = { Text("正则匹配") }
                    )
                    FilterChip(
                        selected = wholeParagraph,
                        onClick = { wholeParagraph = !wholeParagraph },
                        label = { Text("整段替换") }
                    )
                }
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
                HorizontalDivider()
                OutlinedTextField(
                    value = sampleText,
                    onValueChange = { sampleText = it },
                    label = { Text("试测文本") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                if (testResult != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(modifier = Modifier.padding(8.dp)) {
                            Text(
                                text = when {
                                    testResult.warningMessage != null -> testResult.warningMessage
                                    testResult.outputText.isEmpty() -> "（整段已删除）"
                                    else -> testResult.outputText
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (testResult.warningMessage != null) MaterialTheme.colorScheme.error
                                else if (testResult.changed) TomatoRed
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = validation.valid,
                onClick = {
                    onSave(
                        initialRule.copy(
                            name = name.trim(),
                            pattern = pattern,
                            replacement = replacement,
                            isRegex = isRegex,
                            matchWholeParagraph = wholeParagraph,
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
