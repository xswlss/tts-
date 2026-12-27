package com.example.audio.multivoice

import com.example.audio.cleanup.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 同一个段落拆出旁白和台词后，UI 用拆后编号，AI 回答用请求编号。二者不能串用。 */
class ThirdSpeakerAcceptanceTest {
    private val book = "third-speaker"
    private val cfg = MultiVoiceConfig(enabled = true, aiConsentGranted = true,
        recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED)
    private val roles = listOf(
        VoiceRoleProfile.defaultNarrator(book),
        VoiceRoleProfile.defaultUnknownDialogue(book),
        VoiceRoleProfile("lin", book, "林舟", voiceId = "voice-lin"),
        VoiceRoleProfile("su", book, "苏禾", voiceId = "voice-su"))
    private val attr = MultiVoiceAttributionEngine()
    private val segments = SpeechTextPipeline().prepareChapter(
        "第七章", listOf("门开了：“往左走。”", "“我走右边。”"),
        TextCleanupConfig(enabled=false),book,
        segmentationConfig=SmartSegmentationConfig(enabled=true)).utteranceSegments

    @Test fun manualCorrectionAppliesOnlyToSelectedLine() {
        val initial = attr.attribute(book,segments,roles,cfg).utterances
        val chosen = initial.single { "往左走" in it.segment.text }
        val corrected = attr.attribute(book,segments,roles,cfg,
            manualOverrides=mapOf(chosen.segment.segmentIndex to "lin")).utterances
        val manual = corrected.filter { it.source==AttributionSource.MANUAL }
        assertEquals("仅纠正第一句，不能把第二句也写成手动指定",
            listOf(chosen.segment.text), manual.map { it.segment.text })
        assertEquals("林舟",manual.single().speakerName)
    }

    @Test fun partialAiAssignmentDoesNotLeakToEarlierDialogue() = runBlocking {
        val other = segments.single { "我走右边" in it.text }.segmentIndex
        val client = AiSpeakerAttributionClient(
            authProvider={ AiProviderAuth("https://example.invalid","dummy","fake") },
            httpPostJson={ _,_,body ->
                check("往左走" in body && "我走右边" in body)
                Result.success("""{"assignments":[{"id":$other,"speaker":"苏禾","confidence":0.95}]}""")
            })
        val response = client.identifySpeakers(book,segments,roles,cfg)
        // 拒绝不完整回答并整体回退也可接受。
        if (response.success) {
            val lines = attr.attribute(book,segments,roles,cfg,aiAssignments=response.assignments).utterances
            val ai = lines.filter { it.source==AttributionSource.AI }
            assertEquals("模型只回答了“我走右边”，不得替另一句也指定角色",
                listOf("“我走右边。”"), ai.map { it.segment.text })
            assertEquals("苏禾",ai.single().speakerName)
        }
        Unit
    }

    @Test fun controlBothAnswersStillReachCorrectLines() {
        val left=segments.single { "往左走" in it.text }.segmentIndex
        val right=segments.single { "我走右边" in it.text }.segmentIndex
        val utterances = attr.attribute(book,segments,roles,cfg,
            aiAssignments=mapOf(left to ("林舟" to 0.9f),right to ("苏禾" to 0.9f))).utterances
        assertEquals(listOf("旁白","林舟","苏禾"),utterances.map { it.speakerName })
    }
}
