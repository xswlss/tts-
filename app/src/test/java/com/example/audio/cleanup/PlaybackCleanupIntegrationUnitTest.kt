package com.example.audio.cleanup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.ChapterTimelineAligner
import com.example.audio.EdgeChapterPlanner
import com.example.audio.TtsEngineManager
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.AppPreferences
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.ChapterAudioCueDto
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackCleanupIntegrationUnitTest {

    private val pipeline = SpeechTextPipeline()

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
    fun cacheKeyAndSpokenFingerprint_changeOnCleanupToggleWhileRawFingerprintUnchanged() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = TtsEngineManager(context)
        val prefs = AppPreferences()
        val prosody = ResolvedEdgeProsody.resolve(prefs.edgeTtsStyle, prefs.edgeTtsStyleIntensity, 0, 0, 0)
        val rawParas = listOf(
            "林凡缓缓睁开了双眼。",
            "（求月票！求推荐票！）",
            "远处传来一声清越剑鸣。"
        )
        val rawHash = ChapterContentFingerprint.computeFromParagraphs(rawParas)

        val offPrepared = pipeline.prepareChapter("第一章", rawParas, TextCleanupConfig(enabled = false), "b1")
        val onPrepared = pipeline.prepareChapter("第一章", rawParas, TextCleanupConfig(enabled = true), "b1")

        // Raw fingerprint MUST remain untouched
        assertEquals(rawHash, offPrepared.rawContentFingerprint)
        assertEquals(rawHash, onPrepared.rawContentFingerprint)

        // Spoken fingerprint MUST diverge when cleanup rules take effect
        assertNotEquals(offPrepared.spokenContentFingerprint, onPrepared.spokenContentFingerprint)

        val legacyKey = engine.edgeChapterCacheKey("b1", 0, rawParas, prefs, prosody)
        val offKey = engine.edgeChapterCacheKey("b1", 0, offPrepared.spokenParagraphsAligned, prefs, prosody, offPrepared.configSignature)
        val onKey = engine.edgeChapterCacheKey("b1", 0, onPrepared.spokenParagraphsAligned, prefs, prosody, onPrepared.configSignature)

        assertEquals(legacyKey, offKey)
        assertNotEquals(offKey, onKey)
    }

    @Test
    fun edgePlannerAndTimelineAligner_skipFilteredParagraphsAndPreserveOriginalIndices() {
        val rawParas = listOf(
            "上一章",
            "（求月票！）",
            "林凡推开古旧的木门。",
            "====================",
            "门后竟是一片星海。"
        )
        val prepared = pipeline.prepareChapter("第一章", rawParas, TextCleanupConfig(enabled = true), "b1")
        val plan = EdgeChapterPlanner.buildPlan(prepared.spokenParagraphsAligned, 0)
        assertEquals(1, plan.size)
        // Must retain exact ORIGINAL paragraph indices [2, 4]
        assertEquals(listOf(2, 4), plan[0].paragraphIndices)
        assertFalse(plan[0].text.contains("求月票"))
        assertFalse(plan[0].text.contains("上一章"))

        val cues = listOf(
            ChapterAudioCueDto(startMs = 0L, endMs = 2000L, text = "林凡推开古旧的木门。"),
            ChapterAudioCueDto(startMs = 2000L, endMs = 4000L, text = "门后竟是一片星海。")
        )
        val timeline = ChapterTimelineAligner.buildTimeline(
            chapterTitle = prepared.spokenTitle,
            paragraphs = prepared.spokenParagraphsAligned,
            cues = cues,
            durationMs = 4000L
        )
        assertEquals(2, timeline.findSegmentAt(500L)?.paragraphIndex)
        assertEquals(4, timeline.findSegmentAt(2500L)?.paragraphIndex)
    }

    @Test
    fun controller_liveRuleChangeInvalidatesPositionCacheAndKeepsSpeakableParagraph() {
        val (controller, db) = makeController()
        try {
            val rawParas = listOf(
                "林凡缓缓睁开了双眼。",
                "（求月票！求推荐票！）",
                "窗外雨声渐渐停歇。"
            )
            val initial = controller.loadPreparedChapterForTest(
                bookId = "b_live",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false
            )
            controller.setStateForTest { it.copy(currentParagraphIndex = 1, audioPositionMs = 15_000L, isPlaying = false) }
            controller.putCachedProgressForTest(
                bookId = "b_live",
                chapterIndex = 0,
                positionMs = 15_000L,
                paragraphIndex = 1,
                contentHash = initial.rawContentFingerprint,
                spokenContentHash = initial.spokenContentFingerprint
            )

            // Enable cleanup while positioned on paragraph 1 (which becomes filtered out)
            controller.applyCleanupConfigChangeForTest(TextCleanupConfig(enabled = true), replayNow = false)
            var waited = 0
            while (!controller.state.value.cleanupActive && waited < 60) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(20L)
                waited++
            }

            val st = controller.state.value
            assertTrue(st.cleanupActive)
            assertEquals(setOf(1), st.filteredParagraphIndices)
            assertEquals(1, st.cleanupFilteredCount)
            // Original paragraph 1 is filtered -> safely advances to speakable raw index 2
            assertEquals(2, st.currentParagraphIndex)
            // Stale positionMs cache invalidated to 0
            assertEquals(0L, st.audioPositionMs)
            assertEquals(0L to 2, controller.getCachedProgressForTest("b_live", 0))
            // Original paragraphs array remains completely untouched
            assertEquals(rawParas, st.paragraphs)
        } finally {
            db.close()
        }
    }

    @Test
    fun controller_cloudCraftAudioShowsNoticeAndAllowsNonDestructiveRealtimeSwitch() {
        val (controller, db) = makeController()
        try {
            val rawParas = listOf(
                "本章由XX小说网提供，最新网址：https://www.example.com",
                "林凡转身走入夜色之中。"
            )
            controller.loadPreparedChapterForTest(
                bookId = "b_cloud",
                chapterIndex = 0,
                rawTitle = "第一章（求月票）",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = true),
                isCraftChapterAudio = true
            )
            val before = controller.state.value
            assertTrue(before.isCraftChapterAudio)
            assertNotNull(before.cloudAudioCleanupNotice)
            assertTrue(before.cloudAudioCleanupNotice!!.contains("云端成品音频"))

            // Switching to realtime cleanup must NOT mutate raw paragraphs and clears the cloud notice
            controller.switchToRealtimeCleanupPlayback(replayNow = false)
            val after = controller.state.value
            assertFalse(after.isCraftChapterAudio)
            assertNull(after.cloudAudioCleanupNotice)
            assertEquals(rawParas, after.paragraphs)
        } finally {
            db.close()
        }
    }
}
