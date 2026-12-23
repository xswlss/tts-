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
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Built-in Book-Hunting & Sandboxed Server Management Tool Suite for the DeepSeek Agent Harness.
 *
 * Every tool is injected via standard OpenAI Function Calling JSON schemas and executed directly
 * inside the app (or over the approved VPS restricted book-download/directory endpoints).
 */
class BookAgentTools(
    private val context: Context,
    private val repository: BookRepository
) {
    private val gson: Gson = repository.mcpClient.gson
    private val importer = BookImporter(context, repository.database)

    private val crawlClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun humanLabel(toolName: String): String = when (toolName) {
        "web_search" -> "联网找书搜索"
        "fetch_webpage" -> "解析网页与目录"
        "crawl_novel_to_local" -> "爬取章节到本地书架"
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

    /** OpenAI-compatible `tools` schema array injected into every DeepSeek chat completion call. */
    fun buildToolDefinitionsJson(): JsonArray {
        val arr = JsonArray()
        arr.add(
            fnTool(
                name = "web_search",
                description = "联网搜索小说、公版书、TXT/EPUB直链或免费阅读目录页，返回标题、链接与摘要。",
                props = mapOf(
                    "query" to prop("string", "搜索关键词，例如 '钢铁是怎样炼成的 txt 下载' 或 '三体 在线阅读 目录'"),
                    "max_results" to prop("integer", "返回条数，默认 8，最大 15")
                ),
                required = listOf("query")
            )
        )
        arr.add(
            fnTool(
                name = "fetch_webpage",
                description = "抓取任意网页，自动识别 UTF-8/GBK 编码，提取网页标题、正文内容以及章节/下载链接列表。若手机直连失败可设 via_server=true 借服务器抓取。",
                props = mapOf(
                    "url" to prop("string", "要抓取的 http/https 完整网址"),
                    "mode" to prop("string", "提取模式：auto（默认，正文+链接）、chapters（优先提取章节目录链接）、text（侧重正文）"),
                    "via_server" to prop("boolean", "是否通过已连接的 VPS 服务器安全拉取该网页（默认 false）")
                ),
                required = listOf("url")
            )
        )
        arr.add(
            fnTool(
                name = "crawl_novel_to_local",
                description = "从小说目录页或显式章节链接数组批量爬取正文并直接存入手机本地书架，完成后立刻可阅读和听书。",
                props = mapOf(
                    "title" to prop("string", "书名"),
                    "author" to prop("string", "作者（可选，默认佚名）"),
                    "toc_url" to prop("string", "目录页 URL（会自动识别章节链接；若已提供 chapter_urls 可省略）"),
                    "chapter_urls" to propArray("string", "可选：显式指定要抓取的章节 URL 列表"),
                    "start_chapter" to prop("integer", "从目录第几章开始抓（0 为第一章，默认 0）"),
                    "max_chapters" to prop("integer", "本次最多抓取章数（默认 25，上限 120）"),
                    "category" to prop("string", "分类标签，默认 '猫娘爬书'")
                ),
                required = listOf("title")
            )
        )
        arr.add(
            fnTool(
                name = "download_url_to_local",
                description = "在手机端直接下载 .txt / .epub / .zip 小说文件并自动分章导入本地书架。",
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
                    "tags" to propArray("string", "3-5 个简短标签，如 ['科幻','经典','公版']"),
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
                description = "向 VPS 服务器下发受限下载命令：让服务器直接下载 TXT/EPUB/ZIP 直链到服务器书库、自动备份到 Google Drive 并同步回手机书架（服务器仅开放安全下载权限）。",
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

    // ==================== 1. Web Search (Bing + DuckDuckGo HTML fallback) ====================
    private fun execWebSearch(args: JsonObject, onStatus: (String) -> Unit): String {
        val query = args.str("query")
        require(query.isNotBlank()) { "搜索关键词 query 不能为空" }
        val maxResults = args.int("max_results", 8).coerceIn(1, 15)
        onStatus("正在搜索「$query」...")

        val results = mutableListOf<Map<String, String>>()
        val seenUrls = mutableSetOf<String>()

        // Primary: Bing CN HTML
        runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://cn.bing.com/search?q=$encoded&count=$maxResults"
            val html = fetchTextAutoCharset(url).first
            val doc = Jsoup.parse(html, url)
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

        // Fallback: DuckDuckGo HTML if Bing returned few results
        if (results.size < 3) {
            runCatching {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = "https://html.duckduckgo.com/html/?q=$encoded"
                val html = fetchTextAutoCharset(url).first
                val doc = Jsoup.parse(html, url)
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

        return gson.toJson(
            mapOf(
                "ok" to true,
                "query" to query,
                "count" to results.size,
                "results" to results
            )
        )
    }

    private fun extractDdgRealUrl(rawHref: String): String {
        if (rawHref.contains("uddg=")) {
            val encoded = rawHref.substringAfter("uddg=").substringBefore("&")
            return runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(rawHref)
        }
        return if (rawHref.startsWith("//")) "https:$rawHref" else rawHref
    }

    // ==================== 2. Fetch Webpage (Phone Direct OR Sandboxed VPS) ====================
    private suspend fun execFetchWebpage(args: JsonObject, onStatus: (String) -> Unit): String {
        val url = args.str("url")
        require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https 网址" }
        val mode = args.str("mode").lowercase().ifBlank { "auto" }
        val viaServer = args.bool("via_server", false)

        if (viaServer) {
            onStatus("正在借用 VPS 服务器安全抓取网页...")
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
                    "maxLinks" to if (mode == "chapters") 120 else 60
                )
            ).getOrThrow()
            return gson.toJson(res)
        }

        onStatus("正在解析网页内容...")
        val (html, finalUrl) = fetchTextAutoCharset(url)
        val doc = Jsoup.parse(html, finalUrl)
        val title = doc.title().trim()
        doc.select("script, style, noscript, iframe, nav, footer, header, .ad, .ads").remove()

        val allLinks = extractSmartLinks(doc, finalUrl, prioritizeChapters = (mode == "chapters"))
        val mainText = extractMainReadableText(doc)
        val textLimit = when (mode) {
            "text" -> 9000
            "chapters" -> 1500
            else -> 4500
        }
        val linkLimit = if (mode == "chapters") 120 else 50

        return gson.toJson(
            mapOf(
                "ok" to true,
                "finalUrl" to finalUrl,
                "title" to title,
                "textLength" to mainText.length,
                "textSnippet" to mainText.take(textLimit),
                "detectedLinksCount" to allLinks.size,
                "links" to allLinks.take(linkLimit)
            )
        )
    }

    // ==================== 3. Crawl Web Novel Chapters Directly into Local Bookshelf ====================
    private suspend fun execCrawlNovelToLocal(args: JsonObject, onStatus: (String) -> Unit): String {
        val title = args.str("title").ifBlank { "未命名网络小说" }
        val author = args.str("author").ifBlank { "佚名" }
        val tocUrl = args.str("toc_url")
        val category = args.str("category").ifBlank { "猫娘爬书" }
        val startIdx = args.int("start_chapter", 0).coerceAtLeast(0)
        val maxChapters = args.int("max_chapters", 25).coerceIn(1, 120)

        val chapterPairs = mutableListOf<Pair<String, String>>() // (chapterTitle, chapterUrl)
        val explicitUrls = args.stringList("chapter_urls")
        if (explicitUrls.isNotEmpty()) {
            explicitUrls.forEachIndexed { i, u ->
                if (u.startsWith("http")) chapterPairs.add("第 ${i + 1} 章" to u)
            }
        } else {
            require(tocUrl.startsWith("http://") || tocUrl.startsWith("https://")) {
                "请提供目录页 toc_url 或显式 chapter_urls 列表"
            }
            onStatus("正在解析目录页章节列表...")
            val (html, finalTocUrl) = fetchTextAutoCharset(tocUrl)
            val doc = Jsoup.parse(html, finalTocUrl)
            doc.select("script, style, nav, footer, header").remove()
            val links = extractSmartLinks(doc, finalTocUrl, prioritizeChapters = true)
            val chapterLike = links.filter { isLikelyChapterLink(it["text"].orEmpty()) }
            val picked = if (chapterLike.size >= 3) chapterLike else links
            for (item in picked) {
                val u = item["url"].orEmpty()
                val t = item["text"].orEmpty()
                if (u.startsWith("http") && t.isNotBlank()) {
                    chapterPairs.add(t to u)
                }
            }
        }

        require(chapterPairs.isNotEmpty()) { "未能在目录页识别出有效章节链接，请先用 fetch_webpage 核对页面结构" }
        val slice = chapterPairs.drop(startIdx).take(maxChapters)
        require(slice.isNotEmpty()) { "起始章节 start_chapter=$startIdx 超出目录总数 (${chapterPairs.size})" }

        val bookId = "crawl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val crawledChapters = mutableListOf<ChapterEntity>()
        var totalWords = 0L
        var failedCount = 0

        for ((offset, pair) in slice.withIndex()) {
            val (chTitleHint, chUrl) = pair
            onStatus("正在爬取第 ${offset + 1}/${slice.size} 章：$chTitleHint")
            val fetched = runCatching {
                val (chHtml, resolvedUrl) = fetchTextAutoCharset(chUrl)
                val chDoc = Jsoup.parse(chHtml, resolvedUrl)
                chDoc.select("script, style, noscript, iframe, nav, footer, header, .ad, .ads").remove()
                val body = extractMainReadableText(chDoc)
                val heading = chDoc.selectFirst("h1, h2, .bookname h1, .title")?.text()?.trim()
                    ?.takeIf { it.length in 2..60 }
                    ?: chTitleHint
                heading to body
            }.getOrNull()

            if (fetched == null || fetched.second.replace(Regex("\\s+"), "").length < 30) {
                failedCount++
                continue
            }
            val (finalTitle, body) = fetched
            val wc = body.count { !it.isWhitespace() }
            totalWords += wc
            crawledChapters.add(
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = crawledChapters.size,
                    title = finalTitle,
                    remoteUrl = chUrl,
                    content = body,
                    wordCount = wc,
                    isCached = true
                )
            )
            if (offset < slice.lastIndex) delay(220L)
        }

        require(crawledChapters.isNotEmpty()) { "尝试抓取 ${slice.size} 章但全部未提取到有效正文（可能遇到防爬或反代限制）" }

        val now = System.currentTimeMillis()
        val book = BookEntity(
            id = bookId,
            title = title,
            author = author,
            coverColorSeed = abs(title.hashCode()),
            description = "猫娘 Agent 联网爬取，共 ${crawledChapters.size} 章（约 $totalWords 字）",
            sourceType = BookSourceType.LOCAL_TXT.name,
            remoteBookUrl = tocUrl.ifBlank { slice.first().second },
            totalWordCount = totalWords,
            totalChapters = crawledChapters.size,
            lastReadTime = now,
            addedTime = now,
            category = category
        )

        repository.database.bookDao().upsertBook(book)
        repository.database.chapterDao().deleteChaptersForBook(bookId)
        repository.database.chapterDao().insertChapters(crawledChapters)

        return gson.toJson(
            mapOf(
                "ok" to true,
                "savedTo" to "手机本地书架",
                "bookId" to bookId,
                "title" to title,
                "author" to author,
                "chaptersCrawled" to crawledChapters.size,
                "failedChapters" to failedCount,
                "totalCatalogLinks" to chapterPairs.size,
                "totalWordCount" to totalWords
            )
        )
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
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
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
                ).getOrThrow()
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

    // ==================== HTML & Charset Helpers ====================
    private fun fetchTextAutoCharset(url: String): Pair<String, String> {
        val req = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()

        crawlClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("请求失败 HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            val finalUrl = resp.request.url.toString()
            val headerCharset = resp.body?.contentType()?.charset()?.name()
            val text = decodeHtmlBytes(bytes, headerCharset)
            return text to finalUrl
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
        // Strict UTF-8 check; if invalid UTF-8 bytes exist, fall back to GB18030 (common on Chinese novel sites)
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

    private fun extractMainReadableText(doc: org.jsoup.nodes.Document): String {
        val candidates = listOf(
            "#content", "#chaptercontent", "#BookText", ".content", ".read-content",
            ".chapter-content", ".novel-content", "article", "main"
        )
        for (sel in candidates) {
            val el = doc.selectFirst(sel) ?: continue
            val text = cleanHtmlElementText(el)
            if (text.length >= 180) return text
        }
        val paragraphs = doc.select("p").map { it.text().trim() }.filter { it.length >= 12 }
        if (paragraphs.sumOf { it.length } >= 200) {
            return paragraphs.joinToString("\n\n")
        }
        return cleanHtmlElementText(doc.body() ?: doc)
    }

    private fun cleanHtmlElementText(el: org.jsoup.nodes.Element): String {
        val clone = el.clone()
        clone.select("br").append("\\n")
        clone.select("p, div, li, h1, h2, h3").prepend("\\n")
        return clone.text()
            .replace("\\n", "\n")
            .replace("\u00A0", " ")
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n\\s*\\n\\s*\\n+"), "\n\n")
            .trim()
    }

    private fun extractSmartLinks(
        doc: org.jsoup.nodes.Document,
        baseUrl: String,
        prioritizeChapters: Boolean
    ): List<Map<String, String>> {
        val baseHost = runCatching { URI(baseUrl).host.orEmpty() }.getOrDefault("")
        val seen = mutableSetOf<String>()
        val chapterList = mutableListOf<Map<String, String>>()
        val otherList = mutableListOf<Map<String, String>>()

        for (a in doc.select("a[href]")) {
            val abs = a.absUrl("href").trim()
            val text = a.text().trim()
            if (!abs.startsWith("http://") && !abs.startsWith("https://")) continue
            if (text.isBlank() || text.length > 90) continue
            if (!seen.add(abs)) continue

            val item = mapOf("text" to text, "url" to abs)
            val isDownload = abs.lowercase().let { it.endsWith(".txt") || it.endsWith(".epub") || it.endsWith(".zip") } ||
                text.contains("下载") || text.contains("TXT", ignoreCase = true) || text.contains("EPUB", ignoreCase = true)
            val sameHost = runCatching { URI(abs).host == baseHost }.getOrDefault(false)
            if (isLikelyChapterLink(text) || (isDownload && !prioritizeChapters) || (prioritizeChapters && sameHost && text.length >= 4)) {
                chapterList.add(item)
            } else {
                otherList.add(item)
            }
        }
        return if (prioritizeChapters) chapterList + otherList else chapterList + otherList
    }

    private fun isLikelyChapterLink(text: String): Boolean {
        return Regex("第[零一二三四五六七八九十百千万0-9]+[章回节卷集部篇]|^\\d+[\\.、\\s]|序章|楔子|前言|尾声|番外")
            .containsMatchIn(text)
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
