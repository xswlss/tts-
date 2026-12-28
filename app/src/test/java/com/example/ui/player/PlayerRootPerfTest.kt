package com.example.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import com.example.audio.AudioPlaybackMode
import com.example.audio.AudioPlaybackState
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import com.example.ui.motion.FullPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.PreviewPose
import com.example.ui.motion.SurfaceMotion
import com.example.ui.screens.AudioPlayerScreen
import java.util.concurrent.Executor
import kotlin.math.abs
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
class PlayerRootPerfTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = 1f
        }
    )

    private val basePlaybackState = AudioPlaybackState(
        isActive = true,
        bookId = "guide_1",
        bookTitle = "内置使用指南 · 性能基线",
        bookAuthor = "测试作者",
        chapterTitle = "第一章 过渡性能",
        paragraphs = listOf("第一段正文", "第二段正文", "第三段正文"),
        playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
        audioPositionMs = 42_000L,
        audioDurationMs = 120_000L,
        multiVoiceActive = true,
        activeSpeakerName = "旁白"
    )

    @Test
    fun measureAudioPlayerScreenRootCompositionsAcrossPoseTransitions() {
        compose.mainClock.autoAdvance = false

        val context = compose.activity.applicationContext
        val directExecutor = Executor { it.run() }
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

        var rootCompositions = 0
        val probe: () -> Unit = { rootCompositions++ }
        lateinit var motion: SurfaceMotion

        try {
            controller.setStateForTest { basePlaybackState }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val surfaceMotion = remember(scope) { SurfaceMotion(scope, initial = MiniPose) }
                motion = surfaceMotion
                val positionProvider = remember(surfaceMotion) { { surfaceMotion.position } }
                val onCollapse = remember(surfaceMotion) { { surfaceMotion.settle(MiniPose) } }
                val onViewOriginalText = remember { { _: String, _: Int, _: Int -> } }
                val playback by controller.state.collectAsStateWithLifecycle()
                MaterialTheme {
                    if (playback.isActive) {
                        PlaybackSurface(
                            motion = surfaceMotion,
                            dockInset = 64.dp,
                        ) { _, onExpand, handle ->
                            AudioPlayerScreen(
                                controller = controller,
                                onCollapse = onCollapse,
                                onExpand = onExpand,
                                dragHandle = handle,
                                positionProvider = positionProvider,
                                compositionProbe = probe,
                                onViewOriginalText = onViewOriginalText,
                            )
                        }
                    }
                }
            }

            compose.mainClock.advanceTimeBy(FRAME_MS)
            compose.waitForIdle()

            val initialCount = rootCompositions
            assertTrue("Expected positive initial root compositions, was $initialCount", initialCount > 0)
            assertEquals(MiniPose, motion.position, POSE_EPSILON)
            assertEquals(MiniPose, motion.destination, POSE_EPSILON)

            val miniBounds = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
            val miniWidth = miniBounds.right - miniBounds.left
            val miniHeight = miniBounds.bottom - miniBounds.top
            assertTrue("Expected positive mini surface width, was $miniWidth", miniWidth > 0.dp)
            assertTrue(
                "Expected mini surface height near dock height, was $miniHeight",
                miniHeight >= 80.dp && miniHeight <= 90.dp,
            )
            assertTrue(
                "Expected book title in Mini state",
                compose.onAllNodesWithText(basePlaybackState.bookTitle, substring = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )

            // Mini -> Preview
            val beforePreview = rootCompositions
            compose.runOnUiThread { motion.settle(PreviewPose) }
            val miniToPreview = advanceFixedFrames(motion, PreviewPose)
            val miniToPreviewCount = rootCompositions - beforePreview
            assertTrue(
                "Expected sampled intermediate frames in Mini->Preview",
                miniToPreview.any { it > MiniPose + 0.05f && it < PreviewPose - 0.05f },
            )
            assertEquals(PreviewPose, motion.position, POSE_EPSILON)
            assertEquals(PreviewPose, motion.destination, POSE_EPSILON)

            val previewBounds = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
            val previewHeight = previewBounds.bottom - previewBounds.top
            assertTrue(
                "Expected preview height ($previewHeight) taller than mini ($miniHeight)",
                previewHeight > miniHeight + 100.dp,
            )
            assertTrue(
                "Expected book title in Preview state",
                compose.onAllNodesWithText(basePlaybackState.bookTitle, substring = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )

            // Preview -> Full
            val beforeFull = rootCompositions
            compose.runOnUiThread { motion.settle(FullPose) }
            val previewToFull = advanceFixedFrames(motion, FullPose)
            val previewToFullCount = rootCompositions - beforeFull
            assertTrue(
                "Expected sampled intermediate frames in Preview->Full",
                previewToFull.any { it > PreviewPose + 0.05f && it < FullPose - 0.05f },
            )
            assertEquals(FullPose, motion.position, POSE_EPSILON)
            assertEquals(FullPose, motion.destination, POSE_EPSILON)

            val fullBounds = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
            val fullHeight = fullBounds.bottom - fullBounds.top
            assertTrue(
                "Expected full height ($fullHeight) taller than preview ($previewHeight)",
                fullHeight > previewHeight + 100.dp,
            )
            assertTrue(
                "Expected player_mode_cover in Full state",
                compose.onAllNodesWithTag("player_mode_cover", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                "Expected player_mode_lyrics in Full state",
                compose.onAllNodesWithTag("player_mode_lyrics", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )

            // Full -> Mini
            val beforeMini = rootCompositions
            compose.runOnUiThread { motion.settle(MiniPose) }
            val fullToMini = advanceFixedFrames(motion, MiniPose)
            val fullToMiniCount = rootCompositions - beforeMini
            assertTrue(
                "Expected sampled intermediate frames in Full->Mini",
                fullToMini.any { it > MiniPose + 0.05f && it < FullPose - 0.05f },
            )
            assertEquals(MiniPose, motion.position, POSE_EPSILON)
            assertEquals(MiniPose, motion.destination, POSE_EPSILON)

            val returnMiniBounds = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
            val returnMiniHeight = returnMiniBounds.bottom - returnMiniBounds.top
            assertTrue(
                "Expected return mini height ($returnMiniHeight) close to initial ($miniHeight)",
                abs(returnMiniHeight.value - miniHeight.value) <= 2f,
            )

            val totalCount = rootCompositions
            val transitionCount = miniToPreviewCount + previewToFullCount + fullToMiniCount
            println(
                "PERF_PLAYER_ROOT samples=$totalCount initial=$initialCount transitions=$transitionCount " +
                    "miniToPreview=$miniToPreviewCount previewToFull=$previewToFullCount fullToMini=$fullToMiniCount"
            )
            assertTrue("Expected positive root composition count, was $totalCount", totalCount > 0)
            assertTrue("Expected player root compositions <= 16, was $totalCount", totalCount <= 16)
            // Trace actual bounds and semantics with the same provider-driven fixture, after the counted sweep.
            val checkpoints = listOf(
                0f, .04f, .08f, .14f, .24f, .319f, .321f, .36f, .38f, .44f, .52f,
                .54f, .62f, .64f, .66f, .839f, .841f, .86f, .92f, .94f, .96f, 1f
            )
            for (checkpoint in checkpoints) {
                compose.runOnUiThread { motion.settle(checkpoint, immediate = true) }
                repeat(3) {
                    compose.mainClock.advanceTimeBy(FRAME_MS)
                    compose.waitForIdle()
                }
                val tags = listOf("playback_surface", "player_book_artwork", "player_play_pause_button")
                val bounds = tags.map { tag ->
                    val rect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
                    listOf(rect.left.value, rect.top.value, rect.right.value, rect.bottom.value)
                        .joinToString(",") { java.lang.String.format(java.util.Locale.ROOT, "%.2f", it) }
                }
                val gates = listOf("player_mode_cover", "player_mode_lyrics", "playback_expand")
                    .map { tag -> compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size }
                println("PERF_PLAYER_GEOMETRY pos=$checkpoint surface=${bounds[0]} art=${bounds[1]} play=${bounds[2]} semantic=${gates.joinToString(",")}")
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

    private fun advanceFixedFrames(motion: SurfaceMotion, targetPose: Float): List<Float> {
        val samples = ArrayList<Float>(MAX_FRAMES)
        var settledFrames = 0
        for (frame in 0 until MAX_FRAMES) {
            compose.mainClock.advanceTimeBy(FRAME_MS)
            compose.waitForIdle()
            val pos = motion.position
            samples.add(pos)
            if (abs(pos - targetPose) <= POSE_EPSILON && abs(motion.destination - targetPose) <= POSE_EPSILON) {
                settledFrames++
                if (settledFrames >= SETTLED_CONFIRM_FRAMES) break
            } else {
                settledFrames = 0
            }
        }
        return samples
    }

    private companion object {
        const val FRAME_MS = 16L
        const val MAX_FRAMES = 180
        const val SETTLED_CONFIRM_FRAMES = 3
        const val POSE_EPSILON = 0.01f
    }
}
