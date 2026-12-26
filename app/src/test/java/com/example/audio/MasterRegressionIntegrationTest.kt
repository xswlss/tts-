package com.example.audio

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.cleanup.PronunciationConfig
import com.example.audio.cleanup.PronunciationRule
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.audio.multivoice.MultiVoiceAttributionEngine
import com.example.audio.multivoice.MultiVoiceChapterPlanner
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.audio.multivoice.VoiceRoleProfile
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterEntity
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Cross-phase master regression suite verifying combined 2.1 + 2.2 + 2.3 + 2.5 pipeline integrity,
 * raw database preservation, and 2,000-character JVM performance bounds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MasterRegressionIntegrationTest {

    @Test
    fun combinedPipeline_preservesRawDbTextBookmarksAndReadingRecords() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val rawParas = listOf(
                "求月票！求推荐票！",
                "林舟推开门，说：“匈奴单于已经退兵了！”",
                "“快走！”苏禾收起伞，“天色不早了。”"
            )
            val rawBody = rawParas.joinToString("\n")

            kotlinx.coroutines.runBlocking {
                db.bookDao().upsertBook(
                    BookEntity(
                        id = "b_master",
                        title = "总验收测试书",
                        author = "作者",
                        totalChapters = 1,
                        currentChapterIndex = 0,
                        currentParagraphIndex = 1
                    )
                )
                db.chapterDao().insertChapters(
                    listOf(
                        ChapterEntity(
                            bookId = "b_master",
                            chapterIndex = 0,
                            title = "第一章 总验收",
                            content = rawBody,
                            wordCount = rawBody.length,
                            isCached = true
                        )
                    )
                )
                db.bookmarkDao().insertBookmark(
                    BookmarkEntity(
                        bookId = "b_master",
                        chapterIndex = 0,
                        chapterTitle = "第一章 总验收",
                        paragraphIndex = 1,
                        excerpt = "匈奴单于已经退兵了",
                        createdAt = 123456L
                    )
                )

                val cleanup = TextCleanupConfig(enabled = true)
                val pron = PronunciationConfig(
                    enabled = true,
                    rules = listOf(PronunciationRule(id = "r1", term = "单于", spokenAlias = "蝉于"))
                )
                val seg = SmartSegmentationConfig(enabled = true)

                val prepared = SpeechTextPipeline().prepareChapter(
                    rawTitle = "第一章 总验收",
                    rawParagraphs = rawParas,
                    config = cleanup,
                    bookId = "b_master",
                    pronunciationConfig = pron,
                    segmentationConfig = seg
                )
                // Cleanup filtered ad promo line; pronunciation replaced 单于 -> 蝉于 in spoken output
                assertTrue(prepared.filteredParagraphCount >= 1)
                assertTrue(prepared.spokenParagraphsAligned.any { "蝉于" in it })
                assertTrue(prepared.utteranceSegments.isNotEmpty())

                // Multi-voice runs on readable segments and strictly isolates voices
                val mvAttr = MultiVoiceAttributionEngine().attribute(
                    bookId = "b_master",
                    segments = prepared.utteranceSegments,
                    existingRoles = listOf(
                        VoiceRoleProfile("role_lz", "b_master", "林舟", listOf("小舟"), "zh-CN-YunyangNeural")
                    ),
                    config = MultiVoiceConfig(enabled = true)
                )
                val mvPlan = MultiVoiceChapterPlanner.buildMultiVoicePlan(mvAttr.utterances)
                assertTrue(mvPlan.isNotEmpty())
                for (c in mvPlan) {
                    assertTrue(c.utterances.all { it.voiceId == c.voiceId })
                }

                // Verify DB raw text, bookmarks, and reading progress remain 100% untouched
                assertEquals(rawBody, db.chapterDao().getChapter("b_master", 0)!!.content)
                assertEquals(1, db.bookDao().getBookById("b_master")!!.currentParagraphIndex)
                assertFalse(db.bookmarkDao().observeBookmarksForBook("b_master").first().isEmpty())
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun benchmark_twoThousandCharChapter_fullPipelineAndMultiVoiceUnderBudget() {
        val base = "林舟推开门，说：“山雨欲来风满楼！”“快走！”苏禾收起伞。"
        val paras = (1..75).map { base }
        val totalChars = paras.sumOf { it.length }
        assertTrue(totalChars >= 2000)

        val startNs = System.nanoTime()
        val prepared = SpeechTextPipeline().prepareChapter(
            rawTitle = "性能基准章",
            rawParagraphs = paras,
            config = TextCleanupConfig(enabled = true),
            bookId = "b_bench",
            pronunciationConfig = PronunciationConfig(enabled = true, enableBuiltinNames = true),
            segmentationConfig = SmartSegmentationConfig(enabled = true)
        )
        val attr = MultiVoiceAttributionEngine().attribute(
            bookId = "b_bench",
            segments = prepared.utteranceSegments,
            existingRoles = emptyList(),
            config = MultiVoiceConfig(enabled = true)
        )
        val plan = MultiVoiceChapterPlanner.buildMultiVoicePlan(attr.utterances)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue(plan.isNotEmpty())
        assertTrue("2000+ char full pipeline took ${elapsedMs}ms (expected < 3000ms)", elapsedMs < 3000L)
    }
}
