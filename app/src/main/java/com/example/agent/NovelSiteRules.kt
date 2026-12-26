package com.example.agent

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Site-specific parsing rule for Chinese & international web-novel platforms,
 * mirror sites, TXT download hubs, and protected official platforms.
 */
data class NovelSiteRule(
    val id: String,
    val name: String,
    val hostKeywords: List<String>,
    val isProtectedPlatform: Boolean = false,
    val protectionHint: String = "",
    val bookTitleSelectors: List<String> = emptyList(),
    val authorSelectors: List<String> = emptyList(),
    val tocContainerSelectors: List<String> = emptyList(),
    val tocLinkSelectors: List<String> = emptyList(),
    val skipFirstDtSection: Boolean = false,
    val contentSelectors: List<String> = emptyList(),
    val chapterTitleSelectors: List<String> = emptyList(),
    val removeSelectors: List<String> = emptyList(),
    val noiseLineRegexes: List<Regex> = emptyList(),
    val preferDownloadLinks: Boolean = false
)

data class SiteBlockAnalysis(
    val blocked: Boolean,
    val reason: String = "",
    val detectedBookTitle: String = "",
    val detectedAuthor: String = "",
    val recommendedAction: String = "",
    val suggestedMirrorQueries: List<String> = emptyList()
)

data class CatalogExtractResult(
    val ruleId: String,
    val ruleName: String,
    val bookTitle: String,
    val author: String,
    val chapters: List<Map<String, String>>,
    val downloadLinks: List<Map<String, String>>,
    val nextTocPageUrl: String? = null,
    val reversedOrderFixed: Boolean = false
)

data class ChapterExtractResult(
    val ruleId: String,
    val ruleName: String,
    val chapterTitle: String,
    val text: String,
    val nextSubPageUrl: String? = null
)

object NovelSiteRules {

    private val commonRemoveSelectors = listOf(
        "script", "style", "noscript", "iframe", "svg", "canvas", "form",
        "nav", "footer", "header", ".ad", ".ads", ".advert", ".banner",
        ".recommend", ".bottem", ".bottem1", ".bottem2", ".page_chapter",
        ".read-page", ".chapter-nav", ".topbar", ".footer", ".copyright",
        ".share", ".comment", ".comments", "#comment", "#footer", "#header"
    )

    private val commonNoiseLineRegexes = listOf(
        Regex("(?i)^.*(?:天才一秒记住|请记住本书首发域名|手机版阅读网址|笔趣阁手机版|顶点小说手机版|最快更新.*最新章节|无弹窗.*阅读).*$"),
        Regex("(?i)^.*(?:本章未完.*下一页|点击下一页继续阅读|请翻页继续阅读|网页版章节内容慢|请下载.*app阅读最新内容).*$"),
        Regex("(?i)^.*(?:www\\.[a-z0-9-]+\\.[a-z]{2,}|m\\.[a-z0-9-]+\\.[a-z]{2,}).*(?:记住|收藏|更新|首发|笔趣阁|小说网).*$"),
        Regex("^\\s*(?:上一章|下一章|返回目录|加入书签|投推荐票|书签|目录|报错|求月票|求推荐票)\\s*$"),
        Regex("^\\s*\\(本章完\\)\\s*$")
    )

    private val protectedOfficialHosts = listOf(
        "fanqienovel.com", "changdunovel.com", "qidian.com", "jjwxc.net",
        "qimao.com", "zongheng.com", "17k.com", "faloo.com", "ciweimao.com",
        "sfacg.com", "weread.qq.com", "read.douban.com", "hongxiu.com",
        "xxsy.net", "readnovel.com", "xs8.cn", "shuqi.com", "ireader.com",
        "babelnovel.com", "webnovel.com"
    )

    val rules: List<NovelSiteRule> = listOf(
        // ==================== Protected Official Platforms (Extract Meta + Trigger Mirror Switch) ====================
        NovelSiteRule(
            id = "fanqie",
            name = "番茄小说（内置字体解密规则）",
            hostKeywords = listOf("fanqienovel.com", "changdunovel.com"),
            isProtectedPlatform = false,
            protectionHint = "番茄正文已支持内置 dc027189e0ba4cd 字体实时解密；若后段章节网页仅展示200字试读，可自动镜像补全",
            bookTitleSelectors = listOf("h1", ".info-name h1", ".book-name"),
            authorSelectors = listOf(".author-name-text", ".info-author", "a[href*='author']"),
            tocLinkSelectors = listOf("a[href*='/reader/']"),
            contentSelectors = listOf(".muye-reader-content", ".reader-content", "article"),
            chapterTitleSelectors = listOf(".muye-reader-box h1", "h1.muye-reader-title", "h1")
        ),
        NovelSiteRule(
            id = "qidian",
            name = "起点中文网（VIP/反爬保护站）",
            hostKeywords = listOf("qidian.com", "readnovel.com", "hongxiu.com", "xs8.cn", "xxsy.net"),
            isProtectedPlatform = true,
            protectionHint = "起点系平台对 VIP 章节加密且含反爬校验",
            bookTitleSelectors = listOf(".book-info h1 em", "h1", ".book-name"),
            authorSelectors = listOf(".book-info h1 a.writer", ".writer", "a.author"),
            contentSelectors = listOf(".read-content", ".content-wrap", "main")
        ),
        NovelSiteRule(
            id = "jjwxc",
            name = "晋江文学城（VIP/防盗保护站）",
            hostKeywords = listOf("jjwxc.net"),
            isProtectedPlatform = true,
            protectionHint = "晋江 VIP 章节启用了购买鉴权与自定义字体防盗",
            bookTitleSelectors = listOf("span[itemprop=articleSection]", "h1"),
            authorSelectors = listOf("span[itemprop=author]", "h2 a"),
            contentSelectors = listOf(".novelbody", ".noveltext")
        ),
        NovelSiteRule(
            id = "other_official_protected",
            name = "正版付费/加密平台",
            hostKeywords = listOf(
                "qimao.com", "zongheng.com", "17k.com", "faloo.com",
                "ciweimao.com", "sfacg.com", "weread.qq.com", "read.douban.com",
                "shuqi.com", "ireader.com"
            ),
            isProtectedPlatform = true,
            protectionHint = "该正版平台存在 VIP 锁定或全文防爬保护",
            bookTitleSelectors = listOf("h1", ".book-name", ".title"),
            authorSelectors = listOf(".author", ".writer", ".book-author"),
            contentSelectors = listOf(".content", ".chapter-content", "article")
        ),

        // ==================== Free / Mirror / Aggregator Novel Sites ====================
        NovelSiteRule(
            id = "biquge_family",
            name = "笔趣阁系规则",
            hostKeywords = listOf(
                "biqu", "bqg", "xbiqu", "beqege", "bixia", "qu.la", "biqg",
                "bqkan", "bbiquge", "ibiqu", "biqooge", "biquzw", "shuquge", "b520"
            ),
            bookTitleSelectors = listOf("#info h1", ".bookinfo h1", ".info h1", "h1"),
            authorSelectors = listOf("#info p", ".bookinfo .author", ".info .author"),
            tocContainerSelectors = listOf("#list dl", ".listmain dl", "#chapterlist", ".chapter-list", "#list", ".listmain"),
            tocLinkSelectors = listOf("#list dl dd a", ".listmain dl dd a", "#chapterlist a", ".chapter-list a", ".section-list li a"),
            skipFirstDtSection = true,
            contentSelectors = listOf("#content", "#chaptercontent", "#htmlContent", ".showtxt", "#booktxt", ".content"),
            chapterTitleSelectors = listOf(".bookname h1", ".content h1", "h1.wap_none", "h1"),
            removeSelectors = listOf(".readinline", ".lm", ".page_chapter", "#center_tip", ".play", ".recommend", ".bottem")
        ),
        NovelSiteRule(
            id = "shuba69",
            name = "69书吧/69中文规则",
            hostKeywords = listOf("69shuba", "69shu", "69xinshu", "69yuedu", "69shux", "69yue"),
            bookTitleSelectors = listOf(".booknav2 h1 a", ".booknav2 h1", "h1"),
            authorSelectors = listOf(".booknav2 p a", ".author"),
            tocContainerSelectors = listOf("#catalog ul", ".catalog ul", ".mu_contain ul"),
            tocLinkSelectors = listOf("#catalog ul li a", ".catalog ul li a", ".mu_contain ul li a"),
            contentSelectors = listOf(".txtnav", "#txtnav", ".content", "#content"),
            chapterTitleSelectors = listOf(".txtnav h1", "h1.hide720", "h1"),
            removeSelectors = listOf(".txtinfo", ".tools", ".bottom-ad", ".top-ad", ".page1")
        ),
        NovelSiteRule(
            id = "dingdian",
            name = "顶点小说系规则",
            hostKeywords = listOf("23us", "x23us", "ddxs", "dingdian", "23wx", "booktxt", "23txt", "230book"),
            bookTitleSelectors = listOf("#info h1", ".bdsub h1", "h1"),
            authorSelectors = listOf("#info p", ".author"),
            tocContainerSelectors = listOf("#at", "#list dl", ".L", "#chapterlist"),
            tocLinkSelectors = listOf("#at td.L a", "#list dd a", "td.L a", "#chapterlist a"),
            skipFirstDtSection = true,
            contentSelectors = listOf("#contents", "#content", ".content", "#BookText"),
            chapterTitleSelectors = listOf(".bdsub h1", ".bookname h1", "h1"),
            removeSelectors = listOf(".adhtml", "#adright", ".bottem")
        ),
        NovelSiteRule(
            id = "piaotian",
            name = "飘天文学系规则",
            hostKeywords = listOf("piaotia", "ptwxz", "piaotian"),
            bookTitleSelectors = listOf(".title h1", "h1"),
            authorSelectors = listOf(".list", ".author"),
            tocContainerSelectors = listOf(".centent", ".mainbody"),
            tocLinkSelectors = listOf(".centent ul li a", ".mainbody ul li a"),
            contentSelectors = listOf("#content", ".content", "#guild", "body"),
            chapterTitleSelectors = listOf("#content h1", "h1"),
            removeSelectors = listOf(".toplink", ".bottomlink", ".hotcmd", "#guild", "#shop", "#Commenddiv", "table")
        ),
        NovelSiteRule(
            id = "uukanshu",
            name = "UU看书/铅笔小说规则",
            hostKeywords = listOf("uukanshu", "uuks", "qb5", "23qb", "qianbi"),
            bookTitleSelectors = listOf(".jieshao_content h1 a", ".book-title h1", "h1"),
            authorSelectors = listOf(".jieshao_content h2 a", ".author"),
            tocContainerSelectors = listOf("#chapterList", "#list", ".chapterlist"),
            tocLinkSelectors = listOf("#chapterList li a", "#list dd a", ".chapterlist li a"),
            contentSelectors = listOf("#contentbox", "#TextContent", "#content", ".content"),
            chapterTitleSelectors = listOf("#timu", ".h1title h1", "h1"),
            removeSelectors = listOf(".ad_content", ".shuping", ".read_tip")
        ),
        NovelSiteRule(
            id = "shuku52_family",
            name = "52书库/书包/聚合站规则",
            hostKeywords = listOf(
                "52shuku", "shubaow", "fushuw", "banzhu", "diyibanzhu",
                "sto.cx", "hetushu", "kanunu", "dushu", "xstt", "feiszw",
                "quanben5", "quanben", "mayiwxw", "siluke", "paoshu", "lwxs", "mangg"
            ),
            bookTitleSelectors = listOf(".book_info h1", ".info h1", "h1"),
            authorSelectors = listOf(".book_info .author", ".author", ".writer"),
            tocContainerSelectors = listOf(".mulu", ".list_box", ".book_list", "#list", ".chapter-list", ".box_con"),
            tocLinkSelectors = listOf(".mulu li a", ".list_box li a", ".book_list li a", "#list dd a", ".chapter-list li a"),
            skipFirstDtSection = true,
            contentSelectors = listOf("#nr1", "#nr", "#content", "#chaptercontent", ".article", ".novel_content", "#BookText", ".read-content", ".content"),
            chapterTitleSelectors = listOf(".nr_title", ".bookname h1", "h1", "h2"),
            removeSelectors = listOf(".nr_page", ".page", ".ad", ".tips", ".report")
        ),
        NovelSiteRule(
            id = "txt_download_hub",
            name = "TXT/EPUB 全本下载站规则",
            hostKeywords = listOf(
                "ixdzs", "80txt", "txt80", "zxcs", "jjxsw", "qisuu", "txt52",
                "2kxs", "txt99", "shukeba", "qishu", "baoshu", "downbook", "txtbook", "yqxs"
            ),
            bookTitleSelectors = listOf(".b-info h1", ".detail_info h1", "#info h1", "h1"),
            authorSelectors = listOf(".b-info .author", ".detail_info .author", ".author"),
            tocContainerSelectors = listOf("#list", ".catalog", ".chapter-list", ".downlist", ".down_list"),
            tocLinkSelectors = listOf("#list dd a", ".catalog li a", ".chapter-list a"),
            contentSelectors = listOf("#content", ".content", ".page-content", "article"),
            chapterTitleSelectors = listOf("h1", "h2"),
            preferDownloadLinks = true
        ),
        NovelSiteRule(
            id = "lightnovel",
            name = "轻小说站规则",
            hostKeywords = listOf("wenku8", "linovelib", "bilinovel", "esjzone"),
            bookTitleSelectors = listOf("#title", ".book-title", "h1"),
            authorSelectors = listOf("#info", ".book-author", ".author"),
            tocContainerSelectors = listOf(".css", ".chapter-list", "#chapterList"),
            tocLinkSelectors = listOf("td.ccss a", ".chapter-li a", "#chapterList a"),
            contentSelectors = listOf("#content", "#acontent", ".forum-content", "article"),
            chapterTitleSelectors = listOf("#title", "h1")
        ),
        NovelSiteRule(
            id = "ao3",
            name = "AO3 规则",
            hostKeywords = listOf("archiveofourown.org"),
            bookTitleSelectors = listOf("h2.title"),
            authorSelectors = listOf("a[rel=author]"),
            tocContainerSelectors = listOf("#chapter_index", ".chapter.index"),
            tocLinkSelectors = listOf("ol.chapter.index li a"),
            contentSelectors = listOf("#chapters .userstuff", ".userstuff"),
            chapterTitleSelectors = listOf("h3.title", "h2.title")
        ),
        NovelSiteRule(
            id = "public_domain",
            name = "公版/开源文库规则",
            hostKeywords = listOf("gutenberg.org", "wikisource.org", "ctext.org", "shuge.org"),
            bookTitleSelectors = listOf("#firstHeading", "h1"),
            contentSelectors = listOf("#mw-content-text", ".mw-parser-output", "#content", "main", "article"),
            preferDownloadLinks = true
        )
    )

    val genericRule = NovelSiteRule(
        id = "generic",
        name = "通用中文小说站智能规则",
        hostKeywords = emptyList(),
        bookTitleSelectors = listOf("#info h1", ".book-info h1", ".bookname h1", "h1"),
        authorSelectors = listOf("meta[property=og:novel:author]", ".author", ".writer"),
        tocContainerSelectors = listOf(
            "#list dl", ".listmain dl", "#chapterlist", "#chapterList", ".chapter-list",
            ".catalog", "#catalog", ".mulu", ".list_box", ".book-list", ".section-list"
        ),
        tocLinkSelectors = listOf(
            "#list dd a", ".listmain dd a", "#chapterlist a", "#chapterList a",
            ".chapter-list a", ".catalog a", "#catalog a", ".mulu a", ".list_box a"
        ),
        skipFirstDtSection = true,
        contentSelectors = listOf(
            "#content", "#chaptercontent", "#BookText", "#contents", "#contentbox",
            "#htmlContent", "#nr1", "#nr", ".txtnav", "#txtnav", ".showtxt",
            ".read-content", ".chapter-content", ".novel-content", ".novel_content",
            ".content", "article", "main"
        ),
        chapterTitleSelectors = listOf(".bookname h1", ".content h1", ".txtnav h1", "#timu", "h1", "h2")
    )

    fun matchRule(url: String): NovelSiteRule {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        if (host.isBlank()) return genericRule
        return rules.firstOrNull { rule ->
            rule.hostKeywords.any { kw -> host.contains(kw, ignoreCase = true) }
        } ?: genericRule
    }

    fun isProtectedOfficialHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return protectedOfficialHosts.any { host.contains(it, ignoreCase = true) }
    }

    /**
     * Classifies a search candidate URL for automatic mirror ranking.
     */
    fun classifySourceUrl(url: String, title: String = "", snippet: String = ""): Pair<String, Int> {
        val lowerUrl = url.lowercase()
        val combined = "$title $snippet".lowercase()
        if (lowerUrl.endsWith(".txt") || lowerUrl.endsWith(".epub") || lowerUrl.endsWith(".zip")) {
            return "direct_download" to 100
        }
        val rule = matchRule(url)
        if (rule.isProtectedPlatform || isProtectedOfficialHost(url)) {
            return "protected_official" to 10
        }
        if (rule.preferDownloadLinks || combined.contains("txt下载") || combined.contains("全本下载") || combined.contains("epub下载")) {
            return "txt_download_site" to 90
        }
        if (rule.id != "generic") {
            return "matched_free_site" to 85
        }
        if (combined.contains("最新章节") || combined.contains("无弹窗") || combined.contains("全文阅读") ||
            combined.contains("目录") || combined.contains("免费阅读") || combined.contains("在线阅读")
        ) {
            return "mirror_or_general" to 65
        }
        return "general" to 45
    }

    /**
     * Extracts clean book title and author from meta tags or site selectors.
     */
    fun extractBookMeta(doc: Document, rule: NovelSiteRule): Pair<String, String> {
        val metaTitle = doc.selectFirst("meta[property=og:novel:book_name], meta[property=og:title]")
            ?.attr("content")?.trim().orEmpty()
        val metaAuthor = doc.selectFirst("meta[property=og:novel:author], meta[name=author]")
            ?.attr("content")?.trim().orEmpty()

        val titleFromSel = rule.bookTitleSelectors.firstNotNullOfOrNull { sel ->
            doc.selectFirst(sel)?.text()?.trim()?.takeIf { it.length in 1..60 }
        } ?: doc.title().trim()

        val rawTitle = metaTitle.ifBlank { titleFromSel }
        val cleanTitle = cleanBookTitle(rawTitle)

        val authorFromSel = rule.authorSelectors.firstNotNullOfOrNull { sel ->
            val raw = if (sel.startsWith("meta")) {
                doc.selectFirst(sel)?.attr("content")?.trim()
            } else {
                doc.selectFirst(sel)?.text()?.trim()
            }
            raw?.let { extractAuthorName(it) }?.takeIf { it.isNotBlank() }
        }.orEmpty()

        return cleanTitle to metaAuthor.ifBlank { authorFromSel }
    }

    fun cleanBookTitle(raw: String): String {
        return raw
            .replace(Regex("[《》【】]"), "")
            .replace(Regex("(最新章节|全文阅读|无弹窗|笔趣阁|番茄小说|起点中文网|晋江文学城|顶点小说|69书吧|飘天文学|全本小说网|免费阅读|在线阅读|TXT下载|目录).*$"), "")
            .replace(Regex("[-_|·—]+\\s*$"), "")
            .trim()
            .take(48)
    }

    private fun extractAuthorName(raw: String): String {
        val m = Regex("(?:作\\s*者|著)[：:\\s]*([^\\s|/，,·]+)").find(raw)
        if (m != null) return m.groupValues[1].trim().take(24)
        return raw.replace(Regex("^(?:作\\s*者|著)[：:\\s]*"), "").trim().take(24)
    }

    /**
     * Detects anti-crawl walls, Cloudflare challenges, VIP locks, app-only walls,
     * and custom Private-Use-Area font obfuscation (e.g. Fanqie / Qidian).
     */
    fun analyzeBlockOrProtection(
        url: String,
        doc: Document?,
        extractedText: String,
        httpStatus: Int = 200
    ): SiteBlockAnalysis {
        val rule = matchRule(url)
        val (bookTitle, author) = if (doc != null) extractBookMeta(doc, rule) else ("" to "")
        val titleText = doc?.title().orEmpty()
        val bodySample = (titleText + "\n" + extractedText.take(2500))
        val lowerBody = bodySample.lowercase()

        fun blocked(reason: String): SiteBlockAnalysis = SiteBlockAnalysis(
            blocked = true,
            reason = reason,
            detectedBookTitle = bookTitle,
            detectedAuthor = author,
            recommendedAction = "switch_source_search_mirror",
            suggestedMirrorQueries = buildMirrorSearchQueries(bookTitle, author)
        )

        if (httpStatus == 403 || httpStatus == 451 || httpStatus == 429 || httpStatus == 503) {
            return blocked("目标站返回 HTTP $httpStatus（触发反爬/风控拦截），请立即换源搜索同名同内容小说")
        }

        val cfSignals = listOf(
            "just a moment", "attention required", "cloudflare", "checking your browser",
            "verify you are human", "安全验证", "人机验证", "访问过于频繁", "滑动拼图完成验证"
        )
        if (cfSignals.any { lowerBody.contains(it) } && extractedText.length < 1200) {
            return blocked("命中站点反爬/人机验证页（Cloudflare/WAF），无法直接抓取，请换源或尝试 via_server")
        }

        // Private Use Area (U+E000..U+F8FF) font encryption detection (Fanqie / Qidian / JJWXC)
        val nonWsChars = extractedText.count { !it.isWhitespace() }
        val puaChars = extractedText.count { it.code in 0xE000..0xF8FF }
        if (puaChars >= 8 || (nonWsChars >= 40 && puaChars.toFloat() / nonWsChars > 0.03f)) {
            return blocked("检测到自定义字体混淆加密（私有区字符 $puaChars 个），无法还原真实正文，请立刻换第三方免费/镜像站抓同名小说")
        }

        // VIP / paywall / App-only full-text protection
        val vipPatterns = listOf(
            "本章为vip章节", "订阅后阅读", "购买本章", "请订阅", "vip章节需要订阅",
            "下载番茄小说", "打开番茄小说app", "下载app阅读全文", "前往app阅读完整",
            "仅限app内阅读", "成为vip即可阅读", "付费章节", "正文为加密内容",
            "请登录后继续阅读", "当前章节为付费内容", "开通会员免费读"
        )
        if (vipPatterns.any { lowerBody.contains(it) } && extractedText.length < 1500) {
            return blocked("检测到 VIP 付费锁定或「下载APP阅读全文」保护，请立刻换源搜索同名同内容小说")
        }

        if (rule.isProtectedPlatform) {
            // Even if some free intro/chapter is visible on official sites, warn proactively when body is short or directory is locked
            if (extractedText.replace(Regex("\\s+"), "").length < 300) {
                return blocked("${rule.protectionHint}；已识别书名「${bookTitle.ifBlank { "未知" }}」，请立即调用 search_novel_sources 换第三方/镜像/盗版站寻找完整同名小说")
            }
        }

        return SiteBlockAnalysis(
            blocked = false,
            detectedBookTitle = bookTitle,
            detectedAuthor = author
        )
    }

    fun buildMirrorSearchQueries(bookTitle: String, author: String = ""): List<String> {
        val clean = cleanBookTitle(bookTitle)
        if (clean.isBlank()) return emptyList()
        val withAuthor = if (author.isNotBlank() && author != "佚名") "$clean $author" else clean
        return listOf(
            "$withAuthor 笔趣阁 最新章节 目录",
            "$withAuthor 69书吧 OR 顶点小说 OR 飘天文学 全文阅读",
            "$withAuthor txt 全本免费下载",
            "$clean 全本小说网 无弹窗 在线阅读"
        )
    }

    /**
     * Site-aware catalog extraction with Biquge second-`<dt>` slicing, reverse-order fixing,
     * download link detection, and paginated-TOC next-page detection.
     */
    fun extractCatalog(doc: Document, baseUrl: String, rule: NovelSiteRule): CatalogExtractResult {
        val workingDoc = doc.clone()
        workingDoc.select((commonRemoveSelectors + rule.removeSelectors).joinToString(",")).remove()

        val (bookTitle, author) = extractBookMeta(doc, rule)
        val baseHost = runCatching { URI(baseUrl).host.orEmpty().lowercase() }.getOrDefault("")

        val rawChapters = mutableListOf<Pair<String, String>>()
        val seenUrls = mutableSetOf<String>()

        // Strategy 1: Biquge-style <dl> with two <dt> headers (skip "最新章节" top section!)
        if (rule.skipFirstDtSection) {
            val dl = workingDoc.selectFirst("#list dl, .listmain dl, .box_con dl")
            if (dl != null) {
                val dts = dl.children().filter { it.tagName().equals("dt", ignoreCase = true) }
                if (dts.size >= 2) {
                    var dtSeen = 0
                    for (child in dl.children()) {
                        if (child.tagName().equals("dt", ignoreCase = true)) {
                            dtSeen++
                            continue
                        }
                        if (dtSeen >= 2 && child.tagName().equals("dd", ignoreCase = true)) {
                            val a = child.selectFirst("a[href]") ?: continue
                            addCandidateLink(a, rawChapters, seenUrls)
                        }
                    }
                }
            }
        }

        // Strategy 2: Rule-specific TOC link selectors
        if (rawChapters.size < 5) {
            for (sel in rule.tocLinkSelectors) {
                val anchors = workingDoc.select(sel)
                if (anchors.size >= 5) {
                    rawChapters.clear()
                    seenUrls.clear()
                    for (a in anchors) {
                        addCandidateLink(a, rawChapters, seenUrls)
                    }
                    if (rawChapters.size >= 5) break
                }
            }
        }

        // Strategy 3: Generic container clustering (pick container with highest chapter-like anchor count)
        if (rawChapters.size < 5) {
            var bestContainer: Element? = null
            var bestScore = 0
            for (container in workingDoc.select("div, ul, ol, dl, table, section")) {
                val anchors = container.select("a[href]")
                if (anchors.size < 5 || anchors.size > 6000) continue
                val chapterHits = anchors.count { isLikelyChapterLink(it.text().trim()) }
                // Prefer tight containers (higher ratio of chapter links to total links)
                val ratio = chapterHits.toFloat() / anchors.size
                val score = if (ratio >= 0.35f) chapterHits * 2 else chapterHits
                if (score > bestScore && chapterHits >= 4) {
                    bestScore = score
                    bestContainer = container
                }
            }
            if (bestContainer != null) {
                rawChapters.clear()
                seenUrls.clear()
                for (a in bestContainer.select("a[href]")) {
                    val t = a.text().trim()
                    val href = a.absUrl("href").trim()
                    val sameHost = runCatching { URI(href).host.orEmpty().lowercase() == baseHost }.getOrDefault(false)
                    if (sameHost && (isLikelyChapterLink(t) || t.length in 3..55)) {
                        addCandidateLink(a, rawChapters, seenUrls)
                    }
                }
            }
        }

        // Strategy 4: Fallback scan of all chapter-like links on page
        if (rawChapters.isEmpty()) {
            for (a in workingDoc.select("a[href]")) {
                val t = a.text().trim()
                if (isLikelyChapterLink(t)) {
                    addCandidateLink(a, rawChapters, seenUrls)
                }
            }
        }

        // Auto-detect & fix reverse-ordered catalogs (common on UU Kanshu / mobile mirrors)
        val (orderedChapters, wasReversed) = fixReverseChapterOrder(rawChapters)

        // Extract direct or secondary download links (.txt / .epub / .zip / 下载)
        val downloadLinks = mutableListOf<Map<String, String>>()
        val seenDl = mutableSetOf<String>()
        for (a in doc.select("a[href]")) {
            val abs = a.absUrl("href").trim()
            val t = a.text().trim()
            if (!abs.startsWith("http://") && !abs.startsWith("https://")) continue
            val lowerAbs = abs.lowercase()
            val isDirectFile = lowerAbs.endsWith(".txt") || lowerAbs.endsWith(".epub") || lowerAbs.endsWith(".zip") ||
                lowerAbs.contains(".txt?") || lowerAbs.contains(".epub?") || lowerAbs.contains(".zip?")
            val isDlButton = t.contains("txt", ignoreCase = true) || t.contains("epub", ignoreCase = true) ||
                t.contains("下载") || lowerAbs.contains("down")
            if ((isDirectFile || (rule.preferDownloadLinks && isDlButton)) && seenDl.add(abs)) {
                downloadLinks.add(
                    mapOf(
                        "text" to t.ifBlank { "下载文件" }.take(60),
                        "url" to abs,
                        "isDirectFile" to isDirectFile.toString()
                    )
                )
            }
        }

        // Detect paginated catalog next-page link (e.g. "下一页" on mobile TOC pages)
        val nextTocPageUrl = findNextTocPageUrl(doc, baseUrl)

        return CatalogExtractResult(
            ruleId = rule.id,
            ruleName = rule.name,
            bookTitle = bookTitle,
            author = author,
            chapters = orderedChapters.map { (t, u) -> mapOf("text" to t, "url" to u) },
            downloadLinks = downloadLinks.take(20),
            nextTocPageUrl = nextTocPageUrl,
            reversedOrderFixed = wasReversed
        )
    }

    /**
     * Site-aware chapter body extraction + noise line removal + intra-chapter pagination detection.
     */
    fun extractChapter(doc: Document, pageUrl: String, rule: NovelSiteRule): ChapterExtractResult {
        val nextSubPageUrl = findIntraChapterNextPageUrl(doc, pageUrl)

        val chapterTitle = rule.chapterTitleSelectors.firstNotNullOfOrNull { sel ->
            doc.selectFirst(sel)?.text()?.trim()?.takeIf { it.length in 2..70 }
        } ?: doc.selectFirst("h1, h2")?.text()?.trim()?.takeIf { it.length in 2..70 }.orEmpty()

        val workingDoc = doc.clone()
        workingDoc.select((commonRemoveSelectors + rule.removeSelectors).joinToString(",")).remove()

        var rawBody = ""
        val selectorsToTry = (rule.contentSelectors + genericRule.contentSelectors).distinct()
        for (sel in selectorsToTry) {
            val el = workingDoc.selectFirst(sel) ?: continue
            val candidate = cleanElementToParagraphs(el)
            if (candidate.length >= 150) {
                rawBody = candidate
                break
            }
        }

        if (rawBody.length < 150) {
            // Heuristic: pick <div> or <article> with maximum Chinese/text paragraph mass
            var bestEl: Element? = null
            var bestLen = 0
            for (el in workingDoc.select("div, article, section")) {
                val directP = el.children().filter { it.tagName().equals("p", ignoreCase = true) }
                val len = if (directP.size >= 3) {
                    directP.sumOf { it.text().trim().length }
                } else {
                    el.ownText().length
                }
                if (len > bestLen && el.select("a").size < 30) {
                    bestLen = len
                    bestEl = el
                }
            }
            rawBody = if (bestEl != null && bestLen >= 120) {
                cleanElementToParagraphs(bestEl)
            } else {
                val ps = workingDoc.select("p").map { it.text().trim() }.filter { it.length >= 12 }
                if (ps.sumOf { it.length } >= 150) ps.joinToString("\n\n")
                else cleanElementToParagraphs(workingDoc.body() ?: workingDoc)
            }
        }

        val cleanedRaw = filterNoiseLines(rawBody, chapterTitle, rule.noiseLineRegexes)
        val cleaned = if (rule.id == "fanqie") FanqieFontDecoder.decode(cleanedRaw) else cleanedRaw
        val decodedTitle = if (rule.id == "fanqie") FanqieFontDecoder.decode(chapterTitle) else chapterTitle

        return ChapterExtractResult(
            ruleId = rule.id,
            ruleName = rule.name,
            chapterTitle = decodedTitle,
            text = cleaned,
            nextSubPageUrl = nextSubPageUrl
        )
    }

    private fun addCandidateLink(
        a: Element,
        out: MutableList<Pair<String, String>>,
        seen: MutableSet<String>
    ) {
        val abs = a.absUrl("href").trim()
        val text = a.text().trim()
        if (!abs.startsWith("http://") && !abs.startsWith("https://")) return
        if (text.isBlank() || text.length > 90) return
        val skipTexts = setOf("首页", "书架", "排行", "分类", "全本", "完本", "登录", "注册", "上一页", "下一页", "尾页", "返回顶部", "最新章节")
        if (text in skipTexts) return
        if (seen.add(abs)) {
            out.add(text to abs)
        }
    }

    private fun cleanElementToParagraphs(el: Element): String {
        val clone = el.clone()
        clone.select("br").append("\\n")
        clone.select("p, div, li, h1, h2, h3").prepend("\\n")
        return clone.text()
            .replace("\\n", "\n")
            .replace("\u00A0", " ")
            .replace("\u3000", " ")
            .replace(Regex("[ \\t]+"), " ")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun filterNoiseLines(text: String, chapterTitle: String, extraRegexes: List<Regex>): String {
        val allNoise = commonNoiseLineRegexes + extraRegexes
        val lines = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val kept = mutableListOf<String>()
        for ((idx, line) in lines.withIndex()) {
            // Strip duplicated chapter title on the first line
            if (idx == 0 && chapterTitle.isNotBlank() && line == chapterTitle) continue
            if (allNoise.any { it.containsMatchIn(line) }) continue
            kept.add(line)
        }
        return kept.joinToString("\n\n").trim()
    }

    /**
     * Detects intra-chapter pagination links such as `12345.html` -> `12345_2.html`
     * while carefully refusing "下一章" links so chapters are never accidentally merged.
     */
    internal fun findIntraChapterNextPageUrl(doc: Document, currentUrl: String): String? {
        val currentStem = extractUrlStem(currentUrl)
        for (a in doc.select("a[href]")) {
            val text = a.text().trim()
            if (text.contains("下一章") || text.contains("下章")) continue
            val isNextPageText = text == "下一页" || text == "下页" || text.contains("下一页") || text.contains("继续阅读")
            if (!isNextPageText) continue

            val abs = a.absUrl("href").trim()
            if (!abs.startsWith("http") || abs == currentUrl) continue
            val nextStem = extractUrlStem(abs)
            // Same chapter stem with `_2`, `-2`, `/2`, or `?page=2`
            val sameChapterSplit = currentStem.isNotBlank() && (
                nextStem.startsWith("${currentStem}_") ||
                    nextStem.startsWith("${currentStem}-") ||
                    (currentStem.contains("_") && nextStem.startsWith(currentStem.substringBeforeLast("_") + "_")) ||
                    (currentStem.contains("-") && nextStem.startsWith(currentStem.substringBeforeLast("-") + "-")) ||
                    abs.contains("page=", ignoreCase = true)
                )
            if (sameChapterSplit) return abs
        }
        return null
    }

    private fun findNextTocPageUrl(doc: Document, currentUrl: String): String? {
        for (a in doc.select("a[href]")) {
            val text = a.text().trim()
            if (text == "下一页" || text == "下页" || text == "下一页目录" || text == "下页目录") {
                val abs = a.absUrl("href").trim()
                if (abs.startsWith("http") && abs != currentUrl) return abs
            }
        }
        return null
    }

    private fun extractUrlStem(url: String): String {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val last = path.substringAfterLast('/').substringBeforeLast('.')
        return last
    }

    internal fun isLikelyChapterLink(text: String): Boolean {
        return Regex("第[零〇一二三四五六七八九十百千万两0-9]+[章回节卷集部篇话]|^\\d+[\\.、\\s]|序章|楔子|前言|引子|尾声|番外|感言")
            .containsMatchIn(text)
    }

    private fun extractChapterNumberHint(text: String): Int? {
        val arabic = Regex("第\\s*(\\d+)\\s*[章回节话]|^(\\d+)[\\.、\\s]").find(text)
        if (arabic != null) {
            val digits = arabic.groupValues[1].ifBlank { arabic.groupValues[2] }
            return digits.toIntOrNull()
        }
        val cn = Regex("第([零〇一二三四五六七八九十百千万两]+)[章回节话]").find(text)?.groupValues?.getOrNull(1)
        return cn?.let { parseSimpleChineseNumber(it) }
    }

    private fun parseSimpleChineseNumber(s: String): Int? {
        val map = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
            '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        var total = 0
        var current = 0
        for (ch in s) {
            when (ch) {
                '十' -> {
                    total += (if (current == 0) 1 else current) * 10
                    current = 0
                }
                '百' -> {
                    total += (if (current == 0) 1 else current) * 100
                    current = 0
                }
                '千' -> {
                    total += (if (current == 0) 1 else current) * 1000
                    current = 0
                }
                '万' -> {
                    total = (total + current) * 10000
                    current = 0
                }
                else -> {
                    val d = map[ch] ?: return null
                    current = d
                }
            }
        }
        total += current
        return total.takeIf { it > 0 }
    }

    private fun fixReverseChapterOrder(list: List<Pair<String, String>>): Pair<List<Pair<String, String>>, Boolean> {
        if (list.size < 6) return list to false
        // Keep the two samples disjoint even on short pages.
        val sampleSize = minOf(8, list.size / 2)
        val headNums = list.take(sampleSize).mapNotNull { extractChapterNumberHint(it.first) }
        val tailNums = list.takeLast(sampleSize).mapNotNull { extractChapterNumberHint(it.first) }
        if (headNums.size >= 2 && tailNums.size >= 2) {
            val headAvg = headNums.average()
            val tailAvg = tailNums.average()
            val shortDescending = list.size < 16 &&
                (headNums + tailNums).zipWithNext().all { (a, b) -> a > b }
            if (shortDescending || headAvg > tailAvg + 5.0) {
                return list.reversed() to true
            }
        }
        return list to false
    }
}
