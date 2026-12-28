package com.example.data.repository

import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.network.SyncBookDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncBookMergeUnitTest {
    @Test
    fun staleResponsePreservesCurrentReadingReviewAndGroup() {
        val current = BookEntity(
            id = "book",
            title = "Local title",
            coverUrl = "local-cover",
            groupId = "latest-group",
            currentChapterIndex = 3,
            currentParagraphIndex = 8,
            currentPageIndex = 2,
            scrollOffset = 47,
            lastReadTime = 300,
            addedTime = 100,
            aiTagsJson = "[\"local\"]",
            aiReviewSummary = "Latest review",
            aiWarningNotes = "Latest warning",
            aiRating = 4f,
            aiUpdatedAt = 400,
            totalWordCount = 900,
            totalChapters = 5,
            audioChaptersCount = 2
        )
        val remote = syncBookDto().copy(title = "", author = "", category = "", audioChaptersCount = 1)

        val merged = mergeSyncBook(current, remote, null, "[\"remote\"]", addedTime = 500)

        assertEquals(
            current.copy(sourceType = BookSourceType.REMOTE_LOCAL.name, audioChaptersCount = 1),
            merged.book
        )
        assertTrue(merged.needsTocRefresh)
    }

    @Test
    fun newerProgressAndTiedNonemptyReviewWinWithoutReplacingLocalFields() {
        val remote = syncBookDto().copy(aiRating = 0f)
        val current = BookEntity(
            id = remote.id,
            title = "Old title",
            groupId = "group",
            currentPageIndex = 7,
            lastReadTime = remote.lastReadTime - 1,
            aiRating = 3f,
            aiUpdatedAt = remote.aiUpdatedAt
        )
        val merged = mergeSyncBook(current, remote, "https://example.invalid/cover", "[\"remote\"]", 500).book

        assertEquals(remote.title, merged.title)
        assertEquals("https://example.invalid/cover", merged.coverUrl)
        assertEquals(remote.currentChapterIndex, merged.currentChapterIndex)
        assertEquals(remote.currentParagraphIndex, merged.currentParagraphIndex)
        assertEquals(remote.scrollOffset, merged.scrollOffset)
        assertEquals(remote.lastReadTime, merged.lastReadTime)
        assertEquals("[\"remote\"]", merged.aiTagsJson)
        assertEquals(remote.aiReviewSummary, merged.aiReviewSummary)
        assertEquals(3f, merged.aiRating)
        assertEquals(7, merged.currentPageIndex)
        assertEquals("group", merged.groupId)
    }

    @Test
    fun tiedProgressAndBlankReviewPreserveLocalValuesAndExistingRemoteSource() {
        val remote = syncBookDto().copy(
            aiTags = emptyList(),
            aiReviewSummary = "",
            aiWarningNotes = "",
            aiRating = 5f
        )
        val current = BookEntity(
            id = remote.id,
            title = remote.title,
            sourceType = BookSourceType.AI_URL.name,
            currentChapterIndex = 9,
            lastReadTime = remote.lastReadTime,
            aiReviewSummary = "Local review",
            aiRating = 3f,
            aiUpdatedAt = remote.aiUpdatedAt - 1,
            totalWordCount = remote.totalWordCount,
            totalChapters = remote.totalChapters
        )
        val merged = mergeSyncBook(current, remote, null, "[]", 500)

        assertEquals(BookSourceType.AI_URL.name, merged.book.sourceType)
        assertEquals(9, merged.book.currentChapterIndex)
        assertEquals("Local review", merged.book.aiReviewSummary)
        assertEquals(3f, merged.book.aiRating)
        assertEquals(remote.aiUpdatedAt, merged.book.aiUpdatedAt)
        assertFalse(merged.needsTocRefresh)
    }

    @Test
    fun newServerBackedLocalBookIsRemoteAndRequestsToc() {
        val remote = syncBookDto().copy(sourceType = BookSourceType.LOCAL_EPUB.name, cloudBacked = true)
        val merged = mergeSyncBook(null, remote, "/resolved-cover", "[\"remote\"]", 500)

        assertEquals(BookSourceType.REMOTE_LOCAL.name, merged.book.sourceType)
        assertEquals(500L, merged.book.addedTime)
        assertEquals("/resolved-cover", merged.book.coverUrl)
        assertTrue(merged.needsTocRefresh)
        assertFalse(mergeSyncBook(null, remote.copy(cloudBacked = false), null, "[]", 500).needsTocRefresh)
    }
}

internal fun syncBookDto() = SyncBookDto(
    id = "book",
    title = "Remote title",
    author = "Remote author",
    coverUrl = null,
    description = "",
    sourceType = BookSourceType.LOCAL_TXT.name,
    sourceId = null,
    remoteBookUrl = null,
    totalWordCount = 400,
    totalChapters = 2,
    currentChapterIndex = 1,
    currentParagraphIndex = 2,
    scrollOffset = 13,
    lastReadTime = 200,
    aiTags = listOf("remote"),
    aiReviewSummary = "Remote review",
    aiWarningNotes = "Remote warning",
    aiRating = 5f,
    aiUpdatedAt = 250,
    category = "Remote category"
)
