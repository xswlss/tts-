package com.example.audio

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.ChapterEntity
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChapterLoadCancellationTest {
    @Test
    fun newerBookWinsWhenOlderLookupReturnsLast() = withController { controller, repository, dispatched ->
        val oldLookup = DelayedLookup()
        controller.chapterBookLookupForTest = { id ->
            val book = repository.getBookById(id)
            if (id == "a") oldLookup.hold()
            book
        }

        controller.startBookPlayback("a")
        await { oldLookup.started.isCompleted }
        try {
            controller.startBookPlayback("b")
            await { dispatched.isNotEmpty() }
            assertEquals(listOf("B1"), dispatched)
        } finally {
            oldLookup.release.complete(Unit)
        }

        await { oldLookup.returned.isCompleted }
        assertEquals(listOf("B1"), dispatched)
        assertEquals("b", controller.state.value.bookId)
        assertTrue(controller.state.value.isPlaying)
    }

    @Test
    fun stoppingColdStartCancelsTheLookupJob() = withController { controller, _, dispatched ->
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        controller.chapterBookLookupForTest = {
            entered.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }

        controller.startBookPlayback("a")
        await { entered.isCompleted }
        controller.stopAndDismiss()
        await { cancelled.isCompleted }

        assertTrue(dispatched.isEmpty())
        assertFalse(controller.state.value.isActive)
        assertFalse(controller.state.value.isPlaying)
        assertFalse(controller.state.value.isBuffering)
    }

    @Test
    fun chapterJumpReplacesPendingNextChapterWithoutReplayingIt() = withController { controller, repository, dispatched ->
        controller.startBookPlayback("a")
        await { dispatched == listOf("A1") }
        val nextLookup = DelayedLookup()
        var lookups = 0
        controller.chapterBookLookupForTest = { id ->
            val book = repository.getBookById(id)
            if (++lookups == 1) nextLookup.hold()
            book
        }

        controller.nextChapter()
        await { nextLookup.started.isCompleted }
        try {
            controller.jumpToChapter(2)
            await { dispatched.size == 2 }
            assertEquals(listOf("A1", "A3"), dispatched)
        } finally {
            nextLookup.release.complete(Unit)
        }

        await { nextLookup.returned.isCompleted }
        assertEquals(listOf("A1", "A3"), dispatched)
        assertEquals(2, controller.state.value.chapterIndex)
    }

    private class DelayedLookup {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()

        suspend fun hold() {
            started.complete(Unit)
            // Model an I/O operation that produces its result even after the request is cancelled.
            withContext(NonCancellable) { release.await() }
            returned.complete(Unit)
        }
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(5)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun withController(
        run: suspend (TtsPlaybackController, BookRepository, List<String>) -> Unit
    ) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val preferences = UserPreferencesRepository(context)
        preferences.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY, preferCloudChapterAudio = false)
        val repository = BookRepository(context, db, preferences, McpApiClient())
        val controller = TtsPlaybackController(context, repository)
        try {
            db.bookDao().upsertBooks(listOf(
                BookEntity(id = "a", title = "Book A", totalChapters = 3),
                BookEntity(id = "b", title = "Book B", totalChapters = 1)
            ))
            db.chapterDao().insertChapters(
                listOf("A1", "A2", "A3", "B1").mapIndexed { index, title ->
                    val bookId = if (index < 3) "a" else "b"
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = if (index < 3) index else 0,
                        title = title,
                        content = "这是一段用于测试的正文。",
                        isCached = true
                    )
                }
            )
            val dispatched = mutableListOf<String>()
            controller.engineDispatchInterceptorForTest = { _, title, _, _, _ ->
                dispatched.add(title)
                true
            }

            run(controller, repository, dispatched)
        } finally {
            controller.stopAndDismiss()
            db.close()
        }
    }
}
