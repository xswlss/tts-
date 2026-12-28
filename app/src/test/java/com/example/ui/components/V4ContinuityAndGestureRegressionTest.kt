package com.example.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import com.example.audio.AudioPlaybackMode
import com.example.audio.AudioPlaybackState
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import com.example.ui.book.BookAnchors
import com.example.ui.book.BookSurface
import com.example.ui.book.BookSurfaceState
import com.example.ui.book.BookTurnDuration
import com.example.ui.book.bookTurnPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.SurfaceMotion
import com.example.ui.player.PlaybackSurface
import com.example.ui.screens.AudioPlayerScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp")
class V4ContinuityAndGestureRegressionTest {

    private var animationScale by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = animationScale
        }
    )

    private val basePlaybackState = AudioPlaybackState(
        isActive = true,
        bookId = "guide_1",
        bookTitle = "内置使用指南 · 连续性测试",
        bookAuthor = "测试作者",
        chapterTitle = "第一章 过渡连续性",
        paragraphs = listOf("第一段正文", "第二段正文", "第三段正文"),
        playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
        audioPositionMs = 42_000L,
        audioDurationMs = 120_000L,
        multiVoiceActive = true,
        activeSpeakerName = "旁白"
    )

    @Test
    fun playerExpansionIsContinuousAcross32Percent84PercentAndAllRampBoundaries() {
        val context = compose.activity.applicationContext
        val directExecutor = java.util.concurrent.Executor { it.run() }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(directExecutor)
            .setTransactionExecutor(directExecutor)
            .build()
        val controller = TtsPlaybackController(
            context,
            BookRepository(context, db, UserPreferencesRepository(context), McpApiClient())
        )
        val progressJobs = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Job>()
        controller.setProgressWriteJobObserverForTest { progressJobs.add(it) }
        lateinit var motionRef: SurfaceMotion
        try {
            controller.setStateForTest { basePlaybackState }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val motion = remember(scope) { SurfaceMotion(scope) }
                motionRef = motion
                val playback by controller.state.collectAsStateWithLifecycle()
                MaterialTheme {
                    if (playback.isActive) {
                        PlaybackSurface(motion, 0.dp) { position, expand, handle ->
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

            data class Sample(
                val pos: Float,
                val surfaceTop: Float,
                val artLeft: Float,
                val artTop: Float,
                val artWidth: Float,
                val artHeight: Float,
                val playLeft: Float,
                val playTop: Float,
            )

            fun sampleAt(pos: Float): Sample {
                compose.runOnUiThread { motionRef.settle(pos, immediate = true) }
                compose.waitForIdle()
                val surface = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
                val art = compose.onNodeWithTag("player_book_artwork", useUnmergedTree = true).getUnclippedBoundsInRoot()
                val play = compose.onNodeWithTag("player_play_pause_button").getUnclippedBoundsInRoot()
                return Sample(
                    pos = pos,
                    surfaceTop = surface.top.value,
                    artLeft = art.left.value,
                    artTop = art.top.value,
                    artWidth = (art.right - art.left).value,
                    artHeight = (art.bottom - art.top).value,
                    playLeft = play.left.value,
                    playTop = play.top.value,
                )
            }

            val criticalPairs = listOf(
                0.079f to 0.081f,
                0.319f to 0.321f,
                0.439f to 0.441f,
                0.539f to 0.541f,
                0.619f to 0.621f,
                0.659f to 0.661f,
                0.839f to 0.841f,
                0.919f to 0.921f,
                0.959f to 0.961f,
            )

            for ((a, b) in criticalPairs) {
                val sa = sampleAt(a)
                val sb = sampleAt(b)
                val dArtW = abs(sb.artWidth - sa.artWidth)
                val dArtH = abs(sb.artHeight - sa.artHeight)
                val dArtTop = abs(sb.artTop - sa.artTop)
                val dArtLeft = abs(sb.artLeft - sa.artLeft)
                val dPlayLeft = abs(sb.playLeft - sa.playLeft)
                val dPlayTop = abs(sb.playTop - sa.playTop)
                println(
                    "PLAYER_STEP $a->$b: surfaceTop=${sa.surfaceTop}->${sb.surfaceTop}, " +
                        "artW=${sa.artWidth}->${sb.artWidth} (d=$dArtW), " +
                        "artTop=${sa.artTop}->${sb.artTop} (d=$dArtTop), " +
                        "playLeft=${sa.playLeft}->${sb.playLeft} (d=$dPlayLeft), " +
                        "playTop=${sa.playTop}->${sb.playTop} (d=$dPlayTop)"
                )
                assertTrue("artWidth jumped $dArtW dp across $a->$b", dArtW < 3.5f)
                assertTrue("artHeight jumped $dArtH dp across $a->$b", dArtH < 4.5f)
                assertTrue("artTop jumped $dArtTop dp across $a->$b", dArtTop < 4.0f)
                assertTrue("artLeft jumped $dArtLeft dp across $a->$b", dArtLeft < 3.5f)
                assertTrue("playLeft jumped $dPlayLeft dp across $a->$b", dPlayLeft < 3.5f)
                assertTrue("playTop jumped $dPlayTop dp across $a->$b", dPlayTop < 4.0f)
            }

            // Full sweep every 0.05 to verify no hidden visual breakpoint anywhere in [0, 1]
            var prev = sampleAt(0f)
            for (step in 1..20) {
                val cur = sampleAt(step / 20f)
                assertTrue(
                    "artWidth jumped across ${prev.pos}->${cur.pos}: ${prev.artWidth}->${cur.artWidth}",
                    abs(cur.artWidth - prev.artWidth) < 18f
                )
                assertTrue(
                    "playLeft jumped across ${prev.pos}->${cur.pos}: ${prev.playLeft}->${cur.playLeft}",
                    abs(cur.playLeft - prev.playLeft) < 12f
                )
                prev = cur
            }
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
    fun hardcoverTurnReversesContinuouslyWhenInterruptedAt10_30_50_80Percent() {
        lateinit var stateRef: BookSurfaceState
        val mountedSessions = mutableSetOf<Long>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val book = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            stateRef = book
            val anchors = remember { BookAnchors() }
            LaunchedEffect(book) {
                book.open(
                    BookEntity(id = "interrupt_test", title = "中断测试", currentChapterIndex = 1),
                    null, null, null, false, true
                )
            }
            MaterialTheme {
                BookSurface(book, anchors, false, 0.dp, onListen = {}) { req, _ ->
                    mountedSessions += req.session
                    Text("正文内容", Modifier.testTag("turned_reader"))
                }
            }
        }

        compose.waitForIdle()
        val read = compose.onNodeWithTag("book_surface_read")
        val hardcover = compose.onNodeWithTag("book_turn_hardcover", useUnmergedTree = true)
        val percentages = listOf(10, 30, 50, 80)

        compose.mainClock.autoAdvance = false
        for (pct in percentages) {
            read.performClick()
            compose.mainClock.advanceTimeByFrame()
            val targetMs = (BookTurnDuration * pct / 100L).coerceAtLeast(32L)
            compose.mainClock.advanceTimeBy(targetMs)
            compose.waitForIdle()

            val posAtInterrupt = stateRef.readerTurn.position
            val poseAtInterrupt = bookTurnPose(posAtInterrupt)
            println("INTERRUPT_${pct}%: pos=$posAtInterrupt rotY=${poseAtInterrupt.rotationY} travel=${poseAtInterrupt.travel}")
            assertTrue("Expected mid-turn progress at $pct%, got $posAtInterrupt", posAtInterrupt in 0.06f..0.96f)
            assertTrue("Expected active flight travel at $pct%, got ${poseAtInterrupt.travel}", poseAtInterrupt.travel > 0.02f)
            assertTrue("Expected active 3D hinge rotation at $pct%, got ${poseAtInterrupt.rotationY}", poseAtInterrupt.rotationY < -0.5f)
            if (pct >= 30) {
                assertTrue("Expected deep 3D hardcover swing at $pct%, got ${poseAtInterrupt.rotationY}", poseAtInterrupt.rotationY < -20f)
            }
            hardcover.assertExists()
            compose.onAllNodesWithTag("book_turn_hardcover", useUnmergedTree = true).assertCountEquals(1)

            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeByFrame()
            val posImmediatelyAfterBack = stateRef.readerTurn.position
            assertTrue(
                "Reverse jump detected at $pct%: $posAtInterrupt -> $posImmediatelyAfterBack",
                abs(posImmediatelyAfterBack - posAtInterrupt) < 0.08f
            )

            compose.mainClock.advanceTimeBy(32)
            assertTrue(
                "Turn should move backward after Back at $pct%: before=$posAtInterrupt now=${stateRef.readerTurn.position}",
                stateRef.readerTurn.position < posAtInterrupt
            )

            compose.mainClock.advanceTimeBy(750)
            compose.waitForIdle()
            assertEquals(0f, stateRef.readerTurn.position, 0.001f)
            assertFalse(stateRef.reading)
            read.assertExists()
            hardcover.assertDoesNotExist()
        }
        assertEquals("Should retain single reader session across interrupts", 1, mountedSessions.size)
    }

    @Test
    fun rapidDoubleTap55msApartOpensSingleHardcoverAndSingleReaderSession() {
        var readerRenderSessions by mutableIntStateOf(0)
        val seenSessions = mutableSetOf<Long>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val book = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            val anchors = remember { BookAnchors() }
            LaunchedEffect(book) {
                book.open(BookEntity(id = "rapid", title = "连点测试"), null, null, null, false, true)
            }
            MaterialTheme {
                BookSurface(book, anchors, false, 0.dp, onListen = {}) { req, _ ->
                    if (seenSessions.add(req.session)) readerRenderSessions++
                    Text("正文", Modifier.testTag("rapid_reader"))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val read = compose.onNodeWithTag("book_surface_read")
        read.performClick()
        compose.mainClock.advanceTimeBy(55)
        // Second tap hits the mid-turn touch blocker / reading guard and must not duplicate sessions
        compose.onNodeWithTag("book_surface").performTouchInput {
            down(center)
            up()
        }
        compose.mainClock.advanceTimeBy(160)
        compose.onAllNodesWithTag("book_turn_hardcover", useUnmergedTree = true).assertCountEquals(1)
        compose.mainClock.advanceTimeBy(600)
        compose.onAllNodesWithTag("rapid_reader").assertCountEquals(1)
        compose.onNodeWithTag("book_turn_hardcover", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(1, readerRenderSessions)
    }

    @Test
    fun edgeSwipePreservesSystemBackAndLongDescriptionScrollDoesNotTriggerListenOrRead() {
        var listens = 0
        lateinit var stateRef: BookSurfaceState
        val longDescription = (1..36).joinToString("\n") { "第 $it 段长简介正文内容，用于验证详情页纵向滚动流畅且不被听书手势误抢。" }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val book = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            stateRef = book
            val anchors = remember { BookAnchors() }
            LaunchedEffect(book) {
                book.open(
                    BookEntity(id = "long_desc", title = "长简介测试", description = longDescription),
                    null, null, null, false, true
                )
            }
            MaterialTheme {
                BookSurface(book, anchors, false, 0.dp, onListen = { listens++ }) { _, _ ->
                    Text("正文", Modifier.testTag("desc_reader"))
                }
            }
        }
        compose.waitForIdle()

        // 1. System edge swipe from x = 8.dp (within 24.dp left edge) must NOT trigger read turn
        compose.onNodeWithTag("book_surface").performTouchInput {
            swipe(Offset(8.dp.toPx(), centerY), Offset(160.dp.toPx(), centerY), durationMillis = 220)
        }
        compose.waitForIdle()
        assertFalse("Left edge swipe must not trigger hardcover read turn", stateRef.reading)

        // 2. Vertical drag on long description below cover must scroll description without triggering listen/read
        val descNode = compose.onNodeWithText(longDescription)
        val beforeScrollTop = descNode.getUnclippedBoundsInRoot().top
        compose.onNodeWithTag("book_surface").performTouchInput {
            swipe(
                Offset(centerX, bottom - 100.dp.toPx()),
                Offset(centerX, bottom - 340.dp.toPx()),
                durationMillis = 240
            )
        }
        compose.waitForIdle()
        val afterScrollTop = descNode.getUnclippedBoundsInRoot().top
        assertTrue(
            "Long description should scroll upward (before=$beforeScrollTop, after=$afterScrollTop)",
            afterScrollTop < beforeScrollTop - 40.dp
        )
        assertEquals("Scrolling long description must not trigger listen", 0, listens)
        assertFalse("Scrolling long description must not trigger read", stateRef.reading)

        // 3. Even after cover has scrolled off-screen, swiping up in the scrolled description area must NOT trigger listen
        compose.onNodeWithTag("book_surface").performTouchInput {
            swipe(
                Offset(centerX, 260.dp.toPx()),
                Offset(centerX, 110.dp.toPx()),
                durationMillis = 220
            )
        }
        compose.waitForIdle()
        assertEquals("Scrolled-away cover area must not falsely trigger listen", 0, listens)

        // 4. Clean right swipe on detail body triggers the shared 3D hardcover turn
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("book_surface").performTouchInput {
            swipe(
                Offset(90.dp.toPx(), centerY),
                Offset(230.dp.toPx(), centerY + 6.dp.toPx()),
                durationMillis = 200
            )
        }
        compose.mainClock.advanceTimeBy(180)
        compose.onNodeWithTag("book_turn_hardcover", useUnmergedTree = true).assertExists()
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithTag("desc_reader").assertExists()
        compose.onNodeWithTag("book_turn_hardcover", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun reducedMotionSettlesRightSwipeUpSwipeAndBackCleanly() {
        animationScale = 0f
        var listens = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            val book = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
            val anchors = remember { BookAnchors() }
            LaunchedEffect(book) {
                book.open(BookEntity(id = "reduced", title = "减少动画测试"), null, null, null, false, true)
            }
            MaterialTheme {
                BookSurface(book, anchors, true, 0.dp, onListen = { listens++ }) { _, _ ->
                    Text("减少动画正文", Modifier.testTag("reduced_reader"))
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("book_surface_cover", useUnmergedTree = true).performTouchInput {
            swipe(center, center + Offset(0f, -105.dp.toPx()))
        }
        compose.runOnIdle { assertEquals(1, listens) }
        compose.onNodeWithTag("book_detail_gesture_handle").performTouchInput {
            swipe(center, center + Offset(110.dp.toPx(), 2.dp.toPx()))
        }
        compose.onNodeWithTag("reduced_reader").assertExists()
        compose.onNodeWithTag("book_turn_hardcover", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("book_surface_read").assertExists()
    }
}
