package com.example.audio

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.multivoice.AiProviderAuth
import com.example.audio.multivoice.AiSpeakerAttributionClient
import com.example.audio.multivoice.MultiVoiceChapterPlanner
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.audio.multivoice.MultiVoiceOrchestrator
import com.example.audio.multivoice.MultiVoiceRecognitionMode
import com.example.audio.offline.OfflineAudioManager
import com.example.audio.offline.OfflineAudioStorage
import com.example.audio.offline.OfflineTaskScope
import com.example.audio.offline.SynthesizedChunkResult
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ChapterEntity
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Round2FullLifecycleAcceptanceTest {

    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var prefsRepo: UserPreferencesRepository

    @Before
    fun setup() {
        runBlocking {
            context = ApplicationProvider.getApplicationContext()
            dbFile = File(context.cacheDir, "round2_lifecycle_${System.nanoTime()}.db")
            prefsRepo = UserPreferencesRepository(context)
            prefsRepo.resetTextCleanupConfig()
            prefsRepo.resetPronunciationConfig()
            prefsRepo.resetSmartSegmentationConfig()
            prefsRepo.resetMultiVoiceConfig()
            prefsRepo.updateTtsSettings(
                engineType = TtsEngineType.EDGE_TTS_PROXY,
                neuralVoiceId = "zh-CN-YunxiNeural",
                edgeTtsPitchHz = 0
            )
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    @After
    fun teardown() {
        runBlocking {
            prefsRepo.resetTextCleanupConfig()
            prefsRepo.resetPronunciationConfig()
            prefsRepo.resetSmartSegmentationConfig()
            prefsRepo.resetMultiVoiceConfig()
            dbFile.delete()
            OfflineAudioStorage.rootDir(context).deleteRecursively()
        }
    }

    private suspend fun drainMainAndIo(ticks: Int = 40) {
        repeat(ticks) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20L))
            delay(15L)
        }
    }

    private fun buildCountingClient(
        contentRequests: AtomicInteger,
        prefetchRequests: AtomicInteger,
        audioMetaRequests: AtomicInteger,
        audioStreamRequests: AtomicInteger
    ): McpApiClient {
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            val jsonType = "application/json; charset=utf-8".toMediaType()
            val bodyStr: String
            when {
                path.endsWith("/audio/meta") -> {
                    audioMetaRequests.incrementAndGet()
                    bodyStr = """{"ok":true,"available":true,"durationMs":2000,"voiceLabel":"test","cues":[]}"""
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(bodyStr.toResponseBody(jsonType)).build()
                }
                path.contains("/audio/stream") || path.endsWith("/audio") -> {
                    audioStreamRequests.incrementAndGet()
                    val mp3 = ByteArray(512) { 0x49 }
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(mp3.toResponseBody("audio/mpeg".toMediaType())).build()
                }
                path.contains("/chapters/batch") -> {
                    val from = req.url.queryParameter("from")?.toIntOrNull() ?: 0
                    if (from > 0) prefetchRequests.incrementAndGet() else contentRequests.incrementAndGet()
                    bodyStr = """{"ok":true,"chapters":[{"index":$from,"title":"第${from + 1}章","content":"远程正文段落$from。"}]}"""
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(bodyStr.toResponseBody(jsonType)).build()
                }
                else -> {
                    contentRequests.incrementAndGet()
                    bodyStr = """{"ok":true,"chapters":[]}"""
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(bodyStr.toResponseBody(jsonType)).build()
                }
            }
        }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return McpApiClient(httpClientOverride = okHttp)
    }

    @Test
    fun positiveControl_allSixNetworkCountersFireWhenOnline() = runBlocking {
        val contentRequests = AtomicInteger(0)
        val prefetchRequests = AtomicInteger(0)
        val audioMetaRequests = AtomicInteger(0)
        val audioStreamRequests = AtomicInteger(0)
        val aiRequests = AtomicInteger(0)
        val ttsRequests = AtomicInteger(0)

        val mcpClient = buildCountingClient(contentRequests, prefetchRequests, audioMetaRequests, audioStreamRequests)
        // Exercise real McpApiClient paths (active content, prefetch batch, audio meta, audio stream)
        mcpClient.fetchRemoteChaptersBatch("http://mock.local", "dev", "tok", "b_pos", from = 0, limit = 1)
        mcpClient.fetchRemoteChaptersBatch("http://mock.local", "dev", "tok", "b_pos", from = 1, limit = 1)
        mcpClient.fetchChapterAudioMeta("http://mock.local", "dev", "tok", "b_pos", 0)
        val tmpAudio = File(context.cacheDir, "pos_ctrl_${System.nanoTime()}.mp3")
        try {
            mcpClient.downloadChapterAudioFile(
                "http://mock.local",
                "dev",
                "tok",
                "http://mock.local/api/books/b_pos/chapter/0/audio/stream",
                tmpAudio
            )
        } finally {
            tmpAudio.delete()
        }

        // Exercise AI attribution client
        val aiClient = AiSpeakerAttributionClient(
            authProvider = { AiProviderAuth("https://mock.local", "key", "model") },
            httpPostJson = { _, _, _ ->
                aiRequests.incrementAndGet()
                Result.success("""{"assignments":[{"id":0,"speaker":"林舟","confidence":0.9}]}""")
            }
        )
        aiClient.identifySpeakers(
            bookId = "b_pos",
            segments = listOf(
                com.example.audio.cleanup.SpokenUtteranceSegment(
                    segmentIndex = 0, rawParagraphIndex = 0,
                    spokenStartInParagraph = 0, spokenEndInParagraph = 8,
                    rawStartInParagraph = 0, rawEndInParagraph = 8,
                    text = "林舟说：“你好。”", isParagraphEnd = true, isDialogue = true, pauseAfterMs = 200
                )
            ),
            knownRoles = emptyList(),
            config = MultiVoiceConfig(enabled = true, recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED, aiConsentGranted = true)
        )

        // Exercise OfflineAudioManager synthesizer
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath).allowMainThreadQueries().build()
        try {
            db.bookDao().upsertBook(BookEntity(id = "b_pos", title = "正控书", author = "作者", sourceType = BookSourceType.LOCAL_TXT.name, totalChapters = 1))
            db.chapterDao().insertChapters(listOf(ChapterEntity(bookId = "b_pos", chapterIndex = 0, title = "第一章", content = "正文内容。", isCached = true)))
            val mgr = OfflineAudioManager(
                context = context,
                database = db,
                preferences = prefsRepo,
                chunkSynthesizer = { _, _, _ ->
                    ttsRequests.incrementAndGet()
                    SynthesizedChunkResult(ByteArray(128) { 1 }, 500L, emptyList())
                },
                wifiAvailableProvider = { true }
            )
            mgr.enqueueChapters("b_pos", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
            mgr.processQueueSuspending()
        } finally {
            db.close()
        }

        assertTrue("正控 contentRequests 必须 > 0", contentRequests.get() > 0)
        assertTrue("正控 prefetchRequests 必须 > 0", prefetchRequests.get() > 0)
        assertTrue("正控 audioMetaRequests 必须 > 0", audioMetaRequests.get() > 0)
        assertTrue("正控 audioStreamRequests 必须 > 0", audioStreamRequests.get() > 0)
        assertTrue("正控 aiRequests 必须 > 0", aiRequests.get() > 0)
        assertTrue("正控 ttsRequests 必须 > 0", ttsRequests.get() > 0)
    }

    @Test
    fun coldStartOffline_realDriver_nonZeroResume_crossChunkSeek_autoAdvance_zeroNetwork() = runBlocking {
        val bookId = "r2_cold_resume_book"
        val ch0Body = "第一段山雨欲来风满楼，林舟推开木门望向远方的灰暗天际，雨水顺着屋檐不断滴落。".repeat(2) +
            "\n" +
            "第二段灯火摇曳不定，苏禾轻声整理桌上的旧地图，准备迎接漫长而寒冷的夜晚。".repeat(3)
        val ch1Body = "第二章的第一段内容，用于验证自然播完自动切章。"

        val contentRequests = AtomicInteger(0)
        val prefetchRequests = AtomicInteger(0)
        val audioMetaRequests = AtomicInteger(0)
        val audioStreamRequests = AtomicInteger(0)
        val aiRequests = AtomicInteger(0)
        val ttsRequests = AtomicInteger(0)

        // Phase 1: seed & generate offline packages for ch0 (2 chunks) and ch1 (1 chunk)
        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        db1.bookDao().upsertBook(
            BookEntity(
                id = bookId,
                title = "冷启动断点续播书",
                author = "作者",
                sourceType = BookSourceType.LOCAL_TXT.name,
                totalChapters = 2,
                currentChapterIndex = 0,
                currentParagraphIndex = 0
            )
        )
        db1.chapterDao().insertChapters(
            listOf(
                ChapterEntity(bookId = bookId, chapterIndex = 0, title = "第一章", content = ch0Body, isCached = true),
                ChapterEntity(bookId = bookId, chapterIndex = 1, title = "第二章", content = ch1Body, isCached = true)
            )
        )
        prefsRepo.updateSmartSegmentationConfig(
            SmartSegmentationConfig(enabled = true, firstChunkMaxChars = 60, secondChunkMaxChars = 60, steadyChunkMaxChars = 60)
        )
        val mgr1 = OfflineAudioManager(
            context = context,
            database = db1,
            preferences = prefsRepo,
            chunkSynthesizer = { chunk, _, _ ->
                ttsRequests.incrementAndGet()
                SynthesizedChunkResult(
                    audioBytes = ByteArray(256) { (chunk.chunkIndex + 1).toByte() },
                    durationMs = 2000L,
                    cues = listOf(EdgeSentenceCue(0L, 2000L, chunk.text))
                )
            },
            wifiAvailableProvider = { true }
        )
        mgr1.enqueueChapters(bookId, listOf(0, 1), OfflineTaskScope.RANGE, wifiOnly = false, autoStart = false)
        mgr1.processQueueSuspending()
        assertTrue(ttsRequests.get() > 0)

        val prefs = prefsRepo.preferencesFlow.first()
        val pkg0 = requireNotNull(mgr1.resolveReadyPackageByChapter(bookId, 0, prefs))
        assertTrue("第一章应有至少 2 个分块", pkg0.manifest.chunks.size >= 2)

        // Persist non-zero millisecond resume position inside chunk 1 (2600ms > 2000ms)
        val expectedId = "offline|${pkg0.entity.packageKey}"
        db1.chapterDao().updateChapterAudioProgress(
            bookId = bookId,
            chapterIndex = 0,
            positionMs = 2600L,
            paragraphIndex = 1,
            sourceIdentity = expectedId,
            updatedAt = System.currentTimeMillis()
        )
        db1.close()

        // Reset all 6 counters for zero-network cold-start verification
        contentRequests.set(0)
        prefetchRequests.set(0)
        audioMetaRequests.set(0)
        audioStreamRequests.set(0)
        aiRequests.set(0)
        ttsRequests.set(0)

        // Phase 2: fresh cold-start DB + repository + controller (NO explicit chapter/paragraph, NO offlinePlaybackInterceptorForTest!)
        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val mcpClient2 = buildCountingClient(contentRequests, prefetchRequests, audioMetaRequests, audioStreamRequests)
        val repo2 = BookRepository(context, db2, prefsRepo, mcpClient2)
        val mgr2 = OfflineAudioManager(
            context = context,
            database = db2,
            preferences = prefsRepo,
            chunkSynthesizer = { _, _, _ -> ttsRequests.incrementAndGet(); error("OFFLINE") },
            wifiAvailableProvider = { false },
            chapterContentLoader = { _, _ -> contentRequests.incrementAndGet(); error("OFFLINE") }
        )
        val controller2 = TtsPlaybackController(context, repo2)
        controller2.offlineAudioManager = mgr2

        val startedFiles = mutableListOf<Pair<String, Long>>()
        var lastTickCallback: ((Long, Long) -> Unit)? = null
        var lastDoneCallback: (() -> Unit)? = null
        controller2.engineManager.chapterAudioDriverForTest = { audioFile, startMs, _, _, onPositionTick, onDone, _ ->
            startedFiles.add(audioFile.name to startMs)
            lastTickCallback = onPositionTick
            lastDoneCallback = onDone
            true
        }

        try {
            controller2.startBookPlayback(bookId)
            drainMainAndIo()

            // Verify resumed into chunk 1 at offset 600ms (2600ms total)
            assertEquals("冷启动应直接播放 chunk_1.mp3", "chunk_1.mp3", startedFiles.first().first)
            assertEquals("分块内偏移应为 600ms", 600L, startedFiles.first().second)

            // Fire real position tick inside chunk 1
            lastTickCallback?.invoke(800L, 2000L)
            drainMainAndIo(10)
            assertEquals("真实 tick 应推进全局毫秒进度到 2800ms", 2800L, controller2.state.value.audioPositionMs)

            // Cross-chunk seek back to chunk 0 (500ms)
            controller2.seekAudioPosition(500L)
            drainMainAndIo(15)
            assertEquals("seek 应回到 chunk_0.mp3", "chunk_0.mp3", startedFiles.last().first)
            assertEquals("seek 偏移应为 500ms", 500L, startedFiles.last().second)

            // Natural completion of chunk 0 -> advances to chunk 1
            lastDoneCallback?.invoke()
            drainMainAndIo(15)
            assertEquals("chunk 0 播完应自然推进到 chunk_1.mp3", "chunk_1.mp3", startedFiles.last().first)
            assertEquals(0L, startedFiles.last().second)

            // Natural completion of chunk 1 -> auto-advances to chapter 1 (NO manual nextChapter!)
            lastDoneCallback?.invoke()
            drainMainAndIo(35)
            assertEquals("第一章最后分块播完应自动切至第二章", 1, controller2.state.value.chapterIndex)

            // Verify ALL 6 independent network counters stayed strictly 0
            assertEquals(0, contentRequests.get())
            assertEquals(0, prefetchRequests.get())
            assertEquals(0, audioMetaRequests.get())
            assertEquals(0, audioStreamRequests.get())
            assertEquals(0, aiRequests.get())
            assertEquals(0, ttsRequests.get())
        } finally {
            db2.close()
        }
    }

    @Test
    fun realtimeMultiVoice_realDriver_fullSequence_jump_lateCallback_endOfChapter_switchToSingleVoice() = runBlocking {
        val bookId = "r2_mv_seq_book"
        val body = "夜雨拍打着木窗。\n林舟说：“先别开门。”\n苏禾说：“我知道了。”"
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        db.bookDao().upsertBook(
            BookEntity(id = bookId, title = "多角色全链路测试", author = "作者", sourceType = BookSourceType.LOCAL_TXT.name, totalChapters = 1)
        )
        db.chapterDao().insertChapters(
            listOf(ChapterEntity(bookId = bookId, chapterIndex = 0, title = "第一章", content = body, isCached = true))
        )
        prefsRepo.updateMultiVoiceConfig(
            MultiVoiceConfig(enabled = true, perBookEnabled = mapOf(bookId to true), recognitionMode = MultiVoiceRecognitionMode.LOCAL_RULES)
        )
        val repo = BookRepository(context, db, prefsRepo, McpApiClient())
        val controller = TtsPlaybackController(context, repo)
        val orch = MultiVoiceOrchestrator(db.multiVoiceDao())
        controller.multiVoiceOrchestrator = orch

        val dispatched = mutableListOf<Triple<String, String, Int>>()
        val doneCallbacks = mutableListOf<() -> Unit>()
        controller.engineManager.paragraphSpeechDriverForTest = { text, _, voiceId, _, onDone, _ ->
            dispatched.add(Triple(text, voiceId, controller.state.value.currentParagraphIndex))
            doneCallbacks.add(onDone)
            true
        }

        try {
            controller.startBookPlayback(bookId, chapterIndex = 0, paragraphIndex = 0)
            drainMainAndIo()
            assertTrue("首句应已派发", dispatched.isNotEmpty())

            // Walk through EVERY utterance by firing real onDone() (wait past pauseAfterMs up to 680ms)
            var safety = 0
            while (safety < 12 && doneCallbacks.isNotEmpty()) {
                val cb = doneCallbacks.last()
                val prevSize = dispatched.size
                cb.invoke()
                drainMainAndIo(55)
                if (dispatched.size == prevSize) break
                safety++
            }
            assertTrue("多角色应完整推进多条语句而不截断（实际派发=${dispatched.size}）", dispatched.size >= 3)
            val distinctVoices = dispatched.map { it.second }.distinct()
            assertTrue("多角色应使用多种不同音色（实际=$distinctVoices）", distinctVoices.size >= 2)

            // Test jumpToParagraph + stale late callback ignored
            controller.jumpToParagraph(1)
            drainMainAndIo(20)
            val afterJumpCount = dispatched.size
            val staleCallback = doneCallbacks.first()
            staleCallback.invoke()
            drainMainAndIo(15)
            assertEquals("过期旧回调不得错误推进播放进度", afterJumpCount, dispatched.size)

            // Test END_OF_CHAPTER sleep timer pauses cleanly at end
            controller.setSleepTimer(SleepTimerMode.END_OF_CHAPTER)
            while (doneCallbacks.size < 20) {
                val prev = dispatched.size
                doneCallbacks.last().invoke()
                drainMainAndIo(55)
                if (!controller.state.value.isPlaying || dispatched.size == prev) break
            }
            assertFalse("END_OF_CHAPTER 在章末应自动暂停", controller.state.value.isPlaying)

            // Test switchToSingleVoice()
            controller.switchToSingleVoice()
            drainMainAndIo(20)
            assertFalse("切回单音色后 multiVoiceActive 应为 false", controller.state.value.multiVoiceActive)
            assertFalse("书籍级覆盖应持久化为 false", prefsRepo.preferencesFlow.first().multiVoiceConfig.isEnabledForBook(bookId))
        } finally {
            db.close()
        }
    }

    @Test
    fun multiVoiceOffline_resolvesDynamicSpeakerNameInsteadOfHardcodedLabel() = runBlocking {
        val bookId = "r2_mv_speaker_name_book"
        val body = "夜色已深，雨声渐急。\n林舟说：“准备出发。”"
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        db.bookDao().upsertBook(
            BookEntity(id = bookId, title = "动态角色名测试", author = "作者", sourceType = BookSourceType.LOCAL_TXT.name, totalChapters = 1)
        )
        db.chapterDao().insertChapters(
            listOf(ChapterEntity(bookId = bookId, chapterIndex = 0, title = "第一章", content = body, isCached = true))
        )
        prefsRepo.updateMultiVoiceConfig(
            MultiVoiceConfig(enabled = true, perBookEnabled = mapOf(bookId to true), recognitionMode = MultiVoiceRecognitionMode.LOCAL_RULES)
        )
        val orch = MultiVoiceOrchestrator(db.multiVoiceDao())
        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefsRepo,
            chunkSynthesizer = { chunk, _, _ ->
                SynthesizedChunkResult(ByteArray(128) { 4 }, 1000L, listOf(EdgeSentenceCue(0L, 1000L, chunk.text)))
            },
            wifiAvailableProvider = { true }
        ).also { m ->
            m.multiVoicePlanHook = { bId, _, title, paras, p ->
                val h = ChapterContentFingerprint.compute(paras.joinToString("\n")).orEmpty()
                val mv = orch.prepareChapterPlan(bId, title, paras, h, p)
                MultiVoiceChapterPlanner.toOfflineHookPayload(mv.chunks, p.edgeTtsRatePercent)
            }
            m.multiVoiceSignatureProvider = { bId, _, title, paras, p ->
                val h = ChapterContentFingerprint.compute(paras.joinToString("\n")).orEmpty()
                orch.computeEffectiveMultiVoiceSignature(bId, title, paras, h, p)
            }
        }
        mgr.enqueueChapters(bookId, listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
        mgr.processQueueSuspending()

        val repo = BookRepository(context, db, prefsRepo, McpApiClient())
        val controller = TtsPlaybackController(context, repo)
        controller.offlineAudioManager = mgr
        controller.engineManager.chapterAudioDriverForTest = { _, _, _, _, _, _, _ -> true }
        try {
            controller.startBookPlayback(bookId)
            drainMainAndIo()
            val speaker = controller.state.value.activeSpeakerName
            assertNotNull("离线多角色播放应解析具体角色名", speaker)
            assertTrue("不应为硬编码的\"多角色\"（实际=$speaker）", speaker != "多角色")
        } finally {
            db.close()
        }
    }

    @Test
    fun aiClient_rejectsOutOfScopeIdEvenWhenPresentInFullChapter() = runBlocking {
        val segs = (0..10).map { i ->
            com.example.audio.cleanup.SpokenUtteranceSegment(
                segmentIndex = i,
                rawParagraphIndex = i,
                spokenStartInParagraph = 0,
                spokenEndInParagraph = 10,
                rawStartInParagraph = 0,
                rawEndInParagraph = 10,
                text = if (i == 5) "林舟说：“开始。”" else "普通旁白段落 $i。",
                isParagraphEnd = true,
                isDialogue = (i == 5),
                pauseAfterMs = 200
            )
        }
        val aiClient = AiSpeakerAttributionClient(
            authProvider = { AiProviderAuth("https://example.invalid", "k", "m") },
            httpPostJson = { _, _, _ ->
                Result.success("""{"assignments":[{"id":0,"speaker":"林舟","confidence":0.9}]}""")
            }
        )
        val resp = aiClient.identifySpeakers(
            bookId = "b_scope",
            segments = segs,
            knownRoles = emptyList(),
            config = MultiVoiceConfig(enabled = true, recognitionMode = MultiVoiceRecognitionMode.AI_ASSISTED, aiConsentGranted = true)
        )
        assertFalse("不在发送范围内的 segmentId 0 必须被拒绝", resp.success)
    }
}
