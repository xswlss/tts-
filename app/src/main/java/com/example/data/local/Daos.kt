package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBook(book: BookEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBooks(books: List<BookEntity>)

    @Update
    suspend fun updateBook(book: BookEntity)

    @Query(
        """
        UPDATE books
        SET currentChapterIndex = :chapterIndex,
            currentParagraphIndex = :paragraphIndex,
            scrollOffset = :scrollOffset,
            lastReadTime = :timestamp
        WHERE id = :bookId
        """
    )
    suspend fun updateProgress(
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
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

    @Query("SELECT COUNT(*) FROM books")
    fun observeBookCount(): Flow<Int>
}

@Dao
interface ChapterDao {
    @Query(
        """
        SELECT id, bookId, chapterIndex, title, remoteUrl, NULL as content, wordCount, isCached,
               hasCloudAudio, audioDurationMs, audioVoiceLabel, audioLocalPath,
               NULL as audioAlignmentJson, audioAlignmentMode
        FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC
        """
    )
    fun observeChapterSummaries(bookId: String): Flow<List<ChapterEntity>>

    @Query(
        """
        SELECT id, bookId, chapterIndex, title, remoteUrl, NULL as content, wordCount, isCached,
               hasCloudAudio, audioDurationMs, audioVoiceLabel, audioLocalPath,
               NULL as audioAlignmentJson, audioAlignmentMode
        FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC
        """
    )
    suspend fun getChapterSummariesOnce(bookId: String): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE bookId = :bookId AND chapterIndex = :chapterIndex LIMIT 1")
    suspend fun getChapter(bookId: String, chapterIndex: Int): ChapterEntity?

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
        localPath: String? = null,
        alignmentJson: String? = null,
        alignmentMode: String? = null
    )

    @Query("UPDATE chapters SET audioLocalPath = NULL WHERE bookId = :bookId AND chapterIndex = :chapterIndex")
    suspend fun clearChapterAudioLocalPath(bookId: String, chapterIndex: Int)

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    suspend fun getAllChaptersOnce(bookId: String): List<ChapterEntity>

    @Query("SELECT COUNT(*) FROM chapters WHERE bookId = :bookId AND isCached = 1")
    suspend fun getCachedChapterCount(bookId: String): Int

    @Query("UPDATE chapters SET content = NULL, isCached = 0 WHERE bookId IN (SELECT id FROM books WHERE sourceType IN ('REMOTE_LOCAL', 'AI_URL', 'AI_TEXT'))")
    suspend fun clearRemoteChapterCaches()

    @Query("SELECT COALESCE(SUM(LENGTH(content)), 0) FROM chapters WHERE bookId IN (SELECT id FROM books WHERE sourceType IN ('REMOTE_LOCAL', 'AI_URL', 'AI_TEXT')) AND isCached = 1")
    suspend fun getRemoteCacheBytes(): Long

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
