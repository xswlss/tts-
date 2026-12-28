package com.example.agent

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegadoAdvancedRulesUnitTest {
    private val base = "https://books.example/catalog"
    private val source = LegadoBookSource(bookSourceName = "测试书源", bookSourceUrl = base)

    @Test
    fun searchReadsJsonPathFiltersAndKeepsRawResponse() {
        val raw = """{"data":{"books":[{"name":"书 A <未删节>","author":"作者：甲","id":"/a","open":true,"featured":true},{"name":"书 B","id":"/b","open":false,"featured":true}]}}"""
        val rule = LegadoRuleSearch(
            bookList = "@json:$.data.books[?(@.open == true && @.featured == true)]",
            name = "@json:$.missing || @json:$.name",
            author = "$.author",
            bookUrl = "@jsonpath:$.id"
        )
        val results = LegadoRuleEngine.extractSearchItems(Jsoup.parse(raw, base), base, source, rule, rawBody = raw)
        val book = results.single()
        assertEquals("书 A <未删节>", book.title)
        assertEquals("甲", book.author)
        assertEquals("https://books.example/a", book.bookUrl)
    }

    @Test
    fun searchReadsXpathAttributesAndQuotedCssFallbacks() {
        val doc = Jsoup.parse("""<article class="book" data-status="a||b"><a href="/book" data-owner="x@y"> 测试书 </a><span> 作者：乙 </span></article>""", base)
        val rule = LegadoRuleSearch(
            bookList = "@xpath://article[@class='not-present'] || article[data-status='a||b']",
            name = "@xpath:normalize-space(.//a)",
            author = "@css:a[data-owner='nobody@example']@text || @xpath:.//span/text()",
            bookUrl = "@xpath:.//a/@href"
        )
        val book = LegadoRuleEngine.extractSearchItems(doc, base, source, rule).single()
        assertEquals("测试书", book.title)
        assertEquals("乙", book.author)
        assertEquals("https://books.example/book", book.bookUrl)
    }

    @Test
    fun catalogAndChapterSupportJsonAndRuleComposition() {
        val raw = """{"name":"测试电子书","author":"丙","next":"/p2","chapters":[{"number":"1","title":"开端","url":"/p1"}],"paragraphs":["甲段","乙段广告"]}"""
        val doc = Jsoup.parse(raw, base)
        val bookSource = source.copy(
            ruleBookInfo = LegadoRuleBookInfo(name = "$.name", author = "$.author"),
            ruleToc = LegadoRuleToc(
                chapterList = "@json:$.chapters[*]",
                chapterName = "@text:第 && $.number && @text:章 && $.title",
                chapterUrl = "$.url",
                nextTocUrl = "$.next"
            ),
            ruleContent = LegadoRuleContent(
                content = "@json:$.paragraphs[*]##广告##",
                nextContentUrl = "$.next"
            )
        )
        val catalog = LegadoRuleEngine.extractCatalogWithSource(doc, base, bookSource, raw)
        assertNotNull(catalog)
        assertEquals("测试电子书", catalog!!.bookTitle)
        assertEquals("丙", catalog.author)
        assertEquals("第1章开端", catalog.chapters.single()["text"])
        assertEquals("https://books.example/p1", catalog.chapters.single()["url"])
        assertEquals("https://books.example/p2", catalog.nextTocPageUrl)
        val chapter = LegadoRuleEngine.extractChapterWithSource(doc, base, bookSource, raw)
        assertNotNull(chapter)
        assertEquals("甲段\n\n乙段", chapter!!.text)
        assertEquals("https://books.example/p2", chapter.nextSubPageUrl)
    }

    @Test
    fun scriptRulesAreNotExecutedAndValidFallbackStillWorks() {
        val doc = Jsoup.parse("""<h1>有效标题</h1>""")
        assertEquals("有效标题", LegadoRuleEngine.extractString(doc, "@js:throw new Error('not allowed') || h1@text"))
        assertEquals("", LegadoRuleEngine.extractString(doc, "<js>1+1</js>"))
    }

    @Test
    fun unsupportedScriptIsDiagnosedOnlyWhenNeededForARequiredField() {
        val rule = LegadoRuleSearch(bookList = "article", name = "@js:result", bookUrl = "a@href")
        assertTrue(LegadoRuleEngine.searchRuleDiagnostic(rule).orEmpty().contains("JavaScript"))
        assertNull(LegadoRuleEngine.searchRuleDiagnostic(rule.copy(name = "@js:result || h2@text")))
    }

    @Test
    fun domainHealthRankingUsesObservedReliabilityLatencyAndCooldown() {
        fun bookSource(name: String, enabled: Boolean = true) = LegadoBookSource(
            bookSourceName = name,
            bookSourceUrl = "https://$name.example",
            enabled = enabled
        )
        val fast = bookSource("fast")
        val slow = bookSource("slow")
        val untested = bookSource("untested")
        val flaky = bookSource("flaky")
        val blocked = bookSource("blocked")
        val disabled = bookSource("disabled", enabled = false)
        val store = DomainHealthStore()
        val now = 1_000_000L
        store.recordSuccess(fast.bookSourceUrl, now, elapsedMs = 150)
        store.recordSuccess(slow.bookSourceUrl, now, elapsedMs = 1_000)
        store.recordFailure(flaky.bookSourceUrl, "timeout", false, now, elapsedMs = 3_000)
        store.recordFailure(blocked.bookSourceUrl, "unavailable", true, now)
        val sources = listOf(blocked, disabled, slow, untested, flaky, fast)
        assertEquals(
            listOf(fast, slow, untested, flaky),
            store.rankSearchSources(sources, now + 1)
        )
        val later = now + 8 * 24 * 60 * 60 * 1000L
        // Stale scores no longer dictate the ordering or keep a source in cooldown.
        assertEquals(sources.filter { it.enabled }, store.rankSearchSources(sources, later))
    }

}
