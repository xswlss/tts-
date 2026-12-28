package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY lastReadTime DESC")
    fun observeAllBooks(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books ORDER BY lastReadTime DESC")
    suspend fun getAllBooksOnce(): List<BookEntity>

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    fun observeBook(bookId: String): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    suspend fun getBookById(bookId: String): BookEntity?

    @Upsert
    suspend fun upsertBook(book: BookEntity)

    @Upsert
    suspend fun upsertBooks(books: List<BookEntity>)

    @Update
    suspend fun updateBook(book: BookEntity)

    @Query(
        """
        UPDATE books
        SET currentChapterIndex = :chapterIndex,
            currentParagraphIndex = :paragraphIndex,
            currentPageIndex = :pageIndex,
            scrollOffset = :scrollOffset,
            lastReadTime = :timestamp
        WHERE id = :bookId
        """
    )
    suspend fun updateProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        pageIndex: Int,
        scrollOffset: Int,
        timestamp: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE books
        SET aiTagsJson = :tagsJson,
            aiReviewSummary = :summary,
            aiWarningNotes = :warnings,
            aiRating = :rating,
            aiUpdatedAt = :updatedAt
        WHERE id = :bookId
        """
    )
    suspend fun updateAiReview(
        bookId: String,
        tagsJson: String,
        summary: String,
        warnings: String,
        rating: Float,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM books WHERE id IN (:bookIds)")
    suspend fun deleteBooksByIds(bookIds: List<String>)

    @Query("UPDATE books SET audioChaptersCount = :count WHERE id = :bookId")
    suspend fun updateAudioChaptersCount(bookId: String, count: Int)

    @Query(
        "UPDATE books SET totalChapters = :totalChapters, audioChaptersCount = :audioChaptersCount WHERE id = :bookId"
    )
    suspend fun updateTocCounts(bookId: String, totalChapters: Int, audioChaptersCount: Int)

    @Query("UPDATE books SET sourceType = :sourceType WHERE id = :bookId")
    suspend fun updateSourceType(bookId: String, sourceType: String)

    @Query("UPDATE books SET groupId = :groupId WHERE id IN (:bookIds)")
    suspend fun updateBooksGroup(bookIds: List<String>, groupId: String?)

    @Query("UPDATE books SET groupId = NULL WHERE groupId = :groupId")
    suspend fun clearGroupForBooks(groupId: String)

    @Query("SELECT COUNT(*) FROM books")
    fun observeBookCount(): Flow<Int>
}

@Dao
interface BookGroupDao {
    @Query("SELECT * FROM book_groups ORDER BY sortOrder ASC, updatedAt DESC, createdAt DESC")
    fun observeAllGroups(): Flow<List<BookGroupEntity>>

    @Query("SELECT * FROM book_groups ORDER BY sortOrder ASC, updatedAt DESC, createdAt DESC")
    suspend fun getAllGroupsOnce(): List<BookGroupEntity>

    @Query("SELECT * FROM book_groups WHERE id = :groupId LIMIT 1")
    suspend fun getGroupById(groupId: String): BookGroupEntity?

    @Upsert
    suspend fun upsertGroup(group: BookGroupEntity)

    @Query("UPDATE book_groups SET name = :name, updatedAt = :updatedAt WHERE id = :groupId")
    suspend fun renameGroup(groupId: String, name: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE book_groups SET updatedAt = :updatedAt WHERE id = :groupId")
    suspend fun touchGroup(groupId: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM book_groups WHERE id = :groupId")
    suspend fun deleteGroupById(groupId: String)
}

data class ChapterSearchRow(
    val chapterIndex: Int,
    val title: String,
    val content: String
)

@Dao
interface ChapterDao {
    @Query(
        """
        SELECT id, bookId, chapterIndex, title, remoteUrl, NULL as content, wordCount, isCached,
               hasCloudAudio, audioDurationMs, audioVoiceLabel, audioTtsModel, audioTtsModelLabel, audioLocalPath,
               NULL as audioAlignmentJson, audioAlignmentMode,
               lastAudioPositionMs, lastAudioParagraphIndex, lastAudioUpdatedAt, lastAudioSourceIdentity
        FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC
        """
    )
    fun observeChapterSummaries(bookId: String): Flow<List<ChapterEntity>>

    @Query(
        """
        SELECT id, bookId, chapterIndex, title, remoteUrl, NULL as content, wordCount, isCached,
               hasCloudAudio, audioDurationMs, audioVoiceLabel, audioTtsModel, audioTtsModelLabel, audioLocalPath,
               NULL as audioAlignmentJson, audioAlignmentMode,
               lastAudioPositionMs, lastAudioParagraphIndex, lastAudioUpdatedAt, lastAudioSourceIdentity
        FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC
        """
    )
    suspend fun getChapterSummariesOnce(bookId: String): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE bookId = :bookId AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getChapter(bookId: String, chapterIndex: Int): ChapterEntity?

    @Query("SELECT content FROM chapters WHERE bookId = :bookId AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getChapterContent(bookId: String, chapterIndex: Int): String?

    @Query("SELECT audioAlignmentJson FROM chapters WHERE bookId = :bookId AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getChapterAudioAlignmentJson(bookId: String, chapterIndex: Int): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChapters(chapters: List<ChapterEntity>)

    @Query("UPDATE chapters SET content = :content, wordCount = :wordCount, isCached = 1 WHERE bookId = :bookId AND chapterIndex = :chapterIndex")
    suspend fun updateChapterContent(
        bookId: String,
        chapterIndex: Int,
        content: String,
        wordCount: Int
    )

    @Query(
        """
        UPDATE chapters
        SET hasCloudAudio = :hasCloudAudio,
            audioDurationMs = :durationMs,
            audioVoiceLabel = :voiceLabel,
            audioTtsModel = COALESCE(:ttsModel, audioTtsModel),
            audioTtsModelLabel = COALESCE(:ttsModelLabel, audioTtsModelLabel),
            audioLocalPath = COALESCE(:localPath, audioLocalPath),
            audioAlignmentJson = COALESCE(:alignmentJson, audioAlignmentJson),
            audioAlignmentMode = COALESCE(:alignmentMode, audioAlignmentMode)
        WHERE bookId = :bookId AND chapterIndex = :chapterIndex
        """
    )
    suspend fun updateChapterAudio(
        bookId: String,
        chapterIndex: Int,
        hasCloudAudio: Boolean,
        durationMs: Long,
        voiceLabel: String?,
        ttsModel: String? = null,
        ttsModelLabel: String? = null,
        localPath: String? = null,
        alignmentJson: String? = null,
        alignmentMode: String? = null
    )

    @Query("UPDATE chapters SET audioLocalPath = NULL WHERE bookId = :bookId AND chapterIndex = :chapterIndex")
    suspend fun clearChapterAudioLocalPath(bookId: String, chapterIndex: Int)

    @Query(
        """
        UPDATE chapters
        SET lastAudioPositionMs = :positionMs,
            lastAudioParagraphIndex = :paragraphIndex,
            lastAudioUpdatedAt = :updatedAt,
            lastAudioSourceIdentity = :sourceIdentity
        WHERE bookId = :bookId AND chapterIndex = :chapterIndex
        """
    )
    suspend fun updateChapterAudioProgress(
        bookId: String,
        chapterIndex: Int,
        positionMs: Long,
        paragraphIndex: Int,
        updatedAt: Long = System.currentTimeMillis(),
        sourceIdentity: String? = null
    )

    @Query("UPDATE chapters SET audioLocalPath = NULL WHERE bookId = :bookId AND chapterIndex IN (:chapterIndices)")
    suspend fun clearChaptersAudioLocalPaths(bookId: String, chapterIndices: List<Int>)

    @Query(
        """
        UPDATE chapters
        SET hasCloudAudio = 0,
            audioDurationMs = 0,
            audioVoiceLabel = NULL,
            audioTtsModel = NULL,
            audioTtsModelLabel = NULL,
            audioLocalPath = NULL,
            audioAlignmentJson = NULL,
            audioAlignmentMode = NULL
        WHERE bookId = :bookId AND chapterIndex IN (:chapterIndices)
        """
    )
    suspend fun clearChaptersAudio(bookId: String, chapterIndices: List<Int>)

    @Query(
        """
        UPDATE chapters
        SET hasCloudAudio = 0,
            audioDurationMs = 0,
            audioVoiceLabel = NULL,
            audioTtsModel = NULL,
            audioTtsModelLabel = NULL,
            audioLocalPath = NULL,
            audioAlignmentJson = NULL,
            audioAlignmentMode = NULL
        WHERE bookId = :bookId
        """
    )
    suspend fun clearAllChaptersAudioForBook(bookId: String)

    @Query("SELECT COUNT(*) FROM chapters WHERE bookId = :bookId AND hasCloudAudio = 1")
    suspend fun countCloudAudioChapters(bookId: String): Int

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    suspend fun getAllChaptersOnce(bookId: String): List<ChapterEntity>

    @Query("SELECT COUNT(*) FROM chapters WHERE bookId = :bookId AND isCached = 1")
    suspend fun getCachedChapterCount(bookId: String): Int

    @Query(
        """
        UPDATE chapters SET content = NULL, isCached = 0
        WHERE bookId IN (SELECT id FROM books WHERE sourceType IN ('REMOTE_LOCAL', 'AI_URL', 'AI_TEXT'))
          AND NOT EXISTS (
              SELECT 1 FROM offline_audio_packages p
              WHERE p.bookId = chapters.bookId
                AND p.chapterIndex = chapters.chapterIndex
                AND p.status = 'READY'
          )
        """
    )
    suspend fun clearRemoteChapterCaches()

    @Query("SELECT COALESCE(SUM(LENGTH(content)), 0) FROM chapters WHERE bookId IN (SELECT id FROM books WHERE sourceType IN ('REMOTE_LOCAL', 'AI_URL', 'AI_TEXT')) AND isCached = 1")
    suspend fun getRemoteCacheBytes(): Long

    @Query("SELECT * FROM chapters WHERE bookId = :bookId AND content IS NOT NULL AND content LIKE '%' || :keyword || '%' ORDER BY chapterIndex ASC")
    suspend fun searchCachedChapters(bookId: String, keyword: String): List<ChapterEntity>

    @Query("SELECT chapterIndex, title, content FROM chapters WHERE bookId = :bookId AND content IS NOT NULL AND content LIKE '%' || :keyword || '%' ORDER BY chapterIndex ASC")
    suspend fun searchCachedChapterRows(bookId: String, keyword: String): List<ChapterSearchRow>

    @Query("DELETE FROM chapters WHERE bookId = :bookId")
    suspend fun deleteChaptersForBook(bookId: String)
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeBookmarksForBook(bookId: String): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteBookmarkById(id: Long)
}

@Dao
interface ReadingStatsDao {
    @Query("SELECT COALESCE(SUM(readingSeconds), 0) as totalReadingSeconds, COALESCE(SUM(listeningSeconds), 0) as totalListeningSeconds FROM reading_stats")
    fun observeTotalStats(): Flow<TotalStatsSummary>

    @Query("SELECT * FROM reading_stats WHERE dateKey = :dateKey LIMIT 1")
    suspend fun getStatsForDate(dateKey: String): ReadingStatsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStats(stats: ReadingStatsEntity)
}

@Dao
interface ReadingActivityDao {
    @Insert
    suspend fun insertSession(session: ReadingActivitySessionEntity): Long

    @Query(
        """
        UPDATE reading_activity_sessions
        SET endedAt = :endedAt,
            durationSeconds = :durationSeconds,
            endPage = :endPage,
            paragraphIndex = :paragraphIndex,
            exitedBook = :exitedBook
        WHERE id = :sessionId
        """
    )
    suspend fun updateSession(
        sessionId: Long,
        endedAt: Long,
        durationSeconds: Long,
        endPage: Int,
        paragraphIndex: Int,
        exitedBook: Boolean
    )

    @Query("SELECT * FROM reading_activity_sessions WHERE bookId = :bookId ORDER BY startedAt DESC LIMIT 300")
    fun observeSessionsForBook(bookId: String): Flow<List<ReadingActivitySessionEntity>>

    @Query("SELECT * FROM reading_activity_sessions ORDER BY startedAt DESC LIMIT 600")
    fun observeAllSessions(): Flow<List<ReadingActivitySessionEntity>>
}

@Dao
interface OfflineAudioDao {
    @Query("SELECT * FROM offline_audio_packages ORDER BY updatedAt DESC")
    fun observeAllPackages(): Flow<List<OfflineAudioPackageEntity>>

    @Query("SELECT * FROM offline_audio_packages WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    suspend fun getPackagesForBook(bookId: String): List<OfflineAudioPackageEntity>

    @Query("SELECT * FROM offline_audio_packages WHERE packageKey = :packageKey LIMIT 1")
    suspend fun getPackage(packageKey: String): OfflineAudioPackageEntity?

    @Query(
        """
        SELECT * FROM offline_audio_packages
        WHERE bookId = :bookId
          AND rawContentHash = :rawHash
          AND spokenContentHash = :spokenHash
          AND engineType = :engineType
          AND voiceId = :voiceId
          AND speechPitch = :speechPitch
          AND prosodySignature = :prosodySignature
          AND multiVoiceSignature = :multiVoiceSignature
          AND plannerVersion = :plannerVersion
          AND status = 'READY'
        ORDER BY updatedAt DESC LIMIT 1
        """
    )
    suspend fun findReadyPackage(
        bookId: String,
        rawHash: String,
        spokenHash: String,
        engineType: String,
        voiceId: String,
        speechPitch: Int,
        prosodySignature: String,
        multiVoiceSignature: String,
        plannerVersion: String
    ): OfflineAudioPackageEntity?

    @Query(
        """
        SELECT * FROM offline_audio_packages
        WHERE bookId = :bookId
          AND chapterIndex = :chapterIndex
          AND engineType = :engineType
          AND voiceId = :voiceId
          AND speechPitch = :speechPitch
          AND prosodySignature = :prosodySignature
          AND multiVoiceSignature = :multiVoiceSignature
          AND plannerVersion = :plannerVersion
          AND status = 'READY'
        ORDER BY updatedAt DESC LIMIT 1
        """
    )
    suspend fun findReadyPackageByChapter(
        bookId: String,
        chapterIndex: Int,
        engineType: String,
        voiceId: String,
        speechPitch: Int,
        prosodySignature: String,
        multiVoiceSignature: String,
        plannerVersion: String
    ): OfflineAudioPackageEntity?

    @Upsert
    suspend fun upsertPackage(pkg: OfflineAudioPackageEntity)

    @Query("UPDATE offline_audio_packages SET status = :status, updatedAt = :updatedAt WHERE packageKey = :packageKey")
    suspend fun updatePackageStatus(packageKey: String, status: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM offline_audio_packages WHERE packageKey = :packageKey")
    suspend fun deletePackage(packageKey: String)

    @Query("DELETE FROM offline_audio_packages WHERE bookId = :bookId")
    suspend fun deletePackagesForBook(bookId: String)

    @Query("SELECT COALESCE(SUM(totalBytes), 0) FROM offline_audio_packages WHERE status = 'READY'")
    suspend fun getTotalReadyBytes(): Long

    @Query("SELECT * FROM offline_download_tasks ORDER BY createdAt ASC")
    fun observeAllTasks(): Flow<List<OfflineDownloadTaskEntity>>

    @Query("SELECT * FROM offline_download_tasks ORDER BY createdAt ASC")
    suspend fun getAllTasksOnce(): List<OfflineDownloadTaskEntity>

    @Query("SELECT * FROM offline_download_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getTask(taskId: String): OfflineDownloadTaskEntity?

    @Query(
        """
        SELECT * FROM offline_download_tasks
        WHERE bookId = :bookId AND chapterIndex = :chapterIndex AND configSignature = :configSignature
          AND status IN ('QUEUED', 'RUNNING', 'PAUSED')
        LIMIT 1
        """
    )
    suspend fun findActiveTask(bookId: String, chapterIndex: Int, configSignature: String): OfflineDownloadTaskEntity?

    @Upsert
    suspend fun upsertTask(task: OfflineDownloadTaskEntity)

    @Query("UPDATE offline_download_tasks SET status = 'QUEUED', updatedAt = :updatedAt WHERE status = 'RUNNING'")
    suspend fun resetRunningTasksToQueued(updatedAt: Long = System.currentTimeMillis()): Int

    @Query("UPDATE offline_download_tasks SET status = :status, errorMessage = :error, updatedAt = :updatedAt WHERE taskId = :taskId")
    suspend fun updateTaskStatus(taskId: String, status: String, error: String? = null, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM offline_download_tasks WHERE taskId = :taskId")
    suspend fun deleteTask(taskId: String)

    @Query("DELETE FROM offline_download_tasks WHERE bookId = :bookId")
    suspend fun deleteTasksForBook(bookId: String)

    @Query("DELETE FROM offline_download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearFinishedTasks()
}

@Dao
interface MultiVoiceDao {
    @Query("SELECT * FROM book_voice_roles WHERE bookId = :bookId ORDER BY isNarrator DESC, isUnknownDialogue DESC, canonicalName ASC")
    fun observeRolesForBook(bookId: String): Flow<List<BookVoiceRoleEntity>>

    @Query("SELECT * FROM book_voice_roles WHERE bookId = :bookId ORDER BY isNarrator DESC, isUnknownDialogue DESC, canonicalName ASC")
    suspend fun getRolesForBookOnce(bookId: String): List<BookVoiceRoleEntity>

    @Query("SELECT * FROM book_voice_roles WHERE bookId = :bookId AND roleId = :roleId LIMIT 1")
    suspend fun getRole(bookId: String, roleId: String): BookVoiceRoleEntity?

    @Upsert
    suspend fun upsertRole(role: BookVoiceRoleEntity)

    @Upsert
    suspend fun upsertRoles(roles: List<BookVoiceRoleEntity>)

    @Query("DELETE FROM book_voice_roles WHERE bookId = :bookId AND roleId = :roleId")
    suspend fun deleteRole(bookId: String, roleId: String)

    @Query("DELETE FROM book_voice_roles WHERE bookId = :bookId")
    suspend fun deleteRolesForBook(bookId: String)

    @Query("SELECT * FROM chapter_multi_voice_cache WHERE bookId = :bookId AND cacheKey = :cacheKey LIMIT 1")
    suspend fun getChapterCache(bookId: String, cacheKey: String): ChapterMultiVoiceCacheEntity?

    @Query("SELECT * FROM chapter_multi_voice_cache WHERE bookId = :bookId AND chapterHash = :chapterHash ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestChapterCacheByHash(bookId: String, chapterHash: String): ChapterMultiVoiceCacheEntity?

    @Upsert
    suspend fun upsertChapterCache(cache: ChapterMultiVoiceCacheEntity)

    @Query("DELETE FROM chapter_multi_voice_cache WHERE bookId = :bookId")
    suspend fun deleteCacheForBook(bookId: String)
}
