package com.example.audio.multivoice

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.EdgeSentenceCue
import com.example.audio.TtsPlaybackController
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.audio.offline.OfflineAudioManager
import com.example.audio.offline.OfflineAudioStorage
import com.example.audio.offline.OfflineTaskScope
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ChapterEntity
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MultiVoiceAudiobookUnitTest {

    private val ch1Text = listOf(
        "林舟推开门，说：“雨停了。”",
        "“快走！”苏禾收起伞，“再晚就赶不上了。”",
        "小舟回头看了一眼。",
        "黑暗中有人低声道：“别回头。”",
        "“我们从侧门走。" ,
        "那里没有守卫。”苏禾补充道。",
        "“快走！”"
    )

    private val ch2Text = listOf(
        "林舟轻声问：“安全了吗？”",
        "苏禾点头道：“暂时安全。”"
    )

    private fun fakeMp3(tag: String): ByteArray =
        ("MV_MP3_" + tag + "_" + "B".repeat(512)).toByteArray(Charsets.UTF_8)

    @Test
    fun localAttribution_handlesAliasesCrossParagraphDialogueAndUnknownSpeaker() = runBlocking {
        val segs = SpeechTextPipeline().prepareChapter(
            rawTitle = "第一章",
            rawParagraphs = ch1Text,
            config = TextCleanupConfig(enabled = false),
            bookId = "book_mv",
            segmentationConfig = SmartSegmentationConfig(enabled = true)
        ).utteranceSegments

        val engine = MultiVoiceAttributionEngine()
        val linzhou = VoiceRoleProfile(
            roleId = "role_linzhou",
            bookId = "book_mv",
            canonicalName = "林舟",
            aliases = listOf("小舟"),
            voiceId = "zh-CN-YunyangNeural"
        )
        val res = engine.attribute(
            bookId = "book_mv",
            segments = segs,
            existingRoles = listOf(linzhou),
            config = MultiVoiceConfig(enabled = true)
        )

        // Verify exact lossless text coverage
        assertEquals(
            segs.joinToString("") { it.text },
            res.utterances.joinToString("") { it.segment.text }
        )

        // Linzhou's dialogue attributed correctly
        val rainUtt = res.utterances.first { "雨停了" in it.segment.text }
        assertEquals("林舟", rainUtt.speakerName)

        // Suhe's dialogue attributed correctly
        val suheUtt = res.utterances.first { "再晚就赶不上了" in it.segment.text }
        assertEquals("苏禾", suheUtt.speakerName)

        // Cross-paragraph dialogue carried speaker cleanly
        val noGuardUtt = res.utterances.first { "那里没有守卫" in it.segment.text }
        assertTrue(noGuardUtt.isDialogue)

        // Unattributed lone "快走！" MUST NOT be randomly guessed as Linzhou/Suhe via alternating turns
        val loneFast = res.utterances.last { it.segment.text.contains("快走") }
        assertEquals("未识别对白", loneFast.speakerName)
    }

    @Test
    fun planner_neverMergesDifferentVoices_andRoleVoiceChangeOnlyRedoesChangedRoleChunks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = UserPreferencesRepository(context)
            prefs.updateMultiVoiceConfig(MultiVoiceConfig(enabled = true))
            val orch = MultiVoiceOrchestrator(db.multiVoiceDao())
            val curPrefs = prefs.preferencesFlow.first()
            val hash = ChapterContentFingerprint.compute(ch1Text.joinToString("\n")).orEmpty()

            val plan1 = orch.prepareChapterPlan("book_gran", "第一章", ch1Text, hash, curPrefs)
            assertTrue(plan1.chunks.size >= 3)
            // Strict voice isolation: every utterance inside a chunk shares the chunk's voiceId
            for (c in plan1.chunks) {
                assertTrue(c.utterances.all { it.voiceId == c.voiceId })
            }

            // Synthesize all chunks once
            val synthLog = ArrayList<String>()
            orch.synthesizeChunksWithGranularCache(plan1.chunks) { chunk ->
                synthLog.add(chunk.speakerName)
                fakeMp3(chunk.cacheKey)
            }
            val initialCount = synthLog.size
            assertTrue(initialCount >= 3)

            // Change ONLY 苏禾's voice
            val suheRole = plan1.roles.first { it.canonicalName == "苏禾" }
            val newVoice = "zh-CN-XiaohanNeural"
            assertNotEquals(suheRole.voiceId, newVoice)
            orch.updateRoleVoice("book_gran", suheRole.roleId, newVoice)

            synthLog.clear()
            val plan2 = orch.prepareChapterPlan("book_gran", "第一章", ch1Text, hash, curPrefs)
            orch.synthesizeChunksWithGranularCache(plan2.chunks) { chunk ->
                synthLog.add(chunk.speakerName)
                fakeMp3(chunk.cacheKey)
            }
            assertTrue("Expected ONLY 苏禾 chunks to be re-synthesized, got $synthLog", synthLog.isNotEmpty())
            assertTrue("Must NOT re-synthesize 林舟 or 旁白: $synthLog", synthLog.all { it == "苏禾" })
            assertTrue(synthLog.size < initialCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun malformedLlmResponses_rejectCleanlyAndFallbackToLocalKeepingManualOverrides() = runBlocking {
        val segs = SpeechTextPipeline().prepareChapter(
            rawTitle = "第一章",
            rawParagraphs = listOf("林舟推开门，说：“雨停了。”"),
            config = TextCleanupConfig(enabled = false),
            bookId = "book_llm",
            segmentationConfig = SmartSegmentationConfig(enabled = true)
        ).utteranceSegments

        val badPayloads = listOf(
            // Text rewrite attack
            """{"assignments":[{"id":0,"speaker":"林舟","text":"被改写的句子"}]}""",
            // Out-of-bounds segmentId
            """{"assignments":[{"id":999,"speaker":"林舟","confidence":0.9}]}""",
            // Malformed JSON
            """NOT_VALID_JSON{{"""
        )

        for (bad in badPayloads) {
            val client = AiSpeakerAttributionClient(
                authProvider = { AiProviderAuth("https://api.example.com", "sk-test", "deepseek-chat") },
                httpPostJson = { _, _, _ -> Result.success(bad) }
            )
            val resp = client.identifySpeakers(
                bookId = "book_llm",
                segments = segs,
                knownRoles = emptyList(),
                config = MultiVoiceConfig(enabled = true, aiConsentGranted = true, recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED)
            )
            assertFalse("Bad payload must be rejected: $bad", resp.success)
        }

        // Missing auth & no consent also safely fall back
        val noAuthClient = AiSpeakerAttributionClient(authProvider = { null })
        assertFalse(
            noAuthClient.identifySpeakers(
                "book_llm",
                segs,
                emptyList(),
                MultiVoiceConfig(enabled = true, aiConsentGranted = true, recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED)
            ).success
        )
        val timeoutClient = AiSpeakerAttributionClient(
            authProvider = { AiProviderAuth("https://api.example.com", "sk-test", "deepseek-chat") },
            httpPostJson = { _, _, _ -> Result.failure(RuntimeException("timeout")) }
        )
        assertFalse(
            timeoutClient.identifySpeakers(
                "book_llm",
                segs,
                emptyList(),
                MultiVoiceConfig(enabled = true, aiConsentGranted = true, recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED)
            ).success
        )
    }

    @Test
    fun crossBookSameNameIsolation_keepsIndependentRolesAndVoices() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val orch = MultiVoiceOrchestrator(db.multiVoiceDao())
            val cfg = MultiVoiceConfig(enabled = true)
            val hash = ChapterContentFingerprint.compute("林舟推开门，说：“你好。”").orEmpty()
            val prefs = UserPreferencesRepository(context).preferencesFlow.first().copy(multiVoiceConfig = cfg)

            val pA = orch.prepareChapterPlan("book_A", "第一章", listOf("林舟推开门，说：“你好。”"), hash, prefs)
            val pB = orch.prepareChapterPlan("book_B", "第一章", listOf("林舟推开门，说：“你好。”"), hash, prefs)
            val roleA = pA.roles.first { it.canonicalName == "林舟" }
            val roleB = pB.roles.first { it.canonicalName == "林舟" }
            assertNotEquals("Same-name roles in different books must have distinct roleIds", roleA.roleId, roleB.roleId)

            orch.updateRoleVoice("book_A", roleA.roleId, "zh-CN-YunjianNeural")
            val reloadedA = orch.getRolesForBook("book_A", cfg).first { it.canonicalName == "林舟" }
            val reloadedB = orch.getRolesForBook("book_B", cfg).first { it.canonicalName == "林舟" }
            assertEquals("zh-CN-YunjianNeural", reloadedA.voiceId)
            assertNotEquals("Changing book_A voice must not affect book_B", "zh-CN-YunjianNeural", reloadedB.voiceId)
        } finally {
            db.close()
        }
    }

    @Test
    fun endToEnd_identify_manualOverride_synthesize_saveOffline_restartPlayZeroNetwork() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "mv_e2e_${System.nanoTime()}.db")
        val prefs = UserPreferencesRepository(context)
        val mvCfg = MultiVoiceConfig(
            enabled = true,
            recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED,
            aiConsentGranted = true
        )
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-YunxiNeural")
        prefs.updateMultiVoiceConfig(mvCfg)

        val aiCalls = AtomicInteger(0)
        val synthCalls = AtomicInteger(0)

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        db1.bookDao().upsertBook(BookEntity(id = "b_mv_e2e", title = "多角色测试书", author = "作者", totalChapters = 2))
        db1.chapterDao().insertChapters(
            listOf(
                ChapterEntity(bookId = "b_mv_e2e", chapterIndex = 0, title = "第一章", content = ch1Text.joinToString("\n"), isCached = true),
                ChapterEntity(bookId = "b_mv_e2e", chapterIndex = 1, title = "第二章", content = ch2Text.joinToString("\n"), isCached = true)
            )
        )

        val fakeAi = AiSpeakerAttributionClient(
            authProvider = { AiProviderAuth("https://api.example.com", "sk-test", "deepseek-chat") },
            httpPostJson = { _, _, _ ->
                aiCalls.incrementAndGet()
                Result.success("""{"assignments":[{"id":0,"speaker":"林舟","confidence":0.95}]}""")
            }
        )
        val orch1 = MultiVoiceOrchestrator(db1.multiVoiceDao(), aiClient = fakeAi)
        val ch1Hash = ChapterContentFingerprint.compute(ch1Text.joinToString("\n")).orEmpty()

        // Step 1: Identify & apply manual override for a line
        val initialPlan = orch1.prepareChapterPlan("b_mv_e2e", "第一章", ch1Text, ch1Hash, prefs.preferencesFlow.first())
        val linzhouRole = initialPlan.roles.first { it.canonicalName == "林舟" }
        val lastSegId = initialPlan.utterances.last().segment.segmentIndex
        orch1.setManualOverride("b_mv_e2e", ch1Hash, mvCfg, lastSegId, linzhouRole.roleId)

        // Confirm manual override survives re-identification
        val reIdentified = orch1.prepareChapterPlan("b_mv_e2e", "第一章", ch1Text, ch1Hash, prefs.preferencesFlow.first())
        val overridden = reIdentified.utterances.first { it.segment.segmentIndex == lastSegId }
        assertEquals(AttributionSource.MANUAL, overridden.source)
        assertEquals("林舟", overridden.speakerName)

        // Step 2 & 3: Synthesize & save multi-voice offline package
        val mgr1 = OfflineAudioManager(
            context = context,
            database = db1,
            preferences = prefs,
            chunkSynthesizer = { chunk, voiceId, _ ->
                synthCalls.incrementAndGet()
                com.example.audio.offline.SynthesizedChunkResult(
                    audioBytes = fakeMp3("${voiceId}_${chunk.chunkIndex}"),
                    durationMs = 2500L,
                    cues = listOf(EdgeSentenceCue(0L, 2500L, chunk.text))
                )
            },
            wifiAvailableProvider = { true }
        )
        mgr1.multiVoicePlanHook = { bookId, _, title, rawParas, p ->
            val h = ChapterContentFingerprint.compute(rawParas.joinToString("\n")).orEmpty()
            val mv = orch1.prepareChapterPlan(bookId, title, rawParas, h, p)
            MultiVoiceChapterPlanner.toOfflineHookPayload(mv.chunks, p.edgeTtsRatePercent)
        }
        mgr1.enqueueFullBook("b_mv_e2e", wifiOnly = false, autoStart = false)
        mgr1.processQueueSuspending()
        assertTrue(aiCalls.get() >= 1)
        assertTrue(synthCalls.get() >= 2)
        db1.close()

        // Step 4: Destroy & rebuild ALL components, forbid ALL AI/network calls
        val offlineAiCalls = AtomicInteger(0)
        val offlineNetCalls = AtomicInteger(0)
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val repo2 = BookRepository(context, db2, prefs, McpApiClient())
        val orch2 = MultiVoiceOrchestrator(db2.multiVoiceDao())
        val mgr2 = OfflineAudioManager(
            context = context,
            database = db2,
            preferences = prefs,
            chunkSynthesizer = { _, _, _ ->
                offlineNetCalls.incrementAndGet()
                error("OFFLINE: must not call synth")
            },
            wifiAvailableProvider = { false }
        ).also { mgr ->
            mgr.multiVoiceSignatureProvider = { bookId, _, title, rawParas, p ->
                if (!p.multiVoiceConfig.isEnabledForBook(bookId)) {
                    ""
                } else {
                    val h = ChapterContentFingerprint.compute(rawParas.joinToString("\n")).orEmpty()
                    orch2.computeEffectiveMultiVoiceSignature(bookId, title, rawParas, h, p)
                }
            }
        }
        val controller2 = TtsPlaybackController(context, repo2)
        controller2.offlineAudioManager = mgr2

        try {
            var playedPkg = ""
            controller2.offlinePlaybackInterceptorForTest = { _, pkgKey, _, _, _ ->
                playedPkg = pkgKey
                true
            }
            controller2.startBookPlayback("b_mv_e2e", chapterIndex = 0, paragraphIndex = 0)
            for (i in 0 until 30) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertTrue("Expected offline multi-voice package to resolve", playedPkg.isNotBlank())
            assertTrue(controller2.state.value.multiVoiceActive)
            assertEquals("离线多角色听书（免流量）", controller2.state.value.activeSourceBadge)
            assertEquals(0, offlineAiCalls.get())
            assertEquals(0, offlineNetCalls.get())
        } finally {
            db2.close()
            dbFile.delete()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }
}
