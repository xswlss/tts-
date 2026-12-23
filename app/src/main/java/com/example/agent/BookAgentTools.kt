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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private data class HttpFetchResult(
    val text: String,
    val finalUrl: String,
    val statusCode: Int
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
 * Built-in Book-Hunting, Multi-Source Mirror Switching & Sandboxed Server Management Tool Suite.
 *
 * Allows searching, fetching, and downloading from all public websites & third-party novel sources
 * with site-specific parsing rules ([NovelSiteRules]) and automatic VIP/anti-crawl mirror fallback.
 */
class BookAgentTools(
    private val context: Context,
    private val repository: BookRepository
) {
    private val gson: Gson = repository.mcpClient.gson
    private val importer = BookImporter(context, repository.database)
    private val cookieJar = InMemoryCookieJar()

    private val crawlClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun humanLabel(toolName: String): String = when (toolName) {
        "web_search" -> "全网联网搜索"
        "search_novel_sources" -> "全网换源聚合找书"
        "fetch_webpage" -> "智能解析网页与目录"
        "crawl_novel_to_local" -> "按站点规则批量爬书"
        "download_url_to_local" -> "直链下载到本地书架"
        "list_local_books" -> "查看本地书架"
        "delete_local_book" -> "移出本地书架"
        "update_book_metadata_and_review" -> "更新书籍标签与简评"
        "upload_local_book_to_server" -> "上传书籍到服务器"
        "server_download_book" -> "服务器直接下载书籍"
        "server_list_books" -> "查看服务器书库目录"
        "server_manage_book" -> "管理服务器书籍目录"
        "server_queue_tts_audio" -> "派发语音压制任务"
        else -> toolName
    }

    /** OpenAI-compatible `tools` schema array injected into every LLM chat completion call. */
    fun buildToolDefinitionsJson(): JsonArray {
        val arr = JsonArray()
        arr.add(
            fnTool(
                name = "web_search",
                description = "全网搜索任意小说、书源站点、笔趣阁/顶点/69书吧/全本小说网、TXT/EPUB直链或免费镜像阅读页，返回带站点规则匹配等级的结果列表。",
                props = mapOf(
                    "query" to prop("string", "搜索关键词，例如 '诡秘之主 笔趣阁 最新章节' 或 '某某小说 txt 全本下载'"),
                    "max_results" to prop("integer", "返回条数，默认 10，最大 15")
                ),
                required = listOf("query")
            )
        )
        arr.add(
            fnTool(
                name = "search_novel_sources",
                description = "专用跨站找书与换源聚合工具：传入书名（及可选作者），自动构造多组检索词跨搜索引擎寻找第三方免费阅读站、笔趣阁/69书吧/顶点/飘天/全本镜像站与 TXT/EPUB 直链，自动降权/过滤番茄、起点等反爬付费站并按可抓取度排序。遇原站反爬/VIP/字体加密时首选调用！",
                props = mapOf(
                    "title" to prop("string", "准确书名，例如 '十日终焉' 或 '道诡异仙'"),
                    "author" to prop("string", "可选：作者名，可提高同名小说精准度"),
                    "prefer_txt" to prop("boolean", "是否同时优先搜索全本 TXT/EPUB 直链（默认 true）"),
                    "exclude_hosts" to propArray("string", "可选：要排除的已失败/反爬域名，例如 ['fanqienovel.com', 'qidian.com']"),
                    "max_results" to prop("integer", "返回候选书源数量，默认 12，最大 20")
                ),
                required = listOf("title")
            )
        )
        arr.add(
            fnTool(
                name = "fetch_webpage",
                description = "抓取任意公开网站，自动识别 UTF-8/GB18030 编码并应用常见小说站点定制规则（笔趣阁/69书吧/顶点/飘天/UU看书/52书库/全本TXT站等），提取书名、作者、清洗后的目录链接、下载直链与正文；同时自动检测反爬/VIP/字体加密并给出换源建议。手机直连失败可设 via_server=true 借 VPS 抓取。",
                props = mapOf(
                    "url" to prop("string", "要抓取的 http/https 完整网址"),
                    "mode" to prop("string", "提取模式：auto（默认，正文+目录+下载链）、chapters（侧重目录与下载链）、text（侧重正文与分页）"),
                    "via_server" to prop("boolean", "是否通过已连接的 VPS 服务器拉取该网页（默认 false）")
                ),
                required = listOf("url")
            )
        )
        arr.add(
            fnTool(
                name = "crawl_novel_to_local",
                description = "使用站点定制规则从小说目录页或章节链接列表批量爬取完整正文（自动跳过笔趣阁顶部最新章重复块、自动修正倒序目录、自动拼接同章分页、去水印广告），直接存入手机本地书架；长篇可传 append_to_book_id 分批续抓。",
                props = mapOf(
                    "title" to prop("string", "书名"),
                    "author" to prop("string", "作者（可选，默认自动识别或佚名）"),
                    "toc_url" to prop("string", "目录页 URL（会自动应用站点规则解析目录；若已提供 chapter_urls 可省略）"),
                    "chapter_urls" to propArray("string", "可选：显式指定要抓取的章节 URL 列表"),
                    "start_chapter" to prop("integer", "从目录第几章开始抓（0 为第一章，默认 0）"),
                    "max_chapters" to prop("integer", "本次最多抓取章数（默认 30，上限 300）"),
                    "append_to_book_id" to prop("string", "可选：传入已有本地 bookId 时，将新抓取章节追加到该书末尾（适合长篇分批抓全）"),
                    "via_server" to prop("boolean", "可选：手机直连受阻时设为 true 借 VPS 拉取网页（默认 false）"),
                    "category" to prop("string", "分类标签，默认 '猫娘爬书'")
                ),
                required = listOf("title")
            )
        )
        arr.add(
            fnTool(
                name = "download_url_to_local",
                description = "在手机端直接下载任意公开网站的 .txt / .epub / .zip 小说文件并自动分章导入本地书架。",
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
                description = "查看当前手机本地书架中的所有书籍（含书名、bookId、章数、字数、阅读进度与来源）。",
                props = mapOf(
                    "query" to prop("string", "可选：按书名/作者关键词筛选")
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
                description = "向 VPS 服务器下发受限下载命令：让服务器直接下载任意公开网站的 TXT/EPUB/ZIP 直链到服务器书库、自动备份到 Google Drive 并同步回手机书架。",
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
                description = "查询已连接的 VPS 服务器书库目录、书籍列表、有声章节数与 Google Drive 存储状态。",
                props = mapOf(
                    "query" to prop("string", "可选：按书名/作者/标签过滤")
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

    // ==================== 1. Web Search (Bing CN + Sogou + DuckDuckGo) ====================
    private fun execWebSearch(args: JsonObject, onStatus: (String) -> Unit): String {
        val query = args.str("query")
        require(query.isNotBlank()) { "搜索关键词 query 不能为空" }
        val maxResults = args.int("max_results", 10).coerceIn(1, 15)
        onStatus("正在全网搜索「$query」...")

        val raw = runMultiEngineSearch(query, maxResults)
        val enriched = raw.map { item ->
            val url = item["url"].orEmpty()
            val title = item["title"].orEmpty()
            val snippet = item["snippet"].orEmpty()
            val (tier, score) = NovelSiteRules.classifySourceUrl(url, title, snippet)
            val rule = NovelSiteRules.matchRule(url)
            mapOf(
                "title" to title,
                "url" to url,
                "snippet" to snippet,
                "sourceTier" to tier,
                "matchedRule" to rule.name,
                "isProtectedOfficial" to rule.isProtectedPlatform,
                "score" to score
            )
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "query" to query,
                "count" to enriched.size,
                "results" to enriched
            )
        )
    }

    // ==================== 1B. Aggregated Mirror / Pirate Source Switcher ====================
    private fun execSearchNovelSources(args: JsonObject, onStatus: (String) -> Unit): String {
        val rawTitle = args.str("title")
        require(rawTitle.isNotBlank()) { "请提供书名 title" }
        val cleanTitle = NovelSiteRules.cleanBookTitle(rawTitle).ifBlank { rawTitle }
        val author = args.str("author")
        val preferTxt = args.bool("prefer_txt", true)
        val excludeHosts = args.stringList("exclude_hosts").map { it.lowercase() }
        val maxResults = args.int("max_results", 12).coerceIn(3, 20)

        val baseTerm = if (author.isNotBlank() && author != "佚名") "$cleanTitle $author" else cleanTitle
        val queries = buildList {
            add("$baseTerm 笔趣阁 最新章节 目录")
            add("$baseTerm 全文阅读 无弹窗 69书吧 OR 顶点 OR 飘天")
            if (preferTxt) add("$baseTerm txt 全本免费下载")
            add("$cleanTitle 在线阅读 免费 全本小说网")
        }

        val candidates = mutableListOf<Map<String, Any>>()
        val seenUrls = mutableSetOf<String>()

        for ((idx, q) in queries.withIndex()) {
            onStatus("正在跨站换源搜索 (${idx + 1}/${queries.size})：$q")
            val hits = runMultiEngineSearch(q, 8)
            for (hit in hits) {
                val url = hit["url"].orEmpty()
                val title = hit["title"].orEmpty()
                val snippet = hit["snippet"].orEmpty()
                if (!seenUrls.add(url)) continue

                val host = runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")
                if (excludeHosts.any { ex -> host.contains(ex) }) continue

                val (tier, baseScore) = NovelSiteRules.classifySourceUrl(url, title, snippet)
                val rule = NovelSiteRules.matchRule(url)
                // Boost results whose title actually contains the requested book title
                val titleBonus = if (title.contains(cleanTitle, ignoreCase = true)) 15 else 0
                val authorBonus = if (author.isNotBlank() && (title.contains(author) || snippet.contains(author))) 8 else 0
                val finalScore = baseScore + titleBonus + authorBonus

                candidates.add(
                    mapOf(
                        "title" to title,
                        "url" to url,
                        "host" to host,
                        "snippet" to snippet,
                        "sourceTier" to tier,
                        "matchedRule" to rule.name,
                        "isProtectedOfficial" to rule.isProtectedPlatform,
                        "crawlablePriority" to finalScore
                    )
                )
            }
            if (candidates.count { it["isProtectedOfficial"] == false } >= maxResults) break
        }

        // Prioritize free/mirror/TXT crawlable sources over protected official sites
        val sorted = candidates
            .sortedWith(
                compareBy<Map<String, Any>> { it["isProtectedOfficial"] == true }
                    .thenByDescending { (it["crawlablePriority"] as? Int) ?: 0 }
            )
            .take(maxResults)

        val freeCount = sorted.count { it["isProtectedOfficial"] == false }
        return gson.toJson(
            mapOf(
                "ok" to true,
                "bookTitle" to cleanTitle,
                "author" to author,
                "count" to sorted.size,
                "crawlableMirrorCount" to freeCount,
                "hint" to if (freeCount > 0) {
                    "已找到 $freeCount 个可尝试抓取的第三方/镜像/TXT候选书源，请按顺序用 fetch_webpage(mode='chapters') 验证目录与第一章正文，确认同名同内容后爬取或下载。"
                } else {
                    "暂未命中明显的免费镜像站，建议换更短的书名关键词或加作者名用 web_search 再搜一次。"
                },
                "sources" to sorted
            )
        )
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

    // ==================== 2. Fetch Webpage (Site Rules + Block/VIP Detection + VPS Fallback) ====================
    private suspend fun execFetchWebpage(args: JsonObject, onStatus: (String) -> Unit): String {
        val url = args.str("url")
        require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https 网址" }
        val mode = args.str("mode").lowercase().ifBlank { "auto" }
        val viaServer = args.bool("via_server", false)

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

        val rule = NovelSiteRules.matchRule(url)
        onStatus("正在按「${rule.name}」解析网页...")
        val fetched = fetchTextAutoCharset(url)
        val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
        val pageTitle = doc.title().trim()

        val catalog = NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
        val chapter = NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)
        val block = NovelSiteRules.analyzeBlockOrProtection(
            url = fetched.finalUrl,
            doc = doc,
            extractedText = chapter.text,
            httpStatus = fetched.statusCode
        )

        val textLimit = when (mode) {
            "text" -> 9000
            "chapters" -> 1500
            else -> 4500
        }
        val linkLimit = if (mode == "chapters") 140 else 60

        val out = linkedMapOf<String, Any?>(
            "ok" to (fetched.statusCode in 200..299),
            "httpStatus" to fetched.statusCode,
            "finalUrl" to fetched.finalUrl,
            "title" to pageTitle,
            "matchedRule" to rule.name,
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
            val rule = NovelSiteRules.matchRule(tocUrl)
            matchedRuleName = rule.name
            onStatus("正在按「${rule.name}」解析目录页...")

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
                val fetched = fetchTextAutoCharset(tocUrl)
                val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
                val catalog = NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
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
            return gson.toJson(
                mapOf(
                    "ok" to false,
                    "blocked" to true,
                    "error" to "未能在目录页识别出有效章节链接（可能该站需要JS动态渲染、防爬或仅展示简介）",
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

            val fetched = runCatching { fetchTextAutoCharset(target, referer = currentRef) }.getOrNull()
                ?: break

            val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
            val extracted = NovelSiteRules.extractChapter(doc, fetched.finalUrl, rule)
            if (pageIdx == 0) {
                val block = NovelSiteRules.analyzeBlockOrProtection(
                    url = fetched.finalUrl,
                    doc = doc,
                    extractedText = extracted.text,
                    httpStatus = fetched.statusCode
                )
                if (block.blocked) {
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

        return SingleChapterCrawlResult(
            title = resolvedTitle,
            body = mergedParts.joinToString("\n\n").trim()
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

    // ==================== 5. Local Bookshelf Listing / Delete / Review ====================
    private suspend fun execListLocalBooks(args: JsonObject): String {
        val q = args.str("query").lowercase()
        val all = repository.database.bookDao().getAllBooksOnce()
        val filtered = if (q.isBlank()) all else all.filter {
            it.title.lowercase().contains(q) ||
                it.author.lowercase().contains(q) ||
                it.category.lowercase().contains(q) ||
                it.aiTagsJson.lowercase().contains(q)
        }
        val items = filtered.map { b ->
            mapOf(
                "bookId" to b.id,
                "title" to b.title,
                "author" to b.author,
                "category" to b.category,
                "sourceType" to b.sourceType,
                "isLocal" to b.isLocal,
                "totalChapters" to b.totalChapters,
                "totalWordCount" to b.totalWordCount,
                "progressPercent" to b.progressPercent,
                "audioChaptersCount" to b.audioChaptersCount,
                "aiRating" to b.aiRating
            )
        }
        return gson.toJson(mapOf("ok" to true, "total" to all.size, "matched" to items.size, "books" to items))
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
        val res = repository.mcpClient.agentListServerBooks(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            query = q
        ).getOrThrow()
        return gson.toJson(res)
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

    // ==================== HTTP Fetch with Auto-Charset, CookieJar & Mobile-UA Retry ====================
    private fun fetchTextAutoCharset(url: String, referer: String? = null): HttpFetchResult {
        val userAgents = listOf(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Mobile Safari/537.36"
        )
        val fallbackRef = referer ?: runCatching {
            val u = URI(url)
            "${u.scheme}://${u.authority}/"
        }.getOrNull()

        var lastResult: HttpFetchResult? = null
        for ((attempt, ua) in userAgents.withIndex()) {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .apply {
                    if (!fallbackRef.isNullOrBlank()) header("Referer", fallbackRef)
                }
                .get()
                .build()

            crawlClient.newCall(req).execute().use { resp ->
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
}
