package com.example

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows
import com.example.agent.AgentChatSession
import com.example.agent.AgentConfigStore
import com.example.agent.AgentToolTrace
import com.example.agent.AgentUiMessage
import com.example.agent.BookSourceStore
import com.example.agent.DeepSeekAgentConfig
import com.example.agent.DomainHealthEntry
import com.example.agent.DomainHealthStore
import com.example.agent.LegadoBookSource
import com.example.agent.LegadoRuleContent
import com.example.agent.LegadoRuleEngine
import com.example.agent.LegadoRuleSearch
import com.example.agent.LegadoRuleToc
import com.example.audio.cleanup.PronunciationConfig
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.audio.multivoice.MultiVoiceAttributionEngine
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.data.local.AppDatabase
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.parser.BookImportMetadata
import com.example.data.parser.BookImporter
import com.example.data.parser.TextSegmenter
import com.example.data.repository.BookRepository
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.ReaderViewModel
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppSmokeAndPerformanceTest {

    private val gson = Gson()

    private fun buildRealisticNovelText(chapterCount: Int): String {
        val sb = StringBuilder(chapterCount * 2400)
        val scenes = listOf(
            "暮色沉沉，青石巷尽头的灯笼随风轻晃。林舟推开木门，说：“苏禾，秘境入口的阵纹刚刚亮起来了，我们必须在子时前赶到。”",
            "苏禾收起油纸伞，低声道：“别急，沈砚刚才传信说单于部与长孙家的探子都在外围盯着，行长老也提醒过大家小心埋伏。”",
            "“放心吧，我已经把符箓重新刻好了。”林舟笑了笑，转身望向院外翻涌的雾气，“哪怕前面的路再难走，这一趟也必须去。”",
            "屋檐下的雨水顺着瓦当滴落，敲出细碎的声响。沈砚皱眉道：“时间是12:30整，碑文上的版本号像是v2.3.1那样排列着，你们先看清楚再动手！”",
            "（最新网址：www.example-novel.com 一秒记住无弹窗最快更新）",
            "“等等……别走！”苏禾忽然抬手拉住林舟的衣袖，“你听，东边高塔下面好像有人在念诵古诀。”",
            "林舟凝神倾听片刻，缓缓点头道：“确实是守碑人的回声，咱们沿着回廊绕过去，不要惊动大宛商队的护卫。”",
            "夜风卷起落叶，长街两侧寂静无声，唯有远处更鼓一下一下传来，敲在众人心头，仿佛预示着即将到来的风暴。",
            "=======",
            "求月票求推荐票！兄弟们支持一下！",
            "上一章 下一章 返回目录",
            "沈砚推开石门后，秘境深处的星图骤然展开，无数光点沿着穹顶缓缓旋转，照亮了石壁上古老的铭文与剑痕。"
        )
        for (ch in 1..chapterCount) {
            sb.append("第").append(ch).append("章 迷雾秘境卷").append(ch).append("\r\n\r\n")
            for (rep in 0 until 6) {
                for ((idx, line) in scenes.withIndex()) {
                    val isStandaloneNoise = idx == 4 || idx == 8 || idx == 9 || idx == 10
                    sb.append("\u3000\u3000").append(line)
                    if (!isStandaloneNoise) {
                        sb.append("（卷").append(ch).append("节").append(rep + 1).append("）")
                    }
                    sb.append("\r\n")
                }
            }
            sb.append("\r\n")
        }
        return sb.toString()
    }

    private fun seedAgentDiskFiles(filesDir: File) {
        val agentDir = File(filesDir, "agent").apply { mkdirs() }
        val cfg = DeepSeekAgentConfig(
            apiKey = "sk-test-placeholder-key",
            baseUrl = "https://api.deepseek.com"
        )
        File(agentDir, "deepseek_agent_config.json").writeText(gson.toJson(cfg), Charsets.UTF_8)

        val sessions = (1..20).map { sIdx ->
            val msgs = (1..12).map { mIdx ->
                AgentUiMessage(
                    role = if (mIdx % 2 == 1) "user" else "assistant",
                    content = "测试找书对话消息内容 #$sIdx-$mIdx，包含书名《秘境归途》与多段详细摘要说明。".repeat(3),
                    reasoning = if (mIdx % 2 == 0) "正在检索可用书源并核对章节完整性...".repeat(2) else "",
                    toolTraces = if (mIdx % 2 == 0) {
                        listOf(
                            AgentToolTrace(
                                toolName = "search_novel_sources",
                                displayLabel = "全网探活搜书",
                                argsSummary = "title=秘境归途",
                                status = "success",
                                resultPreview = "找到 6 个候选源，其中 3 个探活成功"
                            )
                        )
                    } else emptyList()
                )
            }
            AgentChatSession(
                id = "chat_bench_$sIdx",
                title = "找书会话 #$sIdx",
                messages = msgs
            )
        }
        File(agentDir, "agent_chat_sessions.json").writeText(gson.toJson(sessions), Charsets.UTF_8)

        val sources = (1..30).map { idx ->
            LegadoBookSource(
                bookSourceName = "测试书源 #$idx",
                bookSourceUrl = "https://source$idx.example.org",
                bookSourceGroup = "玄幻,科幻",
                enabled = true,
                searchUrl = "/search?q={{key}}&page={{page}}",
                exploreUrl = "玄幻::/sort/1/\n仙侠::/sort/2/\n悬疑::/sort/3/",
                ruleSearch = LegadoRuleSearch(
                    bookList = ".result-item",
                    name = "h3 a@text",
                    author = ".author@text",
                    bookUrl = "h3 a@href"
                ),
                ruleToc = LegadoRuleToc(
                    chapterList = "#list dd a",
                    chapterName = "@text",
                    chapterUrl = "@href"
                ),
                ruleContent = LegadoRuleContent(content = "#content@html")
            )
        }
        File(agentDir, "custom_book_sources.json").writeText(gson.toJson(sources), Charsets.UTF_8)

        val health = (1..30).map { idx ->
            DomainHealthEntry(
                host = "blocked$idx.example.net",
                consecutiveFailures = 3,
                lastReason = "HTTP 403",
                blockedUntilMs = System.currentTimeMillis() + 3_600_000L
            )
        }
        File(agentDir, "domain_health.json").writeText(gson.toJson(health), Charsets.UTF_8)
    }

    private inline fun measureMs(block: () -> Unit): Double {
        val t0 = System.nanoTime()
        block()
        val t1 = System.nanoTime()
        return (t1 - t0) / 1_000_000.0
    }

    @Test
    fun fullAppSmokeAndPerformanceBenchmark(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<AiAudioBookApp>()
        assertNotNull(app.database)
        assertNotNull(app.preferences)
        assertNotNull(app.repository)
        assertNotNull(app.playbackController)
        assertNotNull(app.offlineAudioManager)
        assertNotNull(app.multiVoiceOrchestrator)

        val metrics = LinkedHashMap<String, Double>()

        // ------------------------------------------------------------------
        // 1. Cold-Start Application.onCreate() with realistic disk state
        // ------------------------------------------------------------------
        val isolatedRoot = File(app.cacheDir, "bench_cold_start_${System.nanoTime()}").apply { mkdirs() }
        val isolatedFilesDir = File(isolatedRoot, "files").apply { mkdirs() }
        seedAgentDiskFiles(isolatedFilesDir)

        val isolatedContext = object : ContextWrapper(app.baseContext) {
            override fun getFilesDir(): File = isolatedFilesDir
            override fun getApplicationContext(): Context = this
        }

        val coldStartRuns = 3
        var coldStartTotalMs = 0.0
        var lastColdApp: AiAudioBookApp? = null
        val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attachMethod.isAccessible = true
        repeat(coldStartRuns) {
            val freshApp = AiAudioBookApp()
            attachMethod.invoke(freshApp, isolatedContext)
            val ms = measureMs {
                freshApp.onCreate()
            }
            coldStartTotalMs += ms
            lastColdApp = freshApp
        }
        metrics["01_app_cold_start_onCreate_avg_ms"] = coldStartTotalMs / coldStartRuns
        // Smoke verify all Agent stores/harness still work properly when accessed
        val coldApp = lastColdApp!!
        assertEquals("sk-test-placeholder-key", coldApp.agentConfigStore.config.value.apiKey)
        assertEquals(20, coldApp.agentConfigStore.sessions.value.size)
        assertEquals(30, coldApp.bookSourceStore.sources.value.size)
        assertEquals(30, coldApp.domainHealthStore.blockedCount.value)
        assertNotNull(coldApp.bookAgentTools)
        assertNotNull(coldApp.deepSeekAgentHarness)

        // ------------------------------------------------------------------
        // Isolated in-memory Room DB + BookRepository for deterministic tests
        // ------------------------------------------------------------------
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = UserPreferencesRepository(app)
        val mcpClient = McpApiClient()
        val repo = BookRepository(
            context = app,
            database = db,
            preferences = prefs,
            mcpClient = mcpClient
        )

        try {
            // --------------------------------------------------------------
            // 2. Guide Book Seeding & Bookshelf Query Smoke
            // --------------------------------------------------------------
            val seedMs = measureMs {
                runBlocking {
                    repo.ensureDefaultGuideBookSeeded()
                }
            }
            metrics["02_guide_book_seed_ms"] = seedMs
            val seededBooks = db.bookDao().getAllBooksOnce()
            assertTrue("Expected default guide book seeded", seededBooks.isNotEmpty())

            // --------------------------------------------------------------
            // 3. Large TXT Streaming Import (150 chapters, ~420K chars)
            // --------------------------------------------------------------
            val chapterCount = 150
            val novelText = buildRealisticNovelText(chapterCount)
            val tempNovelFile = File(app.cacheDir, "bench_novel_150ch.txt")
            tempNovelFile.writeText(novelText, Charsets.UTF_8)

            val importer = BookImporter(app, db)
            var importedBookId = ""
            val importMs = measureMs {
                val res = runBlocking {
                    importer.importDownloadedFile(
                        file = tempNovelFile,
                        fileName = "秘境归途_性能测试.txt",
                        chapterRegexPattern = "",
                        metadata = BookImportMetadata(title = "秘境归途")
                    )
                }
                assertTrue("TXT import must succeed: ${res.exceptionOrNull()}", res.isSuccess)
                val book = res.getOrThrow()
                importedBookId = book.id
                assertEquals(chapterCount, book.totalChapters)
                assertTrue(book.totalWordCount > 200_000)
            }
            metrics["03_txt_import_150ch_ms"] = importMs
            tempNovelFile.delete()

            val summaries = db.chapterDao().getChapterSummariesOnce(importedBookId)
            assertEquals(chapterCount, summaries.size)

            // --------------------------------------------------------------
            // 4. Paragraph Segmentation (150 chapters x 5 passes = 750 chapters)
            // --------------------------------------------------------------
            val allChapters = db.chapterDao().getAllChaptersOnce(importedBookId)
            assertEquals(chapterCount, allChapters.size)
            // Warm-up 1 pass
            allChapters.take(10).forEach { TextSegmenter.splitParagraphs(it.content.orEmpty()) }

            var totalParagraphs = 0
            val segMs = measureMs {
                repeat(5) {
                    for (ch in allChapters) {
                        val paras = TextSegmenter.splitParagraphs(ch.content.orEmpty())
                        totalParagraphs += paras.size
                    }
                }
            }
            metrics["04_text_segmenter_750ch_ms"] = segMs
            assertTrue("Expected segmented paragraphs", totalParagraphs > 40_000)
            val sampleParas = TextSegmenter.splitParagraphs(allChapters.first().content.orEmpty())
            assertTrue(sampleParas.none { it.isEmpty() || it.startsWith("\u3000") })

            // --------------------------------------------------------------
            // 5. Chapter Content Fingerprinting (150 chapters x 3 passes = 450 chapters)
            // --------------------------------------------------------------
            allChapters.take(10).forEach { ChapterContentFingerprint.compute(it.content) }
            var firstHash: String? = null
            val fpMs = measureMs {
                repeat(3) {
                    for (ch in allChapters) {
                        val h = ChapterContentFingerprint.compute(ch.content)
                        if (firstHash == null) firstHash = h
                    }
                }
            }
            metrics["05_chapter_fingerprint_450ch_ms"] = fpMs
            assertNotNull(firstHash)
            assertEquals(
                firstHash,
                ChapterContentFingerprint.computeFromParagraphs(sampleParas)
            )

            // --------------------------------------------------------------
            // 6. Full-Book Keyword Search (5 queries across 150 chapters)
            // --------------------------------------------------------------
            val searchQueries = listOf("林舟", "苏禾", "沈砚", "秘境", "守碑人")
            var totalHits = 0
            val searchMs = measureMs {
                runBlocking {
                    for (q in searchQueries) {
                        val result = repo.searchBookKeyword(importedBookId, q, syncUncachedRemote = false)
                        val hits = result.matches
                        assertTrue("Expected hits for '$q'", hits.isNotEmpty())
                        assertTrue(hits.all { it.chapterMatchCount >= 1 })
                        totalHits += hits.size
                    }
                }
            }
            metrics["06_full_book_search_5queries_150ch_ms"] = searchMs
            assertTrue(totalHits >= 500)

            // --------------------------------------------------------------
            // 7. Speech-Text TTS Pipeline (Cleanup + Pronunciation + Smart Segmentation, 40 chapters)
            // --------------------------------------------------------------
            val pipeline = SpeechTextPipeline()
            val cleanupCfg = TextCleanupConfig(enabled = true)
            val pronCfg = PronunciationConfig(enabled = true, enableBuiltinNames = true)
            val segCfg = SmartSegmentationConfig(enabled = true)
            val sampleChapters40 = allChapters.take(40).map { ch ->
                ch.title to TextSegmenter.splitParagraphs(ch.content.orEmpty())
            }
            // Warm-up
            pipeline.prepareChapter(sampleChapters40[0].first, sampleChapters40[0].second, cleanupCfg, importedBookId, pronCfg, segCfg)

            val preparedList = ArrayList<com.example.audio.cleanup.PreparedSpeechChapter>(40)
            val speechPipelineMs = measureMs {
                for ((title, paras) in sampleChapters40) {
                    preparedList.add(
                        pipeline.prepareChapter(
                            rawTitle = title,
                            rawParagraphs = paras,
                            config = cleanupCfg,
                            bookId = importedBookId,
                            pronunciationConfig = pronCfg,
                            segmentationConfig = segCfg
                        )
                    )
                }
            }
            metrics["07_speech_pipeline_40ch_ms"] = speechPipelineMs
            assertEquals(40, preparedList.size)
            assertTrue("Site ads/nav lines should be filtered", preparedList.first().filteredParagraphCount > 0)
            assertTrue("Utterance segments should be generated", preparedList.first().utteranceSegments.isNotEmpty())

            // --------------------------------------------------------------
            // 8. Multi-Voice Speaker Attribution Engine (40 chapters)
            // --------------------------------------------------------------
            val mvEngine = MultiVoiceAttributionEngine()
            val mvConfig = MultiVoiceConfig()
            // Warm-up
            mvEngine.attribute(importedBookId, preparedList[0].utteranceSegments, emptyList(), mvConfig)

            var totalUtterances = 0
            var discoveredRolesCount = 0
            val multiVoiceMs = measureMs {
                for (prepared in preparedList) {
                    val attr = mvEngine.attribute(
                        bookId = importedBookId,
                        segments = prepared.utteranceSegments,
                        existingRoles = emptyList(),
                        config = mvConfig
                    )
                    totalUtterances += attr.utterances.size
                    discoveredRolesCount = maxOf(discoveredRolesCount, attr.discoveredRoles.size)
                }
            }
            metrics["08_multivoice_attribution_40ch_ms"] = multiVoiceMs
            assertTrue("Expected attributed utterances", totalUtterances > 1000)
            assertTrue("Expected discovered character roles (林舟/苏禾/沈砚)", discoveredRolesCount >= 4)

            // --------------------------------------------------------------
            // 9. Audio Status & Cache Breakdown Scan (100 local cached audio files)
            // --------------------------------------------------------------
            val audioDir = File(app.cacheDir, "chapter_audio/${importedBookId}").apply { mkdirs() }
            val dummyAudio = ByteArray(1024) { 0x42 }
            for (idx in 0 until 100) {
                File(audioDir, "ch_${idx}.mp3").writeBytes(dummyAudio)
            }
            val audioStatusMs = measureMs {
                runBlocking {
                    repeat(5) {
                        val snap = repo.loadBookAudioStatus(importedBookId, refreshRemote = false)
                        assertEquals(100, snap.localCachedIndices.size)
                    }
                }
            }
            metrics["09_audio_status_scan_5x100files_ms"] = audioStatusMs

            val cacheBreakdownMs = measureMs {
                runBlocking {
                    val bd = repo.calculateCacheBreakdown()
                    assertTrue(bd.craftAudioBytes >= 100 * 1024L)
                }
            }
            metrics["10_cache_breakdown_ms"] = cacheBreakdownMs
            audioDir.deleteRecursively()

            // --------------------------------------------------------------
            // 10. Legado Rule Engine & HTML Extraction Smoke
            // --------------------------------------------------------------
            val html = """
                <html><head><title>秘境归途 - 笔趣阁</title></head><body>
                <div class="result-item"><h3><a href="/book/101/">秘境归途</a></h3><span class="author">作者：墨青</span></div>
                <div id="list"><dd><a href="/book/101/1.html">第一章 初入秘境</a></dd><dd><a href="/book/101/2.html">第二章 阵纹异动</a></dd></div>
                <div id="content"><p>林舟推开门。</p><p>苏禾点了点头。</p></div>
                </body></html>
            """.trimIndent()
            val sampleSource = coldApp.bookSourceStore.sources.value.first()
            val doc = Jsoup.parse(html, sampleSource.bookSourceUrl)
            val searchItems = LegadoRuleEngine.extractSearchItems(doc, sampleSource.bookSourceUrl, sampleSource, sampleSource.ruleSearch)
            assertEquals(1, searchItems.size)
            assertEquals("秘境归途", searchItems.first().title)
            val toc = LegadoRuleEngine.extractCatalogWithSource(doc, sampleSource.bookSourceUrl, sampleSource)
            assertNotNull(toc)
            assertEquals(2, toc!!.chapters.size)
            val chap = LegadoRuleEngine.extractChapterWithSource(doc, sampleSource.bookSourceUrl, sampleSource)
            assertNotNull(chap)
            assertTrue(chap!!.text.contains("林舟推开门"))

            // --------------------------------------------------------------
            // 11. ViewModel End-to-End Smoke (MainViewModel + ReaderViewModel)
            // --------------------------------------------------------------
            val mainVm = MainViewModel(app)
            mainVm.recordBookSwitch("b1")
            mainVm.recordBookSwitch("b2")
            mainVm.recordBookSwitch("b1")
            assertTrue("Frequent switch sort lock should engage", mainVm.sortLockState.value.isLocked)
            mainVm.releaseSortLockNow()
            assertFalse(mainVm.sortLockState.value.isLocked)

            // Import a small 2-chapter book into app.database and smoke-test ReaderViewModel open/jump/bookmark
            val vmSmokeFile = File(app.cacheDir, "reader_vm_smoke.txt")
            vmSmokeFile.writeText(
                "第一章 测试开篇\n\n　　林舟推开门，走向书架。\n\n第二章 续章\n\n　　苏禾翻开了目录页。",
                Charsets.UTF_8
            )
            val appImporter = BookImporter(app, app.database)
            val realBook = appImporter.importDownloadedFile(
                file = vmSmokeFile,
                fileName = "reader_vm_smoke.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(title = "阅读器冒烟测试")
            ).getOrThrow()
            vmSmokeFile.delete()
            val readerVm = ReaderViewModel(app)
            readerVm.openBook(realBook.id)
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val st = readerVm.uiState.value
                if (!st.isLoading && st.book != null && st.paragraphs.isNotEmpty()) break
                kotlinx.coroutines.delay(25L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(readerVm.uiState.value.paragraphs.isNotEmpty())
            readerVm.addBookmarkAtCurrent()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Print structured report for BEFORE/AFTER comparison
            val report = buildString {
                appendLine("=== BENCHMARK_REPORT_START ===")
                var sum = 0.0
                for ((k, v) in metrics) {
                    sum += v
                    appendLine(String.format(Locale.US, "METRIC %-42s = %8.2f ms", k, v))
                }
                appendLine(String.format(Locale.US, "METRIC %-42s = %8.2f ms", "TOTAL_BENCHMARK_SUM_MS", sum))
                appendLine("=== BENCHMARK_REPORT_END ===")
            }
            println(report)
            // Also persist to build/outputs for guaranteed capture
            File("build/benchmark_latest.txt").apply {
                parentFile?.mkdirs()
                writeText(report, Charsets.UTF_8)
            }
        } finally {
            db.close()
            isolatedRoot.deleteRecursively()
        }
    }
}
