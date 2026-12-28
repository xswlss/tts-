package com.example.agent

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BookSearchUiUnitTest {
    @Test
    fun searchBooksForUi_returnsDiscoveredBooksAndMetadata() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val url = chain.request().url.toString()
            val (code, body, mime) = when {
                url.contains("category_list") -> Triple(
                    200,
                    """{"data":[{"category_id":8,"name":"末世"}]}""",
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
                      <h1>测试小说</h1>
                      <span class="author-name-text">测试作者</span>
                      <div class="info-label"><span>完结</span><span>末世</span><span>异能</span></div>
                      <div class="info-count-word"><span class="detail">20</span><span class="text">万字</span></div>
                      <div class="page-abstract-content"><p>测试简介</p></div>
                    </body></html>
                    """.trimIndent(),
                    "text/html"
                )
                else -> Triple(503, "unavailable", "text/plain")
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Mock response")
                .body(body.toResponseBody(mime.toMediaType()))
                .build()
        }).build()

        val result = BookSearchEngine(client, Gson()).searchBooksForUi("末世 无女主")

        assertNull(result.errorMessage)
        assertEquals(1, result.items.size)
        val book = result.items.single()
        assertEquals("测试小说", book.title)
        assertEquals("测试作者", book.author)
        assertEquals("番茄小说", book.platform)
        assertEquals("完结", book.status)
        assertEquals("20万字", book.wordCountText)
        assertEquals(listOf("末世", "异能"), book.tags)
        assertEquals(listOf("末世"), book.matchedQueryTags)
        assertEquals(listOf("无女主"), book.unverifiedQueryTags)
        assertEquals("7000000000000000001", book.fanqieBookId)
        assertTrue(book.crawlHint.isNotBlank())
        assertTrue(result.diagnostics.any { it.status == "ok" && it.count == 1 })
    }

    @Test
    fun searchBooksForUi_preservesErrorWhenAllSourcesFail() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("simulated offline network")
        }).build()

        val result = BookSearchEngine(client, Gson()).searchBooksForUi("末世")

        assertTrue(result.items.isEmpty())
        assertNotNull(result.errorMessage)
        assertTrue(result.diagnostics.isNotEmpty())
    }

    @Test
    fun searchBooksForUi_blankQueryDoesNotFetch() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor {
            throw AssertionError("Blank query should not make a network request")
        }).build()

        val result = BookSearchEngine(client, Gson()).searchBooksForUi("   ")

        assertTrue(result.items.isEmpty())
        assertTrue(result.diagnostics.isEmpty())
        assertNull(result.errorMessage)
    }
}
