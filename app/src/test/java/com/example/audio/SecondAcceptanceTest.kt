package com.example.audio

import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.audio.multivoice.*
import com.example.audio.offline.OfflineAudioManifest
import com.example.audio.offline.OfflineAudioStorage
import com.example.audio.offline.OfflineChunkManifest
import com.example.data.network.ChapterAudioCueDto
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 第二轮独立验收。本地合成数据，HTTP 在客户端边界替换。 */
class SecondAcceptanceTest {
    @get:Rule val folder = TemporaryFolder()
    private val book = "second-book"
    private val cfg = MultiVoiceConfig(enabled = true, aiConsentGranted = true,
        recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED)
    private val roles = listOf(
        VoiceRoleProfile.defaultNarrator(book),
        VoiceRoleProfile.defaultUnknownDialogue(book),
        VoiceRoleProfile("lin", book, "林舟", voiceId = "voice-lin"),
        VoiceRoleProfile("su", book, "苏禾", voiceId = "voice-su")
    )
    private fun segments(text: List<String>, clean: Boolean = false) =
        SpeechTextPipeline().prepareChapter("第七章", text, TextCleanupConfig(enabled = clean), book,
            segmentationConfig = SmartSegmentationConfig(enabled = true)).utteranceSegments

    private fun fake(reply: (String) -> String) = AiSpeakerAttributionClient(
        authProvider = { AiProviderAuth("https://example.invalid", "dummy", "fake") },
        httpPostJson = { _, _, body -> Result.success(reply(body)) }
    )

    @Test fun aiCannotAttributeDialogueOutsideThisRequest() = runBlocking {
        val marker = "全章末尾的独立台词"
        val input = segments(List(90) { "“" + "甲".repeat(100) + "。”" } + "“$marker。”")
        val id = input.single { marker in it.text }.segmentIndex
        var count = 0
        val client = fake { body ->
            count++
            check(marker !in body) { "样例前提不成立，尾段已经送出，应调整样例长度" }
            """{"assignments":[{"id":$id,"speaker":"林舟","confidence":0.9}]}"""
        }
        val res = client.identifySpeakers(book, input, roles, cfg)
        assertEquals(1, count)
        assertFalse("未发送的尾段也获得了 AI 归属 " + res.assignments,
            res.success && res.assignments.containsKey(id))
    }

    @Test fun aiAssignmentsFollowDialogueWhenNarrationIsSplit() = runBlocking {
        val input = segments(listOf("门开了：“往左走。”", "“我走右边。”"))
        val left = input.single { "往左走" in it.text }.segmentIndex
        val right = input.single { "我走右边" in it.text }.segmentIndex
        val result = fake { body ->
            check("往左走" in body && "我走右边" in body)
            """{"assignments":[{"id":$left,"speaker":"林舟","confidence":0.99},{"id":$right,"speaker":"苏禾","confidence":0.99}]}"""
        }.identifySpeakers(book, input, roles, cfg)
        assertTrue(result.success)
        val output = MultiVoiceAttributionEngine().attribute(book, input, roles, cfg,
            aiAssignments = result.assignments).utterances
        val names = listOf("门开了", "往左走", "我走右边").map { word ->
            output.single { word in it.segment.text }.speakerName
        }
        assertEquals("原始 ID 和回答 " + result.assignments, listOf("旁白", "林舟", "苏禾"), names)
    }

    @Test fun quoteAfterInlineCleanupMapsBackToTheActualQuote() {
        val text = "林舟推开门（笔趣阁无弹窗最快更新），说：“走吧。”"
        val input = segments(listOf(text), clean = true)
        assertFalse("样例必须先移除水印", input.any { "笔趣阁" in it.text })
        val output = MultiVoiceAttributionEngine().attribute(book, input, roles, cfg).utterances
        val q = output.single { "走吧" in it.segment.text }.segment
        assertEquals("净化后对白的原文选区有误", q.text,
            text.substring(q.rawStartInParagraph, q.rawEndInParagraph))
    }

    private fun verifiedPair(dir: java.io.File): OfflineAudioManifest {
        val chunks = listOf("第一句。", "第二句。").mapIndexed { index, txt ->
            val file = dir.resolve("chunk_$index.mp3").apply { writeBytes(ByteArray(320) { (it+index).toByte() }) }
            OfflineChunkManifest(index, file.name, file.length(), OfflineAudioStorage.sha256Hex(file),
                txt, "voice-lin", listOf(index), estimatedDurationMs = if (index == 0) 1000L else 5000L)
        }
        val manifest = OfflineAudioManifest(packageKey = "pkg", bookId = book, chapterIndex = 0,
            chapterTitle = "第七章", rawContentHash = "raw", spokenContentHash = "spoken",
            engineType = "EDGE_TTS_PROXY", voiceId = "voice-lin", speechRate = 1f, speechPitch = 0,
            plannerVersion = "test", chunks = chunks, rawParagraphs = chunks.map { it.text },
            rawContentText = chunks.joinToString("\n") { it.text })
        OfflineAudioStorage.writeManifestAtomically(dir, manifest)
        assertTrue("正常样例应通过", OfflineAudioStorage.verifyPackage(dir, 2).isComplete)
        return manifest
    }

    @Test fun verifiedChunkOrderMatchesPlaybackDurationOrder() {
        val dir = folder.newFolder("reversed")
        val normal = verifiedPair(dir)
        OfflineAudioStorage.writeManifestAtomically(dir, normal.copy(chunks = normal.chunks.reversed()))
        val result = OfflineAudioStorage.verifyPackage(dir, 2)
        if (result.isComplete) {
            val chunks = requireNotNull(result.manifest).chunks
            assertEquals("按块号取音频文件，按列表取时长，二者顺序必须一致",
                listOf(0 to 1000L, 1 to 5000L), chunks.map { it.chunkIndex to it.estimatedDurationMs })
        }
    }

    @Test fun backwardCueTimelineCannotBeDeclaredReadyUnchanged() {
        val dir = folder.newFolder("backwards")
        val normal = verifiedPair(dir)
        val first = normal.chunks.first().copy(cues = listOf(
            ChapterAudioCueDto(650L, 950L, "第一", paragraphIndex=0),
            ChapterAudioCueDto(20L, 300L, "句。", paragraphIndex=0)))
        OfflineAudioStorage.writeManifestAtomically(dir, normal.copy(chunks=listOf(first, normal.chunks[1])))
        val result = OfflineAudioStorage.verifyPackage(dir, 2)
        if (result.isComplete) {
            val cues = requireNotNull(result.manifest).chunks.flatMap { it.cues }
            assertTrue("已通过校验的时间轴起点倒退 " + cues.map { it.startMs },
                cues.zipWithNext().all { (a,b) -> a.startMs <= b.startMs })
        }
    }

    @Test fun legacyManifestDoesNotExposeNullParagraphsAsReady() {
        val dir = folder.newFolder("legacy")
        val file = dir.resolve("chunk_0.mp3").apply { writeBytes(ByteArray(320) { it.toByte() }) }
        val chunk = OfflineChunkManifest(0, file.name, file.length(), OfflineAudioStorage.sha256Hex(file),
            "走吧。", "voice-lin", listOf(0))
        val m = OfflineAudioManifest(packageKey = "pkg", bookId = book, chapterIndex = 0,
            chapterTitle = "第七章", rawContentHash = "raw", spokenContentHash = "spoken",
            engineType = "EDGE_TTS_PROXY", voiceId = "voice-lin", speechRate = 1f, speechPitch = 0,
            plannerVersion = "test", chunks = listOf(chunk), rawParagraphs = listOf("走吧。"),
            rawContentText = "走吧。")
        val f = OfflineAudioStorage.writeManifestAtomically(dir, m)
        assertTrue(OfflineAudioStorage.verifyPackage(dir, 1).isComplete)
        val legacy = JsonParser.parseString(f.readText()).asJsonObject
        legacy.remove("rawParagraphs")
        legacy.remove("rawContentText")
        f.writeText(legacy.toString())
        val v = OfflineAudioStorage.verifyPackage(dir, 1)
        if (v.isComplete) {
            val recovered = requireNotNull(v.manifest)
            assertNotNull("旧清单仍被判完整，但 rawParagraphs 实际为空引用", recovered.rawParagraphs)
            assertNotNull("旧清单未提供正文，应进行兼容处理", recovered.rawContentText)
        }
    }
}
