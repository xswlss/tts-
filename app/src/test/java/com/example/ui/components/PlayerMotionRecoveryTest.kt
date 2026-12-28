package com.example.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.dp
import androidx.room.Room
import com.example.audio.AudioPlaybackMode
import com.example.audio.AudioPlaybackState
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.ui.book.BookAnchors
import com.example.ui.book.BookSurface
import com.example.ui.book.BookSurfaceState
import com.example.ui.book.rememberBookSurfaceState
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import com.example.ui.screens.AudioPlayerScreen
import com.example.ui.motion.SurfaceMotion
import com.example.ui.motion.MiniPose
import com.example.ui.motion.PreviewPose
import com.example.ui.motion.FullPose
import com.example.ui.motion.playbackAnchor
import com.example.ui.player.PlaybackSurface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp")
class PlayerMotionRecoveryTest {
    private var animationScale by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = animationScale
        }
    )

    private val state = AudioPlaybackState(
        isActive = true,
        bookId = "first",
        bookTitle = "回声书",
        chapterTitle = "启程",
        paragraphs = listOf("第一段正文"),
        playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
        audioPositionMs = 42_000,
        audioDurationMs = 120_000
    )

    @Test
    fun surfaceDetentsFollowCurrentPoseAndFlingDirection() {
        assertEquals(MiniPose, playbackAnchor(.12f, 0f))
        assertEquals(PreviewPose, playbackAnchor(.39f, 0f))
        assertEquals(FullPose, playbackAnchor(.82f, 0f))
        assertEquals(PreviewPose, playbackAnchor(.72f, -900f))
        assertEquals(FullPose, playbackAnchor(.68f, 900f))
    }

    @Test
    fun capsuleTouchOpensRealPlayerAndBackKeepsLatestIdentityAndPosition() {
        val context = compose.activity.applicationContext
        val directExecutor = java.util.concurrent.Executor { it.run() }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(directExecutor)
            .setTransactionExecutor(directExecutor)
            .build()
        val controller = TtsPlaybackController(context, BookRepository(context, db, UserPreferencesRepository(context), McpApiClient()))
        val progressJobs = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Job>()
        controller.setProgressWriteJobObserverForTest { progressJobs.add(it) }
        var fontScale by mutableFloatStateOf(1f)
        try {
            controller.setStateForTest { state }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val motion = remember(scope) { SurfaceMotion(scope) }
                val playback by controller.state.collectAsStateWithLifecycle()
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                    MaterialTheme {
                        if (playback.isActive) PlaybackSurface(motion, 0.dp) { position, expand, handle ->
                            AudioPlayerScreen(
                                controller = controller,
                                position = position,
                                onExpand = expand,
                                dragHandle = handle,
                                onCollapse = { motion.settle(MiniPose) },
                                onViewOriginalText = { _, _, _ -> }
                            )
                        }
                    }
                }
            }
            val surface = compose.onNodeWithTag("playback_surface")
            val dock = surface.getUnclippedBoundsInRoot()
            compose.onNodeWithTag("playback_open_player").performTouchInput { click(center) }
            val preview = surface.getUnclippedBoundsInRoot()
            assertTrue(preview.top < dock.top)
            assertTrue(preview.bottom - preview.top > 84.dp)
            compose.onNodeWithTag("playback_expand").performClick()
            assertTrue(surface.getUnclippedBoundsInRoot().top < preview.top)
            compose.onAllNodesWithTag("player_book_artwork", useUnmergedTree = true).assertCountEquals(1)
            compose.onAllNodesWithTag("player_play_pause_button").assertCountEquals(1)
            compose.onNodeWithTag("player_book_title").assertTextEquals("回声书")
            compose.onNodeWithText("00:42 / 02:00").assertExists()
            compose.onNodeWithTag("player_mode_lyrics").assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
            compose.onNodeWithText("第一段正文").assertExists()

            compose.runOnUiThread {
                controller.setStateForTest { it.copy(bookId = "second", bookTitle = "夜航书", audioPositionMs = 15_000) }
            }
            compose.onNodeWithTag("player_book_title").assertTextEquals("夜航书")
            compose.onNodeWithText("00:15 / 02:00").assertExists()
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

            assertEquals(dock, surface.getUnclippedBoundsInRoot())
            compose.onNodeWithTag("player_book_title", useUnmergedTree = true).assertTextEquals("夜航书")
            assertEquals(15_000L, controller.state.value.audioPositionMs)

            compose.runOnUiThread {
                fontScale = 2f
                controller.setStateForTest { it.copy(isBuffering = true) }
            }
            compose.onNodeWithTag("player_play_pause_button")
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionEquals("开始朗读")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "正在缓冲"))
            compose.onNodeWithTag("playback_expand").performClick()
            compose.onNodeWithTag("playback_expand").performClick()
            compose.onNodeWithTag("player_stop_dismiss_button").performClick()
            surface.assertDoesNotExist()
        } finally {
            compose.runOnUiThread { controller.stopAndDismiss() }
            compose.waitUntil(timeoutMillis = 10_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                progressJobs.all { it.isCompleted }
            }
            controller.setProgressWriteJobObserverForTest(null)
            db.close()
        }
    }

    @Test
    fun zeroAnimatorScaleSettlesWithUsableControls() {
        animationScale = 0f
        compose.setContent {
            val scope = rememberCoroutineScope()
            val motion = remember(scope) { SurfaceMotion(scope) }
            MaterialTheme {
                PlaybackSurface(motion, 0.dp) { _, expand, handle ->
                    Button(onClick = expand, modifier = handle.size(48.dp).testTag("test_handle")) {
                        Text("展开")
                    }
                }
            }
        }
        val surface = compose.onNodeWithTag("playback_surface")
        val dock = surface.getUnclippedBoundsInRoot()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("test_handle").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertTrue(surface.getUnclippedBoundsInRoot().top < dock.top)
        compose.onNodeWithTag("test_handle").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun draggingUpAndDownReusesTheSameSurface() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val motion = remember(scope) { SurfaceMotion(scope) }
            MaterialTheme {
                PlaybackSurface(motion, 0.dp) { _, _, handle ->
                    Box(handle.size(64.dp).testTag("test_handle"))
                }
            }
        }
        val surface = compose.onNodeWithTag("playback_surface")
        val dock = surface.getUnclippedBoundsInRoot()
        val handle = compose.onNodeWithTag("test_handle")
        handle.performTouchInput { swipe(center, center + Offset(0f, -340.dp.toPx()), durationMillis = 500) }
        assertTrue(surface.getUnclippedBoundsInRoot().top < dock.top)
        handle.performTouchInput { swipe(center, center + Offset(0f, 340.dp.toPx()), durationMillis = 500) }
        assertEquals(dock, surface.getUnclippedBoundsInRoot())
    }
    @Test
    fun bookDetailsAndReaderRetainOneSessionAndListenUsesTheSameWork() {
        var listened: String? = null
        compose.setContent {
            val scope = rememberCoroutineScope()
            val bookSurface = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            val anchors = remember { BookAnchors() }
            LaunchedEffect(bookSurface) {
                bookSurface.open(BookEntity(id = "first", title = "回声书"), null, null, null, false, true)
            }
            MaterialTheme {
                BookSurface(bookSurface, anchors, true, 0.dp, onListen = { listened = it }) { request, back ->
                    var paragraph by remember(request.session) { mutableIntStateOf(0) }
                    androidx.compose.foundation.layout.Column {
                        Button(onClick = { paragraph++ }) { Text("下一段") }
                        Text("段落 $paragraph")
                        Button(onClick = back) { Text("返回详情") }
                    }
                }
            }
        }
        compose.onNodeWithTag("book_surface_listen").performClick()
        compose.runOnIdle { assertEquals("first", listened) }
        compose.onNodeWithTag("book_surface_read").performClick()
        compose.onNodeWithText("下一段").performClick()
        compose.onNodeWithText("返回详情").performClick()
        compose.onNodeWithTag("book_surface_read").performClick()
        compose.onNodeWithText("段落 1").assertExists()
    }

    @Test
    fun bookButtonAndRightSwipeShareTheHardcoverTurnAndBackCanInterrupt() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val book = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            val anchors = remember { BookAnchors() }
            LaunchedEffect(book) {
                book.open(BookEntity(id = "turn", title = "翻页测试"), null, null, null, false, true)
            }
            MaterialTheme {
                BookSurface(book, anchors, false, 0.dp, onListen = {}) { _, _ ->
                    Text("正文", Modifier.testTag("turned_reader"))
                }
            }
        }
        val read = compose.onNodeWithTag("book_surface_read")
        val hardcover = compose.onNodeWithTag("book_turn_hardcover", useUnmergedTree = true)
        compose.mainClock.autoAdvance = false
        read.performClick()
        read.performClick()
        compose.mainClock.advanceTimeBy(180)
        hardcover.assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(700)
        read.assertExists()
        hardcover.assertDoesNotExist()

        compose.onNodeWithTag("book_detail_gesture_handle").performTouchInput {
            swipe(center, center + Offset(110.dp.toPx(), 4.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(180)
        hardcover.assertExists()
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithTag("turned_reader").assertExists()
        hardcover.assertDoesNotExist()
    }

    @Test
    fun diagonalOnArtworkDoesNotNavigateAndCleanUpSwipeSelectsListeningOnce() {
        var listens = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            val book = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            val anchors = remember { BookAnchors() }
            LaunchedEffect(book) {
                book.open(BookEntity(id = "gesture", title = "方向测试"), null, null, null, false, true)
            }
            MaterialTheme {
                BookSurface(book, anchors, true, 0.dp, onListen = { listens++ }) { _, _ ->
                    Text("不该打开的正文")
                }
            }
        }
        val cover = compose.onNodeWithTag("book_surface_cover", useUnmergedTree = true)
        cover.performTouchInput { swipe(center, center + Offset(105.dp.toPx(), -105.dp.toPx())) }
        compose.runOnIdle { assertEquals(0, listens) }
        compose.onNodeWithText("不该打开的正文").assertDoesNotExist()
        cover.performTouchInput { swipe(center, center + Offset(0f, -105.dp.toPx())) }
        compose.runOnIdle { assertEquals(1, listens) }
        compose.onNodeWithTag("book_surface_read").assertExists()
    }

    @Test
    fun savedBookDestinationRestoresReaderWithoutReplayingHardcover() {
        val title = BookEntity(id = "restore", title = "恢复测试")
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val book = rememberBookSurfaceState(listOf(title))
            val anchors = remember { BookAnchors() }
            MaterialTheme {
                if (!book.visible) Button(onClick = { book.open(title, null, null, null, true, true) }) {
                    Text("打开书目")
                }
                BookSurface(book, anchors, true, 0.dp, onListen = {}) { _, _ ->
                    Text("恢复的正文")
                }
            }
        }
        compose.onNodeWithText("打开书目").performClick()
        compose.onNodeWithTag("book_surface_read").performClick()
        compose.onNodeWithText("恢复的正文").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("恢复的正文").assertExists()
        compose.onNodeWithTag("book_turn_hardcover").assertDoesNotExist()
    }

}
