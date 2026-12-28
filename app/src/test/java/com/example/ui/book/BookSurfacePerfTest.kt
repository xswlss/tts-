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

    @Test
    fun hostVisibilityObserverMeasuresOpenAndCloseRecompositions() {
        val sampleBook = BookEntity(
            id = "builtin_perf_book",
            title = "Perf Test Guide",
            author = "Fixture",
            description = "Controlled fixture book for cold-start recomposition test."
        )
        var phase = 0
        var openCompositions = 0
        var closeCompositions = 0
        val visibleTransitions = mutableListOf<Boolean>()
        lateinit var state: BookSurfaceState
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MaterialTheme {
                val books = remember { listOf(sampleBook) }
                state = rememberBookSurfaceState(books)
                val onCompose = remember {
                    { visible: Boolean ->
                        if (visibleTransitions.lastOrNull() != visible) visibleTransitions.add(visible)
                        when (phase) {
                            1 -> openCompositions++
                            2 -> closeCompositions++
                        }
                    }
                }
                VisibilityObserver(state = state, onCompose = onCompose)
            }
        }

        composeRule.waitForIdle()
        org.junit.Assert.assertFalse(state.visible)
        org.junit.Assert.assertEquals(0f, state.motion.position, 0.001f)

        phase = 1
        composeRule.runOnIdle {
            state.open(
                book = sampleBook,
                cover = Rect(40f, 120f, 240f, 380f),
                chapter = null,
                paragraph = null,
                badges = false,
                reduced = false,
                fromShelf = true,
            )
        }
        repeat(60) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }
        assertTrue(state.visible)
        org.junit.Assert.assertEquals(1f, state.motion.position, 0.001f)

        phase = 2
        composeRule.runOnIdle {
            state.back(reduced = false)
        }
        repeat(60) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }
        org.junit.Assert.assertFalse(state.visible)
        org.junit.Assert.assertEquals(0f, state.motion.position, 0.001f)

        val totalCompositions = openCompositions + closeCompositions
        println("PERF_VISIBILITY open=$openCompositions close=$closeCompositions total=$totalCompositions")

        org.junit.Assert.assertEquals(listOf(false, true, false), visibleTransitions)
        assertTrue("Expected positive open compositions, got $openCompositions", openCompositions > 0)
        assertTrue("Expected positive close compositions, got $closeCompositions", closeCompositions > 0)
        assertTrue("Expected positive total compositions, got $totalCompositions", totalCompositions > 0)
        assertTrue("Expected total visibility compositions <= 4, got $totalCompositions", totalCompositions <= 4)
    }

    @androidx.compose.runtime.Composable
    private fun VisibilityObserver(
        state: BookSurfaceState,
        onCompose: (Boolean) -> Unit,
    ) {
        val visible = state.visible
        SideEffect { onCompose(visible) }
        if (visible) {
            Text("Visible")
        }
    }

    @Test
    fun readerInteractiveObserverMeasuresTurnRecompositions() {
        val sampleBook = BookEntity(
            id = "builtin_perf_book",
            title = "Perf Test Guide",
            author = "Fixture",
            description = "Controlled fixture book for cold-start recomposition test."
        )
        var phase = 0
        var forwardCompositions = 0
        var backwardCompositions = 0
        val interactiveTransitions = mutableListOf<Boolean>()
        lateinit var state: BookSurfaceState
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            MaterialTheme {
                val books = remember { listOf(sampleBook) }
                state = rememberBookSurfaceState(books)
                val onCompose = remember {
                    { interactive: Boolean ->
                        if (interactiveTransitions.lastOrNull() != interactive) interactiveTransitions.add(interactive)
                        when (phase) {
                            1 -> forwardCompositions++
                            2 -> backwardCompositions++
                        }
                    }
                }
                ReaderInteractiveObserver(state = state, onCompose = onCompose)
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
        org.junit.Assert.assertFalse(state.readerInteractive)
        org.junit.Assert.assertEquals(0f, state.readerTurn.position, 0f)

        phase = 1
        composeRule.runOnIdle {
            state.read(anchor = null, reduced = false)
        }
        repeat(45) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }
        assertTrue(state.readerInteractive)
        org.junit.Assert.assertEquals(1f, state.readerTurn.position, 0f)

        phase = 2
        composeRule.runOnIdle {
            state.back(reduced = false)
        }
        repeat(45) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }
        org.junit.Assert.assertFalse(state.readerInteractive)
        org.junit.Assert.assertEquals(0f, state.readerTurn.position, 0f)

        val totalCompositions = forwardCompositions + backwardCompositions
        println("PERF_READER_INTERACTIVE forward=$forwardCompositions backward=$backwardCompositions total=$totalCompositions")

        org.junit.Assert.assertEquals(listOf(false, true, false), interactiveTransitions)
        assertTrue("Expected positive forward compositions, got $forwardCompositions", forwardCompositions > 0)
        assertTrue("Expected positive backward compositions, got $backwardCompositions", backwardCompositions > 0)
        assertTrue("Expected positive total compositions, got $totalCompositions", totalCompositions > 0)
        assertTrue("Expected total readerInteractive compositions <= 6, got $totalCompositions", totalCompositions <= 6)
    }

    @androidx.compose.runtime.Composable
    private fun ReaderInteractiveObserver(
        state: BookSurfaceState,
        onCompose: (Boolean) -> Unit,
    ) {
        val interactive = state.readerInteractive
        SideEffect { onCompose(interactive) }
        if (interactive) {
            Text("Interactive")
        }
    }
}
