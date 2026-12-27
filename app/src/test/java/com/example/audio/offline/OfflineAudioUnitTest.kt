package com.example.audio.offline

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.EdgeSentenceCue
import com.example.audio.TtsPlaybackController
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.OfflineDownloadTaskEntity
import com.example.data.local.ReadingStatsEntity
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineAudioUnitTest {

    private fun seedTwoChapters(db: AppDatabase) = runBlocking {
        val book = BookEntity(
            id = "b_off",
            title = "离线测试书",
            author = "测试作者",
            totalChapters = 2,
            currentChapterIndex = 0,
            currentParagraphIndex = 0
        )
        db.bookDao().upsertBook(book)
        db.chapterDao().insertChapters(
            listOf(
                ChapterEntity(
                    bookId = "b_off",
                    chapterIndex = 0,
                    title = "第一章 初遇",
                    content = "天亮了。\n雨停了。\n林舟推开门。",
                    wordCount = 14,
                    isCached = true
                ),
                ChapterEntity(
                    bookId = "b_off",
                    chapterIndex = 1,
                    title = "第二章 启程",
                    content = "山风吹过。\n两人并肩走远。",
                    wordCount = 12,
                    isCached = true
                )
            )
        )
        db.readingStatsDao().upsertStats(
            ReadingStatsEntity(dateKey = "2026-12-26", readingSeconds = 120L, listeningSeconds = 300L)
        )
    }

    private fun fakeAudioBytes(seed: String): ByteArray =
        ("FAKE_MP3_HEADER_" + seed + "_" + "A".repeat(512)).toByteArray(Charsets.UTF_8)

    @Test
    fun pregenerateTwoChapters_rebuildAll_playMidChapterSeekAndAdvance_zeroNetworkCalls() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "offline_e2e_${System.nanoTime()}.db")
        val prefs = UserPreferencesRepository(context)
        prefs.updateMultiVoiceConfig(com.example.audio.multivoice.MultiVoiceConfig(enabled = false))
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-XiaoxiaoNeural")
        val synthCalls = AtomicInteger(0)
        val networkCalls = AtomicInteger(0)

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        seedTwoChapters(db1)
        val mgr1 = OfflineAudioManager(
            context = context,
            database = db1,
            preferences = prefs,
            chunkSynthesizer = { chunk, _, _ ->
                synthCalls.incrementAndGet()
                val bytes = fakeAudioBytes(chunk.text)
                SynthesizedChunkResult(
                    audioBytes = bytes,
                    durationMs = 4000L,
                    cues = listOf(EdgeSentenceCue(0L, 4000L, chunk.text))
                )
            },
            wifiAvailableProvider = { true }
        )
        mgr1.enqueueFullBook("b_off", wifiOnly = true, autoStart = false)
        mgr1.processQueueSuspending()

        // Zero side-effects on reading progress & listening stats
        val bookAfter = db1.bookDao().getBookById("b_off")!!
        assertEquals(0, bookAfter.currentChapterIndex)
        assertEquals(0, bookAfter.currentParagraphIndex)
        assertEquals(300L, db1.readingStatsDao().getStatsForDate("2026-12-26")!!.listeningSeconds)
        assertTrue("Expected synthesizer calls > 0", synthCalls.get() >= 2)
        db1.close()

        // Rebuild ALL components from scratch & forbid any synthesis / network call
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val repo2 = BookRepository(context, db2, prefs, McpApiClient())
        val mgr2 = OfflineAudioManager(
            context = context,
            database = db2,
            preferences = prefs,
            chunkSynthesizer = { _, _, _ ->
                networkCalls.incrementAndGet()
                error("OFFLINE: network must NOT be called")
            },
            wifiAvailableProvider = { false }
        )
        val controller2 = TtsPlaybackController(context, repo2)
        controller2.offlineAudioManager = mgr2

        try {
            val playedChapters = ArrayList<Int>()
            controller2.offlinePlaybackInterceptorForTest = { chIdx, _, _, _, _ ->
                playedChapters.add(chIdx)
                true
            }
            // Start mid-chapter 1 (paragraph 1)
            controller2.startBookPlayback("b_off", chapterIndex = 0, paragraphIndex = 1)
            for (i in 0 until 30) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertEquals("离线听书（免流量）", controller2.state.value.activeSourceBadge)
            assertEquals(listOf(0), playedChapters)

            // Seek inside chapter 1 -> still offline, zero network calls
            controller2.seekAudioPosition(2500L)
            assertEquals(2500L, controller2.state.value.audioPositionMs)

            // Auto-advance to chapter 2 -> still offline, zero network calls
            controller2.startBookPlayback("b_off", chapterIndex = 1, paragraphIndex = 0)
            for (i in 0 until 30) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            assertEquals("离线听书（免流量）", controller2.state.value.activeSourceBadge)
            assertTrue(playedChapters.contains(1))
            assertEquals("Must make ZERO network/synth calls during offline playback", 0, networkCalls.get())
        } finally {
            db2.close()
            dbFile.delete()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    @Test
    fun dedup_wifiOnly_crashRecovery_andRetryFailedOnly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        seedTwoChapters(db)
        val prefs = UserPreferencesRepository(context)
        var wifiOn = false
        var failFirst = true

        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefs,
            chunkSynthesizer = { chunk, _, _ ->
                if (failFirst) error("模拟网络超时")
                SynthesizedChunkResult(fakeAudioBytes(chunk.text), 2000L)
            },
            wifiAvailableProvider = { wifiOn }
        )
        try {
            // Dedup identical enqueue calls
            val t1 = mgr.enqueueChapters("b_off", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = true, autoStart = false)
            val t2 = mgr.enqueueChapters("b_off", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = true, autoStart = false)
            assertEquals(t1.first().taskId, t2.first().taskId)

            // wifiOnly blocks execution when Wi-Fi is off
            mgr.processQueueSuspending()
            assertEquals(OfflineTaskStatus.PAUSED.name, db.offlineAudioDao().getTask(t1.first().taskId)!!.status)

            // Crash/restart recovery resets RUNNING -> QUEUED
            db.offlineAudioDao().upsertTask(
                OfflineDownloadTaskEntity(
                    taskId = "stuck_run",
                    bookId = "b_off",
                    chapterIndex = 1,
                    status = OfflineTaskStatus.RUNNING.name
                )
            )
            assertEquals(1, mgr.recoverAfterRestart(autoResume = false))
            assertEquals(OfflineTaskStatus.QUEUED.name, db.offlineAudioDao().getTask("stuck_run")!!.status)

            // Turn Wi-Fi on -> fails first time -> retryFailedTasks succeeds
            wifiOn = true
            mgr.resumeAll(autoStart = false)
            mgr.processQueueSuspending()
            assertEquals(OfflineTaskStatus.FAILED.name, db.offlineAudioDao().getTask(t1.first().taskId)!!.status)

            failFirst = false
            assertTrue(mgr.retryFailedTasks(autoStart = false) >= 1)
            mgr.processQueueSuspending()
            assertEquals(OfflineTaskStatus.COMPLETED.name, db.offlineAudioDao().getTask(t1.first().taskId)!!.status)
        } finally {
            db.close()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    @Test
    fun corruptSingleChunk_repairOnlyResynthesizesCorruptChunk() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = UserPreferencesRepository(context)
        prefs.updateMultiVoiceConfig(com.example.audio.multivoice.MultiVoiceConfig(enabled = false))
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-XiaoxiaoNeural")
        val longBody = "第一段山雨欲来风满楼。".repeat(20) + "\n" + "第二段林舟推开木门。".repeat(25)
        db.bookDao().upsertBook(BookEntity(id = "b_rep", title = "修复测试", author = "作者", totalChapters = 1))
        db.chapterDao().insertChapters(
            listOf(ChapterEntity(bookId = "b_rep", chapterIndex = 0, title = "第一章", content = longBody, isCached = true))
        )

        val synthCounts = ArrayList<Int>()
        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefs,
            chunkSynthesizer = { chunk, _, _ ->
                synthCounts.add(chunk.chunkIndex)
                SynthesizedChunkResult(fakeAudioBytes("c${chunk.chunkIndex}"), 3000L)
            },
            wifiAvailableProvider = { true }
        )
        try {
            mgr.enqueueChapters("b_rep", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
            mgr.processQueueSuspending()
            val pkg = db.offlineAudioDao().getPackagesForBook("b_rep").first()
            assertTrue("Expected multi-chunk package", pkg.chunkCount >= 2)

            // Corrupt ONLY chunk 0
            val chunk0 = File(pkg.directoryPath, "chunk_0.mp3")
            chunk0.writeText("CORRUPTED")
            val verifyBefore = OfflineAudioStorage.verifyPackage(File(pkg.directoryPath), pkg.chunkCount)
            assertFalse(verifyBefore.isComplete)
            assertEquals(listOf(0), verifyBefore.missingOrCorruptChunks)

            // Re-run enqueue -> ONLY chunk 0 should be re-synthesized
            synthCounts.clear()
            mgr.enqueueChapters("b_rep", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
            mgr.processQueueSuspending()
            assertEquals("Only corrupted chunk 0 must be re-synthesized", listOf(0), synthCounts)
            val verifyAfter = OfflineAudioStorage.verifyPackage(File(pkg.directoryPath), pkg.chunkCount)
            assertTrue(verifyAfter.isComplete)
        } finally {
            db.close()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    @Test
    fun lowDiskSpace_failsCleanlyWithoutPartialFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "low_space_${System.nanoTime()}").apply { mkdirs() }
        try {
            var threw = false
            try {
                OfflineAudioStorage.writeChunkAtomically(
                    dir = tempDir,
                    fileName = "chunk_0.mp3",
                    bytes = fakeAudioBytes("big"),
                    availableBytesProvider = { 1024L }, // only 1KB free
                    minRequiredBytes = 2L * 1024L * 1024L
                )
            } catch (_: InsufficientStorageException) {
                threw = true
            }
            assertTrue("Expected InsufficientStorageException", threw)
            assertTrue("No partial/tmp files allowed", tempDir.listFiles().isNullOrEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun clearTemporaryCaches_preservesOfflineAudio_andVoiceOrTextChangePreventsStaleReuse() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        seedTwoChapters(db)
        val prefs = UserPreferencesRepository(context)
        prefs.updateMultiVoiceConfig(com.example.audio.multivoice.MultiVoiceConfig(enabled = false))
        prefs.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, neuralVoiceId = "zh-CN-XiaoxiaoNeural")
        val repo = BookRepository(context, db, prefs, McpApiClient())
        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefs,
            chunkSynthesizer = { chunk, _, _ -> SynthesizedChunkResult(fakeAudioBytes(chunk.text), 2000L) },
            wifiAvailableProvider = { true }
        )
        try {
            mgr.enqueueChapters("b_off", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
            mgr.processQueueSuspending()

            // Create temp cache files in tts_audio and edge_chapters
            val tempTts = File(context.cacheDir, "tts_audio/temp.mp3").apply {
                parentFile?.mkdirs()
                writeBytes(fakeAudioBytes("temp"))
            }
            val tempEdge = File(context.cacheDir, "edge_chapters/b_off/chunk_0.mp3").apply {
                parentFile?.mkdirs()
                writeBytes(fakeAudioBytes("edge"))
            }

            val bdBefore = repo.calculateCacheBreakdown()
            assertTrue(bdBefore.edgeCacheBytes > 0L)
            assertTrue(bdBefore.tempTtsCacheBytes > 0L)
            assertTrue(bdBefore.offlineAudioBytes > 0L)

            repo.clearTemporaryCaches()
            assertFalse(tempTts.exists())
            assertFalse(tempEdge.exists())
            val bdAfter = repo.calculateCacheBreakdown()
            assertEquals("Offline audio MUST survive temp cache cleanup", bdBefore.offlineAudioBytes, bdAfter.offlineAudioBytes)

            // Verify package still resolves for matching config & content
            val curPrefs = prefs.preferencesFlow.first()
            val ch0 = db.chapterDao().getChapter("b_off", 0)!!
            val rawParas = ch0.content!!.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            val prep = SpeechTextPipeline().prepareChapter(ch0.title, rawParas, curPrefs.textCleanupConfig, "b_off")
            val spkHash = prep.spokenContentFingerprint.orEmpty()
            assertNotNull(mgr.resolveReadyPackage("b_off", ch0.content!!, spkHash, curPrefs))

            // Voice change MUST NOT reuse old voice package
            val otherVoicePrefs = curPrefs.copy(neuralVoiceId = "zh-CN-YunxiNeural")
            assertNull(mgr.resolveReadyPackage("b_off", ch0.content!!, spkHash, otherVoicePrefs))

            // Chapter content change / reorder MUST NOT reuse old chapter package
            val ch1 = db.chapterDao().getChapter("b_off", 1)!!
            assertNull(mgr.resolveReadyPackage("b_off", ch1.content!!, spkHash, curPrefs))
        } finally {
            db.close()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }
}
