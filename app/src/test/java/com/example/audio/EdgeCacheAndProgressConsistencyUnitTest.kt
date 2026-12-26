package com.example.audio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.AppPreferences
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EdgeCacheAndProgressConsistencyUnitTest {

    @Test
    fun edgeChapterCacheKey_invalidatesOnMiddleCharEdit_andReusesAcrossIndexReorder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = TtsEngineManager(context)
        val prefs = AppPreferences()
        val prosody = ResolvedEdgeProsody.resolve(
            styleName = prefs.edgeTtsStyle,
            styleIntensity = prefs.edgeTtsStyleIntensity,
            ratePercent = prefs.edgeTtsRatePercent,
            pitchHz = prefs.edgeTtsPitchHz,
            volumePercent = prefs.edgeTtsVolumePercent
        )

        val head = "序段".repeat(30) // > 48 chars so middle change is outside old head/tail sample!
        val tail = "尾段".repeat(30)
        val original = listOf(head, "中间关键剧情是主角赢得了胜利。", tail)
        val modified = listOf(head, "中间关键剧情是主角输掉了胜利。", tail)

        val keyOrig = manager.edgeChapterCacheKey("book_x", chapterIndex = 0, paragraphs = original, prefs = prefs, prosody = prosody)
        val keyModified = manager.edgeChapterCacheKey("book_x", chapterIndex = 0, paragraphs = modified, prefs = prefs, prosody = prosody)
        val keyReordered = manager.edgeChapterCacheKey("book_x", chapterIndex = 5, paragraphs = original, prefs = prefs, prosody = prosody)

        assertNotEquals("Single-character edit in middle MUST invalidate Edge cache key", keyOrig, keyModified)
        assertEquals("Reordering chapterIndex with identical text MUST preserve Edge cache key", keyOrig, keyReordered)
    }

    @Test
    fun progressCache_clearsCompletelyOnBookContentInvalidation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val repo = BookRepository(context, db, UserPreferencesRepository(context), McpApiClient())
        val controller = TtsPlaybackController(context, repo)

        val hash = ChapterContentFingerprint.compute("测试章节正文")
        assertNotNull(hash)
        controller.putCachedProgressForTest("book_a", 0, 15_000L, 2, hash)
        controller.putCachedProgressForTest("book_b", 0, 22_000L, 4, hash)

        assertEquals(15_000L to 2, controller.getCachedProgressForTest("book_a", 0))
        controller.invalidateBookProgressCache("book_a")

        assertNull("Invalidated book cache must be cleared", controller.getCachedProgressForTest("book_a", 0))
        assertEquals("Other books must stay untouched", 22_000L to 4, controller.getCachedProgressForTest("book_b", 0))
    }
}
