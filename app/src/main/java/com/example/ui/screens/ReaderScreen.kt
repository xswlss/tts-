package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.PageTurnMode
import com.example.data.local.ReaderThemeMode
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.BookDetailAiSheet
import com.example.ui.components.ReaderActiveHighlightBar
import com.example.ui.components.ReaderKeywordSearchOverlay
import com.example.ui.components.buildHighlightedText
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.ReaderViewModel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ReaderScreen(
    bookId: String,
    initialChapter: Int? = null,
    initialParagraph: Int? = null,
    viewModel: ReaderViewModel,
    onBack: () -> Unit,
    onStartListening: (bookId: String, chapterIndex: Int, paragraphIndex: Int) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var showMenu by remember { mutableStateOf(false) }
    var showTypographyPanel by remember { mutableStateOf(false) }
    var showTocDrawer by remember { mutableStateOf(false) }
    var showDetailSheet by remember { mutableStateOf(false) }
    var showKeywordSearch by remember { mutableStateOf(false) }
    var restoredToken by remember { mutableIntStateOf(-1) }

    BackHandler(enabled = showKeywordSearch || showTocDrawer) {
        when {
            showKeywordSearch -> showKeywordSearch = false
            showTocDrawer -> showTocDrawer = false
        }
    }

    LaunchedEffect(bookId, initialChapter, initialParagraph) {
        viewModel.openBook(bookId, initialChapter, initialParagraph)
    }

    DisposableEffect(bookId) {
        onDispose {
            viewModel.onExitReader()
        }
    }

    LaunchedEffect(uiState.toastMessage) {
        uiState.toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeToast()
        }
    }

    val theme = prefs.readerThemeMode
    val bgColor = Color(theme.bgHex)
    val textColor = Color(theme.textHex)
    val subTextColor = Color(theme.secondaryTextHex)

    val listState = rememberLazyListState()

    // Horizontal mode pages (chunk paragraphs to ~520 chars per page for crisp book feel)
    val horizontalPages = remember(uiState.paragraphs, prefs.readerFontSizeSp) {
        val maxCharsPerPage = when {
            prefs.readerFontSizeSp >= 24f -> 280
            prefs.readerFontSizeSp >= 20f -> 400
            else -> 540
        }
        val pages = mutableListOf<Pair<Int, List<String>>>()
        var acc = mutableListOf<String>()
        var accChars = 0
        var startParaIdx = 0
        uiState.paragraphs.forEachIndexed { idx, para ->
            if (acc.isNotEmpty() && accChars + para.length > maxCharsPerPage) {
                pages.add(Pair(startParaIdx, acc.toList()))
                acc = mutableListOf()
                accChars = 0
                startParaIdx = idx
            }
            acc.add(para)
            accChars += para.length
        }
        if (acc.isNotEmpty()) pages.add(Pair(startParaIdx, acc.toList()))
        if (pages.isEmpty()) listOf(Pair(0, emptyList())) else pages
    }

    val pagerState = rememberPagerState(pageCount = { horizontalPages.size })

    // Restore exact saved position (exact horizontal page OR exact vertical paragraph + pixel scroll offset)
    LaunchedEffect(uiState.positionRestoreToken, prefs.readerPageTurnMode, horizontalPages.size) {
        if (uiState.paragraphs.isEmpty() || uiState.positionRestoreToken <= 0) return@LaunchedEffect
        if (prefs.readerPageTurnMode == PageTurnMode.VERTICAL_SCROLL) {
            val targetItemIdx = if (uiState.currentParagraphIndex == 0 && uiState.savedScrollOffset == 0) {
                0
            } else {
                (uiState.currentParagraphIndex + 1).coerceIn(0, uiState.paragraphs.size)
            }
            listState.scrollToItem(targetItemIdx, uiState.savedScrollOffset.coerceAtLeast(0))
        } else {
            val savedPage = uiState.currentPageIndex
            val pageByPara = horizontalPages.indexOfLast { it.first <= uiState.currentParagraphIndex }
                .coerceAtLeast(0)
            val targetPage = if (uiState.preferSavedPageIndex && savedPage in horizontalPages.indices) {
                val pageEntry = horizontalPages[savedPage]
                val paraRangeEnd = pageEntry.first + pageEntry.second.size
                if (uiState.currentParagraphIndex in pageEntry.first until paraRangeEnd || pageEntry.second.isEmpty()) {
                    savedPage
                } else {
                    pageByPara
                }
            } else {
                pageByPara
            }
            pagerState.scrollToPage(targetPage.coerceIn(0, horizontalPages.lastIndex))
        }
        restoredToken = uiState.positionRestoreToken
    }

    // Persist exact vertical scroll position (paragraph + pixel offset + estimated page)
    LaunchedEffect(listState, prefs.readerPageTurnMode, horizontalPages) {
        if (prefs.readerPageTurnMode != PageTurnMode.VERTICAL_SCROLL) return@LaunchedEffect
        snapshotFlow {
            Pair(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }.debounce(300).collect { (idx, offset) ->
            if (uiState.paragraphs.isNotEmpty() && restoredToken == uiState.positionRestoreToken) {
                val paraIdx = (idx - 1).coerceIn(0, uiState.paragraphs.lastIndex)
                val estPage = horizontalPages.indexOfLast { it.first <= paraIdx }.coerceAtLeast(0)
                viewModel.persistReadingPosition(
                    paragraphIndex = paraIdx,
                    pageIndex = estPage,
                    scrollOffset = offset
                )
            }
        }
    }

    // Persist exact horizontal page index + start paragraph
    LaunchedEffect(pagerState.currentPage, prefs.readerPageTurnMode, horizontalPages) {
        if (prefs.readerPageTurnMode == PageTurnMode.HORIZONTAL_SLIDE &&
            uiState.paragraphs.isNotEmpty() &&
            restoredToken == uiState.positionRestoreToken
        ) {
            val page = pagerState.currentPage.coerceIn(0, horizontalPages.lastIndex)
            val paraStart = horizontalPages.getOrNull(page)?.first ?: 0
            viewModel.persistReadingPosition(
                paragraphIndex = paraStart,
                pageIndex = page,
                scrollOffset = 0
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
    ) {
        // Main Reading Surface with Classic 3-Zone Tap Gesture
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(prefs.readerPageTurnMode, uiState.currentChapterIndex, horizontalPages.size) {
                    detectTapGestures { offset ->
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val xRatio = offset.x / width
                        when {
                            xRatio in 0.30f..0.70f -> {
                                showMenu = !showMenu
                                if (!showMenu) showTypographyPanel = false
                            }
                            xRatio < 0.30f -> {
                                if (showMenu) {
                                    showMenu = false
                                    showTypographyPanel = false
                                } else if (prefs.readerPageTurnMode == PageTurnMode.HORIZONTAL_SLIDE) {
                                    if (pagerState.currentPage > 0) {
                                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                                    } else {
                                        viewModel.previousChapter()
                                    }
                                } else {
                                    scope.launch {
                                        val target = (listState.firstVisibleItemIndex - 4).coerceAtLeast(0)
                                        listState.animateScrollToItem(target)
                                    }
                                }
                            }
                            else -> {
                                if (showMenu) {
                                    showMenu = false
                                    showTypographyPanel = false
                                } else if (prefs.readerPageTurnMode == PageTurnMode.HORIZONTAL_SLIDE) {
                                    if (pagerState.currentPage < horizontalPages.lastIndex) {
                                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                                    } else {
                                        viewModel.nextChapter()
                                    }
                                } else {
                                    scope.launch {
                                        val target = (listState.firstVisibleItemIndex + 4)
                                            .coerceAtMost(uiState.paragraphs.size)
                                        listState.animateScrollToItem(target)
                                    }
                                }
                            }
                        }
                    }
                }
        ) {
            if (uiState.isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = TomatoRed)
                        Spacer(Modifier.height(10.dp))
                        Text("正在加载章节正文…", color = subTextColor)
                    }
                }
            } else if (uiState.errorMessage != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = uiState.errorMessage ?: "加载失败",
                        color = textColor,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { viewModel.loadChapter(uiState.currentChapterIndex, 0) },
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                    ) {
                        Text("重新加载")
                    }
                }
            } else if (prefs.readerPageTurnMode == PageTurnMode.VERTICAL_SCROLL) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 56.dp,
                        bottom = 64.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        Text(
                            text = uiState.currentChapterTitle,
                            color = textColor,
                            fontSize = (prefs.readerFontSizeSp + 4f).sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = (prefs.readerFontSizeSp * 1.45f).sp,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }

                    itemsIndexed(uiState.paragraphs) { paraIndex, para ->
                        val display = if (prefs.readerFirstLineIndent) "\u3000\u3000$para" else para
                        val isTargetPara = uiState.activeHighlightKeyword.isNotBlank() &&
                            paraIndex == uiState.activeHighlightParagraph
                        val rendered = remember(display, uiState.activeHighlightKeyword) {
                            buildHighlightedText(display, uiState.activeHighlightKeyword)
                        }
                        Text(
                            text = rendered,
                            color = textColor,
                            fontSize = prefs.readerFontSizeSp.sp,
                            lineHeight = (prefs.readerFontSizeSp * prefs.readerLineHeightMultiplier).sp,
                            modifier = if (isTargetPara) {
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFFFD54F).copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            } else {
                                Modifier.fillMaxWidth()
                            }
                        )
                    }

                    item {
                        Spacer(Modifier.height(20.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.previousChapter() },
                                enabled = uiState.currentChapterIndex > 0,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text("上一章", color = textColor)
                            }
                            Button(
                                onClick = { viewModel.nextChapter() },
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text("下一章")
                            }
                        }
                    }
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { pageIdx ->
                    val (pageStartPara, pageParas) = horizontalPages[pageIdx]
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (pageIdx == 0) {
                            Text(
                                text = uiState.currentChapterTitle,
                                color = textColor,
                                fontSize = (prefs.readerFontSizeSp + 3f).sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                        }
                        pageParas.forEachIndexed { localIdx, para ->
                            val absoluteParaIdx = pageStartPara + localIdx
                            val display = if (prefs.readerFirstLineIndent) "\u3000\u3000$para" else para
                            val isTargetPara = uiState.activeHighlightKeyword.isNotBlank() &&
                                absoluteParaIdx == uiState.activeHighlightParagraph
                            val rendered = remember(display, uiState.activeHighlightKeyword) {
                                buildHighlightedText(display, uiState.activeHighlightKeyword)
                            }
                            Text(
                                text = rendered,
                                color = textColor,
                                fontSize = prefs.readerFontSizeSp.sp,
                                lineHeight = (prefs.readerFontSizeSp * prefs.readerLineHeightMultiplier).sp,
                                modifier = if (isTargetPara) {
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFFFFD54F).copy(alpha = 0.16f))
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                } else {
                                    Modifier.fillMaxWidth()
                                }
                            )
                        }
                    }
                }
            }

            // Subtle Reading Status Footer (Tomato style)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = uiState.currentChapterTitle,
                    color = subTextColor,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                val total = uiState.chapters.size.coerceAtLeast(uiState.book?.totalChapters ?: 1)
                Text(
                    text = if (prefs.readerPageTurnMode == PageTurnMode.HORIZONTAL_SLIDE) {
                        "${pagerState.currentPage + 1}/${horizontalPages.size}页 · ${uiState.currentChapterIndex + 1}/$total"
                    } else {
                        "第 ${uiState.currentChapterIndex + 1} / $total 章"
                    },
                    color = subTextColor,
                    fontSize = 11.sp
                )
            }
        }

        // Shared single-clock entrance driver whenever reader floating menus open
        val menuEntrance = rememberSecondaryEntranceDriver(triggerKey = showMenu, durationMs = 420)

        // Top Floating Menu
        AnimatedVisibility(
            visible = showMenu,
            enter = slideInVertically(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) { -it } +
                fadeIn(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
            exit = slideOutVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_ACCEL)) { -it } +
                fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出阅读")
                    }
                    Text(
                        text = uiState.book?.title.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            showMenu = false
                            showKeywordSearch = true
                        },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 1, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_keyword_search_button")
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = "全文关键词检索")
                    }
                    IconButton(
                        onClick = {
                            onStartListening(bookId, uiState.currentChapterIndex, uiState.currentParagraphIndex)
                        },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 2, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_top_listen_button")
                    ) {
                        Icon(Icons.Filled.Headphones, contentDescription = "快捷听书", tint = TomatoRed)
                    }
                    IconButton(
                        onClick = { viewModel.addBookmarkAtCurrent() },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 3, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_bookmark_button")
                    ) {
                        Icon(Icons.Filled.BookmarkAdd, contentDescription = "添加书签")
                    }
                    IconButton(
                        onClick = { showDetailSheet = true },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 4, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_detail_button")
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = "书籍详情与AI简评")
                    }
                }
            }
        }

        // Floating Active Keyword Match Navigator (quick prev/next across entire novel)
        val activeTotalMatches = uiState.searchResult?.matches?.size ?: 0
        AnimatedVisibility(
            visible = uiState.activeHighlightKeyword.isNotBlank() && activeTotalMatches > 0 && !showMenu && !showKeywordSearch,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
        ) {
            ReaderActiveHighlightBar(
                keyword = uiState.activeHighlightKeyword,
                currentMatchNumber = (uiState.activeMatchIndex + 1).coerceIn(1, activeTotalMatches),
                totalMatches = activeTotalMatches,
                onPrevious = { viewModel.stepSearchMatch(-1) },
                onNext = { viewModel.stepSearchMatch(1) },
                onOpenResults = { showKeywordSearch = true },
                onClear = { viewModel.clearSearchHighlight() }
            )
        }

        // Bottom Floating Menu + Optional Typography Panel
        AnimatedVisibility(
            visible = showMenu,
            enter = slideInVertically(tween(250, easing = AppMotionSpec.EMPHASIZED_DECEL)) { it } +
                fadeIn(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
            exit = slideOutVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_ACCEL)) { it } +
                fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                shadowElevation = 10.dp,
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    AnimatedVisibility(
                        visible = showTypographyPanel,
                        enter = expandVertically(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) +
                            fadeIn(tween(200)),
                        exit = shrinkVertically(tween(190, easing = AppMotionSpec.EMPHASIZED_ACCEL)) +
                            fadeOut(tween(140))
                    ) {
                        Column {
                            ReaderTypographyPanel(
                                fontSizeSp = prefs.readerFontSizeSp,
                                lineHeight = prefs.readerLineHeightMultiplier,
                                firstLineIndent = prefs.readerFirstLineIndent,
                                themeMode = prefs.readerThemeMode,
                                pageTurnMode = prefs.readerPageTurnMode,
                                onChangeFontSize = { viewModel.updateReaderTypography(fontSizeSp = it) },
                                onChangeLineHeight = { viewModel.updateReaderTypography(lineHeightMultiplier = it) },
                                onToggleIndent = { viewModel.updateReaderTypography(firstLineIndent = it) },
                                onSelectTheme = { viewModel.updateReaderTypography(themeMode = it) },
                                onSelectPageTurn = { viewModel.updateReaderTypography(pageTurnMode = it) }
                            )
                            HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                        }
                    }

                    // Chapter Progress Row
                    val totalChapters = uiState.chapters.size.coerceAtLeast(uiState.book?.totalChapters ?: 1)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { viewModel.previousChapter() },
                            enabled = uiState.currentChapterIndex > 0,
                            modifier = Modifier.menuButtonMotion(
                                progressProvider = menuEntrance,
                                index = 0,
                                enabled = uiState.currentChapterIndex > 0,
                                slideOffsetDp = 8.dp
                            )
                        ) {
                            Text("上一章")
                        }
                        Slider(
                            value = uiState.currentChapterIndex.toFloat(),
                            onValueChange = { viewModel.loadChapter(it.toInt(), 0) },
                            valueRange = 0f..(totalChapters - 1).coerceAtLeast(1).toFloat(),
                            colors = SliderDefaults.colors(thumbColor = TomatoRed, activeTrackColor = TomatoRed),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { viewModel.nextChapter() },
                            enabled = uiState.currentChapterIndex < totalChapters - 1,
                            modifier = Modifier.menuButtonMotion(
                                progressProvider = menuEntrance,
                                index = 1,
                                enabled = uiState.currentChapterIndex < totalChapters - 1,
                                slideOffsetDp = 8.dp
                            )
                        ) {
                            Text("下一章")
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    // Bottom Action Buttons + Prominent Tomato Red Listen Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        ReaderMenuActionItem(
                            icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                            label = "目录",
                            onClick = {
                                showMenu = false
                                showTocDrawer = true
                            },
                            testTag = "reader_toc_button",
                            modifier = Modifier.menuButtonMotion(menuEntrance, index = 2, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                        )
                        ReaderMenuActionItem(
                            icon = Icons.Filled.Search,
                            label = "搜全文",
                            active = uiState.activeHighlightKeyword.isNotBlank(),
                            onClick = {
                                showMenu = false
                                showKeywordSearch = true
                            },
                            testTag = "reader_bottom_search_button",
                            modifier = Modifier.menuButtonMotion(menuEntrance, index = 3, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                        )
                        ReaderMenuActionItem(
                            icon = if (theme.isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            label = if (theme.isDark) "日间" else "夜间",
                            onClick = { viewModel.toggleDayNightReaderTheme() },
                            testTag = "reader_day_night_button",
                            modifier = Modifier.menuButtonMotion(menuEntrance, index = 4, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                        )
                        ReaderMenuActionItem(
                            icon = Icons.Filled.TextFields,
                            label = "排版",
                            active = showTypographyPanel,
                            onClick = { showTypographyPanel = !showTypographyPanel },
                            testTag = "reader_typography_button",
                            modifier = Modifier.menuButtonMotion(menuEntrance, index = 5, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                        )
                        Surface(
                            onClick = {
                                onStartListening(bookId, uiState.currentChapterIndex, uiState.currentParagraphIndex)
                            },
                            shape = RoundedCornerShape(24.dp),
                            color = Color.Transparent,
                            modifier = Modifier
                                .height(48.dp)
                                .menuButtonMotion(menuEntrance, index = 6, slideOffsetDp = 12.dp, scaleFrom = 0.88f, pressedScale = 0.92f)
                                .testTag("reader_bottom_listen_cta")
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(TomatoGradientBrush)
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Filled.Headphones,
                                        contentDescription = "听书",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "听书",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Slide-out TOC & Bookmarks Drawer
        AnimatedVisibility(
            visible = showTocDrawer,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable { showTocDrawer = false }
            )
        }

        AnimatedVisibility(
            visible = showTocDrawer,
            enter = slideInHorizontally(tween(280, easing = AppMotionSpec.EMPHASIZED_DECEL)) { -it },
            exit = slideOutHorizontally(tween(220, easing = AppMotionSpec.EMPHASIZED_ACCEL)) { -it }
        ) {
            ReaderTocDrawer(
                bookTitle = uiState.book?.title.orEmpty(),
                chapters = uiState.chapters,
                bookmarks = uiState.bookmarks,
                currentChapterIndex = uiState.currentChapterIndex,
                onSelectChapter = { idx ->
                    showTocDrawer = false
                    viewModel.loadChapter(idx, 0)
                },
                onSelectBookmark = { chIdx, paraIdx ->
                    showTocDrawer = false
                    viewModel.loadChapter(chIdx, paraIdx)
                },
                onDeleteBookmark = { viewModel.deleteBookmark(it) },
                onClose = { showTocDrawer = false }
            )
        }

        // Full-Book Keyword Search Overlay
        AnimatedVisibility(
            visible = showKeywordSearch,
            enter = fadeIn() + slideInVertically { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 6 }
        ) {
            ReaderKeywordSearchOverlay(
                bookTitle = uiState.book?.title.orEmpty(),
                initialQuery = uiState.searchQuery,
                isSearching = uiState.isSearching,
                scannedChapters = uiState.searchScannedChapters,
                totalChapters = uiState.searchTotalChapters,
                result = uiState.searchResult,
                onSearch = { q -> viewModel.searchKeywordInBook(q) },
                onSelectMatch = { globalIdx ->
                    showKeywordSearch = false
                    viewModel.jumpToSearchMatch(globalIdx)
                },
                onClose = { showKeywordSearch = false }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 80.dp)
        )
    }

    if (showDetailSheet) {
        uiState.book?.let { book ->
            BookDetailAiSheet(
                book = book,
                onDismiss = { showDetailSheet = false },
                onReadNow = { showDetailSheet = false },
                onListenNow = {
                    showDetailSheet = false
                    onStartListening(bookId, uiState.currentChapterIndex, uiState.currentParagraphIndex)
                },
                onSaveAiReview = { tags, summary, warnings, rating ->
                    viewModel.updateBookAiReview(tags, summary, warnings, rating)
                }
            )
        }
    }
}

@Composable
private fun ReaderMenuActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) TomatoRed else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) TomatoRed else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ReaderTypographyPanel(
    fontSizeSp: Float,
    lineHeight: Float,
    firstLineIndent: Boolean,
    themeMode: ReaderThemeMode,
    pageTurnMode: PageTurnMode,
    onChangeFontSize: (Float) -> Unit,
    onChangeLineHeight: (Float) -> Unit,
    onToggleIndent: (Boolean) -> Unit,
    onSelectTheme: (ReaderThemeMode) -> Unit,
    onSelectPageTurn: (PageTurnMode) -> Unit
) {
    val panelEntrance = rememberSecondaryEntranceDriver(durationMs = 360)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Font size row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("字号 ${fontSizeSp.toInt()}sp", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onChangeFontSize(fontSizeSp - 1f) },
                    modifier = Modifier
                        .height(48.dp)
                        .menuButtonMotion(panelEntrance, index = 0, slideOffsetDp = 8.dp)
                ) { Text("A-") }
                OutlinedButton(
                    onClick = { onChangeFontSize(fontSizeSp + 1f) },
                    modifier = Modifier
                        .height(48.dp)
                        .menuButtonMotion(panelEntrance, index = 1, slideOffsetDp = 8.dp)
                ) { Text("A+") }
            }
        }

        // Line height & indent
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = String.format(Locale.US, "行距 %.2fx", lineHeight),
                style = MaterialTheme.typography.labelLarge
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { onChangeLineHeight(lineHeight - 0.1f) },
                    modifier = Modifier
                        .height(48.dp)
                        .menuButtonMotion(panelEntrance, index = 2, slideOffsetDp = 8.dp)
                ) { Text("紧") }
                OutlinedButton(
                    onClick = { onChangeLineHeight(lineHeight + 0.1f) },
                    modifier = Modifier
                        .height(48.dp)
                        .menuButtonMotion(panelEntrance, index = 3, slideOffsetDp = 8.dp)
                ) { Text("松") }
                Spacer(Modifier.width(4.dp))
                Text("缩进", style = MaterialTheme.typography.labelMedium)
                Switch(
                    checked = firstLineIndent,
                    onCheckedChange = onToggleIndent,
                    colors = SwitchDefaults.colors(checkedTrackColor = TomatoRed)
                )
            }
        }

        // Page turn mode
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("翻页", style = MaterialTheme.typography.labelLarge)
            PageTurnMode.entries.forEachIndexed { modeIdx, mode ->
                val selected = pageTurnMode == mode
                OutlinedButton(
                    onClick = { onSelectPageTurn(mode) },
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        contentColor = if (selected) TomatoRed else MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .menuButtonMotion(panelEntrance, index = 4 + modeIdx, slideOffsetDp = 8.dp)
                ) {
                    Text(mode.label)
                }
            }
        }

        // 5 Tomato Eye-care Themes
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ReaderThemeMode.entries.forEachIndexed { themeIdx, mode ->
                val selected = themeMode == mode
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .menuButtonMotion(panelEntrance, index = 5 + themeIdx, slideOffsetDp = 10.dp, pressedScale = 0.90f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectTheme(mode) }
                        .padding(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(mode.bgHex))
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) TomatoRed else MaterialTheme.colorScheme.outline,
                                shape = CircleShape
                            )
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = mode.displayName.take(3),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderTocDrawer(
    bookTitle: String,
    chapters: List<com.example.data.local.ChapterEntity>,
    bookmarks: List<com.example.data.local.BookmarkEntity>,
    currentChapterIndex: Int,
    onSelectChapter: (Int) -> Unit,
    onSelectBookmark: (Int, Int) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onClose: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var reverseOrder by remember { mutableStateOf(false) }
    var searchKeyword by remember { mutableStateOf("") }

    val displayedChapters = remember(chapters, reverseOrder, searchKeyword) {
        val base = if (reverseOrder) chapters.reversed() else chapters
        val q = searchKeyword.trim()
        if (q.isEmpty()) base else base.filter { it.title.contains(q, ignoreCase = true) }
    }

    val tocListState = rememberLazyListState()
    LaunchedEffect(selectedTab, reverseOrder, searchKeyword) {
        if (selectedTab == 0 && searchKeyword.isBlank()) {
            val pos = displayedChapters.indexOfFirst { it.chapterIndex == currentChapterIndex }
            if (pos >= 0) tocListState.scrollToItem((pos - 2).coerceAtLeast(0))
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 12.dp,
        modifier = Modifier
            .fillMaxHeight()
            .fillMaxWidth(0.84f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = bookTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.88f)
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭目录")
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("目录 (${chapters.size})") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("书签 (${bookmarks.size})") }
                )
            }

            if (selectedTab == 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = searchKeyword,
                        onValueChange = { searchKeyword = it },
                        placeholder = { Text("搜索章节名", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        colors = TextFieldDefaults.colors(
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { reverseOrder = !reverseOrder },
                        modifier = Modifier.pressScaleFeedback(pressedScale = 0.88f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapVert,
                            contentDescription = if (reverseOrder) "切换正序" else "切换倒序",
                            tint = TomatoRed
                        )
                    }
                }

                LazyColumn(
                    state = tocListState,
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(displayedChapters, key = { _, ch -> ch.chapterIndex }) { _, chapter ->
                        val isCurrent = chapter.chapterIndex == currentChapterIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectChapter(chapter.chapterIndex) }
                                .background(
                                    if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    else Color.Transparent
                                )
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = chapter.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) TomatoRed else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (chapter.isCached) {
                                Text(
                                    text = "已缓存",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            } else {
                if (bookmarks.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无书签，点击阅读页顶部书签图标即可收藏", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(bookmarks, key = { _, bm -> bm.id }) { _, bm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectBookmark(bm.chapterIndex, bm.paragraphIndex) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(bm.chapterTitle, style = MaterialTheme.typography.titleSmall, color = TomatoRed)
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = bm.excerpt,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "删除书签", modifier = Modifier.size(18.dp))
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }
            }
        }
    }
}
