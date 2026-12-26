package com.example.audio.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelTextCleanupEngineUnitTest {

    private val pipeline = SpeechTextPipeline()
    private val engine = NovelTextCleanupEngine()

    private fun conservativeEnabled(): TextCleanupConfig =
        TextCleanupConfig(enabled = true).withPreset(TextCleanupPreset.CONSERVATIVE)

    private fun standardEnabled(): TextCleanupConfig =
        TextCleanupConfig(enabled = true).withPreset(TextCleanupPreset.STANDARD)

    @Test
    fun defaultConfig_isDisabledToPreserveExistingUsersBehavior() {
        val cfg = TextCleanupConfig()
        assertFalse(cfg.enabled)
        assertEquals(TextCleanupPreset.CONSERVATIVE, cfg.preset)
        assertFalse(cfg.filterAuthorNotes)
        assertFalse(cfg.filterDuplicateParagraphs)

        val raw = listOf(
            "本章由XX小说网提供，最新网址：https://www.example.com",
            "（求月票！求推荐票！）"
        )
        val prepared = pipeline.prepareChapter("第一章（求月票）", raw, cfg, bookId = "b1")
        assertEquals("第一章（求月票）", prepared.spokenTitle)
        assertEquals(raw, prepared.spokenParagraphsAligned)
        assertEquals(0, prepared.filteredParagraphCount)
        assertEquals("", prepared.configSignature)
    }

    @Test
    fun filtersAdsUrlsPromoNavigationTitleDuplicateAndSymbols() {
        val rawTitle = "第三百二十一章 绝境（求月票！！！）"
        val rawParagraphs = listOf(
            "第三百二十一章 绝境（求月票！！！）",
            "本章由XX小说网提供，最新网址：https://www.example-novel.com/123",
            "https://m.demo-site.com/book/123",
            "林凡缓缓睁开了双眼（笔趣阁无弹窗最快更新），屋内一片寂静。",
            "====================",
            "（求月票！求推荐票！兄弟们支持一下！）",
            "（本章未完，请翻页继续阅读）",
            "上一章",
            "返回目录",
            "下一章"
        )
        val prepared = pipeline.prepareChapter(rawTitle, rawParagraphs, conservativeEnabled(), "b1")
        assertEquals("第三百二十一章 绝境", prepared.spokenTitle)
        assertTrue(prepared.titleModified)

        // Only paragraph 3 (the real story sentence) remains speakable
        assertEquals(1, prepared.spokenItems.size)
        assertEquals(3, prepared.spokenItems[0].rawParagraphIndex)
        assertEquals("林凡缓缓睁开了双眼，屋内一片寂静。", prepared.spokenItems[0].spokenText)
        assertEquals(9, prepared.filteredParagraphCount)
        assertTrue(prepared.removedCharCount > 80)
    }

    @Test
    fun conservativeGuard_neverDeletesNormalPlotDialoguePoetryOrPunctuation() {
        val rawParagraphs = listOf(
            "他向众人求推荐票一般抱了抱拳，沉声道：“诸位，此战必胜。”",
            "“兄弟们，给我投张月票吧！”林凡笑道。",
            "少年低声叹息——这天下……终究还是变了！？",
            "大漠孤烟直，长河落日圆。",
            "他翻过上一章的批注，心中已有计较。",
            "作者有话说：今天晚点还有一更。"
        )
        val prepared = pipeline.prepareChapter("第十章 风云", rawParagraphs, conservativeEnabled(), "b1")
        // Conservative keeps ALL 6 lines (author note is OFF in conservative)
        assertEquals(6, prepared.spokenItems.size)
        assertEquals(0, prepared.filteredParagraphCount)
        assertEquals(rawParagraphs[0], prepared.spokenTextAt(0))
        assertEquals(rawParagraphs[1], prepared.spokenTextAt(1))
        assertEquals(rawParagraphs[2], prepared.spokenTextAt(2))
        assertEquals(rawParagraphs[3], prepared.spokenTextAt(3))
        assertEquals(rawParagraphs[4], prepared.spokenTextAt(4))
        assertEquals(rawParagraphs[5], prepared.spokenTextAt(5))
    }

    @Test
    fun authorNotesAndDuplicateParagraphs_respectIndependentToggles() {
        val dupLine = "这是一段长度超过十二个字并且完全重复出现的正文内容段落。"
        val rawParagraphs = listOf(
            dupLine,
            "中间隔了一段正常推进的剧情发展。",
            dupLine,
            "作者有话说：感谢各位读者老爷的支持，明天加更。"
        )

        val conservative = pipeline.prepareChapter("第五章", rawParagraphs, conservativeEnabled(), "b1")
        assertEquals(4, conservative.spokenItems.size)

        val standard = pipeline.prepareChapter("第五章", rawParagraphs, standardEnabled(), "b1")
        assertEquals(2, standard.spokenItems.size)
        assertEquals(0, standard.spokenItems[0].rawParagraphIndex)
        assertEquals(1, standard.spokenItems[1].rawParagraphIndex)
        assertEquals(setOf(2, 3), standard.filteredRawIndices)
    }

    @Test
    fun customRules_supportKeywordRegexReplaceScopeAndDisabled() {
        val rules = listOf(
            CustomCleanupRule(id = "r1", name = "替换简称", pattern = "VIP", replacement = "贵宾", isRegex = false, enabled = true),
            CustomCleanupRule(id = "r2", name = "删水群号", pattern = """QQ群[:：]\d+""", replacement = "", isRegex = true, enabled = true),
            CustomCleanupRule(id = "r3", name = "仅A书规则", pattern = "专属水印", replacement = "", isRegex = false, enabled = true, bookId = "bookA"),
            CustomCleanupRule(id = "r4", name = "禁用规则", pattern = "保留文字", replacement = "", isRegex = false, enabled = false)
        )
        val cfg = conservativeEnabled().copy(customRules = rules)
        val raw = listOf(
            "欢迎VIP读者，QQ群：123456789，专属水印，保留文字。"
        )

        val bookARes = pipeline.prepareChapter("测试", raw, cfg, bookId = "bookA")
        assertEquals("欢迎贵宾读者，，，保留文字。", bookARes.spokenTextAt(0))

        val bookBRes = pipeline.prepareChapter("测试", raw, cfg, bookId = "bookB")
        assertEquals("欢迎贵宾读者，，专属水印，保留文字。", bookBRes.spokenTextAt(0))
        assertNotEquals(bookARes.configSignature, bookBRes.configSignature)
    }

    @Test
    fun invalidAndCatastrophicRegex_areRejectedAndAbortedSafely() {
        val invalid = SafeRegexRunner.validatePattern("[unclosed(", isRegex = true)
        assertFalse(invalid.valid)

        val redos = SafeRegexRunner.validatePattern("(a+)+$", isRegex = true)
        assertFalse(redos.valid)

        val cfg = conservativeEnabled().copy(
            customRules = listOf(
                CustomCleanupRule(id = "bad1", name = "坏正则", pattern = "[unclosed(", isRegex = true, enabled = true),
                CustomCleanupRule(id = "bad2", name = "回溯正则", pattern = "(a+)+$", isRegex = true, enabled = true)
            )
        )
        val startMs = System.currentTimeMillis()
        val prepared = pipeline.prepareChapter(
            rawTitle = "第一章",
            rawParagraphs = listOf("a".repeat(500) + "b"),
            config = cfg,
            bookId = "b1"
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Expected fast safe skip (<200ms), got ${elapsedMs}ms", elapsedMs < 200L)
        assertEquals(2, prepared.ruleWarnings.size)
        assertEquals("a".repeat(500) + "b", prepared.spokenTextAt(0))

        val singleTest = engine.testSingleRule(
            sampleText = "示例正文",
            rule = CustomCleanupRule(id = "t", pattern = "(a+)+$", isRegex = true)
        )
        assertFalse(singleTest.valid)
    }

    @Test
    fun consecutiveFilteredAndEntireChapterFiltered_areHandledCleanly() {
        val allNoise = listOf(
            "上一章",
            "（求月票！）",
            "====================",
            "本章未完，请翻页继续阅读",
            "下一章"
        )
        val prepared = pipeline.prepareChapter("第十章", allNoise, conservativeEnabled(), "b1")
        assertTrue(prepared.isEntireChapterFiltered)
        assertEquals(0, prepared.spokenItems.size)
        assertEquals(-1, prepared.nearestSpeakableRawIndex(2))
        assertEquals(-1, prepared.nextSpeakableRawIndex(0))
        assertEquals(-1, prepared.prevSpeakableRawIndex(4))
        assertTrue(prepared.nextSpeakableTexts(0, 3).isEmpty())
    }

    @Test
    fun bidirectionalMappingAndSpanProjection_matchOriginalPositions() {
        val raw = listOf(
            "上一章",
            "（求月票！）",
            "林凡走入大殿（笔趣阁最新网址），目光冷冽。",
            "====================",
            "大殿中一片死寂。"
        )
        val prepared = pipeline.prepareChapter("第一章", raw, conservativeEnabled(), "b1")
        assertEquals(-1, prepared.rawToSpokenIndex[0])
        assertEquals(-1, prepared.rawToSpokenIndex[1])
        assertEquals(0, prepared.rawToSpokenIndex[2])
        assertEquals(-1, prepared.rawToSpokenIndex[3])
        assertEquals(1, prepared.rawToSpokenIndex[4])
        assertEquals(2, prepared.spokenToRawIndex[0])
        assertEquals(4, prepared.spokenToRawIndex[1])

        // Span inside modified paragraph 2 projects cleanly onto original raw string
        val (rawStart, rawEnd) = prepared.mapSpokenSpanToRawSpan(rawIndex = 2, spokenStart = 0, spokenEnd = 6)
        assertEquals("林凡走入大殿", raw[2].substring(rawStart, rawEnd))

        val (tailStart, tailEnd) = prepared.mapSpokenSpanToRawSpan(rawIndex = 2, spokenStart = 7, spokenEnd = 11)
        assertEquals("目光冷冽", raw[2].substring(tailStart, tailEnd))

        assertEquals(2, prepared.nextSpeakableRawIndex(0))
        assertEquals(4, prepared.nextSpeakableRawIndex(3))
        assertEquals(2, prepared.prevSpeakableRawIndex(3))
        assertEquals(listOf("大殿中一片死寂。"), prepared.nextSpeakableTexts(2, 3))
    }

    @Test
    fun longChapterPerformance_completesFast() {
        val paras = (0 until 1500).map { i ->
            when {
                i % 30 == 0 -> "（求月票！求推荐票！）"
                i % 45 == 0 -> "本章由XX小说网提供，最新网址：https://www.test.com/$i"
                else -> "第 $i 段剧情推进，主角踏上新的旅程，四周风云涌动，剑气纵横三千里。"
            }
        }
        val startMs = System.currentTimeMillis()
        val prepared = pipeline.prepareChapter("超长章节压测", paras, standardEnabled(), "perf_book")
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Expected 1500-paragraph cleanup < 1500ms, took ${elapsedMs}ms", elapsedMs < 1500L)
        // Exact union count: 50 (i%30==0) + 34 (i%45==0) - 17 (i%90==0) = 67
        assertEquals(67, prepared.filteredParagraphCount)
        assertEquals(1500, prepared.spokenParagraphsAligned.size)
    }

    @Test
    fun configJsonRoundTrip_toleratesMalformedJsonSafely() {
        val original = standardEnabled().copy(
            customRules = listOf(
                CustomCleanupRule(id = "x1", name = "规则1", pattern = "abc", replacement = "xyz", isRegex = false, enabled = true, bookId = "b9")
            )
        )
        val restored = TextCleanupConfig.fromJson(original.toJson())
        assertEquals(original.enabled, restored.enabled)
        assertEquals(original.preset, restored.preset)
        assertEquals(original.filterAuthorNotes, restored.filterAuthorNotes)
        assertEquals(original.customRules, restored.customRules)

        val fallback = TextCleanupConfig.fromJson("{not-valid-json")
        assertFalse(fallback.enabled)
        assertTrue(fallback.customRules.isEmpty())
    }
}
