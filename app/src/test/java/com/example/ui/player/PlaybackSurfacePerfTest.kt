package com.example.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.ui.motion.FullPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.PreviewPose
import com.example.ui.motion.SurfaceMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp")
class PlaybackSurfacePerfTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = 1f
        }
    )

    @Test
    fun measurePlaybackSurfaceCallbackAndHandleIdentityChurn() {
        compose.mainClock.autoAdvance = false

        val tracker = IdentityTracker()
        lateinit var motion: SurfaceMotion

        compose.setContent {
            val scope = rememberCoroutineScope()
            val surfaceMotion = remember(scope) { SurfaceMotion(scope, initial = MiniPose) }
            motion = surfaceMotion
            PlaybackSurface(
                motion = surfaceMotion,
                dockInset = 64.dp,
            ) { position, onExpand, handle ->
                PlaybackSurfaceFixtureContent(
                    position = position,
                    onExpand = onExpand,
                    handle = handle,
                    tracker = tracker,
                )
            }
        }

        compose.mainClock.advanceTimeBy(FRAME_MS)
        compose.waitForIdle()

        // Verify initial Mini boundary
        assertEquals(MiniPose, motion.position, POSE_EPSILON)
        assertEquals(MiniPose, motion.destination, POSE_EPSILON)
        assertNotNull("Expected initial onExpand reference", tracker.initialExpand)
        assertNotNull("Expected initial dragHandle reference", tracker.initialHandle)

        val miniBounds = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
        val miniHeight = miniBounds.bottom - miniBounds.top
        val miniWidth = miniBounds.right - miniBounds.left
        assertTrue("Expected positive mini surface width, was $miniWidth", miniWidth > 0.dp)
        assertTrue(
            "Expected mini surface height near dock height, was $miniHeight",
            miniHeight >= 80.dp && miniHeight <= 90.dp,
        )

        // Mini -> Preview via PlaybackSurface's existing onExpand callback
        compose.onNodeWithTag(EXPAND_TRIGGER_TAG).performClick()
        val miniToPreview = advanceFixedFrames(motion)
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

        // Preview -> Full via PlaybackSurface's existing onExpand callback
        compose.onNodeWithTag(EXPAND_TRIGGER_TAG).performClick()
        val previewToFull = advanceFixedFrames(motion)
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

        // Full -> Mini via actual SurfaceMotion animation
        compose.runOnUiThread { motion.settle(MiniPose) }
        val fullToMini = advanceFixedFrames(motion)
        assertTrue(
            "Expected sampled intermediate frames in Full->Mini",
            fullToMini.any { it > MiniPose + 0.05f && it < FullPose - 0.05f },
        )
        assertEquals(MiniPose, motion.position, POSE_EPSILON)
        assertEquals(MiniPose, motion.destination, POSE_EPSILON)

        val finalMiniBounds = compose.onNodeWithTag("playback_surface").getUnclippedBoundsInRoot()
        val finalMiniHeight = finalMiniBounds.bottom - finalMiniBounds.top
        assertEquals(miniHeight.value, finalMiniHeight.value, 2f)

        println(
            "PERF_PLAYER_CALLBACKS " +
                "expand_changes=${tracker.expandChanges} " +
                "handle_changes=${tracker.handleChanges} " +
                "samples=${tracker.samples} " +
                "distinct_positions=${tracker.distinctPositionCount}"
        )

        assertTrue("Expected positive sample count", tracker.samples > 0)
        assertTrue(
            "Expected at least 20 distinct sampled positions across transitions, was ${tracker.distinctPositionCount}",
            tracker.distinctPositionCount >= 20,
        )
        assertTrue("Expected non-negative expand_changes", tracker.expandChanges >= 0)
        assertTrue("Expected non-negative handle_changes", tracker.handleChanges >= 0)
        assertTrue("Expected expand_changes <= 2, was ${tracker.expandChanges}", tracker.expandChanges <= 2)
        assertTrue("Expected handle_changes <= 10, was ${tracker.handleChanges}", tracker.handleChanges <= 10)
    }

    private fun advanceFixedFrames(
        motion: SurfaceMotion,
        frames: Int = TRANSITION_FRAMES,
    ): List<Float> {
        val sampledPositions = ArrayList<Float>(frames)
        repeat(frames) {
            compose.mainClock.advanceTimeBy(FRAME_MS)
            compose.waitForIdle()
            sampledPositions.add(motion.position)
        }
        return sampledPositions
    }

    @Stable
    private class IdentityTracker {
        var initialExpand: (() -> Unit)? = null
            private set
        private var lastExpand: (() -> Unit)? = null
        var expandChanges: Int = 0
            private set

        var initialHandle: Modifier? = null
            private set
        private var lastHandle: Modifier? = null
        var handleChanges: Int = 0
            private set

        var samples: Int = 0
            private set

        private val sampledPositions = LinkedHashSet<Float>()
        val distinctPositionCount: Int
            get() = sampledPositions.size

        fun record(position: Float, onExpand: () -> Unit, handle: Modifier) {
            samples++
            sampledPositions.add(position)
            if (initialExpand == null) {
                initialExpand = onExpand
                lastExpand = onExpand
            } else if (lastExpand !== onExpand) {
                expandChanges++
                lastExpand = onExpand
            }
            if (initialHandle == null) {
                initialHandle = handle
                lastHandle = handle
            } else if (lastHandle !== handle) {
                handleChanges++
                lastHandle = handle
            }
        }
    }

    @Composable
    private fun PlaybackSurfaceFixtureContent(
        position: Float,
        onExpand: () -> Unit,
        handle: Modifier,
        tracker: IdentityTracker,
    ) {
        SideEffect {
            tracker.record(position, onExpand, handle)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(handle)
                .testTag(FIXTURE_CONTENT_TAG),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(onClick = onExpand)
                    .testTag(EXPAND_TRIGGER_TAG),
            )
        }
    }

    private companion object {
        private const val FRAME_MS = 16L
        private const val TRANSITION_FRAMES = 24
        private const val POSE_EPSILON = 0.001f
        private const val FIXTURE_CONTENT_TAG = "playback_fixture_content"
        private const val EXPAND_TRIGGER_TAG = "playback_expand_trigger"
    }
}
