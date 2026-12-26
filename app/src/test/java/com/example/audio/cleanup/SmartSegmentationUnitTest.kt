package com.example.audio.cleanup

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.ChapterTimelineAligner
import com.example.audio.EdgeChapterPlanner
import com.example.audio.TtsEngineManager
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.AppPreferences
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartSegmentationUnitTest {

    private val pipeline = SpeechTextPipeline()
    private val segEngine = SmartSegmentationEngine()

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
    fun defaultConfig_isDisabledAndKeepsLegacyCacheKey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = TtsEngineManager(context)
        val prefs = AppPreferences()
        val prosody = ResolvedEdgeProsody.resolve(prefs.edgeTtsStyle, prefs.edgeTtsStyleIntensity, 0, 0, 0)
        val raw = listOf("林凡缓缓睁开了双眼。", "窗外细雨绵绵。")

        val offCfg = SmartSegmentationConfig()
        assertFalse(offCfg.enabled)
        assertEquals("", offCfg.configSignature())

        val offPrepared = pipeline.prepareChapter("一", raw, TextCleanupConfig(enabled = false), "b1", PronunciationConfig(enabled = false), offCfg)
        assertTrue(offPrepared.utteranceSegments.isEmpty())
        assertEquals(offPrepared.rawContentFingerprint, offPrepared.spokenContentFingerprint)
        assertEquals(
            engine.edgeChapterCacheKey("b1", 0, raw, prefs, prosody, ""),
            engine.edgeChapterCacheKey("b1", 0, offPrepared.spokenParagraphsAligned, prefs, prosody, offPrepared.configSignature)
        )
    }

    @Test
    fun protectsDialogueQuotesNumbersVersionsEllipsisMixedLangAndEmoji() {
        val sample = "“等等……别走！”他说。12:30温度3.14度，版本v1.2.3上线😀！"
        val segs = segEngine.previewText(sample, SmartSegmentationConfig(enabled = true, maxUtteranceChars = 80))

        // Lossless reassembly
        assertEquals(sample, segs.joinToString("") { it.text })
        // Dialogue closing quote stays attached to its sentence
        assertEquals("“等等……别走！”", segs[0].text)
        assertTrue(segs[0].isDialogue)
        // Protected tokens never split across segments
        assertTrue(segs.any { it.text.contains("12:30") })
        assertTrue(segs.any { it.text.contains("3.14") })
        assertTrue(segs.any { it.text.contains("v1.2.3") })
        assertTrue(segs.any { it.text.contains("😀") })
    }

    @Test
    fun long2000CharSingleParagraphs_hitProgressiveChunkTargetsAndReassembleLosslessly() {
        val repeatedSentence = "山雨欲来风满楼。".repeat(250) // 2,000 chars, no newlines
        val noPunct = "山".repeat(2000)                  // 2,000 chars, no punctuation
        val cfg = SmartSegmentationConfig(enabled = true)

        // Case 1: 2,000 chars with sentences, no newlines
        val start1 = System.currentTimeMillis()
        val p1 = pipeline.prepareChapter("长段一", listOf(repeatedSentence), TextCleanupConfig(enabled = false), "b_perf", PronunciationConfig(enabled = false), cfg)
        val plan1 = EdgeChapterPlanner.buildPlanFromSegments(p1.utteranceSegments)
        val elapsed1 = System.currentTimeMillis() - start1
        assertTrue("Case 1 chunk count should be > 1, got ${plan1.size}", plan1.size >= 4)
        assertTrue("Case 1 chunk 0 must be <= 130 chars, got ${plan1[0].charCount}", plan1[0].charCount <= 130)
        assertTrue("Case 1 chunk 1 must be <= 360 chars, got ${plan1[1].charCount}", plan1[1].charCount <= 360)
        assertTrue("Case 1 steady chunks must be <= 580 chars", plan1.drop(2).all { it.charCount <= 580 })
        assertEquals(repeatedSentence, plan1.joinToString("") { it.text })
        assertTrue("Case 1 should finish fast (<500ms), got ${elapsed1}ms", elapsed1 < 500L)

        // Case 2: 2,000 chars without any punctuation
        val start2 = System.currentTimeMillis()
        val p2 = pipeline.prepareChapter("长段二", listOf(noPunct), TextCleanupConfig(enabled = false), "b_perf", PronunciationConfig(enabled = false), cfg)
        val plan2 = EdgeChapterPlanner.buildPlanFromSegments(p2.utteranceSegments)
        val elapsed2 = System.currentTimeMillis() - start2
        assertTrue("Case 2 chunk count should be > 1, got ${plan2.size}", plan2.size >= 4)
        assertTrue("Case 2 chunk 0 must be <= 130 chars, got ${plan2[0].charCount}", plan2[0].charCount <= 130)
        assertTrue("Case 2 chunk 1 must be <= 360 chars, got ${plan2[1].charCount}", plan2[1].charCount <= 360)
        assertTrue("Case 2 steady chunks must be <= 580 chars", plan2.drop(2).all { it.charCount <= 580 })
        assertEquals(noPunct, plan2.joinToString("") { it.text })
        assertTrue("Case 2 should finish fast (<500ms), got ${elapsed2}ms", elapsed2 < 500L)
    }

    @Test
    fun stackedCleanupPronunciationAndSegmentation_projectsExactRawHighlightsAndTimeline() {
        val raw = "“走吧。”（笔趣阁无弹窗最快更新）重瞳看向阿房宫。“走吧。”"
        val cleanup = TextCleanupConfig(enabled = true)
        val pron = PronunciationConfig(
            enabled = true,
            rules = listOf(
                PronunciationRule(id = "r1", term = "重瞳", spokenAlias = "重重瞳影"), // 2 -> 4
                PronunciationRule(id = "r2", term = "阿房宫", spokenAlias = "旁宫")    // 3 -> 2
            )
        )
        val seg = SmartSegmentationConfig(enabled = true, optimizeDialogueBreaks = true)
        val prepared = pipeline.prepareChapter("第五章", listOf(raw), cleanup, "b_stack", pron, seg)

        assertTrue(prepared.utteranceSegments.size >= 3)
        val firstSeg = prepared.utteranceSegments.first()
        val lastSeg = prepared.utteranceSegments.last()
        assertEquals("“走吧。”", firstSeg.text)
        assertEquals("“走吧。”", raw.substring(firstSeg.rawStartInParagraph, firstSeg.rawEndInParagraph))
        assertEquals(0, firstSeg.rawStartInParagraph)
        assertEquals("“走吧。”", lastSeg.text)
        assertEquals(raw.length - 5, lastSeg.rawStartInParagraph)
        assertEquals(raw.length, lastSeg.rawEndInParagraph)

        // Ensure zero control tags ever leak into spoken segment text
        for (s in prepared.utteranceSegments) {
            assertFalse(s.text.contains("<break"))
            assertFalse(s.text.contains("<prosody"))
            assertFalse(s.text.contains("[pause"))
        }

        val plan = EdgeChapterPlanner.buildPlanFromSegments(prepared.utteranceSegments)
        val durations = LongArray(plan.size) { plan[it].estimatedDurationMs }
        val cues = EdgeChapterPlanner.buildChapterCues(plan, prepared.spokenParagraphsAligned, durations, arrayOfNulls(plan.size))
        val timeline = ChapterTimelineAligner.buildTimeline(prepared.spokenTitle, prepared.spokenParagraphsAligned, cues, EdgeChapterPlanner.totalDurationMs(durations))
        assertTrue(timeline.segments.isNotEmpty())
        assertEquals(0, timeline.segments.first().paragraphIndex)
    }

    @Test
    fun changingPauseStrengthOrSegmentation_changesCacheKeySoOldChunksNeverCollide() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = TtsEngineManager(context)
        val prefs = AppPreferences()
        val prosody = ResolvedEdgeProsody.resolve(prefs.edgeTtsStyle, prefs.edgeTtsStyleIntensity, 0, 0, 0)
        val raw = listOf("林凡推开古门，门后风雪呼啸。他深吸一口气，迈步走入其中。")

        val compact = pipeline.prepareChapter("章", raw, TextCleanupConfig(enabled = false), "b1", PronunciationConfig(enabled = false), SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.COMPACT))
        val relaxed = pipeline.prepareChapter("章", raw, TextCleanupConfig(enabled = false), "b1", PronunciationConfig(enabled = false), SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.RELAXED))

        assertNotEquals(compact.configSignature, relaxed.configSignature)
        assertNotEquals(compact.spokenContentFingerprint, relaxed.spokenContentFingerprint)
        assertNotEquals(
            engine.edgeChapterCacheKey("b1", 0, compact.spokenParagraphsAligned, prefs, prosody, compact.configSignature),
            engine.edgeChapterCacheKey("b1", 0, relaxed.spokenParagraphsAligned, prefs, prosody, relaxed.configSignature)
        )
    }

    @Test
    fun controller_enablesSegmentationUpdatesStateAndShowsCraftNoticeWithoutDeleting() = runBlocking {
        val (controller, db) = makeController()
        try {
            val raw = listOf("“等等……别走！”他说。远处风声呼啸，雪花飘落。")
            val segOn = SmartSegmentationConfig(enabled = true, pauseStrength = PauseStrength.NATURAL)
            controller.loadPreparedChapterForTest(
                bookId = "b_seg",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = raw,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false,
                pronunciationConfig = PronunciationConfig(enabled = false),
                segmentationConfig = segOn
            )
            val st = controller.state.value
            assertTrue(st.segmentationActive)
            assertTrue(st.segmentationSegmentCount >= 2)
            assertEquals(raw, st.paragraphs)

            // Craft audio shows non-destructive notice when segmentation is enabled
            controller.loadPreparedChapterForTest(
                bookId = "b_seg_craft",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = raw,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = true,
                pronunciationConfig = PronunciationConfig(enabled = false),
                segmentationConfig = segOn
            )
            assertTrue(controller.state.value.isCraftChapterAudio)
            assertNotNull(controller.state.value.cloudAudioCleanupNotice)
            assertTrue(controller.state.value.cloudAudioCleanupNotice!!.contains("智能断句"))
            shadowOf(Looper.getMainLooper()).idle()
            delay(10L)
        } finally {
            db.close()
        }
    }
}
