package com.example.audio.cleanup

import com.example.audio.ChapterTimelineAligner
import com.example.audio.EdgeChapterPlanner
import com.example.audio.EdgeSentenceCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 边界与时间轴回归测试。纯 JVM，直接调用生产管线，不请求网络。 */
class SmartSegmentationReviewTest {
    private val pipeline = SpeechTextPipeline()
    private val defaults = SmartSegmentationConfig(enabled = true)

    private fun prepare(text: String, cfg: SmartSegmentationConfig = defaults) =
        pipeline.prepareChapter(
            rawTitle = "第七章",
            rawParagraphs = listOf(text),
            config = TextCleanupConfig(enabled = false),
            bookId = "book-a",
            segmentationConfig = cfg
        )

    private fun planFor(text: String, cfg: SmartSegmentationConfig = defaults) =
        EdgeChapterPlanner.buildPlanFromSegments(
            segments = prepare(text, cfg).utteranceSegments,
            firstMaxChars = cfg.firstChunkMaxChars,
            secondMaxChars = cfg.secondChunkMaxChars,
            steadyMaxChars = cfg.steadyChunkMaxChars
        )

    @Test
    fun longParagraphs_reassembleWithDefaultChunkLimits() {
        for (text in listOf("山雨欲来风满楼。".repeat(250), "山".repeat(2000))) {
            val plan = planFor(text)
            assertEquals(text, plan.joinToString("") { it.text })
            assertTrue(plan.size >= 4)
            assertTrue(plan.first().text.length <= 130)
            assertTrue(plan[1].text.length <= 360)
            assertTrue(plan.drop(2).all { it.text.length <= 580 })
        }
    }

    private fun assertIntactWhenWrapped(token: String, prefixLen: Int) {
        val text = "山".repeat(prefixLen) + token + "风又起了。"
        val parts = prepare(text).utteranceSegments.map { it.text }
        assertEquals(text, parts.joinToString(""))
        assertTrue("截断了 $token，分段为 " + parts.map { it.takeLast(10) }, parts.any { token in it })
    }

    @Test
    fun wrap_keepsTimeDecimalVersionAndSurrogatePair() {
        for (token in listOf("12:30", "3.14", "v1.2.3", "😀")) {
            assertIntactWhenWrapped(token, defaults.maxUtteranceChars - 1)
        }
    }

    @Test
    fun dialogueToggle_doesNotDisableOrdinarySentenceBreaks() {
        val cfg = defaults.copy(optimizeDialogueBreaks = false)
        val parts = prepare("天亮了。雨停了。", cfg).utteranceSegments
        assertEquals(listOf("天亮了。", "雨停了。"), parts.map { it.text })
        assertEquals(cfg.pauseStrength.sentencePauseMs, parts.first().pauseAfterMs)
    }

    @Test
    fun wrap_keepsPairedPunctuationAndExpressiveRuns() {
        val broken = listOf("……", "——", "！？", "!!!").filter { token ->
            val text = "山".repeat(defaults.maxUtteranceChars - 1) + token + "风又起了。"
            val parts = prepare(text).utteranceSegments
            assertEquals(text, parts.joinToString("") { it.text })
            parts.none { token in it.text }
        }
        assertTrue("长度边界拆开了 $broken", broken.isEmpty())
    }

    @Test
    fun wrap_keepsClosingQuoteWithSentence() {
        val text = "“" + "山".repeat(defaults.maxUtteranceChars - 2) + "！”他说。"
        val parts = prepare(text).utteranceSegments.map { it.text }
        assertEquals(text, parts.joinToString(""))
        assertTrue("句末引号脱落 " + parts.map { it.takeLast(6) }, parts.any { it.endsWith("！”") && it.length > 2 })
    }

    @Test
    fun wrap_keepsJoinedEmojiIntact() {
        assertIntactWhenWrapped("👩‍💻", defaults.maxUtteranceChars - 2)
    }

    @Test
    fun longInternalSpaces_doNotBecomeStandaloneUtterances() {
        val text = "风停了。" + " ".repeat(45) + "山".repeat(100) + "。"
        val parts = prepare(text).utteranceSegments
        assertEquals(text, parts.joinToString("") { it.text })
        assertTrue("生成了纯空白朗读片段 " + parts.map { it.text.length }, parts.none { it.text.isBlank() })
    }

    @Test
    fun storedFirstChunkLimit_smallerThanUtteranceIsRespected() {
        val cfg = SmartSegmentationConfig.fromJson(
            defaults.copy(firstChunkMaxChars = 60, maxUtteranceChars = 120).toJson()
        )
        val text = "山".repeat(1000)
        val plan = planFor(text, cfg)
        assertEquals(text, plan.joinToString("") { it.text })
        assertTrue("首块实际长度 " + plan.first().text.length, plan.first().text.length <= 60)
    }

    @Test
    fun mixedCues_cachedSecondChunkStartsAtCorrectRepeatedSentence() {
        val sentence = "走吧。"
        val body = sentence.repeat(80)
        val plan = planFor(body)
        assertTrue(plan.size >= 2)
        val firstOffset = plan[0].text.length
        val durations = LongArray(plan.size) { plan[it].estimatedDurationMs }
        val real = arrayOfNulls<List<EdgeSentenceCue>>(plan.size)
        // 首块尚无精确时间戳，第二块已有引擎返回的逐句时间戳。
        real[1] = plan[1].segments.mapIndexed { i, seg ->
            EdgeSentenceCue(500L * i, 500L * (i + 1), seg.text)
        }
        val cues = EdgeChapterPlanner.buildChapterCues(plan, listOf(body), durations, real)
        val timeline = ChapterTimelineAligner.buildTimeline("第七章", listOf(body), cues, durations.sum())
        val firstReal = timeline.segments.first { it.startMs == durations[0] }
        assertEquals("第二块第一句错位", firstOffset, firstReal.charStartInParagraph)
        assertEquals(firstOffset + sentence.length, firstReal.charEndInParagraph)
    }
}
