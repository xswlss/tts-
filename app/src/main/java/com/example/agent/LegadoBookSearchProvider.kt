package com.example.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resumeWithException

/**
 * Search only user-enabled sources, not arbitrary JS. One network implementation shared by
 * the screen and Agent. Search requests carry no cookies or authentication headers.
 */
internal class LegadoBookSearchProvider(
    client: OkHttpClient,
    private val sources: () -> List<LegadoBookSource>,
    private val health: DomainHealthStore,
    private val sourceTimeoutMs: Long = 4_000,
    private val overallTimeoutMs: Long = 11_000
) : BookSearchProvider {
    private val client = client.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(okhttp3.Authenticator.NONE)
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter(::isPublicBookSourceAddress).ifEmpty {
                    throw UnknownHostException("书源没有可用的公网地址")
                }
        })
        .build()
    private val requestSlots = Semaphore(5)
    // Fixed lock stripes bound memory while still capping each resolved hostname.
    private val hostSlots = List(64) { Semaphore(2) }

    data class RawResult(
        val items: List<BookSourceSearchItem>,
        val diagnostics: List<SourceSearchDiagnostic>
    )

    override suspend fun search(request: BookSearchRequest): BookProviderResult =
        toProviderResult(searchRaw(request), request)

    override suspend fun searchProgressively(
        request: BookSearchRequest,
        onPartial: (BookProviderResult) -> Unit
    ): BookProviderResult = toProviderResult(
        searchRaw(request, onPartial = { onPartial(toProviderResult(it, request)) }),
        request
    )

    private fun toProviderResult(raw: RawResult, request: BookSearchRequest): BookProviderResult =
        BookProviderResult(
            items = raw.items.map { hit ->
                DiscoveredBookItem(
                    title = hit.title, author = hit.author, platform = hit.sourceName,
                    mediaType = "novel", tags = splitBookSearchTags(hit.kind),
                    summary = hit.intro, url = hit.bookUrl, coverUrl = hit.coverUrl,
                    status = when {
                        hit.kind.contains("完结") || hit.kind.contains("完本") -> "完结"
                        hit.kind.contains("连载") -> "连载"
                        else -> ""
                    },
                    sourceUrl = hit.sourceUrl, lastChapter = hit.lastChapter, imported = true,
                    sourceReliability = if (health.hasRecentSuccess(hit.sourceUrl)) 2 else 0
                )
            }.filter { item ->
                when (request.status) {
                    "finished" -> item.status == "完结"
                    "ongoing" -> item.status == "连载"
                    else -> true
                }
            },
            diagnostics = raw.diagnostics
        )

    private data class Target(
        val source: LegadoBookSource,
        val specs: List<ParsedSearchRequestSpec>,
        val rule: LegadoRuleSearch?,
        val invalidReason: String? = null
    )

    suspend fun searchRaw(
        request: BookSearchRequest,
        candidates: List<LegadoBookSource> = sources(),
        limitPerSource: Int = 8,
        onPartial: ((RawResult) -> Unit)? = null
    ): RawResult {
        if (request.mediaType == "comic" || request.mediaType == "ebook") {
            return RawResult(emptyList(), emptyList())
        }
        val enabled = candidates.filter { source ->
            source.enabled && (request.sourceName.isNullOrBlank() ||
                source.bookSourceName.contains(request.sourceName, ignoreCase = true))
        }
        if (enabled.isEmpty()) return RawResult(emptyList(), listOf(
            SourceSearchDiagnostic("自定义书源", "skipped", 0, 0, "未启用自定义书源")
        ))
        val ranked = health.rankSearchSources(enabled)
        val blocked = enabled.filter { health.isBlocked(it.bookSourceUrl) }.map {
            SourceSearchDiagnostic(it.bookSourceName, "blocked", 0, 0, "书源冷却，暂未请求")
        }
        val targets = ranked.mapNotNull { source -> buildTarget(source, request) }
        if (targets.isEmpty()) return RawResult(emptyList(), blocked.ifEmpty {
            listOf(SourceSearchDiagnostic("自定义书源", "skipped", 0, 0, "没有适用于当前模式的规则"))
        })

        val completed = arrayOfNulls<RawResult>(targets.size)
        val next = AtomicInteger()
        val progressLock = Mutex()
        fun merge(results: List<RawResult>) =
            RawResult(results.flatMap { it.items }, results.flatMap { it.diagnostics } + blocked)
        withTimeoutOrNull(overallTimeoutMs) {
            coroutineScope {
                List(minOf(5, targets.size)) {
                    async {
                        while (true) {
                            val index = next.getAndIncrement()
                            val target = targets.getOrNull(index) ?: break
                            val result = queryTarget(target, limitPerSource)
                            progressLock.withLock {
                                completed[index] = result
                                onPartial?.invoke(merge(completed.filterNotNull()))
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        val results = targets.mapIndexed { index, target ->
            completed[index] ?: RawResult(emptyList(), listOf(
                SourceSearchDiagnostic(target.source.bookSourceName, "timeout", 0, 0, "达到本次书源检索时限")
            ))
        }
        return merge(results)
    }

    private fun buildTarget(source: LegadoBookSource, request: BookSearchRequest): Target? {
        if (request.mode == BookSearchMode.TAGS) {
            if (!source.enabledExplore || source.exploreUrl.isNullOrBlank()) return null
            val normalizedTags = request.tags.map(::normalizeBookName).filter(String::isNotEmpty)
            val specs = LegadoRuleEngine.parseExploreCategories(source).filter { category ->
                val key = normalizeBookName(category.title)
                key.isNotEmpty() && normalizedTags.any { it == key || (it.length >= 2 && it in key) }
            }.take(2).map {
                ParsedSearchRequestSpec(it.url, headers = LegadoRuleEngine.parseHeadersJson(source.header))
            }
            val rule = source.ruleExplore ?: source.ruleSearch
            return specs.takeIf(List<ParsedSearchRequestSpec>::isNotEmpty)?.let {
                Target(source, it, rule, LegadoRuleEngine.searchRuleDiagnostic(rule))
            }
        }
        if (source.searchUrl.isNullOrBlank() || request.keyword.isBlank()) return null
        val spec = LegadoRuleEngine.buildSearchRequest(source, request.keyword, request.page)
        return Target(source, listOfNotNull(spec), source.ruleSearch,
            if (spec == null) "不支持该查询 URL 规则" else LegadoRuleEngine.searchRuleDiagnostic(source.ruleSearch))
    }

    private suspend fun queryTarget(target: Target, limit: Int): RawResult {
        val started = System.nanoTime()
        val source = target.source
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        fun result(status: String, hits: List<BookSourceSearchItem> = emptyList(), reason: String = "") =
            RawResult(hits, listOf(SourceSearchDiagnostic(source.bookSourceName, status, hits.size, elapsed(), reason)))
        target.invalidReason?.let { return result("unsupported", reason = it) }
        return try {
            val hits = withTimeoutOrNull(sourceTimeoutMs) {
                target.specs.flatMap { spec ->
                    val response = fetch(spec, source)
                    val doc = Jsoup.parse(response.text, response.url)
                    LegadoRuleEngine.extractSearchItems(doc, response.url, source, target.rule, limit,
                        rawBody = response.text)
                }.filter { isValidBookSearchLink(it.bookUrl) }
                    .distinctBy { it.bookUrl }.take(limit)
            }
            if (hits == null) {
                health.recordFailure(source.bookSourceUrl, "书源请求超时", false, elapsedMs = elapsed())
                result("timeout", reason = "书源请求超时")
            } else {
                // A successful zero-result search still indicates that the source responded.
                health.recordSuccess(source.bookSourceUrl, elapsedMs = elapsed())
                result(if (hits.isEmpty()) "empty" else "ok", hits)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SourceFailure) {
            if (e.trackHealth) health.recordFailure(source.bookSourceUrl, e.message.orEmpty(), e.hardBlock, elapsedMs = elapsed())
            result(e.status, reason = e.message.orEmpty())
        } catch (e: Exception) {
            health.recordFailure(source.bookSourceUrl, e.javaClass.simpleName, false, elapsedMs = elapsed())
            result("error", reason = e.javaClass.simpleName)
        }
    }

    private data class Fetched(val text: String, val url: String)
    private data class WireResponse(
        val code: Int, val location: String?, val bytes: ByteArray, val charset: Charset?
    )
    private class SourceFailure(
        reason: String, val status: String = "error", val hardBlock: Boolean = false,
        val trackHealth: Boolean = true
    ) : IOException(reason)

    private suspend fun fetch(spec: ParsedSearchRequestSpec, source: LegadoBookSource): Fetched {
        val sourceUrl = publicUrl(source.bookSourceUrl)
        var url = publicUrl(spec.url)
        fun sameSite(candidate: HttpUrl): Boolean =
            candidate.host.removePrefix("www.") == sourceUrl.host.removePrefix("www.")
        if (!sameSite(url)) throw SourceFailure("查询地址与已启用书源域名不符", "unsupported", trackHealth = false)
        var post = spec.method.equals("POST", ignoreCase = true)
        repeat(4) { hop ->
            val request = Request.Builder().url(url)
                .header("User-Agent", "TTSBookSearch/1.0 (https://github.com/xswlss/tts-)")
                .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                .apply {
                    for ((key, value) in spec.headers) {
                        if (key.lowercase(Locale.ROOT) in SAFE_HEADERS && value.isNotBlank()) header(key, value)
                    }
                    if (post) {
                        val media = (spec.contentType ?: "application/x-www-form-urlencoded; charset=${spec.charset}").toMediaType()
                        post(spec.body.orEmpty().toRequestBody(media))
                    }
                }.build()
            val stripe = hostSlots[(url.host.removePrefix("www.").hashCode() and Int.MAX_VALUE) % hostSlots.size]
            val response = stripe.withPermit { requestSlots.withPermit { execute(request) } }
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                val next = response.location?.let(url::resolve)
                    ?: throw SourceFailure("书源重定向无效", trackHealth = false)
                if (hop == 3 || !isValidBookSearchLink(next.toString()) || !sameSite(next) ||
                    (url.isHttps && !next.isHttps)) {
                    throw SourceFailure("不跟随跨域或不安全书源重定向", "unsupported", trackHealth = false)
                }
                if (response.code in setOf(301, 302, 303)) post = false
                url = next
            } else {
                if (response.code !in 200..299) {
                    val hard = response.code in setOf(401, 403, 429)
                    throw SourceFailure("HTTP ${response.code}", if (hard) "blocked" else "error", hard)
                }
                val text = decode(response, spec.charset)
                if (looksLikeAccessChallenge(text)) {
                    throw SourceFailure("书源需要人工验证", "blocked", hardBlock = true)
                }
                return Fetched(text, url.toString())
            }
        }
        throw SourceFailure("书源重定向次数过多")
    }

    private fun publicUrl(value: String): HttpUrl = value.toHttpUrlOrNull()
        ?.takeIf { isValidBookSearchLink(value) }
        ?: throw SourceFailure("不支持非公网书源地址", "unsupported", trackHealth = false)

    private suspend fun execute(request: Request): WireResponse = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { reply ->
                    if (!continuation.isActive) return
                    continuation.resumeWith(runCatching {
                        val body = reply.body
                        val charset = body?.contentType()?.charset()
                        val bytes = if (reply.isSuccessful && body != null) {
                            if (body.contentLength() > MAX_BODY_BYTES || body.source().request(MAX_BODY_BYTES + 1)) {
                                throw SourceFailure("书源响应过大", "unsupported", trackHealth = false)
                            }
                            body.source().readByteArray()
                        } else ByteArray(0)
                        WireResponse(reply.code, reply.header("Location"), bytes, charset)
                    })
                }
            }
        })
    }

    private fun decode(response: WireResponse, fallback: String): String {
        val prefix = response.bytes.copyOfRange(0, minOf(response.bytes.size, 2048)).toString(Charsets.ISO_8859_1)
        val declared = response.charset?.name() ?: CHARSET.find(prefix)?.groupValues?.get(1) ?: fallback
        val charset = runCatching {
            if (declared.lowercase(Locale.ROOT) in setOf("gbk", "gb2312")) Charset.forName("GB18030")
            else Charset.forName(declared)
        }.getOrDefault(Charsets.UTF_8)
        return response.bytes.toString(charset)
    }

    private fun looksLikeAccessChallenge(body: String): Boolean {
        val beginning = body.take(12_000).lowercase(Locale.ROOT)
        if (beginning.trimStart().startsWith("{") || beginning.trimStart().startsWith("[")) return false
        return CHALLENGE_MARKERS.any { it in beginning }
    }

    companion object {
        private const val MAX_BODY_BYTES = 2_000_000L
        private val SAFE_HEADERS = setOf("accept", "accept-language", "user-agent")
        private val CHARSET = Regex("charset\\s*=\\s*[\"']?([a-zA-Z0-9_\\-]+)", RegexOption.IGNORE_CASE)
        private val CHALLENGE_MARKERS = listOf(
            "cf-turnstile", "challenge-platform", "just a moment...", "checking your browser",
            "g-recaptcha", "h-captcha", "请完成安全验证", "人机验证", "滑动验证", "拖动滑块"
        )
    }
}

internal fun isValidBookSearchLink(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
    val host = url.host.trimEnd('.').lowercase(Locale.ROOT)
    // Reject literal addresses, local names and internal DNS suffixes before any network request.
    return host.contains('.') && host.any(Char::isLetter) && !host.contains(':') &&
        host != "localhost" && listOf(".localhost", ".local", ".internal", ".lan", ".home.arpa").none(host::endsWith)
}

private fun isPublicBookSourceAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address
    val first = bytes[0].toInt() and 255
    val second = bytes[1].toInt() and 255
    return when (bytes.size) {
        4 -> first != 0 && first < 224 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19)
        16 -> first and 0xe0 == 0x20 // public global-unicast IPv6 only
        else -> false
    }
}
