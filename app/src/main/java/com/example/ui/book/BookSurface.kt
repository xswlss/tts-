package com.example.ui.book

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.example.data.local.BookEntity
import com.example.ui.components.BookCoverCard
import com.example.ui.components.CompensatedRoundedShape
import com.example.ui.motion.FullPose
import com.example.ui.motion.MiniPose
import com.example.ui.motion.SurfaceMotion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Stable
internal class BookAnchors {
    private val bounds = mutableMapOf<String, Rect>()
    var hostBounds: Rect? = null

    operator fun get(bookId: String): Rect? = bounds[bookId]

    fun relativeCoverOrNull(cover: Rect?, hostOverride: Rect? = null): Rect? {
        val host = hostOverride ?: hostBounds
        if (cover == null || cover.width <= 1f || cover.height <= 1f) return null
        if (host != null) {
            if (!cover.overlaps(host)) return null
            return Rect(
                cover.left - host.left,
                cover.top - host.top,
                cover.right - host.left,
                cover.bottom - host.top
            )
        }
        return cover
    }

    fun relativeCover(cover: Rect?, size: Size, hostOverride: Rect? = null): Rect {
        return relativeCoverOrNull(cover, hostOverride)
            ?: Rect(size.width * .36f, size.height * .42f, size.width * .64f, size.height * .58f)
    }

    fun update(bookId: String, rect: Rect) {
        bounds[bookId] = rect
    }

    fun remove(bookId: String, last: Rect?) {
        if (last != null && bounds[bookId] == last) bounds.remove(bookId)
    }
}

internal data class BookSurfaceRequest(
    val book: BookEntity,
    val coverBounds: Rect?,
    val chapter: Int?,
    val paragraph: Int?,
    val showBadges: Boolean,
    val session: Long,
    val fromShelf: Boolean = true,
)

@Stable
internal class BookSurfaceState(val motion: SurfaceMotion, val readerTurn: SurfaceMotion) {
    var request by mutableStateOf<BookSurfaceRequest?>(null)
        private set
    var readerMounted by mutableStateOf(false)
        private set
    var turnAnchor by mutableStateOf<Rect?>(null)
        private set

    val reading: Boolean get() = readerTurn.destination == FullPose
    val readerInteractive: Boolean by derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
        reading && readerTurn.position >= .999f
    }
    val visible: Boolean by derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
        request != null && (motion.position > 0f || motion.destination > 0f)
    }

    fun open(
        book: BookEntity,
        cover: Rect?,
        chapter: Int?,
        paragraph: Int?,
        badges: Boolean,
        reduced: Boolean,
        restoreReader: Boolean = false,
        fromShelf: Boolean = true,
    ) {
        if (request?.book?.id != book.id || !visible || chapter != null || paragraph != null) {
            request = BookSurfaceRequest(book, cover, chapter, paragraph, badges, System.nanoTime(), fromShelf)
            readerMounted = restoreReader || chapter != null || paragraph != null
            turnAnchor = null
            readerTurn.settle(if (readerMounted) FullPose else MiniPose, immediate = true)
        }
        motion.settle(FullPose, reduced)
    }

    fun read(anchor: Rect?, reduced: Boolean) {
        if (reading) return
        if (readerTurn.position == MiniPose) turnAnchor = anchor
        readerMounted = true
        settleTurn(FullPose, reduced)
    }

    fun back(reduced: Boolean) {
        if (reading) settleTurn(MiniPose, reduced)
        else if (readerTurn.position == MiniPose) motion.settle(MiniPose, reduced)
    }

    private fun settleTurn(target: Float, reduced: Boolean) {
        val duration = (BookTurnDuration * abs(target - readerTurn.position)).toInt().coerceAtLeast(1)
        readerTurn.settle(target, reduced, duration, LinearEasing)
    }
}

/** Restores the selected book and settled destination without replaying a turn on recreation. */
@Composable
internal fun rememberBookSurfaceState(books: List<BookEntity>): BookSurfaceState {
    val scope = rememberCoroutineScope()
    val state = remember(scope) { BookSurfaceState(SurfaceMotion(scope), SurfaceMotion(scope)) }
    var bookId by rememberSaveable { mutableStateOf<String?>(null) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf(bookId != null) }

    LaunchedEffect(books, state.request?.session, pending) {
        if (pending) {
            if (state.request != null) {
                pending = false
            } else {
                books.firstOrNull { it.id == bookId }?.let {
                    state.open(it, null, null, null, true, reduced = true, restoreReader = reading)
                    pending = false
                }
            }
        }
    }
    LaunchedEffect(state.visible, state.request?.session, state.reading, pending) {
        if (!pending) {
            bookId = state.request?.book?.id.takeIf { state.visible }
            reading = state.visible && state.reading
        }
    }
    return state
}

/** The shelf anchor and full book panel share a geometric mask. Reader stays mounted inside it. */
@Composable
internal fun BookSurface(
    state: BookSurfaceState,
    anchors: BookAnchors,
    reducedMotion: Boolean,
    bottomReserved: Dp,
    onListen: (String) -> Unit,
    reader: @Composable (BookSurfaceRequest, () -> Unit) -> Unit
) {
    if (!state.visible) return
    val request = state.request ?: return
    val detailScroll = remember(request.session) { ScrollState(0) }
    var surfaceBounds by remember { mutableStateOf<Rect?>(null) }
    var surfaceSizePx by remember { mutableStateOf(IntSize.Zero) }
    var detailCover by remember(request.session) { mutableStateOf<Rect?>(null) }
    var toolbarBounds by remember(request.session) { mutableStateOf<Rect?>(null) }
    val clipOutlinePath = remember { Path() }

    val detailVisible by remember(state) {
        derivedStateOf { state.readerTurn.position < .999f || !state.reading }
    }
    val swipeEnabled by remember(state) {
        derivedStateOf { state.readerTurn.position < .999f }
    }
    val turnActive by remember(state) {
        derivedStateOf { state.readerTurn.position > 0f }
    }
    val turnInFlight by remember(state) {
        derivedStateOf { state.readerTurn.position > 0f && state.readerTurn.position < .999f }
    }
    val readerInteractive by remember(state) {
        derivedStateOf { state.readerInteractive }
    }
    val turnBlockingInput by remember(state) {
        derivedStateOf { state.readerTurn.position > 0f && !state.readerInteractive }
    }

    fun read() = state.read(detailCover, reducedMotion)
    fun listen() {
        if (state.readerTurn.position == MiniPose && !state.reading) onListen(request.book.id)
    }
    BackHandler { state.back(reducedMotion) }

    val resolvedHost = surfaceBounds ?: anchors.hostBounds
    val liveShelfBounds = if (request.fromShelf) anchors[request.book.id] ?: request.coverBounds else request.coverBounds
    val shelfAnchorLocal = anchors.relativeCoverOrNull(liveShelfBounds, resolvedHost)

    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { coords ->
                val bounds = coords.boundsInRoot()
                if (surfaceBounds != bounds) surfaceBounds = bounds
                if (surfaceSizePx != coords.size) surfaceSizePx = coords.size
            }
            .graphicsLayer {
                if (shelfAnchorLocal == null) {
                    val progress = state.motion.position
                    val scale = lerp(0.94f, 1f, progress)
                    scaleX = scale
                    scaleY = scale
                    alpha = progress
                }
            }
            .drawWithContent {
                val progress = state.motion.position
                val origin = shelfAnchorLocal
                if (origin == null || progress >= 0.999f) {
                    drawContent()
                } else {
                    clipOutlinePath.reset()
                    clipOutlinePath.addRoundRect(
                        RoundRect(
                            lerp(origin.left, 0f, progress),
                            lerp(origin.top, 0f, progress),
                            lerp(origin.right, size.width, progress),
                            lerp(origin.bottom, size.height, progress),
                            CornerRadius(14.dp.toPx() * (1f - progress))
                        )
                    )
                    clipPath(clipOutlinePath) { this@drawWithContent.drawContent() }
                }
            }.testTag("book_surface")
    ) {
        val density = LocalDensity.current
        val configuration = LocalConfiguration.current
        val viewport = when {
            surfaceSizePx.width > 0 && surfaceSizePx.height > 0 ->
                Size(surfaceSizePx.width.toFloat(), surfaceSizePx.height.toFloat())
            resolvedHost != null -> resolvedHost.size
            else -> with(density) {
                Size(
                    configuration.screenWidthDp.dp.toPx().coerceAtLeast(1f),
                    configuration.screenHeightDp.dp.toPx().coerceAtLeast(1f),
                )
            }
        }
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val fallbackCoverTop = with(density) { (statusTop + 60.dp).toPx() }
        val coverWidth = with(density) { 144.dp.toPx() }.coerceAtMost(viewport.width.coerceAtLeast(1f))
        val fallback = Rect(
            (viewport.width - coverWidth) / 2f,
            fallbackCoverTop,
            (viewport.width + coverWidth) / 2f,
            fallbackCoverTop + coverWidth / .75f,
        )
        val localToolbarBottom = toolbarBounds
            ?.let { anchors.relativeCoverOrNull(it, resolvedHost)?.bottom }
            ?: with(density) { (statusTop + 48.dp).toPx() }
        val localDetailCover = detailCover?.let { anchors.relativeCoverOrNull(it, resolvedHost) }
        val visibleCoverZone = localDetailCover?.let { rect ->
            val top = maxOf(rect.top, localToolbarBottom)
            val bottom = minOf(rect.bottom, viewport.height)
            if (bottom > top + 1f && rect.right > rect.left + 1f) {
                Rect(rect.left, top, rect.right, bottom)
            } else {
                null
            }
        }
        val measured = state.turnAnchor ?: detailCover
        val turnFrom = measured?.let { anchors.relativeCoverOrNull(it, resolvedHost) } ?: fallback
        val coverCornerPx = with(density) { 8.dp.toPx() }

        if (detailVisible) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                    .clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .clearAndSetSemantics {}
            )
            Column(
                Modifier.fillMaxSize()
                    .bookDetailSwipes(
                        toolbarBottom = localToolbarBottom,
                        coverZone = visibleCoverZone,
                        enabled = swipeEnabled,
                    ) { swipe ->
                        when (swipe) {
                            BookSwipe.Read -> read()
                            BookSwipe.Listen -> listen()
                        }
                    }
                    .then(if (turnActive) Modifier.clearAndSetSemantics {} else Modifier)
                    .statusBarsPadding().navigationBarsPadding().padding(bottom = bottomReserved)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .onGloballyPositioned { toolbarBounds = it.boundsInRoot() }
                        .testTag("book_detail_gesture_handle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { state.back(reducedMotion) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回书架")
                    }
                    Text("右滑阅读 · 封面上滑听书", style = MaterialTheme.typography.labelMedium)
                }
                Column(
                    Modifier.fillMaxWidth().verticalScroll(detailScroll).padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BookCoverCard(
                        request.book.title, request.book.author, request.book.coverUrl, request.book.coverColorSeed,
                        Modifier.width(144.dp)
                            .onGloballyPositioned {
                                if (state.readerTurn.position == 0f || detailCover == null) detailCover = it.boundsInRoot()
                            }
                            .testTag("book_surface_cover")
                            .graphicsLayer {
                                alpha = if (state.readerTurn.position > 0f) 0f else 1f
                                val progress = state.motion.position
                                val source = shelfAnchorLocal
                                if (source != null && progress < 0.999f) {
                                    val targetLeft = localDetailCover?.left ?: ((viewport.width - size.width) / 2f)
                                    val targetTop = localDetailCover?.top ?: fallbackCoverTop
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = lerp(source.width / size.width.coerceAtLeast(1f), 1f, progress)
                                    scaleY = lerp(source.height / size.height.coerceAtLeast(1f), 1f, progress)
                                    translationX = (source.left - targetLeft) * (1f - progress)
                                    translationY = (source.top - targetTop) * (1f - progress)
                                }
                            }
                            .clearAndSetSemantics {},
                        wordCount = request.book.totalWordCount, showWordCountBadge = request.showBadges
                    )
                    Text(request.book.title, style = MaterialTheme.typography.headlineSmall)
                    if (request.book.author.isNotBlank()) Text(request.book.author, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = ::read, modifier = Modifier.fillMaxWidth().testTag("book_surface_read")) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, null, modifier = Modifier.padding(end = 8.dp))
                        Text(if (request.book.currentChapterIndex > 0 || request.book.currentParagraphIndex > 0) "继续阅读" else "开始阅读")
                    }
                    OutlinedButton(
                        onClick = ::listen,
                        modifier = Modifier.fillMaxWidth().testTag("book_surface_listen")
                    ) {
                        Icon(Icons.Filled.Headphones, null, modifier = Modifier.padding(end = 8.dp))
                        Text("听书")
                    }
                    if (request.book.description.isNotBlank()) Text(request.book.description)
                }
            }
        }

        if (state.readerMounted) {
            val pageColor = MaterialTheme.colorScheme.surface
            Box(
                Modifier.fillMaxSize().zIndex(if (!turnActive) -1f else 0f).graphicsLayer {
                    val pose = bookTurnPose(state.readerTurn.position)
                    val sx = lerp(turnFrom.width / size.width.coerceAtLeast(1f), 1f, pose.travel).coerceAtLeast(0.05f)
                    val sy = lerp(turnFrom.height / size.height.coerceAtLeast(1f), 1f, pose.travel).coerceAtLeast(0.05f)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = sx
                    scaleY = sy
                    translationX = turnFrom.left * (1f - pose.travel)
                    translationY = turnFrom.top * (1f - pose.travel)
                    // Legacy near-closed seam suppression; the page is otherwise geometrically revealed.
                    alpha = ((abs(pose.rotationY) - .35f) / 3.65f).coerceIn(0f, 1f)
                    val rPx = coverCornerPx * (1f - pose.travel)
                    if (rPx > 0.25f) {
                        shape = CompensatedRoundedShape(rPx / sx, rPx / sy)
                        clip = true
                    } else {
                        shape = RectangleShape
                        clip = false
                    }
                }.background(pageColor).drawWithContent {
                    drawContent()
                    val pose = bookTurnPose(state.readerTurn.position)
                    val crease = .20f * (1f - pose.travel) * (1f - pose.coverAlpha * .2f)
                    if (crease > .002f) {
                        drawRect(
                            Brush.horizontalGradient(
                                listOf(Color.Black.copy(alpha = crease), Color.Transparent),
                                endX = size.width * .14f
                            ),
                            size = Size(size.width * .14f, size.height),
                        )
                    }
                }.padding(bottom = bottomReserved)
                    .then(if (readerInteractive) Modifier else Modifier.clearAndSetSemantics {})
            ) {
                reader(request) { state.back(reducedMotion) }
            }
        }

        if (turnInFlight) {
            val coverSize = with(density) { turnFrom.width.toDp() to turnFrom.height.toDp() }
            Box(
                Modifier.align(AbsoluteAlignment.TopLeft).requiredSize(coverSize.first, coverSize.second)
                    .graphicsLayer {
                        val pose = bookTurnPose(state.readerTurn.position)
                        val width = lerp(turnFrom.width, viewport.width, pose.travel)
                        val height = lerp(turnFrom.height, viewport.height, pose.travel)
                        val sx = (width / size.width.coerceAtLeast(1f)).coerceAtLeast(0.05f)
                        val sy = (height / size.height.coerceAtLeast(1f)).coerceAtLeast(0.05f)
                        transformOrigin = TransformOrigin(0f, .5f)
                        scaleX = sx
                        scaleY = sy
                        translationX = turnFrom.left * (1f - pose.travel)
                        translationY = turnFrom.top * (1f - pose.travel) + (height - size.height) * .5f
                        rotationY = pose.rotationY
                        cameraDistance = BookTurnCameraDistance * density.density
                        alpha = pose.coverAlpha
                        val rPx = coverCornerPx * (1f - pose.travel)
                        if (rPx > 0.25f) {
                            shape = CompensatedRoundedShape(rPx / sx, rPx / sy)
                            clip = true
                        } else {
                            shape = RectangleShape
                            clip = false
                        }
                    }.drawWithContent {
                        drawContent()
                        val pose = bookTurnPose(state.readerTurn.position)
                        val shade = sin(abs(pose.rotationY).coerceAtMost(90f) * (PI / 180).toFloat()) * .26f
                        drawRect(Color.Black.copy(alpha = shade))
                        drawRect(
                            Brush.horizontalGradient(
                                listOf(Color.White.copy(alpha = shade * .55f), Color.Transparent),
                                endX = 2.5.dp.toPx()
                            ),
                            topLeft = Offset.Zero,
                            size = Size(2.5.dp.toPx(), size.height),
                        )
                    }.testTag("book_turn_hardcover").clearAndSetSemantics {}
            ) {
                BookCoverCard(
                    request.book.title, request.book.author, request.book.coverUrl, request.book.coverColorSeed,
                    Modifier.fillMaxSize(), wordCount = request.book.totalWordCount,
                    showWordCountBadge = request.showBadges,
                    cornerRadius = 0.dp,
                    showShadow = false, preserveAspectRatio = false,
                )
            }
        }
        // Reader stays mounted. During a turn prevent taps from reaching either page,
        // while Back can always reverse from the current angle.
        if (turnBlockingInput) {
            Box(
                Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .clearAndSetSemantics {}
            )
        }
    }
}
