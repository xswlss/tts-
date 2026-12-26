package com.example.audio.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 直接测试实际词典与章节处理流程。无需 Android 上下文或网络。 */
class PronunciationReviewTest {
    private val pipeline = SpeechTextPipeline()
    private val presets = PronunciationConfig(enabled = true, enableBuiltinNames = true)
    private val title = "第一章"
    private val book = "book-a"
    private val chanyu = PronunciationRule(id = "chan", term = "单于", spokenAlias = "蝉于")
    private val yuchi = PronunciationRule(id = "yuchi", term = "尉迟", spokenAlias = "玉池")

    private fun prepare(
        lines: List<String>,
        dictionary: PronunciationConfig,
        cleanup: Boolean = false
    ) = pipeline.prepareChapter(
        title, lines, TextCleanupConfig(enabled = cleanup), book, dictionary
    )

    private fun assertPresetLeavesUntouched(sentence: String) {
        val prepared = prepare(listOf(sentence), presets)
        assertEquals(sentence, prepared.spokenTextAt(0))
        val preview = NovelPronunciationEngine().previewSentence(sentence, presets, book)
        assertEquals(sentence, preview.spokenText)
        assertTrue(preview.hits.isEmpty())
    }

    @Test
    fun preset_doesNotReadEndOfOrderAndPrepositionAsChanyu() {
        assertPresetLeavesUntouched("订单于昨日发出。")
    }

    @Test
    fun preset_doesNotReadEndOfTripAndDurationAsBankPresident() {
        assertPresetLeavesUntouched("这次旅行长达七天。")
    }

    @Test
    fun preset_doesNotReadHappinessAndAdverbAsSurname() {
        assertPresetLeavesUntouched("快乐正在蔓延。")
    }

    @Test
    fun preset_keepsRecognizableTitleAndSurname() {
        val text = "匈奴单于召见了尉迟将军。"
        val expected = "匈奴蝉于召见了玉池将军。"
        assertEquals(expected, prepare(listOf(text), presets).spokenTextAt(0))
        assertEquals(expected, NovelPronunciationEngine().previewSentence(text, presets, book).spokenText)
    }

    @Test
    fun explicitBookRule_overridesBuiltinAndGlobal() {
        val local = chanyu.copy(id = "local", spokenAlias = "善宇", bookId = book)
        val config = presets.copy(rules = listOf(chanyu, local))
        assertEquals("主角名叫善宇。", prepare(listOf("主角名叫单于。"), config).spokenTextAt(0))
    }

    private fun assertSameAudio(before: PreparedSpeechChapter, after: PreparedSpeechChapter) {
        assertEquals(before.rawContentFingerprint, after.rawContentFingerprint)
        assertEquals(before.spokenTitle, after.spokenTitle)
        assertEquals(before.spokenParagraphsAligned, after.spokenParagraphsAligned)
        assertEquals(before.filteredRawIndices, after.filteredRawIndices)
        assertEquals(
            "相同的朗读内容应保留章节缓存签名和朗读指纹",
            before.configSignature to before.spokenContentFingerprint,
            after.configSignature to after.spokenContentFingerprint
        )
    }

    @Test
    fun cleanupHit_enablingUnmatchedDictionaryKeepsAudioIdentity() {
        val lines = listOf("（求月票！）", "屋外的雨停了。")
        val before = prepare(lines, PronunciationConfig(), cleanup = true)
        val after = prepare(lines, PronunciationConfig(enabled = true, rules = listOf(chanyu)), cleanup = true)
        assertEquals(setOf(0), before.filteredRawIndices)
        assertSameAudio(before, after)
    }

    @Test
    fun existingDictionaryHit_addingUnmatchedRuleKeepsAudioIdentity() {
        val lines = listOf("匈奴单于下令撤军。")
        val dictionary = PronunciationConfig(enabled = true, rules = listOf(chanyu))
        val before = prepare(lines, dictionary)
        val after = prepare(lines, dictionary.copy(rules = listOf(chanyu, yuchi)))
        assertEquals("匈奴蝉于下令撤军。", before.spokenTextAt(0))
        assertSameAudio(before, after)
    }

    @Test
    fun changingMatchedAlias_changesSpokenFingerprintButPreservesRawText() {
        val lines = listOf("主角名叫单于。")
        val dictionary = PronunciationConfig(enabled = true, rules = listOf(chanyu))
        val before = prepare(lines, dictionary)
        val after = prepare(lines, dictionary.copy(rules = listOf(chanyu.copy(spokenAlias = "善宇"))))
        assertEquals(before.rawContentFingerprint, after.rawContentFingerprint)
        assertNotEquals(before.spokenTextAt(0), after.spokenTextAt(0))
        assertNotEquals(before.spokenContentFingerprint, after.spokenContentFingerprint)
    }
}
