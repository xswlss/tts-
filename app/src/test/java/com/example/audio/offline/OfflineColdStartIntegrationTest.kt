package com.example.audio.offline

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.EdgeSentenceCue
import com.example.audio.TtsPlaybackController
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterEntity
import com.example.data.local.OfflineDownloadTaskEntity
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stage 2 integration tests covering cold-start zero-network offline playback for REMOTE_LOCAL books,
 * per-chunk checkpoint survival, automatic restart recovery, mid-chapter Wi-Fi drop pause,
 * pitch/identity isolation, and active-file protection during temporary cache cleanup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineColdStartIntegrationTest {

    private fun fakeMp3(tag: String): ByteArray =
        ("COLD_OFF_MP3_" + tag + "_" + "C".repeat(512)).toByteArray(Charsets.UTF_8)

    @Test
    fun remoteBook_clearTemp_coldRestart_offlineFromBookshelf_seekAndAutoAdvance_zeroNetworkCalls() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "cold_off_${System.nanoTime()}.db")
        val prefs = UserPreferencesRepository(context)
        prefs.updateMultiVoiceConfig(MultiVoiceConfig(enabled = false))
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-XiaoxiaoNeural", edgeTtsPitchHz = 0)

        val contentRequests = AtomicInteger(0)
        val synthRequests = AtomicInteger(0)

        // Session 1: Remote book with 2 chapters saved offline + 3rd chapter uncached
        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        db1.bookDao().upsertBook(
            BookEntity(id = "b_remote", title = "远端测试书", author = "作者", sourceType = BookSourceType.REMOTE_LOCAL.name, totalChapters = 3)
        )
        db1.chapterDao().insertChapters(
            listOf(
                ChapterEntity(bookId = "b_remote", chapterIndex = 0, title = "第一章", content = "远端第一章第一段。\n远端第一章第二段。", isCached = true),
                ChapterEntity(bookId = "b_remote", chapterIndex = 1, title = "第二章", content = "远端第二章第一段。\n远端第二章第二段。", isCached = true),
                ChapterEntity(bookId = "b_remote", chapterIndex = 2, title = "第三章", content = null, isCached = false)
            )
        )
        val mgr1 = OfflineAudioManager(
            context = context,
            database = db1,
            preferences = prefs,
            chunkSynthesizer = { chunk, _, _ ->
                synthRequests.incrementAndGet()
                SynthesizedChunkResult(fakeMp3(chunk.text), 4000L, listOf(EdgeSentenceCue(0L, 4000L, chunk.text)))
            },
            wifiAvailableProvider = { true }
        )
        mgr1.enqueueChapters("b_remote", listOf(0, 1), OfflineTaskScope.RANGE, wifiOnly = true, autoStart = false)
        mgr1.processQueueSuspending()
        assertTrue(synthRequests.get() >= 2)

        // Clear temporary caches BEFORE cold restart -> READY offline chapters MUST remain intact
        val repo1 = BookRepository(context, db1, prefs, McpApiClient())
        repo1.clearTemporaryCaches()
        assertNotNull("Chapter 0 with READY offline package must keep text", db1.chapterDao().getChapter("b_remote", 0)!!.content)
        assertNotNull("Chapter 1 with READY offline package must keep text", db1.chapterDao().getChapter("b_remote", 1)!!.content)
        db1.close()

        // Session 2: Simulate cold start WITHOUT opening OfflineAudioScreen
        val offlineSynthCalls = AtomicInteger(0)
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val repo2 = BookRepository(context, db2, prefs, McpApiClient())
        val mgr2 = OfflineAudioManager(
            context = context,
            database = db2,
            preferences = prefs,
            chunkSynthesizer = { _, _, _ ->
                offlineSynthCalls.incrementAndGet()
                error("OFFLINE: zero synth allowed")
            },
            wifiAvailableProvider = { false },
            chapterContentLoader = { _, _ ->
                contentRequests.incrementAndGet()
                error("OFFLINE: zero remote content allowed")
            }
        )
        val controller2 = TtsPlaybackController(context, repo2)
        controller2.offlineAudioManager = mgr2

        try {
            val playedChapters = ArrayList<Int>()
            controller2.offlinePlaybackInterceptorForTest = { chIdx, _, _, _, _ ->
                playedChapters.add(chIdx)
                true
            }
            // Start directly from bookshelf on chapter 0
            controller2.startBookPlayback("b_remote", chapterIndex = 0, paragraphIndex = 0)
            for (i in 0 until 30) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertEquals(listOf(0), playedChapters)
            assertEquals("离线听书（免流量）", controller2.state.value.activeSourceBadge)
            assertTrue(controller2.state.value.paragraphs.isNotEmpty())

            repo2.saveProgress("b_remote", 0, 0, scrollOffset = 73)
            val tickMs = 1_250L
            controller2.handleChapterAudioTick(tickMs, controller2.state.value.audioDurationMs)
            withTimeout(5_000) {
                while (db2.chapterDao().getChapter("b_remote", 0)?.lastAudioPositionMs != tickMs ||
                    db2.bookDao().getBookById("b_remote")?.scrollOffset == 73
                ) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10L)
                }
            }
            assertEquals(0, db2.bookDao().getBookById("b_remote")?.scrollOffset)
            repo2.saveProgress("b_remote", 0, 1, scrollOffset = 61)
            assertEquals(61, db2.bookDao().getBookById("b_remote")?.scrollOffset)
            assertEquals(tickMs, db2.chapterDao().getChapter("b_remote", 0)?.lastAudioPositionMs)

            // Mid-chapter seek
            controller2.seekAudioPosition(2000L)
            assertEquals(2000L, controller2.state.value.audioPositionMs)

            // Auto-advance to chapter 1 via nextChapter()
            controller2.nextChapter(saveOutgoingProgress = false)
            for (i in 0 until 30) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertTrue("Expected auto-advance to chapter 1 offline", playedChapters.contains(1))
            assertEquals(0, contentRequests.get())
            assertEquals(0, offlineSynthCalls.get())

            // Changing pitch to +18 MUST NOT hit pitch 0 offline package
            prefs.updateTtsSettings(edgeTtsPitchHz = 18)
            val pitch18Prefs = prefs.preferencesFlow.first().copy(edgeTtsPitchHz = 18)
            assertNull(mgr2.resolveReadyPackageByChapter("b_remote", 0, pitch18Prefs, isMultiVoice = false))
        } finally {
            db2.close()
            dbFile.delete()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    @Test
    fun midChapterWifiDrop_pausesCleanly_andCheckpointResumesOnlyMissingChunks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = UserPreferencesRepository(context)
        prefs.updateMultiVoiceConfig(MultiVoiceConfig(enabled = false))
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-XiaoxiaoNeural", edgeTtsPitchHz = 0)
        val longBody = "第一段山雨欲来风满楼。".repeat(25) + "\n" + "第二段林舟推开木门。".repeat(30)
        db.bookDao().upsertBook(BookEntity(id = "b_ckpt", title = "断点书", author = "作者", totalChapters = 1))
        db.chapterDao().insertChapters(
            listOf(ChapterEntity(bookId = "b_ckpt", chapterIndex = 0, title = "第一章", content = longBody, isCached = true))
        )

        var wifiOn = true
        val synthIndices = ArrayList<Int>()
        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefs,
            chunkSynthesizer = { chunk, _, _ ->
                synthIndices.add(chunk.chunkIndex)
                // Drop Wi-Fi immediately after chunk 0 finishes
                if (chunk.chunkIndex == 0) {
                    wifiOn = false
                }
                SynthesizedChunkResult(fakeMp3("c${chunk.chunkIndex}"), 3000L)
            },
            wifiAvailableProvider = { wifiOn }
        )
        try {
            val tasks = mgr.enqueueChapters("b_ckpt", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = true, autoStart = false)
            mgr.processQueueSuspending()
            // Must have paused right after chunk 0 when Wi-Fi dropped
            assertEquals(listOf(0), synthIndices)
            assertEquals(OfflineTaskStatus.PAUSED.name, db.offlineAudioDao().getTask(tasks.first().taskId)!!.status)

            // Turn Wi-Fi back on and resume -> MUST NOT re-synthesize chunk 0!
            synthIndices.clear()
            wifiOn = true
            mgr.resumeAll(autoStart = false)
            mgr.processQueueSuspending()
            assertFalse("Chunk 0 checkpoint must be reused", 0 in synthIndices)
            assertTrue("Missing chunks must be synthesized", synthIndices.isNotEmpty())
            assertEquals(OfflineTaskStatus.COMPLETED.name, db.offlineAudioDao().getTask(tasks.first().taskId)!!.status)
        } finally {
            db.close()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    @Test
    fun clearTemporaryCaches_protectsActivePlayingFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = UserPreferencesRepository(context)
        val repo = BookRepository(context, db, prefs, McpApiClient())
        val activeFile = File(context.cacheDir, "tts_audio/active_playing.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(fakeMp3("active"))
        }
        val staleFile = File(context.cacheDir, "tts_audio/stale.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(fakeMp3("stale"))
        }
        try {
            repo.clearTemporaryCaches(activeProtectedPaths = setOf(activeFile.absolutePath))
            assertTrue("Active playing file MUST be protected", activeFile.exists())
            assertFalse("Unprotected stale file should be deleted", staleFile.exists())
        } finally {
            db.close()
            activeFile.delete()
            staleFile.delete()
        }
    }
}
