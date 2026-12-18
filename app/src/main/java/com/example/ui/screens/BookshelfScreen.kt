package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.BookEntity
import com.example.data.network.parseAiTags
import com.example.ui.components.BookCoverCard
import com.example.ui.components.BookDetailAiSheet
import com.example.ui.components.formatWordCount
import com.example.ui.components.sourceBadgeLabel
import com.example.ui.theme.EmeraldOnline
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookshelfScreen(
    viewModel: MainViewModel,
    onOpenReader: (String) -> Unit,
    onStartListening: (String) -> Unit,
    onNavigateToMcp: () -> Unit,
    bottomContentPadding: androidx.compose.ui.unit.Dp = 0.dp
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val backgroundStatus by viewModel.backgroundStatus.collectAsStateWithLifecycle()
    val mcpState by viewModel.mcpState.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var manageMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var detailBook by remember { mutableStateOf<BookEntity?>(null) }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importLocalFiles(uris)
        }
    }

    val filteredBooks = remember(books, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) books
        else books.filter { b ->
            b.title.contains(q, ignoreCase = true) ||
                b.author.contains(q, ignoreCase = true) ||
                b.aiTagsJson.contains(q, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        // Tomato-style Header with Search, Quick Local Import, View Toggle, Batch Manage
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
                        text = "AI 自由听书",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = buildString {
                            if (books.isEmpty()) {
                                append(if (prefs.isCloudApproved) "等待外部 AI 投喂或导入本地小说" else "仅本地模式 · 导入 TXT / EPUB 即可听读")
                            } else {
                                append("共藏书 ${books.size} 本")
                            }
                            when {
                                prefs.isCloudApproved && mcpState.isLiveConnected -> append(" · 云端实时在线")
                                prefs.isCloudApproved -> append(" · 云端已授权")
                                else -> append(" · 仅本地模式")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (prefs.isCloudApproved && mcpState.isLiveConnected) EmeraldOnline else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = {
                            safLauncher.launch(
                                arrayOf(
                                    "text/plain",
                                    "application/epub+zip",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
                        shape = RoundedCornerShape(22.dp),
                        color = Color.Transparent,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("import_local_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(vertical = 6.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(TomatoGradientBrush)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "导入本地",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = stringResource(R.string.import_local),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = {
                            if (prefs.isCloudApproved) viewModel.triggerQuickSync()
                            else onNavigateToMcp()
                        },
                        modifier = Modifier.testTag("quick_sync_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudSync,
                            contentDescription = "同步云端书架",
                            tint = if (prefs.isCloudApproved && mcpState.isLiveConnected) EmeraldOnline else MaterialTheme.colorScheme.onBackground
                        )
                    }

                    IconButton(
                        onClick = { viewModel.toggleBookshelfGridMode() },
                        modifier = Modifier.testTag("toggle_view_mode_button")
                    ) {
                        Icon(
                            imageVector = if (prefs.bookshelfGridMode) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                            contentDescription = "切换宫格或列表视图",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    IconButton(
                        onClick = {
                            manageMode = !manageMode
                            if (!manageMode) selectedIds = emptySet()
                        },
                        modifier = Modifier.testTag("batch_manage_button")
                    ) {
                        Icon(
                            imageVector = if (manageMode) Icons.Filled.Close else Icons.Filled.SelectAll,
                            contentDescription = if (manageMode) "退出批量管理" else "批量管理书架",
                            tint = if (manageMode) TomatoRed else MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Search Pill
            TextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.search_bookshelf_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "清除搜索",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bookshelf_search_input")
            )
        }

        // Background offline cache / AI client-fallback download banner
        AnimatedVisibility(visible = backgroundStatus != null) {
            backgroundStatus?.let { msg ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = TomatoRed
                        )
                    }
                }
            }
        }

        // Streaming import progress banner
        AnimatedVisibility(visible = importProgress != null) {
            importProgress?.let { prog ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "正在导入：${prog.fileName}",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${prog.status}（已识别 ${prog.chaptersParsed} 章）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = TomatoRed
                        )
                    }
                }
            }
        }

        // Batch Manage Action Bar
        AnimatedVisibility(visible = manageMode) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "已选择 ${selectedIds.size} 本",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                selectedIds = if (selectedIds.size == filteredBooks.size) emptySet()
                                else filteredBooks.map { it.id }.toSet()
                            }
                        ) {
                            Text(if (selectedIds.size == filteredBooks.size) "取消全选" else "全选")
                        }
                        Button(
                            onClick = {
                                viewModel.deleteBooks(selectedIds.toList())
                                selectedIds = emptySet()
                                manageMode = false
                            },
                            enabled = selectedIds.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("移出书架")
                        }
                    }
                }
            }
        }

        // Quick 1-tap Resume / Listen strip for the most recent book
        val recentBook = filteredBooks.firstOrNull()
        AnimatedVisibility(visible = !manageMode && searchQuery.isBlank() && recentBook != null) {
            recentBook?.let { topBook ->
                Card(
                    onClick = { onOpenReader(topBook.id) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("bookshelf_quick_resume_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "最近在看 · ${topBook.title}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "第 ${topBook.currentChapterIndex + 1} 章 · 已读 ${topBook.progressPercent}%（点卡片续读）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            onClick = { onStartListening(topBook.id) },
                            shape = RoundedCornerShape(20.dp),
                            color = Color.Transparent,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("quick_resume_listen_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(vertical = 6.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(TomatoGradientBrush)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Filled.Headphones,
                                        contentDescription = "一键听书",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "一键听书",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filteredBooks.isEmpty()) {
            EmptyBookshelfView(
                isSearchResult = searchQuery.isNotBlank(),
                onImportClick = {
                    safLauncher.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream", "*/*"))
                },
                onConnectMcpClick = onNavigateToMcp,
                bottomPadding = bottomContentPadding
            )
        } else if (prefs.bookshelfGridMode) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = 16.dp + bottomContentPadding
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filteredBooks, key = { it.id }) { book ->
                    val isSelected = selectedIds.contains(book.id)
                    BookshelfGridItem(
                        book = book,
                        manageMode = manageMode,
                        isSelected = isSelected,
                        onClick = {
                            if (manageMode) {
                                selectedIds = if (isSelected) selectedIds - book.id else selectedIds + book.id
                            } else {
                                onOpenReader(book.id)
                            }
                        },
                        onLongClick = {
                            if (!manageMode) {
                                manageMode = true
                                selectedIds = setOf(book.id)
                            }
                        },
                        onQuickListen = { onStartListening(book.id) },
                        onOpenDetail = { detailBook = book }
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = 16.dp + bottomContentPadding
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filteredBooks, key = { it.id }) { book ->
                    val isSelected = selectedIds.contains(book.id)
                    BookshelfListItem(
                        book = book,
                        manageMode = manageMode,
                        isSelected = isSelected,
                        onClick = {
                            if (manageMode) {
                                selectedIds = if (isSelected) selectedIds - book.id else selectedIds + book.id
                            } else {
                                onOpenReader(book.id)
                            }
                        },
                        onLongClick = {
                            if (!manageMode) {
                                manageMode = true
                                selectedIds = setOf(book.id)
                            }
                        },
                        onQuickListen = { onStartListening(book.id) },
                        onOpenDetail = { detailBook = book }
                    )
                }
            }
        }
    }

    detailBook?.let { selected ->
        val latestBook = books.firstOrNull { it.id == selected.id } ?: selected
        BookDetailAiSheet(
            book = latestBook,
            onDismiss = { detailBook = null },
            onReadNow = {
                detailBook = null
                onOpenReader(latestBook.id)
            },
            onListenNow = {
                detailBook = null
                onStartListening(latestBook.id)
            },
            onDownloadOffline = if (!latestBook.isLocal && prefs.isCloudApproved) {
                {
                    detailBook = null
                    viewModel.downloadBookOffline(latestBook.id)
                }
            } else {
                null
            },
            onSaveAiReview = { tags, summary, warnings, rating ->
                viewModel.updateBookAiReview(latestBook.id, tags, summary, warnings, rating)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookshelfGridItem(
    book: BookEntity,
    manageMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickListen: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val hasAi = book.aiReviewSummary.isNotBlank() || book.aiTagsJson.length > 4

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("book_grid_item_${book.id}")
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = book.coverColorSeed,
                wordCount = book.totalWordCount,
                sourceBadge = sourceBadgeLabel(book.sourceType),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isSelected) Modifier.border(2.5.dp, TomatoRed, RoundedCornerShape(8.dp))
                        else Modifier
                    )
            )
            if (manageMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    contentDescription = if (isSelected) "已选中" else "未选中",
                    tint = if (isSelected) TomatoRed else Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(22.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                )
            } else if (hasAi) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = TomatoRed,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "AI 简评",
                            tint = Color.White,
                            modifier = Modifier.size(10.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text("AI", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }
            }
            if (!manageMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onQuickListen)
                        .testTag("grid_quick_listen_${book.id}"),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Box(
                        modifier = Modifier
                            .padding(6.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Headphones,
                            contentDescription = "快速听书 ${book.title}",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "已读 ${book.progressPercent}% · 第${book.currentChapterIndex + 1}章",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!manageMode) {
                IconButton(
                    onClick = onOpenDetail,
                    modifier = Modifier.testTag("book_detail_btn_${book.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "查看书籍详情与 AI 简评",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookshelfListItem(
    book: BookEntity,
    manageMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickListen: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val aiTags = remember(book.aiTagsJson) { parseAiTags(book.aiTagsJson) }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (manageMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onClick() }
                )
            }
            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = book.coverColorSeed,
                sourceBadge = sourceBadgeLabel(book.sourceType),
                modifier = Modifier.width(64.dp)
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
                        val wc = formatWordCount(book.totalWordCount)
                        if (wc.isNotEmpty()) append(" · $wc")
                        append(" · 共${book.totalChapters}章")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "已读 ${book.progressPercent}% · 第 ${book.currentChapterIndex + 1} 章",
                    style = MaterialTheme.typography.labelMedium,
                    color = TomatoRed
                )
                if (aiTags.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        aiTags.take(3).forEach { tag ->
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
                }
            }
            if (!manageMode) {
                IconButton(
                    onClick = onQuickListen,
                    modifier = Modifier.testTag("list_quick_listen_${book.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Headphones,
                        contentDescription = "直接听书",
                        tint = TomatoRed
                    )
                }
                IconButton(onClick = onOpenDetail) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "查看书籍详情与 AI 排雷",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyBookshelfView(
    isSearchResult: Boolean,
    onImportClick: () -> Unit,
    onConnectMcpClick: () -> Unit,
    bottomPadding: androidx.compose.ui.unit.Dp
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .padding(bottom = bottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_discover_banner_1797532587112),
            contentDescription = "空书架插画",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(155.dp)
                .clip(RoundedCornerShape(16.dp))
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text = if (isSearchResult) "没有匹配的书架藏书" else "书架空空如也，开启自由听读吧",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isSearchResult) "试试更换书名、作者或 AI 标签关键词"
            else "本软件不内置搜书，请前往「MCP 互联」接入外部 AI（Cursor / Claude 等），让 AI 检索下载链接或直传正文自动加入书架；也支持导入手机本地 TXT / EPUB。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!isSearchResult) {
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onImportClick,
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("empty_import_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("导入本地小说")
                }
                OutlinedButton(
                    onClick = onConnectMcpClick,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("连接外部 AI 找书")
                }
            }
        }
    }
}
