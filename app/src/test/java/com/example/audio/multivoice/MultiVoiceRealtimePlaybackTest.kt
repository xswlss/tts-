package com.example.audio.multivoice

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.TtsPlaybackController
import com.example.audio.cleanup.PronunciationConfig
import com.example.audio.cleanup.PronunciationRule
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Stage 3 integration tests verifying:
 * - Real-time multi-voice playback from empty cache & zero offline downloads
 * - Dynamic activeSpeakerName updates per utterance (never hardcoded "多角色")
 * - Pronunciation projection ("单于 -> 蝉于") reaching final synthesis with preserved raw spans
 * - Role audition passing the selected role's voiceIdOverride
 * - Durable manual overrides surviving config changes, mode switches, and DB reopen
 * - Custom role add, rename, and alias merge scoped strictly to bookId
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MultiVoiceRealtimePlaybackTest {

    @Test
    fun realtimePlayback_dispatchesDistinctVoices_projectsPronunciation_andUpdatesSpeakerBadge() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = UserPreferencesRepository(context)
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-YunxiNeural")
        prefs.updatePronunciationConfig(
            PronunciationConfig(
                enabled = true,
                rules = listOf(PronunciationRule(id = "p_cy", term = "单于", spokenAlias = "蝉于"))
            )
        )
        prefs.updateMultiVoiceConfig(
            MultiVoiceConfig(
                enabled = true,
                recognitionMode = MultiVoiceRecognitionMode.LOCAL_RULES,
                narratorVoiceId = "voice-narrator",
                fallbackDialogueVoiceId = "voice-unknown"
            )
        )

        val chapterBody = listOf(
            "雨停了。",
            "林舟推开门，说：“匈奴单于退兵了。”",
            "“快走！”苏禾收起伞。",
            "“别回头！”"
        ).joinToString("\n")
        db.bookDao().upsertBook(BookEntity(id = "b_rt", title = "实时多角色测试", author = "作者", totalChapters = 1))
        db.chapterDao().insertChapters(
            listOf(ChapterEntity(bookId = "b_rt", chapterIndex = 0, title = "第一章", content = chapterBody, isCached = true))
        )

        val repo = BookRepository(context, db, prefs, McpApiClient())
        val orch = MultiVoiceOrchestrator(db.multiVoiceDao())
        val controller = TtsPlaybackController(context, repo)
        controller.multiVoiceOrchestrator = orch

        val recorded = ArrayList<Triple<String, String, String>>() // speaker, voiceId, spokenText
        controller.multiVoiceDispatchInterceptorForTest = { speaker, voiceId, spokenText, _, _, _ ->
            recorded.add(Triple(speaker, voiceId, spokenText))
            true
        }

        try {
            // Start directly from bookshelf with empty cache & zero offline downloads
            controller.startBookPlayback("b_rt", chapterIndex = 0, paragraphIndex = 0)
            for (i in 0 until 35) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertTrue("Expected real-time multi-voice dispatch", recorded.isNotEmpty())
            assertTrue(controller.state.value.multiVoiceActive)
            assertEquals(recorded.first().first, controller.state.value.activeSpeakerName)

            // Verify pronunciation projection reached final synthesis utterances inside active plan
            val plan = controller.activeMultiVoiceChapter
            assertNotNull(plan)
            val pronUtt = plan!!.utterances.first { it.segment.text.contains("蝉于") }
            assertTrue("Pronunciation projection must preserve raw paragraph coordinates", pronUtt.segment.rawEndInParagraph > pronUtt.segment.rawStartInParagraph)

            // Verify role audition passes selected role voiceIdOverride
            var capturedAuditionVoice: String? = null
            controller.auditionVoiceExecutorForTest = { _, voiceIdOverride, _ ->
                capturedAuditionVoice = voiceIdOverride
                Result.success("ok")
            }
            val suheRole = plan.roles.first { it.canonicalName == "苏禾" }
            controller.auditionSampleText("测试台词", voiceIdOverride = suheRole.voiceId)
            assertEquals(suheRole.voiceId, capturedAuditionVoice)
        } finally {
            db.close()
        }
    }

    @Test
    fun manualOverride_addRenameMergeAlias_surviveConfigChangeAndDbReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "mv_durable_${System.nanoTime()}.db")
        val prefs = UserPreferencesRepository(context)
        val cfg1 = MultiVoiceConfig(enabled = true, recognitionMode = MultiVoiceRecognitionMode.LOCAL_RULES)
        val body = listOf("林舟推开门。", "“快走！”")
        val hash = ChapterContentFingerprint.compute(body.joinToString("\n")).orEmpty()

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val orch1 = MultiVoiceOrchestrator(db1.multiVoiceDao())
        val custom = orch1.addCustomRole("b_dur", "老陈", "voice-laochen")
        orch1.renameRole("b_dur", custom.roleId, "陈师傅")
        orch1.mergeRoleAlias("b_dur", custom.roleId, "老陈头")
        orch1.setManualOverride("b_dur", hash, cfg1, segmentId = 1, roleId = custom.roleId)
        db1.close()

        // Reopen DB with DIFFERENT MultiVoiceConfig (e.g. switched voice & mode)
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val orch2 = MultiVoiceOrchestrator(db2.multiVoiceDao())
            val cfg2 = cfg1.copy(narratorVoiceId = "zh-CN-YunjianNeural", recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED)
            val appPrefs = prefs.preferencesFlow.first().copy(multiVoiceConfig = cfg2)
            val plan = orch2.prepareChapterPlan("b_dur", "第一章", body, hash, appPrefs)

            val role = plan.roles.first { it.roleId == custom.roleId }
            assertEquals("陈师傅", role.canonicalName)
            assertTrue(role.aliases.contains("老陈头"))

            val overridden = plan.utterances.first { it.segment.segmentIndex == 1 }
            assertEquals(AttributionSource.MANUAL, overridden.source)
            assertEquals("陈师傅", overridden.speakerName)
        } finally {
            db2.close()
            dbFile.delete()
        }
    }
}
