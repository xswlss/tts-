package com.example.agent

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
