package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agent.splitBookSearchTags
import com.example.data.research.ResearchDetail
import com.example.data.research.ResearchIntent
import com.example.data.research.ResearchState
import com.example.data.research.ResearchTask
import com.example.ui.components.AppMotionSpec
import com.example.ui.viewmodel.ResearchViewModel

internal data class ResearchDraft(val title: String = "", val author: String = "", val tags: String = "")

@Composable
internal fun ResearchScreen(viewModel: ResearchViewModel, draft: ResearchDraft, back: () -> Unit, settings: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.visible(true)
        onPauseOrDispose { viewModel.visible(false) }
    }
    key(state.first) {
        ResearchPanel(state.second, draft, back, settings, viewModel::refresh, viewModel::create,
            viewModel::select, viewModel::control)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
internal fun ResearchPanel(state: ResearchState, draft: ResearchDraft, back: () -> Unit, settings: () -> Unit,
    refresh: () -> Unit, create: (ResearchIntent) -> Unit, select: (String) -> Unit, control: (String) -> Unit) {
    var listing by rememberSaveable { mutableStateOf(false) }
    var newTask by rememberSaveable { mutableStateOf(false) }
    val selected = state.index.selected.takeUnless { listing }
    val needsSettings = state.issue in listOf("UNCONFIGURED", "INVALID_ADDRESS", "AUTH")
    val backOrList = { if (selected != null) listing = true else back() }
    BackHandler(selected != null, backOrList)
    Scaffold(modifier = Modifier.fillMaxSize().imePadding(), topBar = {
        TopAppBar(title = { Text("深度研究") }, navigationIcon = {
            IconButton(onClick = backOrList) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        }, actions = {
            if (selected != null) TextButton(onClick = { listing = true }) { Text("任务列表") }
        })
    }) { padding ->
        SharedTransitionLayout(Modifier.fillMaxSize().padding(padding)) {
            AnimatedContent(selected, transitionSpec = {
                val direction = if (targetState == null) -1 else 1
                slideInHorizontally(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) { direction * it / 9 } togetherWith
                    slideOutHorizontally(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) { -direction * it / 9 }
            }, label = "research-task") { taskKey ->
                val task = state.index.tasks.firstOrNull { it.key == taskKey }
                val detail = state.detail.takeIf { task != null && state.index.selected == taskKey }
                LazyColumn(Modifier.fillMaxSize().testTag("research_content"), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (task != null) item("header") {
                        TaskCard(task, detail?.job?.status, Modifier.sharedBounds(
                            rememberSharedContentState(task.key), this@AnimatedContent))
                    }
                    state.issue?.let { issue ->
                        item("issue") {
                            ResearchMessage(problem(issue)) {
                                if (needsSettings) TextButton(onClick = settings) { Text("打开 MewCP 连接") }
                                else if (issue != "LOADING") TextButton(onClick = refresh, enabled = !state.busy) { Text("重试") }
                            }
                        }
                    }
                    state.notice?.let { notice -> item("notice") { ResearchMessage(problem(notice)) } }
                    if (state.busy && detail == null) item("loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (taskKey == null) {
                        if (!needsSettings && state.issue !in listOf("LOADING", "UNSUPPORTED", "LOCAL")) item("form") {
                            if (newTask || state.index.tasks.isEmpty()) {
                                ResearchForm(draft, !state.busy) {
                                    create(it)
                                    listing = false
                                    newTask = false
                                }
                            } else {
                                Button(onClick = { newTask = true }, enabled = !state.busy) { Text("新建研究") }
                            }
                        }
                        items(state.index.tasks, key = { it.key }) { item ->
                            TaskCard(item, state.detail?.job?.status.takeIf { item.key == state.index.selected },
                                Modifier.sharedBounds(rememberSharedContentState(item.key), this@AnimatedContent)) {
                                if (!state.busy) {
                                    select(item.key)
                                    listing = false
                                }
                            }
                        }
                    } else if (detail != null && task != null) {
                        item("progress") {
                            ResearchProgress(detail, state.busy, task.pending != null, refresh, control)
                        }
                        val works = detail.sources.groupBy { it.workId }
                        if (works.isNotEmpty()) item("heading") {
                            Text("已收集的目录证据", style = MaterialTheme.typography.titleLarge)
                        }
                        items(works.entries.toList(), key = { it.key }) { (_, rows) ->
                            ResearchCard {
                                Text(rows.first().evidence.record.title, style = MaterialTheme.typography.titleMedium)
                                for (row in rows) {
                                    val evidence = row.evidence
                                    val record = evidence.record
                                    HorizontalDivider()
                                    Text("${provider(record.provider)} · ${evidenceLevel(evidence.level)}")
                                    val metadata = record.authors.orEmpty() + listOfNotNull(record.firstPublishedYear?.let { "$it 年" })
                                    if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "))
                                    if (!record.isbns.isNullOrEmpty()) Text("目录 ISBN ${record.isbns.joinToString("、")}")
                                    for ((stepId, fields) in evidence.verifiedBy.orEmpty().entries.groupBy { it.value }) {
                                        detail.job.steps.firstOrNull { it.id == stepId }?.let { step ->
                                            Text("第 ${step.round} 轮核对了 ${fields.joinToString("、") { field(it.key) }}",
                                                style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    record.catalogueUrl?.let { url ->
                                        SelectionContainer { Text(url, color = MaterialTheme.colorScheme.primary) }
                                    }
                                }
                            }
                        }
                        if (works.isEmpty() && state.issue == null && detail.ready && detail.job.status == "COMPLETED") {
                            item("empty") { Text("已完成的目录查询没有找到候选。") }
                        }
                        if (detail.events.isNotEmpty()) item("events") {
                            var expanded by rememberSaveable(taskKey) { mutableStateOf(false) }
                            ResearchCard {
                                Text("研究记录", style = MaterialTheme.typography.titleMedium)
                                for (event in detail.events.takeLast(if (expanded) 20 else 4)) {
                                    val source = detail.job.steps.firstOrNull { it.id == event.stepId }?.provider
                                    Text(when (event.type) {
                                        "step_started" -> "开始查询 ${provider(source)}"
                                        "step_interrupted" -> "${provider(source)} 查询中断"
                                        "step_finished" -> when (event.outcome) {
                                            "empty" -> "${provider(source)} 没有匹配记录"
                                            "error" -> "${provider(source)} 查询失败"
                                            "timeout" -> "${provider(source)} 查询超时"
                                            else -> "${provider(source)} 查询完成，新增 ${event.resultCount ?: 0} 条证据"
                                        }
                                        else -> status(event.status)
                                    }, style = MaterialTheme.typography.bodySmall)
                                }
                                if (detail.events.size > 4) TextButton(onClick = { expanded = !expanded }) {
                                    Text(if (expanded) "收起记录" else "查看最近的记录")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResearchForm(draft: ResearchDraft, enabled: Boolean, submit: (ResearchIntent) -> Unit) {
    var discover by rememberSaveable { mutableStateOf(draft.tags.isNotBlank()) }
    var title by rememberSaveable { mutableStateOf(draft.title.take(200)) }
    var author by rememberSaveable { mutableStateOf(draft.author.take(200)) }
    var tags by rememberSaveable { mutableStateOf(draft.tags.take(800)) }
    var isbn by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val intent = if (discover) ResearchIntent(mode = "discover", tags = splitBookSearchTags(tags))
        else ResearchIntent(title.trim().ifEmpty { null }, author.trim().ifEmpty { null }, isbn.trim().ifEmpty { null })
    ResearchCard {
        Text("新建研究", style = MaterialTheme.typography.titleLarge)
        Text("服务器在后台核对公开书目，离开页面后可回来查看。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!discover, { discover = false }, { Text("核对书目") })
            FilterChip(discover, { discover = true }, { Text("按主题找书") })
        }
        if (discover) Field("主题（最多 4 个）", tags) { tags = it.take(800) }
        else {
            Field("书名", title) { title = it.take(200) }
            Field("作者", author) { author = it.take(200) }
            Field("ISBN", isbn) { isbn = it.take(32) }
        }
        Button(onClick = { keyboard?.hide(); submit(intent) }, enabled = enabled && intent.valid,
            modifier = Modifier.testTag("research_start")) { Text("开始研究") }
    }
}

@Composable
private fun Field(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun TaskCard(task: ResearchTask, state: String?, modifier: Modifier, open: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(task.start.intent.label, style = MaterialTheme.typography.titleMedium)
            Text(state?.let(::status) ?: if (task.id == null) "等待确认创建" else "查看任务进度",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    if (open == null) Surface(modifier, MaterialTheme.shapes.large, colors.primaryContainer,
        colors.onPrimaryContainer, content = content)
    else Surface(open, modifier, shape = MaterialTheme.shapes.large, color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer, content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResearchProgress(detail: ResearchDetail, busy: Boolean, pending: Boolean,
    refresh: () -> Unit, control: (String) -> Unit) {
    val job = detail.job
    val counts = job.counts
    val done = counts.completedSteps + counts.failedSteps + counts.skippedSteps
    val progress by animateFloatAsState(if (counts.plannedSteps > 0)
        (done.toFloat() / counts.plannedSteps).coerceIn(0f, 1f) else 0f, label = "research-progress")
    var confirm by rememberSaveable(job.id) { mutableStateOf(false) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("取消这项研究？") },
        text = { Text("已收集的目录证据仍可查看。") },
        confirmButton = { TextButton(onClick = { confirm = false; control("cancel") }) { Text("确认取消") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("返回") } })
    ResearchCard {
        if (counts.plannedSteps > 0) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.tertiary)
            Text("已处理 $done / ${counts.plannedSteps} 项目录查询")
        }
        Text("${counts.requests} 次请求 · ${counts.works} 个候选 · ${counts.sources} 条目录记录")
        if (counts.failedSteps > 0) Text("${counts.failedSteps} 项目录查询失败", color = MaterialTheme.colorScheme.error)
        when (job.status) {
            "FAILED" -> Text("研究失败，目录查询均未成功。", color = MaterialTheme.colorScheme.error)
            "CANCELLING" -> Text("服务器正在收尾。可刷新查看最终状态和证据。")
        }
        when (job.stopReason) {
            "REQUEST_LIMIT" -> Text("已达到请求上限。")
            "TIME_LIMIT" -> Text("已达到查询时间上限。")
            "NO_NEW_EVIDENCE" -> Text("最近几轮没有发现新的目录证据。")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (job.allows("pause")) TextButton(onClick = { control("pause") }, enabled = !busy && !pending) { Text("暂停") }
            if (job.allows("resume")) TextButton(onClick = { control("resume") }, enabled = !busy && !pending) { Text("继续") }
            if (job.allows("cancel")) TextButton(onClick = { confirm = true }, enabled = !busy && !pending) { Text("取消任务") }
            TextButton(onClick = refresh, enabled = !busy) { Text("刷新进度") }
        }
    }
}

@Composable
private fun ResearchCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun ResearchMessage(message: String, action: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        MaterialTheme.shapes.medium, colors.secondaryContainer, colors.onSecondaryContainer) {
        Column(Modifier.padding(12.dp)) { Text(message); action() }
    }
}

private fun status(value: String) = when (value) {
    "QUEUED" -> "排队中"
    "RUNNING" -> "研究中"
    "PAUSING" -> "正在暂停"
    "PAUSED" -> "已暂停"
    "CANCELLING" -> "正在取消"
    "CANCELLED" -> "已取消"
    "COMPLETED" -> "已完成"
    "FAILED" -> "失败"
    else -> "状态已更新"
}

private fun provider(value: String?) = when (value) {
    "open_library" -> "Open Library"
    "gutendex" -> "Project Gutenberg（Gutendex）"
    else -> "目录"
}

private fun evidenceLevel(value: String) = when (value) {
    "TITLE_AND_AUTHOR" -> "书名与作者匹配"
    "ISBN_MATCH" -> "目录报告 ISBN 匹配"
    else -> "目录记录"
}

private fun field(value: String) = when (value) {
    "title" -> "书名"
    "author" -> "作者"
    "isbn" -> "ISBN"
    "language" -> "语言"
    "firstPublishedYear" -> "首版年份"
    else -> "书目信息"
}

private fun problem(code: String) = when (code) {
    "LOADING" -> "正在读取 MewCP 连接设置…"
    "UNCONFIGURED" -> "尚未配置研究服务器。请先设置 MewCP 服务器地址。"
    "INVALID_ADDRESS" -> "研究服务器地址无效。"
    "AUTH" -> "设备尚未获批或授权已失效。请在 MewCP 连接中重新绑定。"
    "OFFLINE" -> "暂时无法连接研究服务器。"
    "UNSUPPORTED" -> "此服务器未提供深度研究接口。"
    "SERVER" -> "研究服务暂时不可用。请稍后刷新。"
    "PROTOCOL" -> "研究服务返回了无法读取的响应。请刷新重试。"
    "LOCAL" -> "无法读取或保存设备上的研究任务记录。"
    "JOB_NOT_FOUND" -> "服务器上找不到此任务，或此设备无权访问。"
    "INVALID_INPUT" -> "研究条件无效。请核对书名、作者、ISBN 或主题。"
    "REVISION_CONFLICT" -> "任务刚有更新。请根据刷新后的状态再次操作。"
    "INVALID_TRANSITION" -> "当前状态无法执行此操作。"
    "COMMAND_LIMIT" -> "已达到暂停或继续次数上限，仍可取消。"
    else -> "研究请求失败。请刷新后确认任务状态。"
}
