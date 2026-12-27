package com.example.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.data.local.ActivitySessionType
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookGroupEntity
import com.example.data.local.BookSourceType
import com.example.data.local.BookmarkEntity
import com.example.data.local.BuiltinGuideSeeder
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ChapterEntity
import com.example.data.local.CloudTtsModels
import com.example.data.local.ReadingActivitySessionEntity
import com.example.data.local.ReadingStatsEntity
import com.example.data.local.TotalStatsSummary
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.ChapterAudioCueDto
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
import com.example.data.parser.TextSegmenter
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class SyncOutcome(
    val response: SyncResultResponse,
    val addedTitles: List<String>,
    val removedCount: Int,
    val pendingTasks: List<ClientDownloadTaskDto>
)

data class ResolvedChapterAudio(
    val audioFile: File,
    val durationMs: Long,
    val voiceLabel: String,
    val ttsModel: String = CloudTtsModels.COSYVOICE2,
    val ttsModelLabel: String = "CosyVoice2-0.5B",
    val alignmentMode: String,
    val cues: List<ChapterAudioCueDto>
)

data class KeywordSearchMatch(
    val chapterIndex: Int,
    val chapterTitle: String,
    val paragraphIndex: Int,
    val occurrenceInParagraph: Int,
    val globalMatchIndex: Int,
    val snippet: String,
    val highlightStart: Int,
    val highlightEnd: Int,
    val chapterMatchCount: Int
)

data class BookKeywordSearchResult(
    val keyword: String,
    val totalOccurrences: Int,
    val matchedChaptersCount: Int,
    val scannedChaptersCount: Int,
    val totalChaptersCount: Int,
    val matches: List<KeywordSearchMatch>
)

class BookRepository(
    private val context: Context,
    val database: AppDatabase,
    val preferences: UserPreferencesRepository,
    val mcpClient: McpApiClient
) {
    var onBookContentChangedListener: ((String) -> Unit)? = null

    private val importer = BookImporter(
        context = context,
        database = database,
        onBookContentCommitted = { bookId -> onBookContentChangedListener?.invoke(bookId) }
    )
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeAudioDownloads = ConcurrentHashMap<String, Deferred<ResolvedChapterAudio?>>()
    private val chapterAudioCacheDir: File by lazy {
        File(context.cacheDir, "chapter_audio").apply { mkdirs() }
    }

    fun observeBooks(): Flow<List<BookEntity>> = database.bookDao().observeAllBooks()

    fun observeBookGroups(): Flow<List<BookGroupEntity>> = database.bookGroupDao().observeAllGroups()

    fun observeBook(bookId: String): Flow<BookEntity?> = database.bookDao().observeBook(bookId)

    fun observeBookCount(): Flow<Int> = database.bookDao().observeBookCount()

    fun observeChapterSummaries(bookId: String): Flow<List<ChapterEntity>> =
        database.chapterDao().observeChapterSummaries(bookId)

    fun observeBookmarks(bookId: String): Flow<List<BookmarkEntity>> =
        database.bookmarkDao().observeBookmarksForBook(bookId)

    fun observeTotalStats(): Flow<TotalStatsSummary> =
        database.readingStatsDao().observeTotalStats()

    fun observeActivitySessionsForBook(bookId: String): Flow<List<ReadingActivitySessionEntity>> =
        database.readingActivityDao().observeSessionsForBook(bookId)

    fun observeAllActivitySessions(): Flow<List<ReadingActivitySessionEntity>> =
        database.readingActivityDao().observeAllSessions()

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

    suspend fun createBookGroup(
        rawName: String,
        initialBookIds: List<String> = emptyList()
    ): BookGroupEntity = withContext(Dispatchers.IO) {
        val cleanName = rawName.trim().take(24).ifBlank { "新建分组" }
        val now = System.currentTimeMillis()
        val group = BookGroupEntity(
            id = "grp_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}",
            name = cleanName,
            sortOrder = 0,
            createdAt = now,
            updatedAt = now
        )
        database.withTransaction {
            database.bookGroupDao().upsertGroup(group)
            val distinctIds = initialBookIds.filter { it.isNotBlank() }.distinct()
            if (distinctIds.isNotEmpty()) {
                database.bookDao().updateBooksGroup(distinctIds, group.id)
            }
        }
        group
    }

    suspend fun moveBooksToGroup(bookIds: List<String>, groupId: String?) = withContext(Dispatchers.IO) {
        val distinctIds = bookIds.filter { it.isNotBlank() }.distinct()
        if (distinctIds.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        database.withTransaction {
            if (groupId != null) {
                val target = database.bookGroupDao().getGroupById(groupId) ?: return@withTransaction
                database.bookDao().updateBooksGroup(distinctIds, target.id)
                database.bookGroupDao().touchGroup(target.id, now)
            } else {
                database.bookDao().updateBooksGroup(distinctIds, null)
            }
        }
    }

    suspend fun renameBookGroup(groupId: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        val cleanName = newName.trim().take(24)
        if (groupId.isBlank() || cleanName.isEmpty()) return@withContext false
        database.bookGroupDao().renameGroup(groupId, cleanName, System.currentTimeMillis())
        true
    }

    suspend fun dissolveBookGroup(groupId: String) = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext
        database.withTransaction {
            database.bookDao().clearGroupForBooks(groupId)
            database.bookGroupDao().deleteGroupById(groupId)
        }
    }

    suspend fun getBookById(bookId: String): BookEntity? = database.bookDao().getBookById(bookId)

    /** Pure local Room query (never triggers remote network or silent prefetch). */
    suspend fun getLocalChapterOnly(bookId: String, chapterIndex: Int): ChapterEntity? =
        database.chapterDao().getChapter(bookId, chapterIndex)

    suspend fun getChapterSummariesOnce(bookId: String): List<ChapterEntity> =
        database.chapterDao().getChapterSummariesOnce(bookId)

    suspend fun getBookChapters(bookId: String): List<ChapterEntity> =
        database.chapterDao().getChapterSummariesOnce(bookId)

    suspend fun ensureDefaultGuideBookSeeded() = withContext(Dispatchers.IO) {
        val prefs = preferences.preferencesFlow.first()
        if (prefs.hasSeededGuideBook) return@withContext
        val existing = database.bookDao().getBookById(BuiltinGuideSeeder.GUIDE_BOOK_ID)
        if (existing == null) {
            val (book, chapters) = BuiltinGuideSeeder.buildGuideBook()
            database.bookDao().upsertBook(book)
            database.chapterDao().deleteChaptersForBook(book.id)
            database.chapterDao().insertChapters(chapters)
        }
        preferences.markGuideBookSeeded()
    }

    suspend fun restoreDefaultGuideBook() = withContext(Dispatchers.IO) {
        val (book, chapters) = BuiltinGuideSeeder.buildGuideBook()
        database.bookDao().upsertBook(book)
        database.chapterDao().deleteChaptersForBook(book.id)
        database.chapterDao().insertChapters(chapters)
        preferences.markGuideBookSeeded()
    }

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
            val existingMap = database.chapterDao().getAllChaptersOnce(bookId)
                .associateBy { it.chapterIndex }
                .toMutableMap()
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
                    val old = existingMap[ch.index]
                    val sameContent = old != null &&
                        !old.content.isNullOrBlank() &&
                        ChapterContentFingerprint.compute(old.content) == ChapterContentFingerprint.compute(ch.content)
                    ChapterEntity(
                        id = old?.id ?: 0,
                        bookId = bookId,
                        chapterIndex = ch.index,
                        title = ch.title,
                        remoteUrl = old?.remoteUrl,
                        content = ch.content,
                        wordCount = ch.wordCount.takeIf { it > 0 } ?: ch.content.count { !it.isWhitespace() },
                        isCached = true,
                        hasCloudAudio = if (sameContent) old.hasCloudAudio else false,
                        audioDurationMs = if (sameContent) old.audioDurationMs else 0L,
                        audioVoiceLabel = if (sameContent) old.audioVoiceLabel else null,
                        audioTtsModel = if (sameContent) old.audioTtsModel else null,
                        audioTtsModelLabel = if (sameContent) old.audioTtsModelLabel else null,
                        audioLocalPath = if (sameContent) old.audioLocalPath else null,
                        audioAlignmentJson = if (sameContent) old.audioAlignmentJson else null,
                        audioAlignmentMode = if (sameContent) old.audioAlignmentMode else null,
                        lastAudioPositionMs = if (sameContent) old.lastAudioPositionMs else 0L,
                        lastAudioParagraphIndex = if (sameContent) old.lastAudioParagraphIndex else 0,
                        lastAudioUpdatedAt = if (sameContent) old.lastAudioUpdatedAt else 0L,
                        lastAudioSourceIdentity = if (sameContent) old.lastAudioSourceIdentity else null
                    )
                }
                database.chapterDao().insertChapters(entities)
                for (entity in entities) {
                    existingMap[entity.chapterIndex] = entity
                }
                downloaded += entities.size
                offset += batch.size
                onProgress(downloaded.coerceAtMost(total), total)
            }
            onBookContentChangedListener?.invoke(bookId)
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

    suspend fun saveChapterAudioProgress(
        bookId: String,
        chapterIndex: Int,
        positionMs: Long,
        paragraphIndex: Int,
        sourceIdentity: String? = null
    ) = withContext(Dispatchers.IO) {
        database.chapterDao().updateChapterAudioProgress(
            bookId = bookId,
            chapterIndex = chapterIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            paragraphIndex = paragraphIndex.coerceAtLeast(0),
            updatedAt = System.currentTimeMillis(),
            sourceIdentity = sourceIdentity
        )
    }

    suspend fun saveProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int = 0,
        pageIndex: Int = 0
    ) {
        database.bookDao().updateProgress(
            bookId = bookId,
            chapterIndex = chapterIndex,
            paragraphIndex = paragraphIndex,
            pageIndex = pageIndex,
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

    suspend fun startActivitySession(
        bookId: String,
        sessionType: ActivitySessionType,
        chapterIndex: Int,
        chapterTitle: String,
        startPage: Int,
        paragraphIndex: Int
    ): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        database.readingActivityDao().insertSession(
            ReadingActivitySessionEntity(
                bookId = bookId,
                sessionType = sessionType.name,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle.ifBlank { "第 ${chapterIndex + 1} 章" },
                startPage = startPage.coerceAtLeast(0),
                endPage = startPage.coerceAtLeast(0),
                paragraphIndex = paragraphIndex.coerceAtLeast(0),
                startedAt = now,
                endedAt = now,
                durationSeconds = 0L,
                exitedBook = false
            )
        )
    }

    suspend fun updateActivitySession(
        sessionId: Long,
        durationSeconds: Long,
        endPage: Int,
        paragraphIndex: Int,
        exitedBook: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (sessionId <= 0L) return@withContext
        database.readingActivityDao().updateSession(
            sessionId = sessionId,
            endedAt = System.currentTimeMillis(),
            durationSeconds = durationSeconds.coerceAtLeast(0L),
            endPage = endPage.coerceAtLeast(0),
            paragraphIndex = paragraphIndex.coerceAtLeast(0),
            exitedBook = exitedBook
        )
    }

    suspend fun searchBookKeyword(
        bookId: String,
        rawKeyword: String,
        syncUncachedRemote: Boolean = true,
        onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> }
    ): BookKeywordSearchResult = withContext(Dispatchers.IO) {
        val keyword = rawKeyword.trim()
        if (keyword.isEmpty()) {
            return@withContext BookKeywordSearchResult("", 0, 0, 0, 0, emptyList())
        }
        val book = database.bookDao().getBookById(bookId)
        val summaries = database.chapterDao().getChapterSummariesOnce(bookId)
        var totalChapters = maxOf(summaries.size, book?.totalChapters ?: 0)

        // If remote book has uncached chapters and cloud is approved, fetch missing chapters in fast batches so full-book search is complete
        if (syncUncachedRemote && book != null && !book.isLocal) {
            val prefs = preferences.preferencesFlow.first()
            val cachedCount = database.chapterDao().getCachedChapterCount(bookId)
            if (prefs.isCloudApproved && (totalChapters == 0 || cachedCount < totalChapters)) {
                runCatching {
                    if (summaries.isEmpty()) {
                        refreshRemoteToc(book)
                        totalChapters = maxOf(
                            database.chapterDao().getChapterSummariesOnce(bookId).size,
                            book.totalChapters
                        )
                    }
                    val allNow = database.chapterDao().getAllChaptersOnce(bookId)
                    val uncachedIndices = allNow.filter { !it.isCached || it.content.isNullOrBlank() }
                    if (uncachedIndices.isNotEmpty() && totalChapters > 0) {
                        val existingMap = allNow.associateBy { it.chapterIndex }.toMutableMap()
                        var offset = uncachedIndices.first().chapterIndex
                        val batchSize = 80
                        while (offset < totalChapters) {
                            onProgress(offset.coerceAtMost(totalChapters), totalChapters)
                            val batch = mcpClient.fetchRemoteChaptersBatch(
                                baseUrl = prefs.mcpServerUrl,
                                deviceId = prefs.deviceId,
                                deviceToken = prefs.deviceToken,
                                bookId = bookId,
                                from = offset,
                                limit = batchSize
                            ).getOrNull().orEmpty()
                            if (batch.isEmpty()) break
                            val entities = batch.map { ch ->
                                val old = existingMap[ch.index]
                                val sameContent = old != null &&
                                    !old.content.isNullOrBlank() &&
                                    ChapterContentFingerprint.compute(old.content) == ChapterContentFingerprint.compute(ch.content)
                                ChapterEntity(
                                    id = old?.id ?: 0,
                                    bookId = bookId,
                                    chapterIndex = ch.index,
                                    title = ch.title.ifBlank { old?.title ?: "第 ${ch.index + 1} 章" },
                                    remoteUrl = old?.remoteUrl,
                                    content = ch.content,
                                    wordCount = ch.wordCount.takeIf { it > 0 } ?: ch.content.count { !it.isWhitespace() },
                                    isCached = true,
                                    hasCloudAudio = if (sameContent) old.hasCloudAudio else false,
                                    audioDurationMs = if (sameContent) old.audioDurationMs else 0L,
                                    audioVoiceLabel = if (sameContent) old.audioVoiceLabel else null,
                                    audioTtsModel = if (sameContent) old.audioTtsModel else null,
                                    audioTtsModelLabel = if (sameContent) old.audioTtsModelLabel else null,
                                    audioLocalPath = if (sameContent) old.audioLocalPath else null,
                                    audioAlignmentJson = if (sameContent) old.audioAlignmentJson else null,
                                    audioAlignmentMode = if (sameContent) old.audioAlignmentMode else null,
                                    lastAudioPositionMs = if (sameContent) old.lastAudioPositionMs else 0L,
                                    lastAudioParagraphIndex = if (sameContent) old.lastAudioParagraphIndex else 0,
                                    lastAudioUpdatedAt = if (sameContent) old.lastAudioUpdatedAt else 0L,
                                    lastAudioSourceIdentity = if (sameContent) old.lastAudioSourceIdentity else null
                                )
                            }
                            database.chapterDao().insertChapters(entities)
                            for (entity in entities) {
                                existingMap[entity.chapterIndex] = entity
                            }
                            offset += batch.size
                        }
                    }
                }
            }
        }

        val scannedCount = database.chapterDao().getCachedChapterCount(bookId)
        val finalTotal = maxOf(totalChapters, scannedCount)
        onProgress(scannedCount, finalTotal)

        // Lightweight projection + O(N) single-pass match pointer: zero scanning or allocation on non-matching lines
        val candidateChapters = database.chapterDao().searchCachedChapterRows(bookId, keyword)
        val matches = ArrayList<KeywordSearchMatch>(candidateChapters.size * 2)
        val keywordHasSpace = keyword.indexOf(' ') >= 0
        val keywordLen = keyword.length.coerceAtLeast(1)
        val needIgnoreCase = keyword.any { it.lowercaseChar() != it.uppercaseChar() }
        var globalIdx = 0
        var matchedChapters = 0

        for (chapter in candidateChapters) {
            val content = chapter.content
            val contentLen = content.length
            // Advance a single match cursor linearly across the chapter (O(N) total instead of rescanning per line)
            var nextMatch = if (keywordHasSpace) {
                -1
            } else if (needIgnoreCase) {
                content.indexOf(keyword, startIndex = 0, ignoreCase = true)
            } else {
                content.indexOf(keyword, startIndex = 0)
            }
            if (!keywordHasSpace && nextMatch < 0) continue

            val chapterTitle = chapter.title.ifBlank { "第 ${chapter.chapterIndex + 1} 章" }
            val chapterStartMatchIndex = matches.size
            val hasCr = content.indexOf('\r') >= 0
            val hasFullWidthSpace = content.indexOf('\u3000') >= 0
            var paraIdx = 0
            var lineStart = 0

            while (lineStart <= contentLen) {
                val nl = content.indexOf('\n', lineStart)
                val lineEnd = if (!hasCr) {
                    if (nl < 0) contentLen else nl
                } else {
                    val cr = content.indexOf('\r', lineStart)
                    when {
                        nl < 0 && cr < 0 -> contentLen
                        nl < 0 -> cr
                        cr < 0 -> nl
                        else -> if (cr < nl) cr else nl
                    }
                }
                if (lineEnd > lineStart) {
                    var s = lineStart
                    var e = lineEnd
                    while (s < e) {
                        val c = content[s]
                        if (c <= ' ' || c == '\u3000' || (c.code >= 0x80 && c.isWhitespace())) s++ else break
                    }
                    while (e > s) {
                        val c = content[e - 1]
                        if (c <= ' ' || c == '\u3000' || (c.code >= 0x80 && c.isWhitespace())) e-- else break
                    }
                    if (s < e) {
                        if (keywordHasSpace) {
                            val para = if (hasFullWidthSpace && content.indexOf('\u3000', s).let { it in s until e }) {
                                val sb = StringBuilder(e - s)
                                for (k in s until e) {
                                    val ch = content[k]
                                    sb.append(if (ch == '\u3000') ' ' else ch)
                                }
                                sb.toString()
                            } else {
                                content.substring(s, e)
                            }
                            var searchFrom = 0
                            var occInPara = 0
                            while (true) {
                                val foundAt = if (needIgnoreCase) {
                                    para.indexOf(keyword, startIndex = searchFrom, ignoreCase = true)
                                } else {
                                    para.indexOf(keyword, startIndex = searchFrom)
                                }
                                if (foundAt < 0) break
                                val snippetStart = (foundAt - 22).coerceAtLeast(0)
                                val snippetEnd = (foundAt + keyword.length + 34).coerceAtMost(para.length)
                                val prefix = if (snippetStart > 0) "…" else ""
                                val suffix = if (snippetEnd < para.length) "…" else ""
                                val snippet = prefix + para.substring(snippetStart, snippetEnd) + suffix
                                val hlStart = prefix.length + (foundAt - snippetStart)
                                val hlEnd = hlStart + keyword.length
                                matches.add(
                                    KeywordSearchMatch(
                                        chapterIndex = chapter.chapterIndex,
                                        chapterTitle = chapterTitle,
                                        paragraphIndex = paraIdx,
                                        occurrenceInParagraph = occInPara,
                                        globalMatchIndex = globalIdx++,
                                        snippet = snippet,
                                        highlightStart = hlStart,
                                        highlightEnd = hlEnd,
                                        chapterMatchCount = 0
                                    )
                                )
                                occInPara++
                                searchFrom = foundAt + keywordLen
                            }
                        } else {
                            // Fast-forward pointer if a match started in trimmed leading whitespace
                            while (nextMatch in 0 until s) {
                                nextMatch = if (needIgnoreCase) {
                                    content.indexOf(keyword, startIndex = s, ignoreCase = true)
                                } else {
                                    content.indexOf(keyword, startIndex = s)
                                }
                            }
                            if (nextMatch >= s && nextMatch + keyword.length <= e) {
                                val normalizedPara = if (hasFullWidthSpace && content.indexOf('\u3000', s).let { it in s until e }) {
                                    val sb = StringBuilder(e - s)
                                    for (k in s until e) {
                                        val ch = content[k]
                                        sb.append(if (ch == '\u3000') ' ' else ch)
                                    }
                                    sb.toString()
                                } else {
                                    content.substring(s, e)
                                }
                                val paraLen = normalizedPara.length
                                var occInPara = 0
                                while (nextMatch >= s && nextMatch + keyword.length <= e) {
                                    val foundAt = nextMatch - s
                                    val snippetStart = (foundAt - 22).coerceAtLeast(0)
                                    val snippetEnd = (foundAt + keyword.length + 34).coerceAtMost(paraLen)
                                    val prefix = if (snippetStart > 0) "…" else ""
                                    val suffix = if (snippetEnd < paraLen) "…" else ""
                                    val snippet = prefix + normalizedPara.substring(snippetStart, snippetEnd) + suffix
                                    val hlStart = prefix.length + (foundAt - snippetStart)
                                    val hlEnd = hlStart + keyword.length
                                    matches.add(
                                        KeywordSearchMatch(
                                            chapterIndex = chapter.chapterIndex,
                                            chapterTitle = chapterTitle,
                                            paragraphIndex = paraIdx,
                                            occurrenceInParagraph = occInPara,
                                            globalMatchIndex = globalIdx++,
                                            snippet = snippet,
                                            highlightStart = hlStart,
                                            highlightEnd = hlEnd,
                                            chapterMatchCount = 0
                                        )
                                    )
                                    occInPara++
                                    nextMatch = if (needIgnoreCase) {
                                        content.indexOf(keyword, startIndex = nextMatch + keywordLen, ignoreCase = true)
                                    } else {
                                        content.indexOf(keyword, startIndex = nextMatch + keywordLen)
                                    }
                                }
                            } else if (nextMatch in s until e) {
                                // Match straddled line boundary; advance past lineEnd
                                nextMatch = if (needIgnoreCase) {
                                    content.indexOf(keyword, startIndex = lineEnd, ignoreCase = true)
                                } else {
                                    content.indexOf(keyword, startIndex = lineEnd)
                                }
                            }
                        }
                        paraIdx++
                    }
                }
                if (lineEnd >= contentLen) break
                lineStart = if (hasCr && content[lineEnd] == '\r' && lineEnd + 1 < contentLen && content[lineEnd + 1] == '\n') {
                    lineEnd + 2
                } else {
                    lineEnd + 1
                }
                if (!keywordHasSpace && nextMatch < 0) {
                    // No more occurrences anywhere in this chapter!
                    break
                }
            }

            val chCount = matches.size - chapterStartMatchIndex
            if (chCount > 0) {
                matchedChapters++
                for (mIdx in chapterStartMatchIndex until matches.size) {
                    matches[mIdx] = matches[mIdx].copy(chapterMatchCount = chCount)
                }
            }
        }

        BookKeywordSearchResult(
            keyword = keyword,
            totalOccurrences = matches.size,
            matchedChaptersCount = matchedChapters,
            scannedChaptersCount = scannedCount,
            totalChaptersCount = finalTotal,
            matches = matches
        )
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
        val key = DATE_KEY_FORMAT.get()!!.format(Date())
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
            if (old != null) {
                val wordCountChanged = ch.wordCount > 0 && old.wordCount > 0 && ch.wordCount != old.wordCount
                val preserveCache = old.isCached && !old.content.isNullOrBlank() && !wordCountChanged
                old.copy(
                    title = ch.title.ifBlank { old.title },
                    remoteUrl = ch.url ?: old.remoteUrl,
                    content = if (preserveCache) old.content else null,
                    wordCount = ch.wordCount.takeIf { it > 0 } ?: old.wordCount,
                    isCached = preserveCache,
                    hasCloudAudio = ch.hasAudio || old.hasCloudAudio,
                    audioDurationMs = ch.audioDurationMs.takeIf { it > 0L } ?: old.audioDurationMs,
                    audioVoiceLabel = ch.audioVoiceLabel?.takeIf { it.isNotBlank() } ?: old.audioVoiceLabel,
                    audioTtsModel = ch.audioTtsModel?.takeIf { it.isNotBlank() } ?: old.audioTtsModel,
                    audioTtsModelLabel = ch.audioTtsModelLabel?.takeIf { it.isNotBlank() } ?: old.audioTtsModelLabel,
                    audioAlignmentMode = ch.alignmentMode?.takeIf { it.isNotBlank() } ?: old.audioAlignmentMode
                )
            } else {
                ChapterEntity(
                    bookId = book.id,
                    chapterIndex = ch.index,
                    title = ch.title,
                    remoteUrl = ch.url,
                    wordCount = ch.wordCount,
                    isCached = false,
                    hasCloudAudio = ch.hasAudio,
                    audioDurationMs = ch.audioDurationMs,
                    audioVoiceLabel = ch.audioVoiceLabel,
                    audioTtsModel = ch.audioTtsModel,
                    audioTtsModelLabel = ch.audioTtsModelLabel,
                    audioAlignmentMode = ch.alignmentMode
                )
            }
        }
        database.chapterDao().insertChapters(merged)
        val audioCount = merged.count { it.hasCloudAudio }
        database.bookDao().upsertBook(
            book.copy(
                totalChapters = maxOf(book.totalChapters, summaries.size),
                audioChaptersCount = maxOf(book.audioChaptersCount, audioCount)
            )
        )
    }

    suspend fun resolveChapterAudio(
        bookId: String,
        chapterIndex: Int,
        forceCheckRemote: Boolean = false
    ): ResolvedChapterAudio? = withContext(Dispatchers.IO) {
        val key = "$bookId#$chapterIndex"
        val existingTask = activeAudioDownloads[key]
        if (existingTask != null && existingTask.isActive) {
            return@withContext runCatching { existingTask.await() }.getOrNull()
        }

        val deferred = backgroundScope.async {
            try {
                resolveChapterAudioInternal(bookId, chapterIndex, forceCheckRemote)
            } finally {
                activeAudioDownloads.remove(key)
            }
        }
        activeAudioDownloads[key] = deferred
        runCatching { deferred.await() }.getOrNull()
    }

    private suspend fun resolveChapterAudioInternal(
        bookId: String,
        chapterIndex: Int,
        forceCheckRemote: Boolean
    ): ResolvedChapterAudio? {
        val chapter = database.chapterDao().getChapter(bookId, chapterIndex)
        val contentHash12 = ChapterContentFingerprint.compute(chapter?.content)?.take(12)
        val existingPath = chapter?.audioLocalPath
        val validLocalAudio: ResolvedChapterAudio? = if (!existingPath.isNullOrBlank()) {
            val file = File(existingPath)
            val isManagedCache = runCatching {
                file.canonicalPath.startsWith(chapterAudioCacheDir.canonicalPath)
            }.getOrDefault(false)
            val hashTagMatch = if (isManagedCache && contentHash12 != null) {
                val baseName = file.nameWithoutExtension
                val existingHashTag = HASH_TAG_SUFFIX_REGEX.find(baseName)?.value?.removePrefix("_")
                existingHashTag == null || existingHashTag == contentHash12
            } else {
                true
            }
            if (hashTagMatch && file.exists() && file.length() > 256L) {
                val cues = parseAlignmentCues(chapter.audioAlignmentJson)
                val resolvedModelId = CloudTtsModels.normalizeModelId(
                    raw = chapter.audioTtsModel,
                    voiceLabel = chapter.audioVoiceLabel
                )
                val resolvedModelLabel = CloudTtsModels.fullLabel(
                    ttsModel = chapter.audioTtsModel,
                    ttsModelLabel = chapter.audioTtsModelLabel,
                    voiceLabel = chapter.audioVoiceLabel
                )
                ResolvedChapterAudio(
                    audioFile = file,
                    durationMs = chapter.audioDurationMs,
                    voiceLabel = chapter.audioVoiceLabel.orEmpty().ifBlank { "云端精制音轨" },
                    ttsModel = resolvedModelId,
                    ttsModelLabel = resolvedModelLabel,
                    alignmentMode = chapter.audioAlignmentMode.orEmpty().ifBlank { if (cues.isNotEmpty()) "cues" else "auto_weighted" },
                    cues = cues
                )
            } else {
                null
            }
        } else {
            null
        }
        if (!forceCheckRemote && validLocalAudio != null) {
            validLocalAudio.audioFile.setLastModified(System.currentTimeMillis())
            return validLocalAudio
        }

        val prefs = preferences.preferencesFlow.first()
        if (!prefs.isCloudApproved) return validLocalAudio

        val book = database.bookDao().getBookById(bookId)
        val mayHaveCloudAudio = forceCheckRemote ||
            chapter?.hasCloudAudio == true ||
            (book != null && book.audioChaptersCount > 0)

        if (!mayHaveCloudAudio && !forceCheckRemote) {
            return validLocalAudio
        }

        val metaResult = handleAuthFailure(
            mcpClient.fetchChapterAudioMeta(
                baseUrl = prefs.mcpServerUrl,
                deviceId = prefs.deviceId,
                deviceToken = prefs.deviceToken,
                bookId = bookId,
                chapterIndex = chapterIndex
            )
        )
        // Offline-first safety: if remote check fails, fall back to valid local cached audio
        val meta = metaResult.getOrNull() ?: return validLocalAudio

        val safeBookDir = File(chapterAudioCacheDir, sanitizeCacheName(bookId)).apply { mkdirs() }
        val ext = when {
            meta.mimeType.contains("wav", ignoreCase = true) -> "wav"
            meta.mimeType.contains("ogg", ignoreCase = true) -> "ogg"
            meta.mimeType.contains("opus", ignoreCase = true) -> "opus"
            meta.mimeType.contains("mp4", ignoreCase = true) || meta.mimeType.contains("m4a", ignoreCase = true) -> "m4a"
            meta.mimeType.contains("aac", ignoreCase = true) -> "aac"
            meta.mimeType.contains("flac", ignoreCase = true) -> "flac"
            else -> "mp3"
        }
        val hashSuffix = contentHash12?.let { "_$it" }.orEmpty()
        val destFile = File(safeBookDir, "ch_${chapterIndex}${hashSuffix}.$ext")
        val streamPath = meta.streamPath.ifBlank {
            val encodedId = java.net.URLEncoder.encode(bookId, "UTF-8")
            "/api/books/$encodedId/chapter/$chapterIndex/audio/stream"
        }

        if (!destFile.exists() || destFile.length() <= 256L) {
            val dl = handleAuthFailure(
                mcpClient.downloadChapterAudioFile(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    streamPath = streamPath,
                    destFile = destFile
                )
            )
            if (dl.isFailure || !destFile.exists() || destFile.length() <= 256L) {
                destFile.delete()
                return null
            }
            trimChapterAudioCacheIfNeeded(keepFile = destFile)
        } else {
            destFile.setLastModified(System.currentTimeMillis())
        }

        val cuesJson = if (meta.cues.isNotEmpty()) mcpClient.gson.toJson(meta.cues) else null
        val resolvedModelId = CloudTtsModels.normalizeModelId(
            raw = meta.ttsModel,
            engineHint = meta.ttsEngine,
            voiceLabel = meta.voiceLabel
        )
        val resolvedModelLabel = CloudTtsModels.fullLabel(
            ttsModel = meta.ttsModel,
            ttsModelLabel = meta.ttsModelLabel,
            voiceLabel = meta.voiceLabel
        )
        database.chapterDao().updateChapterAudio(
            bookId = bookId,
            chapterIndex = chapterIndex,
            hasCloudAudio = true,
            durationMs = meta.durationMs,
            voiceLabel = meta.voiceLabel.ifBlank { "云端精制音轨" },
            ttsModel = resolvedModelId,
            ttsModelLabel = resolvedModelLabel,
            localPath = destFile.absolutePath,
            alignmentJson = cuesJson,
            alignmentMode = meta.alignmentMode.ifBlank { if (meta.cues.isNotEmpty()) "cues" else "estimated" }
        )

        return ResolvedChapterAudio(
            audioFile = destFile,
            durationMs = meta.durationMs,
            voiceLabel = meta.voiceLabel.ifBlank { "云端精制音轨" },
            ttsModel = resolvedModelId,
            ttsModelLabel = resolvedModelLabel,
            alignmentMode = meta.alignmentMode.ifBlank { if (meta.cues.isNotEmpty()) "cues" else "estimated" },
            cues = meta.cues
        )
    }

    fun prefetchUpcomingChapterAudio(bookId: String, currentChapterIndex: Int, totalChapters: Int) {
        backgroundScope.launch {
            val prefs = preferences.preferencesFlow.first()
            if (!prefs.isCloudApproved || !prefs.preferCloudChapterAudio) return@launch
            val count = prefs.audioPrefetchChapterCount.coerceIn(1, 5)
            for (offset in 1..count) {
                val nextIdx = currentChapterIndex + offset
                if (totalChapters > 0 && nextIdx >= totalChapters) break
                val ch = database.chapterDao().getChapter(bookId, nextIdx) ?: continue
                if (!ch.hasCloudAudio) continue
                val existingFile = ch.audioLocalPath?.let { File(it) }
                if (existingFile != null && existingFile.exists() && existingFile.length() > 256L) continue
                runCatching {
                    resolveChapterAudio(bookId, nextIdx, forceCheckRemote = false)
                }
            }
        }
    }

    private fun parseAlignmentCues(json: String?): List<ChapterAudioCueDto> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<ChapterAudioCueDto>>() {}.type
            mcpClient.gson.fromJson<List<ChapterAudioCueDto>>(json, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun sanitizeCacheName(raw: String): String =
        raw.replace(CACHE_NAME_SANITIZE_REGEX, "_").take(64).ifBlank { "book" }

    data class BookAudioStatusSnapshot(
        val bookId: String,
        val cloudAudioIndices: Set<Int> = emptySet(),
        val localCachedIndices: Set<Int> = emptySet(),
        val chapterTitles: Map<Int, String> = emptyMap(),
        val chapterModelIds: Map<Int, String> = emptyMap(),
        val chapterModelLabels: Map<Int, String> = emptyMap(),
        val chapterVoiceLabels: Map<Int, String> = emptyMap(),
        val chapterDurationsMs: Map<Int, Long> = emptyMap(),
        val syncedFromServer: Boolean = false,
        val cloudBackedOnServer: Boolean = false
    ) {
        val allDownloadedOrSynthesized: Set<Int>
            get() = cloudAudioIndices + localCachedIndices
    }

    suspend fun loadBookAudioStatus(
        bookId: String,
        refreshRemote: Boolean = true
    ): BookAudioStatusSnapshot = withContext(Dispatchers.IO) {
        val chapterDao = database.chapterDao()
        val bookDao = database.bookDao()
        var chapters = chapterDao.getChapterSummariesOnce(bookId)
        val cloudSet = LinkedHashSet<Int>()
        val localSet = LinkedHashSet<Int>()
        val titleMap = LinkedHashMap<Int, String>()
        val modelIdMap = LinkedHashMap<Int, String>()
        val modelLabelMap = LinkedHashMap<Int, String>()
        val voiceLabelMap = LinkedHashMap<Int, String>()
        val durationMap = LinkedHashMap<Int, Long>()

        for (ch in chapters) {
            titleMap[ch.chapterIndex] = ch.title
            if (ch.hasCloudAudio) {
                cloudSet.add(ch.chapterIndex)
                modelIdMap[ch.chapterIndex] = CloudTtsModels.normalizeModelId(ch.audioTtsModel, voiceLabel = ch.audioVoiceLabel)
                modelLabelMap[ch.chapterIndex] = CloudTtsModels.fullLabel(ch.audioTtsModel, ch.audioTtsModelLabel, ch.audioVoiceLabel)
                if (!ch.audioVoiceLabel.isNullOrBlank()) {
                    voiceLabelMap[ch.chapterIndex] = ch.audioVoiceLabel
                }
                if (ch.audioDurationMs > 0L) {
                    durationMap[ch.chapterIndex] = ch.audioDurationMs
                }
            }
            val localFile = ch.audioLocalPath?.let { File(it) }
            if (localFile != null && localFile.exists() && localFile.length() > 256L) {
                localSet.add(ch.chapterIndex)
            }
        }

        // Also scan book's local audio cache directory in case files exist before Room chapter rows
        val safeBookDir = File(chapterAudioCacheDir, sanitizeCacheName(bookId))
        if (safeBookDir.exists() && safeBookDir.isDirectory) {
            safeBookDir.listFiles()?.forEach { f ->
                val name = f.name
                if (name.startsWith("ch_") && !name.endsWith(".tmp") && f.isFile && f.length() > 256L) {
                    val dotIdx = name.indexOf('.', startIndex = 3)
                    val endNum = if (dotIdx > 3) dotIdx else name.indexOf('_', startIndex = 3)
                    if (endNum > 3) {
                        var valid = true
                        var num = 0
                        for (k in 3 until endNum) {
                            val d = name[k] - '0'
                            if (d !in 0..9) {
                                valid = false
                                break
                            }
                            num = num * 10 + d
                        }
                        if (valid && dotIdx > 3) {
                            // Verify exact match to "^ch_(\\d+)\\."
                            if (endNum == dotIdx) {
                                localSet.add(num)
                            }
                        }
                    }
                }
            }
        }

        var syncedFromServer = false
        var cloudBackedOnServer = false
        if (refreshRemote) {
            val prefs = preferences.preferencesFlow.first()
            if (prefs.isCloudApproved && prefs.mcpServerUrl.isNotBlank() && prefs.deviceToken.isNotBlank()) {
            val remoteRes = handleAuthFailure(
                mcpClient.fetchBookAudioList(
                    baseUrl = prefs.mcpServerUrl,
                    deviceId = prefs.deviceId,
                    deviceToken = prefs.deviceToken,
                    bookId = bookId
                )
            )
            val remote = remoteRes.getOrNull()
            if (remote != null && remote.ok) {
                syncedFromServer = true
                val remoteIndices = remote.audios.map { it.chapterIndex }.toSet()
                val remoteByIdx = remote.audios.associateBy { it.chapterIndex }
                cloudBackedOnServer = remote.cloudBacked || remoteIndices.isNotEmpty()

                if (cloudBackedOnServer) {
                    val existingBook = bookDao.getBookById(bookId)
                    if (existingBook != null && existingBook.isLocal) {
                        bookDao.updateSourceType(bookId, BookSourceType.REMOTE_LOCAL.name)
                    }
                }

                // Sync Room chapter rows with authoritative server audio inventory
                val removedOnServer = cloudSet.filter { it !in remoteIndices }
                if (removedOnServer.isNotEmpty()) {
                    chapterDao.clearChaptersAudio(bookId, removedOnServer)
                }
                for (audio in remote.audios) {
                    if (audio.chapterTitle.isNotBlank() && !titleMap.containsKey(audio.chapterIndex)) {
                        titleMap[audio.chapterIndex] = audio.chapterTitle
                    }
                    val mId = CloudTtsModels.normalizeModelId(audio.ttsModel, audio.ttsEngine, audio.voiceLabel)
                    val mLabel = CloudTtsModels.fullLabel(audio.ttsModel, audio.ttsModelLabel, audio.voiceLabel)
                    val vLabel = audio.voiceLabel.ifBlank { "云端精制音轨" }
                    modelIdMap[audio.chapterIndex] = mId
                    modelLabelMap[audio.chapterIndex] = mLabel
                    voiceLabelMap[audio.chapterIndex] = vLabel
                    if (audio.durationMs > 0L) durationMap[audio.chapterIndex] = audio.durationMs
                    chapterDao.updateChapterAudio(
                        bookId = bookId,
                        chapterIndex = audio.chapterIndex,
                        hasCloudAudio = true,
                        durationMs = audio.durationMs,
                        voiceLabel = vLabel,
                        ttsModel = mId,
                        ttsModelLabel = mLabel,
                        alignmentMode = audio.alignmentMode.ifBlank { null }
                    )
                }
                cloudSet.clear()
                cloudSet.addAll(remoteIndices)
                bookDao.updateAudioChaptersCount(bookId, remoteIndices.size)
                // Re-read if any titles updated
                if (chapters.isEmpty() && remoteByIdx.isNotEmpty()) {
                    chapters = chapterDao.getChapterSummariesOnce(bookId)
                    chapters.forEach { titleMap[it.chapterIndex] = it.title }
                }
            }
            }
        }

        BookAudioStatusSnapshot(
            bookId = bookId,
            cloudAudioIndices = cloudSet,
            localCachedIndices = localSet,
            chapterTitles = titleMap,
            chapterModelIds = modelIdMap,
            chapterModelLabels = modelLabelMap,
            chapterVoiceLabels = voiceLabelMap,
            chapterDurationsMs = durationMap,
            syncedFromServer = syncedFromServer,
            cloudBackedOnServer = cloudBackedOnServer
        )
    }

    suspend fun deleteChapterAudios(
        bookId: String,
        chapterIndices: List<Int>,
        deleteCloudToo: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        val cleaned = chapterIndices.filter { it >= 0 }.distinct().sorted()
        if (cleaned.isEmpty()) return@withContext Result.success(0)

        runCatching {
            val chapterDao = database.chapterDao()
            val bookDao = database.bookDao()

            // 1. Delete local cached audio files for each target chapter
            val safeBookDir = File(chapterAudioCacheDir, sanitizeCacheName(bookId))
            for (idx in cleaned) {
                val ch = chapterDao.getChapter(bookId, idx)
                ch?.audioLocalPath?.let { path ->
                    runCatching { File(path).delete() }
                }
                if (safeBookDir.exists() && safeBookDir.isDirectory) {
                    safeBookDir.listFiles()?.forEach { f ->
                        if (f.isFile && f.name.startsWith("ch_${idx}.")) {
                            runCatching { f.delete() }
                        }
                    }
                }
            }

            if (deleteCloudToo) {
                val prefs = preferences.preferencesFlow.first()
                if (prefs.isCloudApproved && prefs.mcpServerUrl.isNotBlank() && prefs.deviceToken.isNotBlank()) {
                    val remoteDel = handleAuthFailure(
                        mcpClient.deleteBookChapterAudio(
                            baseUrl = prefs.mcpServerUrl,
                            deviceId = prefs.deviceId,
                            deviceToken = prefs.deviceToken,
                            bookId = bookId,
                            chapterIndices = cleaned,
                            clearAll = false
                        )
                    )
                    if (remoteDel.isFailure) {
                        throw remoteDel.exceptionOrNull() ?: IllegalStateException("云端音频删除失败")
                    }
                    chapterDao.clearChaptersAudio(bookId, cleaned)
                    val remaining = remoteDel.getOrNull()?.remainingAudioCount
                        ?: chapterDao.countCloudAudioChapters(bookId)
                    bookDao.updateAudioChaptersCount(bookId, remaining)
                } else {
                    chapterDao.clearChaptersAudio(bookId, cleaned)
                    bookDao.updateAudioChaptersCount(bookId, chapterDao.countCloudAudioChapters(bookId))
                }
            } else {
                // Local cache only
                chapterDao.clearChaptersAudioLocalPaths(bookId, cleaned)
            }
            cleaned.size
        }
    }

    private fun trimChapterAudioCacheIfNeeded(keepFile: File) {
        val allFiles = chapterAudioCacheDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList()
        val total = allFiles.sumOf { it.length() }
        val maxBytes = 180L * 1024L * 1024L // 180 MB LRU cap for pre-rendered chapter audio
        if (total <= maxBytes) return
        var current = total
        for (f in allFiles.sortedBy { it.lastModified() }) {
            if (current <= maxBytes * 6 / 10) break
            if (f.absolutePath == keepFile.absolutePath) continue
            val len = f.length()
            if (f.delete()) current -= len
        }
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
            claimSecret = identity.claimSecret,
            hardwareFingerprint = identity.hardwareFingerprint
        )
        res.onSuccess { resp ->
            if (resp.status == "approved") {
                val directToken = resp.deviceToken?.takeIf { it.isNotBlank() }
                if (directToken != null) {
                    preferences.saveDeviceApproved(cleanUrl, directToken)
                } else {
                    pollCloudApproval(cleanUrl)
                }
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
                    val resolvedRemoteCover = resolveRemoteCoverUrl(prefs.mcpServerUrl, dto.coverUrl)
                    val normalizedRemoteSourceType = if (
                        dto.hasServerContent &&
                        (dto.sourceType == BookSourceType.LOCAL_TXT.name || dto.sourceType == BookSourceType.LOCAL_EPUB.name)
                    ) {
                        BookSourceType.REMOTE_LOCAL.name
                    } else {
                        dto.sourceType
                    }
                    if (existing != null) {
                        val useRemoteProgress = dto.lastReadTime > existing.lastReadTime
                        val useRemoteAi = dto.aiUpdatedAt >= existing.aiUpdatedAt &&
                            (dto.aiTags.isNotEmpty() || dto.aiReviewSummary.isNotBlank() || dto.aiWarningNotes.isNotBlank())
                        val resolvedSourceType = when {
                            dto.hasServerContent -> normalizedRemoteSourceType
                            !existing.isLocal -> existing.sourceType
                            else -> normalizedRemoteSourceType
                        }
                        val updatedEntity = existing.copy(
                            title = dto.title.ifBlank { existing.title },
                            author = dto.author.ifBlank { existing.author },
                            coverUrl = resolvedRemoteCover ?: existing.coverUrl,
                            description = dto.description.ifBlank { existing.description },
                            sourceType = resolvedSourceType,
                            sourceId = dto.sourceId ?: existing.sourceId,
                            remoteBookUrl = dto.remoteBookUrl ?: existing.remoteBookUrl,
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
                            aiUpdatedAt = maxOf(dto.aiUpdatedAt, existing.aiUpdatedAt),
                            audioChaptersCount = dto.audioChaptersCount
                        )
                        val audioChanged = dto.audioChaptersCount != existing.audioChaptersCount
                        val contentChanged = !updatedEntity.isLocal &&
                            (dto.totalChapters != existing.totalChapters || dto.totalWordCount != existing.totalWordCount)
                        if (contentChanged || audioChanged) {
                            booksNeedingTocRefresh.add(updatedEntity)
                        }
                        updatedEntity
                    } else {
                        addedTitles.add(dto.title)
                        val newEntity = BookEntity(
                            id = dto.id,
                            title = dto.title,
                            author = dto.author,
                            coverUrl = resolvedRemoteCover,
                            coverColorSeed = abs(dto.title.hashCode()),
                            description = dto.description,
                            sourceType = normalizedRemoteSourceType,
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
                            category = dto.category,
                            audioChaptersCount = dto.audioChaptersCount
                        )
                        if (!newEntity.isLocal || dto.audioChaptersCount > 0) {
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
                coverUrl = resolveRemoteCoverUrl(serverUrl, task.coverUrl),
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

    suspend fun updateBookCover(bookId: String, coverUrl: String?): BookEntity? = withContext(Dispatchers.IO) {
        val existing = database.bookDao().getBookById(bookId) ?: return@withContext null
        val updated = existing.copy(coverUrl = coverUrl?.trim()?.takeIf { it.isNotBlank() })
        database.bookDao().upsertBook(updated)
        updated
    }

    // Cache Management
    suspend fun calculateCacheBreakdown(): com.example.audio.offline.CacheBreakdown = withContext(Dispatchers.IO) {
        val ttsCacheDir = File(context.cacheDir, "tts_audio")
        val edgeCacheDir = File(context.cacheDir, "edge_chapters")
        val offlineDir = com.example.audio.offline.OfflineAudioStorage.rootDir(context)
        val ttsBytes = ttsCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val edgeBytes = edgeCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val craftBytes = chapterAudioCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val textBytes = database.chapterDao().getRemoteCacheBytes()
        val offlineBytes = offlineDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        com.example.audio.offline.CacheBreakdown(
            textCacheBytes = textBytes,
            tempTtsCacheBytes = ttsBytes,
            edgeCacheBytes = edgeBytes,
            craftAudioBytes = craftBytes,
            offlineAudioBytes = offlineBytes
        )
    }

    suspend fun calculateCacheSizeBytes(): Long = calculateCacheBreakdown().temporaryTotalBytes

    /**
     * Clears ONLY temporary/evictable caches (`tts_audio`, `edge_chapters`, remote text cache,
     * and non-protected craft audio cache). Strictly preserves:
     * - user-saved offline audio under `filesDir/offline_audio`
     * - active playback/download paths passed in [activeProtectedPaths]
     * - original TXT/EPUB books, bookmarks, reading progress, and listening stats
     */
    suspend fun clearTemporaryCaches(activeProtectedPaths: Set<String> = emptySet()) = withContext(Dispatchers.IO) {
        val protectedCanonical = activeProtectedPaths.mapNotNull {
            runCatching { File(it).canonicalPath }.getOrNull()
        }.toSet()
        val offlineRootCanonical = runCatching {
            com.example.audio.offline.OfflineAudioStorage.rootDir(context).canonicalPath
        }.getOrDefault("")

        fun deleteDirSafely(dir: File) {
            if (!dir.exists()) return
            dir.walkBottomUp().forEach { f ->
                val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                if (offlineRootCanonical.isNotEmpty() && canon.startsWith(offlineRootCanonical)) return@forEach
                if (canon in protectedCanonical || f.name.endsWith(".tmp")) return@forEach
                if (f != dir && f.isFile) {
                    runCatching { f.delete() }
                }
            }
        }

        deleteDirSafely(File(context.cacheDir, "tts_audio"))
        deleteDirSafely(File(context.cacheDir, "edge_chapters"))
        deleteDirSafely(chapterAudioCacheDir)
        database.chapterDao().clearRemoteChapterCaches()
    }

    suspend fun clearLocalCaches() = clearTemporaryCaches()

    companion object {
        private val HASH_TAG_SUFFIX_REGEX = Regex("_[0-9a-f]{12}$")
        private val CACHE_NAME_SANITIZE_REGEX = Regex("[^a-zA-Z0-9._-]")
        private val DATE_KEY_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        }

        fun resolveRemoteCoverUrl(baseUrl: String, remoteCoverUrl: String?): String? {
            val trimmed = remoteCoverUrl?.trim().orEmpty()
            if (trimmed.isBlank()) return null
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                return trimmed
            }
            if (trimmed.startsWith("/api/")) {
                val cleanBase = baseUrl.trim().trimEnd('/')
                if (cleanBase.isNotBlank()) return "$cleanBase$trimmed"
            }
            return trimmed
        }
    }
}
