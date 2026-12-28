package com.example.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.Normalizer
import java.util.Locale

enum class BookSearchMode { TITLE, AUTHOR, TAGS }

data class BookSearchRequest(
    val query: String,
    val mode: BookSearchMode,
    val author: String = "",
    val tags: List<String> = emptyList(),
    val mediaType: String = "all",
    val status: String = "all",
    val sort: String = "hot",
    val page: Int = 1,
    val limit: Int = 20,
    val excludeTags: List<String> = emptyList(),
    val sourceName: String? = null
) {
    val effectiveAuthor: String get() = author.ifBlank { if (mode == BookSearchMode.AUTHOR) query else "" }
    val keyword: String get() = query.ifBlank { effectiveAuthor }
}

data class BookProviderResult(
    val items: List<DiscoveredBookItem> = emptyList(),
    val diagnostics: List<SourceSearchDiagnostic> = emptyList(),
    val matchedPlatformTags: List<String> = emptyList()
)

fun interface BookSearchProvider {
    suspend fun search(request: BookSearchRequest): BookProviderResult

    suspend fun searchProgressively(
        request: BookSearchRequest,
        onPartial: (BookProviderResult) -> Unit
    ): BookProviderResult = search(request)
}

data class BookSourceOption(
    val platform: String,
    val url: String,
    val sourceUrl: String = "",
    val edition: String = "",
    val status: String = "",
    val lastChapter: String = "",
    val fanqieBookId: String = "",
    val crawlHint: String = "",
    val imported: Boolean = false
) {
    fun toMap(): Map<String, Any> = linkedMapOf(
        "platform" to platform,
        "url" to url,
        "sourceUrl" to sourceUrl,
        "edition" to edition,
        "status" to status,
        "lastChapter" to lastChapter,
        "fanqieBookId" to fanqieBookId,
        "crawlHint" to crawlHint,
        "imported" to imported
    )
}

internal data class BookProviderTask(
    val label: String,
    val provider: BookSearchProvider
)

private data class ProviderUpdate(
    val index: Int,
    val result: BookProviderResult,
    val finished: Boolean
)

internal suspend fun collectBookProviders(
    request: BookSearchRequest,
    tasks: List<BookProviderTask>,
    timeoutMs: Long,
    onPartial: ((BookProviderResult) -> Unit)? = null
): BookProviderResult = coroutineScope {
    val completed = Channel<ProviderUpdate>(Channel.UNLIMITED)
    val outcomes = arrayOfNulls<BookProviderResult>(tasks.size)
    fun snapshot(): BookProviderResult {
        val results = outcomes.filterNotNull()
        return BookProviderResult(
            items = results.flatMap { it.items },
            diagnostics = results.flatMap { it.diagnostics },
            matchedPlatformTags = results.flatMap { it.matchedPlatformTags }.distinct()
        )
    }
    tasks.forEachIndexed { index, task ->
        launch(Dispatchers.IO) {
            val start = System.nanoTime()
            fun elapsed() = (System.nanoTime() - start) / 1_000_000
            val outcome = try {
                val result = withTimeoutOrNull(timeoutMs) {
                    if (onPartial == null) task.provider.search(request)
                    else task.provider.searchProgressively(request) { partial ->
                        completed.trySend(ProviderUpdate(index, partial, finished = false))
                    }
                }
                when {
                    result == null -> BookProviderResult(diagnostics = listOf(
                        SourceSearchDiagnostic(task.label, "timeout", 0, elapsed(), "书源请求超时")
                    ))
                    result.diagnostics.isEmpty() -> result.copy(diagnostics = listOf(
                        SourceSearchDiagnostic(task.label, if (result.items.isEmpty()) "empty" else "ok", result.items.size, elapsed())
                    ))
                    else -> result
                }
            } catch (ce: CancellationException) {
                completed.cancel(ce)
                throw ce
            } catch (e: Exception) {
                // Keep credentials, headers, and raw response bodies out of diagnostics.
                BookProviderResult(diagnostics = listOf(
                    SourceSearchDiagnostic(task.label, "error", 0, elapsed(), e.javaClass.simpleName)
                ))
            }
            completed.send(ProviderUpdate(index, outcome, finished = true))
        }
    }
    var remaining = tasks.size
    while (remaining > 0) {
        val update = completed.receive()
        val previous = outcomes[update.index]
        outcomes[update.index] = if (update.finished && update.result.items.isEmpty() &&
            previous != null && update.result.diagnostics.any { it.status == "timeout" || it.status == "error" }) {
            // An overall provider timeout does not discard responses it had already delivered.
            previous.copy(diagnostics = previous.diagnostics + update.result.diagnostics)
        } else update.result
        if (update.finished) remaining--
        if (remaining > 0) onPartial?.invoke(snapshot())
    }
    snapshot()
}

private val unknownAuthors = setOf("", "佚名", "未知", "未知作者", "匿名", "书籍", "小说", "漫画", "轻小说", "mangadex", "unknown", "anonymous")
private val bookPunctuation = Regex("[\\s\\p{Z}·・《》〈〉【】“”\"‘’']+")

internal fun normalizeBookName(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .replace(bookPunctuation, "")

private fun authorKey(author: String): String =
    normalizeBookName(author.replace(Regex("^\\s*作者\\s*[：:]\\s*"), ""))
        .takeUnless { it in unknownAuthors }.orEmpty()

internal fun splitBookSearchTags(query: String): List<String> =
    query.split(Regex("[\\s,，、/]+")).map(String::trim).filter(String::isNotEmpty).distinct()

private fun canonicalSourceUrl(value: String): String? = value.toHttpUrlOrNull()
    ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    ?.toString() // A hash-router fragment may identify a different book or edition.

private fun sourceIdentity(option: BookSourceOption): String =
    canonicalSourceUrl(option.url) ?: "${option.platform}|${option.sourceUrl}|${option.url}|${option.fanqieBookId}"

private fun mediaKey(mediaType: String): String = if (mediaType == "ebook") "novel" else mediaType

private fun relevance(item: DiscoveredBookItem, request: BookSearchRequest): Int {
    if (request.mode == BookSearchMode.TAGS) return item.matchScore
    fun score(name: String, query: String): Int = when {
        name.isEmpty() || query.isEmpty() -> 0
        name == query -> 100
        name.startsWith(query) -> 80
        query in name -> 65
        else -> 0
    }
    val titleQuery = normalizeBookName(request.query).takeIf { request.mode == BookSearchMode.TITLE }.orEmpty()
    val authorQuery = authorKey(request.effectiveAuthor)
    val titleScore = if (titleQuery.isEmpty()) 100 else score(normalizeBookName(item.title), titleQuery)
    val authorScore = if (authorQuery.isEmpty()) 100 else
        (listOf(authorKey(item.author)) + item.author.split(Regex("[、;/；]")).map(::authorKey))
            .maxOf { score(it, authorQuery) }
    return if (titleScore == 0 || authorScore == 0) 0 else titleScore + authorScore
}

private fun metadataScore(item: DiscoveredBookItem): Int =
    (if (authorKey(item.author).isNotBlank()) 8 else 0) +
        (if (item.summary.isNotBlank()) 4 else 0) +
        (if (item.coverUrl.isNotBlank()) 2 else 0) +
        (if (item.lastChapter.isNotBlank() || item.wordCountText.isNotBlank()) 3 else 0) +
        (if (item.fanqieBookId.isNotBlank()) 2 else 0)

internal fun bookResultKey(item: DiscoveredBookItem): String? {
    val author = authorKey(item.author)
    val edition = listOf(item.edition, item.language, item.translator, item.volume).map(::normalizeBookName)
    val title = normalizeBookName(item.title)
    val stableBookId = item.fanqieBookId.takeIf { id ->
        item.platform == "番茄小说" && id.matches(Regex("[0-9]{10,25}"))
    }
    val url = canonicalSourceUrl(item.url)
    val identity = when {
        author.isNotBlank() -> listOf("work", mediaKey(item.mediaType), title, author)
        stableBookId != null -> listOf("unknown-fanqie", stableBookId)
        url != null -> listOf("unknown-url", url)
        else -> return null
    }
    return (identity + edition).joinToString("") { "${it.length}:$it" }
}

internal fun keepBookResultOrder(
    previous: List<DiscoveredBookItem>,
    next: List<DiscoveredBookItem>
): List<DiscoveredBookItem> {
    val previousPositions = previous.mapIndexedNotNull { index, item ->
        bookResultKey(item)?.let { it to index }
    }.toMap()
    return next.sortedBy { previousPositions[bookResultKey(it)] ?: Int.MAX_VALUE }
}

internal fun aggregateBookResults(
    items: List<DiscoveredBookItem>,
    request: BookSearchRequest
): List<DiscoveredBookItem> {
    val ordering = compareByDescending<DiscoveredBookItem> { relevance(it, request) }
        .thenByDescending { it.sourceReliability }
        .thenByDescending(::metadataScore)
    val sorted = items.asSequence().filter {
        it.title.isNotBlank() && (request.mode == BookSearchMode.TAGS || relevance(it, request) > 0)
    }.sortedWith(ordering).toList()

    val groups = linkedMapOf<String, MutableList<DiscoveredBookItem>>()
    for ((index, item) in sorted.withIndex()) {
        groups.getOrPut(bookResultKey(item) ?: "unknown-row:$index") { mutableListOf() }.add(item)
    }
    return groups.values.asSequence().take(request.limit.coerceAtLeast(0)).map { group ->
        val best = group.first()
        val allSources = group.flatMap { item -> (if (item.url.isNotBlank()) listOf(item.toSourceOption()) else emptyList()) + item.alternateSources }
            .distinctBy(::sourceIdentity)
        best.copy(alternateSources = allSources.filterNot { sourceIdentity(it) == sourceIdentity(best.toSourceOption()) })
    }.toList()
}

/** Draft only: tapping a source does not submit a request or download any content. */
internal fun buildBookSourceAgentDraft(book: DiscoveredBookItem, source: BookSourceOption): String? {
    if (!isValidBookSearchLink(source.url)) return null
    fun line(value: String, max: Int = 160) = value.replace(Regex("[\\r\\n\\p{Cntrl}]+"), " ").trim().take(max)
    return buildString {
        appendLine("请核对这本书与我选的来源，只看公开书目信息，不下载正文。")
        appendLine("书名：${line(book.title)}")
        if (book.author.isNotBlank()) appendLine("作者：${line(book.author)}")
        appendLine("来源：${line(source.platform)}")
        appendLine("链接：${line(source.url, 2048)}")
        source.fanqieBookId.takeIf { it.matches(Regex("[0-9]{10,25}")) }
            ?.let { appendLine("书籍 ID：$it") }
        val edition = source.edition.ifBlank { book.edition }
        if (edition.isNotBlank()) appendLine("版本：${line(edition)}")
        if (book.language.isNotBlank()) appendLine("语言：${line(book.language)}")
        if (book.translator.isNotBlank()) appendLine("译者：${line(book.translator)}")
        if (book.volume.isNotBlank()) appendLine("卷册：${line(book.volume)}")
        if (isValidBookSearchLink(source.sourceUrl)) appendLine("书源地址：${line(source.sourceUrl, 2048)}")
    }.trimEnd()
}
