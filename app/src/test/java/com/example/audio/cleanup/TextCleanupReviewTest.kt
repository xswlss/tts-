package com.example.audio.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 补充回归测试。使用真实的本地朗读处理流程，不需要网络、音频设备或 Android 上下文。 */
class TextCleanupReviewTest {
    private val pipeline = SpeechTextPipeline()
    private val conservative = TextCleanupConfig(enabled = true)
        .withPreset(TextCleanupPreset.CONSERVATIVE)

    @Test
    fun conservative_preservesNarrativeWithAddressKeywords() {
        val story = listOf(
            "他把新家的永久地址写在了信封上。",
            "他在手机上找到了失踪者留下的最新网址。",
            "编辑部要求她在申请表上填好永久地址。"
        )
        val prepared = pipeline.prepareChapter("第一章 信封", story, conservative, "book-a")
        assertEquals(story, prepared.spokenParagraphsAligned)
        assertEquals(0, prepared.filteredParagraphCount)
    }

    @Test
    fun conservative_keepsTimeOfNightInChapterTitle() {
        val title = "第十章 夜探（午夜三更）"
        val prepared = pipeline.prepareChapter(title, listOf("月色如水。"), conservative, "book-a")
        assertEquals(title, prepared.spokenTitle)
    }

    @Test
    fun conservative_stillRemovesAdAndTicketRequest() {
        val prepared = pipeline.prepareChapter(
            "第十章 夜探（求月票！！！）",
            listOf("本章由XX小说网提供，最新网址：https://example.com/10", "林凡走入夜色。"),
            conservative,
            "book-a"
        )
        assertEquals("第十章 夜探", prepared.spokenTitle)
        assertEquals(listOf("", "林凡走入夜色。"), prepared.spokenParagraphsAligned)
        assertEquals(setOf(0), prepared.filteredRawIndices)
    }

    @Test
    fun repeatedDialogue_mapsBothOccurrencesToTheirOwnRawPositions() {
        val line = "“走吧。”"
        val watermark = "（笔趣阁无弹窗最快更新）"
        val raw = line + watermark + line
        val prepared = pipeline.prepareChapter("第五章", listOf(raw), conservative, "book-b")
        assertEquals(line + line, prepared.spokenTextAt(0))
        assertEquals(0 to line.length, prepared.mapSpokenSpanToRawSpan(0, 0, line.length))
        val secondStart = line.length + watermark.length
        assertEquals(
            secondStart to raw.length,
            prepared.mapSpokenSpanToRawSpan(0, line.length, 2 * line.length)
        )
    }

    @Test
    fun downstreamStage_changesSpokenFingerprintEvenWhenCleanupIsOff() {
        // 模拟下一阶段的独立读音规则，验证已存在的扩展接口，不需要实际词典。
        val stage = object : PronunciationStage {
            override val stageId = "test_reading_override"
            override fun process(context: SpeechPipelineContext): SpeechPipelineContext =
                context.copy(entries = context.entries.map {
                    it.copy(spokenText = it.spokenText.replace("VIP", "贵宾"), modified = true)
                })
        }
        val raw = listOf("这里是VIP休息室。")
        val off = TextCleanupConfig(enabled = false)
        val original = pipeline.prepareChapter("第三章", raw, off, "book-c")
        val changed = SpeechTextPipeline(SpeechTextPipeline.defaultStages(pronunciationStage = stage))
            .prepareChapter("第三章", raw, off, "book-c")
        assertTrue(original.configSignature.isEmpty())
        assertEquals(original.rawContentFingerprint, original.spokenContentFingerprint)
        assertEquals(original.rawContentFingerprint, changed.rawContentFingerprint)
        assertEquals("这里是贵宾休息室。", changed.spokenTextAt(0))
        assertNotEquals(original.spokenContentFingerprint, changed.spokenContentFingerprint)
    }
}
