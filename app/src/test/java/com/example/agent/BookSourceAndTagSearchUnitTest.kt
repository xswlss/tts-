package com.example.agent

import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class BookSourceAndTagSearchUnitTest {

    @Test
    fun legadoRuleEngine_parsesSourcesExploreCategoriesSearchTocAndContent() {
        val sampleJson = """
            [
              {
                "bookSourceName": "测试笔趣书源",
                "bookSourceUrl": "https://www.demo-biqu.example",
                "bookSourceGroup": "测试",
                "enabled": true,
                "searchUrl": "/search.php,{\"method\":\"POST\",\"body\":\"q={{key}}&p={{page}}\",\"charset\":\"utf-8\"}",
                "exploreUrl": "玄幻::/sort/1/\n悬疑::/sort/5/\n完本::/quanben/",
                "ruleSearch": {
                  "bookList": "class.result-item",
                  "name": "class.book-title@tag.a.0@text##《|》",
                  "author": "class.book-author@text",
                  "bookUrl": "class.book-title@tag.a.0@href",
                  "kind": "class.book-tag@text",
                  "intro": "class.book-intro@text"
                },
                "ruleToc": {
                  "chapterList": "#chapters li a",
                  "chapterName": "@text",
                  "chapterUrl": "@href"
                },
                "ruleContent": {
                  "content": "#chapter-body@html",
                  "replaceRegex": "##广告词请忽略##"
                }
              }
            ]
        """.trimIndent()

        val sources = LegadoRuleEngine.parseSourcesJson(sampleJson)
        assertEquals(1, sources.size)
        val src = sources.first()
        assertEquals("测试笔趣书源", src.bookSourceName)

        // Explore categories (for tag discovery)
        val cats = LegadoRuleEngine.parseExploreCategories(src)
        assertEquals(3, cats.size)
        assertEquals("玄幻", cats[0].title)
        assertEquals("https://www.demo-biqu.example/sort/1/", cats[0].url)

        // Search request spec (POST + template substitution)
        val reqSpec = LegadoRuleEngine.buildSearchRequest(src, "十日终焉", page = 1)
        assertNotNull(reqSpec)
        assertEquals("POST", reqSpec!!.method)
        assertEquals("https://www.demo-biqu.example/search.php", reqSpec.url)
        assertTrue(reqSpec.body!!.contains("p=1"))

        // Extract search items
        val searchHtml = """
            <html><body>
              <div class="result-item">
                <div class="book-title"><a href="/book/101/">《十日终焉》</a></div>
                <span class="book-author">作者：杀虫队队员</span>
                <span class="book-tag">悬疑 · 无限流</span>
                <p class="book-intro">十日轮回智斗神作</p>
              </div>
            </body></html>
        """.trimIndent()
        val items = LegadoRuleEngine.extractSearchItems(
            Jsoup.parse(searchHtml, "https://www.demo-biqu.example/search.php"),
            "https://www.demo-biqu.example/search.php",
            src,
            src.ruleSearch
        )
        assertEquals(1, items.size)
        assertEquals("十日终焉", items[0].title)
        assertEquals("杀虫队队员", items[0].author)
        assertEquals("https://www.demo-biqu.example/book/101/", items[0].bookUrl)

        // Extract TOC
        val tocHtml = """
            <html><head><title>十日终焉</title></head><body>
              <ul id="chapters">
                <li><a href="/book/101/1.html">第一章 终焉之地</a></li>
                <li><a href="/book/101/2.html">第二章 面试房间</a></li>
              </ul>
            </body></html>
        """.trimIndent()
        val toc = LegadoRuleEngine.extractCatalogWithSource(
            Jsoup.parse(tocHtml, "https://www.demo-biqu.example/book/101/"),
            "https://www.demo-biqu.example/book/101/",
            src
        )
        assertNotNull(toc)
        assertEquals(2, toc!!.chapters.size)
        assertEquals("https://www.demo-biqu.example/book/101/1.html", toc.chapters[0]["url"])

        // Extract chapter content with replaceRegex
        val chapterHtml = """
            <html><body>
              <h1>第一章 终焉之地</h1>
              <div id="chapter-body">
                <p>齐夏醒来发现身处陌生房间。</p>
                <p>广告词请忽略</p>
                <p>机械钟发出滴答声。</p>
              </div>
            </body></html>
        """.trimIndent()
        val ch = LegadoRuleEngine.extractChapterWithSource(
            Jsoup.parse(chapterHtml, "https://www.demo-biqu.example/book/101/1.html"),
            "https://www.demo-biqu.example/book/101/1.html",
            src
        )
        assertNotNull(ch)
        assertTrue(ch!!.text.contains("齐夏醒来"))
        assertFalse(ch.text.contains("广告词请忽略"))
    }

    @Test
    fun domainHealthStore_blocksHardFailuresCooldownAndRecoversOnSuccess() {
        val store = DomainHealthStore(context = null)
        val now = 1_000_000L

        assertFalse(store.isBlocked("https://www.blocked.example/book/1", now))

        // Hard block (403/CAPTCHA) cools down immediately
        store.recordFailure("https://www.blocked.example/book/1", "HTTP 403", isHardBlock = true, now = now)
        assertTrue(store.isBlocked("https://blocked.example/other", now + 1000L))
        assertEquals("HTTP 403", store.getBlockedReason("blocked.example", now + 1000L))

        // Soft failure requires 2 consecutive failures
        store.recordFailure("https://flaky.example/a", "超时", isHardBlock = false, now = now)
        assertFalse(store.isBlocked("https://flaky.example/b", now + 1000L))
        store.recordFailure("https://flaky.example/b", "超时", isHardBlock = false, now = now + 2000L)
        assertTrue(store.isBlocked("https://flaky.example/c", now + 3000L))

        // Success clears block and records healthy status
        store.recordSuccess("https://flaky.example/c", now = now + 4000L)
        assertFalse(store.isBlocked("https://flaky.example/c", now + 5000L))
        assertTrue(store.hasRecentSuccess("https://flaky.example/c", now + 5000L))
    }

    @Test
    fun webViewFallbackHeuristics_skipsCaptchaAndDetectsJsShells() {
        val cfHtml = "<html><title>Just a moment...</title><body><div class='cf-turnstile'></div></body></html>"
        assertTrue(WebViewPageFetcher.detectCaptchaOrBotGate(cfHtml))
        assertFalse(
            WebViewPageFetcher.shouldTryWebViewFallback(
                httpStatus = 200,
                html = cfHtml,
                extractedTextLen = 0,
                chaptersCount = 0,
                isBlocked = false
            )
        )

        val spaShell = "<html><body><div id=\"app\">加载中...</div><script>fetch('/api/ch/1')</script></body></html>"
        assertFalse(WebViewPageFetcher.detectCaptchaOrBotGate(spaShell))
        assertTrue(
            WebViewPageFetcher.shouldTryWebViewFallback(
                httpStatus = 200,
                html = spaShell,
                extractedTextLen = 10,
                chaptersCount = 0,
                isBlocked = false
            )
        )

        assertFalse(
            WebViewPageFetcher.shouldTryWebViewFallback(
                httpStatus = 200,
                html = spaShell,
                extractedTextLen = 400,
                chaptersCount = 0,
                isBlocked = false
            )
        )
    }

    @Test
    fun multiTagShelfFiltering_andBooklistTagExtraction() {
        val bookTags = BookAgentTools.parseStoredTags("""["无限流", "悬疑", "完本"]""")
        assertTrue(BookAgentTools.matchesMultiTags(bookTags, "悬疑", listOf("无限流", "完本"), "all"))
        assertFalse(BookAgentTools.matchesMultiTags(bookTags, "悬疑", listOf("无限流", "科幻"), "all"))
        assertTrue(BookAgentTools.matchesMultiTags(bookTags, "悬疑", listOf("无限流", "科幻"), "any"))

        val searchResults = listOf(
            mapOf(
                "title" to "高分无限流悬疑完本小说推荐书单",
                "snippet" to "强烈推荐《十日终焉》和《恐怖复苏》，全是高智商无限流悬疑完本神作",
                "url" to "https://booklist.example/1"
            ),
            mapOf(
                "title" to "后宫爽文推荐",
                "snippet" to "《某后宫书》无脑后宫爽文",
                "url" to "https://booklist.example/2"
            )
        )
        val extracted = BookAgentTools.extractBookTitlesFromSearchResults(
            results = searchResults,
            requestedTags = listOf("无限流", "悬疑", "完本"),
            excludeTags = listOf("后宫"),
            limit = 5
        )
        val titles = extracted.map { it["title"].toString() }
        assertTrue("十日终焉" in titles)
        assertTrue("恐怖复苏" in titles)
        assertFalse("某后宫书" in titles)
    }

    @Test
    fun tagAlignment_doesNotPolluteRawTagsAndMarksUnverified() {
        val engine = BookSearchEngine(OkHttpClient(), Gson())
        val rawTags = listOf("末世", "异能")
        val queryTags = listOf("末世", "无女主", "不圣母", "杀伐果断")

        val alignment = engine.evaluateTagAlignment(
            queryTags = queryTags,
            rawTags = rawTags,
            summary = "主角在末世中觉醒异能，独自求生。",
            title = "末世觉醒"
        )

        assertEquals(listOf("末世"), alignment.matchedQueryTags)
        assertEquals(listOf("无女主", "不圣母", "杀伐果断"), alignment.unverifiedQueryTags)
        assertEquals(25, alignment.matchScore)
        // Ensure raw tags were never mutated or polluted with query tags
        assertEquals(listOf("末世", "异能"), rawTags)
    }

    @Test
    fun dedupeDiscoveredBooks_keepsDifferentAuthorsAndUnidentifiedBooksSeparate() {
        val engine = BookSearchEngine(OkHttpClient(), Gson())
        val items = listOf(
            DiscoveredBookItem(
                title = "重来",
                author = "作者甲",
                platform = "番茄小说",
                mediaType = "novel",
                tags = listOf("都市"),
                summary = "版本一"
            ),
            DiscoveredBookItem(
                title = "重来",
                author = "作者乙",
                platform = "晋江文学城",
                mediaType = "novel",
                tags = listOf("现言"),
                summary = "版本二"
            ),
            DiscoveredBookItem(
                title = "重来",
                author = "作者甲",
                platform = "Bangumi",
                mediaType = "novel",
                tags = listOf("都市", "重生"),
                summary = "重复版本，作者相同"
            ),
            DiscoveredBookItem(
                title = "十日终焉",
                author = "书籍",
                platform = "Bangumi",
                mediaType = "novel",
                tags = listOf("无限流")
            ),
            DiscoveredBookItem(
                title = "十日终焉",
                author = "杀虫队队员",
                platform = "番茄小说",
                mediaType = "novel",
                tags = listOf("无限流", "悬疑"),
                summary = "完整元数据",
                fanqieBookId = "7143038691944959011"
            )
        )

        val deduped = engine.dedupeDiscoveredBooks(items, limit = 10)
        assertEquals(4, deduped.size)
        val authorsForChonglai = deduped.filter { it.title == "重来" }.map { it.author }.toSet()
        assertEquals(setOf("作者甲", "作者乙"), authorsForChonglai)
        val tenDays = deduped.filter { it.title == "十日终焉" }
        assertEquals(setOf("书籍", "杀虫队队员"), tenDays.map { it.author }.toSet())
    }

    @Test
    fun discoverByTags_reportsAllSourceFailuresAsNotOkWithDiagnostics() {
        val failingClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor {
                throw IOException("simulated offline network")
            })
            .build()
        val engine = BookSearchEngine(failingClient, Gson())

        val result = engine.discoverByTags(
            tags = listOf("纯爱", "无限流"),
            mediaType = "novel",
            limit = 6,
            sourceTimeoutMs = 3_000L,
            useCache = false
        )

        assertEquals(false, result["ok"])
        assertNotNull(result["error"])
        @Suppress("UNCHECKED_CAST")
        val diagnostics = result["sourceDiagnostics"] as List<Map<String, Any>>
        assertTrue(diagnostics.isNotEmpty())
        assertTrue(diagnostics.all { it["status"] == "error" || it["status"] == "timeout" })
    }

    @Test
    fun fanqieLivePath_doesNotPolluteRawTagsWithUserQueryTags() {
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body, mime) = when {
                    url.contains("category_list") -> Triple(
                        200,
                        """{"data":[{"category_id":8,"name":"科幻末世"}]}""",
                        "application/json"
                    )
                    url.contains("library/book_list") -> Triple(
                        200,
                        """{"data":{"book_list":[{"book_id":"7000000000000000001"}]}}""",
                        "application/json"
                    )
                    url.contains("/page/7000000000000000001") -> Triple(
                        200,
                        """
                        <html><body>
                          <h1>末世孤行</h1>
                          <span class="author-name-text">测试作者</span>
                          <div class="info-label"><span>连载中</span><span>末世</span><span>异能</span></div>
                          <div class="page-abstract-content"><p>主角在末世觉醒异能求生。</p></div>
                          <div class="chapter-item"><a href="/reader/1000000000001">第一章 觉醒</a></div>
                        </body></html>
                        """.trimIndent(),
                        "text/html"
                    )
                    else -> Triple(404, "not found", "text/plain")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(mime.toMediaType()))
                    .build()
            })
            .build()

        val engine = BookSearchEngine(mockClient, Gson())
        val result = engine.discoverByTags(
            tags = listOf("末世", "无女主", "不圣母", "杀伐果断"),
            mediaType = "novel",
            limit = 6,
            useCache = false
        )

        assertEquals(true, result["ok"])
        @Suppress("UNCHECKED_CAST")
        val books = result["books"] as List<Map<String, Any>>
        assertEquals(1, books.size)
        val book = books.first()
        assertEquals(listOf("末世", "异能"), book["rawTags"])
        assertEquals(listOf("末世", "异能"), book["tags"])
        assertEquals(listOf("末世"), book["matchedQueryTags"])
        assertEquals(listOf("无女主", "不圣母", "杀伐果断"), book["unverifiedQueryTags"])
    }

    @Test
    fun partialSourceTimeout_doesNotBlockFastSourcesAndReportsDiagnostics() {
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("fanqienovel.com/api/author/book/category_list") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"data":[{"category_id":8,"name":"末世"}]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    url.contains("fanqienovel.com/api/author/library/book_list") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"data":{"book_list":[{"book_id":"7000000000000000002"}]}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    url.contains("fanqienovel.com/page/") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(
                            """<html><body><h1>极速返回书</h1><span class="author-name-text">快作者</span>
                               <div class="info-label"><span>完结</span><span>末世</span></div>
                               <div class="page-abstract-content"><p>快源简介</p></div></body></html>"""
                                .toResponseBody("text/html".toMediaType())
                        ).build()
                    url.contains("jjwxc.net") -> {
                        try {
                            Thread.sleep(2000)
                        } catch (_: InterruptedException) {
                            throw IOException("cancelled")
                        }
                        Response.Builder()
                            .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("".toResponseBody("text/html".toMediaType())).build()
                    }
                    url.contains("api.bgm.tv") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("Error")
                        .body("server error".toResponseBody("text/plain".toMediaType())).build()
                    else -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("NF")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                }
            })
            .build()

        val engine = BookSearchEngine(mockClient, Gson())
        val start = System.currentTimeMillis()
        val result = engine.discoverByTags(
            tags = listOf("末世"),
            mediaType = "novel",
            limit = 6,
            sourceTimeoutMs = 300L,
            useCache = false
        )
        val elapsed = System.currentTimeMillis() - start

        assertTrue("Expected concurrent execution under 1500ms, was ${elapsed}ms", elapsed < 1500L)
        assertEquals(true, result["ok"])
        @Suppress("UNCHECKED_CAST")
        val books = result["books"] as List<Map<String, Any>>
        assertEquals(1, books.size)
        assertEquals("极速返回书", books.first()["title"])

        @Suppress("UNCHECKED_CAST")
        val diagnostics = (result["sourceDiagnostics"] as List<Map<String, Any>>).associateBy { it["source"] }
        assertEquals("ok", diagnostics["番茄官方标签库"]?.get("status"))
        assertEquals("timeout", diagnostics["晋江官方书库"]?.get("status"))
        assertEquals("error", diagnostics["Bangumi真实标签库"]?.get("status"))
    }

    @Test
    fun fanqieDetailFetch_respectsMaxConcurrencyLimit() {
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)
        val mockIds = (1..8).map { "700000000000000001$it" }
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("category_list") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""{"data":[{"category_id":8,"name":"末世"}]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    url.contains("library/book_list") -> {
                        val listJson = mockIds.joinToString(",") { """{"book_id":"$it"}""" }
                        Response.Builder()
                            .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""{"data":{"book_list":[$listJson]}}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    url.contains("/page/") -> {
                        val current = inFlight.incrementAndGet()
                        peakInFlight.accumulateAndGet(current, Math::max)
                        try {
                            Thread.sleep(60)
                        } finally {
                            inFlight.decrementAndGet()
                        }
                        val id = url.substringAfter("/page/")
                        Response.Builder()
                            .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""<html><body><h1>书$id</h1><span class="author-name-text">作者$id</span><div class="info-label"><span>末世</span></div></body></html>""".toResponseBody("text/html".toMediaType()))
                            .build()
                    }
                    else -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("ERR")
                        .body("".toResponseBody("text/plain".toMediaType())).build()
                }
            })
            .build()

        val engine = BookSearchEngine(mockClient, Gson())
        val result = engine.discoverByTags(
            tags = listOf("末世"),
            mediaType = "novel",
            limit = 16,
            sourceTimeoutMs = 5_000L,
            maxFanqieDetailConcurrency = 3,
            useCache = false
        )

        assertEquals(true, result["ok"])
        assertTrue("Expected concurrent fetches (peak >= 2), got ${peakInFlight.get()}", peakInFlight.get() >= 2)
        assertTrue("Expected peak <= 3, got ${peakInFlight.get()}", peakInFlight.get() <= 3)
    }

    @Test
    fun discoverByTagsAsync_propagatesCoroutineCancellationPromptly() = runBlocking {
        val slowClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                try {
                    Thread.sleep(5_000)
                } catch (_: InterruptedException) {
                    throw IOException("interrupted")
                }
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType())).build()
            })
            .build()
        val engine = BookSearchEngine(slowClient, Gson())
        var sawCancellation = false
        val start = System.currentTimeMillis()
        val job = launch(Dispatchers.IO) {
            try {
                engine.discoverByTagsAsync(
                    tags = listOf("末世"),
                    mediaType = "novel",
                    limit = 5,
                    sourceTimeoutMs = 10_000L,
                    useCache = false
                )
            } catch (ce: CancellationException) {
                sawCancellation = true
                throw ce
            }
        }
        delay(80)
        job.cancel()
        job.join()
        val elapsed = System.currentTimeMillis() - start

        assertTrue("Expected CancellationException to propagate", sawCancellation)
        assertTrue("Expected prompt cancellation (< 1500ms), was ${elapsed}ms", elapsed < 1500L)
    }
}
