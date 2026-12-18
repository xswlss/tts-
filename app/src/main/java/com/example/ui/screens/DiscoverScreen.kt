package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.network.DiscoverBookItem
import com.example.ui.components.BookCoverCard
import com.example.ui.components.formatWordCount
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlin.math.abs

private val WordCountFilters = listOf(
    Pair("全部字数", 0L),
    Pair("30万字以上", 300_000L),
    Pair("100万字以上", 1_000_000L),
    Pair("200万字以上", 2_000_000L)
)

private val CategoryTags = listOf("全部", "玄幻", "都市", "科幻", "悬疑", "历史", "言情", "服务端本地")

@Composable
fun DiscoverScreen(
    viewModel: MainViewModel,
    onOpenSourceManager: () -> Unit,
    onNavigateToMcp: () -> Unit,
    bottomContentPadding: Dp = 0.dp
) {
    val discoverState by viewModel.discoverState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val shelfBooks by viewModel.books.collectAsStateWithLifecycle()
    val sources by viewModel.sources.collectAsStateWithLifecycle()

    val shelfIds = shelfBooks.map { it.id }.toSet()

    LaunchedEffect(prefs.mcpServerUrl) {
        viewModel.ensureInitialDiscoverLoaded()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        // Header + Search + Source Manager Entry
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "书城 · 混合书源",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = if (prefs.mcpServerUrl.isNotBlank()) {
                            "已关联 MCP 书源服务端 · 本地书源 ${sources.count { it.enabled }} 个"
                        } else {
                            "支持连接 mcp-server 或本地 CSS 规则书源"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedButton(
                    onClick = onOpenSourceManager,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("open_source_manager_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        tint = TomatoRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.source_manage), color = TomatoRed)
                }
            }

            Spacer(Modifier.height(10.dp))

            // Full-Source Search Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextField(
                    value = discoverState.query,
                    onValueChange = { viewModel.updateDiscoverQuery(it) },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.search_discover_hint),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.loadDiscoverBooks() }),
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("discover_search_input")
                )
                Button(
                    onClick = { viewModel.loadDiscoverBooks() },
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("discover_search_submit")
                ) {
                    Text("搜索")
                }
            }

            Spacer(Modifier.height(10.dp))

            // Minimum Word Count Filter Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WordCountFilters.forEach { (label, minW) ->
                    val selected = discoverState.minWords == minW
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.updateDiscoverFilter(minWords = minW) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = TomatoRed
                        )
                    )
                }
            }

            // Category / Tag Filter Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CategoryTags.forEach { tag ->
                    val target = if (tag == "全部") "" else tag
                    val selected = discoverState.selectedTag == target
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.updateDiscoverFilter(tag = target) },
                        label = { Text(tag) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = TomatoRed,
                            selectedLabelColor = Color.White
                        )
                    )
                }
            }
        }

        // Content List
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 16.dp + bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // Featured Tomato Banner
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(132.dp)
                        .clip(RoundedCornerShape(14.dp))
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_discover_banner_1797532587112),
                        contentDescription = "混合书源书城横幅",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color(0xCC1A1C1E),
                                        Color(0x66FA4B2A),
                                        Color.Transparent
                                    )
                                )
                            )
                            .padding(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.align(Alignment.CenterStart),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "开放混合书源 · 自由探索",
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "聚合 mcp-server 私有书库与自定义 CSS 在线书源，阅读时自动预缓存后 5 章",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.9f),
                                maxLines = 2
                            )
                        }
                    }
                }
            }

            if (discoverState.isLoading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = TomatoRed)
                    }
                }
            } else if (discoverState.books.isEmpty()) {
                item {
                    UnconnectedGuideCard(
                        hasServerUrl = prefs.mcpServerUrl.isNotBlank(),
                        errorMessage = discoverState.errorMessage,
                        onNavigateToMcp = onNavigateToMcp,
                        onOpenSourceManager = onOpenSourceManager
                    )
                }
            } else {
                items(discoverState.books, key = { it.id }) { book ->
                    DiscoverBookCard(
                        book = book,
                        isInShelf = shelfIds.contains(book.id),
                        isAdding = discoverState.addingBookIds.contains(book.id),
                        onAddClick = { viewModel.addDiscoverBookToShelf(book) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoverBookCard(
    book: DiscoverBookItem,
    isInShelf: Boolean,
    isAdding: Boolean,
    onAddClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = abs(book.title.hashCode()),
                wordCount = book.wordCount,
                sourceBadge = book.sourceName.take(4),
                modifier = Modifier.width(74.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append(book.author)
                        append(" · ")
                        append(book.category)
                        val wc = formatWordCount(book.wordCount)
                        if (wc.isNotEmpty()) append(" · $wc")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = book.description.ifBlank { "来自「${book.sourceName}」书源，加入书架后可立即阅读与听书。" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        book.aiTags.take(2).forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TomatoRed,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onAddClick,
                        enabled = !isInShelf && !isAdding,
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isInShelf) MaterialTheme.colorScheme.surfaceVariant else TomatoRed,
                            contentColor = if (isInShelf) MaterialTheme.colorScheme.onSurfaceVariant else Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(48.dp)
                    ) {
                        if (isAdding) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = if (isInShelf) Icons.Filled.Check else Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (isInShelf) "已在书架" else "加入书架")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnconnectedGuideCard(
    hasServerUrl: Boolean,
    errorMessage: String?,
    onNavigateToMcp: () -> Unit,
    onOpenSourceManager: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (hasServerUrl) Icons.Filled.CloudOff else Icons.Filled.Hub,
                    contentDescription = null,
                    tint = TomatoRed,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (hasServerUrl) "暂未检索到在线书籍" else "连接 MCP 混合书源服务端",
                    style = MaterialTheme.typography.titleMedium
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = errorMessage ?: "配置并连接配套的 mcp-server 后，此处将实时展示您的服务端本地书库榜单及在线书源全源检索结果；您也可以直接进入「书源管理」导入 CSS 书源 JSON 进行本机抓取。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onNavigateToMcp,
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("前往配置 MCP")
                }
                OutlinedButton(
                    onClick = onOpenSourceManager,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("导入本地书源")
                }
            }
        }
    }
}
