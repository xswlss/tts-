package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.agent.buildBookSourceAgentDraft
import com.example.data.local.BookEntity
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.ExpandableReadingAnalyticsOverlay
import com.example.ui.components.QuickAudioSynthBottomSheet
import com.example.ui.screens.AgentChatScreen
import com.example.ui.screens.AgentSettingsScreen
import com.example.ui.screens.AudioPlayerScreen
import com.example.ui.book.BookAnchors
import com.example.ui.book.BookSurface
import com.example.ui.book.rememberBookSurfaceState
import com.example.ui.motion.surfaceMotionScale
import com.example.ui.motion.FullPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.PreviewPose
import com.example.ui.motion.SurfaceMotion
import com.example.ui.player.PlaybackDockHeight
import com.example.ui.player.PlaybackSurface
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.compose.currentBackStackEntryAsState
import com.example.ui.screens.AudioSynthStudioScreen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Search
import com.example.ui.screens.AppSettingsScreen
import com.example.ui.screens.BookSearchScreen
import com.example.ui.screens.BookshelfManageBottomBar
import com.example.ui.screens.BookshelfScreen
import com.example.ui.screens.McpConnectScreen
import com.example.ui.screens.MeScreen
import com.example.ui.screens.MultiVoiceSettingsScreen
import com.example.ui.screens.OfflineAudioScreen
import com.example.ui.screens.PronunciationSettingsScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.screens.ResearchDraft
import com.example.ui.screens.ResearchScreen
import com.example.ui.screens.ReadingImportSettingsScreen
import com.example.ui.screens.SmartSegmentationSettingsScreen
import com.example.ui.screens.TextCleanupSettingsScreen
import com.example.ui.screens.TtsSettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.AgentViewModel
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.ReaderViewModel
import kotlin.math.roundToInt

private const val ROUTE_HOME = "home"
private const val ROUTE_TTS_SETTINGS = "settings/tts"
private const val ROUTE_TEXT_CLEANUP_SETTINGS = "settings/tts/cleanup"
private const val ROUTE_PRONUNCIATION_SETTINGS = "settings/tts/pronunciation"
private const val ROUTE_SMART_SEGMENTATION_SETTINGS = "settings/tts/segmentation"
private const val ROUTE_OFFLINE_AUDIO = "settings/offline_audio"
private const val ROUTE_MULTI_VOICE_SETTINGS = "settings/tts/multivoice"
private const val ROUTE_AUDIO_STUDIO = "studio/audio"
private const val ROUTE_IMPORT_SETTINGS = "settings/import"
private const val ROUTE_APP_SETTINGS = "settings/app"
private const val ROUTE_MCP_SETTINGS = "settings/mcp"
private const val ROUTE_AGENT_CHAT = "agent/chat"
private const val ROUTE_RESEARCH = "books/research"
private const val ROUTE_AGENT_SETTINGS = "settings/agent"

private data class BottomTabItem(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val openPlayerOnLaunch = intent?.getBooleanExtra("open_player", false) == true
        setContent {
            val mainViewModel: MainViewModel = viewModel()
            val prefs by mainViewModel.prefs.collectAsStateWithLifecycle()

            MyApplicationTheme(darkTheme = prefs.darkMode) {
                Box(Modifier.fillMaxSize()) {
                    AiFreeAudioBookRoot(this@MainActivity, mainViewModel, openPlayerOnLaunch)
                }
            }
        }
    }
}

@Composable
private fun AiFreeAudioBookRoot(
    lifecycleOwner: LifecycleOwner,
    mainViewModel: MainViewModel,
    openPlayerOnLaunch: Boolean
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarMessage by mainViewModel.snackbarMessage.collectAsStateWithLifecycle()
    val audioState by mainViewModel.audioState.collectAsStateWithLifecycle()
    val updateState by mainViewModel.updateState.collectAsStateWithLifecycle()
    val allBooks by mainViewModel.books.collectAsStateWithLifecycle()
    val totalStats by mainViewModel.stats.collectAsStateWithLifecycle()
    val allActivitySessions by mainViewModel.allActivitySessions.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var bookshelfManageMode by rememberSaveable { mutableStateOf(false) }
    var bookshelfSelectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var bookshelfVisibleIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var bookshelfMoveGroupTrigger by remember { mutableIntStateOf(0) }
    var bookshelfCreateGroupTrigger by remember { mutableIntStateOf(0) }
    var pendingListenAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showAnalyticsOverlay by remember { mutableStateOf(false) }
    var analyticsOriginBounds by remember { mutableStateOf<Rect?>(null) }
    var analyticsInitialBookId by remember { mutableStateOf<String?>(null) }
    var quickSynthTarget by remember { mutableStateOf<Pair<String, Int>?>(null) }

    val surfaceScope = rememberCoroutineScope()
    var savedPlaybackPose by rememberSaveable { mutableStateOf(MiniPose) }
    val playbackMotion = remember(surfaceScope) { SurfaceMotion(surfaceScope, savedPlaybackPose) }
    LaunchedEffect(playbackMotion.destination) {
        val pose = playbackMotion.destination
        if (pose == MiniPose || pose == PreviewPose || pose == FullPose) savedPlaybackPose = pose
    }
    val bookSurface = rememberBookSurfaceState(allBooks)
    val bookAnchors = remember { BookAnchors() }
    val reducedMotion = surfaceMotionScale() == 0f
    val navEntry by navController.currentBackStackEntryAsState()
    val homeRoute = navEntry?.destination?.route == ROUTE_HOME
    var homeDockInset by remember { mutableStateOf(0.dp) }
    var notificationLaunchHandled by rememberSaveable { mutableStateOf(false) }
    val readerViewModel: ReaderViewModel = viewModel()
    val agentViewModel: AgentViewModel = viewModel()

    // Auto-sync & live SSE stream while app is in foreground
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mainViewModel.onAppForegrounded()
                Lifecycle.Event.ON_PAUSE -> mainViewModel.onAppBackgrounded()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mainViewModel.onAppBackgrounded()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingListenAction?.invoke()
        pendingListenAction = null
    }

    fun requestListenWithNotificationPermission(
        bookId: String,
        chapterIndex: Int? = null,
        paragraphIndex: Int? = null
    ) {
        if (pendingListenAction != null) return
        if (audioState.isActive && audioState.bookId == bookId && chapterIndex == null && paragraphIndex == null) {
            playbackMotion.settle(FullPose, reducedMotion)
            return
        }
        val startAction = {
            mainViewModel.playbackController.startBookPlayback(bookId, chapterIndex, paragraphIndex)
            playbackMotion.settle(FullPose, reducedMotion)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                startAction()
            } else {
                pendingListenAction = startAction
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            startAction()
        }
    }

    fun openBookSurface(
        book: BookEntity,
        originBoundsInRoot: Rect? = null,
        chapter: Int? = null,
        para: Int? = null,
        showCoverBadges: Boolean = true,
        fromShelf: Boolean = true
    ) {
        val anchor = if (fromShelf) originBoundsInRoot ?: bookAnchors[book.id] else originBoundsInRoot
        bookSurface.open(book, anchor, chapter, para, showCoverBadges, reducedMotion, fromShelf = fromShelf)
    }

    LaunchedEffect(openPlayerOnLaunch, audioState.isActive) {
        if (openPlayerOnLaunch && audioState.isActive && !notificationLaunchHandled) {
            notificationLaunchHandled = true
            playbackMotion.settle(FullPose, reducedMotion)
        }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            mainViewModel.consumeSnackbar()
        }
    }

    val homeTabState = rememberSaveableStateHolder()
    val tabs = remember {
        listOf(
            BottomTabItem("书架", Icons.Filled.LibraryBooks, Icons.Outlined.LibraryBooks, "tab_bookshelf"),
            BottomTabItem("搜索", Icons.Filled.Search, Icons.Outlined.Search, "tab_search"),
            BottomTabItem("我的", Icons.Filled.Person, Icons.Outlined.Person, "tab_me")
        )
    }

    NavHost(
        navController = navController,
        startDestination = ROUTE_HOME,
        modifier = Modifier.fillMaxSize().padding(bottom = if (!homeRoute && audioState.isActive) PlaybackDockHeight else 0.dp).then(
            if (audioState.isActive && playbackMotion.destination > MiniPose) Modifier.clearAndSetSemantics {} else Modifier
        ),
        enterTransition = {
            slideInHorizontally(
                animationSpec = tween(AppMotionSpec.NAV_ENTER_MS, easing = AppMotionSpec.EMPHASIZED_DECEL),
                initialOffsetX = { (it * 0.22f).roundToInt() }
            ) + fadeIn(tween(220, easing = AppMotionSpec.EMPHASIZED_DECEL))
        },
        exitTransition = {
            slideOutHorizontally(
                animationSpec = tween(AppMotionSpec.NAV_EXIT_MS, easing = AppMotionSpec.EMPHASIZED_DECEL),
                targetOffsetX = { -(it * 0.10f).roundToInt() }
            ) + fadeOut(tween(180))
        },
        popEnterTransition = {
            slideInHorizontally(
                animationSpec = tween(AppMotionSpec.NAV_EXIT_MS + 30, easing = AppMotionSpec.EMPHASIZED_DECEL),
                initialOffsetX = { -(it * 0.10f).roundToInt() }
            ) + fadeIn(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL))
        },
        popExitTransition = {
            slideOutHorizontally(
                animationSpec = tween(AppMotionSpec.NAV_EXIT_MS, easing = AppMotionSpec.EMPHASIZED_DECEL),
                targetOffsetX = { (it * 0.24f).roundToInt() }
            ) + fadeOut(tween(180))
        }
    ) {
        composable(ROUTE_HOME) {
            val isBookshelfPureSelect = selectedTab == 0 && bookshelfManageMode
            val navBarAlpha by animateFloatAsState(
                targetValue = if (isBookshelfPureSelect) 0f else 1f,
                animationSpec = tween(durationMillis = if (isBookshelfPureSelect) 150 else 220),
                label = "home_nav_bar_alpha"
            )

            LaunchedEffect(selectedTab) {
                if (selectedTab != 0 && bookshelfManageMode) {
                    bookshelfManageMode = false
                    bookshelfSelectedIds = emptySet()
                }
            }

            BackHandler(enabled = isBookshelfPureSelect) {
                bookshelfManageMode = false
                bookshelfSelectedIds = emptySet()
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        bookAnchors.hostBounds = coords.boundsInRoot()
                    }
            ) {
                // Layer 1: Stationary Bookshelf & Main Tab Shell (never scaled or translated during transition)
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 4.dp,
                            modifier = Modifier.graphicsLayer { alpha = navBarAlpha }
                        ) {
                            tabs.forEachIndexed { index, item ->
                                val selected = selectedTab == index
                                val iconScale by animateFloatAsState(
                                    targetValue = if (selected) 1.12f else 1.0f,
                                    animationSpec = AppMotionSpec.SPRING_SNAPPY,
                                    label = "nav_icon_scale_$index"
                                )
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { if (!isBookshelfPureSelect) selectedTab = index },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = item.label,
                                            modifier = Modifier.graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            }
                                        )
                                    },
                                    label = { Text(item.label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = TomatoRed,
                                        selectedTextColor = TomatoRed,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                    ),
                                    modifier = Modifier.testTag(item.testTag)
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    val bottomBarHeight = innerPadding.calculateBottomPadding()
                    SideEffect { homeDockInset = bottomBarHeight }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = bottomBarHeight)
                    ) {
                        val extraBottom = if (audioState.isActive && !isBookshelfPureSelect) PlaybackDockHeight else 0.dp
                        AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = {
                                val movingForward = targetState > initialState
                                (slideInHorizontally(
                                    animationSpec = tween(AppMotionSpec.TAB_SWITCH_MS, easing = AppMotionSpec.EMPHASIZED_DECEL),
                                    initialOffsetX = { w -> ((if (movingForward) 1 else -1) * w * 0.08f).roundToInt() }
                                ) + fadeIn(tween(AppMotionSpec.TAB_SWITCH_MS, easing = AppMotionSpec.EMPHASIZED_DECEL))) togetherWith
                                    (slideOutHorizontally(
                                        animationSpec = tween(180, easing = AppMotionSpec.EMPHASIZED_ACCEL),
                                        targetOffsetX = { w -> ((if (movingForward) -1 else 1) * w * 0.05f).roundToInt() }
                                    ) + fadeOut(tween(150)))
                            },
                            label = "home_tab_transition"
                        ) { tab ->
                            homeTabState.SaveableStateProvider(tab) {
                                when (tab) {
                                    0 -> BookshelfScreen(
                                        viewModel = mainViewModel,
                                        onOpenReader = { book, originBounds, showBadges ->
                                            openBookSurface(
                                                book = book,
                                                originBoundsInRoot = originBounds,
                                                showCoverBadges = showBadges
                                            )
                                        },
                                        onStartListening = { bookId -> requestListenWithNotificationPermission(bookId) },
                                        onQuickSynthAudio = { bookId, chapterIdx ->
                                            quickSynthTarget = bookId to chapterIdx
                                        },
                                        onNavigateToMcp = {
                                            navController.navigate(ROUTE_MCP_SETTINGS) { launchSingleTop = true }
                                        },
                                        onOpenAgentChat = {
                                            navController.navigate(ROUTE_AGENT_CHAT) { launchSingleTop = true }
                                        },
                                        hiddenBookId = bookSurface.request?.takeIf { bookSurface.visible && it.fromShelf }?.book?.id,
                                        isTransitionBusy = false,
                                        onReportCoverBounds = { id, rect ->
                                            bookAnchors.update(id, rect)
                                        },
                                        onClearCoverBounds = { id, lastBounds ->
                                            bookAnchors.remove(id, lastBounds)
                                        },
                                        bottomContentPadding = extraBottom,
                                        manageMode = bookshelfManageMode,
                                        selectedIds = bookshelfSelectedIds,
                                        onManageModeChange = { enabled ->
                                            bookshelfManageMode = enabled
                                            if (!enabled) bookshelfSelectedIds = emptySet()
                                        },
                                        onSelectedIdsChange = { ids -> bookshelfSelectedIds = ids },
                                        onVisibleBookIdsChange = { ids -> bookshelfVisibleIds = ids },
                                        moveGroupTrigger = bookshelfMoveGroupTrigger,
                                        createGroupTrigger = bookshelfCreateGroupTrigger
                                    )
                                    1 -> BookSearchScreen(
                                        viewModel = mainViewModel,
                                        onOpenLocalBook = { book, origin ->
                                            openBookSurface(
                                                book = book,
                                                originBoundsInRoot = origin,
                                                showCoverBadges = false,
                                                fromShelf = false
                                            )
                                        },
                                        onOpenAgentChat = {
                                            navController.navigate(ROUTE_AGENT_CHAT) { launchSingleTop = true }
                                        },
                                        onOpenResearch = { draft ->
                                            navController.navigate(ROUTE_RESEARCH) { launchSingleTop = true }
                                            navController.currentBackStackEntry?.savedStateHandle?.apply {
                                                set("research_title", draft.title)
                                                set("research_author", draft.author)
                                                set("research_tags", draft.tags)
                                            }
                                        },
                                        bottomContentPadding = extraBottom,
                                        onSelectSource = { book, source ->
                                            buildBookSourceAgentDraft(book, source)?.let { draft ->
                                                agentViewModel.setPendingDraft(draft)
                                                navController.navigate(ROUTE_AGENT_CHAT) { launchSingleTop = true }
                                            }
                                        }
                                    )
                                    2 -> MeScreen(
                                        viewModel = mainViewModel,
                                        onOpenAgentChat = {
                                            navController.navigate(ROUTE_AGENT_CHAT) { launchSingleTop = true }
                                        },
                                        onOpenAgentSettings = {
                                            navController.navigate(ROUTE_AGENT_SETTINGS) { launchSingleTop = true }
                                        },
                                        onOpenAudioStudio = {
                                            navController.navigate(ROUTE_AUDIO_STUDIO) { launchSingleTop = true }
                                        },
                                        onOpenOfflineAudio = {
                                            navController.navigate(ROUTE_OFFLINE_AUDIO) { launchSingleTop = true }
                                        },
                                        onOpenMultiVoice = {
                                            navController.navigate(ROUTE_MULTI_VOICE_SETTINGS) { launchSingleTop = true }
                                        },
                                        onOpenAppSettings = {
                                            navController.navigate(ROUTE_APP_SETTINGS) { launchSingleTop = true }
                                        },
                                        onOpenTtsSettings = {
                                            navController.navigate(ROUTE_TTS_SETTINGS) { launchSingleTop = true }
                                        },
                                        onOpenImportSettings = {
                                            navController.navigate(ROUTE_IMPORT_SETTINGS) { launchSingleTop = true }
                                        },
                                        onOpenAnalytics = { bounds ->
                                            analyticsOriginBounds = bounds
                                            analyticsInitialBookId = null
                                            showAnalyticsOverlay = true
                                        },
                                        bottomContentPadding = extraBottom
                                    )
                                }
                            }
                        }
                    }
                }

                // Pure-mode bottom multi-select bar that rises from bottom to cover the home NavigationBar
                BookshelfManageBottomBar(
                    visible = isBookshelfPureSelect,
                    selectedCount = bookshelfSelectedIds.size,
                    allSelected = bookshelfVisibleIds.isNotEmpty() &&
                        bookshelfSelectedIds.size == bookshelfVisibleIds.size,
                    onExit = {
                        bookshelfManageMode = false
                        bookshelfSelectedIds = emptySet()
                    },
                    onToggleSelectAll = {
                        bookshelfSelectedIds = if (
                            bookshelfVisibleIds.isNotEmpty() &&
                            bookshelfSelectedIds.size == bookshelfVisibleIds.size
                        ) {
                            emptySet()
                        } else {
                            bookshelfVisibleIds.toSet()
                        }
                    },
                    onMoveToGroup = {
                        if (bookshelfSelectedIds.isNotEmpty()) {
                            bookshelfMoveGroupTrigger++
                        }
                    },
                    onCreateGroup = {
                        if (bookshelfSelectedIds.isNotEmpty()) {
                            bookshelfCreateGroupTrigger++
                        }
                    },
                    onDeleteSelected = {
                        if (bookshelfSelectedIds.isNotEmpty()) {
                            mainViewModel.deleteBooks(bookshelfSelectedIds.toList())
                            bookshelfSelectedIds = emptySet()
                            bookshelfManageMode = false
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )

                // Expandable Reading & Listening Analytics Card Overlay (wraps the whole main UI with mask animation)
                ExpandableReadingAnalyticsOverlay(
                    visible = showAnalyticsOverlay,
                    originBounds = analyticsOriginBounds,
                    books = allBooks,
                    allSessions = allActivitySessions,
                    totalStats = totalStats,
                    initialBookId = analyticsInitialBookId,
                    onDismiss = { showAnalyticsOverlay = false }
                )

                BookSurface(
                    state = bookSurface,
                    anchors = bookAnchors,
                    reducedMotion = reducedMotion,
                    bottomReserved = if (audioState.isActive) PlaybackDockHeight else 0.dp,
                    onListen = { requestListenWithNotificationPermission(it) }
                ) { request, onRequestClose ->
                    key(request.session) {
                        ReaderScreen(
                            bookId = request.book.id,
                            initialChapter = request.chapter,
                            initialParagraph = request.paragraph,
                            viewModel = readerViewModel,
                            interactionEnabled = bookSurface.readerInteractive,
                            onBack = onRequestClose,
                            onStartListening = { id, chapterIdx, paraIdx ->
                                requestListenWithNotificationPermission(id, chapterIdx, paraIdx)
                            }
                        )
                    }
                }
            }
        }

        composable(ROUTE_TTS_SETTINGS) {
            TtsSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() },
                onOpenAudioStudio = {
                    navController.navigate(ROUTE_AUDIO_STUDIO) { launchSingleTop = true }
                },
                onOpenTextCleanup = {
                    navController.navigate(ROUTE_TEXT_CLEANUP_SETTINGS) { launchSingleTop = true }
                },
                onOpenPronunciation = {
                    navController.navigate(ROUTE_PRONUNCIATION_SETTINGS) { launchSingleTop = true }
                },
                onOpenSmartSegmentation = {
                    navController.navigate(ROUTE_SMART_SEGMENTATION_SETTINGS) { launchSingleTop = true }
                }
            )
        }

        composable(ROUTE_SMART_SEGMENTATION_SETTINGS) {
            SmartSegmentationSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_OFFLINE_AUDIO) {
            OfflineAudioScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_MULTI_VOICE_SETTINGS) {
            MultiVoiceSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_TEXT_CLEANUP_SETTINGS) {
            TextCleanupSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_PRONUNCIATION_SETTINGS) {
            PronunciationSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_AUDIO_STUDIO) {
            AudioSynthStudioScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_IMPORT_SETTINGS) {
            ReadingImportSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_APP_SETTINGS) {
            AppSettingsScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() },
                onOpenMcpSettings = {
                    navController.navigate(ROUTE_MCP_SETTINGS) { launchSingleTop = true }
                },
                onOpenAgentSettings = {
                    navController.navigate(ROUTE_AGENT_SETTINGS) { launchSingleTop = true }
                },
                onOpenImportSettings = {
                    navController.navigate(ROUTE_IMPORT_SETTINGS) { launchSingleTop = true }
                }
            )
        }

        composable(ROUTE_MCP_SETTINGS) {
            McpConnectScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(ROUTE_AGENT_CHAT) {
            AgentChatScreen(
                viewModel = agentViewModel,
                onBack = { navController.popBackStack() },
                onOpenResearch = { navController.navigate(ROUTE_RESEARCH) { launchSingleTop = true } },
                onOpenSettings = {
                    navController.navigate(ROUTE_AGENT_SETTINGS) { launchSingleTop = true }
                }
            )
        }

        composable(ROUTE_RESEARCH) { entry ->
            val saved = entry.savedStateHandle
            ResearchScreen(
                viewModel = viewModel(),
                draft = ResearchDraft(
                    saved.get<String>("research_title").orEmpty(),
                    saved.get<String>("research_author").orEmpty(),
                    saved.get<String>("research_tags").orEmpty()
                ),
                back = { navController.popBackStack() },
                settings = { navController.navigate(ROUTE_MCP_SETTINGS) { launchSingleTop = true } }
            )
        }

        composable(ROUTE_AGENT_SETTINGS) {
            AgentSettingsScreen(
                viewModel = agentViewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }

    val playerVisible = audioState.isActive && !(homeRoute && selectedTab == 0 && bookshelfManageMode)
    LaunchedEffect(audioState.isActive, audioState.isBuffering) {
        if (!audioState.isActive && !audioState.isBuffering) playbackMotion.settle(MiniPose, immediate = true)
    }
    if (playerVisible) {
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val animatedDockInset = if (homeRoute) {
            androidx.compose.ui.unit.lerp(homeDockInset, navInset, bookSurface.motion.position.coerceIn(0f, 1f))
        } else {
            navInset
        }
        PlaybackSurface(
            motion = playbackMotion,
            dockInset = animatedDockInset
        ) { position, expand, handle ->
            AudioPlayerScreen(
                controller = mainViewModel.playbackController,
                position = position,
                onExpand = expand,
                dragHandle = handle,
                onCollapse = { playbackMotion.settle(MiniPose, reducedMotion) },
                onQuickSynthAudio = { id, chapter -> quickSynthTarget = id to chapter },
                onViewOriginalText = { id, chapter, paragraph ->
                    allBooks.firstOrNull { it.id == id }?.let { book ->
                        selectedTab = 0
                        navController.popBackStack(ROUTE_HOME, inclusive = false)
                        openBookSurface(book, chapter = chapter, para = paragraph)
                        playbackMotion.settle(MiniPose, reducedMotion)
                    }
                }
            )
        }
    }


    quickSynthTarget?.let { (targetBookId, targetChapterIdx) ->
        val targetBook = allBooks.firstOrNull { it.id == targetBookId }
        if (targetBook != null) {
            QuickAudioSynthBottomSheet(
                book = targetBook,
                viewModel = mainViewModel,
                initialChapterIndex = targetChapterIdx,
                onDismiss = { quickSynthTarget = null },
                onOpenFullStudio = {
                    quickSynthTarget = null
                    playbackMotion.settle(MiniPose, reducedMotion)
                    navController.navigate(ROUTE_AUDIO_STUDIO) { launchSingleTop = true }
                }
            )
        } else {
            quickSynthTarget = null
        }
    }

    if (updateState.showDialog && updateState.availableRelease != null) {
        val rel = updateState.availableRelease!!
        AlertDialog(
            onDismissRequest = { mainViewModel.dismissUpdateDialog() },
            title = { Text("发现新版本 ${rel.tagName} 喵~") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = "当前版本：v${BuildConfig.VERSION_NAME} → 最新版本：v${rel.versionName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = TomatoRed
                    )
                    if (rel.apkSizeBytes > 0L) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = String.format(
                                java.util.Locale.US,
                                "安装包大小：%.2f MB",
                                rel.apkSizeBytes / (1024.0 * 1024.0)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = rel.releaseNotes,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    updateState.errorMessage?.let { err ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { mainViewModel.openUpdateReleasePage() },
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Text("去看看新版本")
                }
            },
            dismissButton = {
                TextButton(onClick = { mainViewModel.dismissUpdateDialog() }) {
                    Text("稍后再说喵")
                }
            }
        )
    }
}
