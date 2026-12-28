package com.example.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookGroupEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.network.SyncResultResponse
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookRepositorySyncRaceTest {
    @Test
    fun syncAndTocPreserveEditsMadeDuringEachRequest() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = UserPreferencesRepository(context)
        val gson = Gson()
        val dto = syncBookDto().copy(cloudBacked = true, audioChaptersCount = 1)
        val syncStarted = CompletableDeferred<Unit>()
        val tocStarted = CompletableDeferred<Unit>()
        val releaseSync = CountDownLatch(1)
        val releaseToc = CountDownLatch(1)
        val syncCount = AtomicInteger()
        val deletedLocally = dto.copy(id = "deleted-locally")
        val client = McpApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/api/sync" -> if (syncCount.incrementAndGet() == 1) {
                    syncStarted.complete(Unit)
                    check(releaseSync.await(10, TimeUnit.SECONDS))
                    gson.toJson(SyncResultResponse(ok = true, books = listOf(dto, deletedLocally)))
                } else {
                    gson.toJson(SyncResultResponse(ok = true))
                }
                "/api/books/book/chapters" -> {
                    tocStarted.complete(Unit)
                    check(releaseToc.await(10, TimeUnit.SECONDS))
                    """{"chapters":[{"index":0,"title":"One","hasAudio":true},{"index":1,"title":"Two","hasAudio":true},{"index":2,"title":"Three"}]}"""
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val books = db.bookDao()
            val repository = BookRepository(context, db, prefs, client)
            prefs.ensureDeviceIdentity()
            prefs.saveDeviceApproved("https://sync.example.invalid", "test-token")
            books.upsertBooks(listOf(
                BookEntity(id = dto.id, title = "Local book", lastReadTime = 0),
                BookEntity(id = deletedLocally.id, title = "Removed while syncing")
            ))
            db.chapterDao().insertChapters(listOf(ChapterEntity(bookId = dto.id, chapterIndex = 0, title = "One")))
            db.bookGroupDao().upsertGroup(BookGroupEntity(id = "group", name = "Latest group"))

            val firstSync = async { repository.syncWithMcp().getOrThrow() }
            try {
                withTimeout(5_000) { syncStarted.await() }
                books.updateProgress(dto.id, 4, 5, 6, 47, timestamp = 300)
                books.updateAiReview(dto.id, "[]", "Edited during sync", "", 4f, updatedAt = 350)
                books.updateBooksGroup(listOf(dto.id), "group")
                books.deleteBooksByIds(listOf(deletedLocally.id))
                releaseSync.countDown()

                withTimeout(5_000) { tocStarted.await() }
                val beforeTocWrite = requireNotNull(books.getBookById(dto.id))
                assertEquals(47, beforeTocWrite.scrollOffset)
                assertEquals("Edited during sync", beforeTocWrite.aiReviewSummary)
                assertEquals("group", beforeTocWrite.groupId)
                assertNull(books.getBookById(deletedLocally.id))

                val secondSync = async(start = CoroutineStart.UNDISPATCHED) { repository.syncWithMcp().getOrThrow() }
                books.updateProgress(dto.id, 7, 8, 9, 63, timestamp = 400)
                books.updateAiReview(dto.id, "[]", "Edited during TOC fetch", "", 4f, updatedAt = 450)
                db.chapterDao().updateChapterAudioProgress(dto.id, 0, 1_250L, 3, 425, "audio-source")
                releaseToc.countDown()
                firstSync.await()
                secondSync.await()

                val result = requireNotNull(books.getBookById(dto.id))
                assertEquals(63, result.scrollOffset)
                assertEquals(9, result.currentPageIndex)
                assertEquals("group", result.groupId)
                assertEquals("Edited during TOC fetch", result.aiReviewSummary)
                assertEquals(3, result.totalChapters)
                assertEquals(2, result.audioChaptersCount)
                assertEquals(1_250L, db.chapterDao().getChapter(dto.id, 0)?.lastAudioPositionMs)
            } finally {
                releaseSync.countDown()
                releaseToc.countDown()
            }
        } finally {
            db.close()
        }
    }
}
