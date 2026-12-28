package com.example.ui.book

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.data.local.BookEntity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BookSurfacePerfTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hardcoverTurn3dDoesNotRecomposeReaderSlotPerAnimationFrame() {
        val sampleBook = BookEntity(
            id = "builtin_perf_book",
            title = "Perf Test Guide",
            author = "Fixture",
            description = "Controlled fixture book for cold-start recomposition test."
        )
        var readerCompositions = 0
        lateinit var state: BookSurfaceState
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MaterialTheme {
                state = rememberBookSurfaceState(listOf(sampleBook))
                val anchors = remember { BookAnchors() }
                Box(Modifier.fillMaxSize()) {
                    BookSurface(
                        state = state,
                        anchors = anchors,
                        reducedMotion = false,
                        bottomReserved = 0.dp,
                        onListen = {}
                    ) { request, _ ->
                        SideEffect { readerCompositions++ }
                        Text("Reader ${request.book.title}")
                    }
                }
            }
        }

        composeRule.runOnIdle {
            state.open(
                book = sampleBook,
                cover = Rect(40f, 120f, 240f, 380f),
                chapter = null,
                paragraph = null,
                badges = false,
                reduced = true,
                fromShelf = true,
            )
        }
        repeat(3) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }

        // Trigger the 640ms 3D hardcover turn
        composeRule.runOnIdle {
            state.read(anchor = null, reduced = false)
        }
        // Step through 45 frames (720ms > 640ms full 3D turn)
        repeat(45) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }

        // Before Round 2 optimization, reading `state.readerTurn.position` directly in BookSurface
        // recomposed BookSurface + reader slot on every animation frame (~38-45 times).
        // With derivedStateOf boundary flags, reader slot should only compose at mount + turn boundaries (<= 5).
        assertTrue(
            "BookSurface 640ms 3D turn must only recompose reader slot at phase boundaries, got $readerCompositions",
            readerCompositions in 1..5,
        )
    }
}
