package com.example.agent

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Legado-compatible book source data models.
 * Supports importing standard Legado (阅读) JSON book sources (single object or array).
 */
data class LegadoRuleSearch(
    val bookList: String? = null,
    val name: String? = null,
    val author: String? = null,
    val bookUrl: String? = null,
    val kind: String? = null,
    val intro: String? = null,
    val lastChapter: String? = null,
    val coverUrl: String? = null
)

data class LegadoRuleBookInfo(
    val name: String? = null,
    val author: String? = null,
    val intro: String? = null,
    val kind: String? = null,
    val tocUrl: String? = null,
    val lastChapter: String? = null
)

data class LegadoRuleToc(
    val chapterList: String? = null,
    val chapterName: String? = null,
    val chapterUrl: String? = null,
    val nextTocUrl: String? = null
)

data class LegadoRuleContent(
    val content: String? = null,
    val nextContentUrl: String? = null,
    val replaceRegex: String? = null
)

data class LegadoBookSource(
    val bookSourceName: String = "",
    val bookSourceUrl: String = "",
    val bookSourceGroup: String? = null,
    val enabled: Boolean = true,
    val enabledExplore: Boolean = true,
    val searchUrl: String? = null,
    val exploreUrl: String? = null,
    val header: String? = null,
    val ruleSearch: LegadoRuleSearch? = null,
    val ruleExplore: LegadoRuleSearch? = null,
    val ruleBookInfo: LegadoRuleBookInfo? = null,
    val ruleToc: LegadoRuleToc? = null,
    val ruleContent: LegadoRuleContent? = null
) {
    fun hostKey(): String = runCatching {
        URI(bookSourceUrl.trim()).host.orEmpty().lowercase(Locale.US).removePrefix("www.")
    }.getOrDefault("")
}

data class BookSourceCategory(
    val title: String,
    val url: String
)

data class ParsedSearchRequestSpec(
    val url: String,
    val method: String = "GET",
    val body: String? = null,
    val contentType: String? = null,
    val charset: String = "UTF-8",
    val headers: Map<String, String> = emptyMap()
)

data class BookSourceSearchItem(
    val title: String,
    val author: String,
    val bookUrl: String,
    val kind: String,
    val intro: String,
    val lastChapter: String,
    val sourceName: String,
    val sourceUrl: String,
    val coverUrl: String = ""
)

/**
 * Pure, testable Legado rule parser & Jsoup evaluator supporting:
 * - Standard CSS selectors and `@css:` prefix
 * - Legado chained selectors (`class.item.0@tag.a.0@text`, `id.list@tag.dd`, `@href`, `@html`, `@textNodes`)
 * - Fallback alternatives (`||`)
 * - Regex post-processing (`##pattern##replacement` or `##pattern`)
 * - `exploreUrl` category/tag extraction (`玄幻::/sort/1/` and JSON array format)
 * - `searchUrl` template resolution (`{{key}}`, `{{page}}`, POST body & charset options)
 */
object LegadoRuleEngine {

    private val gson: Gson = Gson()

    fun parseSourcesJson(rawJson: String): List<LegadoBookSource> {
        val trimmed = rawJson.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return emptyList()
        val root: JsonElement = JsonParser.parseString(trimmed)
        val rawList: List<LegadoBookSource> = when {
            root.isJsonArray -> {
                root.asJsonArray.mapNotNull { el ->
                    if (!el.isJsonObject) null
                    else runCatching { gson.fromJson(el, LegadoBookSource::class.java) }.getOrNull()
                }
            }
            root.isJsonObject -> {
                listOfNotNull(runCatching { gson.fromJson(root, LegadoBookSource::class.java) }.getOrNull())
            }
            else -> emptyList()
        }
        return rawList
            .map { src ->
                src.copy(
                    bookSourceName = src.bookSourceName.trim().ifBlank { src.bookSourceUrl.trim() },
                    bookSourceUrl = src.bookSourceUrl.trim().trimEnd('/')
                )
            }
            .filter { src ->
                src.bookSourceUrl.startsWith("http://", ignoreCase = true) ||
                    src.bookSourceUrl.startsWith("https://", ignoreCase = true)
            }
    }

    fun parseExploreCategories(source: LegadoBookSource): List<BookSourceCategory> {
        val raw = source.exploreUrl?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        val categories = mutableListOf<BookSourceCategory>()

        // JSON array format: [{"title":"玄幻","url":"/sort/1/"}]
        if (raw.startsWith("[")) {
            runCatching {
                val arr = JsonParser.parseString(raw).asJsonArray
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    val obj = el.asJsonObject
                    val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    val url = obj.get("url")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    if (title.isNotEmpty() && url.isNotEmpty()) {
                        categories.add(BookSourceCategory(title, resolveUrl(source.bookSourceUrl, url)))
                    }
                }
            }
            if (categories.isNotEmpty()) return categories
        }

        // Standard Legado line/&& format: "玄幻::/sort/1/\n都市::/sort/2/"
        val entries = raw.split(Regex("[\r\n]+|&&"))
        for (entry in entries) {
            val idx = entry.indexOf("::")
            if (idx <= 0) continue
            val title = entry.substring(0, idx).trim()
            val rawUrl = entry.substring(idx + 2).trim()
            if (title.isNotEmpty() && rawUrl.isNotEmpty()) {
                val expanded = rawUrl.replace("{{page}}", "1")
                categories.add(BookSourceCategory(title, resolveUrl(source.bookSourceUrl, expanded)))
            }
        }
        return categories
    }

    fun buildSearchRequest(
        source: LegadoBookSource,
        keyword: String,
        page: Int = 1
    ): ParsedSearchRequestSpec? {
        val rawSpec = source.searchUrl?.trim().orEmpty()
        if (rawSpec.isEmpty()) return null

        // Split optional Legado JSON options after the first `,` preceding `{`
        var urlPart = rawSpec
        var optionsJson: String? = null
        val commaBraceIdx = rawSpec.indexOf(",{")
        val commaSpaceBraceIdx = if (commaBraceIdx < 0) Regex(",\\s*\\{").find(rawSpec)?.range?.first ?: -1 else commaBraceIdx
        if (commaSpaceBraceIdx > 0) {
            urlPart = rawSpec.substring(0, commaSpaceBraceIdx).trim()
            optionsJson = rawSpec.substring(commaSpaceBraceIdx + 1).trim()
        }

        var method = "GET"
        var bodyTemplate: String? = null
        var charset = "UTF-8"
        val headers = parseHeadersJson(source.header).toMutableMap()

        if (!optionsJson.isNullOrBlank()) {
            runCatching {
                val opt = JsonParser.parseString(optionsJson).asJsonObject
                opt.get("method")?.takeIf { !it.isJsonNull }?.asString?.trim()?.uppercase(Locale.US)?.let {
                    if (it == "POST" || it == "GET") method = it
                }
                opt.get("body")?.takeIf { !it.isJsonNull }?.asString?.let { bodyTemplate = it }
                opt.get("charset")?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    charset = it
                }
                opt.get("headers")?.let { hEl ->
                    if (hEl.isJsonObject) {
                        for ((k, v) in hEl.asJsonObject.entrySet()) {
                            if (v.isJsonPrimitive) headers[k] = v.asString
                        }
                    } else if (hEl.isJsonPrimitive) {
                        headers.putAll(parseHeadersJson(hEl.asString))
                    }
                }
            }
        }

        val resolvedCharset = resolveCharsetName(charset)
        val encodedKey = runCatching { URLEncoder.encode(keyword, resolvedCharset) }
            .getOrElse { URLEncoder.encode(keyword, "UTF-8") }

        val finalUrl = resolveUrl(
            source.bookSourceUrl,
            urlPart
                .replace("{{key}}", encodedKey)
                .replace("{{page}}", page.toString())
        )
        val finalBody = bodyTemplate
            ?.replace("{{key}}", encodedKey)
            ?.replace("{{page}}", page.toString())

        val contentType = if (method == "POST") {
            if (finalBody?.trim()?.startsWith("{") == true) "application/json; charset=$resolvedCharset"
            else "application/x-www-form-urlencoded; charset=$resolvedCharset"
        } else null

        return ParsedSearchRequestSpec(
            url = finalUrl,
            method = method,
            body = finalBody,
            contentType = contentType,
            charset = resolvedCharset,
            headers = headers
        )
    }

    fun parseHeadersJson(raw: String?): Map<String, String> {
        val trimmed = raw?.trim().orEmpty()
        if (!trimmed.startsWith("{")) return emptyMap()
        return runCatching {
            val obj = JsonParser.parseString(trimmed).asJsonObject
            val out = linkedMapOf<String, String>()
            for ((k, v) in obj.entrySet()) {
                if (v.isJsonPrimitive) out[k] = v.asString
            }
            out
        }.getOrDefault(emptyMap())
    }

    fun extractSearchItems(
        doc: Document,
        baseUrl: String,
        source: LegadoBookSource,
        rule: LegadoRuleSearch?,
        limit: Int = 15
    ): List<BookSourceSearchItem> {
        if (rule == null || rule.bookList.isNullOrBlank()) return emptyList()
        val listElements = selectElements(doc, rule.bookList)
        val out = mutableListOf<BookSourceSearchItem>()
        val seen = mutableSetOf<String>()

        for (itemEl in listElements) {
            if (out.size >= limit) break
            val title = extractString(itemEl, rule.name, baseUrl).trim()
            val bookUrl = resolveUrl(baseUrl, extractString(itemEl, rule.bookUrl, baseUrl).trim())
            if (title.isBlank() || !bookUrl.startsWith("http")) continue
            if (!seen.add(bookUrl)) continue

            val author = extractString(itemEl, rule.author, baseUrl)
                .replace(Regex("^(?:作者|作\\s*者|著)[:：\\s]*"), "")
                .trim()
            val kind = extractString(itemEl, rule.kind, baseUrl).trim()
            val intro = extractString(itemEl, rule.intro, baseUrl).trim().take(240)
            val lastCh = extractString(itemEl, rule.lastChapter, baseUrl).trim()
            val rawCover = extractString(itemEl, rule.coverUrl, baseUrl).trim()
            val coverUrl = if (rawCover.isNotBlank()) resolveUrl(baseUrl, rawCover) else ""

            out.add(
                BookSourceSearchItem(
                    title = NovelSiteRules.cleanBookTitle(title).ifBlank { title },
                    author = author,
                    bookUrl = bookUrl,
                    kind = kind,
                    intro = intro,
                    lastChapter = lastCh,
                    sourceName = source.bookSourceName,
                    sourceUrl = source.bookSourceUrl,
                    coverUrl = coverUrl
                )
            )
        }
        return out
    }

    fun extractCatalogWithSource(
        doc: Document,
        baseUrl: String,
        source: LegadoBookSource
    ): CatalogExtractResult? {
        val tocRule = source.ruleToc ?: return null
        val listRule = tocRule.chapterList?.takeIf { it.isNotBlank() } ?: return null
        val nodes = selectElements(doc, listRule)
        if (nodes.isEmpty()) return null

        val chapters = mutableListOf<Map<String, String>>()
        val seen = mutableSetOf<String>()
        for (node in nodes) {
            val chName = if (!tocRule.chapterName.isNullOrBlank()) {
                extractString(node, tocRule.chapterName, baseUrl)
            } else {
                node.text().trim()
            }.trim()
            val rawHref = if (!tocRule.chapterUrl.isNullOrBlank()) {
                extractString(node, tocRule.chapterUrl, baseUrl)
            } else {
                node.absUrl("href").ifBlank { node.attr("href") }
            }.trim()
            val chUrl = resolveUrl(baseUrl, rawHref)
            if (chName.isNotEmpty() && chUrl.startsWith("http") && seen.add(chUrl)) {
                chapters.add(mapOf("text" to chName.take(80), "url" to chUrl))
            }
        }
        if (chapters.isEmpty()) return null

        val bookTitle = extractString(doc, source.ruleBookInfo?.name, baseUrl)
            .ifBlank { NovelSiteRules.cleanBookTitle(doc.title()) }
        val author = extractString(doc, source.ruleBookInfo?.author, baseUrl)
            .replace(Regex("^(?:作者|作\\s*者)[:：\\s]*"), "")
            .trim()
        val nextToc = extractString(doc, tocRule.nextTocUrl, baseUrl)
            .takeIf { it.isNotBlank() }
            ?.let { resolveUrl(baseUrl, it) }

        return CatalogExtractResult(
            ruleId = "legado_${source.hostKey()}",
            ruleName = "书源：${source.bookSourceName}",
            bookTitle = bookTitle,
            author = author,
            chapters = chapters,
            downloadLinks = emptyList(),
            nextTocPageUrl = nextToc,
            reversedOrderFixed = false
        )
    }

    fun extractChapterWithSource(
        doc: Document,
        baseUrl: String,
        source: LegadoBookSource
    ): ChapterExtractResult? {
        val contentRule = source.ruleContent ?: return null
        val selector = contentRule.content?.takeIf { it.isNotBlank() } ?: return null
        var text = extractString(doc, selector, baseUrl, preserveParagraphs = true)
        if (text.isBlank()) return null

        contentRule.replaceRegex?.takeIf { it.isNotBlank() }?.let { rawReplace ->
            text = applyReplaceRegexList(text, rawReplace)
        }
        val nextUrl = extractString(doc, contentRule.nextContentUrl, baseUrl)
            .takeIf { it.isNotBlank() }
            ?.let { resolveUrl(baseUrl, it) }

        val title = doc.selectFirst("h1, .bookname h1, .title")?.text()?.trim().orEmpty()
        return ChapterExtractResult(
            ruleId = "legado_${source.hostKey()}",
            ruleName = "书源：${source.bookSourceName}",
            chapterTitle = title,
            text = text.trim(),
            nextSubPageUrl = nextUrl
        )
    }

    fun selectElements(root: Element, rawRule: String?): List<Element> {
        val trimmed = rawRule?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        for (alt in splitFallbackAlternatives(trimmed)) {
            val cleanAlt = alt.substringBefore("##").trim()
            if (cleanAlt.isEmpty()) continue
            val matched = evaluateElementChain(root, cleanAlt)
            if (matched.isNotEmpty()) return matched
        }
        return emptyList()
    }

    fun extractString(
        root: Element,
        rawRule: String?,
        baseUrl: String = "",
        preserveParagraphs: Boolean = false
    ): String {
        val trimmed = rawRule?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""

        for (alt in splitFallbackAlternatives(trimmed)) {
            val (ruleBody, regexParts) = splitRegexSuffix(alt)
            val rawResult = evaluateStringChain(root, ruleBody.trim(), baseUrl, preserveParagraphs)
            if (rawResult.isNotBlank()) {
                val cleaned = applyInlineRegex(rawResult, regexParts)
                if (cleaned.isNotBlank()) return cleaned.trim()
            }
        }
        return ""
    }

    fun resolveUrl(baseUrl: String, candidate: String): String {
        val c = candidate.trim()
        if (c.isEmpty()) return ""
        if (c.startsWith("http://", ignoreCase = true) || c.startsWith("https://", ignoreCase = true)) return c
        if (c.startsWith("//")) return "https:$c"
        return runCatching { URI(baseUrl.trim()).resolve(c).toString() }.getOrDefault(c)
    }

    private fun splitFallbackAlternatives(rule: String): List<String> =
        rule.split("||").map { it.trim() }.filter { it.isNotEmpty() }

    private fun splitRegexSuffix(rule: String): Pair<String, List<String>> {
        val parts = rule.split("##")
        return if (parts.size <= 1) {
            rule to emptyList()
        } else {
            parts.first() to parts.drop(1)
        }
    }

    private fun applyInlineRegex(text: String, regexParts: List<String>): String {
        if (regexParts.isEmpty()) return text
        val pattern = regexParts.getOrNull(0).orEmpty()
        if (pattern.isEmpty()) return text
        val replacement = regexParts.getOrNull(1).orEmpty()
        return runCatching { text.replace(Regex(pattern), replacement) }.getOrDefault(text)
    }

    private fun applyReplaceRegexList(text: String, rawReplace: String): String {
        var result = text
        for (line in rawReplace.split("\n")) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.removePrefix("##").split("##")
            val pattern = parts.getOrNull(0).orEmpty()
            val repl = parts.getOrNull(1).orEmpty()
            if (pattern.isNotEmpty()) {
                result = runCatching { result.replace(Regex(pattern), repl) }.getOrDefault(result)
            }
        }
        return result
    }

    private fun evaluateElementChain(root: Element, rule: String): List<Element> {
        val normalized = rule.removePrefix("@css:").trim()
        if (normalized.isEmpty()) return emptyList()
        // If pure CSS selector (no @), run directly
        if (!normalized.contains("@") && !isLegadoToken(normalized)) {
            return runCatching { root.select(normalized).toList() }.getOrDefault(emptyList())
        }

        val segments = normalized.split("@").map { it.trim() }.filter { it.isNotEmpty() }
        var current: List<Element> = listOf(root)
        for (seg in segments) {
            if (isTerminalExtractor(seg)) break
            val next = mutableListOf<Element>()
            for (el in current) {
                next.addAll(selectSingleSegment(el, seg))
            }
            current = next
            if (current.isEmpty()) break
        }
        return current
    }

    private fun evaluateStringChain(
        root: Element,
        rule: String,
        baseUrl: String,
        preserveParagraphs: Boolean
    ): String {
        if (rule.isEmpty()) return ""
        val normalized = rule.removePrefix("@css:").trim()
        val segments = normalized.split("@").map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""

        val last = segments.last()
        val hasExtractor = isTerminalExtractor(last)
        val elementSegments = if (hasExtractor) segments.dropLast(1) else segments
        val extractor = if (hasExtractor) last else "text"

        var nodes: List<Element> = listOf(root)
        for (seg in elementSegments) {
            val next = mutableListOf<Element>()
            for (el in nodes) {
                next.addAll(selectSingleSegment(el, seg))
            }
            nodes = next
            if (nodes.isEmpty()) return ""
        }

        return when (extractor.lowercase(Locale.US)) {
            "text" -> {
                if (preserveParagraphs) {
                    nodes.joinToString("\n\n") { extractParagraphText(it) }
                } else {
                    nodes.joinToString(" ") { it.text().trim() }.trim()
                }
            }
            "owntext" -> nodes.joinToString(" ") { it.ownText().trim() }.trim()
            "textnodes" -> nodes.flatMap { it.textNodes() }.map { it.text().trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
            "html", "all" -> {
                if (preserveParagraphs) {
                    nodes.joinToString("\n\n") { extractParagraphText(it) }
                } else {
                    nodes.joinToString("\n") { it.html() }
                }
            }
            "href" -> {
                val first = nodes.firstOrNull() ?: return ""
                first.absUrl("href").ifBlank { resolveUrl(baseUrl, first.attr("href")) }
            }
            "src" -> {
                val first = nodes.firstOrNull() ?: return ""
                first.absUrl("src").ifBlank { resolveUrl(baseUrl, first.attr("src")) }
            }
            else -> {
                val first = nodes.firstOrNull() ?: return ""
                val attrName = extractor.removePrefix("attr(").removeSuffix(")").trim()
                if (attrName.isNotEmpty()) first.attr(attrName) else first.text()
            }
        }
    }

    private fun extractParagraphText(el: Element): String {
        val clone = el.clone()
        clone.select("script, style, noscript, iframe, .ad, .ads").remove()
        clone.select("br").append("\\n")
        clone.select("p, div").prepend("\\n")
        return clone.text()
            .replace("\\n", "\n")
            .replace('\u00A0', ' ')
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
    }

    private fun isTerminalExtractor(seg: String): Boolean {
        val l = seg.lowercase(Locale.US)
        return l == "text" || l == "owntext" || l == "textnodes" || l == "html" ||
            l == "all" || l == "href" || l == "src" || l.startsWith("attr(")
    }

    private fun isLegadoToken(seg: String): Boolean =
        seg.startsWith("class.") || seg.startsWith("id.") || seg.startsWith("tag.") || seg.startsWith("children")

    private fun selectSingleSegment(el: Element, seg: String): List<Element> {
        if (seg == "children") return el.children().toList()

        val (selectorPart, indexOpt) = parseLegadoSegmentAndIndex(seg)
        val matched = when {
            selectorPart.startsWith("class.") -> {
                val cls = selectorPart.removePrefix("class.").trim().replace(" ", ".")
                runCatching { el.select(".$cls").toList() }.getOrDefault(emptyList())
            }
            selectorPart.startsWith("id.") -> {
                val id = selectorPart.removePrefix("id.").trim()
                runCatching { el.select("#$id").toList() }.getOrDefault(emptyList())
            }
            selectorPart.startsWith("tag.") -> {
                val tag = selectorPart.removePrefix("tag.").trim()
                runCatching { el.select(tag).toList() }.getOrDefault(emptyList())
            }
            else -> {
                runCatching { el.select(selectorPart).toList() }.getOrDefault(emptyList())
            }
        }

        if (indexOpt == null || matched.isEmpty()) return matched
        val resolvedIdx = if (indexOpt < 0) matched.size + indexOpt else indexOpt
        return if (resolvedIdx in matched.indices) listOf(matched[resolvedIdx]) else emptyList()
    }

    private fun parseLegadoSegmentAndIndex(seg: String): Pair<String, Int?> {
        // Supports "class.item.0", "tag.a.-1", "li.2"
        val lastDot = seg.lastIndexOf('.')
        if (lastDot > 0) {
            val tail = seg.substring(lastDot + 1)
            val idx = tail.toIntOrNull()
            if (idx != null) {
                return seg.substring(0, lastDot) to idx
            }
        }
        return seg to null
    }

    private fun resolveCharsetName(raw: String): String {
        val lower = raw.trim().lowercase(Locale.US)
        return when {
            lower.contains("gb") -> if (Charset.isSupported("GB18030")) "GB18030" else "GBK"
            else -> "UTF-8"
        }
    }
}

/**
 * Persistent store for user-imported Legado-compatible book sources.
 */
class BookSourceStore(context: Context) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val agentDir = File(context.filesDir, "agent").apply { mkdirs() }
    private val sourcesFile = File(agentDir, "custom_book_sources.json")

    private val _sources = MutableStateFlow(loadSync())
    val sources: StateFlow<List<LegadoBookSource>> = _sources.asStateFlow()

    private fun loadSync(): List<LegadoBookSource> {
        if (!sourcesFile.exists()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<LegadoBookSource>>() {}.type
            gson.fromJson<List<LegadoBookSource>>(sourcesFile.readText(Charsets.UTF_8), type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun saveSync(list: List<LegadoBookSource>) {
        runCatching {
            agentDir.mkdirs()
            sourcesFile.writeText(gson.toJson(list), Charsets.UTF_8)
        }
    }

    fun getEnabledSources(): List<LegadoBookSource> = _sources.value.filter { it.enabled }

    fun findMatchingSource(url: String): LegadoBookSource? {
        val targetHost = runCatching {
            URI(url.trim()).host.orEmpty().lowercase(Locale.US).removePrefix("www.")
        }.getOrDefault("")
        if (targetHost.isEmpty()) return null
        return _sources.value.firstOrNull { src ->
            src.enabled && src.hostKey().isNotEmpty() && (
                targetHost == src.hostKey() ||
                    targetHost.endsWith(".${src.hostKey()}") ||
                    src.hostKey().endsWith(".$targetHost")
                )
        }
    }

    suspend fun importSourcesJson(rawJson: String): Int {
        val parsed = LegadoRuleEngine.parseSourcesJson(rawJson)
        require(parsed.isNotEmpty()) { "未解析到有效的 Legado 书源 JSON（需包含 bookSourceUrl）" }

        val merged = _sources.value.associateBy { it.bookSourceUrl }.toMutableMap()
        for (src in parsed) {
            merged[src.bookSourceUrl] = src
        }
        val updated = merged.values.toList()
        _sources.value = updated
        withContext(Dispatchers.IO) { saveSync(updated) }
        return parsed.size
    }

    suspend fun setSourceEnabled(sourceUrl: String, enabled: Boolean) {
        val updated = _sources.value.map {
            if (it.bookSourceUrl == sourceUrl) it.copy(enabled = enabled) else it
        }
        _sources.value = updated
        withContext(Dispatchers.IO) { saveSync(updated) }
    }

    suspend fun deleteSource(sourceUrl: String) {
        val updated = _sources.value.filterNot { it.bookSourceUrl == sourceUrl }
        _sources.value = updated
        withContext(Dispatchers.IO) { saveSync(updated) }
    }

    suspend fun clearAllSources() {
        _sources.value = emptyList()
        withContext(Dispatchers.IO) { saveSync(emptyList()) }
    }
}

data class DomainHealthEntry(
    val host: String,
    val consecutiveFailures: Int = 0,
    val lastReason: String = "",
    val blockedUntilMs: Long = 0L,
    val lastSuccessAtMs: Long = 0L
)

/**
 * Persistent domain health & automatic cooldown blocklist so the agent never wastes turns
 * re-probing dead, 403-blocked, CAPTCHA-gated, or VIP-locked domains.
 */
class DomainHealthStore(context: Context? = null) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val file: File? = context?.let { File(File(it.filesDir, "agent").apply { mkdirs() }, "domain_health.json") }
    private val map = ConcurrentHashMap<String, DomainHealthEntry>()

    private val _blockedCount = MutableStateFlow(0)
    val blockedCount: StateFlow<Int> = _blockedCount.asStateFlow()

    init {
        loadSync()
    }

    private fun loadSync() {
        val f = file ?: return
        if (!f.exists()) return
        runCatching {
            val type = object : TypeToken<List<DomainHealthEntry>>() {}.type
            val loaded = gson.fromJson<List<DomainHealthEntry>>(f.readText(Charsets.UTF_8), type).orEmpty()
            for (entry in loaded) {
                if (entry.host.isNotBlank()) map[entry.host] = entry
            }
        }
        refreshBlockedCount()
    }

    private fun saveSync() {
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(gson.toJson(map.values.toList()), Charsets.UTF_8)
        }
    }

    private fun refreshBlockedCount(now: Long = System.currentTimeMillis()) {
        _blockedCount.value = map.values.count { it.blockedUntilMs > now }
    }

    fun normalizeHost(urlOrHost: String): String {
        val trimmed = urlOrHost.trim()
        val host = if (trimmed.contains("://")) {
            runCatching { URI(trimmed).host.orEmpty() }.getOrDefault("")
        } else {
            trimmed.substringBefore("/")
        }
        return host.lowercase(Locale.US).removePrefix("www.")
    }

    fun isBlocked(urlOrHost: String, now: Long = System.currentTimeMillis()): Boolean {
        val host = normalizeHost(urlOrHost)
        if (host.isEmpty()) return false
        val entry = map[host] ?: return false
        return entry.blockedUntilMs > now
    }

    fun getBlockedReason(urlOrHost: String, now: Long = System.currentTimeMillis()): String? {
        val host = normalizeHost(urlOrHost)
        val entry = map[host] ?: return null
        return if (entry.blockedUntilMs > now) entry.lastReason else null
    }

    fun hasRecentSuccess(urlOrHost: String, now: Long = System.currentTimeMillis()): Boolean {
        val host = normalizeHost(urlOrHost)
        val entry = map[host] ?: return false
        return entry.lastSuccessAtMs > 0L && (now - entry.lastSuccessAtMs) < SUCCESS_MEMORY_MS && entry.blockedUntilMs <= now
    }

    fun recordFailure(
        urlOrHost: String,
        reason: String,
        isHardBlock: Boolean,
        now: Long = System.currentTimeMillis()
    ) {
        val host = normalizeHost(urlOrHost)
        if (host.isEmpty()) return
        val prev = map[host]
        val failures = (prev?.consecutiveFailures ?: 0) + 1
        val cooldown = when {
            isHardBlock -> HARD_BLOCK_COOLDOWN_MS
            failures >= 2 -> SOFT_BLOCK_COOLDOWN_MS
            else -> 0L
        }
        map[host] = DomainHealthEntry(
            host = host,
            consecutiveFailures = failures,
            lastReason = reason.take(120),
            blockedUntilMs = if (cooldown > 0L) now + cooldown else (prev?.blockedUntilMs ?: 0L),
            lastSuccessAtMs = prev?.lastSuccessAtMs ?: 0L
        )
        refreshBlockedCount(now)
        saveSync()
    }

    fun recordSuccess(urlOrHost: String, now: Long = System.currentTimeMillis()) {
        val host = normalizeHost(urlOrHost)
        if (host.isEmpty()) return
        map[host] = DomainHealthEntry(
            host = host,
            consecutiveFailures = 0,
            lastReason = "",
            blockedUntilMs = 0L,
            lastSuccessAtMs = now
        )
        refreshBlockedCount(now)
        saveSync()
    }

    fun listActiveBlockedHosts(now: Long = System.currentTimeMillis()): List<DomainHealthEntry> =
        map.values.filter { it.blockedUntilMs > now }.sortedByDescending { it.blockedUntilMs }

    fun clearAll() {
        map.clear()
        refreshBlockedCount()
        saveSync()
    }

    companion object {
        private const val HARD_BLOCK_COOLDOWN_MS = 6L * 60L * 60L * 1000L // 6 hours
        private const val SOFT_BLOCK_COOLDOWN_MS = 2L * 60L * 60L * 1000L // 2 hours
        private const val SUCCESS_MEMORY_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
    }
}
