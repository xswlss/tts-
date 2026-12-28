package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.symbols.MorphingIcon
import com.example.ui.symbols.MorphingSymbol
import com.example.ui.motion.surfaceMotionScale
import com.example.agent.BookSearchMode
import com.example.agent.BookSourceOption
import com.example.agent.DiscoveredBookItem
import com.example.agent.bookResultKey
import com.example.agent.isValidBookSearchLink
import com.example.agent.splitBookSearchTags
import com.example.agent.normalizeBookName
import com.example.data.local.BookEntity
import com.example.data.network.parseAiTags
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.BookCoverCard
import com.example.ui.viewmodel.MainViewModel

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager

private val QUICK_SEARCH_TAGS = listOf("末世", "玄幻", "悬疑", "仙侠", "科幻", "无限流", "纯爱", "甜宠")

@OptIn(ExperimentalLayoutApi::class, ExperimentalSharedTransitionApi::class)
@Composable
internal fun BookSearchScreen(
    viewModel: MainViewModel,
    onOpenLocalBook: (BookEntity, Rect?) -> Unit,
    onOpenAgentChat: () -> Unit,
    onOpenResearch: (ResearchDraft) -> Unit,
    bottomContentPadding: Dp = 0.dp,
    onSelectSource: (DiscoveredBookItem, BookSourceOption) -> Unit = { _, _ -> onOpenAgentChat() },
    searchInputFocusRequester: FocusRequester? = null,
    onSearchActiveChanged: ((Boolean) -> Unit)? = null,
    onSearchBackMorphProgressChanged: ((Float) -> Unit)? = null
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val searchState by viewModel.bookSearchState.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val effectiveFocusRequester = searchInputFocusRequester ?: remember { FocusRequester() }
    var searchFocused by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val travel = with(LocalDensity.current) { 18.dp.roundToPx() }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSnapshot by remember { mutableStateOf<DiscoveredBookItem?>(null) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    val resultRows = remember(searchState.items) {
        val fallbackCounts = mutableMapOf<String, Int>()
        searchState.items.map { result ->
            val key = bookResultKey(result) ?: run {
                val base = "unidentified:${normalizeBookName(result.title)}:${result.platform}:${result.summary.hashCode()}:${result.coverUrl.orEmpty()}"
                val seen = fallbackCounts[base] ?: 0
                fallbackCounts[base] = seen + 1
                if (seen == 0) base else "$base#$seen"
            }
            key to result
        }
    }
    val selected = resultRows.firstOrNull { it.first == selectedKey }?.second ?: selectedSnapshot
    BackHandler(enabled = selectedKey != null && selected != null) { selectedKey = null }

    var query by rememberSaveable { mutableStateOf(searchState.query) }
    var author by rememberSaveable { mutableStateOf(searchState.author) }
    var mode by rememberSaveable { mutableStateOf(searchState.mode) }
    val searchInputActive = searchFocused || query.isNotEmpty()
    LaunchedEffect(searchInputActive) {
        onSearchActiveChanged?.invoke(searchInputActive)
    }
    BackHandler(enabled = selectedKey == null && searchInputActive) {
        focusManager.clearFocus()
        keyboard?.hide()
        if (query.isNotEmpty() || author.isNotEmpty()) {
            query = ""
            author = ""
            viewModel.clearBookSearch()
        }
    }

    val trimmed = query.trim()
    val authorFilter = if (mode == BookSearchMode.TITLE) normalizeBookName(author) else ""
    val localMatches = remember(books, trimmed, authorFilter, mode) {
        val key = normalizeBookName(trimmed)
        val tags = if (mode == BookSearchMode.TAGS) splitBookSearchTags(trimmed) else emptyList()
        if (key.isEmpty() && authorFilter.isEmpty() || mode == BookSearchMode.TAGS && tags.isEmpty()) emptyList()
        else books.filter {
            when (mode) {
                BookSearchMode.TITLE -> normalizeBookName(it.title).contains(key) &&
                    normalizeBookName(it.author).contains(authorFilter)
                BookSearchMode.AUTHOR -> normalizeBookName(it.author).contains(key)
                BookSearchMode.TAGS -> parseAiTags(it.aiTagsJson).let { bookTags ->
                    tags.all { tag -> bookTags.any { bookTag -> bookTag.equals(tag, ignoreCase = true) } }
                }
            }
        }
    }

    fun triggerSearch(text: String, searchMode: BookSearchMode = mode) {
        val q = text.trim()
        val authorQuery = if (searchMode == BookSearchMode.TITLE) author.trim() else ""
        if (q.isEmpty() && authorQuery.isEmpty() ||
            searchMode == BookSearchMode.TAGS && splitBookSearchTags(q).isEmpty()) return
        query = q
        mode = searchMode
        keyboard?.hide()
        viewModel.searchBooks(q, searchMode, authorQuery)
    }

    SharedTransitionLayout {
        AnimatedContent(
            targetState = selectedKey?.takeIf { selected != null },
            transitionSpec = {
                val direction = if (targetState != null) 1 else -1
                slideInHorizontally(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) { direction * travel } togetherWith
                    slideOutHorizontally(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) { -direction * travel }
            },
            label = "search_result_detail"
        ) searchScene@{ key ->
            val detail = if (key == null) null else resultRows.firstOrNull { it.first == key }?.second ?: selectedSnapshot
            if (key != null && detail != null) {
                SearchBookDetail(
                    detail, key, this, bottomContentPadding,
                    onBack = { selectedKey = null },
                    onSelectSource = { onSelectSource(detail, it) }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 16.dp + bottomContentPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "heading") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "快速找书",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                keyboard?.hide()
                                onOpenResearch(when (mode) {
                                    BookSearchMode.TITLE -> ResearchDraft(query.trim(), author.trim())
                                    BookSearchMode.AUTHOR -> ResearchDraft(author = query.trim())
                                    BookSearchMode.TAGS -> ResearchDraft(tags = query.trim())
                                })
                            }, modifier = Modifier.testTag("search_open_research")) {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("深度研究", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    item(key = "modes") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                BookSearchMode.TITLE to "书名",
                                BookSearchMode.AUTHOR to "作者",
                                BookSearchMode.TAGS to "标签"
                            ).forEach { (option, label) ->
                                FilterChip(
                                    selected = mode == option,
                                    onClick = {
                                        if (mode != option) {
                                            mode = option
                                            viewModel.clearBookSearch()
                                        }
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    item(key = "query") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = {
                                    Text(when (mode) {
                                        BookSearchMode.TITLE -> "输入书名或书名片段"
                                        BookSearchMode.AUTHOR -> "输入作者名"
                                        BookSearchMode.TAGS -> "输入题材标签，例如：末世 科幻"
                                    })
                                },
                                singleLine = true,
                                leadingIcon = {
                                    IconButton(
                                        onClick = {
                                            if (searchInputActive) {
                                                focusManager.clearFocus()
                                                keyboard?.hide()
                                                if (query.isNotEmpty() || author.isNotEmpty()) {
                                                    query = ""
                                                    author = ""
                                                    viewModel.clearBookSearch()
                                                }
                                            } else {
                                                effectiveFocusRequester.requestFocus()
                                            }
                                        },
                                        modifier = Modifier.testTag("search_back_leading_button")
                                    ) {
                                        MorphingIcon(
                                            MorphingSymbol.SEARCH_BACK,
                                            searchInputActive,
                                            if (searchInputActive) "退出搜索" else "聚焦搜索",
                                            reducedMotion = surfaceMotionScale() < 1f,
                                            onProgressChanged = onSearchBackMorphProgressChanged
                                        )
                                    }
                                },
                                trailingIcon = {
                                    if (query.isNotEmpty()) {
                                        IconButton(onClick = {
                                            query = ""
                                            author = ""
                                            viewModel.clearBookSearch()
                                        }) {
                                            Icon(Icons.Filled.Clear, contentDescription = "清空")
                                        }
                                    }
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(effectiveFocusRequester)
                                    .onFocusChanged { searchFocused = it.isFocused }
                                    .testTag("search_book_input")
                            )
                            Button(
                                onClick = { triggerSearch(query) },
                                enabled = when (mode) {
                                    BookSearchMode.TITLE -> query.isNotBlank() || author.isNotBlank()
                                    BookSearchMode.AUTHOR -> query.isNotBlank()
                                    BookSearchMode.TAGS -> splitBookSearchTags(query).isNotEmpty()
                                },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                                modifier = Modifier.testTag("search_book_submit")
                            ) {
                                Text("搜索")
                            }
                        }
                    }

                    if (mode == BookSearchMode.TITLE) {
                        item(key = "author") {
                            OutlinedTextField(
                                value = author,
                                onValueChange = { author = it },
                                label = { Text("作者（可选）") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                                modifier = Modifier.fillMaxWidth().testTag("search_book_author_filter")
                            )
                        }
                    }

                    if (trimmed.isEmpty() && authorFilter.isEmpty() && !searchState.hasSearched) {
                        item(key = "suggestions") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "热门标签",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    QUICK_SEARCH_TAGS.forEach { tag ->
                                        AssistChip(
                                            onClick = { triggerSearch(tag, BookSearchMode.TAGS) },
                                            label = { Text(tag) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (localMatches.isNotEmpty()) {
                        item(key = "local_heading") {
                            Text(
                                text = "书架已有 (${localMatches.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        items(localMatches, key = { "local_${it.id}" }) { book ->
                            var origin by remember { mutableStateOf<Rect?>(null) }
                            Card(
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenLocalBook(book, origin) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BookCoverCard(
                                        title = book.title,
                                        author = book.author,
                                        coverUrl = book.coverUrl,
                                        colorSeed = book.id.hashCode(),
                                        modifier = Modifier.width(42.dp).onGloballyPositioned { origin = it.boundsInRoot() }
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = book.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${book.author.ifBlank { "未知作者" }} · ${book.totalChapters} 章",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = "阅读",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    val isCurrentQuery = mode == searchState.mode && trimmed == searchState.query &&
                        (mode != BookSearchMode.TITLE || author.trim() == searchState.author)
                    if (searchState.hasSearched) {
                        item(key = "catalog_status") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                                        Text(
                                            if (searchState.items.isEmpty()) "书目结果" else "书目结果 · ${searchState.items.size}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (!isCurrentQuery) {
                                            val previous = listOf(searchState.query, searchState.author)
                                                .filter(String::isNotBlank).joinToString(" · ")
                                            Text("上次提交 · $previous", style = MaterialTheme.typography.labelMedium)
                                        }
                                        val status = when {
                                            searchState.isSearching -> searchState.statusMessage.ifBlank { "正在检索书源…" }
                                            searchState.wasStopped -> "已停止搜索"
                                            searchState.errorMessage != null -> searchState.errorMessage
                                            searchState.items.isEmpty() && searchState.diagnostics.any { it.status == "ok" || it.status == "empty" } ->
                                                "已响应的书源中未找到匹配书目"
                                            searchState.items.isEmpty() -> "未提交有效查询"
                                            else -> null
                                        }
                                        status?.let {
                                            Text(
                                                it, style = MaterialTheme.typography.bodySmall,
                                                color = if (searchState.errorMessage != null) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (searchState.isSearching) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        TextButton(onClick = viewModel::stopBookSearch) { Text("停止搜索") }
                                    }
                                }
                                val diagnostics = searchState.diagnostics
                                if (diagnostics.isNotEmpty()) {
                                    val issueCount = diagnostics.count { it.status !in setOf("ok", "empty", "skipped") }
                                    TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
                                        val action = if (showDiagnostics) "收起书源状态" else "查看书源状态"
                                        Text(if (issueCount == 0) action else "$action · $issueCount 个书源未能检索")
                                    }
                                    if (showDiagnostics) {
                                        diagnostics.forEach { diagnostic ->
                                            val outcome = when (diagnostic.status) {
                                                "ok" -> "${diagnostic.count} 条返回"
                                                "empty" -> "已响应 · 0 条"
                                                "timeout" -> "请求超时"
                                                "blocked" -> "暂不可用"
                                                "unsupported" -> "规则不支持"
                                                "skipped" -> "未查询"
                                                else -> "请求失败"
                                            }
                                            Text(
                                                "${diagnostic.source} · $outcome",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        items(resultRows, key = { (key, _) -> "result:$key" }) { (key, item) ->
                            Surface(
                                onClick = {
                                    keyboard?.hide()
                                    selectedSnapshot = item
                                    selectedKey = key
                                },
                                modifier = Modifier.fillMaxWidth().testTag("search_book_result"),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                SearchBookIdentity(
                                    item, key, this@searchScene, expanded = false,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.SearchBookIdentity(
    item: DiscoveredBookItem,
    key: String,
    visibility: AnimatedVisibilityScope,
    expanded: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BookCoverCard(
            title = item.title,
            author = item.author,
            coverUrl = item.coverUrl.takeIf { !item.imported && isValidBookSearchLink(it) },
            colorSeed = key.hashCode(),
            modifier = Modifier
                .sharedElement(rememberSharedContentState("cover:$key"), visibility)
                .width(if (expanded) 92.dp else 48.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                item.title,
                modifier = Modifier.sharedBounds(rememberSharedContentState("title:$key"), visibility),
                style = if (expanded) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                item.author.ifBlank { "作者未标注" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!expanded) {
                val totalSources = item.alternateSources.size + 1
                Text(
                    listOf(item.edition, item.platform, if (totalSources > 1) "$totalSources 个来源" else "")
                        .filter(String::isNotBlank).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.SearchBookDetail(
    item: DiscoveredBookItem,
    key: String,
    visibility: AnimatedVisibilityScope,
    bottomContentPadding: Dp,
    onBack: () -> Unit,
    onSelectSource: (BookSourceOption) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding(),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp)) {
            MorphingIcon(MorphingSymbol.SEARCH_BACK, true, "返回书目结果", reducedMotion = surfaceMotionScale() < 1f)
        }
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp + bottomContentPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SearchBookIdentity(item, key, visibility, expanded = true)
            val editionDetails = listOf(
                item.edition, item.language, item.translator.takeIf(String::isNotBlank)?.let { "$it 译" }.orEmpty(),
                item.volume, item.status, item.wordCountText
            ).filter(String::isNotBlank)
            if (editionDetails.isNotEmpty()) {
                Text(editionDetails.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            }
            if (item.tags.isNotEmpty()) {
                Text("书目标签 · ${item.tags.take(8).joinToString("、")}", style = MaterialTheme.typography.bodySmall)
            }
            if (item.matchedQueryTags.isNotEmpty()) {
                Text("检索标签线索 · ${item.matchedQueryTags.joinToString("、")}", style = MaterialTheme.typography.bodySmall)
            }
            if (item.unverifiedQueryTags.isNotEmpty()) {
                Text("未找到标签线索 · ${item.unverifiedQueryTags.joinToString("、")}", style = MaterialTheme.typography.bodySmall)
            }
            if (item.summary.isNotBlank()) {
                Text(item.summary, style = MaterialTheme.typography.bodyMedium)
            }
            Text("书目来源", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            for (source in listOf(item.toSourceOption()) + item.alternateSources) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(source.platform, style = MaterialTheme.typography.titleSmall)
                        val facts = listOf(source.edition, source.status, source.lastChapter).filter(String::isNotBlank)
                        if (facts.isNotEmpty()) {
                            Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                        if (isValidBookSearchLink(source.url)) {
                            TextButton(
                                onClick = { onSelectSource(source) },
                                modifier = Modifier.testTag("search_book_source")
                            ) { Text("拟写核对请求") }
                        }
                    }
                }
            }
        }
    }
}
