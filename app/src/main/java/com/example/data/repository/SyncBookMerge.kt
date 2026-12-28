package com.example.data.repository

import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.network.SyncBookDto
import kotlin.math.abs

internal data class SyncBookMerge(
    val book: BookEntity,
    val needsTocRefresh: Boolean
)

internal fun mergeSyncBook(
    existing: BookEntity?,
    dto: SyncBookDto,
    resolvedRemoteCover: String?,
    remoteAiTagsJson: String,
    addedTime: Long
): SyncBookMerge {
    val normalizedRemoteSourceType = if (
        dto.hasServerContent &&
        (dto.sourceType == BookSourceType.LOCAL_TXT.name || dto.sourceType == BookSourceType.LOCAL_EPUB.name)
    ) {
        BookSourceType.REMOTE_LOCAL.name
    } else {
        dto.sourceType
    }
    if (existing == null) {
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
            addedTime = addedTime,
            aiTagsJson = remoteAiTagsJson,
            aiReviewSummary = dto.aiReviewSummary,
            aiWarningNotes = dto.aiWarningNotes,
            aiRating = dto.aiRating,
            aiUpdatedAt = dto.aiUpdatedAt,
            category = dto.category,
            audioChaptersCount = dto.audioChaptersCount
        )
        return SyncBookMerge(newEntity, !newEntity.isLocal || dto.audioChaptersCount > 0)
    }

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
        aiTagsJson = if (useRemoteAi) remoteAiTagsJson else existing.aiTagsJson,
        aiReviewSummary = if (useRemoteAi) dto.aiReviewSummary else existing.aiReviewSummary,
        aiWarningNotes = if (useRemoteAi) dto.aiWarningNotes else existing.aiWarningNotes,
        aiRating = if (useRemoteAi && dto.aiRating > 0f) dto.aiRating else existing.aiRating,
        aiUpdatedAt = maxOf(dto.aiUpdatedAt, existing.aiUpdatedAt),
        audioChaptersCount = dto.audioChaptersCount
    )
    val audioChanged = dto.audioChaptersCount != existing.audioChaptersCount
    val contentChanged = !updatedEntity.isLocal &&
        (dto.totalChapters != existing.totalChapters || dto.totalWordCount != existing.totalWordCount)
    return SyncBookMerge(updatedEntity, contentChanged || audioChanged)
}
