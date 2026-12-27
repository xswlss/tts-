package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.outlined.DeleteOutline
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.BookCoverCard
import com.example.ui.components.BookDetailAiSheet
import com.example.ui.components.PushDownRefreshLayout
import com.example.ui.components.formatWordCount
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberPushDownRefreshState
import com.example.ui.components.sourceBadgeLabel
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookshelfScreen(
    viewModel: MainViewModel,
    onOpenReader: (book: BookEntity, originBoundsInRoot: Rect?, showCoverBadges: Boolean) -> Unit,
    onStartListening: (String) -> Unit,
    onQuickSynthAudio: ((bookId: String, chapterIndex: Int) -> Unit)? = null,
    onNavigateToMcp: () -> Unit,
    onOpenAgentChat: () -> Unit = {},
    hiddenBookId: String? = null,
    isTransitionBusy: Boolean = false,
    onReportCoverBounds: (bookId: String, boundsInRoot: Rect) -> Unit = { _, _ -> },
    onClearCoverBounds: (bookId: String, lastBounds: Rect?) -> Unit = { _, _ -> },
    bottomContentPadding: androidx.compose.ui.unit.Dp = 0.dp,
    manageMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onManageModeChange: (Boolean) -> Unit = {},
    onSelectedIdsChange: (Set<String>) -> Unit = {},
    onVisibleBookIdsChange: (List<String>) -> Unit = {}
) {
    val books by viewModel.displayedBooks.collectAsStateWithLifecycle()
    val sortLockState by viewModel.sortLockState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val backgroundStatus by viewModel.backgroundStatus.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var detailBook by remember { mutableStateOf<BookEntity?>(null) }

    val refreshState = rememberPushDownRefreshState()
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val emptyScrollState = rememberScrollState()
    val interactionBlocked = isTransitionBusy || refreshState.isInteractionBusy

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

    LaunchedEffect(filteredBooks) {
        val visibleIds = filteredBooks.map { it.id }
        onVisibleBookIdsChange(visibleIds)
        if (selectedIds.isNotEmpty()) {
            val validSet = visibleIds.toSet()
            val pruned = selectedIds.filterTo(mutableSetOf()) { it in validSet }
            if (pruned.size != selectedIds.size) {
                onSelectedIdsChange(pruned)
            }
        }
    }

    val exitManageMode = {
        if (manageMode) {
            onSelectedIdsChange(emptySet())
            onManageModeChange(false)
        }
    }
    val blankAreaInteraction = remember { MutableInteractionSource() }
    val contentTopPadding by animateDpAsState(
        targetValue = if (manageMode) 14.dp else 6.dp,
        animationSpec = tween(220),
        label = "bookshelf_pure_top_padding"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .clickable(
                enabled = manageMode,
                interactionSource = blankAreaInteraction,
                indication = null,
                onClick = exitManageMode
            )
    ) {
        // Pure multi-select mode: smoothly collapse top toolbar & search bar to maximize book view
        AnimatedVisibility(
            visible = !manageMode,
            enter = expandVertically(
                animationSpec = tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL),
                expandFrom = Alignment.Top
            ) + fadeIn(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
            exit = shrinkVertically(
                animationSpec = tween(210, easing = AppMotionSpec.EMPHASIZED_ACCEL),
                shrinkTowards = Alignment.Top
            ) + fadeOut(tween(130))
        ) {
            // Balanced Top Toolbar: Left = Import Local, Right = AI / List-Grid / Batch Select
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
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
                        .pressScaleFeedback(pressedScale = 0.94f)
                        .testTag("import_local_button")
                ) {
                    Box(
                        modifier = Modifier
                            .padding(vertical = 5.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(TomatoGradientBrush)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "导入本地",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.import_local),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = onOpenAgentChat,
                        modifier = Modifier
                            .pressScaleFeedback(pressedScale = 0.88f)
                            .testTag("open_agent_chat_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "找书猫娘 AI 对话",
                            tint = TomatoRed,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    IconButton(
                        onClick = { viewModel.toggleBookshelfGridMode() },
                        modifier = Modifier
                            .pressScaleFeedback(pressedScale = 0.88f)
                            .testTag("toggle_view_mode_button")
                    ) {
                        AnimatedContent(
                            targetState = prefs.bookshelfGridMode,
                            transitionSpec = {
                                (scaleIn(initialScale = 0.72f, animationSpec = tween(160)) + fadeIn(tween(140))) togetherWith
                                    (scaleOut(targetScale = 0.72f, animationSpec = tween(120)) + fadeOut(tween(120)))
                            },
                            label = "bookshelf_view_icon"
                        ) { gridMode ->
                            Icon(
                                imageVector = if (gridMode) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                                contentDescription = "切换宫格或列表视图",
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            onSelectedIdsChange(emptySet())
                            onManageModeChange(true)
                        },
                        modifier = Modifier
                            .pressScaleFeedback(pressedScale = 0.88f)
                            .testTag("batch_manage_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SelectAll,
                            contentDescription = "批量管理书架",
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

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
        }

        // Background offline cache / AI client-fallback download banner
        AnimatedVisibility(visible = backgroundStatus != null && !manageMode) {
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
        AnimatedVisibility(visible = importProgress != null && !manageMode) {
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

        // Compact sort-lock desensitization chip (only visible when rapid book switching is detected)
        AnimatedVisibility(visible = sortLockState.isLocked && !manageMode) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("sort_desensitize_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "排序已暂锁 · ${sortLockState.remainingSeconds}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        onClick = { viewModel.releaseSortLockNow() },
                        shape = RoundedCornerShape(8.dp),
                        color = TomatoRed.copy(alpha = 0.14f),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("release_sort_lock_button")
                    ) {
                        Text(
                            text = "立即恢复",
                            style = MaterialTheme.typography.labelSmall,
                            color = TomatoRed,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        PushDownRefreshLayout(
            state = refreshState,
            isAtTop = {
                when {
                    filteredBooks.isEmpty() -> emptyScrollState.value == 0
                    prefs.bookshelfGridMode ->
                        gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
                    else ->
                        listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                }
            },
            onRefresh = { viewModel.syncBookshelfForPullRefresh() },
            onRefreshFinished = { message ->
                if (!message.isNullOrBlank()) {
                    viewModel.showMessage(message)
                }
            },
            enabled = !manageMode && !isTransitionBusy,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (filteredBooks.isEmpty()) {
                EmptyBookshelfView(
                    isSearchResult = searchQuery.isNotBlank(),
                    onImportClick = {
                        safLauncher.launch(arrayOf("text/plain", "application/epub+zip", "application/octet-stream", "*/*"))
                    },
                    onConnectMcpClick = onNavigateToMcp,
                    bottomPadding = bottomContentPadding,
                    scrollState = emptyScrollState
                )
            } else {
                AnimatedContent(
                    targetState = prefs.bookshelfGridMode,
                    transitionSpec = {
                        (fadeIn(tween(220)) + scaleIn(initialScale = 0.97f, animationSpec = tween(220))) togetherWith
                            (fadeOut(tween(150)) + scaleOut(targetScale = 0.98f, animationSpec = tween(150)))
                    },
                    label = "bookshelf_layout_mode"
                ) { isGrid ->
                    val haptic = LocalHapticFeedback.current
                    val density = LocalDensity.current
                    val gapTolerancePx = with(density) { 18.dp.toPx() }
                    val edgeZonePx = with(density) { 64.dp.toPx() }
                    val maxAutoScrollPxPerFrame = with(density) { 22.dp.toPx() }

                    val itemRootBounds = remember(isGrid) { mutableMapOf<String, Rect>() }
                    var containerCoords by remember(isGrid) { mutableStateOf<LayoutCoordinates?>(null) }

                    val latestManageMode by rememberUpdatedState(manageMode)
                    val latestSelectedIds by rememberUpdatedState(selectedIds)
                    val latestFilteredBooks by rememberUpdatedState(filteredBooks)
                    val latestInteractionBlocked by rememberUpdatedState(interactionBlocked)
                    val latestOnManageModeChange by rememberUpdatedState(onManageModeChange)
                    val latestOnSelectedIdsChange by rememberUpdatedState(onSelectedIdsChange)

                    var isDragSelecting by remember(isGrid) { mutableStateOf(false) }
                    var dragPointerLocalPos by remember(isGrid) { mutableStateOf(Offset.Zero) }
                    var autoScrollSpeedPx by remember(isGrid) { mutableFloatStateOf(0f) }
                    var dragAnchorIndex by remember(isGrid) { mutableIntStateOf(-1) }
                    var dragLastEndIndex by remember(isGrid) { mutableIntStateOf(-1) }
                    var dragBaseSelection by remember(isGrid) { mutableStateOf<Set<String>>(emptySet()) }
                    var dragSelectTarget by remember(isGrid) { mutableStateOf(true) }

                    fun hitTestBookIndex(localPos: Offset, allowMargin: Boolean): Int? {
                        val coords = containerCoords?.takeIf { it.isAttached } ?: return null
                        val rootPos = coords.localToRoot(localPos)
                        val list = latestFilteredBooks
                        if (list.isEmpty()) return null
                        for (i in list.indices) {
                            val rect = itemRootBounds[list[i].id] ?: continue
                            if (rect.contains(rootPos)) return i
                        }
                        if (!allowMargin) return null
                        var bestIdx: Int? = null
                        var bestDistSq = gapTolerancePx * gapTolerancePx
                        for (i in list.indices) {
                            val rect = itemRootBounds[list[i].id] ?: continue
                            val dx = when {
                                rootPos.x < rect.left -> rect.left - rootPos.x
                                rootPos.x > rect.right -> rootPos.x - rect.right
                                else -> 0f
                            }
                            val dy = when {
                                rootPos.y < rect.top -> rect.top - rootPos.y
                                rootPos.y > rect.bottom -> rootPos.y - rect.bottom
                                else -> 0f
                            }
                            val distSq = dx * dx + dy * dy
                            if (distSq <= bestDistSq) {
                                bestDistSq = distSq
                                bestIdx = i
                            }
                        }
                        return bestIdx
                    }

                    fun applyDragRange(
                        anchorIdx: Int,
                        endIdx: Int,
                        baseSel: Set<String>,
                        selectMode: Boolean
                    ) {
                        val list = latestFilteredBooks
                        if (list.isEmpty() || anchorIdx < 0) return
                        val safeAnchor = anchorIdx.coerceIn(0, list.lastIndex)
                        val safeEnd = endIdx.coerceIn(0, list.lastIndex)
                        val lo = minOf(safeAnchor, safeEnd)
                        val hi = maxOf(safeAnchor, safeEnd)
                        val rangeIds = buildSet(hi - lo + 1) {
                            for (i in lo..hi) add(list[i].id)
                        }
                        val next = if (selectMode) baseSel + rangeIds else baseSel - rangeIds
                        latestOnSelectedIdsChange(next)
                    }

                    // Continuous edge auto-scroll during long-press slide selection
                    LaunchedEffect(isDragSelecting, isGrid) {
                        if (!isDragSelecting) return@LaunchedEffect
                        while (isDragSelecting) {
                            val speed = autoScrollSpeedPx
                            if (speed != 0f) {
                                val scrolled = if (isGrid) gridState.scrollBy(speed) else listState.scrollBy(speed)
                                if (scrolled != 0f) {
                                    val hitIdx = hitTestBookIndex(dragPointerLocalPos, allowMargin = true)
                                    if (hitIdx != null && hitIdx != dragLastEndIndex) {
                                        dragLastEndIndex = hitIdx
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        applyDragRange(dragAnchorIndex, hitIdx, dragBaseSelection, dragSelectTarget)
                                    }
                                }
                            }
                            delay(16L)
                        }
                    }

                    val dragSelectModifier = Modifier
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) containerCoords = coords
                        }
                        .pointerInput(isGrid) {
                            val touchSlop = viewConfiguration.touchSlop
                            val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                            awaitEachGesture {
                                val down = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial
                                )
                                if (latestInteractionBlocked) return@awaitEachGesture
                                val startHitIdx = hitTestBookIndex(down.position, allowMargin = false)
                                    ?: return@awaitEachGesture

                                val pointerId = down.id
                                var currentPos = down.position
                                val earlyCancel = withTimeoutOrNull(longPressTimeout) {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == pointerId }
                                            ?: return@withTimeoutOrNull true
                                        if (!change.pressed) return@withTimeoutOrNull true
                                        if ((change.position - down.position).getDistance() > touchSlop) {
                                            return@withTimeoutOrNull true
                                        }
                                        currentPos = change.position
                                    }
                                }
                                // Only engage drag-select when finger stayed pressed & stationary for longPressTimeout
                                if (earlyCancel != null) return@awaitEachGesture

                                val booksSnapshot = latestFilteredBooks
                                val anchorIdx = hitTestBookIndex(currentPos, allowMargin = true)
                                    ?: startHitIdx.takeIf { it in booksSnapshot.indices }
                                    ?: return@awaitEachGesture
                                val anchorBook = booksSnapshot.getOrNull(anchorIdx) ?: return@awaitEachGesture

                                val alreadyInManage = latestManageMode
                                val baseSel = if (alreadyInManage) latestSelectedIds else emptySet()
                                val selectMode = if (alreadyInManage) !baseSel.contains(anchorBook.id) else true

                                if (!alreadyInManage) {
                                    latestOnManageModeChange(true)
                                }
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)

                                dragAnchorIndex = anchorIdx
                                dragLastEndIndex = anchorIdx
                                dragBaseSelection = baseSel
                                dragSelectTarget = selectMode
                                dragPointerLocalPos = currentPos
                                isDragSelecting = true
                                applyDragRange(anchorIdx, anchorIdx, baseSel, selectMode)

                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                        change.consume()
                                        if (!change.pressed) break

                                        currentPos = change.position
                                        dragPointerLocalPos = currentPos

                                        val viewportH = size.height.toFloat()
                                        autoScrollSpeedPx = when {
                                            viewportH <= 0f -> 0f
                                            currentPos.y < edgeZonePx -> {
                                                val factor = ((edgeZonePx - currentPos.y) / edgeZonePx).coerceIn(0f, 1f)
                                                -maxAutoScrollPxPerFrame * factor
                                            }
                                            currentPos.y > viewportH - edgeZonePx -> {
                                                val factor = ((currentPos.y - (viewportH - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
                                                maxAutoScrollPxPerFrame * factor
                                            }
                                            else -> 0f
                                        }

                                        val hitIdx = hitTestBookIndex(currentPos, allowMargin = true)
                                        if (hitIdx != null && hitIdx != dragLastEndIndex) {
                                            dragLastEndIndex = hitIdx
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            applyDragRange(anchorIdx, hitIdx, baseSel, selectMode)
                                        }
                                    }
                                } finally {
                                    autoScrollSpeedPx = 0f
                                    isDragSelecting = false
                                }
                            }
                        }

                    if (isGrid) {
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(3),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = contentTopPadding,
                                bottom = 16.dp + bottomContentPadding
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .then(dragSelectModifier)
                                .clickable(
                                    enabled = manageMode,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = exitManageMode
                                )
                        ) {
                            items(filteredBooks, key = { it.id }) { book ->
                                val isSelected = selectedIds.contains(book.id)
                                var itemCoverBounds by remember(book.id) { mutableStateOf<Rect?>(null) }
                                DisposableEffect(book.id) {
                                    onDispose {
                                        itemRootBounds.remove(book.id)
                                        onClearCoverBounds(book.id, itemCoverBounds)
                                    }
                                }
                                BookshelfGridItem(
                                    book = book,
                                    manageMode = manageMode,
                                    isSelected = isSelected,
                                    isHiddenForTransition = hiddenBookId == book.id,
                                    interactionBlocked = interactionBlocked,
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = tween(220),
                                            placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            fadeOutSpec = tween(180)
                                        )
                                        .onGloballyPositioned { coords ->
                                            if (coords.isAttached) {
                                                itemRootBounds[book.id] = coords.boundsInRoot()
                                            }
                                        },
                                    onCoverBoundsChanged = { rect ->
                                        itemCoverBounds = rect
                                        onReportCoverBounds(book.id, rect)
                                    },
                                    onClick = {
                                        if (manageMode) {
                                            onSelectedIdsChange(
                                                if (isSelected) selectedIds - book.id else selectedIds + book.id
                                            )
                                        } else if (!interactionBlocked) {
                                            viewModel.recordBookSwitch(book.id)
                                            onOpenReader(book, itemCoverBounds, true)
                                        }
                                    },
                                    onQuickListen = {
                                        if (!interactionBlocked) {
                                            viewModel.recordBookSwitch(book.id)
                                            onStartListening(book.id)
                                        }
                                    },
                                    onOpenDetail = {
                                        if (!interactionBlocked) detailBook = book
                                    }
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = contentTopPadding,
                                bottom = 16.dp + bottomContentPadding
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .then(dragSelectModifier)
                                .clickable(
                                    enabled = manageMode,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = exitManageMode
                                )
                        ) {
                            items(filteredBooks, key = { it.id }) { book ->
                                val isSelected = selectedIds.contains(book.id)
                                var itemCoverBounds by remember(book.id) { mutableStateOf<Rect?>(null) }
                                DisposableEffect(book.id) {
                                    onDispose {
                                        itemRootBounds.remove(book.id)
                                        onClearCoverBounds(book.id, itemCoverBounds)
                                    }
                                }
                                BookshelfListItem(
                                    book = book,
                                    manageMode = manageMode,
                                    isSelected = isSelected,
                                    isHiddenForTransition = hiddenBookId == book.id,
                                    interactionBlocked = interactionBlocked,
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = tween(220),
                                            placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            fadeOutSpec = tween(180)
                                        )
                                        .onGloballyPositioned { coords ->
                                            if (coords.isAttached) {
                                                itemRootBounds[book.id] = coords.boundsInRoot()
                                            }
                                        },
                                    onCoverBoundsChanged = { rect ->
                                        itemCoverBounds = rect
                                        onReportCoverBounds(book.id, rect)
                                    },
                                    onClick = {
                                        if (manageMode) {
                                            onSelectedIdsChange(
                                                if (isSelected) selectedIds - book.id else selectedIds + book.id
                                            )
                                        } else if (!interactionBlocked) {
                                            viewModel.recordBookSwitch(book.id)
                                            onOpenReader(book, itemCoverBounds, false)
                                        }
                                    },
                                    onQuickListen = {
                                        if (!interactionBlocked) {
                                            viewModel.recordBookSwitch(book.id)
                                            onStartListening(book.id)
                                        }
                                    },
                                    onOpenDetail = {
                                        if (!interactionBlocked) detailBook = book
                                    }
                                )
                            }
                        }
                    }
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
                if (!interactionBlocked) {
                    viewModel.recordBookSwitch(latestBook.id)
                    onOpenReader(latestBook, null, prefs.bookshelfGridMode)
                }
            },
            onListenNow = {
                detailBook = null
                viewModel.recordBookSwitch(latestBook.id)
                onStartListening(latestBook.id)
            },
            onQuickSynthAudio = if ((!latestBook.isLocal || latestBook.audioChaptersCount > 0) && !latestBook.id.startsWith("builtin_") && onQuickSynthAudio != null) {
                {
                    detailBook = null
                    onQuickSynthAudio(latestBook.id, latestBook.currentChapterIndex)
                }
            } else {
                null
            },
            onDownloadOffline = if ((!latestBook.isLocal || latestBook.audioChaptersCount > 0) && prefs.isCloudApproved) {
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

@Composable
private fun BookshelfGridItem(
    book: BookEntity,
    manageMode: Boolean,
    isSelected: Boolean,
    isHiddenForTransition: Boolean,
    interactionBlocked: Boolean,
    modifier: Modifier = Modifier,
    onCoverBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onQuickListen: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val hasAi = book.aiReviewSummary.isNotBlank() || book.aiTagsJson.length > 4
    val overlayBadgeAlpha by animateFloatAsState(
        targetValue = if (isHiddenForTransition) 0f else 1f,
        animationSpec = tween(durationMillis = if (isHiddenForTransition) 90 else 180),
        label = "shelf_overlay_badge_alpha"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pressScaleFeedback(enabled = !interactionBlocked, pressedScale = 0.96f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag("book_grid_item_${book.id}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    onCoverBoundsChanged(coords.boundsInRoot())
                }
        ) {
            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = book.coverColorSeed,
                wordCount = book.totalWordCount,
                sourceBadge = sourceBadgeLabel(book.sourceType),
                showWordCountBadge = false,
                showSourceBadge = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        // Keep exact layout footprint while opened/animating so the grid never reflows
                        alpha = if (isHiddenForTransition) 0f else 1f
                    }
                    .then(
                        if (isSelected) Modifier.border(2.5.dp, TomatoRed, RoundedCornerShape(8.dp))
                        else Modifier
                    )
            )
            if (manageMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(24.dp)
                        .graphicsLayer { alpha = overlayBadgeAlpha }
                        .background(
                            color = if (isSelected) Color.White else Color.Black.copy(alpha = 0.42f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "已选中" else "未选中",
                        tint = if (isSelected) TomatoRed else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else if (hasAi) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = TomatoRed,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .graphicsLayer { alpha = overlayBadgeAlpha }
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
                        .graphicsLayer { alpha = overlayBadgeAlpha }
                        .clickable(enabled = !isHiddenForTransition, onClick = onQuickListen)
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
                    text = "${book.progressPercent}% · 第${book.currentChapterIndex + 1}章",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!manageMode) {
                IconButton(
                    onClick = onOpenDetail,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("book_detail_btn_${book.id}")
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

@Composable
private fun BookshelfListItem(
    book: BookEntity,
    manageMode: Boolean,
    isSelected: Boolean,
    isHiddenForTransition: Boolean,
    interactionBlocked: Boolean,
    modifier: Modifier = Modifier,
    onCoverBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onQuickListen: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val aiTags = remember(book.aiTagsJson) { parseAiTags(book.aiTagsJson) }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .pressScaleFeedback(enabled = !interactionBlocked, pressedScale = 0.98f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(visible = manageMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = null,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
            BookCoverCard(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                colorSeed = book.coverColorSeed,
                sourceBadge = sourceBadgeLabel(book.sourceType),
                modifier = Modifier
                    .width(64.dp)
                    .onGloballyPositioned { coords ->
                        onCoverBoundsChanged(coords.boundsInRoot())
                    }
                    .graphicsLayer {
                        // Keep exact layout footprint while opened/animating
                        alpha = if (isHiddenForTransition) 0f else 1f
                    }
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
    bottomPadding: androidx.compose.ui.unit.Dp,
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState()
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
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
            text = if (isSearchResult) "没找到匹配书籍" else "书架还是空的",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isSearchResult) "换个关键词试试"
            else "导入本地小说，或让 AI 帮你全网找书",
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
                    Text("连接 MewCP 书阁")
                }
            }
        }
    }
}

/**
 * Pure-mode bottom multi-select bar that slides up from the bottom to cover the home NavigationBar.
 * Shows only the exit button, selection count, select-all toggle, and batch remove action.
 */
@Composable
fun BookshelfManageBottomBar(
    visible: Boolean,
    selectedCount: Int,
    allSelected: Boolean,
    onExit: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = tween(250, easing = AppMotionSpec.EMPHASIZED_DECEL),
            initialOffsetY = { it }
        ) + fadeIn(tween(180, easing = AppMotionSpec.EMPHASIZED_DECEL)),
        exit = slideOutVertically(
            animationSpec = tween(200, easing = AppMotionSpec.EMPHASIZED_ACCEL),
            targetOffsetY = { it }
        ) + fadeOut(tween(140)),
        modifier = modifier.fillMaxWidth()
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 14.dp,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            border = BorderStroke(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .testTag("bookshelf_manage_bottom_bar")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .heightIn(min = 80.dp)
                    .padding(horizontal = 10.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onExit,
                    modifier = Modifier
                        .pressScaleFeedback(pressedScale = 0.88f)
                        .testTag("batch_exit_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "退出多选",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Spacer(Modifier.width(2.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (selectedCount > 0) "已选 $selectedCount 本" else "点选书籍",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "长按滑动连选 · 点空白退出",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }

                TextButton(
                    onClick = onToggleSelectAll,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScaleFeedback(pressedScale = 0.94f)
                        .testTag("batch_select_all_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DoneAll,
                        contentDescription = null,
                        tint = if (allSelected) TomatoRed else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        color = if (allSelected) TomatoRed else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(Modifier.width(6.dp))

                Button(
                    onClick = onDeleteSelected,
                    enabled = selectedCount > 0,
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = TomatoRed,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .pressScaleFeedback(enabled = selectedCount > 0, pressedScale = 0.94f)
                        .testTag("batch_delete_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "移出书架",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
