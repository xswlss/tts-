package com.example.audio.cleanup

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioPlaybackMode
import com.example.audio.ChapterTimelineAligner
import com.example.audio.EdgeChapterPlanner
import com.example.audio.EdgeSentenceCue
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartSegmentationPathRiskUnitTest {

    private fun makeController(): Pair<TtsPlaybackController, AppDatabase> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = UserPreferencesRepository(context)
        val repo = BookRepository(context, db, prefs, McpApiClient())
        return TtsPlaybackController(context, repo) to db
    }

    @Test
    fun configSignature_usesSegV2AndDiffersByPauseStrength() {
        val compact = SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.COMPACT)
        val relaxed = SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.RELAXED)
        assertTrue(compact.configSignature().isNotBlank())
        assertNotEquals(compact.configSignature(), relaxed.configSignature())
        assertEquals("", SmartSegmentationConfig(enabled = false).configSignature())
    }

    @Test
    fun engineCompatibility_reportsEdgeDoesNotSupportCustomPause() {
        assertFalse(SegmentationEngineCompatibility.supportsCustomPause(TtsEngineType.EDGE_TTS_PROXY))
        assertTrue(SegmentationEngineCompatibility.supportsCustomPause(TtsEngineType.AZURE_SPEECH))
        assertTrue(SegmentationEngineCompatibility.supportsCustomPause(TtsEngineType.SYSTEM_TTS))
        assertTrue(SegmentationEngineCompatibility.supportsCustomPause(TtsEngineType.CUSTOM_HTTP))
        assertTrue(SegmentationEngineCompatibility.formatBadge(TtsEngineType.EDGE_TTS_PROXY).contains("不支持自定义"))
    }

    @Test
    fun outOfOrderRepeatedSentencesAcrossAdjacentParagraphs_alignMonotonically() {
        val p0 = "走吧。走吧。别回头。"
        val p1 = "走吧。天亮了。"
        val plan = EdgeChapterPlanner.buildPlanFromSegments(
            segments = SpeechTextPipeline().prepareChapter(
                rawTitle = "第一章",
                rawParagraphs = listOf(p0, p1),
                config = TextCleanupConfig(enabled = false),
                bookId = "b_align",
                segmentationConfig = SmartSegmentationConfig(enabled = true)
            ).utteranceSegments
        )
        assertTrue(plan.isNotEmpty())
        val durations = LongArray(plan.size) { plan[it].estimatedDurationMs }
        val realCues = arrayOfNulls<List<EdgeSentenceCue>>(plan.size)
        // Only chunk 0 returns cues out of order relative to paragraph 1 fallback spans
        realCues[0] = plan[0].segments.mapIndexed { idx, seg ->
            EdgeSentenceCue(400L * idx, 400L * (idx + 1), seg.text)
        }
        val cues = EdgeChapterPlanner.buildChapterCues(plan, listOf(p0, p1), durations, realCues)
        val timeline = ChapterTimelineAligner.buildTimeline("第一章", listOf(p0, p1), cues, durations.sum())
        assertTrue(timeline.segments.isNotEmpty())
        for (i in 1 until timeline.segments.size) {
            assertTrue(timeline.segments[i].startMs >= timeline.segments[i - 1].startMs)
        }
    }

    @Test
    fun compactVsRelaxedPause_usesExactConfiguredDelayViaTestHook() = runBlocking {
        val (controller, db) = makeController()
        try {
            val recordedCompact = ArrayList<Long>()
            val recordedRelaxed = ArrayList<Long>()
            val paras = listOf("天亮了。雨停了。")

            controller.loadPreparedChapterForTest(
                bookId = "b_pause",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = paras,
                config = TextCleanupConfig(enabled = false),
                segmentationConfig = SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.COMPACT)
            )
            controller.setActiveSegmentIndexForTest(0)
            controller.setStateForTest { it.copy(isPlaying = true, playbackMode = AudioPlaybackMode.TTS_STREAM) }
            controller.pauseDelayForTest = { ms -> recordedCompact.add(ms) }
            controller.engineDispatchInterceptorForTest = { _, _, _, _, _ -> true }
            controller.triggerParagraphCompletedForTest()
            for (i in 0 until 20) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }

            controller.loadPreparedChapterForTest(
                bookId = "b_pause",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = paras,
                config = TextCleanupConfig(enabled = false),
                segmentationConfig = SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.RELAXED)
            )
            controller.setActiveSegmentIndexForTest(0)
            controller.setStateForTest { it.copy(isPlaying = true, playbackMode = AudioPlaybackMode.TTS_STREAM) }
            controller.pauseDelayForTest = { ms -> recordedRelaxed.add(ms) }
            controller.triggerParagraphCompletedForTest()
            for (i in 0 until 20) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }

            assertEquals(listOf(PauseStrength.COMPACT.sentencePauseMs.toLong()), recordedCompact)
            assertEquals(listOf(PauseStrength.RELAXED.sentencePauseMs.toLong()), recordedRelaxed)
            assertTrue(recordedRelaxed.first() > recordedCompact.first())
        } finally {
            db.close()
        }
    }

    @Test
    fun pauseDuringInterSegmentWait_advancesStateToNextSegmentWithoutReplayingFinishedOne() = runBlocking {
        val (controller, db) = makeController()
        try {
            val gate = CompletableDeferred<Unit>()
            val dispatched = ArrayList<String>()
            controller.loadPreparedChapterForTest(
                bookId = "b_wait",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = listOf("第一句结束。第二句开始。"),
                config = TextCleanupConfig(enabled = false),
                segmentationConfig = SmartSegmentationConfig(enabled = true)
            )
            controller.setActiveSegmentIndexForTest(0)
            controller.setStateForTest { it.copy(isPlaying = true, playbackMode = AudioPlaybackMode.TTS_STREAM) }
            controller.pauseDelayForTest = { gate.await() }
            controller.engineDispatchInterceptorForTest = { _, _, texts, _, _ ->
                dispatched.addAll(texts)
                true
            }

            controller.triggerParagraphCompletedForTest()
            // Even BEFORE the pause completes, activeSegmentIndex and highlight point at segment 1
            assertEquals(1, controller.getActiveSegmentIndexForTest())
            assertTrue(controller.state.value.activeHighlightStart > 0)

            // User pauses during the inter-segment silence wait
            controller.setStateForTest { it.copy(isPlaying = false) }
            gate.complete(Unit)
            for (i in 0 until 20) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }
            assertTrue("Must not dispatch while paused during wait", dispatched.isEmpty())

            // Resuming should speak segment 1 ("第二句开始。"), NOT replay segment 0
            controller.setStateForTest { it.copy(isPlaying = true) }
            controller.playCurrentParagraphForTest()
            for (i in 0 until 20) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }
            assertEquals(listOf("第二句开始。"), dispatched)
        } finally {
            db.close()
        }
    }

    @Test
    fun edgeToSystemMidParagraphFallback_selectsSegmentCoveringActiveHighlightStart() = runBlocking {
        val (controller, db) = makeController()
        try {
            val dispatched = ArrayList<String>()
            val text = "第一句在这里。第二句在这里。第三句在这里。"
            controller.loadPreparedChapterForTest(
                bookId = "b_fb",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = listOf(text),
                config = TextCleanupConfig(enabled = false),
                segmentationConfig = SmartSegmentationConfig(enabled = true)
            )
            val secondStart = text.indexOf("第二句")
            controller.setActiveSegmentIndexForTest(-1) // simulates Edge streaming session failure
            controller.setStateForTest {
                it.copy(
                    isPlaying = true,
                    playbackMode = AudioPlaybackMode.TTS_STREAM,
                    activeHighlightStart = secondStart,
                    activeHighlightEnd = secondStart + 7
                )
            }
            controller.engineDispatchInterceptorForTest = { _, _, texts, _, _ ->
                dispatched.addAll(texts)
                true
            }
            controller.playCurrentParagraphForTest(forceSystemFallback = true)
            for (i in 0 until 20) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }
            assertEquals(listOf("第二句在这里。"), dispatched)
        } finally {
            db.close()
        }
    }
}
