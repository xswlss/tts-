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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ui.components.FloatingAudioOrbOverlay
import com.example.ui.screens.AudioPlayerScreen
import com.example.ui.screens.BookshelfScreen
import com.example.ui.screens.McpConnectScreen
import com.example.ui.screens.MeScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.screens.ReadingImportSettingsScreen
import com.example.ui.screens.TtsSettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.ReaderViewModel
import java.net.URLDecoder
import java.net.URLEncoder

private const val ROUTE_HOME = "home"
private const val ROUTE_PLAYER = "player"
private const val ROUTE_READER = "reader/{bookId}?chapter={chapter}&para={para}"
private const val ROUTE_TTS_SETTINGS = "settings/tts"
private const val ROUTE_IMPORT_SETTINGS = "settings/import"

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
                    lifecycleOwner = this@MainActivity,
                    mainViewModel = mainViewModel,
                    openPlayerOnLaunch = openPlayerOnLaunch
                )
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

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var pendingListenAction by remember { mutableStateOf<(() -> Unit)?>(null) }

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
            Box(modifier = Modifier.fillMaxSize()) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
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
                ) { innerPadding ->
                    val bottomBarHeight = innerPadding.calculateBottomPadding()
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = bottomBarHeight)
                    ) {
                        val extraBottom = if (audioState.isActive) 72.dp else 0.dp
                        when (selectedTab) {
                            0 -> BookshelfScreen(
                                viewModel = mainViewModel,
                                onOpenReader = { bookId -> openReaderRoute(bookId) },
                                onStartListening = { bookId -> requestListenWithNotificationPermission(bookId) },
                                onNavigateToMcp = { selectedTab = 1 },
                                bottomContentPadding = extraBottom
                            )
                            1 -> McpConnectScreen(
                                viewModel = mainViewModel,
                                bottomContentPadding = extraBottom
                            )
                            2 -> MeScreen(
                                viewModel = mainViewModel,
                                onOpenTtsSettings = {
                                    navController.navigate(ROUTE_TTS_SETTINGS) { launchSingleTop = true }
                                },
                                onOpenImportSettings = {
                                    navController.navigate(ROUTE_IMPORT_SETTINGS) { launchSingleTop = true }
                                },
                                bottomContentPadding = extraBottom
                            )
                        }
                    }

                    // Tomato-style draggable & expandable floating audiobook orb with marquee full title
                    FloatingAudioOrbOverlay(
                        state = audioState,
                        bottomReservedHeight = bottomBarHeight + 8.dp,
                        onOpenPlayer = {
                            navController.navigate(ROUTE_PLAYER) { launchSingleTop = true }
                        },
                        onTogglePlayPause = { mainViewModel.playbackController.togglePlayPause() },
                        onClose = { mainViewModel.playbackController.stopAndDismiss() }
                    )
                }
            }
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
                onCollapse = { navController.popBackStack() },
                onViewOriginalText = { id, chIdx, paraIdx ->
                    openReaderRoute(id, chIdx, paraIdx)
                }
            )
        }

        composable(ROUTE_TTS_SETTINGS) {
            TtsSettingsScreen(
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
    }

    if (updateState.showDialog && updateState.availableRelease != null) {
        val rel = updateState.availableRelease!!
        AlertDialog(
            onDismissRequest = { mainViewModel.dismissUpdateDialog() },
            title = { Text("发现新版本 ${rel.tagName}") },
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
                    if (updateState.isDownloading) {
                        Spacer(Modifier.height(12.dp))
                        val progress = if (updateState.totalBytes > 0L) {
                            (updateState.downloadedBytes.toFloat() / updateState.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            -1f
                        }
                        if (progress >= 0f) {
                            LinearProgressIndicator(
                                progress = { progress },
                                color = TomatoRed,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = String.format(
                                    java.util.Locale.US,
                                    "正在下载：%.2f / %.2f MB (%d%%)",
                                    updateState.downloadedBytes / (1024.0 * 1024.0),
                                    updateState.totalBytes / (1024.0 * 1024.0),
                                    (progress * 100).toInt()
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(
                                color = TomatoRed,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = String.format(
                                    java.util.Locale.US,
                                    "正在下载：%.2f MB…",
                                    updateState.downloadedBytes / (1024.0 * 1024.0)
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    updateState.errorMessage?.let { err ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "下载失败：$err",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                if (updateState.downloadedApkFile != null && !updateState.isDownloading) {
                    Button(
                        onClick = { mainViewModel.installDownloadedUpdate() },
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                    ) {
                        Text("立即安装")
                    }
                } else {
                    Button(
                        onClick = { mainViewModel.downloadAndInstallUpdate() },
                        enabled = !updateState.isDownloading,
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                    ) {
                        Text(if (updateState.isDownloading) "下载中…" else "立即下载并安装")
                    }
                }
            },
            dismissButton = {
                if (!updateState.isDownloading) {
                    TextButton(onClick = { mainViewModel.dismissUpdateDialog() }) {
                        Text("稍后再说")
                    }
                }
            }
        )
    }
}
