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

    @Query("SELECT COUNT(*) FROM books")
    fun observeBookCount(): Flow<Int>
}

@Dao
interface ChapterDao {
    @Query("SELECT id, bookId, chapterIndex, title, remoteUrl, NULL as content, wordCount, isCached FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    fun observeChapterSummaries(bookId: String): Flow<List<ChapterEntity>>

    @Query("SELECT id, bookId, chapterIndex, title, remoteUrl, NULL as content, wordCount, isCached FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC")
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

    @Query("UPDATE chapters SET content = NULL, isCached = 0 WHERE bookId IN (SELECT id FROM books WHERE sourceType IN ('REMOTE_SOURCE', 'REMOTE_LOCAL'))")
    suspend fun clearRemoteChapterCaches()

    @Query("SELECT COALESCE(SUM(LENGTH(content)), 0) FROM chapters WHERE bookId IN (SELECT id FROM books WHERE sourceType IN ('REMOTE_SOURCE', 'REMOTE_LOCAL')) AND isCached = 1")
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
interface BookSourceDao {
    @Query("SELECT * FROM book_sources ORDER BY weight DESC, updatedAt DESC")
    fun observeAllSources(): Flow<List<BookSourceEntity>>

    @Query("SELECT * FROM book_sources WHERE enabled = 1 ORDER BY weight DESC, updatedAt DESC")
    suspend fun getEnabledSourcesOnce(): List<BookSourceEntity>

    @Query("SELECT * FROM book_sources ORDER BY weight DESC, updatedAt DESC")
    suspend fun getAllSourcesOnce(): List<BookSourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSource(source: BookSourceEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSources(sources: List<BookSourceEntity>)

    @Query("UPDATE book_sources SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM book_sources WHERE id = :id")
    suspend fun deleteSourceById(id: String)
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
