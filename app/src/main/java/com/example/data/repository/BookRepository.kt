package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceEntity
import com.example.data.local.BookSourceType
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.ReadingStatsEntity
import com.example.data.local.TotalStatsSummary
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.DiscoverBookItem
import com.example.data.network.McpApiClient
import com.example.data.network.McpHealthResponse
import com.example.data.network.SyncResultResponse
import com.example.data.network.parseBookSourcesJson
import com.example.data.parser.BookImporter
import com.example.data.parser.ImportProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class BookRepository(
    private val context: Context,
    val database: AppDatabase,
    val preferences: UserPreferencesRepository,
    val mcpClient: McpApiClient
) {
    private val importer = BookImporter(context, database)
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun observeBooks(): Flow<List<BookEntity>> = database.bookDao().observeAllBooks()

    fun observeBook(bookId: String): Flow<BookEntity?> = database.bookDao().observeBook(bookId)

    fun observeBookCount(): Flow<Int> = database.bookDao().observeBookCount()

    fun observeChapterSummaries(bookId: String): Flow<List<ChapterEntity>> =
        database.chapterDao().observeChapterSummaries(bookId)

    fun observeBookmarks(bookId: String): Flow<List<BookmarkEntity>> =
        database.bookmarkDao().observeBookmarksForBook(bookId)

    fun observeBookSources(): Flow<List<BookSourceEntity>> =
        database.bookSourceDao().observeAllSources()

    fun observeTotalStats(): Flow<TotalStatsSummary> =
        database.readingStatsDao().observeTotalStats()

    suspend fun importLocalBooks(
        uris: List<Uri>,
        onProgress: (ImportProgress) -> Unit
    ): List<Result<BookEntity>> {
        val prefs = preferences.preferencesFlow.first()
        return uris.map { uri ->
            importer.importUri(uri, prefs.txtChapterRegex, onProgress)
        }
    }

    suspend fun deleteBooks(bookIds: List<String>) {
        database.bookDao().deleteBooksByIds(bookIds)
    }

    suspend fun getBookById(bookId: String): BookEntity? = database.bookDao().getBookById(bookId)

    suspend fun getChapterSummariesOnce(bookId: String): List<ChapterEntity> =
        database.chapterDao().getChapterSummariesOnce(bookId)

    suspend fun loadChapterContent(bookId: String, chapterIndex: Int): Result<ChapterEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val book = database.bookDao().getBookById(bookId) ?: error("书籍不存在")
                var chapter = database.chapterDao().getChapter(bookId, chapterIndex)

                // If remote book has no chapters synced locally yet, fetch TOC first
                if (chapter == null && !book.isLocal) {
                    refreshRemoteToc(book)
                    chapter = database.chapterDao().getChapter(bookId, chapterIndex)
                }

                val target = chapter ?: error("未找到第 ${chapterIndex + 1} 章")
                if (!target.content.isNullOrBlank()) {
                    triggerSilentPreCache(book, chapterIndex)
                    return@runCatching target
                }

                // Fetch from MCP server or local CSS source
                val prefs = preferences.preferencesFlow.first()
                val fetchedText: String = when {
                    prefs.mcpServerUrl.isNotBlank() -> {
                        val remote = mcpClient.fetchRemoteChapterContent(
                            baseUrl = prefs.mcpServerUrl,
                            token = prefs.mcpAuthToken,
                            bookId = book.id,
                            chapterIndex = chapterIndex,
                            sourceId = book.sourceId,
                            chapterUrl = target.remoteUrl
                        ).getOrThrow()
                        remote.content
                    }
                    !book.sourceId.isNullOrBlank() && !target.remoteUrl.isNullOrBlank() -> {
                        val source = database.bookSourceDao().getAllSourcesOnce()
                            .firstOrNull { it.id == book.sourceId }
                            ?: error("找不到对应书源，请先连接 MCP 服务端或检查书源配置")
                        mcpClient.fetchLocalCssChapterContent(source, target.remoteUrl)
                            ?: error("书源正文规则未能匹配到正文内容")
                    }
                    else -> error("章节尚未缓存，请检查网络连接或 MCP 服务端地址")
                }

                val wordCount = fetchedText.count { !it.isWhitespace() }
                database.chapterDao().updateChapterContent(bookId, chapterIndex, fetchedText, wordCount)
                val updated = target.copy(content = fetchedText, wordCount = wordCount, isCached = true)
                triggerSilentPreCache(book, chapterIndex)
                updated
            }
        }

    private fun triggerSilentPreCache(book: BookEntity, currentChapterIndex: Int) {
        if (book.isLocal) return
        backgroundScope.launch {
            val prefs = preferences.preferencesFlow.first()
            val count = prefs.preCacheChapterCount.coerceIn(1, 20)
            for (offset in 1..count) {
                val nextIdx = currentChapterIndex + offset
                val ch = database.chapterDao().getChapter(book.id, nextIdx) ?: break
                if (ch.isCached && !ch.content.isNullOrBlank()) continue
                runCatching {
                    val content = when {
                        prefs.mcpServerUrl.isNotBlank() -> {
                            mcpClient.fetchRemoteChapterContent(
                                baseUrl = prefs.mcpServerUrl,
                                token = prefs.mcpAuthToken,
                                bookId = book.id,
                                chapterIndex = nextIdx,
                                sourceId = book.sourceId,
                                chapterUrl = ch.remoteUrl
                            ).getOrNull()?.content
                        }
                        !book.sourceId.isNullOrBlank() && !ch.remoteUrl.isNullOrBlank() -> {
                            val src = database.bookSourceDao().getAllSourcesOnce()
                                .firstOrNull { it.id == book.sourceId }
                            if (src != null) mcpClient.fetchLocalCssChapterContent(src, ch.remoteUrl) else null
                        }
                        else -> null
                    }
                    if (!content.isNullOrBlank()) {
                        database.chapterDao().updateChapterContent(
                            bookId = book.id,
                            chapterIndex = nextIdx,
                            content = content,
                            wordCount = content.count { !it.isWhitespace() }
                        )
                    }
                }
            }
        }
    }

    suspend fun saveProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int = 0
    ) {
        database.bookDao().updateProgress(
            bookId = bookId,
            chapterIndex = chapterIndex,
            paragraphIndex = paragraphIndex,
            scrollOffset = scrollOffset,
            timestamp = System.currentTimeMillis()
        )
        backgroundScope.launch {
            val prefs = preferences.preferencesFlow.first()
            if (prefs.mcpServerUrl.isNotBlank()) {
                mcpClient.pushProgressToMcp(
                    baseUrl = prefs.mcpServerUrl,
                    token = prefs.mcpAuthToken,
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    paragraphIndex = paragraphIndex,
                    scrollOffset = scrollOffset
                )
            }
        }
    }

    suspend fun addBookmark(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        paragraphIndex: Int,
        excerpt: String
    ) {
        database.bookmarkDao().insertBookmark(
            BookmarkEntity(
                bookId = bookId,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                paragraphIndex = paragraphIndex,
                excerpt = excerpt.take(120)
            )
        )
    }

    suspend fun deleteBookmark(id: Long) {
        database.bookmarkDao().deleteBookmarkById(id)
    }

    suspend fun updateBookAiReview(
        bookId: String,
        tags: List<String>,
        summary: String,
        warnings: String,
        rating: Float
    ) {
        database.bookDao().updateAiReview(
            bookId = bookId,
            tagsJson = mcpClient.gson.toJson(tags),
            summary = summary,
            warnings = warnings,
            rating = rating
        )
    }

    suspend fun recordDurationSeconds(readingDelta: Long = 0L, listeningDelta: Long = 0L) {
        if (readingDelta <= 0L && listeningDelta <= 0L) return
        val key = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val current = database.readingStatsDao().getStatsForDate(key) ?: ReadingStatsEntity(dateKey = key)
        database.readingStatsDao().upsertStats(
            current.copy(
                readingSeconds = current.readingSeconds + readingDelta,
                listeningSeconds = current.listeningSeconds + listeningDelta
            )
        )
    }

    // Discover & Online Sources
    suspend fun discoverOrSearch(
        query: String,
        minWords: Long,
        tag: String
    ): Result<List<DiscoverBookItem>> {
        val prefs = preferences.preferencesFlow.first()
        if (prefs.mcpServerUrl.isNotBlank()) {
            val remote = mcpClient.fetchDiscoverBooks(
                baseUrl = prefs.mcpServerUrl,
                token = prefs.mcpAuthToken,
                query = query,
                minWords = minWords,
                tag = tag
            )
            if (remote.isSuccess) return remote
        }

        // Fallback: search locally enabled CSS sources if keyword provided
        if (query.isNotBlank()) {
            val enabledSources = database.bookSourceDao().getEnabledSourcesOnce()
            if (enabledSources.isNotEmpty()) {
                val results = mutableListOf<DiscoverBookItem>()
                for (src in enabledSources) {
                    results.addAll(mcpClient.searchLocalCssSource(src, query))
                }
                val filtered = results.filter { item ->
                    item.wordCount >= minWords &&
                        (tag.isBlank() || item.category.contains(tag, true) || item.aiTags.any { it.contains(tag, true) })
                }
                return Result.success(filtered)
            }
        }
        return Result.failure(IllegalStateException("尚未连接 MCP 混合书源服务端，请先前往「MCP 互联」配置地址与 Token"))
    }

    suspend fun addDiscoverBookToShelf(item: DiscoverBookItem): Result<BookEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val existing = database.bookDao().getBookById(item.id)
                val entity = existing?.copy(
                    lastReadTime = System.currentTimeMillis()
                ) ?: BookEntity(
                    id = item.id,
                    title = item.title,
                    author = item.author,
                    coverUrl = item.coverUrl,
                    coverColorSeed = abs(item.title.hashCode()),
                    description = item.description,
                    sourceType = item.sourceType,
                    sourceId = item.sourceId,
                    remoteBookUrl = item.remoteBookUrl,
                    totalWordCount = item.wordCount,
                    aiTagsJson = mcpClient.gson.toJson(item.aiTags),
                    aiReviewSummary = item.aiReviewSummary,
                    aiWarningNotes = item.aiWarningNotes,
                    aiRating = item.aiRating,
                    category = item.category
                )
                database.bookDao().upsertBook(entity)
                refreshRemoteToc(entity)
                database.bookDao().getBookById(entity.id) ?: entity
            }
        }

    private suspend fun refreshRemoteToc(book: BookEntity) {
        val prefs = preferences.preferencesFlow.first()
        val summaries = when {
            prefs.mcpServerUrl.isNotBlank() -> {
                mcpClient.fetchRemoteChapters(
                    baseUrl = prefs.mcpServerUrl,
                    token = prefs.mcpAuthToken,
                    bookId = book.id,
                    sourceId = book.sourceId,
                    bookUrl = book.remoteBookUrl
                ).getOrDefault(emptyList())
            }
            !book.sourceId.isNullOrBlank() && !book.remoteBookUrl.isNullOrBlank() -> {
                val src = database.bookSourceDao().getAllSourcesOnce()
                    .firstOrNull { it.id == book.sourceId }
                if (src != null) mcpClient.fetchLocalCssChapters(src, book.remoteBookUrl) else emptyList()
            }
            else -> emptyList()
        }
        if (summaries.isNotEmpty()) {
            database.chapterDao().insertChapters(
                summaries.map { ch ->
                    ChapterEntity(
                        bookId = book.id,
                        chapterIndex = ch.index,
                        title = ch.title,
                        remoteUrl = ch.url,
                        wordCount = ch.wordCount,
                        isCached = false
                    )
                }
            )
            database.bookDao().upsertBook(book.copy(totalChapters = summaries.size))
        }
    }

    // Book Source CRUD + JSON Import/Export
    suspend fun upsertBookSource(source: BookSourceEntity) {
        database.bookSourceDao().upsertSource(source)
    }

    suspend fun toggleBookSource(id: String, enabled: Boolean) {
        database.bookSourceDao().setEnabled(id, enabled)
    }

    suspend fun deleteBookSource(id: String) {
        database.bookSourceDao().deleteSourceById(id)
    }

    suspend fun importBookSourcesFromJson(json: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = parseBookSourcesJson(json, mcpClient.gson)
            require(parsed.isNotEmpty()) { "未解析到有效书源，请检查 JSON 格式（需包含 name/baseUrl 或 bookSourceName/bookSourceUrl）" }
            database.bookSourceDao().upsertSources(parsed)
            parsed.size
        }
    }

    suspend fun exportBookSourcesToJson(): String = withContext(Dispatchers.IO) {
        val sources = database.bookSourceDao().getAllSourcesOnce()
        mcpClient.gson.toJson(sources)
    }

    // MCP operations
    suspend fun testMcpConnection(url: String, token: String): Result<McpHealthResponse> =
        mcpClient.testConnection(url, token)

    suspend fun triggerMcpRescan(url: String, token: String): Result<String> =
        mcpClient.triggerRescan(url, token)

    suspend fun syncWithMcp(url: String, token: String): Result<SyncResultResponse> =
        withContext(Dispatchers.IO) {
            val localBooks = database.bookDao().getAllBooksOnce()
            val localSources = database.bookSourceDao().getAllSourcesOnce()
            val res = mcpClient.syncWithServer(url, token, localBooks, localSources)
            res.onSuccess { payload ->
                // Merge returned books (especially AI tags/reviews, progress, and remote library books)
                val existingMap = localBooks.associateBy { it.id }
                val toUpsert = payload.books.map { dto ->
                    val existing = existingMap[dto.id]
                    if (existing != null) {
                        val useRemoteProgress = dto.lastReadTime > existing.lastReadTime
                        val useRemoteAi = dto.aiUpdatedAt >= existing.aiUpdatedAt &&
                            (dto.aiTags.isNotEmpty() || dto.aiReviewSummary.isNotBlank() || dto.aiWarningNotes.isNotBlank())
                        existing.copy(
                            currentChapterIndex = if (useRemoteProgress) dto.currentChapterIndex else existing.currentChapterIndex,
                            currentParagraphIndex = if (useRemoteProgress) dto.currentParagraphIndex else existing.currentParagraphIndex,
                            scrollOffset = if (useRemoteProgress) dto.scrollOffset else existing.scrollOffset,
                            lastReadTime = maxOf(dto.lastReadTime, existing.lastReadTime),
                            aiTagsJson = if (useRemoteAi) mcpClient.gson.toJson(dto.aiTags) else existing.aiTagsJson,
                            aiReviewSummary = if (useRemoteAi) dto.aiReviewSummary else existing.aiReviewSummary,
                            aiWarningNotes = if (useRemoteAi) dto.aiWarningNotes else existing.aiWarningNotes,
                            aiRating = if (useRemoteAi && dto.aiRating > 0f) dto.aiRating else existing.aiRating,
                            aiUpdatedAt = maxOf(dto.aiUpdatedAt, existing.aiUpdatedAt)
                        )
                    } else {
                        BookEntity(
                            id = dto.id,
                            title = dto.title,
                            author = dto.author,
                            coverUrl = dto.coverUrl,
                            coverColorSeed = abs(dto.title.hashCode()),
                            description = dto.description,
                            sourceType = dto.sourceType,
                            sourceId = dto.sourceId,
                            remoteBookUrl = dto.remoteBookUrl,
                            totalWordCount = dto.totalWordCount,
                            totalChapters = dto.totalChapters,
                            currentChapterIndex = dto.currentChapterIndex,
                            currentParagraphIndex = dto.currentParagraphIndex,
                            scrollOffset = dto.scrollOffset,
                            lastReadTime = dto.lastReadTime,
                            aiTagsJson = mcpClient.gson.toJson(dto.aiTags),
                            aiReviewSummary = dto.aiReviewSummary,
                            aiWarningNotes = dto.aiWarningNotes,
                            aiRating = dto.aiRating,
                            aiUpdatedAt = dto.aiUpdatedAt,
                            category = dto.category
                        )
                    }
                }
                if (toUpsert.isNotEmpty()) {
                    database.bookDao().upsertBooks(toUpsert)
                }
                if (payload.sources.isNotEmpty()) {
                    database.bookSourceDao().upsertSources(payload.sources)
                }
                preferences.updateLastMcpSyncTime(System.currentTimeMillis())
            }
            res
        }

    // Cache Management
    suspend fun calculateCacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        val ttsCacheDir = File(context.cacheDir, "tts_audio")
        val audioBytes = ttsCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val chapterBytes = database.chapterDao().getRemoteCacheBytes()
        audioBytes + chapterBytes
    }

    suspend fun clearLocalCaches() = withContext(Dispatchers.IO) {
        File(context.cacheDir, "tts_audio").deleteRecursively()
        database.chapterDao().clearRemoteChapterCaches()
    }
}
