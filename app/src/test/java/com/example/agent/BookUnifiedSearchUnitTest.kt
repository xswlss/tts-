package com.example.agent

import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BookUnifiedSearchUnitTest {
    private fun item(
        title: String,
        author: String,
        source: String,
        path: String,
        edition: String = "",
        language: String = "",
        rating: Int = 0
    ) = DiscoveredBookItem(
        title = title, author = author, platform = source, mediaType = "novel", tags = emptyList(),
        url = "https://$source.example/$path", edition = edition, language = language, sourceReliability = rating
    )

    private fun Interceptor.Chain.respond(text: String, code: Int = 200, mime: String = "application/json"): Response =
        Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(code).message("mock")
            .body(text.toResponseBody(mime.toMediaType())).build()

    private fun noNetworkClient() = OkHttpClient.Builder().addInterceptor { it.respond("unavailable", 503) }.build()

    @Test
    fun titleSearchUsesMetadataNotTagDiscoveryAndKeepsPartialResults() = runBlocking {
        val requested = ConcurrentHashMap.newKeySet<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            requested.add(url.host + url.encodedPath)
            if (url.host == "openlibrary.org") {
                assertEquals("末世", url.queryParameter("title"))
                assertNull(url.queryParameter("author"))
                chain.respond("""{"docs":[{"key":"/works/OL11W","title":"末世","author_name":["测试作者"]}]}""")
            } else chain.respond("unavailable", 503)
        }.build()
        val imported = BookSearchProvider { request ->
            assertEquals(BookSearchMode.TITLE, request.mode)
            BookProviderResult(listOf(item("末世冒险", "测试作者", "imported", "2", rating = 99)))
        }
        val result = BookSearchEngine(client, Gson(), imported).searchBooksForUi("末世", BookSearchMode.TITLE)

        assertEquals(listOf("末世", "末世冒险"), result.items.map { it.title })
        assertFalse(requested.any { "category_list" in it || "jjwxc" in it })
        assertTrue(result.diagnostics.any { it.status == "error" })
        assertNull(result.errorMessage)
    }

    @Test
    fun fastCatalogResultAppearsWhileOtherProviderIsPending() = runBlocking {
        val slowStarted = CompletableDeferred<Unit>()
        val finishSlow = CompletableDeferred<Unit>()
        val observed = CompletableDeferred<BookUiSearchResponse>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.host == "openlibrary.org") {
                chain.respond("""{"docs":[{"key":"/works/OL11W","title":"Frankenstein","author_name":["Mary Shelley"]}]}""")
            } else chain.respond("unavailable", 503)
        }.build()
        val slow = BookSearchProvider {
            slowStarted.complete(Unit)
            finishSlow.await()
            BookProviderResult(diagnostics = listOf(SourceSearchDiagnostic("慢书源", "timeout", 0, 10)))
        }
        val engine = BookSearchEngine(client, Gson(), slow)
        try {
            val search = async {
                engine.searchBooksForUi("Fra", BookSearchMode.TITLE, onPartial = { result ->
                    if (result.items.isNotEmpty()) observed.complete(result)
                })
            }
            val partial = withTimeout(3_000) {
                slowStarted.await()
                observed.await()
            }
            assertFalse(search.isCompleted)
            assertEquals("Frankenstein", partial.items.single().title)

            finishSlow.complete(Unit)
            val final = search.await()
            assertEquals(partial.items, final.items)
            assertTrue(final.diagnostics.any { it.status == "timeout" })
            assertNull(final.errorMessage)
        } finally {
            finishSlow.complete(Unit)
        }
    }

    @Test
    fun providerTimeoutKeepsItsPreviouslyDeliveredResults() = runBlocking {
        val first = item("重生", "甲", "fast", "1")
        val provider = object : BookSearchProvider {
            override suspend fun search(request: BookSearchRequest): BookProviderResult = awaitCancellation()

            override suspend fun searchProgressively(
                request: BookSearchRequest,
                onPartial: (BookProviderResult) -> Unit
            ): BookProviderResult {
                onPartial(BookProviderResult(listOf(first), listOf(SourceSearchDiagnostic("fast", "ok", 1, 0))))
                awaitCancellation()
            }
        }
        val result = collectBookProviders(
            BookSearchRequest("重生", BookSearchMode.TITLE),
            listOf(BookProviderTask("provider", provider)),
            timeoutMs = 250,
            onPartial = {}
        )
        assertEquals(listOf(first), result.items)
        assertEquals(listOf("ok", "timeout"), result.diagnostics.map { it.status })
    }

    @Test
    fun failedCatalogAndDisabledSourcesNeverCountAsACompletedEmptySearch() = runBlocking {
        val client = noNetworkClient()
        val disabled = LegadoBookSearchProvider(client, { emptyList() }, DomainHealthStore())
        val result = BookSearchEngine(client, Gson(), disabled).searchBooksForUi("Fra", BookSearchMode.TITLE)

        assertTrue(result.items.isEmpty())
        assertTrue(result.diagnostics.any { it.status == "skipped" })
        assertFalse(result.diagnostics.any { it.status == "ok" || it.status == "empty" })
        assertNotNull(result.errorMessage)
    }

    @Test
    fun legitimateEmptyCatalogResponseIsDistinguishedFromFailedSources() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            when (chain.request().url.host) {
                "openlibrary.org" -> chain.respond("""{"docs":[]}""")
                "api.bgm.tv" -> chain.respond("""{"message":"invalid response shape"}""")
                else -> chain.respond("unavailable", 503)
            }
        }.build()
        val result = BookSearchEngine(client, Gson()).searchBooksForUi("Fra", BookSearchMode.TITLE)

        assertTrue(result.items.isEmpty())
        assertNull(result.errorMessage)
        assertEquals(1, result.diagnostics.count { it.status == "empty" })
        assertEquals(2, result.diagnostics.count { it.status == "error" })
    }

    @Test
    fun progressiveOrderingKeepsTheKeyAndPositionWhenPreferredSourceChanges() {
        val request = BookSearchRequest("重生", BookSearchMode.TITLE)
        val first = item("《重生》", "作者：甲", "fast", "1")
        val equivalent = item("重生", "甲", "better", "1", rating = 90)
        val differentAuthor = item("重生", "乙", "later", "2", rating = 100)
        val edition = first.copy(edition = "修订版")
        val next = aggregateBookResults(listOf(first, equivalent, differentAuthor, edition), request)
        val progressive = keepBookResultOrder(listOf(first), next)

        assertEquals("better", progressive.first().platform)
        assertEquals(bookResultKey(first), bookResultKey(progressive.first()))
        assertEquals(3, progressive.map { bookResultKey(it) }.toSet().size)
        assertFalse(bookResultKey(first.copy(author = "")) == bookResultKey(equivalent.copy(author = "")))
    }

    @Test
    fun authorAndCombinedQueriesFilterByRealAuthor() = runBlocking {
        val requestLog = ConcurrentHashMap.newKeySet<Pair<String?, String?>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (url.host == "openlibrary.org") {
                requestLog.add(url.queryParameter("title") to url.queryParameter("author"))
                chain.respond("""{"docs":[
                    {"key":"/works/OL11W","title":"重生","author_name":["甲"]},
                    {"key":"/works/OL12W","title":"重生","author_name":["乙"]},
                    {"key":"/works/OL13W","title":"异世界","author_name":["甲"]}
                ]}""")
            } else chain.respond("unavailable", 503)
        }.build()
        val engine = BookSearchEngine(client, Gson())

        val byAuthor = engine.searchBooksForUi("甲", BookSearchMode.AUTHOR)
        assertEquals(setOf("重生", "异世界"), byAuthor.items.map { it.title }.toSet())
        assertTrue(byAuthor.items.all { it.author == "甲" })
        val combined = engine.searchBooksForUi("重生", BookSearchMode.TITLE, author = "甲")
        assertEquals("甲", combined.items.single().author)
        assertEquals("重生", combined.items.single().title)
        assertTrue((null to "甲") in requestLog)
        assertTrue(("重生" to "甲") in requestLog)
    }

    @Test
    fun tagSearchUsesImportedCategoryResultsWithoutCallingMetadataSearch() = runBlocking {
        val requested = ConcurrentHashMap.newKeySet<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requested.add(chain.request().url.host)
            chain.respond("unavailable", 503)
        }.build()
        val provider = BookSearchProvider { request ->
            assertEquals(BookSearchMode.TAGS, request.mode)
            assertEquals(listOf("科幻", "悬疑"), request.tags)
            BookProviderResult(listOf(item("星海", "甲", "imported", "1").copy(tags = listOf("科幻"))))
        }
        val result = BookSearchEngine(client, Gson(), provider)
            .searchBooksForUi("科幻, 悬疑", BookSearchMode.TAGS)

        assertEquals("星海", result.items.single().title)
        assertEquals(listOf("科幻"), result.items.single().matchedQueryTags)
        assertEquals(listOf("悬疑"), result.items.single().unverifiedQueryTags)
        assertFalse("openlibrary.org" in requested)
    }

    @Test
    fun aggregateBeforeLimitPreservesSameTitleAuthorsEditionsAndAlternatives() {
        val request = BookSearchRequest("重生", BookSearchMode.TITLE, limit = 10)
        val primary = item("《重生》", "作者：甲", "fast", "1", rating = 20)
        val books = listOf(
            primary, item("重生", "甲", "slow", "1"),
            item("重生", "乙", "other", "1"),
            item("重生", "佚名", "unknown", "1"),
            item("重生", "佚名", "unknown", "2"),
            item("重生", "甲", "ed1", "1", edition = "修订版"),
            item("重生", "甲", "ed2", "1", edition = "初版"),
            item("重生", "甲", "lang", "1", language = "en")
        )
        val grouped = aggregateBookResults(books, request)

        assertEquals(7, grouped.size)
        assertEquals("fast", grouped.first().platform)
        assertEquals("slow", grouped.first().alternateSources.single().platform)
        assertEquals("https://slow.example/1", grouped.first().alternateSources.single().url)
        assertEquals(1, aggregateBookResults(books, request.copy(limit = 1)).single().alternateSources.size)
        assertTrue(grouped.any { it.author == "乙" })
        assertEquals(2, grouped.count { it.author == "佚名" })
        assertEquals(setOf("修订版", "初版"), grouped.map { it.edition }.filter(String::isNotBlank).toSet())
        assertTrue(grouped.any { it.language == "en" })
    }

    @Test
    fun selectedSourceDraftUsesExplicitAlternativeNotPrimaryOrAutomaticAction() {
        val book = item("重生", "甲", "first", "1")
        val selected = BookSourceOption("second", "https://second.example/2", fanqieBookId = "7000000000000000002")
        val draft = buildBookSourceAgentDraft(book, selected)

        assertNotNull(draft)
        assertTrue("https://second.example/2" in draft.orEmpty())
        assertTrue("7000000000000000002" in draft.orEmpty())
        assertFalse("first.example" in draft.orEmpty())
        assertNull(buildBookSourceAgentDraft(book, selected.copy(url = "file:///data/local/tmp/test")))
    }

    @Test
    fun cancelledSearchCancelsSharedProvider() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val provider = BookSearchProvider {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val engine = BookSearchEngine(noNetworkClient(), Gson(), provider)
        val job = launch { engine.searchBooksForUi("重生", BookSearchMode.TITLE) }
        withTimeout(2_000) { started.await() }
        job.cancelAndJoin()
        withTimeout(2_000) { cancelled.await() }
        assertTrue(job.isCancelled)
    }

    @Test
    fun importedSourceResultsArriveBeforeOtherImportedSourcesFinish() = runBlocking {
        val slowStarted = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val firstResult = CompletableDeferred<BookUiSearchResponse>()
        val rule = LegadoRuleSearch(
            bookList = "@json:$.books[*]", name = "@json:$.name", author = "@json:$.author", bookUrl = "@json:$.url"
        )
        val sources = listOf("slow", "fast").map { kind ->
            LegadoBookSource(
                bookSourceName = kind, bookSourceUrl = "https://fixture.example/sources/$kind",
                searchUrl = "https://fixture.example/search/$kind?q={{key}}", ruleSearch = rule
            )
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            when {
                url.host != "fixture.example" -> chain.respond("unavailable", 503)
                url.pathSegments.last() == "fast" ->
                    chain.respond("""{"books":[{"name":"重生","author":"甲","url":"/book/fast"}]}""")
                else -> {
                    slowStarted.complete(Unit)
                    if (release.await(5, TimeUnit.SECONDS)) chain.respond("""{"books":[]}""")
                    else chain.respond("fixture timed out", 503)
                }
            }
        }.build()
        val provider = LegadoBookSearchProvider(client, { sources }, DomainHealthStore(), sourceTimeoutMs = 6_000)
        val engine = BookSearchEngine(client, Gson(), provider)
        try {
            val search = async {
                engine.searchBooksForUi("重生", BookSearchMode.TITLE, onPartial = {
                    if (it.items.isNotEmpty()) firstResult.complete(it)
                })
            }
            val partial = withTimeout(3_000) {
                slowStarted.await()
                firstResult.await()
            }
            assertFalse(search.isCompleted)
            assertEquals("fast", partial.items.single().platform)
            assertFalse(partial.diagnostics.any { it.source == "slow" })
            release.countDown()
            assertTrue(search.await().diagnostics.any { it.source == "slow" && it.status == "empty" })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun importedSourcesSearchBeyondFirstTwelveAndShareHostConcurrencyLimit() = runBlocking {
        val rule = LegadoRuleSearch(bookList = "@json:$.books[*]", name = "@json:$.name",
            author = "@json:$.author", bookUrl = "@json:$.url")
        val sources = (1..15).map { i ->
            LegadoBookSource(
                bookSourceName = "来源$i", bookSourceUrl = "https://fixture.example/sources/$i",
                searchUrl = "https://fixture.example/search/$i?q={{key}}", ruleSearch = rule
            )
        }
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val seen = ConcurrentHashMap.newKeySet<Int>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val index = chain.request().url.pathSegments.last().toInt()
            seen.add(index)
            val count = active.incrementAndGet()
            maxActive.updateAndGet { maxOf(it, count) }
            try {
                Thread.sleep(10)
                val books = if (index == 15) """{"name":"重生","author":"甲","url":"/book/15"}""" else ""
                chain.respond("""{"books":[$books]}""")
            } finally {
                active.decrementAndGet()
            }
        }.build()
        val provider = LegadoBookSearchProvider(client, { sources }, DomainHealthStore())
        val output = provider.search(BookSearchRequest("重生", BookSearchMode.TITLE))

        assertEquals((1..15).toSet(), seen)
        assertTrue("max concurrency was ${maxActive.get()}", maxActive.get() in 1..2)
        assertEquals("https://fixture.example/book/15", output.items.single().url)
        assertEquals(15, output.diagnostics.size)
    }

    @Test
    fun importedSourceDoesNotFollowCrossDomainRedirectOrPrivateAddress() = runBlocking {
        val rule = LegadoRuleSearch(bookList = ".item", name = "@text", author = "@text", bookUrl = "@href")
        val source = LegadoBookSource(
            bookSourceName = "来源", bookSourceUrl = "https://fixture.example",
            searchUrl = "https://fixture.example/search", ruleSearch = rule
        )
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            chain.respond("", 302).newBuilder().header("Location", "http://127.0.0.1/private").build()
        }.build()
        val provider = LegadoBookSearchProvider(client, { listOf(source) }, DomainHealthStore())
        val output = provider.search(BookSearchRequest("重生", BookSearchMode.TITLE))
        assertTrue(output.items.isEmpty())
        assertEquals("unsupported", output.diagnostics.single().status)
        assertEquals(1, calls.get())
    }
}
