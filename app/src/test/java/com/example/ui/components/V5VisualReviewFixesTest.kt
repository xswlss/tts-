package com.example.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.screens.ReaderHorizontalPage
import com.example.ui.screens.ReaderPageSegment
import com.example.ui.screens.ReaderPersistedPosition
import com.example.ui.screens.ReaderPositionRestoreKey
import com.example.ui.screens.buildReaderRestoreKey
import com.example.ui.screens.resolveHorizontalRestoreTargetPage
import com.example.ui.screens.resolveReaderAvailableViewportPx
import com.example.ui.screens.shouldEmitReaderPersistedPosition
import com.example.ui.screens.shouldPersistReaderHorizontalPage
import com.example.ui.screens.shouldPersistReaderVerticalPosition
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class V5VisualReviewFixesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun slidingSegmentedControlIndicatorRendersOnFrameZeroAndStaysInsideBoundsInLtr() {
        var selected by mutableIntStateOf(0)
        composeRule.setContent {
            MyApplicationTheme {
                Box(modifier = Modifier.padding(16.dp).width(240.dp)) {
                    SlidingSegmentedControl(
                        items = listOf("全部", "未读", "已读"),
                        selectedIndex = selected,
                        onSelect = { selected = it },
                        modifier = Modifier.testTag("seg_control_ltr"),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val containerBounds = composeRule.onNodeWithTag("seg_control_ltr").getUnclippedBoundsInRoot()
        val indicator0 = composeRule.onNodeWithTag("segmented_control_indicator").getUnclippedBoundsInRoot()
        assertTrue(
            "LTR index=0 indicator must have positive width and stay within container: container=$containerBounds indicator=$indicator0",
            indicator0.right > indicator0.left &&
                indicator0.left >= containerBounds.left - 1.dp &&
                indicator0.right <= containerBounds.right + 1.dp,
        )

        composeRule.runOnIdle { selected = 2 }
        composeRule.waitForIdle()
        val indicator2 = composeRule.onNodeWithTag("segmented_control_indicator").getUnclippedBoundsInRoot()
        assertTrue(
            "LTR index=2 indicator must shift right and stay inside container: container=$containerBounds indicator0=$indicator0 indicator2=$indicator2",
            indicator2.left > indicator0.left &&
                indicator2.right <= containerBounds.right + 1.dp,
        )
    }

    @Test
    fun slidingSegmentedControlIndicatorStaysInsideBoundsAndMovesLeftInRtl() {
        var selected by mutableIntStateOf(0)
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    Box(modifier = Modifier.padding(16.dp).width(240.dp)) {
                        SlidingSegmentedControl(
                            items = listOf("一", "二", "三"),
                            selectedIndex = selected,
                            onSelect = { selected = it },
                            modifier = Modifier.testTag("seg_control_rtl"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val containerBounds = composeRule.onNodeWithTag("seg_control_rtl").getUnclippedBoundsInRoot()
        val indicator0 = composeRule.onNodeWithTag("segmented_control_indicator").getUnclippedBoundsInRoot()
        assertTrue(
            "RTL index=0 indicator must align at right edge inside container: container=$containerBounds indicator0=$indicator0",
            indicator0.left >= containerBounds.left - 1.dp &&
                indicator0.right <= containerBounds.right + 1.dp,
        )

        composeRule.runOnIdle { selected = 1 }
        composeRule.waitForIdle()
        val indicator1 = composeRule.onNodeWithTag("segmented_control_indicator").getUnclippedBoundsInRoot()
        assertTrue(
            "RTL index=1 indicator must move LEFT (not fly off right edge!) and stay inside container: container=$containerBounds indicator0=$indicator0 indicator1=$indicator1",
            indicator1.left < indicator0.left &&
                indicator1.left >= containerBounds.left - 1.dp &&
                indicator1.right <= containerBounds.right + 1.dp,
        )

        composeRule.runOnIdle { selected = 2 }
        composeRule.waitForIdle()
        val indicator2 = composeRule.onNodeWithTag("segmented_control_indicator").getUnclippedBoundsInRoot()
        assertTrue(
            "RTL index=2 indicator must move further left and stay inside container: container=$containerBounds indicator1=$indicator1 indicator2=$indicator2",
            indicator2.left < indicator1.left &&
                indicator2.left >= containerBounds.left - 1.dp &&
                indicator2.right <= containerBounds.right + 1.dp,
        )
    }

    @Test
    fun readerViewportAvoidsDoubleSystemBarDeductionAndBlocksUnmeasuredPersistence() {
        val unmeasured = resolveReaderAvailableViewportPx(
            containerSizePx = IntSize.Zero,
            fallbackWidthPx = 1080,
            fallbackHeightPx = 2200,
            statusTopPx = 80,
            navBottomPx = 120,
            horizontalPadPx = 40,
            topPadPx = 36,
            bottomPadPx = 84,
            safetyBufferPx = 12
        )
        val partialWidthOnly = resolveReaderAvailableViewportPx(
            containerSizePx = IntSize(1080, 0),
            fallbackWidthPx = 1080,
            fallbackHeightPx = 2200,
            statusTopPx = 80,
            navBottomPx = 120,
            horizontalPadPx = 40,
            topPadPx = 36,
            bottomPadPx = 84,
            safetyBufferPx = 12
        )
        val measured = resolveReaderAvailableViewportPx(
            containerSizePx = IntSize(1080, 2400),
            fallbackWidthPx = 1080,
            fallbackHeightPx = 2200,
            statusTopPx = 80,
            navBottomPx = 120,
            horizontalPadPx = 40,
            topPadPx = 36,
            bottomPadPx = 84,
            safetyBufferPx = 12
        )

        assertFalse(unmeasured.hasMeasuredSize)
        assertFalse(partialWidthOnly.hasMeasuredSize)
        assertTrue(measured.hasMeasuredSize)
        assertEquals(measured.availableWidthPx, unmeasured.availableWidthPx)
        assertEquals(measured.availableHeightPx, unmeasured.availableHeightPx)
        assertEquals(2200 - 36 - 84 - 12, unmeasured.availableHeightPx)

        val pages = listOf(
            ReaderHorizontalPage(0, 2, true, listOf(ReaderPageSegment(0, "a")))
        )
        val restoreKey = buildReaderRestoreKey(
            hasParagraphs = true,
            positionRestoreToken = 1,
            pageTurnMode = "SLIDE",
            isHorizontalPaged = true,
            horizontalPages = pages
        )
        assertFalse(
            shouldPersistReaderHorizontalPage(
                isHorizontalPaged = true,
                hasMeasuredSize = unmeasured.hasMeasuredSize,
                hasParagraphs = true,
                hasHorizontalPages = true,
                currentRestoreKey = restoreKey,
                restoredKey = restoreKey
            )
        )
        assertFalse(
            shouldPersistReaderVerticalPosition(
                isHorizontalPaged = false,
                hasMeasuredSize = partialWidthOnly.hasMeasuredSize,
                hasParagraphs = true,
                currentRestoreKey = restoreKey,
                restoredKey = restoreKey
            )
        )
    }

    @Test
    fun readerRestoreKeyBlocksStaleWriteAcrossSameSizeReflowModeSwitchAndPreservesHistory() {
        val pagesBefore = listOf(
            ReaderHorizontalPage(0, 3, true, listOf(ReaderPageSegment(0, "p0-3"))),
            ReaderHorizontalPage(4, 7, false, listOf(ReaderPageSegment(4, "p4-7")))
        )
        val pagesAfterSameSizeReflow = listOf(
            ReaderHorizontalPage(0, 1, true, listOf(ReaderPageSegment(0, "p0-1"))),
            ReaderHorizontalPage(2, 7, false, listOf(ReaderPageSegment(2, "p2-7")))
        )

        val keyBefore = buildReaderRestoreKey(
            hasParagraphs = true,
            positionRestoreToken = 1,
            pageTurnMode = "SLIDE",
            isHorizontalPaged = true,
            horizontalPages = pagesBefore
        )
        val keyAfterReflow = buildReaderRestoreKey(
            hasParagraphs = true,
            positionRestoreToken = 1,
            pageTurnMode = "SLIDE",
            isHorizontalPaged = true,
            horizontalPages = pagesAfterSameSizeReflow
        )
        val verticalKey = buildReaderRestoreKey(
            hasParagraphs = true,
            positionRestoreToken = 1,
            pageTurnMode = "VERTICAL",
            isHorizontalPaged = false,
            horizontalPages = emptyList()
        )

        assertNotEquals(keyBefore, keyAfterReflow)
        assertNotEquals(verticalKey, keyBefore)
        assertFalse(
            shouldPersistReaderHorizontalPage(
                isHorizontalPaged = true,
                hasMeasuredSize = true,
                hasParagraphs = true,
                hasHorizontalPages = true,
                currentRestoreKey = keyAfterReflow,
                restoredKey = keyBefore
            )
        )
        assertFalse(
            shouldPersistReaderHorizontalPage(
                isHorizontalPaged = true,
                hasMeasuredSize = true,
                hasParagraphs = true,
                hasHorizontalPages = true,
                currentRestoreKey = keyBefore,
                restoredKey = verticalKey
            )
        )

        assertEquals(
            1,
            resolveHorizontalRestoreTargetPage(
                horizontalPages = pagesAfterSameSizeReflow,
                currentParagraphIndex = 3,
                currentPageIndex = 0,
                preferSavedPageIndex = true
            )
        )
        assertEquals(
            1,
            resolveHorizontalRestoreTargetPage(
                horizontalPages = pagesBefore,
                currentParagraphIndex = 5,
                currentPageIndex = 0,
                preferSavedPageIndex = false
            )
        )

        val multiPageParagraph = listOf(
            ReaderHorizontalPage(0, 1, true, listOf(ReaderPageSegment(0, "p0-1"))),
            ReaderHorizontalPage(2, 2, false, listOf(ReaderPageSegment(2, "p2-part1"))),
            ReaderHorizontalPage(2, 2, false, listOf(ReaderPageSegment(2, "p2-part2"))),
            ReaderHorizontalPage(3, 4, false, listOf(ReaderPageSegment(3, "p3-4")))
        )
        assertEquals(
            1,
            resolveHorizontalRestoreTargetPage(
                horizontalPages = multiPageParagraph,
                currentParagraphIndex = 2,
                currentPageIndex = 1,
                preferSavedPageIndex = true
            )
        )
    }

    @Test
    fun readerHorizontalRestoreBlocksStalePageZeroAndReflowWritesInCompose() {
        val initialPages = listOf(
            ReaderHorizontalPage(0, 2, true, listOf(ReaderPageSegment(0, "p0-2"))),
            ReaderHorizontalPage(3, 5, false, listOf(ReaderPageSegment(3, "p3-5"))),
            ReaderHorizontalPage(6, 8, false, listOf(ReaderPageSegment(6, "p6-8")))
        )
        val sameSizeReflowPages = listOf(
            ReaderHorizontalPage(0, 1, true, listOf(ReaderPageSegment(0, "p0-1"))),
            ReaderHorizontalPage(2, 2, false, listOf(ReaderPageSegment(2, "p2"))),
            ReaderHorizontalPage(3, 8, false, listOf(ReaderPageSegment(3, "p3-8")))
        )

        var isHorizontal by mutableStateOf(false)
        var mode by mutableStateOf("VERTICAL")
        var pages by mutableStateOf(emptyList<ReaderHorizontalPage>())
        var currentParagraph by mutableIntStateOf(5)
        var currentPage by mutableIntStateOf(0)
        var preferSavedPage by mutableStateOf(false)
        val hasMeasuredSize by mutableStateOf(true)
        val persisted = mutableListOf<Pair<Int, Int>>()

        composeRule.setContent {
            var restoredKey by remember { mutableStateOf<ReaderPositionRestoreKey?>(null) }
            var lastPersistedPosition by remember { mutableStateOf<ReaderPersistedPosition?>(null) }
            val pagerState = rememberPagerState(pageCount = { pages.size })
            val currentRestoreKey = buildReaderRestoreKey(
                hasParagraphs = true,
                positionRestoreToken = 1,
                pageTurnMode = mode,
                isHorizontalPaged = isHorizontal,
                horizontalPages = pages
            )

            if (isHorizontal) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.size(240.dp, 400.dp)
                ) {
                    Box(modifier = Modifier.size(240.dp, 400.dp))
                }
            }

            LaunchedEffect(currentRestoreKey) {
                val key = currentRestoreKey ?: return@LaunchedEffect
                if (isHorizontal) {
                    if (pages.isEmpty()) return@LaunchedEffect
                    val targetPage = resolveHorizontalRestoreTargetPage(
                        horizontalPages = pages,
                        currentParagraphIndex = currentParagraph,
                        currentPageIndex = currentPage,
                        preferSavedPageIndex = preferSavedPage
                    )
                    pagerState.scrollToPage(targetPage)
                }
                restoredKey = key
            }

            LaunchedEffect(
                pagerState.currentPage,
                mode,
                pages,
                hasMeasuredSize,
                currentRestoreKey,
                restoredKey
            ) {
                if (shouldPersistReaderHorizontalPage(
                        isHorizontalPaged = isHorizontal,
                        hasMeasuredSize = hasMeasuredSize,
                        hasParagraphs = true,
                        hasHorizontalPages = pages.isNotEmpty(),
                        currentRestoreKey = currentRestoreKey,
                        restoredKey = restoredKey
                    )
                ) {
                    val restoreKey = currentRestoreKey ?: return@LaunchedEffect
                    val page = pagerState.currentPage.coerceIn(0, pages.lastIndex)
                    val paraStart = pages[page].startParagraphIndex
                    val candidate = ReaderPersistedPosition(
                        positionRestoreToken = restoreKey.positionRestoreToken,
                        paragraphIndex = paraStart,
                        pageIndex = page,
                        scrollOffset = 0
                    )
                    if (shouldEmitReaderPersistedPosition(lastPersistedPosition, candidate)) {
                        lastPersistedPosition = candidate
                        persisted += paraStart to page
                        currentParagraph = paraStart
                        currentPage = page
                        preferSavedPage = true
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertTrue(persisted.isEmpty())

        composeRule.runOnIdle {
            isHorizontal = true
            mode = "SLIDE"
            pages = initialPages
        }
        composeRule.waitForIdle()
        assertEquals(listOf(3 to 1), persisted)

        composeRule.runOnIdle {
            pages = sameSizeReflowPages
        }
        composeRule.waitForIdle()
        assertEquals(listOf(3 to 1, 3 to 2), persisted)
    }
}
