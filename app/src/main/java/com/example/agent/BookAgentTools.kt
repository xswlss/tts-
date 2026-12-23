package com.example.agent

import android.content.Context
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterEntity
import com.example.data.parser.BookImportMetadata
import com.example.data.parser.BookImporter
import com.example.data.repository.BookRepository
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private data class HttpFetchResult(
    val text: String,
    val finalUrl: String,
    val statusCode: Int,
    val usedWebView: Boolean = false
)

private class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val host = url.host.lowercase()
        val list = store.getOrPut(host) { mutableListOf() }
        synchronized(list) {
            for (c in cookies) {
                list.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                if (c.expiresAt > System.currentTimeMillis()) {
                    list.add(c)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val host = url.host.lowercase()
        val result = mutableListOf<Cookie>()
        for ((savedHost, list) in store) {
            if (host == savedHost || host.endsWith(".$savedHost")) {
                synchronized(list) {
                    list.removeAll { it.expiresAt <= now }
                    result.addAll(list.filter { it.matches(url) })
                }
            }
        }
        return result
    }
}

/**
 * Built-in Book-Hunting, Tag Discovery, Custom Book-Source (Legado), Concurrent Live Probing,
 * WebView JS Fallback & Sandboxed Server Management Tool Suite.
 */
class BookAgentTools(
    private val context: Context,
    private val repository: BookRepository,
    private val bookSourceStore: BookSourceStore = BookSourceStore(context),
    private val domainHealthStore: DomainHealthStore = DomainHealthStore(context)
) {
    private val gson: Gson = repository.mcpClient.gson
    private val importer = BookImporter(context, repository.database)
    private val cookieJar = InMemoryCookieJar()
    private val webViewFetcher = WebViewPageFetcher(context)

    private val crawlClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // Fast short-timeout client for concurrent pre-probing candidate novel mirrors
    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun humanLabel(toolName: String): String = when (toolName) {
        "web_search" -> "全网联网搜索"
        "search_novel_sources" -> "并发探活找可用书源"
        "discover_books_by_tags" -> "按标签全网发现新书"
        "search_book_sources" -> "自定义书源检索"
        "fetch_webpage" -> "智能解析网页与目录"
        "crawl_novel_to_local" -> "按站点/书源规则爬书"
        "download_url_to_local" -> "直链下载到本地书架"
        "list_local_books" -> "按条件筛选本地书架"
        "delete_local_book" -> "移出本地书架"
        "update_book_metadata_and_review" -> "更新书籍标签与简评"
        "upload_local_book_to_server" -> "上传书籍到服务器"
        "server_download_book" -> "服务器直接下载书籍"
        "server_list_books" -> "按条件筛选服务器书库"
        "server_manage_book" -> "管理服务器书籍目录"
        "server_queue_tts_audio" -> "派发语音压制任务"
        else -> toolName
    }

    /** OpenAI-compatible `tools` schema array injected into every LLM chat completion call. */
    fun buildToolDefinitionsJson(): JsonArray {
        val arr = JsonArray()
        arr.add(
            fnTool(
                name = "discover_books_by_tags",
                description = "按题材、风格、流派或完本状态等【多标签】全网找新书！会自动检索已导入书源的分类发现页（exploreUrl）与全网高口碑书单，按标签重合度排序、过滤排除标签，并提取真实候选书名与来源。当用户按标签/类型求推书（如「无限流+悬疑+完本」「玄幻+无女主」）时首选调用！",
                props = mapOf(
                    "tags" to propArray("string", "必填：要匹配的标签列表，例如 ['无限流', '悬疑', '智斗']"),
                    "status" to prop("string", "可选：连载状态筛选，any（默认不限）| completed（完本）| ongoing（连载）"),
                    "exclude_tags" to propArray("string", "可选：要排雷/排除的标签，例如 ['后宫', '虐主']"),
                    "max_results" to prop("integer", "返回候选书籍条数，默认 10，最大 18")
                ),
                required = listOf("tags")
            )
        )
        arr.add(
            fnTool(
                name = "search_book_sources",
                description = "直接在用户已导入的自定义书源（Legado JSON 书源）中并发搜索书名或按标签浏览分类发现页，准确率最高、无搜索引擎垃圾站。若用户已导入书源，找书/按标签发现时应优先调用。",
                props = mapOf(
                    "query" to prop("string", "可选：书名或作者关键词（走各书源 searchUrl）"),
                    "tags" to propArray("string", "可选：按标签匹配各书源的分类发现页 exploreUrl，例如 ['玄幻', '完本']"),
                    "source_name" to prop("string", "可选：仅检索指定名称的书源"),
                    "max_results" to prop("integer", "最大返回条数，默认 15，最大 30")
                )
            )
        )
        arr.add(
            fnTool(
                name = "search_novel_sources",
                description = "升级版跨站找书与并发探活工具：优先查已导入书源，再跨搜索引擎找镜像站与 TXT 直链，自动跳过失效/反爬黑名单域名，并在工具内部【并发快速探测前 6 个候选站】是否真正可打开且含章节目录！直接返回 verifiedLive=true 的可用活站，大幅减少逐个试错。",
                props = mapOf(
                    "title" to prop("string", "准确书名，例如 '十日终焉' 或 '道诡异仙'"),
                    "author" to prop("string", "可选：作者名，可提高同名小说精准度"),
                    "prefer_txt" to prop("boolean", "是否同时优先搜索全本 TXT/EPUB 直链（默认 true）"),
                    "exclude_hosts" to propArray("string", "可选：额外排除的域名"),
                    "probe_live" to prop("boolean", "是否在工具内部并发预检候选站可用性（默认 true，强烈推荐）"),
                    "max_results" to prop("integer", "返回候选书源数量，默认 12，最大 20")
                ),
                required = listOf("title")
            )
        )
        arr.add(
            fnTool(
                name = "web_search",
                description = "全网关键词搜索（必应/搜狗/DDG），自动过滤失效/反爬黑名单域名并返回站点规则匹配等级。",
                props = mapOf(
                    "query" to prop("string", "搜索关键词"),
                    "max_results" to prop("integer", "返回条数，默认 10，最大 15")
                ),
                required = listOf("query")
            )
        )
        arr.add(
            fnTool(
                name = "fetch_webpage",
                description = "抓取公开网页，优先套用匹配的已导入书源规则，其次内置站点规则；遇到纯前端 JS 渲染空壳页时自动启用内置 WebView 渲染兜底（遇验证码/人机校验则自动跳过并加入黑名单）。支持 via_server=true 借 VPS 拉取。",
                props = mapOf(
                    "url" to prop("string", "要抓取的 http/https 完整网址"),
                    "mode" to prop("string", "提取模式：auto（默认）、chapters（侧重目录与下载链）、text（侧重正文与分页）"),
                    "via_server" to prop("boolean", "是否通过已连接的 VPS 服务器拉取该网页（默认 false）"),
                    "use_webview" to prop("boolean", "是否强制使用手机内置 WebView 渲染 JS 后再提取（默认 false，空壳页会自动回退启用）"),
                    "force_retry" to prop("boolean", "是否忽略域名黑名单强制重试一次（默认 false）")
                ),
                required = listOf("url")
            )
        )
        arr.add(
            fnTool(
                name = "crawl_novel_to_local",
                description = "按自定义书源规则或内置站点规则批量爬取章节正文入手机本地书架（支持自动拼接同章分页、JS 页面自动 WebView 渲染兜底、连续失败快速止损），长篇可传 append_to_book_id 分批续抓。",
                props = mapOf(
                    "title" to prop("string", "书名"),
                    "author" to prop("string", "作者（可选，默认自动识别或佚名）"),
                    "toc_url" to prop("string", "目录页 URL（若已提供 chapter_urls 可省略）"),
                    "chapter_urls" to propArray("string", "可选：显式指定要抓取的章节 URL 列表"),
                    "start_chapter" to prop("integer", "从目录第几章开始抓（0 为第一章，默认 0）"),
                    "max_chapters" to prop("integer", "本次最多抓取章数（默认 30，上限 300）"),
                    "append_to_book_id" to prop("string", "可选：追加到已有本地 bookId 末尾"),
                    "via_server" to prop("boolean", "可选：借 VPS 拉取网页（默认 false）"),
                    "category" to prop("string", "分类标签，默认 '猫娘爬书'")
                ),
                required = listOf("title")
            )
        )
        arr.add(
            fnTool(
                name = "download_url_to_local",
                description = "在手机端直接下载公开网站的 .txt / .epub / .zip 小说文件并自动分章导入本地书架。",
                props = mapOf(
                    "url" to prop("string", "TXT/EPUB/ZIP 文件直链 URL"),
                    "title" to prop("string", "可选：自定义书名"),
                    "author" to prop("string", "可选：作者"),
                    "category" to prop("string", "可选：分类，默认 'AI 下载'")
                ),
                required = listOf("url")
            )
        )
        arr.add(
            fnTool(
                name = "list_local_books",
                description = "查看或筛选手机本地书架中的书籍：支持关键词 query、多标签筛选 tags（AND/OR）、分类 category、最低评分 min_rating，并返回书架全部可用标签 availableTags。",
                props = mapOf(
                    "query" to prop("string", "可选：按书名/作者/简介关键词筛选"),
                    "tags" to propArray("string", "可选：按多标签筛选，例如 ['玄幻', '完本']"),
                    "tag_match_mode" to prop("string", "可选：多标签匹配模式，all（默认，需同时命中全部标签）| any（命中任一标签即可）"),
                    "category" to prop("string", "可选：按分类筛选"),
                    "min_rating" to prop("number", "可选：最低 AI 评分过滤（0~10）")
                )
            )
        )
        arr.add(
            fnTool(
                name = "delete_local_book",
                description = "从本地书架删除指定 bookId 的书籍（危险操作，若用户未明确指定应先确认）。",
                props = mapOf(
                    "book_id" to prop("string", "要删除的书籍 ID")
                ),
                required = listOf("book_id")
            )
        )
        arr.add(
            fnTool(
                name = "update_book_metadata_and_review",
                description = "为本地（及已同步云端）的书籍写入 AI 标签、一句话简评、排雷提醒与推荐评分（0-10）。",
                props = mapOf(
                    "book_id" to prop("string", "书籍 ID"),
                    "tags" to propArray("string", "3-5 个简短标签，如 ['玄幻','完本','高口碑']"),
                    "summary" to prop("string", "简评摘要"),
                    "warnings" to prop("string", "排雷或注意事项，可为空"),
                    "rating" to prop("number", "评分 0~10")
                ),
                required = listOf("book_id")
            )
        )
        arr.add(
            fnTool(
                name = "upload_local_book_to_server",
                description = "将手机本地书架中的整本书（含全部章节正文）上传到已连接的 VPS 服务器并自动备份至 Google Drive。",
                props = mapOf(
                    "book_id" to prop("string", "本地书架中的书籍 ID"),
                    "category" to prop("string", "可选：上传后的分类，默认 '手机上传'")
                ),
                required = listOf("book_id")
            )
        )
        arr.add(
            fnTool(
                name = "server_download_book",
                description = "向 VPS 服务器下发受限下载命令：让服务器直接下载公开网站的 TXT/EPUB/ZIP 直链到服务器书库、自动备份到 Google Drive 并同步回手机书架。",
                props = mapOf(
                    "url" to prop("string", "TXT/EPUB/ZIP 直链 URL"),
                    "title" to prop("string", "可选：书名"),
                    "author" to prop("string", "可选：作者"),
                    "category" to prop("string", "可选：分类，默认 'AI 下载'"),
                    "tags" to propArray("string", "可选：AI 标签")
                ),
                required = listOf("url")
            )
        )
        arr.add(
            fnTool(
                name = "server_list_books",
                description = "查询或筛选已连接的 VPS 服务器书库目录：支持关键词 query、多标签 tags（AND/OR）、分类 category 与最低评分 min_rating，并返回书库可用标签 availableTags。",
                props = mapOf(
                    "query" to prop("string", "可选：按书名/作者关键词过滤"),
                    "tags" to propArray("string", "可选：按多标签筛选，例如 ['科幻', '高口碑']"),
                    "tag_match_mode" to prop("string", "可选：all（默认）| any"),
                    "category" to prop("string", "可选：按分类过滤"),
                    "min_rating" to prop("number", "可选：最低评分过滤")
                )
            )
        )
        arr.add(
            fnTool(
                name = "server_manage_book",
                description = "管理 VPS 服务器书库目录中的书籍：支持重命名（rename）、更新分类/简介/标签（update_meta）或删除（delete），操作后自动同步手机书架。",
                props = mapOf(
                    "action" to prop("string", "操作类型：rename | update_meta | delete"),
                    "book_id" to prop("string", "服务器上的书籍 ID"),
                    "title" to prop("string", "新书名（rename/update_meta 可选）"),
                    "author" to prop("string", "新作者（rename/update_meta 可选）"),
                    "category" to prop("string", "新分类（update_meta 可选）"),
                    "description" to prop("string", "新简介（update_meta 可选）"),
                    "tags" to propArray("string", "新标签列表（update_meta 可选）")
                ),
                required = listOf("action", "book_id")
            )
        )
        arr.add(
            fnTool(
                name = "server_queue_tts_audio",
                description = "为服务器书库中的书籍派发 Colab 后台甜美少女音有声书压制任务（无人值守，完成后自动回传云盘并同步）。",
                props = mapOf(
                    "book_id" to prop("string", "服务器上的书籍 ID"),
                    "chapter_start" to prop("integer", "起始章节索引（0 表示第 1 章）"),
                    "chapter_end" to prop("integer", "结束章节索引（含）"),
                    "engine_preference" to prop("string", "加速档位：auto（默认推荐）| t4_1x | t4_2x | t4_vllm | l4_4x")
                ),
                required = listOf("book_id")
            )
        )
        return arr
    }

    suspend fun executeTool(
        toolName: String,
        argumentsJson: String,
        onStatusUpdate: (String) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val args = runCatching {
                JsonParser.parseString(argumentsJson.ifBlank { "{}" }).asJsonObject
            }.getOrElse { JsonObject() }

            when (toolName) {
                "discover_books_by_tags" -> execDiscoverBooksByTags(args, onStatusUpdate)
                "search_book_sources" -> execSearchBookSources(args, onStatusUpdate)
                "web_search" -> execWebSearch(args, onStatusUpdate)
                "search_novel_sources" -> execSearchNovelSources(args, onStatusUpdate)
                "fetch_webpage" -> execFetchWebpage(args, onStatusUpdate)
                "crawl_novel_to_local" -> execCrawlNovelToLocal(args, onStatusUpdate)
                "download_url_to_local" -> execDownloadUrlToLocal(args, onStatusUpdate)
                "list_local_books" -> execListLocalBooks(args)
                "delete_local_book" -> execDeleteLocalBook(args)
                "update_book_metadata_and_review" -> execUpdateBookReview(args)
                "upload_local_book_to_server" -> execUploadLocalBookToServer(args, onStatusUpdate)
                "server_download_book" -> execServerDownloadBook(args, onStatusUpdate)
                "server_list_books" -> execServerListBooks(args)
                "server_manage_book" -> execServerManageBook(args, onStatusUpdate)
                "server_queue_tts_audio" -> execServerQueueTtsAudio(args)
                else -> error("未知工具：$toolName")
            }
        }
    }

    // ==================== 0A. Discover New Books by Multi-Tags (Imported Sources + Web Booklists) ====================
    private suspend fun execDiscoverBooksByTags(args: JsonObject, onStatus: (String) -> Unit): String {
        val rawTags = args.stringList("tags")
        require(rawTags.isNotEmpty()) { "请至少提供一个标签 tags，例如 ['无限流', '悬疑']" }
        val status = args.str("status").lowercase(Locale.US).ifBlank { "any" }
        val excludeTags = args.stringList("exclude_tags")
        val maxResults = args.int("max_results", 10).coerceIn(3, 18)

        val statusKeyword = when (status) {
            "completed", "完本", "完结" -> "完本"
            "ongoing", "连载" -> "连载"
            else -> ""
        }
        val effectiveTags = (rawTags + listOfNotNull(statusKeyword.takeIf { it.isNotBlank() })).distinct()

        // Step 1: Query matching exploreUrl categories from enabled custom Legado book sources
        val sourceHits = mutableListOf<Map<String, Any>>()
        val enabledSources = bookSourceStore.getEnabledSources()
        if (enabledSources.isNotEmpty()) {
            onStatus("正在检索已导入书源的分类发现页（${effectiveTags.joinToString("/")}）...")
            val explored = queryBookSourcesByTags(enabledSources, effectiveTags, limitPerSource = 8)
            for (item in explored) {
                val combined = "${item.title} ${item.kind} ${item.intro}".lowercase(Locale.US)
                if (excludeTags.any { ex -> combined.contains(ex.lowercase(Locale.US)) }) continue
                sourceHits.add(
                    mapOf(
                        "title" to item.title,
                        "author" to item.author,
                        "kind" to item.kind,
                        "intro" to item.intro,
                        "bookUrl" to item.bookUrl,
                        "sourceName" to item.sourceName,
                        "sourceType" to "imported_book_source",
                        "verifiedCrawlable" to true
                    )
                )
            }
        }

        // Step 2: Run targeted multi-tag web discovery queries (booklists, rankings, genre hubs)
        val tagQueryBase = effectiveTags.joinToString(" ")
        val queries = listOf(
            "$tagQueryBase 小说 推荐 书单",
            "$tagQueryBase 高分 小说 排行 必看",
            "$tagQueryBase 小说 笔趣阁 OR 全本小说网"
        )
        val webRawHits = mutableListOf<Map<String, String>>()
        val seenUrls = mutableSetOf<String>()
        for ((idx, q) in queries.withIndex()) {
            onStatus("正在按标签全网搜书单 (${idx + 1}/${queries.size})：$q")
            val hits = runMultiEngineSearch(q, 8)
            for (h in hits) {
                val u = h["url"].orEmpty()
                if (u.isNotBlank() && seenUrls.add(u)) {
                    webRawHits.add(h)
                }
            }
        }

        val discoveredFromWeb = extractBookTitlesFromSearchResults(
            results = webRawHits,
            requestedTags = effectiveTags,
            excludeTags = excludeTags,
            limit = maxResults
        )

        return gson.toJson(
            mapOf(
                "ok" to true,
                "tags" to rawTags,
                "status" to status,
                "excludeTags" to excludeTags,
                "importedSourceCount" to enabledSources.size,
                "fromBookSourcesCount" to sourceHits.size,
                "fromBookSources" to sourceHits.take(maxResults),
                "webDiscoveredCount" to discoveredFromWeb.size,
                "webDiscoveredBooks" to discoveredFromWeb,
                "hint" to when {
                    sourceHits.isNotEmpty() ->
                        "已从导入的自定义书源分类页直接发现 ${sourceHits.size} 本可抓书籍，并从全网书单提取 ${discoveredFromWeb.size} 本推荐书。可直接向用户推荐清单，用户选定后对书源书可直接 fetch_webpage/crawl_novel_to_local，对书单书可调用 search_novel_sources 并发探活找源。"
                    discoveredFromWeb.isNotEmpty() ->
                        "已按标签提取 ${discoveredFromWeb.size} 本候选书单（当前未导入自定义书源）。请整理清晰书单给用户挑选，选定某本书后再调用 search_novel_sources 并发探活获取可用书源。"
                    else ->
                        "当前标签组合较冷门，建议减少 1-2 个限定标签再搜，或在设置中导入自定义书源获得精准分类发现。"
                }
            )
        )
    }

    // ==================== 0B. Search Imported Custom Legado Book Sources ====================
    private suspend fun execSearchBookSources(args: JsonObject, onStatus: (String) -> Unit): String {
        val query = args.str("query")
        val tags = args.stringList("tags")
        val sourceNameFilter = args.str("source_name")
        val maxResults = args.int("max_results", 15).coerceIn(1, 30)

        val enabled = bookSourceStore.getEnabledSources().filter { src ->
            sourceNameFilter.isBlank() || src.bookSourceName.contains(sourceNameFilter, ignoreCase = true)
        }
        if (enabled.isEmpty()) {
            return gson.toJson(
                mapOf(
                    "ok" to false,
                    "error" to "当前尚未导入或启用任何自定义书源。可提示用户在「Agent 设置 → 自定义书源管理」中粘贴 Legado 书源 JSON 或导入书源链接。",
                    "importedSourceCount" to 0
                )
            )
        }

        val items = mutableListOf<BookSourceSearchItem>()
        if (query.isNotBlank()) {
            onStatus("正在并发检索 ${enabled.size} 个自定义书源：「$query」...")
            items.addAll(queryBookSourcesByKeyword(enabled, query, limitPerSource = 6))
        }
        if (tags.isNotEmpty()) {
            onStatus("正在按标签浏览自定义书源分类页：${tags.joinToString("/")}...")
            items.addAll(queryBookSourcesByTags(enabled, tags, limitPerSource = 8))
        }
        if (query.isBlank() && tags.isEmpty()) {
            // Return summary of available sources and their explore categories/tags
            val summary = enabled.map { src ->
                mapOf(
                    "name" to src.bookSourceName,
                    "url" to src.bookSourceUrl,
                    "group" to src.bookSourceGroup.orEmpty(),
                    "hasSearch" to !src.searchUrl.isNullOrBlank(),
                    "exploreTags" to LegadoRuleEngine.parseExploreCategories(src).map { it.title }.take(20)
                )
            }
            return gson.toJson(mapOf("ok" to true, "enabledCount" to enabled.size, "sources" to summary))
        }

        val deduped = items.distinctBy { it.bookUrl }.take(maxResults)
        return gson.toJson(
            mapOf(
                "ok" to true,
                "enabledSourcesChecked" to enabled.size,
                "count" to deduped.size,
                "results" to deduped.map {
                    mapOf(
                        "title" to it.title,
                        "author" to it.author,
                        "bookUrl" to it.bookUrl,
                        "kind" to it.kind,
                        "intro" to it.intro,
                        "lastChapter" to it.lastChapter,
                        "sourceName" to it.sourceName,
                        "sourceUrl" to it.sourceUrl
                    )
                }
            )
        )
    }

    private suspend fun queryBookSourcesByKeyword(
        sources: List<LegadoBookSource>,
        keyword: String,
        limitPerSource: Int
    ): List<BookSourceSearchItem> = coroutineScope {
        val sem = Semaphore(5)
        sources
            .filter { !it.searchUrl.isNullOrBlank() && !domainHealthStore.isBlocked(it.bookSourceUrl) }
            .take(12)
            .map { src ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching {
                            val reqSpec = LegadoRuleEngine.buildSearchRequest(src, keyword) ?: return@withPermit emptyList()
                            val fetched = executeCustomSearchRequest(reqSpec, probeClient)
                            if (fetched.statusCode !in 200..299 || WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)) {
                                domainHealthStore.recordFailure(
                                    src.bookSourceUrl,
                                    if (fetched.statusCode !in 200..299) "HTTP ${fetched.statusCode}" else "验证码拦截",
                                    isHardBlock = fetched.statusCode in listOf(403, 429) || WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)
                                )
                                return@withPermit emptyList()
                            }
                            val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                            val found = LegadoRuleEngine.extractSearchItems(doc, fetched.finalUrl, src, src.ruleSearch, limitPerSource)
                            if (found.isNotEmpty()) domainHealthStore.recordSuccess(src.bookSourceUrl)
                            found
                        }.getOrDefault(emptyList())
                    }
                }
            }
            .awaitAll()
            .flatten()
    }

    private suspend fun queryBookSourcesByTags(
        sources: List<LegadoBookSource>,
        tags: List<String>,
        limitPerSource: Int
    ): List<BookSourceSearchItem> = coroutineScope {
        val sem = Semaphore(5)
        val lowerTags = tags.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
        val targets = sources
            .filter { it.enabledExplore && !it.exploreUrl.isNullOrBlank() && !domainHealthStore.isBlocked(it.bookSourceUrl) }
            .flatMap { src ->
                val cats = LegadoRuleEngine.parseExploreCategories(src)
                cats.filter { cat ->
                    val ct = cat.title.lowercase(Locale.US)
                    lowerTags.any { t -> ct.contains(t) || t.contains(ct) }
                }.take(2).map { cat -> src to cat }
            }
            .take(10)

        targets.map { (src, cat) ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    runCatching {
                        val fetched = fetchTextAutoCharset(cat.url, client = probeClient, customHeaders = LegadoRuleEngine.parseHeadersJson(src.header))
                        if (fetched.statusCode !in 200..299 || WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)) {
                            return@withPermit emptyList()
                        }
                        val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                        val rule = src.ruleExplore ?: src.ruleSearch
                        val found = LegadoRuleEngine.extractSearchItems(doc, fetched.finalUrl, src, rule, limitPerSource)
                        if (found.isNotEmpty()) domainHealthStore.recordSuccess(src.bookSourceUrl)
                        found
                    }.getOrDefault(emptyList())
                }
            }
        }.awaitAll().flatten()
    }

    // ==================== 1. Web Search (Bing CN + Sogou + DuckDuckGo, Blocklist-Aware) ====================
    private fun execWebSearch(args: JsonObject, onStatus: (String) -> Unit): String {
        val query = args.str("query")
        require(query.isNotBlank()) { "搜索关键词 query 不能为空" }
        val maxResults = args.int("max_results", 10).coerceIn(1, 15)
        onStatus("正在全网搜索「$query」...")

        val raw = runMultiEngineSearch(query, maxResults + 4)
        var skippedBlocked = 0
        val enriched = mutableListOf<Map<String, Any>>()
        for (item in raw) {
            val url = item["url"].orEmpty()
            if (domainHealthStore.isBlocked(url)) {
                skippedBlocked++
                continue
            }
            val title = item["title"].orEmpty()
            val snippet = item["snippet"].orEmpty()
            val (tier, score) = NovelSiteRules.classifySourceUrl(url, title, snippet)
            val rule = NovelSiteRules.matchRule(url)
            val healthBonus = if (domainHealthStore.hasRecentSuccess(url)) 25 else 0
            enriched.add(
                mapOf(
                    "title" to title,
                    "url" to url,
                    "snippet" to snippet,
                    "sourceTier" to tier,
                    "matchedRule" to rule.name,
                    "isProtectedOfficial" to rule.isProtectedPlatform,
                    "score" to (score + healthBonus)
                )
            )
            if (enriched.size >= maxResults) break
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "query" to query,
                "count" to enriched.size,
                "skippedBlockedHostsCount" to skippedBlocked,
                "results" to enriched
            )
        )
    }

    // ==================== 1B. Aggregated Mirror Switcher + Concurrent Live Pre-Probing ====================
    private suspend fun execSearchNovelSources(args: JsonObject, onStatus: (String) -> Unit): String {
        val rawTitle = args.str("title")
        require(rawTitle.isNotBlank()) { "请提供书名 title" }
        val cleanTitle = NovelSiteRules.cleanBookTitle(rawTitle).ifBlank { rawTitle }
        val author = args.str("author")
        val preferTxt = args.bool("prefer_txt", true)
        val probeLive = args.bool("probe_live", true)
        val excludeHosts = args.stringList("exclude_hosts").map { it.lowercase(Locale.US) }
        val maxResults = args.int("max_results", 12).coerceIn(3, 20)

        val verifiedSources = mutableListOf<Map<String, Any>>()
        val seenUrls = mutableSetOf<String>()

        // Step 1: Search user-imported Legado book sources FIRST (highest accuracy, zero blind guessing)
        val enabledSources = bookSourceStore.getEnabledSources()
        if (enabledSources.isNotEmpty()) {
            onStatus("正在优先检索 ${enabledSources.size} 个自定义书源：「$cleanTitle」...")
            val sourceHits = queryBookSourcesByKeyword(enabledSources, cleanTitle, limitPerSource = 4)
            for (hit in sourceHits) {
                if (!seenUrls.add(hit.bookUrl)) continue
                val host = domainHealthStore.normalizeHost(hit.bookUrl)
                if (excludeHosts.any { ex -> host.contains(ex) }) continue
                verifiedSources.add(
                    mapOf(
                        "title" to hit.title,
                        "author" to hit.author,
                        "url" to hit.bookUrl,
                        "host" to host,
                        "snippet" to hit.intro.ifBlank { hit.lastChapter },
                        "sourceTier" to "imported_book_source",
                        "matchedRule" to "书源：${hit.sourceName}",
                        "isProtectedOfficial" to false,
                        "verifiedLive" to true,
                        "crawlablePriority" to 200
                    )
                )
            }
        }

        // Step 2: Multi-engine web search, filtering out protected official platforms & blacklisted dead domains
        val baseTerm = if (author.isNotBlank() && author != "佚名") "$cleanTitle $author" else cleanTitle
        val queries = buildList {
            add("$baseTerm 笔趣阁 最新章节 目录")
            add("$baseTerm 全文阅读 无弹窗 69书吧 OR 顶点 OR 飘天")
            if (preferTxt) add("$baseTerm txt 全本免费下载")
            add("$cleanTitle 在线阅读 免费 全本小说网")
        }

        val webCandidates = mutableListOf<Map<String, Any>>()
        var skippedBlockedHosts = 0

        for ((idx, q) in queries.withIndex()) {
            onStatus("正在跨站搜索候选书源 (${idx + 1}/${queries.size})：$q")
            val hits = runMultiEngineSearch(q, 8)
            for (hit in hits) {
                val url = hit["url"].orEmpty()
                val title = hit["title"].orEmpty()
                val snippet = hit["snippet"].orEmpty()
                if (!seenUrls.add(url)) continue

                val host = domainHealthStore.normalizeHost(url)
                if (excludeHosts.any { ex -> host.contains(ex) }) continue
                if (domainHealthStore.isBlocked(url)) {
                    skippedBlockedHosts++
                    continue
                }

                val (tier, baseScore) = NovelSiteRules.classifySourceUrl(url, title, snippet)
                val rule = NovelSiteRules.matchRule(url)
                val titleBonus = if (title.contains(cleanTitle, ignoreCase = true)) 15 else 0
                val authorBonus = if (author.isNotBlank() && (title.contains(author) || snippet.contains(author))) 8 else 0
                val healthBonus = if (domainHealthStore.hasRecentSuccess(url)) 25 else 0
                val finalScore = baseScore + titleBonus + authorBonus + healthBonus

                webCandidates.add(
                    mapOf(
                        "title" to title,
                        "url" to url,
                        "host" to host,
                        "snippet" to snippet,
                        "sourceTier" to tier,
                        "matchedRule" to rule.name,
                        "isProtectedOfficial" to rule.isProtectedPlatform,
                        "verifiedLive" to false,
                        "crawlablePriority" to finalScore
                    )
                )
            }
            if (webCandidates.count { it["isProtectedOfficial"] == false } >= maxResults) break
        }

        val rankedWeb = webCandidates.sortedWith(
            compareBy<Map<String, Any>> { it["isProtectedOfficial"] == true }
                .thenByDescending { (it["crawlablePriority"] as? Int) ?: 0 }
        )

        // Step 3: Concurrent live pre-probing of top non-protected web candidates so AI doesn't loop blindly!
        val probedLive = mutableListOf<Map<String, Any>>()
        val probeFailedSummary = mutableListOf<String>()
        val unprobedTail = mutableListOf<Map<String, Any>>()

        if (probeLive && rankedWeb.isNotEmpty()) {
            val toProbe = rankedWeb.filter { it["isProtectedOfficial"] == false }.take(6)
            val probedUrls = toProbe.map { it["url"].toString() }.toSet()
            unprobedTail.addAll(rankedWeb.filter { it["url"].toString() !in probedUrls })

            if (toProbe.isNotEmpty()) {
                onStatus("正在并发预检 ${toProbe.size} 个候选站点是否可正常访问与解析目录...")
                val probeResults = probeCandidatesConcurrently(toProbe)
                for ((cand, probe) in probeResults) {
                    if (probe.reachable && !probe.blocked && (probe.chaptersCount >= 3 || probe.downloadLinksCount > 0 || probe.textLength >= 300)) {
                        domainHealthStore.recordSuccess(probe.finalUrl)
                        probedLive.add(
                            cand + mapOf(
                                "url" to probe.finalUrl,
                                "verifiedLive" to true,
                                "chaptersCount" to probe.chaptersCount,
                                "downloadLinksCount" to probe.downloadLinksCount,
                                "sampleTextLength" to probe.textLength,
                                "crawlablePriority" to (((cand["crawlablePriority"] as? Int) ?: 0) + 80 + probe.chaptersCount.coerceAtMost(50))
                            )
                        )
                    } else {
                        val reason = probe.reason.ifBlank { "无有效目录/正文" }
                        domainHealthStore.recordFailure(
                            cand["url"].toString(),
                            reason = reason,
                            isHardBlock = probe.hardBlock
                        )
                        probeFailedSummary.add("${cand["host"]}: $reason")
                    }
                }
            }
        } else {
            unprobedTail.addAll(rankedWeb)
        }

        val combined = (verifiedSources + probedLive.sortedByDescending { (it["crawlablePriority"] as? Int) ?: 0 } + unprobedTail)
            .take(maxResults)
        val liveCount = combined.count { it["verifiedLive"] == true }

        val hint = when {
            liveCount > 0 ->
                "并发预检已完成！已筛选出 $liveCount 个已验证可访问（verifiedLive=true）的活站/自定义书源，请直接选用排名第一的 verifiedLive 链接调用 crawl_novel_to_local 或 fetch_webpage，无需再去试失败站点！"
            else ->
                "并发预检未找到可直接抓取的免拦截活站（已自动屏蔽 ${probeFailedSummary.size} 个失败/反爬域名，避免死循环）。【止损建议】请直接向主人汇报本次结果，不要再连续盲试未知网站；建议主人：1) 在「Agent 设置 → 自定义书源管理」导入可用 Legado 书源，或 2) 换关键词/书名或直接提供网页/TXT 链接。"
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "bookTitle" to cleanTitle,
                "author" to author,
                "count" to combined.size,
                "verifiedLiveCount" to liveCount,
                "crawlableMirrorCount" to combined.count { it["isProtectedOfficial"] == false },
                "skippedBlacklistedHostsCount" to skippedBlockedHosts,
                "probedFailedHosts" to probeFailedSummary.take(6),
                "stopLossTriggered" to (liveCount == 0),
                "hint" to hint,
                "sources" to combined
            )
        )
    }

    private data class CandidateProbeOutcome(
        val reachable: Boolean,
        val blocked: Boolean,
        val hardBlock: Boolean,
        val finalUrl: String,
        val chaptersCount: Int = 0,
        val downloadLinksCount: Int = 0,
        val textLength: Int = 0,
        val reason: String = ""
    )

    private suspend fun probeCandidatesConcurrently(
        candidates: List<Map<String, Any>>
    ): List<Pair<Map<String, Any>, CandidateProbeOutcome>> = coroutineScope {
        val sem = Semaphore(4)
        candidates.map { cand ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val url = cand["url"].toString()
                    val outcome = runCatching {
                        val lowerUrl = url.lowercase(Locale.US)
                        if (lowerUrl.endsWith(".txt") || lowerUrl.endsWith(".epub") || lowerUrl.endsWith(".zip")) {
                            val req = Request.Builder()
                                .url(url)
                                .header("User-Agent", DESKTOP_CHROME_UA)
                                .head()
                                .build()
                            probeClient.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    return@runCatching CandidateProbeOutcome(
                                        reachable = true,
                                        blocked = false,
                                        hardBlock = false,
                                        finalUrl = resp.request.url.toString(),
                                        downloadLinksCount = 1
                                    )
                                } else {
                                    return@runCatching CandidateProbeOutcome(
                                        reachable = false,
                                        blocked = true,
                                        hardBlock = resp.code in listOf(403, 404, 429),
                                        finalUrl = url,
                                        reason = "HTTP ${resp.code}"
                                    )
                                }
                            }
                        }

                        val fetched = fetchTextAutoCharset(url, client = probeClient)
                        if (fetched.statusCode !in 200..299) {
                            return@runCatching CandidateProbeOutcome(
                                reachable = false,
                                blocked = true,
                                hardBlock = fetched.statusCode in listOf(403, 429, 451),
                                finalUrl = fetched.finalUrl,
                                reason = "HTTP ${fetched.statusCode}"
                            )
                        }
                        if (WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)) {
                            return@runCatching CandidateProbeOutcome(
                                reachable = false,
                                blocked = true,
                                hardBlock = true,
                                finalUrl = fetched.finalUrl,
                                reason = "验证码/Cloudflare人机校验"
                            )
                        }
                        val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                        val rule = NovelSiteRules.matchRule(fetched.finalUrl)
                        val customSource = bookSourceStore.findMatchingSource(fetched.finalUrl)
                        val catalog = customSource?.let { LegadoRuleEngine.extractCatalogWithSource(doc, fetched.finalUrl, it) }
                            ?: NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
                        val chapter = customSource?.let { LegadoRuleEngine.extractChapterWithSource(doc, fetched.finalUrl, it) }
                            ?: NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)
                        val block = NovelSiteRules.analyzeBlockOrProtection(
                            url = fetched.finalUrl,
                            doc = doc,
                            extractedText = chapter.text,
                            httpStatus = fetched.statusCode
                        )
                        if (block.blocked) {
                            return@runCatching CandidateProbeOutcome(
                                reachable = false,
                                blocked = true,
                                hardBlock = true,
                                finalUrl = fetched.finalUrl,
                                reason = block.reason.ifBlank { "反爬/VIP拦截" }
                            )
                        }
                        CandidateProbeOutcome(
                            reachable = true,
                            blocked = false,
                            hardBlock = false,
                            finalUrl = fetched.finalUrl,
                            chaptersCount = catalog.chapters.size,
                            downloadLinksCount = catalog.downloadLinks.size,
                            textLength = chapter.text.length,
                            reason = if (catalog.chapters.size < 3 && catalog.downloadLinks.isEmpty() && chapter.text.length < 300) {
                                "未检测到有效目录或正文"
                            } else ""
                        )
                    }.getOrElse { err ->
                        CandidateProbeOutcome(
                            reachable = false,
                            blocked = true,
                            hardBlock = false,
                            finalUrl = url,
                            reason = err.message?.take(60) ?: "连接超时"
                        )
                    }
                    cand to outcome
                }
            }
        }.awaitAll()
    }

    private fun runMultiEngineSearch(query: String, maxResults: Int): List<Map<String, String>> {
        val results = mutableListOf<Map<String, String>>()
        val seenUrls = mutableSetOf<String>()

        // 1. Bing CN HTML
        runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://cn.bing.com/search?q=$encoded&count=$maxResults"
            val fetched = fetchTextAutoCharset(url)
            if (fetched.statusCode in 200..299) {
                val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                for (li in doc.select("li.b_algo")) {
                    if (results.size >= maxResults) break
                    val a = li.selectFirst("h2 a") ?: continue
                    val href = a.absUrl("href").trim()
                    val title = a.text().trim()
                    val snippet = li.selectFirst(".b_caption p, p")?.text()?.trim().orEmpty()
                    if (href.startsWith("http") && title.isNotBlank() && seenUrls.add(href)) {
                        results.add(mapOf("title" to title, "url" to href, "snippet" to snippet.take(220)))
                    }
                }
            }
        }

        // 2. Sogou Web Search (great coverage for Chinese novel mirrors / Biquge / TXT hubs)
        if (results.size < maxResults / 2 + 2) {
            runCatching {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = "https://www.sogou.com/web?query=$encoded"
                val fetched = fetchTextAutoCharset(url)
                if (fetched.statusCode in 200..299) {
                    val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                    for (div in doc.select(".vrwrap, .rb")) {
                        if (results.size >= maxResults) break
                        val a = div.selectFirst("h3 a, .vr-title a") ?: continue
                        val rawHref = a.absUrl("href").trim()
                        val dataUrl = a.attr("data-url").trim().ifBlank { rawHref }
                        val title = a.text().trim()
                        val snippet = div.selectFirst(".star-wiki, .space-txt, .str_info, p")?.text()?.trim().orEmpty()
                        if (dataUrl.startsWith("http") && !dataUrl.contains("sogou.com/link") && title.isNotBlank() && seenUrls.add(dataUrl)) {
                            results.add(mapOf("title" to title, "url" to dataUrl, "snippet" to snippet.take(220)))
                        }
                    }
                }
            }
        }

        // 3. DuckDuckGo HTML fallback
        if (results.size < 4) {
            runCatching {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = "https://html.duckduckgo.com/html/?q=$encoded"
                val fetched = fetchTextAutoCharset(url)
                if (fetched.statusCode in 200..299) {
                    val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                    for (div in doc.select(".result")) {
                        if (results.size >= maxResults) break
                        val a = div.selectFirst("a.result__a") ?: continue
                        val rawHref = a.attr("href").trim()
                        val href = extractDdgRealUrl(rawHref)
                        val title = a.text().trim()
                        val snippet = div.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
                        if (href.startsWith("http") && title.isNotBlank() && seenUrls.add(href)) {
                            results.add(mapOf("title" to title, "url" to href, "snippet" to snippet.take(220)))
                        }
                    }
                }
            }
        }

        return results
    }

    private fun extractDdgRealUrl(rawHref: String): String {
        if (rawHref.contains("uddg=")) {
            val encoded = rawHref.substringAfter("uddg=").substringBefore("&")
            return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(rawHref)
        }
        return if (rawHref.startsWith("//")) "https:$rawHref" else rawHref
    }

    // ==================== 2. Fetch Webpage (Custom Book Source + Site Rules + WebView JS Fallback) ====================
    private suspend fun execFetchWebpage(args: JsonObject, onStatus: (String) -> Unit): String {
        val url = args.str("url")
        require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https 网址" }
        val mode = args.str("mode").lowercase(Locale.US).ifBlank { "auto" }
        val viaServer = args.bool("via_server", false)
        val forceWebView = args.bool("use_webview", false)
        val forceRetry = args.bool("force_retry", false)

        if (!forceRetry && !viaServer && domainHealthStore.isBlocked(url)) {
            val cachedReason = domainHealthStore.getBlockedReason(url).orEmpty().ifBlank { "近期已拦截或失效" }
            return gson.toJson(
                mapOf(
                    "ok" to false,
                    "blocked" to true,
                    "skippedByBlacklist" to true,
                    "finalUrl" to url,
                    "blockReason" to "该域名位于自动屏蔽黑名单（$cachedReason），已跳过避免试错",
                    "recommendedAction" to "switch_source_search_mirror"
                )
            )
        }

        if (viaServer) {
            onStatus("正在借用 VPS 服务器抓取网页...")
            val prefs = repository.preferences.preferencesFlow.first()
            require(prefs.isCloudApproved) { "VPS 服务器尚未审批连接，请将 via_server 设为 false 或先在 MewCP 绑定服务器" }
            val res = repository.mcpClient.agentServerDownload(
                baseUrl = prefs.mcpServerUrl,
                deviceId = prefs.deviceId,
                deviceToken = prefs.deviceToken,
                payload = mapOf(
                    "url" to url,
                    "mode" to "fetch_web",
                    "maxTextChars" to if (mode == "text") 10000 else 5000,
                    "maxLinks" to if (mode == "chapters") 150 else 60
                )
            ).getOrThrow()
            return gson.toJson(res)
        }

        val customSource = bookSourceStore.findMatchingSource(url)
        val rule = NovelSiteRules.matchRule(url)
        val customHeaders = customSource?.let { LegadoRuleEngine.parseHeadersJson(it.header) } ?: emptyMap()
        onStatus("正在按「${customSource?.bookSourceName ?: rule.name}」解析网页...")

        var fetched = if (forceWebView) {
            onStatus("正在使用手机内置 WebView 渲染动态页面...")
            val wv = webViewFetcher.fetchRenderedHtml(url)
            if (wv.isCaptchaOrBotGate) {
                domainHealthStore.recordFailure(url, "验证码/人机校验", isHardBlock = true)
                return gson.toJson(
                    mapOf(
                        "ok" to false,
                        "blocked" to true,
                        "usedWebView" to true,
                        "finalUrl" to wv.finalUrl,
                        "blockReason" to wv.errorMessage,
                        "recommendedAction" to "switch_source_search_mirror"
                    )
                )
            }
            HttpFetchResult(
                text = wv.html,
                finalUrl = wv.finalUrl,
                statusCode = if (wv.html.isNotBlank()) 200 else 502,
                usedWebView = true
            )
        } else {
            fetchTextAutoCharset(url, customHeaders = customHeaders)
        }

        var doc = Jsoup.parse(fetched.text, fetched.finalUrl)
        var catalog = customSource?.let { LegadoRuleEngine.extractCatalogWithSource(doc, fetched.finalUrl, it) }
            ?: NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
        var chapter = customSource?.let { LegadoRuleEngine.extractChapterWithSource(doc, fetched.finalUrl, it) }
            ?: NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)
        var block = NovelSiteRules.analyzeBlockOrProtection(
            url = fetched.finalUrl,
            doc = doc,
            extractedText = chapter.text,
            httpStatus = fetched.statusCode
        )

        // Automatic headless WebView JS-rendering fallback for non-CAPTCHA JS shell pages
        if (!forceWebView && WebViewPageFetcher.shouldTryWebViewFallback(
                httpStatus = fetched.statusCode,
                html = fetched.text,
                extractedTextLen = chapter.text.length,
                chaptersCount = catalog.chapters.size,
                isBlocked = block.blocked
            )
        ) {
            onStatus("检测到前端 JS 动态渲染页面，自动启用内置 WebView 渲染兜底...")
            val wv = webViewFetcher.fetchRenderedHtml(fetched.finalUrl)
            if (wv.isCaptchaOrBotGate) {
                domainHealthStore.recordFailure(fetched.finalUrl, "验证码/人机校验", isHardBlock = true)
                block = block.copy(
                    blocked = true,
                    reason = wv.errorMessage,
                    recommendedAction = "switch_source_search_mirror"
                )
            } else if (wv.html.isNotBlank()) {
                fetched = HttpFetchResult(text = wv.html, finalUrl = wv.finalUrl, statusCode = 200, usedWebView = true)
                doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                catalog = customSource?.let { LegadoRuleEngine.extractCatalogWithSource(doc, fetched.finalUrl, it) }
                    ?: NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
                chapter = customSource?.let { LegadoRuleEngine.extractChapterWithSource(doc, fetched.finalUrl, it) }
                    ?: NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)
                block = NovelSiteRules.analyzeBlockOrProtection(
                    url = fetched.finalUrl,
                    doc = doc,
                    extractedText = chapter.text,
                    httpStatus = fetched.statusCode
                )
            }
        }

        // Update domain health / automatic blocklist memory
        if (block.blocked || fetched.statusCode !in 200..299 || WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)) {
            val hard = block.blocked || fetched.statusCode in listOf(403, 429, 451) || WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)
            domainHealthStore.recordFailure(
                fetched.finalUrl,
                reason = block.reason.ifBlank { "HTTP ${fetched.statusCode}" },
                isHardBlock = hard
            )
        } else if (catalog.chapters.isNotEmpty() || chapter.text.length >= 180 || catalog.downloadLinks.isNotEmpty()) {
            domainHealthStore.recordSuccess(fetched.finalUrl)
        }

        val pageTitle = doc.title().trim()
        val textLimit = when (mode) {
            "text" -> 9000
            "chapters" -> 1500
            else -> 4500
        }
        val linkLimit = if (mode == "chapters") 140 else 60

        val out = linkedMapOf<String, Any?>(
            "ok" to (fetched.statusCode in 200..299 && !block.blocked),
            "httpStatus" to fetched.statusCode,
            "usedWebView" to fetched.usedWebView,
            "finalUrl" to fetched.finalUrl,
            "title" to pageTitle,
            "matchedRule" to catalog.ruleName,
            "detectedBookTitle" to catalog.bookTitle,
            "detectedAuthor" to catalog.author,
            "blocked" to block.blocked,
            "blockReason" to block.reason,
            "recommendedAction" to block.recommendedAction,
            "suggestedMirrorQueries" to block.suggestedMirrorQueries,
            "textLength" to chapter.text.length,
            "textSnippet" to chapter.text.take(textLimit),
            "nextSubPageUrl" to chapter.nextSubPageUrl,
            "chaptersCount" to catalog.chapters.size,
            "reversedOrderFixed" to catalog.reversedOrderFixed,
            "nextTocPageUrl" to catalog.nextTocPageUrl,
            "downloadLinks" to catalog.downloadLinks,
            "links" to catalog.chapters.take(linkLimit)
        )
        return gson.toJson(out)
    }

    // ==================== 3. Crawl Web Novel Chapters Directly into Local Bookshelf ====================
    private suspend fun execCrawlNovelToLocal(args: JsonObject, onStatus: (String) -> Unit): String {
        val rawTitle = args.str("title").ifBlank { "未命名网络小说" }
        var author = args.str("author")
        val tocUrl = args.str("toc_url")
        val category = args.str("category").ifBlank { "猫娘爬书" }
        val startIdx = args.int("start_chapter", 0).coerceAtLeast(0)
        val maxChapters = args.int("max_chapters", 30).coerceIn(1, 300)
        val appendBookId = args.str("append_to_book_id")
        val viaServer = args.bool("via_server", false)

        val chapterPairs = mutableListOf<Pair<String, String>>() // (chapterTitle, chapterUrl)
        val explicitUrls = args.stringList("chapter_urls")
        var matchedRuleName = "显式章节列表"
        var detectedTitle = rawTitle

        if (explicitUrls.isNotEmpty()) {
            explicitUrls.forEachIndexed { i, u ->
                if (u.startsWith("http")) chapterPairs.add("第 ${i + 1} 章" to u)
            }
        } else {
            require(tocUrl.startsWith("http://") || tocUrl.startsWith("https://")) {
                "请提供目录页 toc_url 或显式 chapter_urls 列表"
            }
            val customSource = bookSourceStore.findMatchingSource(tocUrl)
            val rule = NovelSiteRules.matchRule(tocUrl)
            matchedRuleName = customSource?.let { "书源：${it.bookSourceName}" } ?: rule.name
            onStatus("正在按「$matchedRuleName」解析目录页...")

            if (viaServer) {
                val serverPage = fetchPageViaServer(tocUrl, maxTextChars = 2000, maxLinks = 400)
                val linksArr = serverPage.getAsJsonArray("links")
                if (linksArr != null) {
                    val allLinks = linksArr.mapNotNull { el ->
                        val o = el.asJsonObject
                        val t = o.get("text")?.asString?.trim().orEmpty()
                        val u = o.get("url")?.asString?.trim().orEmpty()
                        if (u.startsWith("http") && t.isNotBlank()) t to u else null
                    }
                    val chapterLike = allLinks.filter { NovelSiteRules.isLikelyChapterLink(it.first) }
                    chapterPairs.addAll(if (chapterLike.size >= 3) chapterLike else allLinks)
                }
            } else {
                val customHeaders = customSource?.let { LegadoRuleEngine.parseHeadersJson(it.header) } ?: emptyMap()
                var fetched = fetchTextAutoCharset(tocUrl, customHeaders = customHeaders)
                var doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                var catalog = customSource?.let { LegadoRuleEngine.extractCatalogWithSource(doc, fetched.finalUrl, it) }
                    ?: NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)

                // If TOC page is a JS-rendered shell, try headless WebView fallback once
                if (catalog.chapters.isEmpty() && WebViewPageFetcher.shouldTryWebViewFallback(
                        httpStatus = fetched.statusCode,
                        html = fetched.text,
                        extractedTextLen = 0,
                        chaptersCount = 0,
                        isBlocked = rule.isProtectedPlatform
                    )
                ) {
                    onStatus("目录页为 JS 动态渲染，启用内置 WebView 解析目录...")
                    val wv = webViewFetcher.fetchRenderedHtml(fetched.finalUrl)
                    if (!wv.isCaptchaOrBotGate && wv.html.isNotBlank()) {
                        fetched = HttpFetchResult(text = wv.html, finalUrl = wv.finalUrl, statusCode = 200, usedWebView = true)
                        doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                        catalog = customSource?.let { LegadoRuleEngine.extractCatalogWithSource(doc, fetched.finalUrl, it) }
                            ?: NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
                    }
                }

                if (catalog.bookTitle.isNotBlank() && rawTitle == "未命名网络小说") {
                    detectedTitle = catalog.bookTitle
                }
                if (author.isBlank() && catalog.author.isNotBlank()) {
                    author = catalog.author
                }

                if (fetched.statusCode !in 200..299 || (rule.isProtectedPlatform && catalog.chapters.isEmpty())) {
                    val block = NovelSiteRules.analyzeBlockOrProtection(
                        url = fetched.finalUrl,
                        doc = doc,
                        extractedText = doc.body()?.text().orEmpty().take(1500),
                        httpStatus = fetched.statusCode
                    )
                    domainHealthStore.recordFailure(
                        fetched.finalUrl,
                        reason = block.reason.ifBlank { "HTTP ${fetched.statusCode}" },
                        isHardBlock = true
                    )
                    return gson.toJson(
                        mapOf(
                            "ok" to false,
                            "blocked" to true,
                            "error" to block.reason.ifBlank { "目录页无法抓取 (HTTP ${fetched.statusCode})" },
                            "recommendedAction" to "switch_source_search_mirror",
                            "suggestedMirrorQueries" to NovelSiteRules.buildMirrorSearchQueries(detectedTitle, author)
                        )
                    )
                }

                for (item in catalog.chapters) {
                    val u = item["url"].orEmpty()
                    val t = item["text"].orEmpty()
                    if (u.startsWith("http") && t.isNotBlank()) {
                        chapterPairs.add(t to u)
                    }
                }
            }
        }

        if (chapterPairs.isEmpty()) {
            if (tocUrl.isNotBlank()) {
                domainHealthStore.recordFailure(tocUrl, reason = "未识别出目录链接", isHardBlock = false)
            }
            return gson.toJson(
                mapOf(
                    "ok" to false,
                    "blocked" to true,
                    "error" to "未能在目录页识别出有效章节链接（已记录失败状态，建议换用 verifiedLive 书源或导入 Legado 书源）",
                    "recommendedAction" to "switch_source_search_mirror",
                    "suggestedMirrorQueries" to NovelSiteRules.buildMirrorSearchQueries(detectedTitle, author)
                )
            )
        }

        val slice = chapterPairs.drop(startIdx).take(maxChapters)
        require(slice.isNotEmpty()) { "起始章节 start_chapter=$startIdx 超出目录总数 (${chapterPairs.size})" }

        val existingBook = appendBookId.takeIf { it.isNotBlank() }?.let { repository.getBookById(it) }
        val existingChapters = if (existingBook != null) {
            repository.database.chapterDao().getAllChaptersOnce(existingBook.id)
        } else {
            emptyList()
        }
        val bookId = existingBook?.id ?: "crawl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val startIndexOffset = existingChapters.size

        val crawledChapters = mutableListOf<ChapterEntity>()
        var newWords = 0L
        var failedCount = 0
        var consecutiveBlocked = 0
        var lastBlockReason = ""

        for ((offset, pair) in slice.withIndex()) {
            val (chTitleHint, chUrl) = pair
            onStatus("正在爬取第 ${offset + 1}/${slice.size} 章：$chTitleHint")

            val result = crawlSingleChapterWithPagination(
                chUrl = chUrl,
                chTitleHint = chTitleHint,
                referer = tocUrl.ifBlank { null },
                viaServer = viaServer
            )

            if (result.blocked) {
                failedCount++
                consecutiveBlocked++
                lastBlockReason = result.blockReason
                // Fast fail-over: if first 3 chapters are all blocked/VIP/font-obfuscated, abort early and trigger mirror switch
                if (crawledChapters.isEmpty() && consecutiveBlocked >= 3) {
                    return gson.toJson(
                        mapOf(
                            "ok" to false,
                            "blocked" to true,
                            "error" to "连续 $consecutiveBlocked 章触发拦截/加密：$lastBlockReason",
                            "recommendedAction" to "switch_source_search_mirror",
                            "suggestedMirrorQueries" to NovelSiteRules.buildMirrorSearchQueries(detectedTitle, author)
                        )
                    )
                }
                continue
            }

            if (result.body.replace(Regex("\\s+"), "").length < 30) {
                failedCount++
                continue
            }

            consecutiveBlocked = 0
            val wc = result.body.count { !it.isWhitespace() }
            newWords += wc
            crawledChapters.add(
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = startIndexOffset + crawledChapters.size,
                    title = result.title.ifBlank { chTitleHint },
                    remoteUrl = chUrl,
                    content = result.body,
                    wordCount = wc,
                    isCached = true
                )
            )
            if (offset < slice.lastIndex) delay(180L)
        }

        if (crawledChapters.isEmpty()) {
            return gson.toJson(
                mapOf(
                    "ok" to false,
                    "blocked" to true,
                    "error" to (lastBlockReason.ifBlank { "尝试抓取 ${slice.size} 章但全部未提取到有效正文（可能遇到防爬、VIP锁或动态加密）" }),
                    "recommendedAction" to "switch_source_search_mirror",
                    "suggestedMirrorQueries" to NovelSiteRules.buildMirrorSearchQueries(detectedTitle, author)
                )
            )
        }

        val now = System.currentTimeMillis()
        val finalAuthor = author.ifBlank { existingBook?.author ?: "佚名" }
        val totalChaptersNow = existingChapters.size + crawledChapters.size
        val totalWordsNow = (existingBook?.totalWordCount ?: 0L) + newWords

        val book = if (existingBook != null) {
            existingBook.copy(
                title = detectedTitle.ifBlank { existingBook.title },
                author = finalAuthor,
                description = "猫娘 Agent 联网爬取（$matchedRuleName），共 $totalChaptersNow 章（约 $totalWordsNow 字）",
                totalWordCount = totalWordsNow,
                totalChapters = totalChaptersNow,
                lastReadTime = now
            )
        } else {
            BookEntity(
                id = bookId,
                title = detectedTitle,
                author = finalAuthor,
                coverColorSeed = abs(detectedTitle.hashCode()),
                description = "猫娘 Agent 联网爬取（$matchedRuleName），共 $totalChaptersNow 章（约 $totalWordsNow 字）",
                sourceType = BookSourceType.LOCAL_TXT.name,
                remoteBookUrl = tocUrl.ifBlank { slice.first().second },
                totalWordCount = totalWordsNow,
                totalChapters = totalChaptersNow,
                lastReadTime = now,
                addedTime = now,
                category = category
            )
        }

        repository.database.bookDao().upsertBook(book)
        if (existingBook == null) {
            repository.database.chapterDao().deleteChaptersForBook(bookId)
        }
        repository.database.chapterDao().insertChapters(crawledChapters)

        val nextStart = startIdx + slice.size
        return gson.toJson(
            mapOf(
                "ok" to true,
                "savedTo" to "手机本地书架",
                "bookId" to bookId,
                "title" to book.title,
                "author" to book.author,
                "matchedRule" to matchedRuleName,
                "appended" to (existingBook != null),
                "chaptersCrawled" to crawledChapters.size,
                "totalChapters" to totalChaptersNow,
                "failedChapters" to failedCount,
                "totalCatalogLinks" to chapterPairs.size,
                "hasMoreChapters" to (nextStart < chapterPairs.size),
                "nextStartChapter" to if (nextStart < chapterPairs.size) nextStart else null,
                "totalWordCount" to totalWordsNow
            )
        )
    }

    private data class SingleChapterCrawlResult(
        val title: String,
        val body: String,
        val blocked: Boolean = false,
        val blockReason: String = ""
    )

    private suspend fun crawlSingleChapterWithPagination(
        chUrl: String,
        chTitleHint: String,
        referer: String?,
        viaServer: Boolean
    ): SingleChapterCrawlResult {
        if (viaServer) {
            return runCatching {
                val obj = fetchPageViaServer(chUrl, maxTextChars = 14000, maxLinks = 10)
                val body = obj.get("textSnippet")?.asString.orEmpty().trim()
                val title = obj.get("title")?.asString.orEmpty().takeIf { it.length in 2..60 } ?: chTitleHint
                SingleChapterCrawlResult(title = title, body = body)
            }.getOrElse {
                SingleChapterCrawlResult(title = chTitleHint, body = "", blocked = false)
            }
        }

        val customSource = bookSourceStore.findMatchingSource(chUrl)
        val customHeaders = customSource?.let { LegadoRuleEngine.parseHeadersJson(it.header) } ?: emptyMap()
        val rule = NovelSiteRules.matchRule(chUrl)
        val mergedParts = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        var currentUrl: String? = chUrl
        var currentRef = referer
        var resolvedTitle = chTitleHint

        // Follow up to 8 intra-chapter split pages (e.g. 12345.html -> 12345_2.html -> 12345_3.html)
        for (pageIdx in 0 until 8) {
            val target = currentUrl ?: break
            if (!visited.add(target)) break

            var fetched = runCatching {
                fetchTextAutoCharset(target, referer = currentRef, customHeaders = customHeaders)
            }.getOrNull() ?: break

            var doc = Jsoup.parse(fetched.text, fetched.finalUrl)
            var extracted = customSource?.let { LegadoRuleEngine.extractChapterWithSource(doc, fetched.finalUrl, it) }
                ?: NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)

            // Automatic WebView fallback for JS-rendered chapter body (never triggered on CAPTCHA)
            if (extracted.text.length < 80 && WebViewPageFetcher.shouldTryWebViewFallback(
                    httpStatus = fetched.statusCode,
                    html = fetched.text,
                    extractedTextLen = extracted.text.length,
                    chaptersCount = 0,
                    isBlocked = rule.isProtectedPlatform
                )
            ) {
                val wv = webViewFetcher.fetchRenderedHtml(fetched.finalUrl, referer = currentRef)
                if (wv.isCaptchaOrBotGate) {
                    domainHealthStore.recordFailure(fetched.finalUrl, "验证码/人机校验", isHardBlock = true)
                    return SingleChapterCrawlResult(
                        title = chTitleHint,
                        body = "",
                        blocked = true,
                        blockReason = wv.errorMessage
                    )
                }
                if (wv.html.isNotBlank()) {
                    fetched = HttpFetchResult(text = wv.html, finalUrl = wv.finalUrl, statusCode = 200, usedWebView = true)
                    doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                    extracted = customSource?.let { LegadoRuleEngine.extractChapterWithSource(doc, fetched.finalUrl, it) }
                        ?: NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)
                }
            }

            if (pageIdx == 0) {
                val block = NovelSiteRules.analyzeBlockOrProtection(
                    url = fetched.finalUrl,
                    doc = doc,
                    extractedText = extracted.text,
                    httpStatus = fetched.statusCode
                )
                if (block.blocked) {
                    domainHealthStore.recordFailure(fetched.finalUrl, block.reason, isHardBlock = true)
                    return SingleChapterCrawlResult(
                        title = chTitleHint,
                        body = "",
                        blocked = true,
                        blockReason = block.reason
                    )
                }
                if (extracted.chapterTitle.isNotBlank()) {
                    resolvedTitle = extracted.chapterTitle
                }
            }

            if (extracted.text.isNotBlank()) {
                mergedParts.add(extracted.text)
            }
            val nextUrl = extracted.nextSubPageUrl
            if (nextUrl.isNullOrBlank() || nextUrl in visited) break
            currentRef = fetched.finalUrl
            currentUrl = nextUrl
            delay(120L)
        }

        val finalBody = mergedParts.joinToString("\n\n").trim()
        if (finalBody.length >= 60) {
            domainHealthStore.recordSuccess(chUrl)
        }
        return SingleChapterCrawlResult(
            title = resolvedTitle,
            body = finalBody
        )
    }

    private suspend fun fetchPageViaServer(url: String, maxTextChars: Int, maxLinks: Int): JsonObject {
        val prefs = repository.preferences.preferencesFlow.first()
        require(prefs.isCloudApproved) { "VPS 服务器尚未审批连接" }
        val res = repository.mcpClient.agentServerDownload(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            payload = mapOf(
                "url" to url,
                "mode" to "fetch_web",
                "maxTextChars" to maxTextChars,
                "maxLinks" to maxLinks
            )
        ).getOrThrow()
        return JsonParser.parseString(gson.toJson(res)).asJsonObject
    }

    // ==================== 4. Download Direct TXT/EPUB/ZIP URL to Local Bookshelf ====================
    private suspend fun execDownloadUrlToLocal(args: JsonObject, onStatus: (String) -> Unit): String {
        val url = args.str("url")
        require(url.startsWith("http://") || url.startsWith("https://")) { "无效下载链接：$url" }
        val customTitle = args.str("title").takeIf { it.isNotBlank() }
        val customAuthor = args.str("author").takeIf { it.isNotBlank() }
        val category = args.str("category").ifBlank { "AI 下载" }

        onStatus("正在下载书籍文件到本地...")
        val tmpFile = File(context.cacheDir, "agent_dl_${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            val originRef = runCatching {
                val u = URI(url)
                "${u.scheme}://${u.authority}/"
            }.getOrNull()

            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36"
                )
                .apply { if (!originRef.isNullOrBlank()) header("Referer", originRef) }
                .get()
                .build()

            val fileName = crawlClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: error("响应体为空")
                val maxBytes = 60L * 1024 * 1024
                body.byteStream().use { input ->
                    tmpFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) error("文件超过手机端 60MB 限制，建议改用 server_download_book")
                            out.write(buf, 0, n)
                        }
                    }
                }
                val cd = resp.header("Content-Disposition")
                guessFileName(cd, url, customTitle)
            }

            onStatus("下载完成，正在智能分章导入本地书架...")
            val prefs = repository.preferences.preferencesFlow.first()
            val book = importer.importDownloadedFile(
                file = tmpFile,
                fileName = fileName,
                chapterRegexPattern = prefs.txtChapterRegex,
                metadata = BookImportMetadata(
                    title = customTitle,
                    author = customAuthor,
                    category = category,
                    remoteBookUrl = url
                )
            ).getOrThrow()

            return gson.toJson(
                mapOf(
                    "ok" to true,
                    "savedTo" to "手机本地书架",
                    "bookId" to book.id,
                    "title" to book.title,
                    "author" to book.author,
                    "totalChapters" to book.totalChapters,
                    "totalWordCount" to book.totalWordCount
                )
            )
        } finally {
            tmpFile.delete()
        }
    }

    // ==================== 5. Local Bookshelf Listing (Keyword + Multi-Tag + Category + Rating) ====================
    private suspend fun execListLocalBooks(args: JsonObject): String {
        val q = args.str("query").lowercase(Locale.US)
        val filterTags = args.stringList("tags")
        val matchMode = args.str("tag_match_mode").lowercase(Locale.US).ifBlank { "all" }
        val filterCategory = args.str("category").lowercase(Locale.US)
        val minRating = args.float("min_rating", 0f).coerceAtLeast(0f)

        val all = repository.database.bookDao().getAllBooksOnce()
        val availableTags = sortedSetOf<String>()
        for (b in all) {
            if (b.category.isNotBlank()) availableTags.add(b.category.trim())
            availableTags.addAll(parseStoredTags(b.aiTagsJson))
        }

        val filtered = all.filter { b ->
            val bookTags = parseStoredTags(b.aiTagsJson)
            val matchQuery = q.isBlank() ||
                b.title.lowercase(Locale.US).contains(q) ||
                b.author.lowercase(Locale.US).contains(q) ||
                b.category.lowercase(Locale.US).contains(q) ||
                b.description.lowercase(Locale.US).contains(q) ||
                bookTags.any { it.lowercase(Locale.US).contains(q) }
            val matchCategory = filterCategory.isBlank() || b.category.lowercase(Locale.US).contains(filterCategory)
            val matchRating = minRating <= 0f || b.aiRating >= minRating
            val matchTags = matchesMultiTags(bookTags, b.category, filterTags, matchMode)
            matchQuery && matchCategory && matchRating && matchTags
        }

        val items = filtered.map { b ->
            mapOf(
                "bookId" to b.id,
                "title" to b.title,
                "author" to b.author,
                "category" to b.category,
                "tags" to parseStoredTags(b.aiTagsJson),
                "sourceType" to b.sourceType,
                "isLocal" to b.isLocal,
                "totalChapters" to b.totalChapters,
                "totalWordCount" to b.totalWordCount,
                "progressPercent" to b.progressPercent,
                "audioChaptersCount" to b.audioChaptersCount,
                "aiRating" to b.aiRating
            )
        }
        return gson.toJson(
            mapOf(
                "ok" to true,
                "total" to all.size,
                "matched" to items.size,
                "filterTags" to filterTags,
                "tagMatchMode" to matchMode,
                "availableTags" to availableTags.toList(),
                "books" to items
            )
        )
    }

    private suspend fun execDeleteLocalBook(args: JsonObject): String {
        val bookId = args.str("book_id")
        require(bookId.isNotBlank()) { "缺少 book_id" }
        val existing = repository.getBookById(bookId) ?: error("本地书架未找到书籍：$bookId")
        repository.deleteBooks(listOf(bookId))
        return gson.toJson(mapOf("ok" to true, "deletedBookId" to bookId, "title" to existing.title))
    }

    private suspend fun execUpdateBookReview(args: JsonObject): String {
        val bookId = args.str("book_id")
        require(bookId.isNotBlank()) { "缺少 book_id" }
        val existing = repository.getBookById(bookId) ?: error("未找到书籍：$bookId")
        val tags = args.stringList("tags")
        val summary = args.str("summary")
        val warnings = args.str("warnings")
        val rating = args.float("rating", existing.aiRating).coerceIn(0f, 10f)
        repository.updateBookAiReview(bookId, tags, summary, warnings, rating)
        return gson.toJson(
            mapOf(
                "ok" to true,
                "bookId" to bookId,
                "title" to existing.title,
                "tags" to tags,
                "rating" to rating
            )
        )
    }

    // ==================== 6. Upload Local Book to VPS Server ====================
    private suspend fun execUploadLocalBookToServer(args: JsonObject, onStatus: (String) -> Unit): String {
        val bookId = args.str("book_id")
        require(bookId.isNotBlank()) { "缺少 book_id" }
        val prefs = repository.preferences.preferencesFlow.first()
        require(prefs.isCloudApproved) { "尚未连接并通过 VPS 服务器审批，无法上传到服务器" }

        val book = repository.getBookById(bookId) ?: error("本地未找到书籍：$bookId")
        val chapters = repository.database.chapterDao().getAllChaptersOnce(bookId)
            .filter { !it.content.isNullOrBlank() }
        require(chapters.isNotEmpty()) { "该书本地暂无已缓存正文，无法上传" }

        onStatus("正在上传《${book.title}》（${chapters.size} 章）到 VPS 服务器...")
        val category = args.str("category").ifBlank { book.category.ifBlank { "手机上传" } }
        val chaptersPayload = chapters.map { mapOf("title" to it.title, "content" to it.content.orEmpty()) }

        val res = repository.mcpClient.agentUploadBookToServer(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            payload = mapOf(
                "bookId" to book.id,
                "mode" to "replace",
                "title" to book.title,
                "author" to book.author,
                "description" to book.description,
                "category" to category,
                "coverUrl" to book.coverUrl,
                "chapters" to chaptersPayload
            )
        ).getOrThrow()

        runCatching { repository.syncWithMcp() }
        return gson.toJson(res)
    }

    // ==================== 7. Restricted Server Commands (Download / Directory / TTS) ====================
    private suspend fun execServerDownloadBook(args: JsonObject, onStatus: (String) -> Unit): String {
        val url = args.str("url")
        require(url.startsWith("http://") || url.startsWith("https://")) { "无效下载链接：$url" }
        val prefs = repository.preferences.preferencesFlow.first()
        require(prefs.isCloudApproved) { "尚未连接并通过 VPS 服务器审批，无法在服务器上下载" }

        onStatus("正在命令 VPS 服务器下载并入库...")
        val payload = mutableMapOf<String, Any?>(
            "url" to url,
            "mode" to "book",
            "category" to args.str("category").ifBlank { "AI 下载" }
        )
        args.str("title").takeIf { it.isNotBlank() }?.let { payload["title"] = it }
        args.str("author").takeIf { it.isNotBlank() }?.let { payload["author"] = it }
        val tags = args.stringList("tags")
        if (tags.isNotEmpty()) payload["aiTags"] = tags

        val res = repository.mcpClient.agentServerDownload(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            payload = payload
        ).getOrThrow()

        onStatus("服务器下载入库完成，正在同步到手机书架...")
        runCatching { repository.syncWithMcp() }
        return gson.toJson(res)
    }

    private suspend fun execServerListBooks(args: JsonObject): String {
        val prefs = repository.preferences.preferencesFlow.first()
        require(prefs.isCloudApproved) { "尚未连接并通过 VPS 服务器审批" }
        val q = args.str("query")
        val filterTags = args.stringList("tags")
        val matchMode = args.str("tag_match_mode").lowercase(Locale.US).ifBlank { "all" }
        val filterCategory = args.str("category").lowercase(Locale.US)
        val minRating = args.float("min_rating", 0f).coerceAtLeast(0f)

        val res = repository.mcpClient.agentListServerBooks(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            query = q
        ).getOrThrow()

        val rawBooks = res.getAsJsonArray("books") ?: return gson.toJson(res)
        val availableTags = sortedSetOf<String>()
        val filteredArr = JsonArray()

        for (el in rawBooks) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val cat = obj.get("category")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val rating = obj.get("aiRating")?.takeIf { !it.isJsonNull }?.asFloat ?: 0f
            val bookTags = mutableListOf<String>()
            obj.get("aiTags")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { t ->
                runCatching { t.asString.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { bookTags.add(it) }
            }
            obj.get("tags")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { t ->
                runCatching { t.asString.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { bookTags.add(it) }
            }
            val uniqueBookTags = bookTags.distinct()
            if (cat.isNotBlank()) availableTags.add(cat.trim())
            availableTags.addAll(uniqueBookTags)

            val matchCat = filterCategory.isBlank() || cat.lowercase(Locale.US).contains(filterCategory)
            val matchRating = minRating <= 0f || rating >= minRating
            val matchTags = matchesMultiTags(uniqueBookTags, cat, filterTags, matchMode)
            if (matchCat && matchRating && matchTags) {
                filteredArr.add(obj)
            }
        }

        val out = res.deepCopy()
        out.add("books", filteredArr)
        out.addProperty("matchedCount", filteredArr.size())
        out.add("availableTags", gson.toJsonTree(availableTags.toList()))
        if (filterTags.isNotEmpty()) {
            out.add("filterTags", gson.toJsonTree(filterTags))
            out.addProperty("tagMatchMode", matchMode)
        }
        return gson.toJson(out)
    }

    private suspend fun execServerManageBook(args: JsonObject, onStatus: (String) -> Unit): String {
        val action = args.str("action").lowercase()
        val bookId = args.str("book_id")
        require(bookId.isNotBlank()) { "缺少 book_id" }
        val prefs = repository.preferences.preferencesFlow.first()
        require(prefs.isCloudApproved) { "尚未连接并通过 VPS 服务器审批" }

        val out = when (action) {
            "delete" -> {
                onStatus("正在从服务器书库移除 $bookId ...")
                repository.mcpClient.deleteRemoteBook(
                    prefs.mcpServerUrl,
                    prefs.deviceId,
                    prefs.deviceToken,
                    bookId
                )
                repository.database.bookDao().deleteBooksByIds(listOf(bookId))
                mapOf("ok" to true, "action" to "delete", "deletedBookId" to bookId)
            }
            "rename", "update_meta" -> {
                onStatus("正在更新服务器书籍目录信息...")
                val payload = mutableMapOf<String, Any?>()
                args.str("title").takeIf { it.isNotBlank() }?.let { payload["title"] = it }
                args.str("author").takeIf { it.isNotBlank() }?.let { payload["author"] = it }
                args.str("category").takeIf { it.isNotBlank() }?.let { payload["category"] = it }
                args.str("description").takeIf { it.isNotBlank() }?.let { payload["description"] = it }
                val tags = args.stringList("tags")
                if (tags.isNotEmpty()) payload["aiTags"] = tags
                repository.mcpClient.agentPatchServerBook(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = bookId,
                    payload = payload
                ).getOrThrow()
            }
            else -> error("不支持的 action=$action，仅支持 rename | update_meta | delete")
        }

        runCatching { repository.syncWithMcp() }
        return gson.toJson(out)
    }

    private suspend fun execServerQueueTtsAudio(args: JsonObject): String {
        val bookId = args.str("book_id")
        require(bookId.isNotBlank()) { "缺少 book_id" }
        val prefs = repository.preferences.preferencesFlow.first()
        require(prefs.isCloudApproved) { "尚未连接并通过 VPS 服务器审批" }

        val start = args.int("chapter_start", 0).coerceAtLeast(0)
        val end = args.int("chapter_end", start + 4).coerceAtLeast(start)
        val engine = args.str("engine_preference").ifBlank { "auto" }

        val resp = repository.mcpClient.createAudioJob(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            bookId = bookId,
            chapterStart = start,
            chapterEnd = end,
            enginePreference = engine
        ).getOrThrow()
        return gson.toJson(resp)
    }

    // ==================== HTTP Fetch with Auto-Charset, CookieJar, Custom Headers & Mobile-UA Retry ====================
    private fun fetchTextAutoCharset(
        url: String,
        referer: String? = null,
        client: OkHttpClient = crawlClient,
        customHeaders: Map<String, String> = emptyMap()
    ): HttpFetchResult {
        val userAgents = listOf(DESKTOP_CHROME_UA, MOBILE_CHROME_UA)
        val fallbackRef = referer ?: runCatching {
            val u = URI(url)
            "${u.scheme}://${u.authority}/"
        }.getOrNull()

        var lastResult: HttpFetchResult? = null
        for ((attempt, ua) in userAgents.withIndex()) {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,text/plain;q=0.8,*/*;q=0.7")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "same-origin")
                .apply {
                    if (!fallbackRef.isNullOrBlank()) header("Referer", fallbackRef)
                    for ((k, v) in customHeaders) {
                        if (k.isNotBlank() && v.isNotBlank()) header(k, v)
                    }
                }
                .get()

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                val finalUrl = resp.request.url.toString()
                val headerCharset = resp.body?.contentType()?.charset()?.name()
                val text = decodeHtmlBytes(bytes, headerCharset)
                val res = HttpFetchResult(text = text, finalUrl = finalUrl, statusCode = resp.code)
                if (resp.isSuccessful) return res
                lastResult = res
                // Retry once with mobile UA if blocked with 403/503/429
                if (attempt == 0 && resp.code in listOf(403, 429, 503)) {
                    // continue loop
                } else {
                    return res
                }
            }
        }
        return lastResult ?: error("请求失败：$url")
    }

    private fun executeCustomSearchRequest(
        spec: ParsedSearchRequestSpec,
        client: OkHttpClient = probeClient
    ): HttpFetchResult {
        val fallbackRef = runCatching {
            val u = URI(spec.url)
            "${u.scheme}://${u.authority}/"
        }.getOrNull()

        val reqBuilder = Request.Builder()
            .url(spec.url)
            .header("User-Agent", DESKTOP_CHROME_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .apply {
                if (!fallbackRef.isNullOrBlank()) header("Referer", fallbackRef)
                for ((k, v) in spec.headers) {
                    if (k.isNotBlank() && v.isNotBlank()) header(k, v)
                }
            }

        if (spec.method.equals("POST", ignoreCase = true)) {
            val mediaType = (spec.contentType ?: "application/x-www-form-urlencoded; charset=${spec.charset}").toMediaType()
            reqBuilder.post((spec.body ?: "").toRequestBody(mediaType))
        } else {
            reqBuilder.get()
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            val finalUrl = resp.request.url.toString()
            val headerCharset = resp.body?.contentType()?.charset()?.name() ?: spec.charset
            val text = decodeHtmlBytes(bytes, headerCharset)
            return HttpFetchResult(text = text, finalUrl = finalUrl, statusCode = resp.code)
        }
    }

    private fun decodeHtmlBytes(bytes: ByteArray, headerCharset: String?): String {
        if (bytes.isEmpty()) return ""
        val headAscii = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val metaCharset = Regex("charset\\s*=\\s*[\"']?([a-zA-Z0-9_\\-]+)", RegexOption.IGNORE_CASE)
            .find(headAscii)?.groupValues?.getOrNull(1)
        val declared = (metaCharset ?: headerCharset)?.lowercase()

        if (declared != null && (declared.contains("gbk") || declared.contains("gb2312") || declared.contains("gb18030"))) {
            return runCatching { String(bytes, Charset.forName("GB18030")) }
                .getOrElse { String(bytes, Charsets.UTF_8) }
        }
        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8Decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Throwable) {
            runCatching { String(bytes, Charset.forName("GB18030")) }
                .getOrElse { String(bytes, Charsets.UTF_8) }
        }
    }

    private fun guessFileName(cd: String?, url: String, customTitle: String?): String {
        val raw = cd?.let {
            Regex("filename\\*=UTF-8''([^;\\r\\n]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.getOrNull(1)
                ?.let { enc -> runCatching { URLDecoder.decode(enc.trim('"', '\''), "UTF-8") }.getOrDefault(enc) }
                ?: Regex("filename=\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE).find(it)?.groupValues?.getOrNull(1)
        } ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/')
            .let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }

        val clean = raw.trim()
        if (clean.endsWith(".epub", true) || clean.endsWith(".txt", true) || clean.endsWith(".zip", true)) {
            return clean
        }
        return "${customTitle?.take(40) ?: "ai_book"}.txt"
    }

    // ==================== JSON Schema Builder Helpers ====================
    private fun fnTool(
        name: String,
        description: String,
        props: Map<String, JsonObject>,
        required: List<String> = emptyList()
    ): JsonObject {
        val properties = JsonObject()
        for ((k, v) in props) properties.add(k, v)
        val reqArr = JsonArray()
        for (r in required) reqArr.add(r)

        val params = JsonObject().apply {
            addProperty("type", "object")
            add("properties", properties)
            if (required.isNotEmpty()) add("required", reqArr)
        }
        val fn = JsonObject().apply {
            addProperty("name", name)
            addProperty("description", description)
            add("parameters", params)
        }
        return JsonObject().apply {
            addProperty("type", "function")
            add("function", fn)
        }
    }

    private fun prop(type: String, description: String): JsonObject = JsonObject().apply {
        addProperty("type", type)
        addProperty("description", description)
    }

    private fun propArray(itemType: String, description: String): JsonObject = JsonObject().apply {
        addProperty("type", "array")
        addProperty("description", description)
        add("items", JsonObject().apply { addProperty("type", itemType) })
    }

    private fun JsonObject.str(key: String): String =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asString?.trim() }.getOrNull().orEmpty()

    private fun JsonObject.int(key: String, default: Int): Int =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asInt }.getOrNull() ?: default

    private fun JsonObject.float(key: String, default: Float): Float =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asFloat }.getOrNull() ?: default

    private fun JsonObject.bool(key: String, default: Boolean): Boolean =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asBoolean }.getOrNull() ?: default

    private fun JsonObject.stringList(key: String): List<String> {
        val el = get(key) ?: return emptyList()
        if (!el.isJsonArray) return emptyList()
        return el.asJsonArray.mapNotNull { runCatching { it.asString.trim() }.getOrNull() }
            .filter { it.isNotEmpty() }
    }

    companion object {
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36"
        private const val MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Mobile Safari/537.36"

        private val BOOK_TITLE_QUOTE_REGEX = Regex("《([^《》]{2,26})》")

        internal fun parseStoredTags(aiTagsJson: String?): List<String> {
            val raw = aiTagsJson?.trim().orEmpty()
            if (raw.isEmpty() || raw == "[]") return emptyList()
            return runCatching {
                val arr = JsonParser.parseString(raw).asJsonArray
                arr.mapNotNull { runCatching { it.asString.trim() }.getOrNull() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            }.getOrElse {
                raw.split(",", "，", "/", "、").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            }
        }

        internal fun matchesMultiTags(
            bookTags: List<String>,
            category: String,
            filterTags: List<String>,
            matchMode: String = "all"
        ): Boolean {
            val cleanFilters = filterTags.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
            if (cleanFilters.isEmpty()) return true
            val haystacks = (bookTags + category)
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }
            if (haystacks.isEmpty()) return false

            return if (matchMode.equals("any", ignoreCase = true)) {
                cleanFilters.any { needle -> haystacks.any { h -> h.contains(needle) || needle.contains(h) } }
            } else {
                cleanFilters.all { needle -> haystacks.any { h -> h.contains(needle) || needle.contains(h) } }
            }
        }

        /**
         * Extracts candidate book titles and tag match scores from web booklist / genre search results.
         */
        internal fun extractBookTitlesFromSearchResults(
            results: List<Map<String, String>>,
            requestedTags: List<String>,
            excludeTags: List<String>,
            limit: Int = 10
        ): List<Map<String, Any>> {
            val lowerReq = requestedTags.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
            val lowerExc = excludeTags.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }

            data class BookHitAgg(
                val title: String,
                var score: Int = 0,
                val matchedTags: MutableSet<String> = linkedSetOf(),
                val sampleSnippets: MutableList<String> = mutableListOf(),
                var referenceUrl: String = ""
            )

            val aggByTitle = linkedMapOf<String, BookHitAgg>()
            for (item in results) {
                val titleStr = item["title"].orEmpty()
                val snippetStr = item["snippet"].orEmpty()
                val url = item["url"].orEmpty()
                val combined = "$titleStr $snippetStr"
                val lowerCombined = combined.lowercase(Locale.US)
                if (lowerExc.any { ex -> lowerCombined.contains(ex) }) continue

                val hitTags = lowerReq.filter { t -> lowerCombined.contains(t) }
                val quotedTitles = BOOK_TITLE_QUOTE_REGEX.findAll(combined)
                    .map { it.groupValues[1].trim() }
                    .filter { it.length in 2..24 && !it.contains("书单") && !it.contains("推荐") && !it.contains("排行") }
                    .toList()

                if (quotedTitles.isNotEmpty()) {
                    for (bt in quotedTitles) {
                        val agg = aggByTitle.getOrPut(bt) { BookHitAgg(title = bt, referenceUrl = url) }
                        agg.score += 10 + hitTags.size * 5
                        agg.matchedTags.addAll(hitTags)
                        if (agg.sampleSnippets.size < 2 && snippetStr.isNotBlank()) {
                            agg.sampleSnippets.add(snippetStr.take(140))
                        }
                    }
                } else {
                    val cleaned = NovelSiteRules.cleanBookTitle(titleStr)
                    if (cleaned.length in 2..20 && !cleaned.contains("推荐") && !cleaned.contains("书单") && !cleaned.contains("排行")) {
                        val agg = aggByTitle.getOrPut(cleaned) { BookHitAgg(title = cleaned, referenceUrl = url) }
                        agg.score += 6 + hitTags.size * 4
                        agg.matchedTags.addAll(hitTags)
                        if (agg.sampleSnippets.size < 2 && snippetStr.isNotBlank()) {
                            agg.sampleSnippets.add(snippetStr.take(140))
                        }
                    }
                }
            }

            return aggByTitle.values
                .sortedByDescending { it.score }
                .take(limit)
                .map { agg ->
                    mapOf(
                        "title" to agg.title,
                        "matchedTags" to agg.matchedTags.toList(),
                        "relevanceScore" to agg.score,
                        "snippet" to agg.sampleSnippets.firstOrNull().orEmpty(),
                        "referenceUrl" to agg.referenceUrl
                    )
                }
        }
    }
}
