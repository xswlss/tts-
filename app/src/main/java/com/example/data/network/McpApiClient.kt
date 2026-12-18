package com.example.data.network

import com.example.data.local.BookEntity
import com.example.data.local.BookSourceEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterEntity
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class McpHealthResponse(
    val ok: Boolean = false,
    val serverName: String = "",
    val version: String = "",
    val localBooksCount: Int = 0,
    val sourcesCount: Int = 0,
    val mcpEndpoint: String = "/mcp"
)

data class DiscoverBookItem(
    val id: String,
    val title: String,
    val author: String = "佚名",
    val coverUrl: String? = null,
    val description: String = "",
    val category: String = "热门网文",
    val wordCount: Long = 0L,
    val sourceId: String = "mcp_local",
    val sourceName: String = "服务端书库",
    val sourceType: String = BookSourceType.REMOTE_LOCAL.name,
    val remoteBookUrl: String? = null,
    val aiTags: List<String> = emptyList(),
    val aiReviewSummary: String = "",
    val aiWarningNotes: String = "",
    val aiRating: Float = 0f
)

data class RemoteChapterSummary(
    val index: Int,
    val title: String,
    val url: String? = null,
    val wordCount: Int = 0
)

data class RemoteChapterContent(
    val index: Int,
    val title: String,
    val content: String,
    val wordCount: Int = 0
)

data class SyncPayload(
    val books: List<SyncBookDto>,
    val sources: List<BookSourceEntity>
)

data class SyncBookDto(
    val id: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val description: String,
    val sourceType: String,
    val sourceId: String?,
    val remoteBookUrl: String?,
    val totalWordCount: Long,
    val totalChapters: Int,
    val currentChapterIndex: Int,
    val currentParagraphIndex: Int,
    val scrollOffset: Int,
    val lastReadTime: Long,
    val aiTags: List<String>,
    val aiReviewSummary: String,
    val aiWarningNotes: String,
    val aiRating: Float,
    val aiUpdatedAt: Long,
    val category: String
)

data class SyncResultResponse(
    val ok: Boolean = false,
    val syncedBooks: Int = 0,
    val syncedSources: Int = 0,
    val books: List<SyncBookDto> = emptyList(),
    val sources: List<BookSourceEntity> = emptyList()
)

class McpApiClient {
    val gson: Gson = Gson()

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildRequest(
        baseUrl: String,
        path: String,
        token: String,
        method: String = "GET",
        jsonBody: String? = null
    ): Request {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val url = if (path.startsWith("http")) path else "$cleanBase$path"
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
        if (token.isNotBlank()) {
            builder.header("Authorization", "Bearer ${token.trim()}")
        }
        when (method) {
            "POST" -> builder.post((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            "PUT" -> builder.put((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        return builder.build()
    }

    suspend fun testConnection(baseUrl: String, token: String): Result<McpHealthResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(baseUrl.isNotBlank()) { "请先填写 MCP 服务端地址" }
                val req = buildRequest(baseUrl, "/api/health", token)
                httpClient.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("连接失败 (HTTP ${resp.code}): ${bodyStr.take(120)}")
                    }
                    gson.fromJson(bodyStr, McpHealthResponse::class.java)
                        ?: error("服务端返回格式异常")
                }
            }
        }

    suspend fun triggerRescan(baseUrl: String, token: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(baseUrl.isNotBlank()) { "请先填写 MCP 服务端地址" }
                val req = buildRequest(baseUrl, "/api/scan", token, method = "POST")
                httpClient.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("重扫失败 (HTTP ${resp.code})")
                    }
                    val obj = runCatching { gson.fromJson(bodyStr, JsonObject::class.java) }.getOrNull()
                    val scanned = obj?.get("localBooksCount")?.asInt ?: 0
                    "服务端书库重扫完成，发现 $scanned 本本地书籍"
                }
            }
        }

    suspend fun syncWithServer(
        baseUrl: String,
        token: String,
        localBooks: List<BookEntity>,
        localSources: List<BookSourceEntity>
    ): Result<SyncResultResponse> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "请先配置 MCP 服务器地址" }
            val payload = SyncPayload(
                books = localBooks.map { it.toSyncDto(gson) },
                sources = localSources
            )
            val req = buildRequest(baseUrl, "/api/sync", token, method = "POST", jsonBody = gson.toJson(payload))
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("同步失败 (HTTP ${resp.code}): ${bodyStr.take(120)}")
                }
                gson.fromJson(bodyStr, SyncResultResponse::class.java)
                    ?: error("同步响应解析失败")
            }
        }
    }

    suspend fun fetchDiscoverBooks(
        baseUrl: String,
        token: String,
        query: String = "",
        minWords: Long = 0L,
        tag: String = ""
    ): Result<List<DiscoverBookItem>> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "未配置 MCP 服务端" }
            val q = URLEncoder.encode(query, "UTF-8")
            val t = URLEncoder.encode(tag, "UTF-8")
            val endpoint = if (query.isNotBlank()) {
                "/api/search?q=$q&minWords=$minWords&tag=$t"
            } else {
                "/api/discover?minWords=$minWords&tag=$t"
            }
            val req = buildRequest(baseUrl, endpoint, token)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("获取书城数据失败 (HTTP ${resp.code})")
                }
                val json = gson.fromJson(bodyStr, JsonObject::class.java)
                val arr = json.getAsJsonArray("books") ?: return@runCatching emptyList()
                val type = object : TypeToken<List<DiscoverBookItem>>() {}.type
                gson.fromJson<List<DiscoverBookItem>>(arr, type) ?: emptyList()
            }
        }
    }

    suspend fun fetchRemoteChapters(
        baseUrl: String,
        token: String,
        bookId: String,
        sourceId: String?,
        bookUrl: String?
    ): Result<List<RemoteChapterSummary>> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val params = buildString {
                append("?sourceId=").append(URLEncoder.encode(sourceId.orEmpty(), "UTF-8"))
                if (!bookUrl.isNullOrBlank()) {
                    append("&bookUrl=").append(URLEncoder.encode(bookUrl, "UTF-8"))
                }
            }
            val req = buildRequest(baseUrl, "/api/books/$encodedId/chapters$params", token)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("获取目录失败 (HTTP ${resp.code})")
                val json = gson.fromJson(bodyStr, JsonObject::class.java)
                val arr = json.getAsJsonArray("chapters") ?: return@runCatching emptyList()
                val type = object : TypeToken<List<RemoteChapterSummary>>() {}.type
                gson.fromJson<List<RemoteChapterSummary>>(arr, type) ?: emptyList()
            }
        }
    }

    suspend fun fetchRemoteChapterContent(
        baseUrl: String,
        token: String,
        bookId: String,
        chapterIndex: Int,
        sourceId: String?,
        chapterUrl: String?
    ): Result<RemoteChapterContent> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val params = buildString {
                append("?sourceId=").append(URLEncoder.encode(sourceId.orEmpty(), "UTF-8"))
                if (!chapterUrl.isNullOrBlank()) {
                    append("&chapterUrl=").append(URLEncoder.encode(chapterUrl, "UTF-8"))
                }
            }
            val req = buildRequest(baseUrl, "/api/books/$encodedId/chapter/$chapterIndex$params", token)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("拉取正文失败 (HTTP ${resp.code})")
                gson.fromJson(bodyStr, RemoteChapterContent::class.java)
                    ?: error("章节正文解析失败")
            }
        }
    }

    suspend fun pushProgressToMcp(
        baseUrl: String,
        token: String,
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int
    ) = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val body = gson.toJson(
                mapOf(
                    "chapterIndex" to chapterIndex,
                    "paragraphIndex" to paragraphIndex,
                    "scrollOffset" to scrollOffset,
                    "lastReadTime" to System.currentTimeMillis()
                )
            )
            val req = buildRequest(baseUrl, "/api/books/$encodedId/progress", token, method = "POST", jsonBody = body)
            httpClient.newCall(req).execute().close()
        }
    }

    // Direct client-side CSS selector book source scraping (for local sources when MCP server isn't connected)
    suspend fun searchLocalCssSource(
        source: BookSourceEntity,
        keyword: String
    ): List<DiscoverBookItem> = withContext(Dispatchers.IO) {
        if (source.searchUrl.isBlank() || source.searchListRule.isBlank()) return@withContext emptyList()
        runCatching {
            val encodedKey = URLEncoder.encode(keyword, "UTF-8")
            val targetUrl = source.searchUrl
                .replace("{{key}}", encodedKey)
                .replace("{key}", encodedKey)
            val fullUrl = resolveUrl(source.baseUrl, targetUrl)
            val html = fetchHtml(fullUrl, source.headersJson)
            val doc = Jsoup.parse(html, fullUrl)
            doc.select(source.searchListRule).take(20).mapNotNull { el ->
                val title = extractRule(el, source.searchTitleRule)
                if (title.isBlank()) return@mapNotNull null
                val author = extractRule(el, source.searchAuthorRule).ifBlank { "未知作者" }
                val rawBookUrl = extractRule(el, source.searchBookUrlRule)
                val bookUrl = if (rawBookUrl.isNotBlank()) resolveUrl(fullUrl, rawBookUrl) else fullUrl
                val rawCover = extractRule(el, source.searchCoverRule)
                val cover = if (rawCover.isNotBlank()) resolveUrl(fullUrl, rawCover) else null
                val intro = extractRule(el, source.searchIntroRule)
                val wcText = extractRule(el, source.searchWordCountRule)
                DiscoverBookItem(
                    id = "src_${source.id}_${abs(bookUrl.hashCode())}",
                    title = title,
                    author = author,
                    coverUrl = cover,
                    description = intro,
                    category = source.groupName.ifBlank { "书源搜索" },
                    wordCount = parseWordCount(wcText),
                    sourceId = source.id,
                    sourceName = source.name,
                    sourceType = BookSourceType.REMOTE_SOURCE.name,
                    remoteBookUrl = bookUrl
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchLocalCssChapters(
        source: BookSourceEntity,
        bookUrl: String
    ): List<RemoteChapterSummary> = withContext(Dispatchers.IO) {
        if (source.tocListRule.isBlank()) return@withContext emptyList()
        runCatching {
            val html = fetchHtml(bookUrl, source.headersJson)
            val doc = Jsoup.parse(html, bookUrl)
            doc.select(source.tocListRule).mapIndexedNotNull { idx, el ->
                val title = extractRule(el, source.tocTitleRule.ifBlank { "text" })
                if (title.isBlank()) return@mapIndexedNotNull null
                val href = extractRule(el, source.tocUrlRule.ifBlank { "attr:href" })
                val chapterUrl = if (href.isNotBlank()) resolveUrl(bookUrl, href) else null
                RemoteChapterSummary(index = idx, title = title, url = chapterUrl)
            }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchLocalCssChapterContent(
        source: BookSourceEntity,
        chapterUrl: String
    ): String? = withContext(Dispatchers.IO) {
        if (source.contentRule.isBlank()) return@withContext null
        runCatching {
            val html = fetchHtml(chapterUrl, source.headersJson)
            val doc = Jsoup.parse(html, chapterUrl)
            val node = doc.selectFirst(source.contentRule) ?: return@runCatching null
            node.select("script, style, ins").remove()
            node.html()
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</p>"), "\n")
                .let { Jsoup.parse(it).wholeText() }
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        }.getOrNull()
    }

    private fun fetchHtml(url: String, headersJson: String): String {
        val builder = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
            )
        runCatching {
            val mapType = object : TypeToken<Map<String, String>>() {}.type
            val headers: Map<String, String> = gson.fromJson(headersJson, mapType) ?: emptyMap()
            headers.forEach { (k, v) -> builder.header(k, v) }
        }
        httpClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun extractRule(element: org.jsoup.nodes.Element, rule: String): String {
        if (rule.isBlank()) return ""
        val parts = rule.split("@", limit = 2)
        val selector = parts[0].trim()
        val attrPart = parts.getOrNull(1)?.trim().orEmpty()

        val target = when {
            selector.isEmpty() || selector == "self" || selector == "text" -> element
            selector.startsWith("attr:") -> element
            else -> element.selectFirst(selector) ?: return ""
        }
        return when {
            selector.startsWith("attr:") -> target.attr(selector.removePrefix("attr:")).trim()
            attrPart.equals("href", true) -> target.attr("abs:href").ifBlank { target.attr("href") }.trim()
            attrPart.equals("src", true) -> target.attr("abs:src").ifBlank { target.attr("src") }.trim()
            attrPart.isNotEmpty() && !attrPart.equals("text", true) -> target.attr(attrPart).trim()
            else -> target.text().trim()
        }
    }

    private fun resolveUrl(baseUrl: String, relative: String): String {
        if (relative.startsWith("http://") || relative.startsWith("https://")) return relative
        return runCatching { URI(baseUrl).resolve(relative).toString() }.getOrElse { relative }
    }

    private fun parseWordCount(raw: String): Long {
        if (raw.isBlank()) return 0L
        val num = Regex("[0-9]+(\\.[0-9]+)?").find(raw)?.value?.toDoubleOrNull() ?: return 0L
        return if (raw.contains("万")) (num * 10_000).toLong() else num.toLong()
    }
}

fun BookEntity.toSyncDto(gson: Gson): SyncBookDto {
    val tags: List<String> = runCatching {
        val type = object : TypeToken<List<String>>() {}.type
        gson.fromJson<List<String>>(aiTagsJson, type) ?: emptyList()
    }.getOrDefault(emptyList())

    return SyncBookDto(
        id = id,
        title = title,
        author = author,
        coverUrl = coverUrl,
        description = description,
        sourceType = sourceType,
        sourceId = sourceId,
        remoteBookUrl = remoteBookUrl,
        totalWordCount = totalWordCount,
        totalChapters = totalChapters,
        currentChapterIndex = currentChapterIndex,
        currentParagraphIndex = currentParagraphIndex,
        scrollOffset = scrollOffset,
        lastReadTime = lastReadTime,
        aiTags = tags,
        aiReviewSummary = aiReviewSummary,
        aiWarningNotes = aiWarningNotes,
        aiRating = aiRating,
        aiUpdatedAt = aiUpdatedAt,
        category = category
    )
}

fun parseAiTags(aiTagsJson: String, gson: Gson = Gson()): List<String> {
    if (aiTagsJson.isBlank()) return emptyList()
    return runCatching {
        val type = object : TypeToken<List<String>>() {}.type
        gson.fromJson<List<String>>(aiTagsJson, type) ?: emptyList()
    }.getOrDefault(emptyList())
}

fun parseBookSourcesJson(jsonStr: String, gson: Gson = Gson()): List<BookSourceEntity> {
    val trimmed = jsonStr.trim()
    if (trimmed.isEmpty()) return emptyList()
    val result = mutableListOf<BookSourceEntity>()
    val elements = if (trimmed.startsWith("[")) {
        gson.fromJson(trimmed, com.google.gson.JsonArray::class.java).toList()
    } else {
        listOf(gson.fromJson(trimmed, JsonObject::class.java))
    }
    for (el in elements) {
        if (!el.isJsonObject) continue
        val obj = el.asJsonObject
        // Support both native format and Legado-compatible basic JSON fields
        val baseUrl = obj.str("baseUrl", "bookSourceUrl")
        val name = obj.str("name", "bookSourceName")
        if (name.isBlank() || baseUrl.isBlank()) continue

        val ruleSearch = obj.getAsJsonObject("ruleSearch")
        val ruleToc = obj.getAsJsonObject("ruleToc")
        val ruleContent = obj.getAsJsonObject("ruleContent")

        val id = obj.str("id").ifBlank { "src_${abs((name + baseUrl).hashCode())}" }
        result.add(
            BookSourceEntity(
                id = id,
                name = name,
                groupName = obj.str("groupName", "bookSourceGroup").ifBlank { "导入书源" },
                baseUrl = baseUrl,
                enabled = obj.get("enabled")?.asBoolean ?: true,
                searchUrl = obj.str("searchUrl"),
                searchListRule = obj.str("searchListRule").ifBlank { ruleSearch?.str("bookList").orEmpty() },
                searchTitleRule = obj.str("searchTitleRule").ifBlank { ruleSearch?.str("name").orEmpty() },
                searchAuthorRule = obj.str("searchAuthorRule").ifBlank { ruleSearch?.str("author").orEmpty() },
                searchBookUrlRule = obj.str("searchBookUrlRule").ifBlank { ruleSearch?.str("bookUrl").orEmpty() },
                searchCoverRule = obj.str("searchCoverRule").ifBlank { ruleSearch?.str("coverUrl").orEmpty() },
                searchIntroRule = obj.str("searchIntroRule").ifBlank { ruleSearch?.str("intro").orEmpty() },
                searchWordCountRule = obj.str("searchWordCountRule").ifBlank { ruleSearch?.str("wordCount").orEmpty() },
                tocListRule = obj.str("tocListRule").ifBlank { ruleToc?.str("chapterList").orEmpty() },
                tocTitleRule = obj.str("tocTitleRule").ifBlank { ruleToc?.str("chapterName").orEmpty() },
                tocUrlRule = obj.str("tocUrlRule").ifBlank { ruleToc?.str("chapterUrl").orEmpty() },
                contentRule = obj.str("contentRule").ifBlank { ruleContent?.str("content").orEmpty() },
                headersJson = obj.str("headersJson", "header").ifBlank { "{}" },
                weight = obj.get("weight")?.asInt ?: 0
            )
        )
    }
    return result
}

private fun JsonObject.str(vararg keys: String): String {
    for (k in keys) {
        val v = get(k)
        if (v != null && !v.isJsonNull) {
            return runCatching { v.asString }.getOrDefault("")
        }
    }
    return ""
}
