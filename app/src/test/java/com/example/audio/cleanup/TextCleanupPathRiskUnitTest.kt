package com.example.audio.cleanup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioPlaybackMode
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TextCleanupPathRiskUnitTest {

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
    fun pauseChangeRulesResume_tearsDownStaleSessionAndSubmitsNewCleanedText() = runBlocking {
        val (controller, db) = makeController()
        try {
            val rawParas = listOf(
                "林凡缓缓睁开了双眼。",
                "（求月票！求推荐票！）",
                "窗外雨声渐渐停歇。"
            )
            val initial = controller.loadPreparedChapterForTest(
                bookId = "b_pause_resume",
                chapterIndex = 0,
                rawTitle = "第一章",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = false
            )
            // Simulate an active paused real-time session with stale progress at paragraph 1
            controller.setStateForTest {
                it.copy(
                    isPlaying = false,
                    playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                    currentParagraphIndex = 1,
                    audioPositionMs = 12_500L
                )
            }
            controller.putCachedProgressForTest(
                bookId = "b_pause_resume",
                chapterIndex = 0,
                positionMs = 12_500L,
                paragraphIndex = 1,
                contentHash = initial.rawContentFingerprint,
                spokenContentHash = initial.spokenContentFingerprint
            )

            // Change rules while PAUSED
            val newCfg = TextCleanupConfig(enabled = true)
            controller.applyCleanupConfigChangeForTest(newCfg, replayNow = true)
            // Wait briefly for Dispatchers.Default rule reload to finish
            for (i in 0 until 60) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                if (controller.state.value.cleanupActive) break
                delay(20L)
            }

            val pausedState = controller.state.value
            assertFalse("Must stay paused after rule change while paused", pausedState.isPlaying)
            assertFalse("Stale timeline must be cleared", controller.isTimelinePresentForTest())
            assertEquals(AudioPlaybackMode.TTS_STREAM, pausedState.playbackMode)
            assertEquals(0L, pausedState.audioPositionMs)
            assertEquals(2, pausedState.currentParagraphIndex)
            assertEquals(setOf(1), pausedState.filteredParagraphIndices)

            // Intercept resume dispatch and verify new cleaned text (NOT stale pre-cleanup text) is sent!
            var dispatchedParagraphs: List<String>? = null
            var dispatchedStart = -1
            controller.engineDispatchInterceptorForTest = { _, _, spoken, startIdx, _ ->
                dispatchedParagraphs = spoken
                dispatchedStart = startIdx
                true
            }
            controller.resume()
            for (i in 0 until 60) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                if (dispatchedParagraphs != null) break
                delay(20L)
            }
            assertNotNull(dispatchedParagraphs)
            assertEquals(2, dispatchedStart)
            assertFalse(dispatchedParagraphs!!.any { it.contains("求月票") })
        } finally {
            controller.engineDispatchInterceptorForTest = null
            db.close()
        }
    }

    @Test
    fun pauseChangeRules_keepsCloudCraftAudioUntouched() = runBlocking {
        val (controller, db) = makeController()
        try {
            val rawParas = listOf(
                "本章由XX小说网提供，最新网址：https://example.com",
                "夜色深沉，林凡独自走上山顶。"
            )
            controller.loadPreparedChapterForTest(
                bookId = "b_craft_paused",
                chapterIndex = 0,
                rawTitle = "第一章（求月票）",
                rawParagraphs = rawParas,
                config = TextCleanupConfig(enabled = false),
                isCraftChapterAudio = true
            )
            controller.setStateForTest { it.copy(isPlaying = false, audioPositionMs = 20_000L) }

            controller.applyCleanupConfigChangeForTest(TextCleanupConfig(enabled = true), replayNow = true)
            for (i in 0 until 60) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                if (controller.state.value.cloudAudioCleanupNotice != null) break
                delay(20L)
            }

            val st = controller.state.value
            assertTrue(st.isCraftChapterAudio)
            assertEquals(20_000L, st.audioPositionMs)
            assertNotNull(st.cloudAudioCleanupNotice)
        } finally {
            db.close()
        }
    }

    @Test
    fun ruleScopeHelper_preservesOriginalBookAcrossBookAndSampleSwitches() {
        // Editing book-a's rule while previewing book-b -> defaults to ORIGINAL_BOOK and stays book-a
        val initOtherBook = RuleScopeHelper.initialScopeSelection("book-a", "book-b")
        assertEquals(RuleScopeSelection.ORIGINAL_BOOK, initOtherBook)
        assertEquals("book-a", RuleScopeHelper.resolveSavedBookId("book-a", "book-b", initOtherBook))

        // Editing book-a's rule while previewing built-in sample (null) -> STILL stays book-a
        val initSample = RuleScopeHelper.initialScopeSelection("book-a", null)
        assertEquals(RuleScopeSelection.ORIGINAL_BOOK, initSample)
        assertEquals("book-a", RuleScopeHelper.resolveSavedBookId("book-a", null, initSample))

        // Explicit user change to GLOBAL or CURRENT_BOOK updates target properly
        assertNull(RuleScopeHelper.resolveSavedBookId("book-a", "book-b", RuleScopeSelection.GLOBAL))
        assertEquals("book-b", RuleScopeHelper.resolveSavedBookId("book-a", "book-b", RuleScopeSelection.CURRENT_BOOK))

        // Creating a new rule without a target book disables CURRENT_BOOK scope
        assertFalse(RuleScopeHelper.canUseCurrentBookScope(null))
        assertTrue(RuleScopeHelper.canUseCurrentBookScope("book-b"))
        assertEquals(RuleScopeSelection.GLOBAL, RuleScopeHelper.initialScopeSelection(null, null))
    }

    @Test
    fun trackedText_handlesVariableLengthReplacementsAndRepeatedPhrases() {
        val raw = "“走吧。”VIP测试“走吧。”"
        val tracked = TrackedText.identity(raw)
            .replaceLiteral("VIP测试", "尊贵贵宾") // shortening: 5 -> 4
        assertEquals("“走吧。”尊贵贵宾“走吧。”", tracked.text)
        assertEquals(0 to 5, tracked.projectSpanToRaw(0, 5, raw.length))
        assertEquals(5 to 10, tracked.projectSpanToRaw(5, 9, raw.length))
        assertEquals(10 to 15, tracked.projectSpanToRaw(9, 14, raw.length))

        val lengthened = TrackedText.identity(raw)
            .replaceLiteral("VIP", "超级尊贵贵宾") // lengthening: 3 -> 6
        assertEquals("“走吧。”超级尊贵贵宾测试“走吧。”", lengthened.text)
        assertEquals(0 to 5, lengthened.projectSpanToRaw(0, 5, raw.length))
        assertEquals(5 to 8, lengthened.projectSpanToRaw(5, 11, raw.length))
        assertEquals(10 to 15, lengthened.projectSpanToRaw(13, 18, raw.length))
    }
}
