package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.BuildConfig
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.ReadingStatsEntity
import com.example.data.local.TotalStatsSummary
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.ClientDownloadTaskDto
import com.example.data.network.DeviceNotApprovedException
import com.example.data.network.DeviceRequestResponse
import com.example.data.network.DeviceStatusResponse
import com.example.data.network.McpApiClient
import com.example.data.network.McpHealthResponse
import com.example.data.network.SyncResultResponse
import com.example.data.network.toSyncDto
import com.example.data.parser.BookImportMetadata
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

data class SyncOutcome(
    val response: SyncResultResponse,
    val addedTitles: List<String>,
    val removedCount: Int,
    val pendingTasks: List<ClientDownloadTaskDto>
)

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
        if (bookIds.isEmpty()) return
        database.bookDao().deleteBooksByIds(bookIds)
        backgroundScope.launch {
            val prefs = preferences.preferencesFlow.first()
            if (prefs.isCloudApproved) {
                for (id in bookIds) {
                    mcpClient.deleteRemoteBook(prefs.mcpServerUrl, prefs.deviceId, prefs.deviceToken, id)
                }
            }
        }
    }

    suspend fun getBookById(bookId: String): BookEntity? = database.bookDao().getBookById(bookId)

    suspend fun getChapterSummariesOnce(bookId: String): List<ChapterEntity> =
        database.chapterDao().getChapterSummariesOnce(bookId)

    private suspend fun <T> handleAuthFailure(result: Result<T>): Result<T> {
        val err = result.exceptionOrNull()
        if (err is DeviceNotApprovedException) {
            preferences.saveDeviceRevoked(err.deviceStatus)
        }
        return result
    }

    suspend fun loadChapterContent(bookId: String, chapterIndex: Int): Result<ChapterEntity> =
        withContext(Dispatchers.IO) {
            val res = runCatching {
                val book = database.bookDao().getBookById(bookId) ?: error("书籍不存在")
                var chapter = database.chapterDao().getChapter(bookId, chapterIndex)

                if (chapter == null && !book.isLocal) {
                    refreshRemoteToc(book)
                    chapter = database.chapterDao().getChapter(bookId, chapterIndex)
                }

                val target = chapter ?: error("未找到第 ${chapterIndex + 1} 章")
                if (!target.content.isNullOrBlank()) {
                    triggerSilentPreCache(book, chapterIndex)
                    return@runCatching target
                }

                val prefs = preferences.preferencesFlow.first()
                if (!prefs.isCloudApproved) {
                    error("当前处于仅本地模式（未获服务器审批），请先在「云端接入」申请并获管理员同意")
                }

                val remote = mcpClient.fetchRemoteChapterContent(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = book.id,
                    chapterIndex = chapterIndex
                ).getOrThrow()

                val fetchedText = remote.content
                val wordCount = fetchedText.count { !it.isWhitespace() }
                database.chapterDao().updateChapterContent(bookId, chapterIndex, fetchedText, wordCount)
                val updated = target.copy(content = fetchedText, wordCount = wordCount, isCached = true)
                triggerSilentPreCache(book, chapterIndex)
                updated
            }
            handleAuthFailure(res)
        }

    suspend fun downloadFullBookOffline(
        bookId: String,
        onProgress: (cached: Int, total: Int) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        val res = runCatching {
            val prefs = preferences.preferencesFlow.first()
            require(prefs.isCloudApproved) { "当前仅可使用本地功能，请先获服务器管理员审批后再使用云端离线下载" }
            val book = database.bookDao().getBookById(bookId) ?: error("书籍不存在")
            if (book.isLocal) return@runCatching book.totalChapters

            refreshRemoteToc(book)
            val total = database.chapterDao().getChapterSummariesOnce(bookId).size
            if (total == 0) error("服务端暂无该书章节")

            val batchSize = 50
            var offset = 0
            var downloaded = 0
            while (offset < total) {
                val batch = mcpClient.fetchRemoteChaptersBatch(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = bookId,
                    from = offset,
                    limit = batchSize
                ).getOrThrow()
                if (batch.isEmpty()) break

                val entities = batch.map { ch ->
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = ch.index,
                        title = ch.title,
                        remoteUrl = null,
                        content = ch.content,
                        wordCount = ch.wordCount.takeIf { it > 0 } ?: ch.content.count { !it.isWhitespace() },
                        isCached = true
                    )
                }
                database.chapterDao().insertChapters(entities)
                downloaded += entities.size
                offset += batch.size
                onProgress(downloaded.coerceAtMost(total), total)
            }
            downloaded
        }
        handleAuthFailure(res)
    }

    private fun triggerSilentPreCache(book: BookEntity, currentChapterIndex: Int) {
        if (book.isLocal) return
        backgroundScope.launch {
            val prefs = preferences.preferencesFlow.first()
            if (!prefs.isCloudApproved) return@launch
            val count = prefs.preCacheChapterCount.coerceIn(1, 20)
            for (offset in 1..count) {
                val nextIdx = currentChapterIndex + offset
                val ch = database.chapterDao().getChapter(book.id, nextIdx) ?: break
                if (ch.isCached && !ch.content.isNullOrBlank()) continue
                val res = mcpClient.fetchRemoteChapterContent(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = book.id,
                    chapterIndex = nextIdx
                )
                if (res.exceptionOrNull() is DeviceNotApprovedException) {
                    handleAuthFailure(res)
                    break
                }
                val content = res.getOrNull()?.content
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
            if (prefs.isCloudApproved) {
                mcpClient.pushProgressToMcp(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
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
        backgroundScope.launch {
            val prefs = preferences.preferencesFlow.first()
            if (prefs.isCloudApproved) {
                mcpClient.pushAiReviewToMcp(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = bookId,
                    tags = tags,
                    summary = summary,
                    warnings = warnings,
                    rating = rating
                )
            }
        }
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

    private suspend fun refreshRemoteToc(book: BookEntity) {
        val prefs = preferences.preferencesFlow.first()
        if (!prefs.isCloudApproved) return
        val res = mcpClient.fetchRemoteChapters(
            baseUrl = prefs.mcpServerUrl,
            deviceId = prefs.deviceId,
            deviceToken = prefs.deviceToken,
            bookId = book.id
        )
        handleAuthFailure(res)
        val summaries = res.getOrDefault(emptyList())
        if (summaries.isEmpty()) return

        val existingByIndex = database.chapterDao().getAllChaptersOnce(book.id).associateBy { it.chapterIndex }
        val merged = summaries.map { ch ->
            val old = existingByIndex[ch.index]
            if (old != null && old.isCached && !old.content.isNullOrBlank()) {
                old.copy(title = ch.title, wordCount = ch.wordCount.takeIf { it > 0 } ?: old.wordCount)
            } else {
                ChapterEntity(
                    bookId = book.id,
                    chapterIndex = ch.index,
                    title = ch.title,
                    remoteUrl = ch.url,
                    wordCount = ch.wordCount,
                    isCached = false
                )
            }
        }
        database.chapterDao().insertChapters(merged)
        database.bookDao().upsertBook(book.copy(totalChapters = summaries.size))
    }

    // ==================== Device Approval Pairing Flow ====================
    suspend fun requestCloudAccess(serverUrl: String, customDeviceName: String): Result<DeviceRequestResponse> {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val identity = preferences.ensureDeviceIdentity(customDeviceName)
        val res = mcpClient.requestDeviceAccess(
            baseUrl = cleanUrl,
            deviceId = identity.deviceId,
            deviceName = identity.deviceName,
            model = identity.model,
            appVersion = BuildConfig.VERSION_NAME,
            claimSecret = identity.claimSecret
        )
        res.onSuccess { resp ->
            if (resp.status == "approved") {
                // Already approved: fetch status to ensure we have token
                pollCloudApproval(cleanUrl)
            } else {
                preferences.saveDevicePending(cleanUrl, identity.deviceName, resp.pairingCode)
            }
        }
        return res
    }

    suspend fun pollCloudApproval(overrideUrl: String? = null): Result<DeviceStatusResponse> {
        val prefs = preferences.preferencesFlow.first()
        val url = (overrideUrl ?: prefs.mcpServerUrl).trim().trimEnd('/')
        if (url.isBlank() || prefs.deviceId.isBlank() || prefs.claimSecret.isBlank()) {
            return Result.failure(IllegalStateException("尚未提交接入申请"))
        }
        val res = mcpClient.checkDeviceStatus(url, prefs.deviceId, prefs.claimSecret)
        res.onSuccess { resp ->
            when (resp.status) {
                "approved" -> {
                    val token = resp.deviceToken?.takeIf { it.isNotBlank() } ?: prefs.deviceToken
                    if (token.isNotBlank()) {
                        preferences.saveDeviceApproved(url, token)
                    }
                }
                "rejected", "revoked" -> {
                    preferences.saveDeviceRevoked(resp.status)
                }
                "pending" -> {
                    if (resp.pairingCode.isNotBlank()) {
                        preferences.saveDevicePending(url, prefs.deviceName, resp.pairingCode)
                    }
                }
            }
        }
        return res
    }

    // ==================== Protected Cloud Operations ====================
    suspend fun testMcpConnection(): Result<McpHealthResponse> {
        val prefs = preferences.preferencesFlow.first()
        if (!prefs.isCloudApproved) {
            return Result.failure(DeviceNotApprovedException(prefs.deviceApprovalStatus, "当前设备尚未获服务器管理员同意，仅可使用本地功能"))
        }
        return handleAuthFailure(
            mcpClient.testConnection(prefs.mcpServerUrl, prefs.deviceId, prefs.deviceToken)
        )
    }

    suspend fun triggerMcpRescan(): Result<String> {
        val prefs = preferences.preferencesFlow.first()
        if (!prefs.isCloudApproved) {
            return Result.failure(DeviceNotApprovedException(prefs.deviceApprovalStatus, "当前仅可使用本地功能"))
        }
        return handleAuthFailure(
            mcpClient.triggerRescan(prefs.mcpServerUrl, prefs.deviceId, prefs.deviceToken)
        )
    }

    suspend fun fetchDownloadTasks(): Result<List<ClientDownloadTaskDto>> {
        val prefs = preferences.preferencesFlow.first()
        if (!prefs.isCloudApproved) {
            return Result.success(emptyList())
        }
        return handleAuthFailure(
            mcpClient.fetchDownloadTasks(prefs.mcpServerUrl, prefs.deviceId, prefs.deviceToken)
        )
    }

    suspend fun syncWithMcp(): Result<SyncOutcome> =
        withContext(Dispatchers.IO) {
            val prefs = preferences.preferencesFlow.first()
            if (!prefs.isCloudApproved) {
                return@withContext Result.failure(
                    DeviceNotApprovedException(prefs.deviceApprovalStatus, "设备尚未获管理员审批，当前仅可使用本地功能")
                )
            }
            val localBooks = database.bookDao().getAllBooksOnce()
            val res = handleAuthFailure(
                mcpClient.syncWithServer(prefs.mcpServerUrl, prefs.deviceId, prefs.deviceToken, localBooks)
            )
            res.map { payload ->
                val deletedSet = payload.deletedBookIds.toSet()
                val toDelete = localBooks.filter { it.id in deletedSet }.map { it.id }
                if (toDelete.isNotEmpty()) {
                    database.bookDao().deleteBooksByIds(toDelete)
                }

                val existingMap = localBooks.filterNot { it.id in deletedSet }.associateBy { it.id }
                val addedTitles = mutableListOf<String>()
                val booksNeedingTocRefresh = mutableListOf<BookEntity>()

                val toUpsert = payload.books.map { dto ->
                    val existing = existingMap[dto.id]
                    if (existing != null) {
                        val useRemoteProgress = dto.lastReadTime > existing.lastReadTime
                        val useRemoteAi = dto.aiUpdatedAt >= existing.aiUpdatedAt &&
                            (dto.aiTags.isNotEmpty() || dto.aiReviewSummary.isNotBlank() || dto.aiWarningNotes.isNotBlank())
                        val updatedEntity = existing.copy(
                            title = dto.title.ifBlank { existing.title },
                            author = dto.author.ifBlank { existing.author },
                            coverUrl = dto.coverUrl ?: existing.coverUrl,
                            description = dto.description.ifBlank { existing.description },
                            category = dto.category.ifBlank { existing.category },
                            totalWordCount = maxOf(dto.totalWordCount, existing.totalWordCount),
                            totalChapters = maxOf(dto.totalChapters, existing.totalChapters),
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
                        if (!updatedEntity.isLocal && dto.totalChapters > existing.totalChapters) {
                            booksNeedingTocRefresh.add(updatedEntity)
                        }
                        updatedEntity
                    } else {
                        addedTitles.add(dto.title)
                        val newEntity = BookEntity(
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
                        if (!newEntity.isLocal) {
                            booksNeedingTocRefresh.add(newEntity)
                        }
                        newEntity
                    }
                }

                if (toUpsert.isNotEmpty()) {
                    database.bookDao().upsertBooks(toUpsert)
                }

                for (b in booksNeedingTocRefresh) {
                    runCatching { refreshRemoteToc(b) }
                }

                preferences.updateLastMcpSyncTime(System.currentTimeMillis())
                SyncOutcome(
                    response = payload,
                    addedTitles = addedTitles,
                    removedCount = toDelete.size,
                    pendingTasks = payload.pendingTasks
                )
            }
        }

    suspend fun executeClientDownloadTask(
        task: ClientDownloadTaskDto,
        onProgress: (String) -> Unit
    ): Result<BookEntity> = withContext(Dispatchers.IO) {
        val prefs = preferences.preferencesFlow.first()
        if (!prefs.isCloudApproved) {
            return@withContext Result.failure(DeviceNotApprovedException(prefs.deviceApprovalStatus, "未获审批"))
        }
        val serverUrl = prefs.mcpServerUrl
        val deviceId = prefs.deviceId
        val deviceToken = prefs.deviceToken
        val label = task.title.ifBlank { task.url.substringAfterLast('/').take(24) }

        mcpClient.reportTaskStatus(serverUrl, deviceId, deviceToken, task.id, status = "downloading")
        onProgress("手机端正在下载《$label》…")

        val tempFile = File(context.cacheDir, "ai_task_${task.id}.download")
        try {
            val fileName = mcpClient.downloadTaskFile(task.url, task.headers, tempFile).getOrThrow()
            onProgress("正在解析《$label》章节…")

            val bookId = "ai_client_${task.id.removePrefix("task_")}"
            val metadata = BookImportMetadata(
                bookId = bookId,
                title = task.title.takeIf { it.isNotBlank() },
                author = task.author.takeIf { it.isNotBlank() },
                description = task.description.takeIf { it.isNotBlank() },
                category = task.category.takeIf { it.isNotBlank() } ?: "AI 下载",
                coverUrl = task.coverUrl,
                sourceType = BookSourceType.AI_URL.name,
                remoteBookUrl = task.url,
                aiTagsJson = mcpClient.gson.toJson(task.aiTags),
                aiReviewSummary = task.aiReviewSummary,
                aiWarningNotes = task.aiWarningNotes,
                aiRating = task.aiRating
            )

            val imported = importer.importDownloadedFile(
                file = tempFile,
                fileName = fileName,
                chapterRegexPattern = prefs.txtChapterRegex,
                metadata = metadata
            ) { p ->
                onProgress("《$label》${p.status}")
            }.getOrThrow()

            val allChapters = database.chapterDao().getAllChaptersOnce(imported.id)
            val totalChars = allChapters.sumOf { it.content?.length ?: 0 }
            val chaptersPayload = if (totalChars <= 12_000_000) {
                allChapters.map { ch ->
                    mapOf("title" to ch.title, "content" to ch.content.orEmpty())
                }
            } else {
                null
            }
            mcpClient.completeTask(
                baseUrl = serverUrl,
                deviceId = deviceId,
                deviceToken = deviceToken,
                taskId = task.id,
                book = imported.toSyncDto(mcpClient.gson),
                chapters = chaptersPayload
            )
            Result.success(imported)
        } catch (err: Throwable) {
            val msg = err.message ?: "手机端下载或解析失败"
            mcpClient.reportTaskStatus(serverUrl, deviceId, deviceToken, task.id, status = "failed", error = msg)
            Result.failure(err)
        } finally {
            tempFile.delete()
        }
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
