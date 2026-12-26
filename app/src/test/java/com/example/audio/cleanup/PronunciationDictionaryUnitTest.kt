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
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PronunciationDictionaryUnitTest {

    private val pipeline = SpeechTextPipeline()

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
    fun independentSwitches_pronunciationWorksWithCleanupOffAndChainsWhenBothOn() {
        val raw = listOf("单于笑着走来。", "（求月票！）")
        val pronOnly = PronunciationConfig(
            enabled = true,
            rules = listOf(PronunciationRule(id = "r1", term = "单于", spokenAlias = "蝉于"))
        )

        // Cleanup OFF + Pronunciation ON
        val p1 = pipeline.prepareChapter("第一章", raw, TextCleanupConfig(enabled = false), "b1", pronOnly)
        assertEquals("蝉于笑着走来。", p1.spokenTextAt(0))
        assertEquals("（求月票！）", p1.spokenTextAt(1))
        assertNotEquals(p1.rawContentFingerprint, p1.spokenContentFingerprint)

        // Cleanup ON + Pronunciation OFF
        val p2 = pipeline.prepareChapter("第一章", raw, TextCleanupConfig(enabled = true), "b1", PronunciationConfig(enabled = false))
        assertEquals("单于笑着走来。", p2.spokenTextAt(0))
        assertEquals("", p2.spokenTextAt(1))

        // Both ON
        val p3 = pipeline.prepareChapter("第一章", raw, TextCleanupConfig(enabled = true), "b1", pronOnly)
        assertEquals("蝉于笑着走来。", p3.spokenTextAt(0))
        assertEquals("", p3.spokenTextAt(1))
    }

    @Test
    fun longestMatchFirst_scopePrecedence_andNoCascadingReplacement() {
        val pronConfig = PronunciationConfig(
            enabled = true,
            enableBuiltinNames = true, // includes 单于→蝉于, 长孙→掌孙
            rules = listOf(
                // Global overrides built-in 单于
                PronunciationRule(id = "g1", term = "单于", spokenAlias = "善宇"),
                // Book rule overrides global 单于 for bookA only
                PronunciationRule(id = "b1", term = "单于", spokenAlias = "山羽", bookId = "bookA"),
                // Longer term beats shorter built-in 长孙 at same position
                PronunciationRule(id = "g2", term = "长孙无忌", spokenAlias = "掌孙乌技"),
                // Cascading trap: 甲乙→丙丁, 丙丁→戊己 MUST NOT chain when matching 甲乙
                PronunciationRule(id = "c1", term = "甲乙", spokenAlias = "丙丁"),
                PronunciationRule(id = "c2", term = "丙丁", spokenAlias = "戊己")
            )
        )

        val raw = listOf("单于会见长孙无忌与长孙，甲乙和丙丁同行。")
        val resA = pipeline.prepareChapter("章", raw, TextCleanupConfig(enabled = false), "bookA", pronConfig)
        assertEquals("山羽会见掌孙乌技与掌孙，丙丁和戊己同行。", resA.spokenTextAt(0))

        val resB = pipeline.prepareChapter("章", raw, TextCleanupConfig(enabled = false), "bookB", pronConfig)
        assertEquals("善宇会见掌孙乌技与掌孙，丙丁和戊己同行。", resB.spokenTextAt(0))
    }

    @Test
    fun builtinPresets_defaultOffAndContainOnlyMultiCharacterTerms() {
        val defaultCfg = PronunciationConfig()
        assertFalse(defaultCfg.enabled)
        assertFalse(defaultCfg.enableBuiltinNames)
        assertTrue(BuiltinPronunciationPresets.entries.all { it.term.length >= 2 })
        assertTrue(BuiltinPronunciationPresets.entries.all { it.spokenAlias.isNotBlank() })
    }

    @Test
    fun variableLengthAliasAndRepeatedDialogue_projectExactRawHighlightSpans() {
        val pronConfig = PronunciationConfig(
            enabled = true,
            rules = listOf(
                PronunciationRule(id = "r1", term = "重瞳", spokenAlias = "重重瞳影"), // 2 -> 4 lengthening
                PronunciationRule(id = "r2", term = "阿房宫", spokenAlias = "旁宫")    // 3 -> 2 shortening
            )
        )
        val raw = "“走吧。”重瞳与阿房宫“走吧。”"
        val prepared = pipeline.prepareChapter("章", listOf(raw), TextCleanupConfig(enabled = false), "b1", pronConfig)
        assertEquals("“走吧。”重重瞳影与旁宫“走吧。”", prepared.spokenTextAt(0))

        assertEquals(0 to 5, prepared.mapSpokenSpanToRawSpan(0, 0, 5))   // first “走吧。”
        assertEquals(5 to 7, prepared.mapSpokenSpanToRawSpan(0, 5, 9))   // 重重瞳影 -> 重瞳
        assertEquals(8 to 11, prepared.mapSpokenSpanToRawSpan(0, 10, 12)) // 旁宫 -> 阿房宫
        assertEquals(11 to 16, prepared.mapSpokenSpanToRawSpan(0, 12, 17)) // second “走吧。”
    }

    @Test
    fun unaffectedOtherBooksAndChapters_keepLegacyCacheKey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = TtsEngineManager(context)
        val prefs = AppPreferences()
        val prosody = ResolvedEdgeProsody.resolve(prefs.edgeTtsStyle, prefs.edgeTtsStyleIntensity, 0, 0, 0)
        val pronConfig = PronunciationConfig(
            enabled = true,
            rules = listOf(PronunciationRule(id = "r1", term = "单于", spokenAlias = "蝉于"))
        )

        val unaffected = listOf("雨夜寒凉，剑光划破长空。")
        val affected = listOf("单于率领铁骑渡河。")

        val offUnaffected = pipeline.prepareChapter("一", unaffected, TextCleanupConfig(enabled = false), "b_other", PronunciationConfig(enabled = false))
        val onUnaffected = pipeline.prepareChapter("一", unaffected, TextCleanupConfig(enabled = false), "b_other", pronConfig)
        assertEquals(offUnaffected.spokenContentFingerprint, onUnaffected.spokenContentFingerprint)
        assertEquals(
            engine.edgeChapterCacheKey("b_other", 0, offUnaffected.spokenParagraphsAligned, prefs, prosody, offUnaffected.configSignature),
            engine.edgeChapterCacheKey("b_other", 0, onUnaffected.spokenParagraphsAligned, prefs, prosody, onUnaffected.configSignature)
        )

        val offAffected = pipeline.prepareChapter("二", affected, TextCleanupConfig(enabled = false), "b_hit", PronunciationConfig(enabled = false))
        val onAffected = pipeline.prepareChapter("二", affected, TextCleanupConfig(enabled = false), "b_hit", pronConfig)
        assertNotEquals(offAffected.spokenContentFingerprint, onAffected.spokenContentFingerprint)
        assertNotEquals(
            engine.edgeChapterCacheKey("b_hit", 0, offAffected.spokenParagraphsAligned, prefs, prosody, offAffected.configSignature),
            engine.edgeChapterCacheKey("b_hit", 0, onAffected.spokenParagraphsAligned, prefs, prosody, onAffected.configSignature)
        )
    }

    @Test
    fun pauseEditPronunciationResume_submitsAliasedTextAndCloudAudioOnlyNotices() = runBlocking {
        val (controller, db) = makeController()
        try {
            val rawParas = listOf("单于站在城墙上。", "远方号角吹响。")
            controller.loadPreparedChapterForTest(
                bookId = "b_pron_rt",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false,
                pronunciationConfig = PronunciationConfig(enabled = false)
            )
            controller.setStateForTest {
                it.copy(
                    isPlaying = false,
                    playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                    currentParagraphIndex = 0,
                    audioPositionMs = 5_000L
                )
            }

            val pronOn = PronunciationConfig(
                enabled = true,
                rules = listOf(PronunciationRule(id = "p1", term = "单于", spokenAlias = "蝉于"))
            )
            controller.applySpeechConfigsForTest(TextCleanupConfig(enabled = false), pronOn, replayNow = true)
            for (i in 0 until 60) {
                shadowOf(Looper.getMainLooper()).idle()
                if (controller.state.value.pronunciationActive) break
                delay(20L)
            }

            assertTrue(controller.state.value.pronunciationActive)
            assertEquals(1, controller.state.value.pronunciationHitCount)
            assertFalse(controller.state.value.isPlaying)
            assertEquals(0L, controller.state.value.audioPositionMs)

            var dispatched: List<String>? = null
            controller.engineDispatchInterceptorForTest = { _, _, spoken, _, _ ->
                dispatched = spoken
                true
            }
            controller.resume()
            for (i in 0 until 60) {
                shadowOf(Looper.getMainLooper()).idle()
                if (dispatched != null) break
                delay(20L)
            }
            assertNotNull(dispatched)
            assertEquals("蝉于站在城墙上。", dispatched!![0])

            // Cloud craft audio stays intact and shows non-destructive notice
            controller.loadPreparedChapterForTest(
                bookId = "b_pron_craft",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = true,
                pronunciationConfig = pronOn
            )
            assertTrue(controller.state.value.isCraftChapterAudio)
            assertNotNull(controller.state.value.cloudAudioCleanupNotice)
            assertTrue(controller.state.value.cloudAudioCleanupNotice!!.contains("发音词典"))
        } finally {
            controller.engineDispatchInterceptorForTest = null
            db.close()
        }
    }

    @Test
    fun configJsonRoundTrip_andScopePreservationWork() {
        val original = PronunciationConfig(
            enabled = true,
            enableBuiltinNames = true,
            rules = listOf(
                PronunciationRule(id = "x1", term = "单于", spokenAlias = "蝉于", pinyinNote = "chán yú", bookId = "book-a")
            )
        )
        val restored = PronunciationConfig.fromJson(original.toJson())
        assertEquals(original, restored)
        assertFalse(PronunciationConfig.fromJson("{bad-json").enabled)

        // Editing book-a rule while previewing book-b keeps book-a unless user changes scope
        val sel = RuleScopeHelper.initialScopeSelection("book-a", "book-b")
        assertEquals(RuleScopeSelection.ORIGINAL_BOOK, sel)
        assertEquals("book-a", RuleScopeHelper.resolveSavedBookId("book-a", "book-b", sel))
    }
}
