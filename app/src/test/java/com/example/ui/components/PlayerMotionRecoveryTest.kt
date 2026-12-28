package com.example.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import com.example.audio.AudioPlaybackMode
import com.example.audio.AudioPlaybackState
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import com.example.ui.screens.AudioPlayerScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp")
class PlayerMotionRecoveryTest {
    private var animationScale by mutableFloatStateOf(1f)

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor: Float get() = animationScale
        }
    )

    private val state = AudioPlaybackState(
        isActive = true,
        bookId = "first",
        bookTitle = "回声书",
        chapterTitle = "启程",
        paragraphs = listOf("第一段正文"),
        playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
        audioPositionMs = 42_000,
        audioDurationMs = 120_000
    )

    @Test
    fun oneArtworkPersistsDuringExpansionAndCapsuleActionsAreReachable() {
        compose.setContent {
            MaterialTheme {
                FloatingAudioOrbOverlay(
                    state = state.copy(isBuffering = true),
                    bottomReservedHeight = 64.dp,
                    onOpenPlayer = {},
                    onTogglePlayPause = {},
                    onClose = {}
                )
            }
        }

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("floating_audio_orb").performClick()
        compose.mainClock.advanceTimeBy(96)
        val mid = compose.onNodeWithTag("floating_audio_orb_expanded").getUnclippedBoundsInRoot()
        assertTrue(mid.right - mid.left > 58.dp && mid.right - mid.left < 324.dp)
        compose.onAllNodesWithTag("floating_orb_artwork", useUnmergedTree = true).assertCountEquals(1)
        compose.mainClock.autoAdvance = true

        for (tag in listOf("floating_orb_open_player", "floating_orb_play_pause", "floating_orb_collapse", "floating_orb_close")) {
            compose.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("floating_orb_play_pause")
            .assertContentDescriptionEquals("继续听书")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "正在缓冲"))
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Test
    fun capsuleTouchOpensRealPlayerAndBackKeepsLatestIdentityAndPosition() {
        val context = compose.activity.applicationContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val controller = TtsPlaybackController(context, BookRepository(context, db, UserPreferencesRepository(context), McpApiClient()))
        try {
            controller.setStateForTest { state }
            compose.setContent {
                val playback by controller.state.collectAsStateWithLifecycle()
                MaterialTheme {
                    SharedTransitionLayout {
                        val shared = this
                        val nav = rememberNavController()
                        var origin by remember { mutableStateOf<String?>(null) }
                        NavHost(nav, "home", Modifier.fillMaxSize()) {
                            composable(
                                "home",
                                exitTransition = { ExitTransition.KeepUntilTransitionsFinished },
                                popEnterTransition = { EnterTransition.None }
                            ) {
                                FloatingAudioOrbOverlay(
                                    state = playback,
                                    bottomReservedHeight = 64.dp,
                                    sharedElements = PlayerSharedElements(shared, this, origin),
                                    onOpenPlayer = { origin = playback.bookId; nav.navigate("player") },
                                    onTogglePlayPause = {},
                                    onClose = {}
                                )
                            }
                            composable("player", enterTransition = { fadeIn() }, popExitTransition = { fadeOut() }) {
                                AudioPlayerScreen(
                                    controller = controller,
                                    sharedElements = PlayerSharedElements(shared, this, origin),
                                    onCollapse = { nav.popBackStack() },
                                    onViewOriginalText = { _, _, _ -> }
                                )
                            }
                        }
                    }
                }
            }
            compose.onNodeWithTag("floating_audio_orb").performClick()
            val capsule = compose.onNodeWithTag("floating_audio_orb_expanded")
            val dock = capsule.getUnclippedBoundsInRoot()
            compose.onNodeWithTag("floating_orb_open_player").performTouchInput { click(center) }
            compose.onNodeWithTag("player_book_title").assertTextEquals("回声书")
            compose.onNodeWithText("00:42 / 02:00").assertExists()
            compose.onNodeWithTag("player_mode_lyrics").assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
            compose.onNodeWithTag("player_book_title").assertTextEquals("回声书")
            compose.onNodeWithText("第一段正文").assertExists()

            compose.runOnUiThread {
                controller.setStateForTest { it.copy(bookId = "second", bookTitle = "夜航书", audioPositionMs = 15_000) }
            }
            compose.onNodeWithTag("player_book_title").assertTextEquals("夜航书")
            compose.onNodeWithText("00:15 / 02:00").assertExists()
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

            assertEquals(dock, capsule.getUnclippedBoundsInRoot())
            compose.onNodeWithTag("floating_orb_marquee_title", useUnmergedTree = true).assertTextEquals("夜航书")
            assertEquals(15_000L, controller.state.value.audioPositionMs)
        } finally {
            compose.runOnUiThread { controller.stopAndDismiss() }
            db.close()
        }
    }
    @Test
    fun zeroAnimatorScaleSettlesWithUsableControls() {
        animationScale = 0f
        compose.setContent {
            MaterialTheme {
                FloatingAudioOrbOverlay(
                    state = state,
                    bottomReservedHeight = 64.dp,
                    onOpenPlayer = {},
                    onTogglePlayPause = {},
                    onClose = {}
                )
            }
        }

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("floating_audio_orb").performClick()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithTag("floating_orb_open_player").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

}
