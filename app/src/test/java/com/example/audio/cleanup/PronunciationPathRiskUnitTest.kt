package com.example.audio.cleanup

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioPlaybackMode
import com.example.audio.TtsEngineManager
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PronunciationPathRiskUnitTest {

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
    fun builtinPreset_boundaryGuardsProtectDiverseNonNameSentences() {
        val engine = NovelPronunciationEngine()
        val cfg = PronunciationConfig(enabled = true, enableBuiltinNames = true)
        val untouched = listOf(
            "清单于今日上午归档。",
            "账单于月底结清。",
            "这次出行长达半个月。",
            "他的修行长达百年。",
            "欢乐正在广场上弥漫。",
            "音乐正式响起。",
            "队长孙铭走上前。"
        )
        for (s in untouched) {
            val res = engine.previewSentence(s, cfg, "book-x")
            assertEquals("Expected untouched sentence: $s", s, res.spokenText)
            assertTrue("Expected zero hits for: $s", res.hits.isEmpty())
        }
        val hit = engine.previewSentence("匈奴单于召见了尉迟将军与长孙无忌。", cfg, "book-x")
        assertEquals("匈奴蝉于召见了玉池将军与掌孙无忌。", hit.spokenText)
    }

    @Test
    fun unmatchedRuleChangeDuringPlayback_keepsSessionTimelinePositionAndEdgeKey() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = TtsEngineManager(context)
        val prefs = AppPreferences()
        val prosody = ResolvedEdgeProsody.resolve(prefs.edgeTtsStyle, prefs.edgeTtsStyleIntensity, 0, 0, 0)
        val (controller, db) = makeController()
        try {
            val chanyu = PronunciationRule(id = "chan", term = "单于", spokenAlias = "蝉于")
            val yuchi = PronunciationRule(id = "yuchi", term = "尉迟", spokenAlias = "玉池")
            val rawParas = listOf("匈奴单于下令撤军。", "城外风雪交加。")
            val initialPron = PronunciationConfig(enabled = true, rules = listOf(chanyu))

            val before = controller.loadPreparedChapterForTest(
                bookId = "b_hot",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false,
                pronunciationConfig = initialPron
            )
            controller.setStateForTest {
                it.copy(
                    isPlaying = true,
                    playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                    currentParagraphIndex = 0,
                    audioPositionMs = 9_500L
                )
            }
            var dispatchCount = 0
            controller.engineDispatchInterceptorForTest = { _, _, _, _, _ ->
                dispatchCount++
                true
            }

            // Add an UNMATCHED rule ("尉迟") -> MUST NOT stop, reset position, or trigger re-dispatch
            controller.applySpeechConfigsForTest(
                cleanupConfig = TextCleanupConfig(enabled = false),
                pronunciationConfig = initialPron.copy(rules = listOf(chanyu, yuchi)),
                replayNow = true
            )
            for (i in 0 until 40) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            val afterUnmatched = controller.getActivePreparedChapterForTest()!!
            assertEquals(0, dispatchCount)
            assertTrue(controller.state.value.isPlaying)
            assertEquals(9_500L, controller.state.value.audioPositionMs)
            assertEquals(
                engine.edgeChapterCacheKey("b_hot", 0, before.spokenParagraphsAligned, prefs, prosody, before.configSignature),
                engine.edgeChapterCacheKey("b_hot", 0, afterUnmatched.spokenParagraphsAligned, prefs, prosody, afterUnmatched.configSignature)
            )

            // Modify MATCHED alias ("单于" -> "善宇") -> MUST invalidate and rebuild with new text
            controller.applySpeechConfigsForTest(
                cleanupConfig = TextCleanupConfig(enabled = false),
                pronunciationConfig = PronunciationConfig(enabled = true, rules = listOf(chanyu.copy(spokenAlias = "善宇"))),
                replayNow = true
            )
            for (i in 0 until 60) {
                shadowOf(Looper.getMainLooper()).idle()
                if (dispatchCount > 0) break
                delay(20L)
            }
            assertEquals(1, dispatchCount)
            assertEquals(0L, controller.state.value.audioPositionMs)
            assertEquals("匈奴善宇下令撤军。", controller.getActivePreparedChapterForTest()!!.spokenTextAt(0))
        } finally {
            controller.engineDispatchInterceptorForTest = null
            db.close()
        }
    }

    @Test
    fun auditionIsolation_pausesMainSavesProgressHandlesFailureAndRapidCancel() = runBlocking {
        val (controller, db) = makeController()
        try {
            val rawParas = listOf("第一段正文。", "第二段正文。")
            controller.loadPreparedChapterForTest(
                bookId = "b_aud",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false
            )
            controller.setStateForTest {
                it.copy(
                    isPlaying = true,
                    playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                    currentParagraphIndex = 1,
                    audioPositionMs = 14_200L,
                    errorMessage = null
                )
            }

            // 1. Audition while playing pauses main playback and preserves position/paragraph
            controller.auditionExecutorForTest = { _, _ -> Result.success("试听成功") }
            val okRes = controller.auditionSampleText("测试词组")
            assertTrue(okRes.isSuccess)
            assertFalse("Main playback must pause during audition", controller.state.value.isPlaying)
            assertEquals(1, controller.state.value.currentParagraphIndex)
            assertEquals(14_200L, controller.state.value.audioPositionMs)
            assertEquals(0, controller.state.value.chapterIndex)

            // 2. Audition failure while paused must NOT advance paragraph, reset pos, or trip circuit breaker
            controller.auditionExecutorForTest = { _, _ -> Result.failure(IllegalStateException("引擎未就绪")) }
            val failRes = controller.auditionSampleText("测试失败")
            assertTrue(failRes.isFailure)
            assertFalse(controller.state.value.isPlaying)
            assertEquals(1, controller.state.value.currentParagraphIndex)
            assertEquals(14_200L, controller.state.value.audioPositionMs)
            assertNull(controller.state.value.errorMessage)
            assertFalse(controller.onlineCircuitBreaker.shouldBypassOnline())

            // 3. Rapid cancel/superseded request leaves main book state untouched
            controller.auditionExecutorForTest = { _, _ -> Result.failure(CancellationException("已被新请求替代")) }
            val cancelRes = controller.auditionSampleText("旧请求")
            assertTrue(cancelRes.isFailure)
            assertEquals(1, controller.state.value.currentParagraphIndex)
            assertEquals(14_200L, controller.state.value.audioPositionMs)

            // 4. Stopping audition keeps main paused cleanly
            controller.stopAudition()
            assertFalse(controller.state.value.isPlaying)
            assertEquals(14_200L, controller.state.value.audioPositionMs)
        } finally {
            controller.auditionExecutorForTest = null
            db.close()
        }
    }

    @Test
    fun timelineIdentity_distinguishesCraftRealtimeVoiceAndProsody() = runBlocking {
        val (controller, db) = makeController()
        try {
            val basePrefs = AppPreferences(ttsEngineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-XiaoxiaoNeural")
            val otherVoicePrefs = basePrefs.copy(neuralVoiceId = "zh-CN-YunxiNeural")
            val sysPrefs = basePrefs.copy(ttsEngineType = TtsEngineType.SYSTEM_TTS)
            val tunedPrefs = basePrefs.copy(edgeTtsRatePercent = 20)

            val idEdge1 = controller.computeTimelineIdentity(false, "raw1", "spk1", basePrefs)
            val idEdgeSame = controller.computeTimelineIdentity(false, "raw1", "spk1", basePrefs)
            val idOtherVoice = controller.computeTimelineIdentity(false, "raw1", "spk1", otherVoicePrefs)
            val idSystem = controller.computeTimelineIdentity(false, "raw1", "spk1", sysPrefs)
            val idTuned = controller.computeTimelineIdentity(false, "raw1", "spk1", tunedPrefs)

            assertEquals(idEdge1, idEdgeSame)
            assertNotEquals(idEdge1, idOtherVoice)
            assertNotEquals(idEdge1, idSystem)
            assertNotEquals(idEdge1, idTuned)

            // Verify DB persistence stores sourceIdentity cleanly
            db.bookDao().upsertBook(BookEntity(id = "b_id", title = "身份书", totalChapters = 1))
            db.chapterDao().insertChapters(
                listOf(ChapterEntity(bookId = "b_id", chapterIndex = 0, title = "章1", content = "正文", wordCount = 2))
            )
            db.chapterDao().updateChapterAudioProgress("b_id", 0, 8_800L, 1, sourceIdentity = idEdge1)
            val loaded = db.chapterDao().getChapter("b_id", 0)!!
            assertEquals(idEdge1, loaded.lastAudioSourceIdentity)
            assertEquals(8_800L, loaded.lastAudioPositionMs)
        } finally {
            db.close()
        }
    }

    @Test
    fun pauseDuringBackgroundRuleRecompute_neverResurrectsPlayback() = runBlocking {
        val (controller, db) = makeController()
        try {
            val rawParas = (0 until 200).map { "匈奴单于第${it}段正在推进。" }
            controller.loadPreparedChapterForTest(
                bookId = "b_stale",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false
            )
            controller.setStateForTest { it.copy(isPlaying = true, currentParagraphIndex = 5, audioPositionMs = 4_000L) }

            var dispatchCount = 0
            controller.engineDispatchInterceptorForTest = { _, _, _, _, _ ->
                dispatchCount++
                true
            }
            controller.applySpeechConfigsForTest(
                cleanupConfig = TextCleanupConfig(enabled = false),
                pronunciationConfig = PronunciationConfig(
                    enabled = true,
                    rules = listOf(PronunciationRule(id = "p1", term = "单于", spokenAlias = "善宇"))
                ),
                replayNow = true
            )
            // User immediately pauses while recompute is in flight
            controller.pause()
            for (i in 0 until 40) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertFalse("Stale background rule recompute must never resurrect playback", controller.state.value.isPlaying)
            assertEquals(0, dispatchCount)
        } finally {
            controller.engineDispatchInterceptorForTest = null
            db.close()
        }
    }
}
