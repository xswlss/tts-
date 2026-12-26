package com.example.agent

import android.content.Context
import android.util.Base64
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
import kotlinx.coroutines.CancellationException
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
    private val domainHealthStore: DomainHealthStore = DomainHealthStore(context),
    private val configStore: AgentConfigStore? = null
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

    private val searchEngine = BookSearchEngine(crawlClient, gson)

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
        "discover_books_by_tags" -> "按真实标签发现书籍/漫画"
        "search_comics_and_mirrors" -> "搜漫画与镜像/盗版书源"
        "crawl_fanqie_novel" -> "番茄解码直抓（含镜像补全）"
        "search_book_sources" -> "自定义书源检索"
        "fetch_webpage" -> "智能解析网页与目录"
        "crawl_novel_to_local" -> "按站点/书源规则爬书"
        "download_url_to_local" -> "直链下载到本地书架"
        "list_local_books" -> "按条件筛选本地书架"
        "search_book_cover" -> "精准搜索书籍封面"
        "set_book_cover" -> "为书籍设置封面"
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
                description = "【按真实标签搜书引擎】直接对接番茄小说260官方标签书库、晋江文学城精准分类书库、Bangumi真实Tag库、MangaDex 77标签中文漫画库及已导入 Legado 书源分类页！例如传 tags=['纯爱'] 会拉出真正打着纯爱标签的高口碑小说和漫画（绝不是标题凑字搜索）。支持小说/漫画/电子书类型与完结过滤。",
                props = mapOf(
                    "tags" to propArray("string", "必填：要匹配的真实标签列表，例如 ['纯爱']、['无限流', '悬疑']、['百合']、['无CP']、['甜宠']"),
                    "media_type" to prop("string", "可选：媒介类型，all（默认，小说+漫画）| novel（仅小说）| comic（仅漫画）| ebook（电子书直链）"),
                    "status" to prop("string", "可选：连载状态筛选，any（默认不限）| completed（完本/完结）| ongoing（连载）"),
                    "sort" to prop("string", "可选：排序方式，hot（默认最热）| rating（高分）| new（最新）"),
                    "page" to prop("integer", "可选：页码，默认 1（换一批传 2, 3...）"),
                    "exclude_tags" to propArray("string", "可选：要排雷/排除的标签，例如 ['后宫', '虐主']"),
                    "max_results" to prop("integer", "返回候选书籍条数，默认 14，最大 25")
                ),
                required = listOf("tags")
            )
        )
        arr.add(
            fnTool(
                name = "crawl_fanqie_novel",
                description = "【番茄小说官方全本直抓引擎】传入番茄 book_id、fanqienovel.com/page/... 链接或书名，优先通过已连 VPS 的番茄 App 原生自签协议批量拉取 100% 官方完整无截断正文（彻底突破网页前15章限制，单次最多500章！）；若未连 VPS 则自动用手机内置 dc027189e0ba4cd 离线解码 + 镜像补全。",
                props = mapOf(
                    "book_id" to prop("string", "番茄小说数字 book_id 或 fanqienovel.com/page/... 链接（若只知道书名可留空并传 title）"),
                    "title" to prop("string", "可选：书名（当未提供 book_id 时自动在全网定位该书的番茄 book_id）"),
                    "start_chapter" to prop("integer", "起始章节索引（0 表示第 1 章，默认 0）"),
                    "max_chapters" to prop("integer", "本次最多抓取章数（默认 50，上限 500）"),
                    "mirror_fallback" to prop("boolean", "未连 VPS 或原生接口缺章且网页被截断时，是否自动切镜像站补齐（默认 true）"),
                    "append_to_book_id" to prop("string", "可选：传入已有本地 bookId 时，将新抓章节追加到该书末尾"),
                    "category" to prop("string", "分类标签，默认 '番茄直抓'")
                )
            )
        )
        arr.add(
            fnTool(
                name = "search_comics_and_mirrors",
                description = "【漫画与镜像/盗版书专搜引擎】同时检索 MangaDex 中文漫画、Bangumi 漫画、中文免费漫画镜像站、镜像电子书/盗版小说站与 Gutendex 直链书库，支持按关键词或标签搜索漫画与全网镜像电子书。",
                props = mapOf(
                    "query" to prop("string", "书名、漫画名或题材关键词"),
                    "tags" to propArray("string", "可选：漫画/书源标签，例如 ['纯爱'] 或 ['百合']"),
                    "target_type" to prop("string", "检索目标：all（默认）| comic（漫画与漫画镜像站）| mirror_ebook（镜像书/盗版TXT/EPUB站）"),
                    "max_results" to prop("integer", "返回条数，默认 12，上限 20")
                ),
                required = listOf("query")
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
                description = "升级版跨站找书与并发探活工具：优先查已导入书源，再跨搜索引擎精准带引号检索镜像站与 TXT 直链（自动过滤百科/游戏/分词污染结果），自动跳过失效/反爬黑名单域名，并在工具内部【并发快速探测前 6 个候选站】是否真正可打开且含章节目录！直接返回 verifiedLive=true 的可用活站，大幅减少逐个试错。",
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
                description = "全网关键词搜索（优先调用 DeepSeek 官方自研 Search API，未开启或失败时自动回退必应/搜狗/DDG），自动防中文分词污染（支持《书名》或双引号精确匹配并过滤百科/游戏/词典垃圾结果），自动过滤失效/反爬黑名单域名并返回站点规则匹配等级。",
                props = mapOf(
                    "query" to prop("string", "搜索关键词（搜具体书名建议用《书名》或加双引号）"),
                    "exact_title" to prop("string", "可选：强制要求结果与该书名高度相关，过滤无关分词污染"),
                    "max_results" to prop("integer", "返回条数，默认 10，最大 15")
                ),
                required = listOf("query")
            )
        )
        arr.add(
            fnTool(
                name = "search_book_cover",
                description = "【精准找封面专用】多源精准检索小说/轻小说/出版书的高清封面图（依次检索 Bangumi 书籍库、用户已导入自定义书源、精准带引号必应图库与 Open Library），严格按书名相关性与竖版封面比例打分，彻底避免搜索引擎分词返回无关图片！找到合适图片后调用 set_book_cover 应用。",
                props = mapOf(
                    "title" to prop("string", "准确书名，例如 '我家女友没我可爱' 或 '圣女怎么可能是男孩子'"),
                    "author" to prop("string", "可选：作者名，辅助提高匹配度"),
                    "max_results" to prop("integer", "返回候选封面数量，默认 6，最大 12")
                ),
                required = listOf("title")
            )
        )
        arr.add(
            fnTool(
                name = "set_book_cover",
                description = "【为书籍设置/替换/清除封面】自动下载并校验封面图片（防 HTML 防盗链错误页），保存到手机本地离线加载，同时在已连接 VPS 服务器时自动同步上传至云端书库（备份 Google Drive 并同步给其他设备）。",
                props = mapOf(
                    "book_id" to prop("string", "目标书籍 ID（可从 list_local_books 或 server_list_books 获取）"),
                    "image_url" to prop("string", "封面图片直链 URL（http/https，clear=true 时可省略）"),
                    "referer" to prop("string", "可选：下载图片所需的 Referer 来源页 URL"),
                    "sync_to_server" to prop("boolean", "是否同时上传同步至已连接的 VPS 服务器（默认 true）"),
                    "clear" to prop("boolean", "设为 true 时清除该书现有封面（默认 false）")
                ),
                required = listOf("book_id")
            )
        )
        arr.add(
            fnTool(
                name = "fetch_webpage",
                description = "抓取公开网页，优先套用匹配的已导入书源规则，其次内置站点规则；遇到纯前端 JS 渲染空壳页时自动启用内置 WebView 渲染兜底，手机直连受阻时支持 DeepSeek 官方 Fetch API 或 via_server=true 借 VPS 抓取（遇验证码/人机校验则自动跳过并加入黑名单）。",
                props = mapOf(
                    "url" to prop("string", "要抓取的 http/https 完整网址"),
                    "mode" to prop("string", "提取模式：auto（默认）、chapters（侧重目录与下载链）、text（侧重正文与分页）"),
                    "via_server" to prop("boolean", "是否通过已连接的 VPS 服务器拉取该网页（默认 false）"),
                    "via_deepseek_fetch" to prop("boolean", "是否直接通过 DeepSeek 官方 Fetch API 拉取网页 Markdown（默认 false，直连失败时会自动回退尝试）"),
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
                description = "查看或筛选手机本地书架中的书籍：支持关键词 query、多标签筛选 tags（AND/OR）、分类 category、最低评分 min_rating，并返回书架全部可用标签 availableTags 以及每本书是否有封面 hasCover。",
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
                description = "查询或筛选已连接的 VPS 服务器书库目录：支持关键词 query、多标签 tags（AND/OR）、分类 category 与最低评分 min_rating，并返回书库可用标签 availableTags 与封面状态。",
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
                "crawl_fanqie_novel" -> execCrawlFanqieNovel(args, onStatusUpdate)
                "search_comics_and_mirrors" -> execSearchComicsAndMirrors(args, onStatusUpdate)
                "search_book_sources" -> execSearchBookSources(args, onStatusUpdate)
                "web_search" -> execWebSearch(args, onStatusUpdate)
                "search_novel_sources" -> execSearchNovelSources(args, onStatusUpdate)
                "search_book_cover" -> execSearchBookCover(args, onStatusUpdate)
                "set_book_cover" -> execSetBookCover(args, onStatusUpdate)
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

    // ==================== 0A. Discover New Books by Real Platform Tags (Fanqie/JJWXC/Bangumi/MangaDex + Legado Sources) ====================
    private suspend fun execDiscoverBooksByTags(args: JsonObject, onStatus: (String) -> Unit): String {
        val rawTags = args.stringList("tags")
        require(rawTags.isNotEmpty()) { "请至少提供一个标签 tags，例如 ['纯爱'] 或 ['无限流', '悬疑']" }
        val mediaType = args.str("media_type").lowercase(Locale.US).ifBlank { "all" }
        val status = args.str("status").lowercase(Locale.US).ifBlank { "any" }
        val sort = args.str("sort").lowercase(Locale.US).ifBlank { "hot" }
        val page = args.int("page", 1).coerceAtLeast(1)
        val excludeTags = args.stringList("exclude_tags")
        val maxResults = args.int("max_results", 14).coerceIn(3, 25)

        val engineStatus = when (status) {
            "completed", "finished", "完本", "完结" -> "finished"
            "ongoing", "serial", "连载" -> "ongoing"
            else -> "all"
        }
        val statusKeyword = when (engineStatus) {
            "finished" -> "完本"
            "ongoing" -> "连载"
            else -> ""
        }
        val effectiveTags = (rawTags + listOfNotNull(statusKeyword.takeIf { it.isNotBlank() })).distinct()

        // Step 1 (Primary): Real Structured Tag Databases (concurrent across Fanqie / JJWXC / Bangumi / MangaDex / Gutendex)
        val structuredResult = searchEngine.discoverByTagsAsync(
            tags = rawTags,
            mediaType = mediaType,
            status = engineStatus,
            sort = sort,
            page = page,
            limit = maxResults,
            excludeTags = excludeTags,
            onStatus = onStatus
        )
        val structuredOk = structuredResult["ok"] as? Boolean ?: false

        @Suppress("UNCHECKED_CAST")
        val platformBooks = (structuredResult["books"] as? List<Map<String, Any>>).orEmpty()
        @Suppress("UNCHECKED_CAST")
        val sourceDiagnostics = (structuredResult["sourceDiagnostics"] as? List<Map<String, Any>>).orEmpty()

        // Step 2: Query matching exploreUrl categories from enabled custom Legado book sources
        val sourceHits = mutableListOf<Map<String, Any>>()
        val enabledSources = bookSourceStore.getEnabledSources()
        if (enabledSources.isNotEmpty() && mediaType != "comic") {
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

        // Step 3 (Fallback only when structured real-tag databases returned < 4 results): targeted web booklists
        val discoveredFromWeb = if (platformBooks.size + sourceHits.size < 4 && mediaType != "comic") {
            val tagQueryBase = effectiveTags.joinToString(" ")
            val queries = listOf(
                "$tagQueryBase 小说 推荐 书单",
                "$tagQueryBase 高分 小说 排行 必看"
            )
            val webRawHits = mutableListOf<Map<String, String>>()
            val seenUrls = mutableSetOf<String>()
            for ((idx, q) in queries.withIndex()) {
                onStatus("结构化标签命中较少，补充检索书单 (${idx + 1}/${queries.size})：$q")
                val hits = runMultiEngineSearch(q, 8, filterBookPollution = true).kept
                for (h in hits) {
                    val u = h["url"].orEmpty()
                    if (u.isNotBlank() && seenUrls.add(u)) webRawHits.add(h)
                }
            }
            extractBookTitlesFromSearchResults(
                results = webRawHits,
                requestedTags = effectiveTags,
                excludeTags = excludeTags,
                limit = maxResults
            )
        } else {
            emptyList()
        }

        val overallOk = structuredOk || sourceHits.isNotEmpty() || discoveredFromWeb.isNotEmpty()
        return gson.toJson(
            mapOf(
                "ok" to overallOk,
                "structuredOk" to structuredOk,
                "tags" to rawTags,
                "mediaType" to mediaType,
                "status" to status,
                "excludeTags" to excludeTags,
                "matchedPlatformTags" to (structuredResult["matchedPlatformTags"] ?: emptyList<String>()),
                "sourceStats" to (structuredResult["sourceStats"] ?: emptyMap<String, Int>()),
                "sourceDiagnostics" to sourceDiagnostics,
                "platformTagBooksCount" to platformBooks.size,
                "platformTagBooks" to platformBooks.take(maxResults),
                "importedSourceCount" to enabledSources.size,
                "fromBookSourcesCount" to sourceHits.size,
                "fromBookSources" to sourceHits.take(maxResults),
                "webDiscoveredCount" to discoveredFromWeb.size,
                "webDiscoveredBooks" to discoveredFromWeb,
                "hint" to "rawTags/tags 仅代表平台真实原始标签，不包含用户查询词；matchedQueryTags 为明确命中的条件，unverifiedQueryTags 为暂未确认的条件（必须结合简介、目录或试读验证，禁止向用户虚报为已满足）。若 sourceDiagnostics 显示部分书源超时/失败，请如实说明。"
            )
        )
    }

    // ==================== 0A-2. Direct Fanqie Novel Crawler (Native Mobile Protocol via VPS + Offline Font Decode + Mirror Fallback) ====================
    private suspend fun execCrawlFanqieNovel(args: JsonObject, onStatus: (String) -> Unit): String {
        var rawBookId = searchEngine.extractFanqieBookId(args.str("book_id"))
        val titleHint = args.str("title")
        val startIdx = args.int("start_chapter", 0).coerceAtLeast(0)
        val maxChapters = args.int("max_chapters", 50).coerceIn(1, 500)
        val mirrorFallback = args.bool("mirror_fallback", true)
        val appendBookId = args.str("append_to_book_id")
        val category = args.str("category").ifBlank { "番茄直抓" }

        if (rawBookId.isBlank() && titleHint.isNotBlank()) {
            onStatus("正在定位《$titleHint》的番茄小说 book_id...")
            val hits = runMultiEngineSearch("site:fanqienovel.com/page $titleHint", 6, filterBookPollution = false).kept +
                runMultiEngineSearch("fanqienovel $titleHint 番茄小说", 6, filterBookPollution = false).kept
            rawBookId = hits.firstNotNullOfOrNull { h ->
                searchEngine.extractFanqieBookId(h["url"].orEmpty()).takeIf { it.isNotBlank() }
            }.orEmpty()
        }
        require(rawBookId.isNotBlank()) { "请提供番茄 book_id、fanqienovel.com/page/... 链接或准确的书名 title" }

        onStatus("正在解析番茄小说目录与明文元信息 (#$rawBookId)...")
        val detail = searchEngine.fetchFanqieBookDetail(rawBookId)
        require(detail.chapters.isNotEmpty()) { "番茄页面未解析到章节目录，bookId=$rawBookId" }

        val slice = detail.chapters.drop(startIdx).take(maxChapters)
        require(slice.isNotEmpty()) { "start_chapter=$startIdx 超出番茄总章数 (${detail.chapters.size})" }

        val existingBook = appendBookId.takeIf { it.isNotBlank() }?.let { repository.getBookById(it) }
        val existingChapters = if (existingBook != null) {
            repository.database.chapterDao().getAllChaptersOnce(existingBook.id)
        } else {
            emptyList()
        }
        val localBookId = existingBook?.id ?: "fanqie_${detail.bookId}"
        val indexOffset = existingChapters.size

        // Tier 1: Batch fetch full official chapters via VPS Fanqie Native Mobile Protocol (no 15-chapter web cap!)
        val prefs = repository.preferences.preferencesFlow.first()
        val mobileApiResults = mutableMapOf<String, Pair<String, String>>() // itemId -> (title, content)
        var mobileApiCount = 0
        if (prefs.isCloudApproved && prefs.mcpServerUrl.isNotBlank()) {
            val chunks = slice.chunked(20)
            for ((batchIdx, chunk) in chunks.withIndex()) {
                val fromNo = batchIdx * 20 + 1
                val toNo = minOf((batchIdx + 1) * 20, slice.size)
                onStatus("正在通过番茄 App 原生协议批量拉取第 $fromNo~$toNo/${slice.size} 章（无15章限制）...")
                val reqItems = chunk.map { mapOf("itemId" to it.itemId, "title" to it.title) }
                val batchResp = repository.mcpClient.agentFetchFanqieMobileChapters(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = detail.bookId,
                    items = reqItems
                ).getOrNull()

                val arr = batchResp?.getAsJsonArray("chapters")
                if (arr != null) {
                    for (el in arr) {
                        val o = el.asJsonObject
                        val id = o.get("itemId")?.asString.orEmpty()
                        val content = o.get("content")?.asString.orEmpty()
                        val title = o.get("title")?.asString.orEmpty()
                        val truncated = o.get("isTruncatedPreview")?.asBoolean ?: false
                        if (id.isNotBlank() && !truncated && content.replace(Regex("\\s+"), "").length >= 60) {
                            mobileApiResults[id] = title to content
                        }
                    }
                }
            }
        }

        var mirrorCatalog: List<Pair<String, String>>? = null
        var mirrorSiteName = ""
        var mirrorSearchAttempted = false
        var consecutiveWebTruncated = 0

        val crawledChapters = mutableListOf<ChapterEntity>()
        var fanqieDirectCount = 0
        var mirrorFilledCount = 0
        var truncatedKeptCount = 0
        var failedCount = 0
        var newWords = 0L

        for ((offset, chMeta) in slice.withIndex()) {
            val mobileHit = mobileApiResults[chMeta.itemId]
            if (mobileHit != null) {
                val (mTitle, mBody) = mobileHit
                val wc = mBody.count { !it.isWhitespace() }
                newWords += wc
                mobileApiCount++
                crawledChapters.add(
                    ChapterEntity(
                        bookId = localBookId,
                        chapterIndex = indexOffset + crawledChapters.size,
                        title = mTitle.ifBlank { chMeta.title },
                        remoteUrl = chMeta.url,
                        content = mBody,
                        wordCount = wc,
                        isCached = true
                    )
                )
                continue
            }

            // Tier 2 & 3 fallback (when VPS offline or single chapter missed): web font decode -> mirror supplement
            var finalBody = ""
            var finalTitle = chMeta.title
            var sourceUrl = chMeta.url

            val skipWebBecauseTruncated = mirrorCatalog != null && consecutiveWebTruncated >= 2
            val fqRes = if (skipWebBecauseTruncated) {
                null
            } else {
                onStatus("正在离线解码抓取番茄第 ${offset + 1}/${slice.size} 章：${chMeta.title}")
                runCatching { searchEngine.fetchFanqieChapterPlaintext(chMeta.itemId, chMeta.title) }.getOrNull()
            }

            if (fqRes != null) {
                finalBody = fqRes.text
                finalTitle = fqRes.title.ifBlank { chMeta.title }
            }

            if (fqRes != null && !fqRes.isTruncatedPreview && fqRes.wordCount >= 120) {
                fanqieDirectCount++
                consecutiveWebTruncated = 0
            } else if (mirrorFallback) {
                consecutiveWebTruncated++
                if (!mirrorSearchAttempted) {
                    mirrorSearchAttempted = true
                    onStatus("检测到番茄网页试读截断，正在自动寻找《${detail.title}》完整镜像源补全...")
                    val found = findBestMirrorCatalogForFanqie(detail.title, detail.author)
                    if (found != null) {
                        mirrorSiteName = found.first
                        mirrorCatalog = found.second
                    }
                }
                val mirrorUrl = mirrorCatalog?.let { findMatchingMirrorChapterUrl(it, chMeta.index, chMeta.title) }
                if (mirrorUrl != null) {
                    onStatus("正在从镜像源($mirrorSiteName)补全第 ${offset + 1}/${slice.size} 章：${chMeta.title}")
                    val mirRes = crawlSingleChapterWithPagination(
                        chUrl = mirrorUrl,
                        chTitleHint = chMeta.title,
                        referer = null,
                        viaServer = false
                    )
                    if (!mirRes.blocked && mirRes.body.replace(Regex("\\s+"), "").length > finalBody.length + 120) {
                        finalBody = mirRes.body
                        finalTitle = mirRes.title.ifBlank { chMeta.title }
                        sourceUrl = mirrorUrl
                        mirrorFilledCount++
                    } else if (finalBody.length >= 60) {
                        truncatedKeptCount++
                    }
                } else if (finalBody.length >= 60) {
                    truncatedKeptCount++
                }
            } else if (finalBody.length >= 60) {
                truncatedKeptCount++
            }

            if (finalBody.replace(Regex("\\s+"), "").length < 30) {
                failedCount++
                continue
            }

            val wc = finalBody.count { !it.isWhitespace() }
            newWords += wc
            crawledChapters.add(
                ChapterEntity(
                    bookId = localBookId,
                    chapterIndex = indexOffset + crawledChapters.size,
                    title = finalTitle,
                    remoteUrl = sourceUrl,
                    content = finalBody,
                    wordCount = wc,
                    isCached = true
                )
            )
            if (offset < slice.lastIndex) delay(150L)
        }

        require(crawledChapters.isNotEmpty()) { "未能抓取到有效番茄正文，请尝试用 search_novel_sources 换源" }

        val now = System.currentTimeMillis()
        val totalChaptersNow = existingChapters.size + crawledChapters.size
        val totalWordsNow = (existingBook?.totalWordCount ?: 0L) + newWords
        val descNote = buildString {
            append("番茄官方直抓（")
            if (mobileApiCount > 0) append("App原生协议 ${mobileApiCount} 章")
            if (fanqieDirectCount > 0) {
                if (mobileApiCount > 0) append("，")
                append("网页解码 ${fanqieDirectCount} 章")
            }
            if (mirrorFilledCount > 0) append("，镜像源 $mirrorSiteName 补全 $mirrorFilledCount 章")
            append("），共 $totalChaptersNow 章")
            if (detail.description.isNotBlank()) append("。").append(detail.description.take(120))
        }

        val book = if (existingBook != null) {
            existingBook.copy(
                description = descNote,
                totalWordCount = totalWordsNow,
                totalChapters = totalChaptersNow,
                lastReadTime = now
            )
        } else {
            BookEntity(
                id = localBookId,
                title = detail.title,
                author = detail.author,
                coverColorSeed = abs(detail.title.hashCode()),
                description = descNote,
                sourceType = BookSourceType.LOCAL_TXT.name,
                remoteBookUrl = detail.pageUrl,
                totalWordCount = totalWordsNow,
                totalChapters = totalChaptersNow,
                lastReadTime = now,
                addedTime = now,
                category = category
            )
        }

        repository.database.bookDao().upsertBook(book)
        if (existingBook == null) {
            repository.database.chapterDao().deleteChaptersForBook(localBookId)
        }
        repository.database.chapterDao().insertChapters(crawledChapters)

        val nextStart = startIdx + slice.size
        return gson.toJson(
            mapOf(
                "ok" to true,
                "savedTo" to "手机本地书架",
                "bookId" to localBookId,
                "fanqieBookId" to detail.bookId,
                "title" to detail.title,
                "author" to detail.author,
                "tags" to detail.tags,
                "chaptersCrawled" to crawledChapters.size,
                "mobileApiDecodedChapters" to mobileApiCount,
                "fanqieDirectDecodedChapters" to fanqieDirectCount,
                "mirrorSupplementedChapters" to mirrorFilledCount,
                "mirrorSourceUsed" to mirrorSiteName,
                "truncatedPreviewChapters" to truncatedKeptCount,
                "failedChapters" to failedCount,
                "totalCatalogLinks" to detail.chapters.size,
                "hasMoreChapters" to (nextStart < detail.chapters.size),
                "nextStartChapter" to if (nextStart < detail.chapters.size) nextStart else null,
                "totalWordCount" to totalWordsNow
            )
        )
    }

    private fun findBestMirrorCatalogForFanqie(title: String, author: String): Pair<String, List<Pair<String, String>>>? {
        val clean = NovelSiteRules.cleanBookTitle(title).ifBlank { title }
        val q = if (author.isNotBlank() && author != "佚名") "\"$clean\" $author 笔趣阁 最新章节 目录" else "\"$clean\" 笔趣阁 最新章节 目录"
        val hits = runMultiEngineSearch(q, 8, filterBookPollution = true).kept
            .filterNot { NovelSiteRules.isProtectedOfficialHost(it["url"].orEmpty()) }
            .sortedByDescending { NovelSiteRules.classifySourceUrl(it["url"].orEmpty(), it["title"].orEmpty(), it["snippet"].orEmpty()).second }

        for (hit in hits.take(4)) {
            val url = hit["url"].orEmpty()
            val rule = NovelSiteRules.matchRule(url)
            val fetched = runCatching { fetchTextAutoCharset(url) }.getOrNull() ?: continue
            if (fetched.statusCode !in 200..299) continue
            val doc = Jsoup.parse(fetched.text, fetched.finalUrl)
            val catalog = NovelSiteRules.extractCatalog(doc, fetched.finalUrl, rule)
            if (catalog.chapters.size >= 10) {
                val pairs = catalog.chapters.mapNotNull { m ->
                    val t = m["text"].orEmpty()
                    val u = m["url"].orEmpty()
                    if (t.isNotBlank() && u.startsWith("http")) t to u else null
                }
                if (pairs.size >= 10) return rule.name to pairs
            }
        }
        return null
    }

    private fun findMatchingMirrorChapterUrl(
        mirrorCatalog: List<Pair<String, String>>,
        expectedIndex: Int,
        expectedTitle: String
    ): String? {
        val normExpected = normalizeChapterTitleKey(expectedTitle)
        if (normExpected.length >= 2) {
            val byTitle = mirrorCatalog.firstOrNull { (t, _) ->
                val nt = normalizeChapterTitleKey(t)
                nt == normExpected || (nt.length >= 3 && (nt.contains(normExpected) || normExpected.contains(nt)))
            }
            if (byTitle != null) return byTitle.second
        }
        return mirrorCatalog.getOrNull(expectedIndex)?.second
    }

    private fun normalizeChapterTitleKey(raw: String): String =
        raw.replace(Regex("第[零〇一二三四五六七八九十百千万两0-9]+[章回节话]\\s*"), "")
            .replace(Regex("[\\s\\p{Punct}【】《》：:、，。！？]"), "")
            .lowercase(Locale.US)

    // ==================== 0A-3. Comics & Mirror/Pirate Ebook Hub Search ====================
    private suspend fun execSearchComicsAndMirrors(args: JsonObject, onStatus: (String) -> Unit): String {
        val query = args.str("query")
        val tags = args.stringList("tags")
        require(query.isNotBlank() || tags.isNotEmpty()) { "请提供搜索关键词 query 或标签 tags" }
        val targetType = args.str("target_type").lowercase(Locale.US).ifBlank { "all" }
        val maxResults = args.int("max_results", 12).coerceIn(3, 20)

        val results = mutableListOf<Map<String, Any>>()
        val seenUrls = mutableSetOf<String>()

        if (targetType == "all" || targetType == "comic") {
            onStatus("正在检索 MangaDex 中文漫画与漫画镜像站...")
            val mdList = runCatching {
                if (tags.isNotEmpty() && query.isBlank()) {
                    searchEngine.discoverMangaDexByTags(tags, page = 1, limit = 6)
                } else {
                    searchEngine.searchMangaDexByTitle(query.ifBlank { tags.first() }, limit = 6)
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            for (item in mdList) {
                if (seenUrls.add(item.url)) {
                    results.add(
                        mapOf(
                            "title" to item.title,
                            "platform" to item.platform,
                            "mediaType" to "comic",
                            "tags" to item.tags,
                            "status" to item.status,
                            "summary" to item.summary,
                            "url" to item.url
                        )
                    )
                }
            }

            val comicQuery = "${query.ifBlank { tags.joinToString(" ") }} 漫画 免费在线阅读 包子漫画 OR 拷贝漫画 OR 漫蛙 OR 动漫之家"
            onStatus("正在检索中文漫画镜像站点...")
            for (hit in runMultiEngineSearch(comicQuery, 8, filterBookPollution = false).kept) {
                val u = hit["url"].orEmpty()
                if (seenUrls.add(u)) {
                    results.add(
                        mapOf(
                            "title" to hit["title"].orEmpty(),
                            "platform" to "漫画镜像站",
                            "mediaType" to "comic",
                            "tags" to tags,
                            "summary" to hit["snippet"].orEmpty(),
                            "url" to u
                        )
                    )
                }
            }
        }

        if (targetType == "all" || targetType == "mirror_ebook") {
            val baseQ = query.ifBlank { tags.joinToString(" ") }
            onStatus("正在检索镜像电子书库与盗版 TXT/EPUB 站...")
            val mirrorQueries = listOf(
                "$baseQ epub OR txt 全本下载 电子书 镜像",
                "$baseQ 笔趣阁 OR 69书吧 OR 知轩藏书 OR 爱下电子书 OR 全本小说网"
            )
            for (mq in mirrorQueries) {
                for (hit in runMultiEngineSearch(mq, 8, filterBookPollution = true).kept) {
                    val u = hit["url"].orEmpty()
                    if (!seenUrls.add(u)) continue
                    val (tier, score) = NovelSiteRules.classifySourceUrl(u, hit["title"].orEmpty(), hit["snippet"].orEmpty())
                    val rule = NovelSiteRules.matchRule(u)
                    results.add(
                        mapOf(
                            "title" to hit["title"].orEmpty(),
                            "platform" to rule.name,
                            "mediaType" to "mirror_ebook",
                            "sourceTier" to tier,
                            "score" to score,
                            "summary" to hit["snippet"].orEmpty(),
                            "url" to u
                        )
                    )
                }
            }

            runCatching {
                for (g in searchEngine.searchGutendex(baseQ, 3)) {
                    if (seenUrls.add(g.url)) {
                        results.add(
                            mapOf(
                                "title" to g.title,
                                "platform" to g.platform,
                                "mediaType" to "ebook",
                                "sourceTier" to "direct_download",
                                "summary" to g.crawlHint,
                                "url" to g.url
                            )
                        )
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "query" to query,
                "tags" to tags,
                "targetType" to targetType,
                "count" to results.take(maxResults).size,
                "results" to results.take(maxResults)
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
                        "coverUrl" to it.coverUrl,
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

    // ==================== 1. Web Search (Bing CN + Sogou + DuckDuckGo, Anti-Pollution & Blocklist-Aware) ====================
    private fun execWebSearch(args: JsonObject, onStatus: (String) -> Unit): String {
        val query = args.str("query")
        require(query.isNotBlank()) { "搜索关键词 query 不能为空" }
        val explicitTitle = args.str("exact_title").takeIf { it.isNotBlank() }
        val autoTitle = explicitTitle ?: extractQuotedOrCoreTitle(query)
        val filterPollution = explicitTitle != null || isBookOrCoverRelatedQuery(query)
        val maxResults = args.int("max_results", 10).coerceIn(1, 15)
        onStatus("正在全网精准搜索「$query」...")

        val searchOutcome = runMultiEngineSearch(
            query = query,
            maxResults = maxResults + 4,
            exactTitleHint = autoTitle,
            filterBookPollution = filterPollution
        )
        var skippedBlocked = 0
        val enriched = mutableListOf<Map<String, Any>>()
        for (item in searchOutcome.kept) {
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
            val relScore = if (!autoTitle.isNullOrBlank()) {
                (computeChineseTitleRelevance(autoTitle, title, snippet) * 100).toInt()
            } else 100
            enriched.add(
                mapOf(
                    "title" to title,
                    "url" to url,
                    "snippet" to snippet,
                    "sourceTier" to tier,
                    "matchedRule" to rule.name,
                    "isProtectedOfficial" to rule.isProtectedPlatform,
                    "titleRelevance" to relScore,
                    "score" to (score + healthBonus)
                )
            )
            if (enriched.size >= maxResults) break
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "query" to query,
                "searchEngine" to searchOutcome.engineUsed,
                "searchFallbackReason" to searchOutcome.fallbackReason,
                "exactTitleFilter" to autoTitle.orEmpty(),
                "count" to enriched.size,
                "filteredPollutionCount" to searchOutcome.droppedCount,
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
                        "coverUrl" to hit.coverUrl,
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

        // Step 2: Multi-engine web search with DeepSeek Search API priority + strict anti-pollution filtering
        val baseTerm = if (author.isNotBlank() && author != "佚名") "$cleanTitle $author" else cleanTitle
        val queries = buildList {
            add("$baseTerm 笔趣阁 最新章节 目录")
            add("$baseTerm 全文阅读 无弹窗 69书吧 OR 顶点 OR 飘天")
            if (preferTxt) add("$baseTerm txt 全本免费下载")
            add("$cleanTitle 在线阅读 免费 全本小说网")
        }

        val webCandidates = mutableListOf<Map<String, Any>>()
        var skippedBlockedHosts = 0
        var filteredPollutionCount = 0
        val usedEngines = linkedSetOf<String>()

        for ((idx, q) in queries.withIndex()) {
            onStatus("正在跨站精准搜索候选书源 (${idx + 1}/${queries.size})：$q")
            val searchOutcome = runMultiEngineSearch(
                query = q,
                maxResults = 8,
                exactTitleHint = cleanTitle,
                filterBookPollution = true
            )
            usedEngines.add(searchOutcome.engineUsed)
            filteredPollutionCount += searchOutcome.droppedCount
            for (hit in searchOutcome.kept) {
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
                "并发预检未找到可直接抓取的免拦截活站（已自动屏蔽 ${probeFailedSummary.size} 个失败/反爬域名，并过滤 $filteredPollutionCount 条无关分词污染结果）。【止损建议】请直接向主人汇报本次结果，不要再连续盲试未知网站；建议主人：1) 在「Agent 设置 → 自定义书源管理」导入可用 Legado 书源，或 2) 换关键词/书名或直接提供网页/TXT 链接。"
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "bookTitle" to cleanTitle,
                "author" to author,
                "searchEnginesUsed" to usedEngines.toList(),
                "count" to combined.size,
                "verifiedLiveCount" to liveCount,
                "crawlableMirrorCount" to combined.count { it["isProtectedOfficial"] == false },
                "filteredPollutionCount" to filteredPollutionCount,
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

    private fun resolveDeepSeekOfficialCredentials(): Pair<String, String>? {
        val cfg = configStore?.config?.value ?: return null
        if (!cfg.useDeepSeekSearchApi) return null
        if (cfg.providerId != LlmProviderRegistry.DEEPSEEK_PROVIDER_ID) return null
        val key = cfg.apiKey.trim()
        if (key.isBlank()) return null
        val baseUrl = cfg.baseUrl.trim().ifBlank {
            LlmProviderRegistry.findById(LlmProviderRegistry.DEEPSEEK_PROVIDER_ID).defaultBaseUrl
        }
        return baseUrl to key
    }

    private fun callDeepSeekSearchApi(
        query: String,
        oriQuestion: String,
        count: Int,
        baseUrl: String,
        apiKey: String
    ): Result<List<Map<String, String>>> = runCatching {
        val endpoint = LlmProviderRegistry.resolveDeepSeekToolsEndpoint(baseUrl, "search")
        val payload = JsonObject().apply {
            addProperty("query", query.take(2000))
            addProperty("count", count.coerceIn(1, 30))
            if (oriQuestion.isNotBlank()) {
                addProperty("ori_question", oriQuestion.take(1000))
            }
            addProperty("need_content", false)
        }
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(gson.toJson(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        crawlClient.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("DeepSeek Search API HTTP ${resp.code}: ${bodyStr.take(160)}")
            }
            parseDeepSeekSearchResponse(bodyStr)
        }
    }

    private fun callDeepSeekFetchApi(
        targetUrl: String,
        baseUrl: String,
        apiKey: String
    ): Result<Pair<String, String>> = runCatching {
        val endpoint = LlmProviderRegistry.resolveDeepSeekToolsEndpoint(baseUrl, "fetch")
        val payload = JsonObject().apply {
            addProperty("url", targetUrl.take(8192))
        }
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(gson.toJson(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        crawlClient.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("DeepSeek Fetch API HTTP ${resp.code}: ${bodyStr.take(160)}")
            }
            parseDeepSeekFetchResponse(bodyStr)
                ?: error("DeepSeek Fetch API 返回正文为空")
        }
    }

    private fun runMultiEngineSearch(
        query: String,
        maxResults: Int,
        exactTitleHint: String? = null,
        filterBookPollution: Boolean = false
    ): PollutionFilterOutcome {
        val strictQuery = buildAntiPollutionSearchQuery(query, exactTitleHint, filterBookPollution)
        var totalDropped = 0
        val merged = mutableListOf<Map<String, String>>()
        val seen = mutableSetOf<String>()
        var engineUsed = "bing_sogou"
        var fallbackReason = ""

        // Step 0: Prefer DeepSeek Official In-House Search API when DeepSeek Official provider & toggle are active
        val dsCreds = resolveDeepSeekOfficialCredentials()
        if (dsCreds != null) {
            val (dsBase, dsKey) = dsCreds
            val dsRes = callDeepSeekSearchApi(
                query = strictQuery,
                oriQuestion = query,
                count = (maxResults + 6).coerceAtMost(25),
                baseUrl = dsBase,
                apiKey = dsKey
            )
            if (dsRes.isSuccess) {
                val filteredDs = filterPollutedSearchResults(
                    results = dsRes.getOrDefault(emptyList()),
                    exactTitleHint = exactTitleHint,
                    filterBookPollution = filterBookPollution,
                    rawQuery = query
                )
                totalDropped += filteredDs.droppedCount
                for (item in filteredDs.kept) {
                    val u = item["url"].orEmpty()
                    if (u.isNotBlank() && seen.add(u)) merged.add(item)
                }

                // Retry unquoted once via DeepSeek Search if strict quoted query had very few hits
                if (merged.size < 3 && strictQuery != query) {
                    val dsLoose = callDeepSeekSearchApi(
                        query = query,
                        oriQuestion = query,
                        count = (maxResults + 6).coerceAtMost(25),
                        baseUrl = dsBase,
                        apiKey = dsKey
                    )
                    if (dsLoose.isSuccess) {
                        val filteredLoose = filterPollutedSearchResults(
                            results = dsLoose.getOrDefault(emptyList()),
                            exactTitleHint = exactTitleHint,
                            filterBookPollution = filterBookPollution,
                            rawQuery = query
                        )
                        totalDropped += filteredLoose.droppedCount
                        for (item in filteredLoose.kept) {
                            val u = item["url"].orEmpty()
                            if (u.isNotBlank() && seen.add(u)) merged.add(item)
                        }
                    }
                }

                if (merged.size >= 2) {
                    val sortedDs = sortSearchResultsByRelevance(merged, exactTitleHint)
                    return PollutionFilterOutcome(
                        kept = sortedDs.take(maxResults),
                        droppedCount = totalDropped,
                        engineUsed = "deepseek_search_api",
                        fallbackReason = ""
                    )
                }
                engineUsed = "deepseek_search_api+bing_sogou_fallback"
                fallbackReason = "DeepSeek Search 有效结果较少(${merged.size}条)，已补充必应/搜狗"
            } else {
                engineUsed = "bing_sogou_fallback"
                fallbackReason = dsRes.exceptionOrNull()?.message?.take(120).orEmpty()
            }
        }

        // Step 1: Bing CN + Sogou (+ DDG fallback) with strict anti-pollution quoting & relevance filtering
        val firstRaw = fetchRawMultiEngineSearch(strictQuery, maxResults + 6, includeDdg = exactTitleHint.isNullOrBlank())
        val firstFiltered = filterPollutedSearchResults(
            results = firstRaw,
            exactTitleHint = exactTitleHint,
            filterBookPollution = filterBookPollution,
            rawQuery = query
        )
        totalDropped += firstFiltered.droppedCount
        for (item in firstFiltered.kept) {
            val u = item["url"].orEmpty()
            if (u.isNotBlank() && seen.add(u)) merged.add(item)
        }

        if (merged.size < 3 && strictQuery != query) {
            val fallbackRaw = fetchRawMultiEngineSearch(query, maxResults + 6, includeDdg = true)
            val fallbackFiltered = filterPollutedSearchResults(
                results = fallbackRaw,
                exactTitleHint = exactTitleHint,
                filterBookPollution = filterBookPollution,
                rawQuery = query
            )
            totalDropped += fallbackFiltered.droppedCount
            for (item in fallbackFiltered.kept) {
                val u = item["url"].orEmpty()
                if (u.isNotBlank() && seen.add(u)) merged.add(item)
            }
        }

        val sorted = sortSearchResultsByRelevance(merged, exactTitleHint)
        return PollutionFilterOutcome(
            kept = sorted.take(maxResults),
            droppedCount = totalDropped,
            engineUsed = engineUsed,
            fallbackReason = fallbackReason
        )
    }

    private fun sortSearchResultsByRelevance(
        items: List<Map<String, String>>,
        exactTitleHint: String?
    ): List<Map<String, String>> {
        if (exactTitleHint.isNullOrBlank()) return items
        return items.sortedByDescending { item ->
            val rel = computeChineseTitleRelevance(
                exactTitleHint,
                item["title"].orEmpty(),
                item["snippet"].orEmpty()
            )
            val rerank = item["rerankScore"]?.toDoubleOrNull() ?: 0.0
            rel * 10.0 + rerank.coerceIn(0.0, 3.0)
        }
    }

    private fun fetchRawMultiEngineSearch(
        query: String,
        maxResults: Int,
        includeDdg: Boolean
    ): List<Map<String, String>> {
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
        if (includeDdg && results.size < 4) {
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

    // ==================== 1C. Precision Book Cover Search (Bangumi + Legado + Quoted Bing Image + OpenLibrary) ====================
    private suspend fun execSearchBookCover(args: JsonObject, onStatus: (String) -> Unit): String {
        val rawTitle = args.str("title")
        require(rawTitle.isNotBlank()) { "请提供准确的书名 title" }
        val cleanTitle = NovelSiteRules.cleanBookTitle(rawTitle).ifBlank { rawTitle }
        val author = args.str("author")
        val maxResults = args.int("max_results", 6).coerceIn(1, 12)

        val candidates = mutableListOf<CoverSearchCandidate>()
        val sourceStats = linkedMapOf<String, Int>()

        // Source 1: Bangumi Public Book API (type=1 = Books / Light Novels / Novels)
        onStatus("正在检索 Bangumi 书籍封面库：「$cleanTitle」...")
        runCatching {
            val encoded = URLEncoder.encode(cleanTitle, "UTF-8").replace("+", "%20")
            val bgmUrl = "https://api.bgm.tv/search/subject/$encoded?type=1&responseGroup=small&max_results=8"
            val req = Request.Builder()
                .url(bgmUrl)
                .header("User-Agent", "ai-free-audiobook/1.0 (https://github.com/xswlss/tts-)")
                .header("Accept", "application/json")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val parsed = parseBangumiCoverCandidates(body, cleanTitle)
                    sourceStats["bangumi"] = parsed.size
                    candidates.addAll(parsed)
                }
            }
        }

        // Source 2: User-imported Legado book sources (ruleSearch.coverUrl)
        val enabledSources = bookSourceStore.getEnabledSources()
        if (enabledSources.isNotEmpty()) {
            onStatus("正在检索已导入自定义书源的书籍封面...")
            val hits = queryBookSourcesByKeyword(enabledSources, cleanTitle, limitPerSource = 4)
            var count = 0
            for (h in hits) {
                if (!h.coverUrl.startsWith("http", ignoreCase = true)) continue
                val rel = computeChineseTitleRelevance(cleanTitle, h.title, h.intro)
                if (rel < 0.45) continue
                count++
                candidates.add(
                    CoverSearchCandidate(
                        imageUrl = h.coverUrl,
                        title = h.title,
                        source = "book_source:${h.sourceName}",
                        referer = h.bookUrl.ifBlank { h.sourceUrl },
                        relevanceScore = rel,
                        rankScore = (rel * 100.0 + 25.0)
                    )
                )
            }
            sourceStats["legado_sources"] = count
        }

        // Source 3: Exact-quoted Bing Image Search (strict relevance + portrait book-cover ratio scoring)
        onStatus("正在精准检索必应书封图库：「\"$cleanTitle\" 封面」...")
        runCatching {
            val qStr = if (author.isNotBlank() && author != "佚名") {
                "\"$cleanTitle\" \"$author\" 小说 封面"
            } else {
                "\"$cleanTitle\" 小说 封面"
            }
            val bingImgUrl = "https://cn.bing.com/images/search?q=${URLEncoder.encode(qStr, "UTF-8")}&first=1&tsc=ImageHoverTitle"
            val fetched = fetchTextAutoCharset(bingImgUrl, client = probeClient)
            if (fetched.statusCode in 200..299) {
                val parsed = parseBingImageCandidates(fetched.text, cleanTitle, author)
                sourceStats["bing_images"] = parsed.size
                candidates.addAll(parsed)
            }
        }

        // Source 4: Open Library Cover API fallback (great for published / English / translated titles)
        if (candidates.size < 3 || cleanTitle.any { it in 'a'..'z' || it in 'A'..'Z' }) {
            onStatus("正在补充检索 Open Library 封面库...")
            runCatching {
                val olUrl = "https://openlibrary.org/search.json?title=${URLEncoder.encode(cleanTitle, "UTF-8")}&limit=6"
                val fetched = fetchTextAutoCharset(olUrl, client = probeClient)
                if (fetched.statusCode in 200..299) {
                    val parsed = parseOpenLibraryCoverCandidates(fetched.text, cleanTitle)
                    sourceStats["open_library"] = parsed.size
                    candidates.addAll(parsed)
                }
            }
        }

        val deduped = candidates
            .distinctBy { it.imageUrl }
            .sortedByDescending { it.rankScore }
            .take(maxResults)

        return gson.toJson(
            mapOf(
                "ok" to true,
                "title" to cleanTitle,
                "author" to author,
                "count" to deduped.size,
                "sourceStats" to sourceStats,
                "candidates" to deduped.map { c ->
                    mapOf(
                        "imageUrl" to c.imageUrl,
                        "title" to c.title,
                        "source" to c.source,
                        "width" to c.width,
                        "height" to c.height,
                        "referer" to c.referer,
                        "relevancePercent" to (c.relevanceScore * 100).toInt()
                    )
                },
                "hint" to if (deduped.isNotEmpty()) {
                    "已找到 ${deduped.size} 张与《$cleanTitle》高相关的候选封面（已自动剔除分词污染与非竖版杂图）。请挑选相关性最高且清晰的 imageUrl，直接调用 set_book_cover(book_id, image_url, referer) 为书籍应用封面！"
                } else {
                    "暂未检索到与《$cleanTitle》高匹配的正规书封（已拦截低相关污染图）。可尝试去掉副标题/别名再调一次 search_book_cover，或让主人直接提供封面图链接。"
                }
            )
        )
    }

    // ==================== 1D. Apply / Download / Sync Book Cover ====================
    private suspend fun execSetBookCover(args: JsonObject, onStatus: (String) -> Unit): String {
        val bookId = args.str("book_id")
        require(bookId.isNotBlank()) { "请提供目标书籍的 book_id" }
        val clear = args.bool("clear", false)
        val syncToServer = args.bool("sync_to_server", true)
        val imageUrl = args.str("image_url")
        val explicitReferer = args.str("referer").takeIf { it.isNotBlank() }

        val localBook = repository.getBookById(bookId)
        val prefs = repository.preferences.preferencesFlow.first()
        if (localBook == null && !prefs.isCloudApproved) {
            error("本地书架未找到书籍 $bookId，且当前未连接 VPS 服务器。")
        }

        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        val bookLabel = localBook?.title ?: bookId

        if (clear) {
            onStatus("正在清除《$bookLabel》封面...")
            localBook?.coverUrl?.let { oldPath ->
                val oldFile = File(oldPath)
                if (oldFile.exists() && oldFile.parentFile?.absolutePath == coversDir.absolutePath) {
                    runCatching { oldFile.delete() }
                }
            }
            if (localBook != null) {
                repository.updateBookCover(bookId, null)
            }
            var syncedToServer = false
            var serverNote = ""
            if (syncToServer && prefs.isCloudApproved) {
                val res = repository.mcpClient.agentSetServerBookCover(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = bookId,
                    payload = mapOf("clear" to true)
                )
                if (res.isSuccess) {
                    syncedToServer = true
                } else {
                    serverNote = res.exceptionOrNull()?.message.orEmpty()
                }
            }
            return gson.toJson(
                mapOf(
                    "ok" to true,
                    "cleared" to true,
                    "bookId" to bookId,
                    "title" to bookLabel,
                    "syncedToServer" to syncedToServer,
                    "serverSyncNote" to serverNote
                )
            )
        }

        require(imageUrl.startsWith("http://", ignoreCase = true) || imageUrl.startsWith("https://", ignoreCase = true)) {
            "请提供有效的 http/https 封面图片链接 image_url，或设置 clear=true 清除封面"
        }

        onStatus("正在下载并校验《$bookLabel》封面图...")
        val originRef = explicitReferer ?: runCatching {
            val u = URI(imageUrl)
            "${u.scheme}://${u.authority}/"
        }.getOrNull()

        val req = Request.Builder()
            .url(imageUrl)
            .header("User-Agent", DESKTOP_CHROME_UA)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .apply { if (!originRef.isNullOrBlank()) header("Referer", originRef) }
            .get()
            .build()

        val imageBytes = crawlClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("下载封面图片失败 (HTTP ${resp.code})，请换一张候选图重试")
            val body = resp.body ?: error("封面图片响应为空")
            val maxCoverBytes = 10 * 1024 * 1024
            val contentLen = body.contentLength()
            if (contentLen > maxCoverBytes) error("封面图片过大（超过 10 MB），请换一张较小的图片")
            val bytes = body.bytes()
            if (bytes.size > maxCoverBytes) error("封面图片超过 10 MB 限制")
            bytes
        }

        val format = detectImageFormatFromBytes(imageBytes)
            ?: error("下载到的内容不是有效图片（可能是防盗链 HTML 错误页），请换一张候选封面链接重试")

        val safeSlug = bookId.replace(Regex("[^a-zA-Z0-9._-]+"), "_").take(64).ifBlank { "book" }
        // Remove previous local cover file for this book if present
        localBook?.coverUrl?.let { oldPath ->
            val oldFile = File(oldPath)
            if (oldFile.exists() && oldFile.parentFile?.absolutePath == coversDir.absolutePath) {
                runCatching { oldFile.delete() }
            }
        }
        val outFile = File(coversDir, "${safeSlug}_${System.currentTimeMillis()}.${format.ext}")
        outFile.writeBytes(imageBytes)

        var updatedLocal = false
        if (localBook != null) {
            repository.updateBookCover(bookId, outFile.absolutePath)
            updatedLocal = true
        }

        var syncedToServer = false
        var serverCoverUrl: String? = null
        var serverNote = ""
        if (syncToServer && prefs.isCloudApproved) {
            onStatus("正在将《$bookLabel》封面同步至 VPS 服务器...")
            val b64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
            val res = repository.mcpClient.agentSetServerBookCover(
                baseUrl = prefs.mcpServerUrl,
                deviceId = prefs.deviceId,
                deviceToken = prefs.deviceToken,
                bookId = bookId,
                payload = mapOf(
                    "imageBase64" to b64,
                    "mimeType" to format.mimeType
                )
            )
            if (res.isSuccess) {
                syncedToServer = true
                serverCoverUrl = res.getOrNull()?.get("coverUrl")?.takeIf { !it.isJsonNull }?.asString
                if (!updatedLocal) {
                    runCatching { repository.syncWithMcp() }
                }
            } else {
                val errMsg = res.exceptionOrNull()?.message.orEmpty()
                serverNote = if (errMsg.contains("404") || errMsg.contains("不存在")) {
                    "该书目前仅保存在手机本地，未同步到服务器（可先上传书籍后再同步封面）"
                } else {
                    "服务器封面同步未完成：$errMsg"
                }
            }
        }

        return gson.toJson(
            mapOf(
                "ok" to true,
                "bookId" to bookId,
                "title" to bookLabel,
                "updatedLocal" to updatedLocal,
                "localCoverPath" to outFile.absolutePath,
                "mimeType" to format.mimeType,
                "fileSizeBytes" to imageBytes.size,
                "syncedToServer" to syncedToServer,
                "serverCoverUrl" to serverCoverUrl.orEmpty(),
                "serverSyncNote" to serverNote,
                "message" to "已为《$bookLabel》设置新封面${if (syncedToServer) "并同步托管到 VPS 服务器" else "（已保存在手机本地）"}，返回书架即可看到新封面！"
            )
        )
    }

    // ==================== 2. Fetch Webpage (Custom Book Source + Site Rules + WebView + DeepSeek Fetch Fallback) ====================
    private suspend fun execFetchWebpage(args: JsonObject, onStatus: (String) -> Unit): String {
        val url = args.str("url")
        require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https 网址" }
        val mode = args.str("mode").lowercase(Locale.US).ifBlank { "auto" }
        val viaServer = args.bool("via_server", false)
        val viaDeepSeekFetch = args.bool("via_deepseek_fetch", false)
        val forceWebView = args.bool("use_webview", false)
        val forceRetry = args.bool("force_retry", false)
        val textLimit = when (mode) {
            "text" -> 9000
            "chapters" -> 1500
            else -> 4500
        }
        val linkLimit = if (mode == "chapters") 140 else 60

        if (!forceRetry && !viaServer && !viaDeepSeekFetch && domainHealthStore.isBlocked(url)) {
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

        if (viaDeepSeekFetch) {
            val dsCreds = resolveDeepSeekOfficialCredentials()
                ?: error("当前未开启 DeepSeek 官方搜索/抓取 API 或未配置官方密钥，请关闭 via_deepseek_fetch 或在设置中开启")
            onStatus("正在通过 DeepSeek 官方 Fetch API 抓取网页...")
            val (dsTitle, dsContent) = callDeepSeekFetchApi(url, dsCreds.first, dsCreds.second).getOrThrow()
            val links = extractMarkdownLinks(dsContent, url, linkLimit)
            return gson.toJson(
                mapOf(
                    "ok" to true,
                    "httpStatus" to 200,
                    "usedDeepSeekFetch" to true,
                    "finalUrl" to url,
                    "title" to dsTitle,
                    "matchedRule" to "DeepSeek 官方 Fetch API",
                    "blocked" to false,
                    "textLength" to dsContent.length,
                    "textSnippet" to dsContent.take(textLimit),
                    "chaptersCount" to links.size,
                    "links" to links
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
            runCatching { fetchTextAutoCharset(url, customHeaders = customHeaders) }
                .getOrElse { HttpFetchResult(text = "", finalUrl = url, statusCode = 599) }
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
        if (!forceWebView && fetched.statusCode in 200..299 && WebViewPageFetcher.shouldTryWebViewFallback(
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

        // Automatic DeepSeek Official Fetch API fallback when direct mobile fetch fails or gets blocked (non-CAPTCHA)
        val isDirectWeakOrFailed = fetched.statusCode !in 200..299 ||
            (block.blocked && !WebViewPageFetcher.detectCaptchaOrBotGate(fetched.text)) ||
            (chapter.text.length < 100 && catalog.chapters.isEmpty() && catalog.downloadLinks.isEmpty())
        val dsCreds = if (isDirectWeakOrFailed && !rule.isProtectedPlatform) resolveDeepSeekOfficialCredentials() else null
        if (dsCreds != null) {
            onStatus("手机直连受阻，自动启用 DeepSeek 官方 Fetch API 兜底抓取...")
            val dsFetched = callDeepSeekFetchApi(fetched.finalUrl, dsCreds.first, dsCreds.second)
            if (dsFetched.isSuccess) {
                val (dsTitle, dsContent) = dsFetched.getOrThrow()
                if (dsContent.length >= 120) {
                    domainHealthStore.recordSuccess(fetched.finalUrl)
                    val links = extractMarkdownLinks(dsContent, fetched.finalUrl, linkLimit)
                    return gson.toJson(
                        mapOf(
                            "ok" to true,
                            "httpStatus" to 200,
                            "usedWebView" to fetched.usedWebView,
                            "usedDeepSeekFetch" to true,
                            "finalUrl" to fetched.finalUrl,
                            "title" to dsTitle.ifBlank { doc.title().trim() },
                            "matchedRule" to "DeepSeek 官方 Fetch API（兜底）",
                            "blocked" to false,
                            "textLength" to dsContent.length,
                            "textSnippet" to dsContent.take(textLimit),
                            "chaptersCount" to links.size,
                            "links" to links
                        )
                    )
                }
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

        val out = linkedMapOf<String, Any?>(
            "ok" to (fetched.statusCode in 200..299 && !block.blocked),
            "httpStatus" to fetched.statusCode,
            "usedWebView" to fetched.usedWebView,
            "usedDeepSeekFetch" to false,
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
                "hasCover" to !b.coverUrl.isNullOrBlank(),
                "coverUrl" to b.coverUrl.orEmpty(),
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
        val ttsModel = args.str("tts_model").ifBlank { prefs.cloudTtsModel }
        val engine = args.str("engine_preference").ifBlank { if (ttsModel == "qwen3_tts") "qwen3_t4" else "auto" }

        val resp = repository.mcpClient.createAudioJob(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            bookId = bookId,
            chapterStart = start,
            chapterEnd = end,
            ttsModel = ttsModel,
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

        // ==================== Anti-Pollution Search & Cover Parsing Helpers ====================
        internal data class ImageFormatInfo(
            val mimeType: String,
            val ext: String
        )

        internal data class PollutionFilterOutcome(
            val kept: List<Map<String, String>>,
            val droppedCount: Int,
            val engineUsed: String = "bing_sogou",
            val fallbackReason: String = ""
        )

        internal data class CoverSearchCandidate(
            val imageUrl: String,
            val title: String,
            val source: String,
            val width: Int = 0,
            val height: Int = 0,
            val referer: String = "",
            val relevanceScore: Double = 0.0,
            val rankScore: Double = 0.0
        )

        private val QUOTED_PHRASE_REGEX = Regex("[\"“”「」『』《》]([^\"“”「」『』《》]{2,36})[\"“”「」『』《》]")

        private val BOOK_CONTEXT_KEYWORDS = listOf(
            "小说", "轻小说", "封面", "书封", "全本", "笔趣阁", "最新章节", "目录", "在线阅读", "txt", "epub", "免费阅读"
        )

        private val EXPLICIT_WIKI_INTENT_KEYWORDS = listOf(
            "百科", "wiki", "wikipedia", "翻译", "词典", "字典", "minecraft", "我的世界"
        )

        internal val POLLUTION_HOST_KEYWORDS = listOf(
            "baike.baidu.com",
            "wikipedia.org",
            "wiktionary.org",
            "minecraft.net",
            "bing.com/dict",
            "bing.com/translator",
            "zdic.net",
            "iciba.com",
            "youdao.com",
            "fanyi.baidu.com",
            "zhidao.baidu.com",
            "wenwen.sogou.com",
            "baike.sogou.com",
            "baike.so.com",
            "britannica.com",
            "merriam-webster.com"
        )

        internal fun detectImageFormatFromBytes(bytes: ByteArray): ImageFormatInfo? {
            if (bytes.size < 12) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            // JPEG: FF D8 FF
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return ImageFormatInfo("image/jpeg", "jpg")
            // PNG: 89 50 4E 47
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return ImageFormatInfo("image/png", "png")
            // GIF: GIF8
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return ImageFormatInfo("image/gif", "gif")
            // WebP: RIFF....WEBP
            val b8 = bytes[8].toInt() and 0xFF
            val b9 = bytes[9].toInt() and 0xFF
            val b10 = bytes[10].toInt() and 0xFF
            val b11 = bytes[11].toInt() and 0xFF
            if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                b8 == 0x57 && b9 == 0x45 && b10 == 0x42 && b11 == 0x50
            ) {
                return ImageFormatInfo("image/webp", "webp")
            }
            // BMP: 42 4D
            if (b0 == 0x42 && b1 == 0x4D) return ImageFormatInfo("image/bmp", "bmp")
            return null
        }

        internal fun isBookOrCoverRelatedQuery(query: String): Boolean {
            val lower = query.lowercase(Locale.US)
            return BOOK_TITLE_QUOTE_REGEX.containsMatchIn(query) ||
                BOOK_CONTEXT_KEYWORDS.any { lower.contains(it) }
        }

        internal fun extractQuotedOrCoreTitle(query: String): String? {
            val match = QUOTED_PHRASE_REGEX.find(query)
            if (match != null) {
                val extracted = match.groupValues[1].trim()
                if (extracted.length >= 2) return extracted
            }
            // Heuristic: if query ends with book/cover suffix like "我家女友没我可爱 小说 封面", extract leading title
            val trimmed = query.trim()
            val stripped = trimmed
                .replace(Regex("\\s+(?:轻小说|小说|封面|书封|全本|笔趣阁|最新章节|目录|在线阅读|免费阅读|txt|epub|下载|高清|图片|壁纸).*$", RegexOption.IGNORE_CASE), "")
                .trim()
            if (stripped.length in 3..28 && stripped != trimmed && !stripped.contains(" ")) {
                return stripped
            }
            return null
        }

        internal fun buildAntiPollutionSearchQuery(
            rawQuery: String,
            exactTitleHint: String?,
            filterBookPollution: Boolean
        ): String {
            var q = rawQuery.trim()
            val title = exactTitleHint?.trim().orEmpty()
            if (title.length >= 2) {
                val quoted = "\"$title\""
                val angleQuoted = "《$title》"
                q = when {
                    q.contains(quoted) -> q
                    q.contains(angleQuoted) -> q.replace(angleQuoted, quoted)
                    q.contains(title) -> q.replaceFirst(title, quoted)
                    else -> "$quoted $q"
                }
            }
            if (filterBookPollution) {
                val lower = rawQuery.lowercase(Locale.US)
                val wantsWiki = EXPLICIT_WIKI_INTENT_KEYWORDS.any { lower.contains(it) }
                if (!wantsWiki && !q.contains("-site:baike.baidu.com")) {
                    q = "$q -site:baike.baidu.com -site:wikipedia.org -site:minecraft.net -site:zhidao.baidu.com"
                }
            }
            return q.trim()
        }

        internal fun normalizeForRelevance(text: String): String {
            if (text.isBlank()) return ""
            val sb = StringBuilder(text.length)
            for (ch in text.lowercase(Locale.US)) {
                if (ch.isLetterOrDigit() || ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF') {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun longestCommonSubstringLen(a: String, b: String): Int {
            if (a.isEmpty() || b.isEmpty()) return 0
            val m = a.length
            val n = b.length
            var prev = IntArray(n + 1)
            var curr = IntArray(n + 1)
            var best = 0
            for (i in 1..m) {
                val ca = a[i - 1]
                for (j in 1..n) {
                    if (ca == b[j - 1]) {
                        val v = prev[j - 1] + 1
                        curr[j] = v
                        if (v > best) best = v
                    } else {
                        curr[j] = 0
                    }
                }
                val tmp = prev
                prev = curr
                curr = tmp
                curr.fill(0)
            }
            return best
        }

        /**
         * Computes [0.0, 1.0] relevance between a target book title and a search candidate's title+snippet.
         * Uses exact containment + longest common substring + character bigram coverage so single-character
         * or partial-word splits (e.g. "我" in "我的世界", "圣女" in "圣女贞德") score near 0 and get rejected.
         */
        internal fun computeChineseTitleRelevance(
            targetTitle: String,
            candidateTitle: String,
            candidateSnippet: String = ""
        ): Double {
            val target = normalizeForRelevance(targetTitle)
            if (target.isEmpty()) return 1.0
            val candT = normalizeForRelevance(candidateTitle)
            val candS = normalizeForRelevance(candidateSnippet)
            if (candT.isEmpty() && candS.isEmpty()) return 0.0

            if (candT.contains(target)) return 1.0
            if (candS.contains(target)) return 0.86

            val lcsTitle = longestCommonSubstringLen(target, candT)
            val lcsSnippet = longestCommonSubstringLen(target, candS)
            val titleLcsRatio = lcsTitle.toDouble() / target.length
            val snippetLcsRatio = lcsSnippet.toDouble() / target.length

            if (target.length < 2) {
                return maxOf(titleLcsRatio, snippetLcsRatio * 0.85)
            }

            val bigrams = linkedSetOf<String>()
            for (i in 0 until target.length - 1) {
                bigrams.add(target.substring(i, i + 2))
            }
            val titleBigramCov = bigrams.count { candT.contains(it) }.toDouble() / bigrams.size
            val combinedBigramCov = bigrams.count { candT.contains(it) || candS.contains(it) }.toDouble() / bigrams.size

            val titleScore = 0.55 * titleLcsRatio + 0.45 * titleBigramCov
            val combinedScore = 0.50 * maxOf(titleLcsRatio, snippetLcsRatio * 0.90) + 0.50 * combinedBigramCov
            return maxOf(titleScore, combinedScore * 0.92).coerceIn(0.0, 1.0)
        }

        internal fun isPollutedHost(url: String): Boolean {
            val lower = url.lowercase(Locale.US)
            return POLLUTION_HOST_KEYWORDS.any { lower.contains(it) }
        }

        internal fun filterPollutedSearchResults(
            results: List<Map<String, String>>,
            exactTitleHint: String?,
            filterBookPollution: Boolean,
            rawQuery: String = ""
        ): PollutionFilterOutcome {
            if (results.isEmpty()) return PollutionFilterOutcome(emptyList(), 0)
            val lowerQuery = rawQuery.lowercase(Locale.US)
            val wantsWiki = EXPLICIT_WIKI_INTENT_KEYWORDS.any { lowerQuery.contains(it) }
            val normalizedTarget = normalizeForRelevance(exactTitleHint.orEmpty())
            val minRelevance = when {
                normalizedTarget.isEmpty() -> 0.0
                normalizedTarget.length <= 3 -> 0.55
                else -> 0.42
            }

            val kept = mutableListOf<Map<String, String>>()
            var dropped = 0
            for (item in results) {
                val url = item["url"].orEmpty()
                val title = item["title"].orEmpty()
                val snippet = item["snippet"].orEmpty()

                if (filterBookPollution && !wantsWiki && isPollutedHost(url)) {
                    dropped++
                    continue
                }
                if (normalizedTarget.isNotEmpty()) {
                    val rel = computeChineseTitleRelevance(normalizedTarget, title, snippet)
                    if (rel < minRelevance) {
                        dropped++
                        continue
                    }
                }
                kept.add(item)
            }
            return PollutionFilterOutcome(kept = kept, droppedCount = dropped)
        }

        internal fun parseBangumiCoverCandidates(jsonStr: String, targetTitle: String): List<CoverSearchCandidate> {
            val root = runCatching { JsonParser.parseString(jsonStr).asJsonObject }.getOrNull() ?: return emptyList()
            val list = root.get("list")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
            val out = mutableListOf<CoverSearchCandidate>()
            for (el in list) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val nameCn = obj.get("name_cn")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val nameOrig = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val displayName = nameCn.ifBlank { nameOrig }
                if (displayName.isBlank()) continue

                val images = obj.get("images")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val rawImg = listOf("large", "common", "medium")
                    .firstNotNullOfOrNull { k -> images.get(k)?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotBlank() } }
                    ?: continue
                val imgUrl = rawImg.replaceFirst("http://lain.bgm.tv", "https://lain.bgm.tv")
                if (!imgUrl.startsWith("http", ignoreCase = true)) continue

                val rel = maxOf(
                    computeChineseTitleRelevance(targetTitle, nameCn),
                    computeChineseTitleRelevance(targetTitle, nameOrig)
                )
                if (rel < 0.45) continue

                val subjectUrl = obj.get("url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                out.add(
                    CoverSearchCandidate(
                        imageUrl = imgUrl,
                        title = displayName,
                        source = "bangumi",
                        referer = subjectUrl.ifBlank { "https://bgm.tv/" },
                        relevanceScore = rel,
                        rankScore = rel * 100.0 + 35.0
                    )
                )
            }
            return out
        }

        internal fun parseBingImageCandidates(
            html: String,
            targetTitle: String,
            author: String = ""
        ): List<CoverSearchCandidate> {
            val doc = Jsoup.parse(html, "https://cn.bing.com/")
            val out = mutableListOf<CoverSearchCandidate>()
            val seen = mutableSetOf<String>()
            for (a in doc.select("a.iusc")) {
                val mAttr = a.attr("m").trim()
                if (mAttr.isBlank()) continue
                val mObj = runCatching { JsonParser.parseString(mAttr).asJsonObject }.getOrNull() ?: continue
                val murl = mObj.get("murl")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (!murl.startsWith("http://", true) && !murl.startsWith("https://", true)) continue
                if (!seen.add(murl)) continue

                val purl = mObj.get("purl")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (isPollutedHost(murl) || isPollutedHost(purl)) continue

                val title = mObj.get("t")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val desc = mObj.get("desc")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val rel = computeChineseTitleRelevance(targetTitle, title, desc)
                if (rel < 0.45) continue

                val w = runCatching { mObj.get("w")?.asInt ?: 0 }.getOrDefault(0)
                val h = runCatching { mObj.get("h")?.asInt ?: 0 }.getOrDefault(0)
                if ((w in 1..119) || (h in 1..149)) continue

                val aspectBonus = when {
                    w > 0 && h > 0 && h.toDouble() / w.toDouble() in 1.15..1.95 -> 24.0
                    w > 0 && h > 0 && h >= w -> 10.0
                    w > 0 && h > 0 && w > h * 1.4 -> -18.0
                    else -> 0.0
                }
                val authorBonus = if (author.isNotBlank() && (title.contains(author) || desc.contains(author))) 8.0 else 0.0
                val coverKeywordBonus = if (title.contains("封面") || title.contains("小说") || title.contains("轻小说")) 6.0 else 0.0

                out.add(
                    CoverSearchCandidate(
                        imageUrl = murl,
                        title = title.ifBlank { targetTitle },
                        source = "bing_images",
                        width = w,
                        height = h,
                        referer = purl.ifBlank { "https://cn.bing.com/" },
                        relevanceScore = rel,
                        rankScore = rel * 100.0 + aspectBonus + authorBonus + coverKeywordBonus
                    )
                )
            }
            return out
        }

        internal fun parseOpenLibraryCoverCandidates(jsonStr: String, targetTitle: String): List<CoverSearchCandidate> {
            val root = runCatching { JsonParser.parseString(jsonStr).asJsonObject }.getOrNull() ?: return emptyList()
            val docs = root.get("docs")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
            val out = mutableListOf<CoverSearchCandidate>()
            for (el in docs) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val coverId = runCatching { obj.get("cover_i")?.asLong ?: 0L }.getOrDefault(0L)
                if (coverId <= 0L) continue
                val docTitle = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (docTitle.isBlank()) continue
                val rel = computeChineseTitleRelevance(targetTitle, docTitle)
                if (rel < 0.45) continue
                out.add(
                    CoverSearchCandidate(
                        imageUrl = "https://covers.openlibrary.org/b/id/$coverId-L.jpg",
                        title = docTitle,
                        source = "open_library",
                        referer = "https://openlibrary.org/",
                        relevanceScore = rel,
                        rankScore = rel * 100.0 + 20.0
                    )
                )
            }
            return out
        }

        private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]\\r\\n]{2,80})]\\((https?://[^)\\s]+)\\)")

        /**
         * Parses `POST https://api.deepseek.com/v1/tools/search` JSON response into standard search result maps.
         */
        internal fun parseDeepSeekSearchResponse(jsonStr: String): List<Map<String, String>> {
            val root = runCatching { JsonParser.parseString(jsonStr).asJsonObject }.getOrNull() ?: return emptyList()
            val arr = root.get("results")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
            val out = mutableListOf<Map<String, String>>()
            val seen = mutableSetOf<String>()
            for (el in arr) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val url = obj.get("url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (!url.startsWith("http", ignoreCase = true) || title.isBlank() || !seen.add(url)) continue

                val rerankScore = runCatching {
                    obj.get("rerank_score")?.takeIf { !it.isJsonNull }?.asDouble ?: -1.0
                }.getOrDefault(-1.0)
                if (rerankScore in 0.0..0.55) continue

                val summary = obj.get("summary")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val snippet = obj.get("snippet")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val bestSnippet = summary.ifBlank { snippet }.take(280)
                val authority = runCatching {
                    obj.get("authority")?.takeIf { !it.isJsonNull }?.asInt ?: -1
                }.getOrDefault(-1)
                val siteName = obj.get("site_name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()

                val entry = linkedMapOf(
                    "title" to title,
                    "url" to url,
                    "snippet" to bestSnippet,
                    "engine" to "deepseek_search"
                )
                if (rerankScore >= 0.0) entry["rerankScore"] = String.format(Locale.US, "%.2f", rerankScore)
                if (authority >= 0) entry["authority"] = authority.toString()
                if (siteName.isNotBlank()) entry["siteName"] = siteName
                out.add(entry)
            }
            return out
        }

        /**
         * Parses `POST https://api.deepseek.com/v1/tools/fetch` JSON response `{ title, content }`.
         */
        internal fun parseDeepSeekFetchResponse(jsonStr: String): Pair<String, String>? {
            val root = runCatching { JsonParser.parseString(jsonStr).asJsonObject }.getOrNull() ?: return null
            val title = root.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val content = root.get("content")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            if (content.isBlank()) return null
            return title to content
        }

        internal fun extractMarkdownLinks(
            markdown: String,
            baseUrl: String,
            limit: Int = 60
        ): List<Map<String, String>> {
            if (markdown.isBlank()) return emptyList()
            val out = mutableListOf<Map<String, String>>()
            val seen = mutableSetOf<String>()
            for (m in MARKDOWN_LINK_REGEX.findAll(markdown)) {
                if (out.size >= limit) break
                val text = m.groupValues[1].trim()
                val href = m.groupValues[2].trim()
                if (text.length >= 2 && href != baseUrl && seen.add(href)) {
                    out.add(mapOf("text" to text, "url" to href))
                }
            }
            return out
        }
    }
}
