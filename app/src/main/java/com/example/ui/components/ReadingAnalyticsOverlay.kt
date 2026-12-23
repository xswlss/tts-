package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.example.data.local.ActivitySessionType
import com.example.data.local.BookEntity
import com.example.data.local.ReadingActivitySessionEntity
import com.example.data.local.TotalStatsSummary
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoOrange
import com.example.ui.theme.TomatoRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

private val ReadingSeriesColor = TomatoRed
private val ListeningSeriesColor = Color(0xFF0EA5A4)
private val LongDwellAmber = Color(0xFFF59E0B)

enum class AnalyticsModeFilter(val label: String) {
    ALL("全部"),
    READING("看书"),
    LISTENING("听书")
}

private data class ChapterDurationBucket(
    val chapterIndex: Int,
    val chapterTitle: String,
    val readingSeconds: Long,
    val listeningSeconds: Long,
    val isLongDwell: Boolean
) {
    val totalSeconds: Long get() = readingSeconds + listeningSeconds
}

@Composable
fun ExpandableReadingAnalyticsOverlay(
    visible: Boolean,
    originBounds: Rect?,
    books: List<BookEntity>,
    allSessions: List<ReadingActivitySessionEntity>,
    totalStats: TotalStatsSummary,
    initialBookId: String? = null,
    onDismiss: () -> Unit
) {
    val progress = remember { Animatable(0f) }
    var keepMounted by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            keepMounted = true
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.86f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        } else if (keepMounted) {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
            )
            keepMounted = false
        }
    }

    if (!keepMounted && !visible) return

    BackHandler(enabled = visible) {
        onDismiss()
    }

    val density = LocalDensity.current
    val densityVal = density.density

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .testTag("analytics_expand_overlay")
    ) {
        val fullWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val fullHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        val startRect = originBounds ?: Rect(
            left = with(density) { 16.dp.toPx() },
            top = with(density) { 64.dp.toPx() },
            right = fullWidthPx - with(density) { 16.dp.toPx() },
            bottom = with(density) { 230.dp.toPx() }
        )
        val startW = startRect.width.coerceAtLeast(120f)
        val startH = startRect.height.coerceAtLeast(120f)

        // 1. Translucent expanding scrim/mask (100% Draw phase — zero recomposition)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val p = progress.value.coerceIn(0f, 1f)
                    if (p > 0.002f) {
                        drawRect(color = Color.Black, alpha = 0.62f * p)
                    }
                }
                .clickable(enabled = visible, onClick = onDismiss)
        )

        // 2. Morphing card surface: laid out ONCE at fullscreen and FLIP-transformed purely in GPU Draw phase!
        // Eliminates 100% of per-frame recomposition & LazyColumn/Canvas re-layout during expand/collapse.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    val curW = lerp(startW, fullWidthPx, p)
                    val curH = lerp(startH, fullHeightPx, p)
                    val sx = (curW / fullWidthPx).coerceAtLeast(0.05f)
                    val sy = (curH / fullHeightPx).coerceAtLeast(0.05f)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = sx
                    scaleY = sy
                    translationX = lerp(startRect.left, 0f, p)
                    translationY = lerp(startRect.top, 0f, p)
                    val cornerPx = lerp(18f, 0f, p) * densityVal
                    if (cornerPx > 0.25f) {
                        shape = CompensatedRoundedShape(cornerPx / sx, cornerPx / sy)
                        clip = true
                    } else {
                        shape = RectangleShape
                        clip = false
                    }
                    shadowElevation = (16f * p * (1f - p * 0.65f)) * densityVal
                }
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Expanded full analytics content fading in purely in Draw phase
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        alpha = ((p - 0.22f) / 0.68f).coerceIn(0f, 1f)
                    }
            ) {
                ReadingAnalyticsDashboardContent(
                    books = books,
                    allSessions = allSessions,
                    totalStats = totalStats,
                    initialBookId = initialBookId,
                    onClose = onDismiss
                )
            }

            // Warm gradient veil fading out cleanly in Draw phase so expansion originates from the hero card
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        alpha = (1f - (p / 0.78f)).coerceIn(0f, 1f)
                    }
                    .background(TomatoGradientBrush)
            )
        }
    }
}

@Composable
private fun ReadingAnalyticsDashboardContent(
    books: List<BookEntity>,
    allSessions: List<ReadingActivitySessionEntity>,
    totalStats: TotalStatsSummary,
    initialBookId: String?,
    onClose: () -> Unit
) {
    // Strictly isolate analytics to ONE chosen book at a time (never mix Book A with Book B)
    val defaultBookId = remember(books, allSessions, initialBookId) {
        when {
            !initialBookId.isNullOrBlank() && books.any { it.id == initialBookId } -> initialBookId
            allSessions.isNotEmpty() -> {
                val recentWithSession = allSessions.first().bookId
                books.firstOrNull { it.id == recentWithSession }?.id ?: books.firstOrNull()?.id
            }
            else -> books.firstOrNull()?.id
        }
    }
    var selectedBookId by remember(defaultBookId) { mutableStateOf(defaultBookId) }
    var modeFilter by remember { mutableStateOf(AnalyticsModeFilter.ALL) }
    var selectedBarIndex by remember(selectedBookId, modeFilter) { mutableIntStateOf(-1) }

    val selectedBook = remember(books, selectedBookId) {
        books.firstOrNull { it.id == selectedBookId } ?: books.firstOrNull()
    }

    // Strict per-book filter: ONLY sessions where session.bookId == selectedBook.id
    val bookSessionsAll = remember(allSessions, selectedBook?.id) {
        val bid = selectedBook?.id ?: return@remember emptyList()
        allSessions.filter { it.bookId == bid }
    }

    val filteredSessions = remember(bookSessionsAll, modeFilter) {
        when (modeFilter) {
            AnalyticsModeFilter.ALL -> bookSessionsAll
            AnalyticsModeFilter.READING -> bookSessionsAll.filter { it.sessionType == ActivitySessionType.READING.name }
            AnalyticsModeFilter.LISTENING -> bookSessionsAll.filter { it.sessionType == ActivitySessionType.LISTENING.name }
        }
    }

    // Compute per-book reading vs listening totals
    val bookReadingSec = remember(bookSessionsAll) {
        bookSessionsAll
            .filter { it.sessionType == ActivitySessionType.READING.name }
            .sumOf { it.durationSeconds }
    }
    val bookListeningSec = remember(bookSessionsAll) {
        bookSessionsAll
            .filter { it.sessionType == ActivitySessionType.LISTENING.name }
            .sumOf { it.durationSeconds }
    }
    val filteredTotalSec = remember(filteredSessions) {
        filteredSessions.sumOf { it.durationSeconds }
    }

    // Build per-chapter duration buckets (with automatic long-dwell detection)
    val chapterBuckets = remember(filteredSessions) {
        if (filteredSessions.isEmpty()) return@remember emptyList()
        val grouped = filteredSessions.groupBy { it.chapterIndex }
        val raw = grouped.entries
            .sortedBy { it.key }
            .map { (chIdx, list) ->
                val title = list.firstOrNull { it.chapterTitle.isNotBlank() }?.chapterTitle ?: "第 ${chIdx + 1} 章"
                val readSec = list.filter { it.sessionType == ActivitySessionType.READING.name }.sumOf { it.durationSeconds }
                val listenSec = list.filter { it.sessionType == ActivitySessionType.LISTENING.name }.sumOf { it.durationSeconds }
                Triple(chIdx, title, readSec to listenSec)
            }
        val avgSec = if (raw.isNotEmpty()) {
            raw.sumOf { it.third.first + it.third.second }.toDouble() / raw.size
        } else {
            0.0
        }
        val longDwellThreshold = if (raw.size >= 2) {
            max(avgSec * 1.6, 120.0)
        } else {
            600.0
        }
        raw.map { (chIdx, title, pair) ->
            val total = pair.first + pair.second
            ChapterDurationBucket(
                chapterIndex = chIdx,
                chapterTitle = title,
                readingSeconds = pair.first,
                listeningSeconds = pair.second,
                isLongDwell = total >= longDwellThreshold
            )
        }
    }

    val avgChapterSec = remember(chapterBuckets) {
        if (chapterBuckets.isEmpty()) 0L
        else chapterBuckets.sumOf { it.totalSeconds } / chapterBuckets.size
    }
    val avgSessionSec = remember(filteredSessions) {
        if (filteredSessions.isEmpty()) 0L
        else filteredSessions.sumOf { it.durationSeconds } / filteredSessions.size
    }
    val longDwellCount = remember(chapterBuckets) { chapterBuckets.count { it.isLongDwell } }
    val longestChapter = remember(chapterBuckets) { chapterBuckets.maxByOrNull { it.totalSeconds } }

    // Chart entrance animation whenever user switches book or reading/listening filter
    val chartAnim = remember { Animatable(0f) }
    val entrance = rememberSecondaryEntranceDriver(durationMs = 480)
    LaunchedEffect(selectedBook?.id, modeFilter, chapterBuckets.size) {
        chartAnim.snapTo(0f)
        chartAnim.animateTo(1f, tween(durationMillis = 560, easing = FastOutSlowInEasing))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
    ) {
        // Warm Gradient Top Header Banner
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(TomatoRed, TomatoOrange)
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.BarChart,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "听读进度与时长档案",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "全书架累计：看书 ${formatCompactDuration(totalStats.totalReadingSeconds)} · 听书 ${formatCompactDuration(totalStats.totalListeningSeconds)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.88f)
                            )
                        }
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .menuButtonMotion(entrance, index = 0, slideOffsetDp = 8.dp, pressedScale = 0.88f)
                            .testTag("analytics_close_button")
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.22f),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "收起时长档案",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Per-Book Strict Isolation Selector Row
                if (books.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(end = 8.dp)
                    ) {
                        items(books, key = { it.id }) { book ->
                            val isSelected = book.id == selectedBook?.id
                            val tabIdx = books.indexOf(book).coerceAtMost(8)
                            Surface(
                                onClick = { selectedBookId = book.id },
                                shape = RoundedCornerShape(18.dp),
                                color = Color.Transparent,
                                modifier = Modifier
                                    .menuButtonMotion(entrance, index = 1 + tabIdx, slideOffsetDp = 8.dp, pressedScale = 0.94f)
                                    .testTag("analytics_book_tab_${book.id}")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(vertical = 6.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (isSelected) Color.White else Color.White.copy(alpha = 0.2f))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = book.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) TomatoRed else Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Scrollable Single-Book Analytics Body
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (selectedBook == null) {
                item {
                    EmptyAnalyticsNotice(
                        title = "书架暂无书籍",
                        subtitle = "导入或同步小说后，这里会自动为每本书独立生成看书与听书统计图表。"
                    )
                }
            } else {
                // Book Scope Banner + Reading/Listening Filter Switch
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "《${selectedBook.title}》专属记录",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "当前进度：第 ${selectedBook.currentChapterIndex + 1} 章 · 第 ${selectedBook.currentPageIndex + 1} 页（仅展示本书数据）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Segmented Mode Filter: 全部 / 看书 / 听书
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AnalyticsModeFilter.entries.forEachIndexed { modeIdx, mode ->
                                    val active = modeFilter == mode
                                    val activeBg = when (mode) {
                                        AnalyticsModeFilter.LISTENING -> ListeningSeriesColor
                                        else -> TomatoRed
                                    }
                                    Surface(
                                        onClick = { modeFilter = mode },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (active) activeBg else Color.Transparent,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .menuButtonMotion(entrance, index = 3 + modeIdx, slideOffsetDp = 10.dp, pressedScale = 0.95f)
                                            .testTag("analytics_mode_${mode.name}")
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center
                                        ) {
                                            if (mode == AnalyticsModeFilter.READING) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                                    contentDescription = null,
                                                    tint = if (active) Color.White else ReadingSeriesColor,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                            } else if (mode == AnalyticsModeFilter.LISTENING) {
                                                Icon(
                                                    imageVector = Icons.Filled.Headphones,
                                                    contentDescription = null,
                                                    tint = if (active) Color.White else ListeningSeriesColor,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                            }
                                            Text(
                                                text = mode.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // KPI Summary Cards + Reading vs Listening Ratio Bar
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AnalyticsKpiTile(
                                    label = when (modeFilter) {
                                        AnalyticsModeFilter.ALL -> "本书总用时"
                                        AnalyticsModeFilter.READING -> "本书看书用时"
                                        AnalyticsModeFilter.LISTENING -> "本书听书用时"
                                    },
                                    value = formatCompactDuration(filteredTotalSec),
                                    accent = if (modeFilter == AnalyticsModeFilter.LISTENING) ListeningSeriesColor else ReadingSeriesColor,
                                    modifier = Modifier.weight(1f)
                                )
                                AnalyticsKpiTile(
                                    label = "平均每章用时",
                                    value = formatCompactDuration(avgChapterSec),
                                    accent = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AnalyticsKpiTile(
                                    label = "最长停留章节",
                                    value = longestChapter?.let {
                                        "第${it.chapterIndex + 1}章 · ${formatCompactDuration(it.totalSeconds)}"
                                    } ?: "暂无",
                                    accent = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                AnalyticsKpiTile(
                                    label = "停留过长提醒",
                                    value = if (longDwellCount > 0) "$longDwellCount 个章节" else "节奏平稳",
                                    accent = if (longDwellCount > 0) LongDwellAmber else Color(0xFF16A34A),
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Reading vs Listening split bar
                            val totalBoth = (bookReadingSec + bookListeningSec).coerceAtLeast(1L)
                            val readRatio = if (bookReadingSec + bookListeningSec == 0L) 0.5f
                            else (bookReadingSec.toFloat() / totalBoth.toFloat()).coerceIn(0f, 1f)

                            Spacer(Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(ReadingSeriesColor)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = "看书 ${formatCompactDuration(bookReadingSec)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(ListeningSeriesColor)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = "听书 ${formatCompactDuration(bookListeningSec)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                if (bookReadingSec + bookListeningSec > 0L) {
                                    if (readRatio > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .weight(readRatio.coerceAtLeast(0.01f))
                                                .fillMaxSize()
                                                .background(ReadingSeriesColor)
                                        )
                                    }
                                    val listenRatio = (1f - readRatio)
                                    if (listenRatio > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .weight(listenRatio.coerceAtLeast(0.01f))
                                                .fillMaxSize()
                                                .background(ListeningSeriesColor)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Auto-Animated Chapter Duration Bar Chart (with average line & long-dwell highlight)
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "章节耗时自动演示图",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    LegendDot(color = ReadingSeriesColor, label = "看书")
                                    LegendDot(color = ListeningSeriesColor, label = "听书")
                                    LegendDot(color = LongDwellAmber, label = "停留过长")
                                }
                            }

                            Spacer(Modifier.height(8.dp))

                            if (chapterBuckets.isEmpty()) {
                                EmptyAnalyticsNotice(
                                    title = "本书暂无${modeFilter.label}耗时数据",
                                    subtitle = "翻开本书阅读或听书数秒后，会自动绘制每章耗时柱状图与平均基准线。"
                                )
                            } else {
                                ChapterDurationBarChart(
                                    buckets = chapterBuckets,
                                    avgSeconds = avgChapterSec,
                                    animFractionProvider = { chartAnim.value },
                                    selectedIndex = selectedBarIndex,
                                    onSelectBar = { idx ->
                                        selectedBarIndex = if (selectedBarIndex == idx) -1 else idx
                                    }
                                )

                                // Interactive inspected chapter detail card
                                val inspected = chapterBuckets.getOrNull(selectedBarIndex)
                                    ?: chapterBuckets.firstOrNull { it.isLongDwell }
                                    ?: chapterBuckets.lastOrNull()
                                if (inspected != null) {
                                    Spacer(Modifier.height(10.dp))
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = inspected.chapterTitle,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "总计 ${formatCompactDuration(inspected.totalSeconds)}（看书 ${formatCompactDuration(inspected.readingSeconds)} · 听书 ${formatCompactDuration(inspected.listeningSeconds)}）",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (inspected.isLongDwell) {
                                                Surface(
                                                    color = LongDwellAmber.copy(alpha = 0.18f),
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Text(
                                                        text = "停留过长",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color(0xFFB45309),
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Single-Book Chronological Reading & Listening Timeline (with Exit Markers & Long Dwell Badges)
                item {
                    Text(
                        text = "时间轨迹记录（共 ${filteredSessions.size} 条）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                if (filteredSessions.isEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            EmptyAnalyticsNotice(
                                title = "暂无单次进出轨迹",
                                subtitle = "每次看书或听书翻章、退出书籍时，都会自动在此记下具体时刻、页码与耗时。"
                            )
                        }
                    }
                } else {
                    items(filteredSessions, key = { it.id }) { session ->
                        val isLongSession = session.durationSeconds >= max(avgSessionSec * 1.7, 180.0)
                        ActivitySessionTimelineRow(
                            session = session,
                            isLongDwell = isLongSession
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChapterDurationBarChart(
    buckets: List<ChapterDurationBucket>,
    avgSeconds: Long,
    animFractionProvider: () -> Float,
    selectedIndex: Int,
    onSelectBar: (Int) -> Unit
) {
    val maxSec = remember(buckets) {
        buckets.maxOfOrNull { it.totalSeconds }?.coerceAtLeast(10L) ?: 10L
    }
    val barWidthDp = 34.dp
    val barSpacingDp = 12.dp
    val chartWidthDp = ((barWidthDp + barSpacingDp) * buckets.size.coerceAtLeast(1) + 16.dp)
    val density = LocalDensity.current
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            Column {
                Canvas(
                    modifier = Modifier
                        .width(chartWidthDp)
                        .height(156.dp)
                        .pointerInput(buckets) {
                            detectTapGestures { offset ->
                                val stepPx = with(density) { (barWidthDp + barSpacingDp).toPx() }
                                val startPx = with(density) { 8.dp.toPx() }
                                val idx = ((offset.x - startPx) / stepPx).toInt()
                                if (idx in buckets.indices) {
                                    onSelectBar(idx)
                                }
                            }
                        }
                ) {
                    val topPad = 18.dp.toPx()
                    val bottomPad = 8.dp.toPx()
                    val plotHeight = (size.height - topPad - bottomPad).coerceAtLeast(24f)
                    val barW = barWidthDp.toPx()
                    val step = (barWidthDp + barSpacingDp).toPx()
                    val startX = 8.dp.toPx()

                    // Subtle horizontal grid lines
                    for (i in 0..3) {
                        val y = topPad + plotHeight * (i / 3f)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1.dp.toPx()
                        )
                    }

                    // Bars (stacked Reading + Listening with smooth growth animation read in DrawScope)
                    val animFraction = animFractionProvider()
                    buckets.forEachIndexed { idx, bucket ->
                        val x = startX + idx * step
                        val totalFrac = (bucket.totalSeconds.toFloat() / maxSec.toFloat()).coerceIn(0.05f, 1f) * animFraction
                        val totalH = plotHeight * totalFrac
                        val baseY = topPad + plotHeight

                        val readRatio = if (bucket.totalSeconds > 0L) {
                            bucket.readingSeconds.toFloat() / bucket.totalSeconds.toFloat()
                        } else {
                            1f
                        }
                        val readH = totalH * readRatio
                        val listenH = totalH - readH

                        if (idx == selectedIndex) {
                            drawRoundRect(
                                color = TomatoRed.copy(alpha = 0.12f),
                                topLeft = Offset(x - 4.dp.toPx(), topPad - 6.dp.toPx()),
                                size = Size(barW + 8.dp.toPx(), plotHeight + 10.dp.toPx()),
                                cornerRadius = CornerRadius(10.dp.toPx())
                            )
                        }

                        // Bottom segment: Reading
                        if (readH > 0.5f) {
                            drawRoundRect(
                                color = ReadingSeriesColor,
                                topLeft = Offset(x, baseY - readH),
                                size = Size(barW, readH),
                                cornerRadius = CornerRadius(6.dp.toPx())
                            )
                        }
                        // Top segment: Listening
                        if (listenH > 0.5f) {
                            drawRoundRect(
                                color = ListeningSeriesColor,
                                topLeft = Offset(x, baseY - readH - listenH),
                                size = Size(barW, listenH),
                                cornerRadius = CornerRadius(6.dp.toPx())
                            )
                        }

                        // Long dwell amber indicator badge dot above the bar
                        if (bucket.isLongDwell && animFraction > 0.6f) {
                            drawCircle(
                                color = LongDwellAmber,
                                radius = 4.5.dp.toPx(),
                                center = Offset(x + barW / 2f, (baseY - totalH - 9.dp.toPx()).coerceAtLeast(6.dp.toPx()))
                            )
                        }
                    }

                    // Dashed average duration reference line
                    if (avgSeconds > 0L) {
                        val avgFrac = (avgSeconds.toFloat() / maxSec.toFloat()).coerceIn(0f, 1f)
                        val avgY = topPad + plotHeight * (1f - avgFrac)
                        drawLine(
                            color = LongDwellAmber,
                            start = Offset(0f, avgY),
                            end = Offset(size.width, avgY),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        )
                    }
                }

                // Chapter index labels underneath bars
                Row(
                    modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(barSpacingDp)
                ) {
                    buckets.forEachIndexed { idx, bucket ->
                        Text(
                            text = "第${bucket.chapterIndex + 1}章",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = if (idx == selectedIndex || bucket.isLongDwell) FontWeight.Bold else FontWeight.Normal,
                            color = when {
                                idx == selectedIndex -> TomatoRed
                                bucket.isLongDwell -> Color(0xFFB45309)
                                else -> labelColor
                            },
                            maxLines = 1,
                            modifier = Modifier
                                .width(barWidthDp)
                                .clickable { onSelectBar(idx) }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "虚线为本章平均耗时（${formatCompactDuration(avgSeconds)}）· 点击任意柱体查看详情",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ActivitySessionTimelineRow(
    session: ReadingActivitySessionEntity,
    isLongDwell: Boolean
) {
    val isListening = session.sessionType == ActivitySessionType.LISTENING.name
    val accent = if (isListening) ListeningSeriesColor else ReadingSeriesColor
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    val startLabel = remember(session.startedAt) { dateFmt.format(Date(session.startedAt)) }
    val endLabel = remember(session.endedAt) { timeFmt.format(Date(session.endedAt)) }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Left Mode Icon Pill
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = accent.copy(alpha = 0.13f),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isListening) Icons.Filled.Headphones else Icons.AutoMirrored.Filled.MenuBook,
                        contentDescription = if (isListening) "听书记录" else "看书记录",
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = session.chapterTitle.ifBlank { "第 ${session.chapterIndex + 1} 章" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatCompactDuration(session.durationSeconds),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }

                Spacer(Modifier.height(4.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "$startLabel → $endLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (isListening) {
                            "听书 · 第 ${session.paragraphIndex + 1} 段"
                        } else {
                            "看书 · 第 ${session.endPage + 1} 页"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (session.exitedBook || isLongDwell) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (session.exitedBook) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = "$endLabel 退出书籍",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (isLongDwell) {
                            Surface(
                                color = LongDwellAmber.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.HourglassTop,
                                        contentDescription = null,
                                        tint = Color(0xFFB45309),
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = "此处停留较长",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFB45309)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsKpiTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .border(
                width = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EmptyAnalyticsNotice(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 22.dp, horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Filled.BarChart,
            contentDescription = null,
            tint = TomatoRed.copy(alpha = 0.45f),
            modifier = Modifier.size(34.dp)
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatCompactDuration(seconds: Long): String {
    if (seconds <= 0L) return "0秒"
    val hours = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hours > 0 -> "${hours}小时${mins}分"
        mins > 0 && secs > 0 -> "${mins}分${secs}秒"
        mins > 0 -> "${mins}分钟"
        else -> "${secs}秒"
    }
}
