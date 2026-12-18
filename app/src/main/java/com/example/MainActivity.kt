package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ui.components.FloatingMiniAudioBar
import com.example.ui.screens.AudioPlayerScreen
import com.example.ui.screens.BookSourceManagerScreen
import com.example.ui.screens.BookshelfScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.McpConnectScreen
import com.example.ui.screens.MeScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.ReaderViewModel
import java.net.URLDecoder
import java.net.URLEncoder

private const val ROUTE_HOME = "home"
private const val ROUTE_SOURCES = "sources"
private const val ROUTE_PLAYER = "player"
private const val ROUTE_READER = "reader/{bookId}?chapter={chapter}&para={para}"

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
                AiFreeAudioBookRoot(
                    mainViewModel = mainViewModel,
                    openPlayerOnLaunch = openPlayerOnLaunch
                )
            }
        }
    }
}

@Composable
private fun AiFreeAudioBookRoot(
    mainViewModel: MainViewModel,
    openPlayerOnLaunch: Boolean
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarMessage by mainViewModel.snackbarMessage.collectAsStateWithLifecycle()
    val audioState by mainViewModel.audioState.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var pendingListenAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Proceed with listening regardless of grant/deny (service degrades gracefully without crashing)
        pendingListenAction?.invoke()
        pendingListenAction = null
    }

    fun requestListenWithNotificationPermission(
        bookId: String,
        chapterIndex: Int? = null,
        paragraphIndex: Int? = null
    ) {
        val startAction = {
            mainViewModel.playbackController.startBookPlayback(bookId, chapterIndex, paragraphIndex)
            navController.navigate(ROUTE_PLAYER) { launchSingleTop = true }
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

    fun openReaderRoute(bookId: String, chapter: Int = -1, para: Int = -1) {
        val encoded = URLEncoder.encode(bookId, "UTF-8")
        navController.navigate("reader/$encoded?chapter=$chapter&para=$para")
    }

    LaunchedEffect(openPlayerOnLaunch) {
        if (openPlayerOnLaunch && audioState.isActive) {
            navController.navigate(ROUTE_PLAYER) { launchSingleTop = true }
        }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            mainViewModel.consumeSnackbar()
        }
    }

    val tabs = remember {
        listOf(
            BottomTabItem("书架", Icons.Filled.LibraryBooks, Icons.Outlined.LibraryBooks, "tab_bookshelf"),
            BottomTabItem("书城", Icons.Filled.Explore, Icons.Outlined.Explore, "tab_discover"),
            BottomTabItem("MCP 互联", Icons.Filled.Hub, Icons.Outlined.Hub, "tab_mcp"),
            BottomTabItem("我的", Icons.Filled.Person, Icons.Outlined.Person, "tab_me")
        )
    }

    NavHost(
        navController = navController,
        startDestination = ROUTE_HOME,
        modifier = Modifier.fillMaxSize()
    ) {
        composable(ROUTE_HOME) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    Column {
                        AnimatedVisibility(
                            visible = audioState.isActive,
                            enter = slideInVertically { it },
                            exit = slideOutVertically { it }
                        ) {
                            FloatingMiniAudioBar(
                                state = audioState,
                                onOpenPlayer = {
                                    navController.navigate(ROUTE_PLAYER) { launchSingleTop = true }
                                },
                                onTogglePlay = { mainViewModel.playbackController.togglePlayPause() },
                                onClose = { mainViewModel.playbackController.stopAndDismiss() }
                            )
                        }
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 4.dp
                        ) {
                            tabs.forEachIndexed { index, item ->
                                val selected = selectedTab == index
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { selectedTab = index },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = item.label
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
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = innerPadding.calculateBottomPadding())
                ) {
                    val extraBottom = if (audioState.isActive) 8.dp else 0.dp
                    when (selectedTab) {
                        0 -> BookshelfScreen(
                            viewModel = mainViewModel,
                            onOpenReader = { bookId -> openReaderRoute(bookId) },
                            onStartListening = { bookId -> requestListenWithNotificationPermission(bookId) },
                            onNavigateToDiscover = { selectedTab = 1 },
                            bottomContentPadding = extraBottom
                        )
                        1 -> DiscoverScreen(
                            viewModel = mainViewModel,
                            onOpenSourceManager = { navController.navigate(ROUTE_SOURCES) },
                            onNavigateToMcp = { selectedTab = 2 },
                            bottomContentPadding = extraBottom
                        )
                        2 -> McpConnectScreen(
                            viewModel = mainViewModel,
                            bottomContentPadding = extraBottom
                        )
                        3 -> MeScreen(
                            viewModel = mainViewModel,
                            bottomContentPadding = extraBottom
                        )
                    }
                }
            }
        }

        composable(ROUTE_SOURCES) {
            BookSourceManagerScreen(
                viewModel = mainViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = ROUTE_READER,
            arguments = listOf(
                navArgument("bookId") { type = NavType.StringType },
                navArgument("chapter") { type = NavType.IntType; defaultValue = -1 },
                navArgument("para") { type = NavType.IntType; defaultValue = -1 }
            )
        ) { backStackEntry ->
            val rawId = backStackEntry.arguments?.getString("bookId").orEmpty()
            val bookId = URLDecoder.decode(rawId, "UTF-8")
            val ch = backStackEntry.arguments?.getInt("chapter")?.takeIf { it >= 0 }
            val para = backStackEntry.arguments?.getInt("para")?.takeIf { it >= 0 }
            val readerViewModel: ReaderViewModel = viewModel()

            ReaderScreen(
                bookId = bookId,
                initialChapter = ch,
                initialParagraph = para,
                viewModel = readerViewModel,
                onBack = { navController.popBackStack() },
                onStartListening = { id, chapterIdx, paraIdx ->
                    requestListenWithNotificationPermission(id, chapterIdx, paraIdx)
                }
            )
        }

        composable(ROUTE_PLAYER) {
            AudioPlayerScreen(
                controller = mainViewModel.playbackController,
                onBack = { navController.popBackStack() },
                onViewOriginal = { id, chIdx, paraIdx ->
                    openReaderRoute(id, chIdx, paraIdx)
                }
            )
        }
    }
}
