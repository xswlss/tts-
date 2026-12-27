package com.example.audio

import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.audio.multivoice.*
import com.example.audio.offline.OfflineAudioManifest
import com.example.audio.offline.OfflineAudioStorage
import com.example.audio.offline.OfflineChunkManifest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** d537a8d 补充验收。仅使用本地样例、临时文件和内存 HTTP 替身。 */
class FinalAcceptanceReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val book = "accept-a"
    private val cfg = MultiVoiceConfig(enabled = true)
    private val roles = listOf(
        VoiceRoleProfile.defaultNarrator(book),
        VoiceRoleProfile.defaultUnknownDialogue(book),
        VoiceRoleProfile("lin", book, "林舟", voiceId = "voice-lin"),
        VoiceRoleProfile("su", book, "苏禾", voiceId = "voice-su")
    )

    private fun segments(paras: List<String>) = SpeechTextPipeline().prepareChapter(
        "第七章", paras, TextCleanupConfig(enabled = false), book,
        segmentationConfig = SmartSegmentationConfig(enabled = true)
    ).utteranceSegments

    private fun attribute(text: String) = MultiVoiceAttributionEngine().attribute(
        book, segments(listOf(text)), roles, cfg
    ).utterances.also { assertEquals(text, it.joinToString("") { u -> u.segment.text }) }

    private fun speakerAt(text: String, keyword: String): String {
        val start = text.indexOf(keyword)
        require(start >= 0)
        val spans = attribute(text)
        return spans.single { start in it.segment.rawStartInParagraph until it.segment.rawEndInParagraph }.speakerName
    }

    @Test fun narrationBeforeQuote_keepsNarratorVoice() {
        val text = "林舟推开门，说：“外面下雨了。”"
        assertEquals("旁白", speakerAt(text, "推开门"))
        assertEquals("林舟", speakerAt(text, "外面下雨了"))
    }

    @Test fun narrationBetweenQuotes_keepsNarratorVoice() {
        val text = "“我知道。”苏禾收起伞，“等我一会儿。”"
        assertEquals("旁白", speakerAt(text, "收起伞"))
        assertEquals("苏禾", speakerAt(text, "我知道"))
        assertEquals("苏禾", speakerAt(text, "等我一会儿"))
    }

    @Test fun twoSpeakersInOneParagraph_useDistinctVoices() {
        val text = "林舟说：“走。”苏禾说：“等一下。”"
        assertEquals("林舟", speakerAt(text, "走"))
        assertEquals("苏禾", speakerAt(text, "等一下"))
    }

    @Test fun pureNarration_staysNarration() {
        assertEquals("旁白", speakerAt("雨停了，远处传来钟声。", "钟声"))
    }

    private fun aiResponse(json: String) = AiSpeakerAttributionClient(authProvider = { null })
        .validateAndParseResponse(json, segments(listOf("“走吧！”", "“等我！”")))

    @Test fun aiRejectsTwoConflictingSpeakersForSameId() {
        val r = aiResponse("""{"assignments":[{"id":0,"speaker":"林舟"},{"id":0,"speaker":"苏禾"},{"id":1,"speaker":"林舟"}]}""")
        assertFalse("重复编号被悄悄覆盖 " + r.assignments, r.success)
    }

    @Test fun aiRejectsFractionalIdInsteadOfConvertingToInteger() {
        val r = aiResponse("""{"assignments":[{"id":0.8,"speaker":"林舟"},{"id":1,"speaker":"苏禾"}]}""")
        assertFalse("非整数编号被接受 " + r.assignments, r.success)
    }

    @Test fun validAiResponse_isAccepted() {
        val r = aiResponse("""{"assignments":[{"id":0,"speaker":"林舟","confidence":0.9},{"id":1,"speaker":"苏禾","confidence":0.9}]}""")
        assertTrue(r.success)
        assertEquals("林舟", r.assignments.getValue(0).first)
        assertEquals("苏禾", r.assignments.getValue(1).first)
    }

    @Test fun noAiConsent_neverSends() = runBlocking {
        var calls = 0
        val fake = AiSpeakerAttributionClient(
            authProvider = { AiProviderAuth("https://example.invalid", "dummy", "fake") },
            httpPostJson = { _, _, _ -> calls++; Result.success("{}") }
        )
        val r = fake.identifySpeakers(book, segments(listOf("“走吧！”")), roles,
            cfg.copy(recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED, aiConsentGranted = false))
        assertFalse(r.success)
        assertEquals(0, calls)
    }

    @Test fun aiRequest_excludesDistantUnrelatedNarration() = runBlocking {
        val marker = "这是一段与对白无关的遥远旁白"
        val text = listOf(marker + "。") + List(100) { "山路蜿蜒，雨声渐渐消失。" } + "林舟说：“走吧！”"
        val bodies = mutableListOf<String>()
        val fake = AiSpeakerAttributionClient(
            authProvider = { AiProviderAuth("https://example.invalid", "dummy", "fake") },
            httpPostJson = { _, _, data -> bodies.add(data); Result.success("{}") }
        )
        fake.identifySpeakers(book, segments(text), roles,
            cfg.copy(recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED, aiConsentGranted = true))
        assertTrue("缺少待识别对白", bodies.any { "走吧" in it })
        assertFalse("把相隔 100 个段落的无关旁白也加入请求", bodies.any { marker in it })
    }

    @Test fun duplicateChunkCannotReplaceMissingChunk() {
        val dir = folder.newFolder("book")
        val bytes = ByteArray(320) { it.toByte() }
        val file = dir.resolve("chunk_0.mp3").apply { writeBytes(bytes) }
        val c = OfflineChunkManifest(0, file.name, file.length(), OfflineAudioStorage.sha256Hex(file),
            "走吧。", "voice-lin", listOf(0))
        val manifest = OfflineAudioManifest(
            packageKey = "pkg", bookId = book, chapterIndex = 0, chapterTitle = "第七章",
            rawContentHash = "raw", spokenContentHash = "spoken", engineType = "EDGE_TTS_PROXY",
            voiceId = "voice-lin", speechRate = 1f, speechPitch = 0, plannerVersion = "test",
            chunks = listOf(c, c)
        )
        OfflineAudioStorage.writeManifestAtomically(dir, manifest)
        val verification = OfflineAudioStorage.verifyPackage(dir, expectedChunkCount = 2)
        assertFalse("缺块 1，校验却通过 " + verification.validChunks, verification.isComplete)
    }
}
