package com.example.ui.screens

import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.FolderOff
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
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.BookEntity
import com.example.data.local.BookGroupEntity
import com.example.data.network.parseAiTags
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.BookCoverCard
import com.example.ui.components.BookDetailAiSheet
import com.example.ui.components.BookGroupCoverArt
import com.example.ui.components.BookGroupManageSheet
import com.example.ui.components.BookGroupMoveSheet
import com.example.ui.components.BookGroupTransitionConfig
import com.example.ui.components.BookGroupTransitionOverlay
import com.example.ui.components.CreateOrRenameGroupDialog
import com.example.ui.components.PushDownRefreshLayout
import com.example.ui.components.evaluateGroupGlassFrame
import com.example.ui.components.formatWordCount
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberBookGroupTransitionController
import com.example.ui.components.rememberPushDownRefreshState
import com.example.ui.components.sourceBadgeLabel
import com.example.ui.theme.MewcpCatEarBlush
import com.example.ui.theme.MewcpDarkShelfBackgroundBrush
import com.example.ui.theme.MewcpHazeBlue
import com.example.ui.theme.MewcpHazeBlueLight
import com.example.ui.theme.MewcpHazeTintDark
import com.example.ui.theme.MewcpHazeTintLight
import com.example.ui.theme.MewcpLightShelfBackgroundBrush
import com.example.ui.theme.MewcpSageGreen
import com.example.ui.theme.MewcpSageGreenLight
import com.example.ui.theme.MewcpSageTintDark
import com.example.ui.theme.MewcpSageTintLight
import com.example.ui.theme.MewcpSoftWarmCardGradientDark
import com.example.ui.theme.MewcpSoftWarmCardGradientLight
import com.example.ui.theme.MewcpWarmCaramelGradientBrush
import com.example.ui.theme.MewcpWarmWood
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.BookshelfShelfItem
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
    onVisibleBookIdsChange: (List<String>) -> Unit = {},
    moveGroupTrigger: Int = 0,
    createGroupTrigger: Int = 0
) {
    val books by viewModel.displayedBooks.collectAsStateWithLifecycle()
    val shelfItems by viewModel.shelfItems.collectAsStateWithLifecycle()
    val sortLockState by viewModel.sortLockState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val backgroundStatus by viewModel.backgroundStatus.collectAsStateWithLifecycle()

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue
    val hazeTint = if (isDark) MewcpHazeTintDark else MewcpHazeTintLight
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var searchQuery by remember { mutableStateOf("") }
    var detailBook by remember { mutableStateOf<BookEntity?>(null) }

    // Floating Acrylic Group Panel state (independent from root pure multi-select bar)
    val groupTransitionController = rememberBookGroupTransitionController()
    var panelManageMode by remember { mutableStateOf(false) }
    var panelSelectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var containerBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
    val groupCardBoundsRegistry = remember { mutableMapOf<String, Rect>() }
    val row1TargetSlotRects = remember { mutableStateMapOf<Int, Rect>() }

    var showMoveToGroupSheet by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var createGroupWithSelectedBooks by remember { mutableStateOf(false) }
    var activeGroupTargetFromPanel by remember { mutableStateOf(false) }
    var managingGroupItem by remember { mutableStateOf<BookshelfShelfItem.GroupItem?>(null) }
    var renamingGroup by remember { mutableStateOf<BookGroupEntity?>(null) }

    val allGroupItems = remember(shelfItems) {
        shelfItems.filterIsInstance<BookshelfShelfItem.GroupItem>()
    }
    val groupNameById = remember(allGroupItems) {
        allGroupItems.associate { it.group.id to it.group.name }
    }
    val activeGroupItem = remember(allGroupItems, groupTransitionController.activeGroupId) {
        groupTransitionController.activeGroupId?.let { id ->
            allGroupItems.firstOrNull { it.group.id == id }
        }
    }

    // Respond to bottom pure multi-select bar actions triggered from MainActivity
    LaunchedEffect(moveGroupTrigger) {
        if (moveGroupTrigger > 0 && selectedIds.isNotEmpty()) {
            activeGroupTargetFromPanel = false
            showMoveToGroupSheet = true
        }
    }
    LaunchedEffect(createGroupTrigger) {
        if (createGroupTrigger > 0 && selectedIds.isNotEmpty()) {
            activeGroupTargetFromPanel = false
            createGroupWithSelectedBooks = true
            showCreateGroupDialog = true
        }
    }

    // Reset overlay cleanly if the opened group is dissolved externally
    LaunchedEffect(groupTransitionController.activeGroupId, activeGroupItem) {
        if (groupTransitionController.activeGroupId != null && activeGroupItem == null) {
            groupTransitionController.resetImmediately()
            panelManageMode = false
            panelSelectedIds = emptySet()
            row1TargetSlotRects.clear()
        }
    }

    fun requestCloseFloatingGroup() {
        val id = groupTransitionController.activeGroupId ?: return
        panelManageMode = false
        panelSelectedIds = emptySet()
        groupTransitionController.closeGroup(
            latestCardBoundsInRoot = groupCardBoundsRegistry[id],
            onClosed = { row1TargetSlotRects.clear() }
        )
    }

    // System back button inside floating acrylic group: exit panel multi-select first, then play close animation
    BackHandler(enabled = groupTransitionController.isVisible) {
        if (panelManageMode) {
            panelManageMode = false
            panelSelectedIds = emptySet()
        } else {
            requestCloseFloatingGroup()
        }
    }

    val refreshState = rememberPushDownRefreshState()
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val emptyScrollState = rememberScrollState()
    val interactionBlocked = isTransitionBusy || refreshState.isInteractionBusy || groupTransitionController.isAnimating

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importLocalFiles(uris)
        }
    }

    val trimmedQuery = searchQuery.trim()
    val filteredSearchBooks = remember(books, trimmedQuery, groupNameById) {
        if (trimmedQuery.isEmpty()) emptyList()
        else books.filter { b ->
            val groupName = b.groupId?.let { groupNameById[it] }.orEmpty()
            b.title.contains(trimmedQuery, ignoreCase = true) ||
                b.author.contains(trimmedQuery, ignoreCase = true) ||
                b.aiTagsJson.contains(trimmedQuery, ignoreCase = true) ||
                groupName.contains(trimmedQuery, ignoreCase = true)
        }
    }

    // Books selectable on root shelf (ungrouped single books or search results)
    val selectableRootBooks = remember(trimmedQuery, filteredSearchBooks, shelfItems) {
        if (trimmedQuery.isNotEmpty()) filteredSearchBooks
        else shelfItems.filterIsInstance<BookshelfShelfItem.SingleBookItem>().map { it.book }
    }

    LaunchedEffect(selectableRootBooks) {
        val visibleIds = selectableRootBooks.map { it.id }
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
        targetValue = if (manageMode) 14.dp else 8.dp,
        animationSpec = tween(220),
        label = "bookshelf_pure_top_padding"
    )

    val isRootEmpty = remember(trimmedQuery, filteredSearchBooks, shelfItems) {
        if (trimmedQuery.isNotEmpty()) filteredSearchBooks.isEmpty() else shelfItems.isEmpty()
    }

    // Compute floating acrylic panel rect centered with generous visible Level-3 backdrop margins
    val panelOpenRectInContainer = remember(containerBoundsInRoot, density, bottomContentPadding) {
        val bounds = containerBoundsInRoot
        val w = bounds?.width?.takeIf { it > 100f } ?: with(density) { 360.dp.toPx() }
        val h = bounds?.height?.takeIf { it > 200f } ?: with(density) { 720.dp.toPx() }
        val hMargin = with(density) { 16.dp.toPx() }
        val topMargin = with(density) { 86.dp.toPx() }
        val bottomMargin = with(density) { (78.dp + bottomContentPadding).toPx() }
        val panelW = (w - hMargin * 2f).coerceAtLeast(220f)
        val availH = (h - topMargin - bottomMargin).coerceAtLeast(260f)
        val panelH = (availH * 0.86f).coerceIn(280f, availH)
        val panelTop = topMargin + (availH - panelH) * 0.38f
        Rect(
            left = hMargin,
            top = panelTop,
            right = hMargin + panelW,
            bottom = panelTop + panelH
        )
    }

    val backdropVisual = if (groupTransitionController.isVisible) {
        val rawOrigin = groupTransitionController.originCardRect
        val root = containerBoundsInRoot
        val localOrigin = if (rawOrigin != null && root != null && rawOrigin.width > 10f) {
            Rect(rawOrigin.left - root.left, rawOrigin.top - root.top, rawOrigin.right - root.left, rawOrigin.bottom - root.top)
        } else {
            panelOpenRectInContainer
        }
        evaluateGroupGlassFrame(
            phase = groupTransitionController.phase,
            u = groupTransitionController.progressAnim.value,
            groupCardRect = localOrigin,
            panelOpenRect = panelOpenRectInContainer
        )
    } else {
        null
    }

    val supportsBackdropBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                containerBoundsInRoot = coords.boundsInRoot()
            }
    ) {
        // ==================== LAYER 3: Root Bookshelf (Blurs & dims behind floating acrylic group) ====================
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(if (isDark) MewcpDarkShelfBackgroundBrush else MewcpLightShelfBackgroundBrush)
                .then(
                    if (backdropVisual != null) {
                        Modifier
                            .graphicsLayer {
                                scaleX = backdropVisual.backdropScale
                                scaleY = backdropVisual.backdropScale
                            }
                            .then(
                                if (supportsBackdropBlur && backdropVisual.backdropBlurDp > 0.25f) {
                                    Modifier.blur(backdropVisual.backdropBlurDp.dp, BlurredEdgeTreatment.Rectangle)
                                } else {
                                    Modifier
                                }
                            )
                    } else {
                        Modifier
                    }
                )
                .statusBarsPadding()
                .clickable(
                    enabled = manageMode && !groupTransitionController.isVisible,
                    interactionSource = blankAreaInteraction,
                    indication = null,
                    onClick = exitManageMode
                )
        ) {
            // Pure multi-select mode smoothly collapses top toolbar & search bar to maximize book view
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
                                    .background(MewcpWarmCaramelGradientBrush)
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
                                    modifier = Modifier.size(23.dp)
                                )
                            }

                            IconButton(
                                onClick = {
                                    activeGroupTargetFromPanel = false
                                    createGroupWithSelectedBooks = false
                                    showCreateGroupDialog = true
                                },
                                modifier = Modifier
                                    .pressScaleFeedback(pressedScale = 0.88f)
                                    .testTag("toolbar_new_group_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CreateNewFolder,
                                    contentDescription = "新建书架分组",
                                    tint = sageAccent,
                                    modifier = Modifier.size(23.dp)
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
                                        modifier = Modifier.size(23.dp)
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
                                    modifier = Modifier.size(23.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))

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
                                tint = hazeAccent,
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
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.92f),
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 0.8.dp,
                                color = hazeAccent.copy(alpha = if (isDark) 0.28f else 0.22f),
                                shape = RoundedCornerShape(24.dp)
                            )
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

            // Compact sort-lock desensitization chip
            AnimatedVisibility(visible = sortLockState.isLocked && !manageMode) {
                Surface(
                    color = hazeTint.copy(alpha = 0.80f),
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
                            color = MewcpWarmWood.copy(alpha = 0.14f),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("release_sort_lock_button")
                        ) {
                            Text(
                                text = "立即恢复",
                                style = MaterialTheme.typography.labelSmall,
                                color = MewcpWarmWood,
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
                        isRootEmpty -> emptyScrollState.value == 0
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
                enabled = !manageMode && !isTransitionBusy && !groupTransitionController.isVisible,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (isRootEmpty) {
                    EmptyBookshelfView(
                        isSearchResult = trimmedQuery.isNotEmpty(),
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
                        // Long-press drag-to-select (strictly targeting single books; group cards keep their own long-press menu)
                        val itemRootBounds = remember(isGrid) { mutableMapOf<String, Rect>() }
                        var containerCoords by remember(isGrid) { mutableStateOf<LayoutCoordinates?>(null) }
                        val edgeZonePx = with(density) { 72.dp.toPx() }
                        val maxAutoScrollPxPerFrame = with(density) { 18.dp.toPx() }
                        val gapTolerancePx = with(density) { 14.dp.toPx() }

                        val latestSelectableBooks by rememberUpdatedState(selectableRootBooks)
                        val latestManageMode by rememberUpdatedState(manageMode)
                        val latestSelectedIds by rememberUpdatedState(selectedIds)
                        val latestInteractionBlocked by rememberUpdatedState(interactionBlocked || groupTransitionController.isVisible)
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
                            val list = latestSelectableBooks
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
                            val list = latestSelectableBooks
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
                                    if (earlyCancel != null) return@awaitEachGesture

                                    val booksSnapshot = latestSelectableBooks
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
                                        enabled = manageMode && !groupTransitionController.isVisible,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = exitManageMode
                                    )
                            ) {
                                if (trimmedQuery.isNotEmpty()) {
                                    items(filteredSearchBooks, key = { it.id }) { book ->
                                        val isSelected = selectedIds.contains(book.id)
                                        val groupLabel = book.groupId?.let { groupNameById[it] }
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
                                            groupBadgeName = groupLabel,
                                            modifier = Modifier
                                                .animateItem(
                                                    fadeInSpec = tween(220),
                                                    placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                    fadeOutSpec = tween(180)
                                                )
                                                .onGloballyPositioned { coords ->
                                                    if (coords.isAttached) itemRootBounds[book.id] = coords.boundsInRoot()
                                                },
                                            onCoverBoundsChanged = { rect ->
                                                itemCoverBounds = rect
                                                onReportCoverBounds(book.id, rect)
                                            },
                                            onClick = {
                                                if (manageMode) {
                                                    onSelectedIdsChange(if (isSelected) selectedIds - book.id else selectedIds + book.id)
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
                                } else {
                                    items(shelfItems, key = { it.stableKey }) { entry ->
                                        when (entry) {
                                            is BookshelfShelfItem.GroupItem -> {
                                                BookshelfGroupGridItem(
                                                    groupItem = entry,
                                                    manageMode = manageMode,
                                                    hasSelectedBooks = selectedIds.isNotEmpty(),
                                                    isHiddenForTransition = groupTransitionController.hiddenShelfGroupId == entry.group.id,
                                                    interactionBlocked = interactionBlocked,
                                                    modifier = Modifier.animateItem(
                                                        fadeInSpec = tween(220),
                                                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                        fadeOutSpec = tween(180)
                                                    ),
                                                    onCoverBoundsChanged = { rect ->
                                                        groupCardBoundsRegistry[entry.group.id] = rect
                                                    },
                                                    onClick = {
                                                        if (manageMode) {
                                                            if (selectedIds.isNotEmpty()) {
                                                                viewModel.moveBooksToGroup(
                                                                    selectedIds.toList(),
                                                                    entry.group.id,
                                                                    entry.group.name
                                                                )
                                                                onSelectedIdsChange(emptySet())
                                                                onManageModeChange(false)
                                                            } else {
                                                                viewModel.showMessage("请先勾选要移动的书籍")
                                                            }
                                                        } else if (!interactionBlocked) {
                                                            row1TargetSlotRects.clear()
                                                            groupTransitionController.openGroup(
                                                                groupId = entry.group.id,
                                                                cardBoundsInRoot = groupCardBoundsRegistry[entry.group.id]
                                                            )
                                                        }
                                                    },
                                                    onLongClick = {
                                                        if (!manageMode && !interactionBlocked) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            managingGroupItem = entry
                                                        }
                                                    }
                                                )
                                            }

                                            is BookshelfShelfItem.SingleBookItem -> {
                                                val book = entry.book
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
                                                            if (coords.isAttached) itemRootBounds[book.id] = coords.boundsInRoot()
                                                        },
                                                    onCoverBoundsChanged = { rect ->
                                                        itemCoverBounds = rect
                                                        onReportCoverBounds(book.id, rect)
                                                    },
                                                    onClick = {
                                                        if (manageMode) {
                                                            onSelectedIdsChange(if (isSelected) selectedIds - book.id else selectedIds + book.id)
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
                                    }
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
                                        enabled = manageMode && !groupTransitionController.isVisible,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = exitManageMode
                                    )
                            ) {
                                if (trimmedQuery.isNotEmpty()) {
                                    items(filteredSearchBooks, key = { it.id }) { book ->
                                        val isSelected = selectedIds.contains(book.id)
                                        val groupLabel = book.groupId?.let { groupNameById[it] }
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
                                            groupBadgeName = groupLabel,
                                            modifier = Modifier
                                                .animateItem(
                                                    fadeInSpec = tween(220),
                                                    placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                    fadeOutSpec = tween(180)
                                                )
                                                .onGloballyPositioned { coords ->
                                                    if (coords.isAttached) itemRootBounds[book.id] = coords.boundsInRoot()
                                                },
                                            onCoverBoundsChanged = { rect ->
                                                itemCoverBounds = rect
                                                onReportCoverBounds(book.id, rect)
                                            },
                                            onClick = {
                                                if (manageMode) {
                                                    onSelectedIdsChange(if (isSelected) selectedIds - book.id else selectedIds + book.id)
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
                                } else {
                                    items(shelfItems, key = { it.stableKey }) { entry ->
                                        when (entry) {
                                            is BookshelfShelfItem.GroupItem -> {
                                                BookshelfGroupListItem(
                                                    groupItem = entry,
                                                    manageMode = manageMode,
                                                    hasSelectedBooks = selectedIds.isNotEmpty(),
                                                    isHiddenForTransition = groupTransitionController.hiddenShelfGroupId == entry.group.id,
                                                    interactionBlocked = interactionBlocked,
                                                    modifier = Modifier.animateItem(
                                                        fadeInSpec = tween(220),
                                                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                        fadeOutSpec = tween(180)
                                                    ),
                                                    onCoverBoundsChanged = { rect ->
                                                        groupCardBoundsRegistry[entry.group.id] = rect
                                                    },
                                                    onClick = {
                                                        if (manageMode) {
                                                            if (selectedIds.isNotEmpty()) {
                                                                viewModel.moveBooksToGroup(
                                                                    selectedIds.toList(),
                                                                    entry.group.id,
                                                                    entry.group.name
                                                                )
                                                                onSelectedIdsChange(emptySet())
                                                                onManageModeChange(false)
                                                            } else {
                                                                viewModel.showMessage("请先勾选要移动的书籍")
                                                            }
                                                        } else if (!interactionBlocked) {
                                                            row1TargetSlotRects.clear()
                                                            groupTransitionController.openGroup(
                                                                groupId = entry.group.id,
                                                                cardBoundsInRoot = groupCardBoundsRegistry[entry.group.id]
                                                            )
                                                        }
                                                    },
                                                    onLongClick = {
                                                        if (!manageMode && !interactionBlocked) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            managingGroupItem = entry
                                                        }
                                                    },
                                                    onMoreClick = {
                                                        if (!interactionBlocked) managingGroupItem = entry
                                                    }
                                                )
                                            }

                                            is BookshelfShelfItem.SingleBookItem -> {
                                                val book = entry.book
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
                                                            if (coords.isAttached) itemRootBounds[book.id] = coords.boundsInRoot()
                                                        },
                                                    onCoverBoundsChanged = { rect ->
                                                        itemCoverBounds = rect
                                                        onReportCoverBounds(book.id, rect)
                                                    },
                                                    onClick = {
                                                        if (manageMode) {
                                                            onSelectedIdsChange(if (isSelected) selectedIds - book.id else selectedIds + book.id)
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
                }
            }
        }

        // ==================== LAYER 2 & 1: Floating Acrylic Group Overlay + 3D Hero Books ====================
        activeGroupItem?.let { groupItem ->
            BookGroupTransitionOverlay(
                controller = groupTransitionController,
                recentBooks = groupItem.recentCovers,
                containerBoundsInRoot = containerBoundsInRoot,
                panelOpenRectInContainer = panelOpenRectInContainer,
                row1TargetSlotRectsInContainer = row1TargetSlotRects,
                onBackdropTapClose = { requestCloseFloatingGroup() }
            ) { contentAlpha, row2Alpha, row2OffsetYDp, row2RotX, hideHeroBooksInGrid ->
                FloatingAcrylicGroupContent(
                    groupItem = groupItem,
                    manageMode = panelManageMode,
                    selectedIds = panelSelectedIds,
                    hiddenBookId = hiddenBookId,
                    interactionBlocked = isTransitionBusy || groupTransitionController.isAnimating,
                    contentAlpha = contentAlpha,
                    row2Alpha = row2Alpha,
                    row2OffsetYDp = row2OffsetYDp,
                    row2RotX = row2RotX,
                    hideHeroBooksInGrid = hideHeroBooksInGrid,
                    containerBoundsInRoot = containerBoundsInRoot,
                    onReportRow1SlotRect = { idx, localRect ->
                        row1TargetSlotRects[idx] = localRect
                    },
                    onReportCoverBounds = onReportCoverBounds,
                    onClearCoverBounds = onClearCoverBounds,
                    onToggleManageMode = {
                        panelManageMode = !panelManageMode
                        if (!panelManageMode) panelSelectedIds = emptySet()
                    },
                    onToggleSelectAll = {
                        val allSel = groupItem.books.isNotEmpty() && groupItem.books.all { it.id in panelSelectedIds }
                        panelSelectedIds = if (allSel) emptySet() else groupItem.books.map { it.id }.toSet()
                    },
                    onOpenMoveSheet = {
                        activeGroupTargetFromPanel = true
                        showMoveToGroupSheet = true
                    },
                    onCreateGroupWithSelected = {
                        activeGroupTargetFromPanel = true
                        createGroupWithSelectedBooks = true
                        showCreateGroupDialog = true
                    },
                    onUngroupSelected = {
                        if (panelSelectedIds.isNotEmpty()) {
                            viewModel.moveBooksToGroup(panelSelectedIds.toList(), null)
                            panelSelectedIds = emptySet()
                            panelManageMode = false
                        }
                    },
                    onDeleteSelected = {
                        if (panelSelectedIds.isNotEmpty()) {
                            viewModel.deleteBooks(panelSelectedIds.toList())
                            panelSelectedIds = emptySet()
                            panelManageMode = false
                        }
                    },
                    onOpenGroupMenu = { managingGroupItem = groupItem },
                    onClosePanel = { requestCloseFloatingGroup() },
                    onBookClick = { book, coverBounds ->
                        if (panelManageMode) {
                            panelSelectedIds = if (book.id in panelSelectedIds) panelSelectedIds - book.id else panelSelectedIds + book.id
                        } else if (!isTransitionBusy && !groupTransitionController.isAnimating) {
                            viewModel.recordBookSwitch(book.id)
                            onOpenReader(book, coverBounds, true)
                        }
                    },
                    onBookLongClick = { book ->
                        if (!panelManageMode && !isTransitionBusy && !groupTransitionController.isAnimating) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            panelManageMode = true
                            panelSelectedIds = setOf(book.id)
                        }
                    },
                    onQuickListen = { book ->
                        if (!isTransitionBusy && !groupTransitionController.isAnimating) {
                            viewModel.recordBookSwitch(book.id)
                            onStartListening(book.id)
                        }
                    },
                    onOpenDetail = { book ->
                        if (!isTransitionBusy && !groupTransitionController.isAnimating) {
                            detailBook = book
                        }
                    }
                )
            }
        }
    }

    // Active selection source (either floating acrylic group panel or root pure multi-select bar)
    val effectiveSelectedIds = if (activeGroupTargetFromPanel) panelSelectedIds else selectedIds
    val effectiveSelectedHasGroup = remember(effectiveSelectedIds, books) {
        effectiveSelectedIds.any { id -> books.firstOrNull { it.id == id }?.groupId != null }
    }
    fun clearActiveSelection() {
        if (activeGroupTargetFromPanel) {
            panelSelectedIds = emptySet()
            panelManageMode = false
        } else {
            onSelectedIdsChange(emptySet())
            onManageModeChange(false)
        }
    }

    if (showMoveToGroupSheet) {
        BookGroupMoveSheet(
            selectedCount = effectiveSelectedIds.size,
            groups = allGroupItems,
            canRemoveFromGroup = (activeGroupTargetFromPanel && activeGroupItem != null) || effectiveSelectedHasGroup,
            currentGroupId = if (activeGroupTargetFromPanel) activeGroupItem?.group?.id else null,
            onDismiss = { showMoveToGroupSheet = false },
            onCreateNewGroupClick = {
                showMoveToGroupSheet = false
                createGroupWithSelectedBooks = true
                showCreateGroupDialog = true
            },
            onSelectGroup = { targetGroup ->
                showMoveToGroupSheet = false
                viewModel.moveBooksToGroup(effectiveSelectedIds.toList(), targetGroup.id, targetGroup.name)
                clearActiveSelection()
            },
            onRemoveFromGroup = {
                showMoveToGroupSheet = false
                viewModel.moveBooksToGroup(effectiveSelectedIds.toList(), null)
                clearActiveSelection()
            }
        )
    }

    if (showCreateGroupDialog) {
        val booksToMove = if (createGroupWithSelectedBooks) effectiveSelectedIds.toList() else emptyList()
        CreateOrRenameGroupDialog(
            isRename = false,
            initialName = "",
            selectedBookCount = booksToMove.size,
            onDismiss = { showCreateGroupDialog = false },
            onConfirm = { newName ->
                showCreateGroupDialog = false
                viewModel.createBookGroupAndMove(newName, booksToMove)
                if (booksToMove.isNotEmpty()) {
                    clearActiveSelection()
                }
            }
        )
    }

    managingGroupItem?.let { target ->
        BookGroupManageSheet(
            groupItem = target,
            onDismiss = { managingGroupItem = null },
            onOpenGroup = {
                managingGroupItem = null
                if (groupTransitionController.activeGroupId != target.group.id) {
                    row1TargetSlotRects.clear()
                    groupTransitionController.openGroup(
                        groupId = target.group.id,
                        cardBoundsInRoot = groupCardBoundsRegistry[target.group.id]
                    )
                }
            },
            onRenameClick = {
                managingGroupItem = null
                renamingGroup = target.group
            },
            onDissolveClick = {
                managingGroupItem = null
                if (groupTransitionController.activeGroupId == target.group.id) {
                    groupTransitionController.resetImmediately()
                    row1TargetSlotRects.clear()
                }
                viewModel.dissolveBookGroup(target.group.id, target.group.name)
            }
        )
    }

    renamingGroup?.let { group ->
        CreateOrRenameGroupDialog(
            isRename = true,
            initialName = group.name,
            onDismiss = { renamingGroup = null },
            onConfirm = { updatedName ->
                renamingGroup = null
                viewModel.renameBookGroup(group.id, updatedName)
            }
        )
    }

    detailBook?.let { selected ->
        val latestBook = books.firstOrNull { it.id == selected.id } ?: selected
        BookDetailAiSheet(
            book = latestBook,
            onDismiss = { detailBook = null },
            onReadNow = {
                detailBook = null
                if (!isTransitionBusy && !groupTransitionController.isAnimating) {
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
private fun FloatingAcrylicGroupContent(
    groupItem: BookshelfShelfItem.GroupItem,
    manageMode: Boolean,
    selectedIds: Set<String>,
    hiddenBookId: String?,
    interactionBlocked: Boolean,
    contentAlpha: Float,
    row2Alpha: Float,
    row2OffsetYDp: Float,
    row2RotX: Float,
    hideHeroBooksInGrid: Boolean,
    containerBoundsInRoot: Rect?,
    onReportRow1SlotRect: (Int, Rect) -> Unit,
    onReportCoverBounds: (String, Rect) -> Unit,
    onClearCoverBounds: (String, Rect?) -> Unit,
    onToggleManageMode: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onOpenMoveSheet: () -> Unit,
    onCreateGroupWithSelected: () -> Unit,
    onUngroupSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onOpenGroupMenu: () -> Unit,
    onClosePanel: () -> Unit,
    onBookClick: (BookEntity, Rect?) -> Unit,
    onBookLongClick: (BookEntity) -> Unit,
    onQuickListen: (BookEntity) -> Unit,
    onOpenDetail: (BookEntity) -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue
    val density = LocalDensity.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp, bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .graphicsLayer {
                    alpha = contentAlpha
                    translationY = (1f - contentAlpha) * 8.dp.toPx()
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = groupItem.group.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(sageAccent)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "共 ${groupItem.books.size} 本 · 按最近阅读排序",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleManageMode,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("group_panel_batch_button")
                ) {
                    Icon(
                        imageVector = if (manageMode) Icons.Filled.Close else Icons.Filled.SelectAll,
                        contentDescription = if (manageMode) "退出批量管理" else "批量管理分组",
                        tint = if (manageMode) sageAccent else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onOpenGroupMenu,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("group_panel_more_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "分组设置",
                        tint = hazeAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onClosePanel,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("group_panel_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭分组",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        HorizontalDivider(
            color = hazeAccent.copy(alpha = 0.22f),
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .graphicsLayer { alpha = contentAlpha }
        )

        AnimatedVisibility(visible = manageMode && !hideHeroBooksInGrid) {
            PanelBatchActionBar(
                selectedCount = selectedIds.size,
                allSelected = groupItem.books.isNotEmpty() && groupItem.books.all { it.id in selectedIds },
                onToggleSelectAll = onToggleSelectAll,
                onMoveGroupClick = onOpenMoveSheet,
                onCreateGroupClick = onCreateGroupWithSelected,
                onUngroupClick = onUngroupSelected,
                onDeleteClick = onDeleteSelected,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        if (groupItem.books.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = contentAlpha }
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "「${groupItem.group.name}」还是空的",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "点外部暗区回到书架，长按任意书即可移入",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onClosePanel,
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood)
                    ) {
                        Text("回到主书架挑书", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(groupItem.books, key = { _, b -> b.id }) { idx, book ->
                    val isHeroSlot = idx < 3
                    val isSelected = book.id in selectedIds
                    var itemCoverBounds by remember(book.id) { mutableStateOf<Rect?>(null) }
                    DisposableEffect(book.id) {
                        onDispose { onClearCoverBounds(book.id, itemCoverBounds) }
                    }
                    BookshelfGridItem(
                        book = book,
                        manageMode = manageMode,
                        isSelected = isSelected,
                        isHiddenForTransition = (hiddenBookId == book.id) || (hideHeroBooksInGrid && isHeroSlot),
                        interactionBlocked = interactionBlocked,
                        captionAlphaOverride = if (isHeroSlot) contentAlpha else 1f,
                        enableCombinedLongClick = true,
                        modifier = Modifier.graphicsLayer {
                            if (!isHeroSlot) {
                                cameraDistance = BookGroupTransitionConfig.CAMERA_DISTANCE_MULTIPLIER * density.density
                                alpha = row2Alpha
                                translationY = row2OffsetYDp.dp.toPx()
                                rotationX = row2RotX
                            }
                        },
                        onCoverBoundsChanged = { rect ->
                            itemCoverBounds = rect
                            onReportCoverBounds(book.id, rect)
                            if (isHeroSlot) {
                                val root = containerBoundsInRoot
                                if (root != null) {
                                    onReportRow1SlotRect(
                                        idx,
                                        Rect(
                                            left = rect.left - root.left,
                                            top = rect.top - root.top,
                                            right = rect.right - root.left,
                                            bottom = rect.bottom - root.top
                                        )
                                    )
                                }
                            }
                        },
                        onClick = { onBookClick(book, itemCoverBounds) },
                        onLongClick = { onBookLongClick(book) },
                        onQuickListen = { onQuickListen(book) },
                        onOpenDetail = { onOpenDetail(book) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelBatchActionBar(
    selectedCount: Int,
    allSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    onMoveGroupClick: () -> Unit,
    onCreateGroupClick: () -> Unit,
    onUngroupClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val sageTint = if (isDark) MewcpSageTintDark else MewcpSageTintLight
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue
    val hazeTint = if (isDark) MewcpHazeTintDark else MewcpHazeTintLight

    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isDark) MewcpSoftWarmCardGradientDark else MewcpSoftWarmCardGradientLight)
            .border(0.9.dp, sageAccent.copy(alpha = 0.36f), RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(shape = RoundedCornerShape(8.dp), color = sageTint) {
                    Text(
                        text = "已选 $selectedCount 本",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = sageAccent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Surface(
                    onClick = onToggleSelectAll,
                    shape = RoundedCornerShape(8.dp),
                    color = hazeTint
                ) {
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        style = MaterialTheme.typography.labelMedium,
                        color = hazeAccent,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onMoveGroupClick,
                    enabled = selectedCount > 0,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MewcpWarmWood, contentColor = Color.White),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.DriveFileMove, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("移分组", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onCreateGroupClick,
                    enabled = selectedCount > 0,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = sageAccent),
                    border = BorderStroke(1.dp, sageAccent.copy(alpha = if (selectedCount > 0) 0.65f else 0.25f)),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Icon(Icons.Filled.CreateNewFolder, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("新建组", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
                IconButton(
                    onClick = onUngroupClick,
                    enabled = selectedCount > 0,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(hazeTint)
                ) {
                    Icon(Icons.Filled.FolderOff, "移出分组", tint = hazeAccent, modifier = Modifier.size(17.dp))
                }
                IconButton(
                    onClick = onDeleteClick,
                    enabled = selectedCount > 0,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MewcpCatEarBlush.copy(alpha = if (selectedCount > 0) 0.22f else 0.08f))
                ) {
                    Icon(Icons.Filled.Delete, "移出书架", tint = MewcpCatEarBlush, modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookshelfGroupGridItem(
    groupItem: BookshelfShelfItem.GroupItem,
    manageMode: Boolean,
    hasSelectedBooks: Boolean,
    isHiddenForTransition: Boolean,
    interactionBlocked: Boolean,
    modifier: Modifier = Modifier,
    onCoverBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val sageTint = if (isDark) MewcpSageTintDark else MewcpSageTintLight

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pressScaleFeedback(enabled = !interactionBlocked, pressedScale = 0.96f)
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("book_group_grid_item_${groupItem.group.id}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    onCoverBoundsChanged(coords.boundsInRoot())
                }
                .graphicsLayer {
                    alpha = if (isHiddenForTransition) 0f else 1f
                }
        ) {
            BookGroupCoverArt(
                recentBooks = groupItem.recentCovers,
                pocketCornerRadius = 10.dp,
                showRivets = true,
                compact = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (manageMode && hasSelectedBooks) {
                            Modifier.border(
                                width = 1.6.dp,
                                color = sageAccent.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(10.dp)
                            )
                        } else {
                            Modifier
                        }
                    )
            )

            if (manageMode && hasSelectedBooks) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = sageTint.copy(alpha = 0.94f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                ) {
                    Text(
                        text = "点此移入",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = sageAccent,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = groupItem.group.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(sageAccent)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = "${groupItem.books.size} 本",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookshelfGroupListItem(
    groupItem: BookshelfShelfItem.GroupItem,
    manageMode: Boolean,
    hasSelectedBooks: Boolean,
    isHiddenForTransition: Boolean,
    interactionBlocked: Boolean,
    modifier: Modifier = Modifier,
    onCoverBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val sageTint = if (isDark) MewcpSageTintDark else MewcpSageTintLight
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .pressScaleFeedback(enabled = !interactionBlocked, pressedScale = 0.98f)
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (manageMode && hasSelectedBooks) {
                    Modifier.border(1.4.dp, sageAccent.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                } else {
                    Modifier.border(0.6.dp, hazeAccent.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                }
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("book_group_list_item_${groupItem.group.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookGroupCoverArt(
                recentBooks = groupItem.recentCovers,
                pocketCornerRadius = 7.dp,
                showRivets = true,
                compact = true,
                modifier = Modifier
                    .width(64.dp)
                    .onGloballyPositioned { coords ->
                        onCoverBoundsChanged(coords.boundsInRoot())
                    }
                    .graphicsLayer {
                        alpha = if (isHiddenForTransition) 0f else 1f
                    }
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = groupItem.group.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = RoundedCornerShape(8.dp), color = sageTint) {
                        Text(
                            text = "${groupItem.books.size} 本",
                            style = MaterialTheme.typography.labelSmall,
                            color = sageAccent,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                val previewTitles = remember(groupItem.recentCovers) {
                    groupItem.recentCovers.joinToString(" · ") { it.title }
                }
                Text(
                    text = if (previewTitles.isNotBlank()) "最近阅读：$previewTitles" else "分组暂无书籍，长按书籍即可移入",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (manageMode && hasSelectedBooks) {
                Surface(shape = RoundedCornerShape(8.dp), color = sageTint) {
                    Text(
                        text = "移入",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = sageAccent,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }
            } else if (!manageMode) {
                IconButton(onClick = onMoreClick) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "管理分组",
                        tint = hazeAccent
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookshelfGridItem(
    book: BookEntity,
    manageMode: Boolean,
    isSelected: Boolean,
    isHiddenForTransition: Boolean,
    interactionBlocked: Boolean,
    groupBadgeName: String? = null,
    captionAlphaOverride: Float = 1f,
    enableCombinedLongClick: Boolean = false,
    modifier: Modifier = Modifier,
    onCoverBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onQuickListen: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue
    val hazeTint = if (isDark) MewcpHazeTintDark else MewcpHazeTintLight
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
            .then(
                if (enableCombinedLongClick) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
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
                        alpha = if (isHiddenForTransition) 0f else 1f
                    }
                    .then(
                        if (isSelected) Modifier.border(2.5.dp, sageAccent, RoundedCornerShape(8.dp))
                        else Modifier
                    )
            )
            if (manageMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    contentDescription = if (isSelected) "已选中" else "未选中",
                    tint = if (isSelected) sageAccent else Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(22.dp)
                        .graphicsLayer { alpha = overlayBadgeAlpha }
                        .background(Color.Black.copy(alpha = 0.40f), CircleShape)
                )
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
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = captionAlphaOverride },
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
                if (!groupBadgeName.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Surface(shape = RoundedCornerShape(6.dp), color = hazeTint) {
                        Text(
                            text = groupBadgeName,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = hazeAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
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
    groupBadgeName: String? = null,
    modifier: Modifier = Modifier,
    onCoverBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onQuickListen: () -> Unit,
    onOpenDetail: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue
    val hazeTint = if (isDark) MewcpHazeTintDark else MewcpHazeTintLight
    val aiTags = remember(book.aiTagsJson) { parseAiTags(book.aiTagsJson) }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier
            .fillMaxWidth()
            .pressScaleFeedback(enabled = !interactionBlocked, pressedScale = 0.98f)
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (isSelected) Modifier.border(1.8.dp, sageAccent, RoundedCornerShape(12.dp))
                else Modifier
            )
            .clickable(onClick = onClick)
            .testTag("book_list_item_${book.id}")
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
                    onCheckedChange = { onClick() },
                    colors = CheckboxDefaults.colors(
                        checkedColor = sageAccent,
                        checkmarkColor = Color.White
                    )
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
                        alpha = if (isHiddenForTransition) 0f else 1f
                    }
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!groupBadgeName.isNullOrBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Surface(shape = RoundedCornerShape(6.dp), color = hazeTint) {
                            Text(
                                text = groupBadgeName,
                                style = MaterialTheme.typography.labelSmall,
                                color = hazeAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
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
 * Pure multi-select bottom action bar rising smoothly over the home NavigationBar.
 * Integrates drag-to-select controls with Move-to-Group, Create-Group (sage green accent),
 * Select-All (haze blue accent), and Delete.
 */
@Composable
fun BookshelfManageBottomBar(
    visible: Boolean,
    selectedCount: Int,
    allSelected: Boolean,
    onExit: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onMoveToGroup: () -> Unit = {},
    onCreateGroup: () -> Unit = {},
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val sageAccent = if (isDark) MewcpSageGreenLight else MewcpSageGreen
    val sageTint = if (isDark) MewcpSageTintDark else MewcpSageTintLight
    val hazeAccent = if (isDark) MewcpHazeBlueLight else MewcpHazeBlue

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL),
            initialOffsetY = { it }
        ) + fadeIn(tween(180, easing = AppMotionSpec.EMPHASIZED_DECEL)),
        exit = slideOutVertically(
            animationSpec = tween(190, easing = AppMotionSpec.EMPHASIZED_ACCEL),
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
                width = 0.8.dp,
                color = sageAccent.copy(alpha = 0.34f)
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onExit,
                        modifier = Modifier
                            .size(38.dp)
                            .pressScaleFeedback(pressedScale = 0.88f)
                            .testTag("batch_exit_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "退出多选",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (selectedCount > 0) "已选 $selectedCount 本" else "点选或滑动连选书籍",
                                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (selectedCount > 0) {
                                Spacer(Modifier.width(6.dp))
                                Surface(shape = RoundedCornerShape(6.dp), color = sageTint) {
                                    Text(
                                        text = "可点分组直移",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = sageAccent,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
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
                            .heightIn(min = 40.dp)
                            .pressScaleFeedback(pressedScale = 0.94f)
                            .testTag("batch_select_all_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DoneAll,
                            contentDescription = null,
                            tint = if (allSelected) sageAccent else hazeAccent,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (allSelected) "取消全选" else "全选",
                            color = if (allSelected) sageAccent else hazeAccent,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onMoveToGroup,
                        enabled = selectedCount > 0,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MewcpWarmWood,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1.15f)
                            .heightIn(min = 44.dp)
                            .pressScaleFeedback(enabled = selectedCount > 0, pressedScale = 0.94f)
                            .testTag("batch_move_to_group_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("移动分组", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = onCreateGroup,
                        enabled = selectedCount > 0,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = sageAccent),
                        border = BorderStroke(
                            1.dp,
                            sageAccent.copy(alpha = if (selectedCount > 0) 0.68f else 0.25f)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1.05f)
                            .heightIn(min = 44.dp)
                            .pressScaleFeedback(enabled = selectedCount > 0, pressedScale = 0.94f)
                            .testTag("batch_create_group_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("新建分组", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }

                    IconButton(
                        onClick = onDeleteSelected,
                        enabled = selectedCount > 0,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                MewcpCatEarBlush.copy(alpha = if (selectedCount > 0) 0.22f else 0.08f)
                            )
                            .pressScaleFeedback(enabled = selectedCount > 0, pressedScale = 0.92f)
                            .testTag("batch_delete_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "移出书架",
                            tint = if (selectedCount > 0) MewcpCatEarBlush else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}
