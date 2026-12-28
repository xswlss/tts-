package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.CloudTtsModels
import com.example.data.local.PageTurnMode
import com.example.data.repository.BookKeywordSearchResult
import com.example.ui.components.AppMotionSpec
import com.example.ui.components.BookDetailAiSheet
import com.example.ui.components.ReaderActiveHighlightBar
import com.example.ui.components.ReaderBackgroundTextureCanvas
import com.example.ui.components.ReaderFullTextSearchTabContent
import com.example.ui.components.ReaderTypographySheet
import com.example.ui.components.buildHighlightedText
import com.example.ui.components.menuButtonMotion
import com.example.ui.components.pressScaleFeedback
import com.example.ui.components.rememberSecondaryEntranceDriver
import com.example.ui.components.toFontFamily
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoRed
import com.example.ui.viewmodel.ReaderViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class ReaderPageSegment(
    val paragraphIndex: Int,
    val text: String
)

internal data class ReaderHorizontalPage(
    val startParagraphIndex: Int,
    val endParagraphIndex: Int,
    val showChapterTitle: Boolean,
    val segments: List<ReaderPageSegment>
)

internal data class ReaderAvailableViewportPx(
    val hasMeasuredSize: Boolean,
    val effectiveWidthPx: Int,
    val effectiveHeightPx: Int,
    val availableWidthPx: Int,
    val availableHeightPx: Int
)

internal data class ReaderPositionRestoreKey(
    val positionRestoreToken: Int,
    val pageTurnMode: Any,
    val horizontalLayoutKey: Any
)

internal data class ReaderPersistedPosition(
    val positionRestoreToken: Int,
    val paragraphIndex: Int,
    val pageIndex: Int?,
    val scrollOffset: Int
)

internal fun shouldEmitReaderPersistedPosition(
    lastPersistedPosition: ReaderPersistedPosition?,
    candidate: ReaderPersistedPosition
): Boolean = lastPersistedPosition != candidate

internal fun resolveReaderAvailableViewportPx(
    containerSizePx: IntSize,
    fallbackWidthPx: Int,
    fallbackHeightPx: Int,
    statusTopPx: Int,
    navBottomPx: Int,
    horizontalPadPx: Int,
    topPadPx: Int,
    bottomPadPx: Int,
    safetyBufferPx: Int
): ReaderAvailableViewportPx {
    val hasMeasuredSize = containerSizePx.width > 0 && containerSizePx.height > 0
    val effectiveWidthPx = if (hasMeasuredSize) {
        containerSizePx.width
    } else {
        fallbackWidthPx.coerceAtLeast(64)
    }
    val effectiveHeightPx = if (hasMeasuredSize) {
        containerSizePx.height
    } else {
        fallbackHeightPx.coerceAtLeast(64)
    }
    val systemBarDeductionPx = if (hasMeasuredSize) statusTopPx + navBottomPx else 0
    return ReaderAvailableViewportPx(
        hasMeasuredSize = hasMeasuredSize,
        effectiveWidthPx = effectiveWidthPx,
        effectiveHeightPx = effectiveHeightPx,
        availableWidthPx = (effectiveWidthPx - horizontalPadPx * 2).coerceAtLeast(64),
        availableHeightPx = (
            effectiveHeightPx - systemBarDeductionPx - topPadPx - bottomPadPx - safetyBufferPx
        ).coerceAtLeast(64)
    )
}

internal fun buildReaderRestoreKey(
    hasParagraphs: Boolean,
    positionRestoreToken: Int,
    pageTurnMode: Any,
    isHorizontalPaged: Boolean,
    horizontalPages: List<ReaderHorizontalPage>
): ReaderPositionRestoreKey? {
    if (!hasParagraphs || positionRestoreToken <= 0) return null
    return ReaderPositionRestoreKey(
        positionRestoreToken = positionRestoreToken,
        pageTurnMode = pageTurnMode,
        horizontalLayoutKey = if (isHorizontalPaged) horizontalPages else Unit
    )
}

internal fun resolveHorizontalRestoreTargetPage(
    horizontalPages: List<ReaderHorizontalPage>,
    currentParagraphIndex: Int,
    currentPageIndex: Int,
    preferSavedPageIndex: Boolean
): Int {
    if (horizontalPages.isEmpty()) return 0
    val pageByPara = horizontalPages.indexOfLast { it.startParagraphIndex <= currentParagraphIndex }
        .coerceAtLeast(0)
    val targetPage = if (preferSavedPageIndex && currentPageIndex in horizontalPages.indices) {
        val pageEntry = horizontalPages[currentPageIndex]
        if (currentParagraphIndex in pageEntry.startParagraphIndex..pageEntry.endParagraphIndex ||
            pageEntry.segments.isEmpty()
        ) {
            currentPageIndex
        } else {
            pageByPara
        }
    } else {
        pageByPara
    }
    return targetPage.coerceIn(0, horizontalPages.lastIndex)
}

internal fun shouldPersistReaderVerticalPosition(
    isHorizontalPaged: Boolean,
    hasMeasuredSize: Boolean,
    hasParagraphs: Boolean,
    currentRestoreKey: ReaderPositionRestoreKey?,
    restoredKey: ReaderPositionRestoreKey?
): Boolean = !isHorizontalPaged &&
    hasMeasuredSize &&
    hasParagraphs &&
    currentRestoreKey != null &&
    restoredKey == currentRestoreKey

internal fun shouldPersistReaderHorizontalPage(
    isHorizontalPaged: Boolean,
    hasMeasuredSize: Boolean,
    hasParagraphs: Boolean,
    hasHorizontalPages: Boolean,
    currentRestoreKey: ReaderPositionRestoreKey?,
    restoredKey: ReaderPositionRestoreKey?
): Boolean = isHorizontalPaged &&
    hasMeasuredSize &&
    hasParagraphs &&
    hasHorizontalPages &&
    currentRestoreKey != null &&
    restoredKey == currentRestoreKey

private val HORIZONTAL_PAGE_TOP_PADDING = 18.dp
private val HORIZONTAL_PAGE_BOTTOM_PADDING = 42.dp
private val HORIZONTAL_TITLE_BOTTOM_PADDING = 6.dp
private val HORIZONTAL_SAFETY_BUFFER = 6.dp

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun ReaderScreen(
    bookId: String,
    initialChapter: Int? = null,
    initialParagraph: Int? = null,
    viewModel: ReaderViewModel,
    interactionEnabled: Boolean = true,
    onBack: () -> Unit,
    onStartListening: (bookId: String, chapterIndex: Int, paragraphIndex: Int) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    var showMenu by remember { mutableStateOf(false) }
    var showTypographyPanel by remember { mutableStateOf(false) }
    var showTocDrawer by remember { mutableStateOf(false) }
    var tocSelectedTab by remember { mutableIntStateOf(0) }
    var showDetailSheet by remember { mutableStateOf(false) }
    var restoredKey by remember { mutableStateOf<ReaderPositionRestoreKey?>(null) }

    // Auto-read mode state
    var isAutoReading by remember { mutableStateOf(false) }
    var autoReadSpeedLevel by remember { mutableIntStateOf(3) }

    // Jitter-free local drag state for chapter progress slider
    var isDraggingChapterSlider by remember { mutableStateOf(false) }
    var sliderChapterValue by remember { mutableFloatStateOf(uiState.currentChapterIndex.toFloat()) }

    LaunchedEffect(uiState.currentChapterIndex, isDraggingChapterSlider) {
        if (!isDraggingChapterSlider) {
            sliderChapterValue = uiState.currentChapterIndex.toFloat()
        }
    }

    // Apply per-reader window brightness and restore system brightness on exit
    LaunchedEffect(activity, prefs.readerBrightness) {
        val window = activity?.window ?: return@LaunchedEffect
        val lp = window.attributes
        lp.screenBrightness = if (prefs.readerBrightness < 0f) {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        } else {
            prefs.readerBrightness.coerceIn(0.05f, 1.0f)
        }
        window.attributes = lp
    }

    DisposableEffect(activity) {
        onDispose {
            activity?.window?.let { w ->
                val lp = w.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                w.attributes = lp
            }
        }
    }

    BackHandler(enabled = interactionEnabled && (showTocDrawer || showTypographyPanel || isAutoReading)) {
        when {
            showTocDrawer -> showTocDrawer = false
            showTypographyPanel -> showTypographyPanel = false
            isAutoReading -> isAutoReading = false
        }
    }

    LaunchedEffect(bookId, initialChapter, initialParagraph) {
        viewModel.openBook(bookId, initialChapter, initialParagraph)
    }

    DisposableEffect(bookId, activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) viewModel.onExitReader()
        }
    }

    LaunchedEffect(uiState.toastMessage) {
        uiState.toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeToast()
        }
    }

    val theme = prefs.readerThemeMode
    val bgColor = Color(theme.bgHex)
    val textColor = Color(theme.textHex)
    val subTextColor = Color(theme.secondaryTextHex)
    val readerFontFamily = remember(prefs.readerFontStyle) { prefs.readerFontStyle.toFontFamily() }
    val horizontalPaddingDp = prefs.readerHorizontalPaddingDp.coerceIn(10f, 36f).dp
    val paragraphSpacingDp = prefs.readerParagraphSpacingDp.coerceIn(4f, 28f).dp

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 256)
    val baseTextStyle = LocalTextStyle.current
    var containerSizePx by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .onSizeChanged { newSize ->
                if (containerSizePx != newSize) containerSizePx = newSize
            }
    ) {
        // Subtle Canvas texture layer behind reading content
        ReaderBackgroundTextureCanvas(
            texture = prefs.readerBgTexture,
            isDark = theme.isDark
        )

        val isHorizontalPaged = prefs.readerPageTurnMode.isHorizontalPaged
        val configuration = LocalConfiguration.current
        val statusTopPx = WindowInsets.statusBars.getTop(density)
        val navBottomPx = WindowInsets.navigationBars.getBottom(density)
        val horizontalPadPx = with(density) { horizontalPaddingDp.roundToPx() }
        val topPadPx = with(density) { HORIZONTAL_PAGE_TOP_PADDING.roundToPx() }
        val bottomPadPx = with(density) { HORIZONTAL_PAGE_BOTTOM_PADDING.roundToPx() }
        val paraSpacingPx = with(density) { paragraphSpacingDp.roundToPx() }
        val titleBottomPadPx = with(density) { HORIZONTAL_TITLE_BOTTOM_PADDING.roundToPx() }
        val safetyBufferPx = with(density) { HORIZONTAL_SAFETY_BUFFER.roundToPx() }
        val viewportPx = resolveReaderAvailableViewportPx(
            containerSizePx = containerSizePx,
            fallbackWidthPx = with(density) { configuration.screenWidthDp.dp.roundToPx() },
            fallbackHeightPx = with(density) { configuration.screenHeightDp.dp.roundToPx() },
            statusTopPx = statusTopPx,
            navBottomPx = navBottomPx,
            horizontalPadPx = horizontalPadPx,
            topPadPx = topPadPx,
            bottomPadPx = bottomPadPx,
            safetyBufferPx = safetyBufferPx
        )
        val hasMeasuredSize = viewportPx.hasMeasuredSize
        val effectiveWidthPx = viewportPx.effectiveWidthPx
        val effectiveHeightPx = viewportPx.effectiveHeightPx
        val availableWidthPx = viewportPx.availableWidthPx
        val availableHeightPx = viewportPx.availableHeightPx

        val horizontalTitleStyle = remember(baseTextStyle, prefs.readerFontSizeSp, readerFontFamily) {
            baseTextStyle.merge(
                TextStyle(
                    fontFamily = readerFontFamily,
                    fontSize = (prefs.readerFontSizeSp + 3f).sp,
                    lineHeight = (prefs.readerFontSizeSp * 1.45f).sp,
                    fontWeight = FontWeight.Bold
                )
            )
        }
        val horizontalBodyStyle = remember(
            baseTextStyle,
            prefs.readerFontSizeSp,
            prefs.readerLineHeightMultiplier,
            readerFontFamily
        ) {
            baseTextStyle.merge(
                TextStyle(
                    fontFamily = readerFontFamily,
                    fontSize = prefs.readerFontSizeSp.sp,
                    lineHeight = (prefs.readerFontSizeSp * prefs.readerLineHeightMultiplier).sp
                )
            )
        }

        // Pixel-exact pagination using Compose TextMeasurer ONLY when horizontal paged mode is active.
        // In horizontal mode, frame 0 uses effectiveWidthPx/effectiveHeightPx (seeded from window
        // configuration until onSizeChanged reports exact size) so there is zero blank-page flash.
        val horizontalPages = remember(
            isHorizontalPaged,
            uiState.paragraphs,
            uiState.currentChapterTitle,
            prefs.readerFirstLineIndent,
            horizontalTitleStyle,
            horizontalBodyStyle,
            availableWidthPx,
            availableHeightPx,
            titleBottomPadPx,
            paraSpacingPx,
            density.density,
            density.fontScale
        ) {
            if (!isHorizontalPaged) {
                EMPTY_HORIZONTAL_PAGES
            } else {
                paginateHorizontalPages(
                    paragraphs = uiState.paragraphs,
                    chapterTitle = uiState.currentChapterTitle,
                    firstLineIndent = prefs.readerFirstLineIndent,
                    textMeasurer = textMeasurer,
                    titleStyle = horizontalTitleStyle,
                    bodyStyle = horizontalBodyStyle,
                    availableWidthPx = availableWidthPx,
                    availableHeightPx = availableHeightPx,
                    titleBottomPadPx = titleBottomPadPx,
                    paraSpacingPx = paraSpacingPx
                )
            }
        }

        val pagerState = rememberPagerState(pageCount = { horizontalPages.size })
        val currentRestoreKey = buildReaderRestoreKey(
            hasParagraphs = uiState.paragraphs.isNotEmpty(),
            positionRestoreToken = uiState.positionRestoreToken,
            pageTurnMode = prefs.readerPageTurnMode,
            isHorizontalPaged = isHorizontalPaged,
            horizontalPages = horizontalPages
        )
        var lastPersistedPosition by remember { mutableStateOf<ReaderPersistedPosition?>(null) }

        // Restore exact saved position (exact horizontal page OR exact vertical paragraph + pixel scroll offset)
        LaunchedEffect(currentRestoreKey) {
            val key = currentRestoreKey ?: return@LaunchedEffect
            if (!prefs.readerPageTurnMode.isHorizontalPaged) {
                val targetItemIdx = if (uiState.currentParagraphIndex == 0 && uiState.savedScrollOffset == 0) {
                    0
                } else {
                    (uiState.currentParagraphIndex + 1).coerceIn(0, uiState.paragraphs.size)
                }
                listState.scrollToItem(targetItemIdx, uiState.savedScrollOffset.coerceAtLeast(0))
            } else {
                if (horizontalPages.isEmpty()) return@LaunchedEffect
                val targetPage = resolveHorizontalRestoreTargetPage(
                    horizontalPages = horizontalPages,
                    currentParagraphIndex = uiState.currentParagraphIndex,
                    currentPageIndex = uiState.currentPageIndex,
                    preferSavedPageIndex = uiState.preferSavedPageIndex
                )
                pagerState.scrollToPage(targetPage)
            }
            restoredKey = key
        }

        // Persist exact vertical scroll position. Keyed on currentChapterIndex, hasMeasuredSize & currentRestoreKey
        // so chapter/mode switches cancel any pending 300ms debounce immediately and never overwrite new chapter state.
        LaunchedEffect(
            listState,
            prefs.readerPageTurnMode,
            uiState.currentChapterIndex,
            hasMeasuredSize,
            currentRestoreKey
        ) {
            if (prefs.readerPageTurnMode.isHorizontalPaged || !hasMeasuredSize || currentRestoreKey == null) {
                return@LaunchedEffect
            }
            snapshotFlow {
                Pair(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            }.debounce(300).collect { (idx, offset) ->
                if (shouldPersistReaderVerticalPosition(
                        isHorizontalPaged = prefs.readerPageTurnMode.isHorizontalPaged,
                        hasMeasuredSize = hasMeasuredSize,
                        hasParagraphs = uiState.paragraphs.isNotEmpty(),
                        currentRestoreKey = currentRestoreKey,
                        restoredKey = restoredKey
                    )
                ) {
                    val paraIdx = (idx - 1).coerceIn(0, uiState.paragraphs.lastIndex)
                    val candidate = ReaderPersistedPosition(
                        positionRestoreToken = currentRestoreKey.positionRestoreToken,
                        paragraphIndex = paraIdx,
                        pageIndex = null,
                        scrollOffset = offset
                    )
                    if (shouldEmitReaderPersistedPosition(lastPersistedPosition, candidate)) {
                        lastPersistedPosition = candidate
                        viewModel.persistReadingPosition(
                            paragraphIndex = paraIdx,
                            pageIndex = null,
                            scrollOffset = offset
                        )
                    }
                }
            }
        }

        // Persist exact horizontal page index + start paragraph for all 4 horizontal modes
        LaunchedEffect(
            pagerState.currentPage,
            prefs.readerPageTurnMode,
            horizontalPages,
            hasMeasuredSize,
            currentRestoreKey,
            restoredKey
        ) {
            if (shouldPersistReaderHorizontalPage(
                    isHorizontalPaged = prefs.readerPageTurnMode.isHorizontalPaged,
                    hasMeasuredSize = hasMeasuredSize,
                    hasParagraphs = uiState.paragraphs.isNotEmpty(),
                    hasHorizontalPages = horizontalPages.isNotEmpty(),
                    currentRestoreKey = currentRestoreKey,
                    restoredKey = restoredKey
                )
            ) {
                val restoreKey = currentRestoreKey ?: return@LaunchedEffect
                val page = pagerState.currentPage.coerceIn(0, horizontalPages.lastIndex)
                val paraStart = horizontalPages.getOrNull(page)?.startParagraphIndex ?: 0
                val candidate = ReaderPersistedPosition(
                    positionRestoreToken = restoreKey.positionRestoreToken,
                    paragraphIndex = paraStart,
                    pageIndex = page,
                    scrollOffset = 0
                )
                if (shouldEmitReaderPersistedPosition(lastPersistedPosition, candidate)) {
                    lastPersistedPosition = candidate
                    viewModel.persistReadingPosition(
                        paragraphIndex = paraStart,
                        pageIndex = page,
                        scrollOffset = 0
                    )
                }
            }
        }

        // Working Auto-Read driver (smooth vertical scroll OR timed horizontal page turn)
        LaunchedEffect(
            isAutoReading,
            autoReadSpeedLevel,
            prefs.readerPageTurnMode,
            uiState.currentChapterIndex,
            uiState.isLoading,
            horizontalPages.size,
            showMenu,
            showTocDrawer
        ) {
            if (!isAutoReading || uiState.isLoading || showMenu || showTocDrawer || uiState.paragraphs.isEmpty()) {
                return@LaunchedEffect
            }
            val totalChapters = uiState.chapters.size.coerceAtLeast(uiState.book?.totalChapters ?: 1)
            val speedIdx = (autoReadSpeedLevel - 1).coerceIn(0, 4)

            if (!prefs.readerPageTurnMode.isHorizontalPaged) {
                val dpPerSecond = listOf(22f, 36f, 54f, 78f, 112f)[speedIdx]
                val pxPerTick = with(density) { (dpPerSecond / 60f).dp.toPx() }
                while (isActive) {
                    delay(16L)
                    if (!listState.canScrollForward) {
                        delay(900L)
                        if (uiState.currentChapterIndex < totalChapters - 1) {
                            viewModel.nextChapter()
                        } else {
                            isAutoReading = false
                        }
                        break
                    }
                    listState.scrollBy(pxPerTick)
                }
            } else {
                val intervalMs = listOf(9000L, 6600L, 4800L, 3400L, 2200L)[speedIdx]
                while (isActive) {
                    delay(intervalMs)
                    if (pagerState.currentPage < horizontalPages.lastIndex) {
                        val nextPage = pagerState.currentPage + 1
                        if (prefs.readerPageTurnMode == PageTurnMode.NONE) {
                            pagerState.scrollToPage(nextPage)
                        } else {
                            pagerState.animateScrollToPage(nextPage)
                        }
                    } else {
                        if (uiState.currentChapterIndex < totalChapters - 1) {
                            viewModel.nextChapter()
                        } else {
                            isAutoReading = false
                        }
                        break
                    }
                }
            }
        }

        // Main Reading Surface with Classic 3-Zone Tap Gesture
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(prefs.readerPageTurnMode, uiState.currentChapterIndex, horizontalPages.size) {
                    detectTapGestures { offset ->
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val xRatio = offset.x / width
                        when {
                            xRatio in 0.30f..0.70f -> {
                                showMenu = !showMenu
                                if (!showMenu) showTypographyPanel = false
                            }
                            xRatio < 0.30f -> {
                                if (showMenu) {
                                    showMenu = false
                                    showTypographyPanel = false
                                } else if (prefs.readerPageTurnMode.isHorizontalPaged) {
                                    if (pagerState.currentPage > 0) {
                                        val prevPage = pagerState.currentPage - 1
                                        scope.launch {
                                            if (prefs.readerPageTurnMode == PageTurnMode.NONE) {
                                                pagerState.scrollToPage(prevPage)
                                            } else {
                                                pagerState.animateScrollToPage(prevPage)
                                            }
                                        }
                                    } else {
                                        viewModel.previousChapter()
                                    }
                                } else {
                                    scope.launch {
                                        val target = (listState.firstVisibleItemIndex - 4).coerceAtLeast(0)
                                        listState.animateScrollToItem(target)
                                    }
                                }
                            }
                            else -> {
                                if (showMenu) {
                                    showMenu = false
                                    showTypographyPanel = false
                                } else if (prefs.readerPageTurnMode.isHorizontalPaged) {
                                    if (pagerState.currentPage < horizontalPages.lastIndex) {
                                        val nextPage = pagerState.currentPage + 1
                                        scope.launch {
                                            if (prefs.readerPageTurnMode == PageTurnMode.NONE) {
                                                pagerState.scrollToPage(nextPage)
                                            } else {
                                                pagerState.animateScrollToPage(nextPage)
                                            }
                                        }
                                    } else {
                                        viewModel.nextChapter()
                                    }
                                } else {
                                    scope.launch {
                                        val target = (listState.firstVisibleItemIndex + 4)
                                            .coerceAtMost(uiState.paragraphs.size)
                                        listState.animateScrollToItem(target)
                                    }
                                }
                            }
                        }
                    }
                }
        ) {
            if (uiState.isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = TomatoRed)
                        Spacer(Modifier.height(10.dp))
                        Text("正在加载章节正文…", color = subTextColor)
                    }
                }
            } else if (uiState.errorMessage != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = uiState.errorMessage ?: "加载失败",
                        color = textColor,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { viewModel.loadChapter(uiState.currentChapterIndex, 0) },
                        colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                    ) {
                        Text("重新加载")
                    }
                }
            } else if (!prefs.readerPageTurnMode.isHorizontalPaged) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = horizontalPaddingDp,
                        end = horizontalPaddingDp,
                        top = 56.dp,
                        bottom = 64.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(paragraphSpacingDp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        Text(
                            text = uiState.currentChapterTitle,
                            color = textColor,
                            fontFamily = readerFontFamily,
                            fontSize = (prefs.readerFontSizeSp + 4f).sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = (prefs.readerFontSizeSp * 1.45f).sp,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }

                    itemsIndexed(uiState.paragraphs) { paraIndex, para ->
                        val display = if (prefs.readerFirstLineIndent) "\u3000\u3000$para" else para
                        val isTargetPara = uiState.activeHighlightKeyword.isNotBlank() &&
                            paraIndex == uiState.activeHighlightParagraph
                        val rendered = remember(display, uiState.activeHighlightKeyword) {
                            buildHighlightedText(display, uiState.activeHighlightKeyword)
                        }
                        Text(
                            text = rendered,
                            color = textColor,
                            fontFamily = readerFontFamily,
                            fontSize = prefs.readerFontSizeSp.sp,
                            lineHeight = (prefs.readerFontSizeSp * prefs.readerLineHeightMultiplier).sp,
                            modifier = if (isTargetPara) {
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFFFD54F).copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            } else {
                                Modifier.fillMaxWidth()
                            }
                        )
                    }

                    item {
                        Spacer(Modifier.height(20.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.previousChapter() },
                                enabled = uiState.currentChapterIndex > 0,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text("上一章", color = textColor)
                            }
                            Button(
                                onClick = { viewModel.nextChapter() },
                                colors = ButtonDefaults.buttonColors(containerColor = TomatoRed),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text("下一章")
                            }
                        }
                    }
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { pageIdx ->
                    val page = horizontalPages[pageIdx]
                    val pageTurnMode = prefs.readerPageTurnMode
                    val pageZIndex by remember(pageTurnMode, pageIdx, pagerState) {
                        derivedStateOf {
                            when (pageTurnMode) {
                                PageTurnMode.COVER, PageTurnMode.SIMULATION -> {
                                    val offset = (pagerState.currentPage - pageIdx) + pagerState.currentPageOffsetFraction
                                    if (offset >= 0f) 2f else 1f
                                }
                                else -> 0f
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(pageZIndex)
                            .graphicsLayer {
                                val pageOffset = (pagerState.currentPage - pageIdx) + pagerState.currentPageOffsetFraction
                                when (pageTurnMode) {
                                    PageTurnMode.SIMULATION -> {
                                        cameraDistance = 18f * density.density
                                        if (pageOffset < 0f) {
                                            val reveal = (1f + pageOffset).coerceIn(0f, 1f)
                                            translationX = -size.width * pageOffset * 0.22f
                                            scaleX = 0.96f + 0.04f * reveal
                                            scaleY = 0.985f + 0.015f * reveal
                                            alpha = 0.72f + 0.28f * reveal
                                        } else {
                                            transformOrigin = TransformOrigin(0f, 0.5f)
                                            rotationY = -24f * pageOffset.coerceIn(0f, 1f)
                                            shadowElevation = (16.dp.toPx() * pageOffset.coerceIn(0f, 1f))
                                        }
                                    }
                                    PageTurnMode.COVER -> {
                                        if (pageOffset < 0f) {
                                            // Keep incoming page anchored underneath the sliding current page
                                            translationX = -size.width * pageOffset
                                            alpha = (1f + pageOffset * 0.16f).coerceIn(0.84f, 1f)
                                        } else {
                                            shadowElevation = (14.dp.toPx() * pageOffset.coerceIn(0f, 1f))
                                        }
                                    }
                                    else -> Unit
                                }
                            }
                            .background(bgColor)
                    ) {
                        if (pageTurnMode == PageTurnMode.COVER || pageTurnMode == PageTurnMode.SIMULATION) {
                            ReaderBackgroundTextureCanvas(
                                texture = prefs.readerBgTexture,
                                isDark = theme.isDark
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .padding(
                                    start = horizontalPaddingDp,
                                    end = horizontalPaddingDp,
                                    top = HORIZONTAL_PAGE_TOP_PADDING,
                                    bottom = HORIZONTAL_PAGE_BOTTOM_PADDING
                                ),
                            verticalArrangement = Arrangement.spacedBy(paragraphSpacingDp)
                        ) {
                            if (page.showChapterTitle && uiState.currentChapterTitle.isNotBlank()) {
                                Text(
                                    text = uiState.currentChapterTitle,
                                    color = textColor,
                                    style = horizontalTitleStyle,
                                    modifier = Modifier.padding(bottom = HORIZONTAL_TITLE_BOTTOM_PADDING)
                                )
                            }
                            page.segments.forEach { segment ->
                                val isTargetPara = uiState.activeHighlightKeyword.isNotBlank() &&
                                    segment.paragraphIndex == uiState.activeHighlightParagraph
                                val rendered = remember(segment.text, uiState.activeHighlightKeyword) {
                                    buildHighlightedText(segment.text, uiState.activeHighlightKeyword)
                                }
                                Text(
                                    text = rendered,
                                    color = textColor,
                                    style = horizontalBodyStyle,
                                    modifier = if (isTargetPara) {
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFFFFD54F).copy(alpha = 0.16f))
                                    } else {
                                        Modifier.fillMaxWidth()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Minimal Page Progress Footer (no chapter title blocking reading view)
            val total = uiState.chapters.size.coerceAtLeast(uiState.book?.totalChapters ?: 1)
            Text(
                text = if (prefs.readerPageTurnMode.isHorizontalPaged) {
                    "${pagerState.currentPage + 1}/${horizontalPages.size}页 · ${uiState.currentChapterIndex + 1}/$total"
                } else {
                    "第 ${uiState.currentChapterIndex + 1} / $total 章"
                },
                color = subTextColor,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(horizontal = horizontalPaddingDp, vertical = 6.dp)
            )
        }

        // Warm amber eye-care blue-light filter overlay (non-blocking)
        if (prefs.readerEyeCareMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFB74D).copy(alpha = if (theme.isDark) 0.08f else 0.14f))
            )
        }

        // Floating Auto-Read control pill when active
        AnimatedVisibility(
            visible = isAutoReading && !showMenu && !showTocDrawer,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 36.dp)
        ) {
            val speedLabels = listOf("很慢", "稍慢", "适中", "稍快", "极速")
            val speedText = speedLabels[(autoReadSpeedLevel - 1).coerceIn(0, 4)]
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                shadowElevation = 8.dp,
                modifier = Modifier.testTag("reader_auto_read_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { autoReadSpeedLevel = (autoReadSpeedLevel - 1).coerceAtLeast(1) },
                        enabled = autoReadSpeedLevel > 1
                    ) {
                        Icon(Icons.Filled.Remove, contentDescription = "减慢自动阅读速度", modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = "自动阅读 · $speedText",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = TomatoRed,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    IconButton(
                        onClick = { autoReadSpeedLevel = (autoReadSpeedLevel + 1).coerceAtMost(5) },
                        enabled = autoReadSpeedLevel < 5
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "加快自动阅读速度", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = { isAutoReading = false },
                        modifier = Modifier.testTag("reader_auto_read_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Pause,
                            contentDescription = "停止自动阅读",
                            tint = TomatoRed,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Shared single-clock entrance driver whenever reader floating menus open
        val menuEntrance = rememberSecondaryEntranceDriver(triggerKey = showMenu, durationMs = 420)

        // Top Floating Menu (Clean: full-text search folded into TOC drawer)
        AnimatedVisibility(
            visible = showMenu,
            enter = slideInVertically(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) { -it } +
                fadeIn(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
            exit = slideOutVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_ACCEL)) { -it } +
                fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出阅读")
                    }
                    Text(
                        text = uiState.book?.title.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            onStartListening(bookId, uiState.currentChapterIndex, uiState.currentParagraphIndex)
                        },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 1, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_top_listen_button")
                    ) {
                        Icon(Icons.Filled.Headphones, contentDescription = "快捷听书", tint = TomatoRed)
                    }
                    IconButton(
                        onClick = { viewModel.addBookmarkAtCurrent() },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 2, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_bookmark_button")
                    ) {
                        Icon(Icons.Filled.BookmarkAdd, contentDescription = "添加书签")
                    }
                    IconButton(
                        onClick = { showDetailSheet = true },
                        modifier = Modifier
                            .menuButtonMotion(menuEntrance, index = 3, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("reader_detail_button")
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = "书籍详情与AI简评")
                    }
                }
            }
        }

        // Floating Active Keyword Match Navigator (opens TOC drawer directly to 搜全文 tab)
        val activeTotalMatches = uiState.searchResult?.matches?.size ?: 0
        AnimatedVisibility(
            visible = uiState.activeHighlightKeyword.isNotBlank() && activeTotalMatches > 0 && !showMenu && !showTocDrawer,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
        ) {
            ReaderActiveHighlightBar(
                keyword = uiState.activeHighlightKeyword,
                currentMatchNumber = (uiState.activeMatchIndex + 1).coerceIn(1, activeTotalMatches),
                totalMatches = activeTotalMatches,
                onPrevious = { viewModel.stepSearchMatch(-1) },
                onNext = { viewModel.stepSearchMatch(1) },
                onOpenResults = {
                    tocSelectedTab = 2
                    showTocDrawer = true
                },
                onClear = { viewModel.clearSearchHighlight() }
            )
        }

        // Bottom Floating Menu + Upgraded Typography Sheet
        AnimatedVisibility(
            visible = showMenu,
            enter = slideInVertically(tween(250, easing = AppMotionSpec.EMPHASIZED_DECEL)) { it } +
                fadeIn(tween(200, easing = AppMotionSpec.EMPHASIZED_DECEL)),
            exit = slideOutVertically(tween(200, easing = AppMotionSpec.EMPHASIZED_ACCEL)) { it } +
                fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            val totalChapters = uiState.chapters.size.coerceAtLeast(uiState.book?.totalChapters ?: 1)
            val maxChapterIndex = (totalChapters - 1).coerceAtLeast(0)
            val previewChapterIdx = sliderChapterValue.roundToInt().coerceIn(0, maxChapterIndex)
            val previewChapterTitle = uiState.chapters.getOrNull(previewChapterIdx)?.title
                ?.takeIf { it.isNotBlank() }
                ?: "第 ${previewChapterIdx + 1} 章"
            val previewPercent = if (totalChapters <= 1) {
                100
            } else {
                (((previewChapterIdx + 1).toFloat() / totalChapters.toFloat()) * 100f)
                    .roundToInt()
                    .coerceIn(0, 100)
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Smooth floating chapter preview capsule while dragging the progress slider
                AnimatedVisibility(
                    visible = isDraggingChapterSlider && !showTypographyPanel,
                    enter = fadeIn(tween(120)) + slideInVertically { it / 3 },
                    exit = fadeOut(tween(120))
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .padding(horizontal = 24.dp, vertical = 10.dp)
                            .testTag("reader_slider_preview_capsule")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = previewChapterTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.inverseOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "第 ${previewChapterIdx + 1} / $totalChapters 章 · $previewPercent%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.8f)
                            )
                        }
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                    shadowElevation = 10.dp,
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        AnimatedVisibility(
                            visible = showTypographyPanel,
                            enter = expandVertically(tween(240, easing = AppMotionSpec.EMPHASIZED_DECEL)) +
                                fadeIn(tween(200)),
                            exit = shrinkVertically(tween(190, easing = AppMotionSpec.EMPHASIZED_ACCEL)) +
                                fadeOut(tween(140))
                        ) {
                            Column {
                                ReaderTypographySheet(
                                    brightness = prefs.readerBrightness,
                                    eyeCareMode = prefs.readerEyeCareMode,
                                    fontSizeSp = prefs.readerFontSizeSp,
                                    fontStyle = prefs.readerFontStyle,
                                    lineHeight = prefs.readerLineHeightMultiplier,
                                    paragraphSpacingDp = prefs.readerParagraphSpacingDp,
                                    horizontalPaddingDp = prefs.readerHorizontalPaddingDp,
                                    firstLineIndent = prefs.readerFirstLineIndent,
                                    themeMode = prefs.readerThemeMode,
                                    bgTexture = prefs.readerBgTexture,
                                    pageTurnMode = prefs.readerPageTurnMode,
                                    isAutoReading = isAutoReading,
                                    onChangeBrightness = { viewModel.updateReaderTypography(brightness = it) },
                                    onToggleEyeCare = { viewModel.updateReaderTypography(eyeCareMode = it) },
                                    onChangeFontSize = { viewModel.updateReaderTypography(fontSizeSp = it) },
                                    onSelectFontStyle = { viewModel.updateReaderTypography(fontStyle = it) },
                                    onChangeLineHeight = { viewModel.updateReaderTypography(lineHeightMultiplier = it) },
                                    onChangeParagraphSpacing = { viewModel.updateReaderTypography(paragraphSpacingDp = it) },
                                    onChangeHorizontalPadding = { viewModel.updateReaderTypography(horizontalPaddingDp = it) },
                                    onToggleIndent = { viewModel.updateReaderTypography(firstLineIndent = it) },
                                    onResetSpacingDefaults = {
                                        viewModel.updateReaderTypography(
                                            lineHeightMultiplier = 1.65f,
                                            paragraphSpacingDp = 12f,
                                            horizontalPaddingDp = 20f,
                                            firstLineIndent = true
                                        )
                                    },
                                    onSelectTheme = { viewModel.updateReaderTypography(themeMode = it) },
                                    onSelectBgTexture = { viewModel.updateReaderTypography(bgTexture = it) },
                                    onSelectPageTurn = { viewModel.updateReaderTypography(pageTurnMode = it) },
                                    onToggleAutoRead = {
                                        val next = !isAutoReading
                                        isAutoReading = next
                                        if (next) {
                                            showTypographyPanel = false
                                            showMenu = false
                                        }
                                    }
                                )
                                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                            }
                        }

                        // Chapter Progress Row (hidden while typography sheet is open for a cleaner concept layout)
                        AnimatedVisibility(
                            visible = !showTypographyPanel,
                            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = { viewModel.previousChapter() },
                                    enabled = uiState.currentChapterIndex > 0,
                                    modifier = Modifier.menuButtonMotion(
                                        progressProvider = menuEntrance,
                                        index = 0,
                                        enabled = uiState.currentChapterIndex > 0,
                                        slideOffsetDp = 8.dp
                                    )
                                ) {
                                    Text("上一章")
                                }
                                Slider(
                                    value = sliderChapterValue.coerceIn(0f, maxChapterIndex.coerceAtLeast(1).toFloat()),
                                    onValueChange = { newVal ->
                                        isDraggingChapterSlider = true
                                        sliderChapterValue = newVal
                                    },
                                    onValueChangeFinished = {
                                        isDraggingChapterSlider = false
                                        val targetIdx = sliderChapterValue.roundToInt().coerceIn(0, maxChapterIndex)
                                        if (targetIdx != uiState.currentChapterIndex) {
                                            viewModel.loadChapter(targetIdx, 0)
                                        }
                                    },
                                    enabled = totalChapters > 1,
                                    valueRange = 0f..maxChapterIndex.coerceAtLeast(1).toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = TomatoRed,
                                        activeTrackColor = TomatoRed
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("reader_chapter_slider")
                                )
                                TextButton(
                                    onClick = { viewModel.nextChapter() },
                                    enabled = uiState.currentChapterIndex < maxChapterIndex,
                                    modifier = Modifier.menuButtonMotion(
                                        progressProvider = menuEntrance,
                                        index = 1,
                                        enabled = uiState.currentChapterIndex < maxChapterIndex,
                                        slideOffsetDp = 8.dp
                                    )
                                ) {
                                    Text("下一章")
                                }
                            }
                        }

                        // Bottom Action Bar (目录[含搜全文] / 日间夜间 / 排版 / 听书)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            ReaderMenuActionItem(
                                icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                                label = "目录",
                                active = uiState.activeHighlightKeyword.isNotBlank(),
                                onClick = {
                                    showMenu = false
                                    showTypographyPanel = false
                                    tocSelectedTab = 0
                                    showTocDrawer = true
                                },
                                testTag = "reader_toc_button",
                                modifier = Modifier.menuButtonMotion(menuEntrance, index = 2, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                            )
                            ReaderMenuActionItem(
                                icon = if (theme.isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                                label = if (theme.isDark) "日间" else "夜间",
                                onClick = { viewModel.toggleDayNightReaderTheme() },
                                testTag = "reader_day_night_button",
                                modifier = Modifier.menuButtonMotion(menuEntrance, index = 3, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                            )
                            ReaderMenuActionItem(
                                icon = Icons.Filled.TextFields,
                                label = "排版",
                                active = showTypographyPanel,
                                onClick = { showTypographyPanel = !showTypographyPanel },
                                testTag = "reader_typography_button",
                                modifier = Modifier.menuButtonMotion(menuEntrance, index = 4, slideOffsetDp = 12.dp, pressedScale = 0.90f)
                            )
                            Surface(
                                onClick = {
                                    onStartListening(bookId, uiState.currentChapterIndex, uiState.currentParagraphIndex)
                                },
                                shape = RoundedCornerShape(24.dp),
                                color = Color.Transparent,
                                modifier = Modifier
                                    .height(48.dp)
                                    .menuButtonMotion(menuEntrance, index = 5, slideOffsetDp = 12.dp, scaleFrom = 0.88f, pressedScale = 0.92f)
                                    .testTag("reader_bottom_listen_cta")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(24.dp))
                                        .background(TomatoGradientBrush)
                                        .padding(horizontal = 22.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.Headphones,
                                            contentDescription = "听书",
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "听书",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Slide-out TOC, Bookmarks & Folded Full-Text Search Drawer
        AnimatedVisibility(
            visible = showTocDrawer,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable { showTocDrawer = false }
            )
        }

        AnimatedVisibility(
            visible = showTocDrawer,
            enter = slideInHorizontally(tween(280, easing = AppMotionSpec.EMPHASIZED_DECEL)) { -it },
            exit = slideOutHorizontally(tween(220, easing = AppMotionSpec.EMPHASIZED_ACCEL)) { -it }
        ) {
            ReaderTocDrawer(
                bookTitle = uiState.book?.title.orEmpty(),
                chapters = uiState.chapters,
                bookmarks = uiState.bookmarks,
                currentChapterIndex = uiState.currentChapterIndex,
                selectedTab = tocSelectedTab,
                onSelectTab = { tocSelectedTab = it },
                searchQuery = uiState.searchQuery,
                isSearching = uiState.isSearching,
                searchScannedChapters = uiState.searchScannedChapters,
                searchTotalChapters = uiState.searchTotalChapters,
                searchResult = uiState.searchResult,
                onSearchKeyword = { q -> viewModel.searchKeywordInBook(q) },
                onSelectSearchMatch = { globalIdx ->
                    showTocDrawer = false
                    viewModel.jumpToSearchMatch(globalIdx)
                },
                onSelectChapter = { idx ->
                    showTocDrawer = false
                    viewModel.loadChapter(idx, 0)
                },
                onSelectBookmark = { chIdx, paraIdx ->
                    showTocDrawer = false
                    viewModel.loadChapter(chIdx, paraIdx)
                },
                onDeleteBookmark = { viewModel.deleteBookmark(it) },
                onClose = { showTocDrawer = false }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 80.dp)
        )
    }

    if (showDetailSheet) {
        uiState.book?.let { book ->
            BookDetailAiSheet(
                book = book,
                onDismiss = { showDetailSheet = false },
                onReadNow = { showDetailSheet = false },
                onListenNow = {
                    showDetailSheet = false
                    onStartListening(bookId, uiState.currentChapterIndex, uiState.currentParagraphIndex)
                },
                onSaveAiReview = { tags, summary, warnings, rating ->
                    viewModel.updateBookAiReview(tags, summary, warnings, rating)
                }
            )
        }
    }
}

@Composable
private fun ReaderMenuActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) TomatoRed else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) TomatoRed else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ReaderTocDrawer(
    bookTitle: String,
    chapters: List<com.example.data.local.ChapterEntity>,
    bookmarks: List<com.example.data.local.BookmarkEntity>,
    currentChapterIndex: Int,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    searchQuery: String,
    isSearching: Boolean,
    searchScannedChapters: Int,
    searchTotalChapters: Int,
    searchResult: BookKeywordSearchResult?,
    onSearchKeyword: (String) -> Unit,
    onSelectSearchMatch: (Int) -> Unit,
    onSelectChapter: (Int) -> Unit,
    onSelectBookmark: (Int, Int) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onClose: () -> Unit
) {
    var reverseOrder by remember { mutableStateOf(false) }
    var chapterFilterKeyword by remember { mutableStateOf("") }

    val displayedChapters = remember(chapters, reverseOrder, chapterFilterKeyword) {
        val base = if (reverseOrder) chapters.reversed() else chapters
        val q = chapterFilterKeyword.trim()
        if (q.isEmpty()) base else base.filter { it.title.contains(q, ignoreCase = true) }
    }

    val tocListState = rememberLazyListState()
    LaunchedEffect(selectedTab, reverseOrder, chapterFilterKeyword) {
        if (selectedTab == 0 && chapterFilterKeyword.isBlank()) {
            val pos = displayedChapters.indexOfFirst { it.chapterIndex == currentChapterIndex }
            if (pos >= 0) tocListState.scrollToItem((pos - 2).coerceAtLeast(0))
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 12.dp,
        modifier = Modifier
            .fillMaxHeight()
            .fillMaxWidth(0.86f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = bookTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.pressScaleFeedback(pressedScale = 0.88f)
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭目录")
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { onSelectTab(0) },
                    text = { Text("目录 (${chapters.size})", maxLines = 1) },
                    modifier = Modifier.testTag("toc_tab_chapters")
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { onSelectTab(1) },
                    text = { Text("书签 (${bookmarks.size})", maxLines = 1) },
                    modifier = Modifier.testTag("toc_tab_bookmarks")
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { onSelectTab(2) },
                    text = { Text("搜全文", maxLines = 1) },
                    modifier = Modifier.testTag("toc_tab_fulltext_search")
                )
            }

            when (selectedTab) {
                0 -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextField(
                            value = chapterFilterKeyword,
                            onValueChange = { chapterFilterKeyword = it },
                            placeholder = { Text("筛选章节名", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            singleLine = true,
                            shape = RoundedCornerShape(20.dp),
                            colors = TextFieldDefaults.colors(
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { reverseOrder = !reverseOrder },
                            modifier = Modifier.pressScaleFeedback(pressedScale = 0.88f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SwapVert,
                                contentDescription = if (reverseOrder) "切换正序" else "切换倒序",
                                tint = TomatoRed
                            )
                        }
                    }

                    LazyColumn(
                        state = tocListState,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(displayedChapters, key = { _, ch -> ch.chapterIndex }) { _, chapter ->
                            val isCurrent = chapter.chapterIndex == currentChapterIndex
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectChapter(chapter.chapterIndex) }
                                    .background(
                                        if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        else Color.Transparent
                                    )
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = chapter.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) TomatoRed else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (chapter.hasCloudAudio) {
                                    val isQwen3Ch = CloudTtsModels.isQwen3(
                                        chapter.audioTtsModel,
                                        chapter.audioTtsModelLabel,
                                        chapter.audioVoiceLabel
                                    )
                                    val modelShort = CloudTtsModels.shortBadge(
                                        chapter.audioTtsModel,
                                        chapter.audioTtsModelLabel,
                                        chapter.audioVoiceLabel
                                    )
                                    val isLocalAudio = !chapter.audioLocalPath.isNullOrBlank()
                                    val badgeColor = if (isQwen3Ch) Color(0xFF2E7D32) else TomatoRed
                                    Spacer(Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = badgeColor.copy(alpha = 0.12f)
                                    ) {
                                        Text(
                                            text = if (isLocalAudio) "$modelShort · 已下" else modelShort,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = badgeColor,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                if (chapter.isCached) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "已缓存",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }

                1 -> {
                    if (bookmarks.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("暂无书签，点击阅读页顶部书签图标即可收藏", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            itemsIndexed(bookmarks, key = { _, bm -> bm.id }) { _, bm ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectBookmark(bm.chapterIndex, bm.paragraphIndex) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(bm.chapterTitle, style = MaterialTheme.typography.titleSmall, color = TomatoRed)
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = bm.excerpt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "删除书签", modifier = Modifier.size(18.dp))
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            }
                        }
                    }
                }

                else -> {
                    ReaderFullTextSearchTabContent(
                        bookTitle = bookTitle,
                        initialQuery = searchQuery,
                        isSearching = isSearching,
                        scannedChapters = searchScannedChapters,
                        totalChapters = searchTotalChapters,
                        result = searchResult,
                        onSearch = onSearchKeyword,
                        onSelectMatch = onSelectSearchMatch
                    )
                }
            }
        }
    }
}

private val EMPTY_HORIZONTAL_PAGES: List<ReaderHorizontalPage> = listOf(
    ReaderHorizontalPage(
        startParagraphIndex = 0,
        endParagraphIndex = 0,
        showChapterTitle = false,
        segments = emptyList()
    )
)

private fun paginateHorizontalPages(
    paragraphs: List<String>,
    chapterTitle: String,
    firstLineIndent: Boolean,
    textMeasurer: TextMeasurer,
    titleStyle: TextStyle,
    bodyStyle: TextStyle,
    availableWidthPx: Int,
    availableHeightPx: Int,
    titleBottomPadPx: Int,
    paraSpacingPx: Int
): List<ReaderHorizontalPage> {
    if (paragraphs.isEmpty()) {
        return listOf(
            ReaderHorizontalPage(
                startParagraphIndex = 0,
                endParagraphIndex = 0,
                showChapterTitle = chapterTitle.isNotBlank(),
                segments = emptyList()
            )
        )
    }

    val safeWidth = availableWidthPx.coerceAtLeast(64)
    val safeHeight = availableHeightPx.coerceAtLeast(64)
    val widthConstraints = Constraints(maxWidth = safeWidth)

    val titleHeightPx = if (chapterTitle.isNotBlank()) {
        textMeasurer.measure(
            text = AnnotatedString(chapterTitle),
            style = titleStyle,
            constraints = widthConstraints
        ).size.height + titleBottomPadPx
    } else {
        0
    }

    val pages = mutableListOf<ReaderHorizontalPage>()
    var currentSegments = mutableListOf<ReaderPageSegment>()
    var currentPageHasTitle = chapterTitle.isNotBlank()
    var usedHeightPx = titleHeightPx

    fun flushCurrentPage() {
        val startIdx = currentSegments.firstOrNull()?.paragraphIndex ?: 0
        val endIdx = currentSegments.lastOrNull()?.paragraphIndex ?: startIdx
        pages.add(
            ReaderHorizontalPage(
                startParagraphIndex = startIdx,
                endParagraphIndex = endIdx,
                showChapterTitle = currentPageHasTitle,
                segments = currentSegments.toList()
            )
        )
        currentSegments = mutableListOf()
        currentPageHasTitle = false
        usedHeightPx = 0
    }

    paragraphs.forEachIndexed { paraIdx, rawPara ->
        val fullText = if (firstLineIndent) "\u3000\u3000$rawPara" else rawPara
        val layout = textMeasurer.measure(
            text = AnnotatedString(fullText),
            style = bodyStyle,
            constraints = widthConstraints
        )
        val totalParaHeight = layout.size.height
        val hasChildBefore = currentPageHasTitle || currentSegments.isNotEmpty()
        val spacingBefore = if (hasChildBefore) paraSpacingPx else 0

        if (usedHeightPx + spacingBefore + totalParaHeight <= safeHeight) {
            currentSegments.add(ReaderPageSegment(paraIdx, fullText))
            usedHeightPx += spacingBefore + totalParaHeight
        } else {
            val lineCount = layout.lineCount.coerceAtLeast(1)
            var lineStart = 0
            while (lineStart < lineCount) {
                val hasChildNow = currentPageHasTitle || currentSegments.isNotEmpty()
                val gapNow = if (hasChildNow) paraSpacingPx else 0
                val remainingHeight = safeHeight - usedHeightPx - gapNow

                val topY = layout.getLineTop(lineStart)
                var lineEndExclusive = lineStart
                while (lineEndExclusive < lineCount) {
                    val estSliceHeight = ceil(layout.getLineBottom(lineEndExclusive) - topY).toInt()
                    if (estSliceHeight <= remainingHeight) {
                        lineEndExclusive++
                    } else {
                        break
                    }
                }

                if (lineEndExclusive == lineStart) {
                    if (hasChildNow) {
                        flushCurrentPage()
                        continue
                    } else {
                        lineEndExclusive = (lineStart + 1).coerceAtMost(lineCount)
                    }
                }

                val startOffset = layout.getLineStart(lineStart).coerceIn(0, fullText.length)
                var endOffset = layout.getLineEnd(lineEndExclusive - 1, visibleEnd = false)
                    .coerceIn(startOffset, fullText.length)
                var sliceText = fullText.substring(startOffset, endOffset).trimEnd('\n')
                var measuredHeight = if (sliceText.isNotEmpty()) {
                    textMeasurer.measure(
                        text = AnnotatedString(sliceText),
                        style = bodyStyle,
                        constraints = widthConstraints
                    ).size.height
                } else {
                    0
                }

                while (measuredHeight > remainingHeight && lineEndExclusive > lineStart + 1) {
                    lineEndExclusive--
                    endOffset = layout.getLineEnd(lineEndExclusive - 1, visibleEnd = false)
                        .coerceIn(startOffset, fullText.length)
                    sliceText = fullText.substring(startOffset, endOffset).trimEnd('\n')
                    measuredHeight = if (sliceText.isNotEmpty()) {
                        textMeasurer.measure(
                            text = AnnotatedString(sliceText),
                            style = bodyStyle,
                            constraints = widthConstraints
                        ).size.height
                    } else {
                        0
                    }
                }

                if (measuredHeight > remainingHeight && hasChildNow) {
                    flushCurrentPage()
                    continue
                }

                if (sliceText.isNotEmpty()) {
                    currentSegments.add(ReaderPageSegment(paraIdx, sliceText))
                    usedHeightPx += gapNow + measuredHeight
                }

                lineStart = lineEndExclusive
                if (lineStart < lineCount) {
                    flushCurrentPage()
                }
            }
        }
    }

    if (currentSegments.isNotEmpty() || pages.isEmpty()) {
        flushCurrentPage()
    }

    return pages
}
