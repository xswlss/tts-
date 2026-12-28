package com.example.ui.symbols

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class MorphingSymbol {
    PLAY_PAUSE,
    EXPAND_COLLAPSE,
    SEARCH_BACK,
    ADD_DONE,
    BOOKMARK,
    TASK_PROGRESS,
    SELECTED,
}

internal const val ICON_VIEWPORT_SIZE = 24f
internal const val DEFAULT_STROKE_WIDTH = 2f
internal const val DEFAULT_MORPH_DURATION_MS = 180
internal const val INDETERMINATE_ARC_FRACTION = 0.28f

private const val SELECTED_CIRCLE_SEGMENTS = 16
private const val TASK_ARC_SEGMENTS = 24

internal data class IconPoint(
    val x: Float,
    val y: Float,
)

internal enum class IconPathStyle {
    FILL,
    STROKE,
}

internal data class IconCubicSegment(
    val control1: IconPoint,
    val control2: IconPoint,
    val end: IconPoint,
)

internal data class IconPathGeometry(
    val points: List<IconPoint>,
    val closed: Boolean,
    val style: IconPathStyle,
    val strokeWidth: Float = DEFAULT_STROKE_WIDTH,
    val cubics: List<IconCubicSegment> = emptyList(),
)

internal data class IconGeometry(
    val paths: List<IconPathGeometry>,
)

@VisibleForTesting
internal var morphingIconCompositionProbe: ((MorphingSymbol) -> Unit)? = null

@Composable
fun MorphingIcon(
    symbol: MorphingSymbol,
    active: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    reducedMotion: Boolean = false,
    gestureProgress: Float? = null,
    taskProgress: Float? = null,
    onProgressChanged: ((Float) -> Unit)? = null,
) {
    morphingIconCompositionProbe?.invoke(symbol)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val hasFiniteGesture = gestureProgress != null && gestureProgress.isFinite()
    val targetProgress = if (hasFiniteGesture) {
        sanitizeProgress(gestureProgress)
    } else if (active) {
        1f
    } else {
        0f
    }

    val animatedProgressState = animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = tween(
            durationMillis = if (reducedMotion || hasFiniteGesture) 0 else DEFAULT_MORPH_DURATION_MS,
            easing = FastOutSlowInEasing,
        ),
        label = "MorphingIconProgress",
    )

    if (onProgressChanged != null) {
        val currentOnProgressChanged = androidx.compose.runtime.rememberUpdatedState(onProgressChanged)
        val currentActive = androidx.compose.runtime.rememberUpdatedState(active)
        val currentReducedMotion = androidx.compose.runtime.rememberUpdatedState(reducedMotion)
        val currentGestureProgress = androidx.compose.runtime.rememberUpdatedState(gestureProgress)
        androidx.compose.runtime.LaunchedEffect(Unit) {
            androidx.compose.runtime.snapshotFlow {
                resolveMorphProgress(
                    active = currentActive.value,
                    animatedProgress = animatedProgressState.value,
                    reducedMotion = currentReducedMotion.value,
                    gestureProgress = currentGestureProgress.value,
                )
            }.collect { currentOnProgressChanged.value(it) }
        }
    }

    val mirrorHorizontally = shouldMirrorSymbol(symbol, isRtl)
    val scratchPath = remember { Path() }

    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            this.role = Role.Image
        }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .then(semanticsModifier)
            .size(24.dp),
    ) {
        val resolvedProgress = resolveMorphProgress(
            active = active,
            animatedProgress = animatedProgressState.value,
            reducedMotion = reducedMotion,
            gestureProgress = gestureProgress,
        )
        if (symbol == MorphingSymbol.SEARCH_BACK) {
            drawSearchBackDirect(
                progress = resolvedProgress,
                tint = tint,
                mirrorHorizontally = mirrorHorizontally,
                scratchPath = scratchPath,
            )
        } else {
            val geometry = computeSymbolGeometry(
                symbol = symbol,
                progress = resolvedProgress,
                taskProgress = taskProgress,
                mirrorHorizontally = mirrorHorizontally,
            )
            drawIconGeometry(geometry = geometry, tint = tint, scratchPath = scratchPath)
        }
    }
}

internal fun DrawScope.drawSearchBackDirect(
    progress: Float,
    tint: Color,
    mirrorHorizontally: Boolean = false,
    scratchPath: Path = Path(),
) {
    val p = sanitizeProgress(progress)
    val scaleX = size.width / ICON_VIEWPORT_SIZE
    val scaleY = size.height / ICON_VIEWPORT_SIZE
    val strokeScale = minOf(scaleX, scaleY)
    val stroke = Stroke(
        width = searchBackStrokeWidth(p) * strokeScale,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
    )

    val poses = SearchCrescentFoldPoses
    var nextIdx = 1
    while (nextIdx < poses.size && poses[nextIdx].progress < p) {
        nextIdx++
    }
    if (nextIdx >= poses.size) nextIdx = poses.size - 1
    val startPose = poses[nextIdx - 1]
    val endPose = poses[nextIdx]
    val span = endPose.progress - startPose.progress
    val fraction = if (span > 0f) ((p - startPose.progress) / span).coerceIn(0f, 1f) else 1f

    val pathCount = startPose.paths.size
    for (pathIdx in 0 until pathCount) {
        val a = startPose.paths[pathIdx]
        val b = endPose.paths[pathIdx]
        scratchPath.reset()
        val sx = a.start.x + (b.start.x - a.start.x) * fraction
        val sy = a.start.y + (b.start.y - a.start.y) * fraction
        val startX = if (mirrorHorizontally) ICON_VIEWPORT_SIZE - sx else sx
        scratchPath.moveTo(startX * scaleX, sy * scaleY)

        val segCount = a.cubics.size
        for (segIdx in 0 until segCount) {
            val segA = a.cubics[segIdx]
            val segB = b.cubics[segIdx]
            val c1xRaw = segA.control1.x + (segB.control1.x - segA.control1.x) * fraction
            val c1y = segA.control1.y + (segB.control1.y - segA.control1.y) * fraction
            val c2xRaw = segA.control2.x + (segB.control2.x - segA.control2.x) * fraction
            val c2y = segA.control2.y + (segB.control2.y - segA.control2.y) * fraction
            val exRaw = segA.end.x + (segB.end.x - segA.end.x) * fraction
            val ey = segA.end.y + (segB.end.y - segA.end.y) * fraction
            val c1x = if (mirrorHorizontally) ICON_VIEWPORT_SIZE - c1xRaw else c1xRaw
            val c2x = if (mirrorHorizontally) ICON_VIEWPORT_SIZE - c2xRaw else c2xRaw
            val ex = if (mirrorHorizontally) ICON_VIEWPORT_SIZE - exRaw else exRaw
            scratchPath.cubicTo(
                c1x * scaleX,
                c1y * scaleY,
                c2x * scaleX,
                c2y * scaleY,
                ex * scaleX,
                ey * scaleY,
            )
        }
        drawPath(
            path = scratchPath,
            color = tint,
            style = stroke,
        )
    }
}

internal fun DrawScope.drawIconGeometry(
    geometry: IconGeometry,
    tint: Color,
    scratchPath: Path = Path(),
) {
    val scaleX = size.width / ICON_VIEWPORT_SIZE
    val scaleY = size.height / ICON_VIEWPORT_SIZE
    val strokeScale = minOf(scaleX, scaleY)

    for (iconPath in geometry.paths) {
        if (iconPath.points.isEmpty()) continue
        scratchPath.reset()
        val first = iconPath.points.first()
        scratchPath.moveTo(first.x * scaleX, first.y * scaleY)
        if (iconPath.cubics.isNotEmpty()) {
            for (segment in iconPath.cubics) {
                scratchPath.cubicTo(
                    segment.control1.x * scaleX,
                    segment.control1.y * scaleY,
                    segment.control2.x * scaleX,
                    segment.control2.y * scaleY,
                    segment.end.x * scaleX,
                    segment.end.y * scaleY,
                )
            }
        } else {
            for (index in 1 until iconPath.points.size) {
                val point = iconPath.points[index]
                scratchPath.lineTo(point.x * scaleX, point.y * scaleY)
            }
        }
        if (iconPath.closed) {
            scratchPath.close()
        }
        when (iconPath.style) {
            IconPathStyle.FILL -> drawPath(
                path = scratchPath,
                color = tint,
                style = Fill,
            )
            IconPathStyle.STROKE -> drawPath(
                path = scratchPath,
                color = tint,
                style = Stroke(
                    width = iconPath.strokeWidth * strokeScale,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

internal fun sanitizeProgress(
    value: Float?,
    fallback: Float = 0f,
): Float {
    val safeFallback = if (fallback.isFinite()) fallback.coerceIn(0f, 1f) else 0f
    if (value == null || !value.isFinite()) return safeFallback
    return value.coerceIn(0f, 1f)
}

internal fun resolveMorphProgress(
    active: Boolean,
    animatedProgress: Float,
    reducedMotion: Boolean,
    gestureProgress: Float?,
): Float {
    if (gestureProgress != null && gestureProgress.isFinite()) {
        return sanitizeProgress(gestureProgress)
    }
    val endpoint = if (active) 1f else 0f
    if (reducedMotion) {
        return endpoint
    }
    return sanitizeProgress(animatedProgress, fallback = endpoint)
}

internal fun resolveTaskSweepFraction(taskProgress: Float?): Float {
    if (taskProgress == null || !taskProgress.isFinite()) {
        return INDETERMINATE_ARC_FRACTION
    }
    return taskProgress.coerceIn(0f, 1f)
}

internal fun isTaskConfirmedComplete(
    active: Boolean,
    taskProgress: Float?,
): Boolean = active

internal fun shouldMirrorSymbol(
    symbol: MorphingSymbol,
    isRtl: Boolean,
): Boolean = isRtl && symbol == MorphingSymbol.SEARCH_BACK

internal fun lerpFloat(
    start: Float,
    end: Float,
    fraction: Float,
): Float {
    val t = sanitizeProgress(fraction)
    return start + (end - start) * t
}

internal fun lerpPoint(
    start: IconPoint,
    end: IconPoint,
    fraction: Float,
): IconPoint {
    val t = sanitizeProgress(fraction)
    return IconPoint(
        x = start.x + (end.x - start.x) * t,
        y = start.y + (end.y - start.y) * t,
    )
}

internal fun lerpPoints(
    start: List<IconPoint>,
    end: List<IconPoint>,
    fraction: Float,
): List<IconPoint> {
    require(start.size == end.size) {
        "Morph endpoints must have equal point counts (${start.size} vs ${end.size})"
    }
    val t = sanitizeProgress(fraction)
    return List(start.size) { index ->
        lerpPoint(start[index], end[index], t)
    }
}

internal fun mirrorPointX(
    point: IconPoint,
    viewportSize: Float = ICON_VIEWPORT_SIZE,
): IconPoint = IconPoint(x = viewportSize - point.x, y = point.y)

internal fun mirrorGeometry(
    geometry: IconGeometry,
    viewportSize: Float = ICON_VIEWPORT_SIZE,
): IconGeometry = IconGeometry(
    paths = geometry.paths.map { path ->
        path.copy(
            points = path.points.map { mirrorPointX(it, viewportSize) },
            cubics = path.cubics.map { segment ->
                IconCubicSegment(
                    control1 = mirrorPointX(segment.control1, viewportSize),
                    control2 = mirrorPointX(segment.control2, viewportSize),
                    end = mirrorPointX(segment.end, viewportSize),
                )
            },
        )
    },
)

internal fun computeSymbolGeometry(
    symbol: MorphingSymbol,
    progress: Float,
    taskProgress: Float? = null,
    mirrorHorizontally: Boolean = false,
): IconGeometry {
    val t = sanitizeProgress(progress)
    val base = when (symbol) {
        MorphingSymbol.PLAY_PAUSE -> computePlayPauseGeometry(t)
        MorphingSymbol.EXPAND_COLLAPSE -> computeExpandCollapseGeometry(t)
        MorphingSymbol.SEARCH_BACK -> computeSearchBackGeometry(t)
        MorphingSymbol.ADD_DONE -> computeAddDoneGeometry(t)
        MorphingSymbol.BOOKMARK -> computeBookmarkGeometry(t)
        MorphingSymbol.TASK_PROGRESS -> computeTaskProgressGeometry(t, taskProgress)
        MorphingSymbol.SELECTED -> computeSelectedGeometry(t)
    }
    return if (mirrorHorizontally) mirrorGeometry(base) else base
}

private data class IconPose(val progress: Float, val paths: List<List<IconPoint>>)

private fun posePaths(poses: List<IconPose>, progress: Float): List<List<IconPoint>> {
    val next = poses.indexOfFirst { it.progress >= progress }.coerceAtLeast(1)
    val start = poses[next - 1]
    val end = poses[next]
    val fraction = (progress - start.progress) / (end.progress - start.progress)
    return start.paths.zip(end.paths) { a, b -> lerpPoints(a, b, fraction) }
}

private fun symmetricContour(vararg upper: IconPoint): List<IconPoint> =
    upper.toList() + upper.reversed().map { it.copy(y = 24f - it.y) }

private fun playPose(
    progress: Float,
    spine: IconPoint,
    shoulder: IconPoint,
    waist: IconPoint,
    right: List<IconPoint>,
): IconPose = IconPose(
    progress,
    listOf(symmetricContour(spine, shoulder, waist), right),
)

// Banana B: keep the long left spine, pinch the neck, then grow the shorter lobe into a bar.
private val PlayPausePoses = listOf(
    playPose(0f, IconPoint(7f, 5f), IconPoint(10f, 6.75f), IconPoint(13f, 8.5f),
        symmetricContour(IconPoint(13f, 8.5f), IconPoint(15f, 9.666667f), IconPoint(17f, 10.833333f), IconPoint(19f, 12f))),
    playPose(.25f, IconPoint(7.15f, 5.1f), IconPoint(10.5f, 6.1f), IconPoint(12.35f, 10.05f),
        symmetricContour(IconPoint(12.2f, 10.1f), IconPoint(13.65f, 8.65f), IconPoint(17.65f, 10.15f), IconPoint(18.8f, 11.65f))),
    playPose(.375f, IconPoint(7.25f, 5.25f), IconPoint(10.8f, 6.15f), IconPoint(12.4f, 9.85f),
        symmetricContour(IconPoint(12.3f, 11.6f), IconPoint(13.7f, 8.05f), IconPoint(17.85f, 9.9f), IconPoint(18.55f, 10.85f))),
    playPose(.5f, IconPoint(7.35f, 5.35f), IconPoint(11.2f, 6.05f), IconPoint(12.15f, 8.85f),
        symmetricContour(IconPoint(13.75f, 8.6f), IconPoint(14.2f, 7.4f), IconPoint(17.4f, 8.25f), IconPoint(18.1f, 9.6f))),
    playPose(.625f, IconPoint(7.3f, 5.5f), IconPoint(11.25f, 5.9f), IconPoint(11.85f, 8f),
        symmetricContour(IconPoint(14f, 7.35f), IconPoint(14.45f, 6.4f), IconPoint(17.45f, 6.9f), IconPoint(17.85f, 7.9f))),
    playPose(.75f, IconPoint(7.1f, 5.35f), IconPoint(11.05f, 5.65f), IconPoint(11.2f, 8f),
        symmetricContour(IconPoint(14.05f, 6.7f), IconPoint(14.75f, 5.85f), IconPoint(17.15f, 6.05f), IconPoint(17.6f, 7.1f))),
    playPose(1f, IconPoint(6f, 5f), IconPoint(10f, 5f), IconPoint(10f, 8f),
        symmetricContour(IconPoint(14f, 5f), IconPoint(18f, 5f), IconPoint(18f, 8f), IconPoint(18f, 10f))),
)

private fun computePlayPauseGeometry(progress: Float): IconGeometry {
    val paths = when (progress) {
        0f -> listOf(
            listOf(IconPoint(7f, 5f), IconPoint(13f, 8.5f), IconPoint(13f, 15.5f), IconPoint(7f, 19f)),
            listOf(IconPoint(13f, 8.5f), IconPoint(19f, 12f), IconPoint(19f, 12f), IconPoint(13f, 15.5f)),
        )
        1f -> listOf(
            listOf(IconPoint(6f, 5f), IconPoint(10f, 5f), IconPoint(10f, 19f), IconPoint(6f, 19f)),
            listOf(IconPoint(14f, 5f), IconPoint(18f, 5f), IconPoint(18f, 19f), IconPoint(14f, 19f)),
        )
        else -> posePaths(PlayPausePoses, progress).map { contour ->
            roundedContour(contour, .56f * sin(PI * progress).toFloat())
        }
    }
    return IconGeometry(paths.map { IconPathGeometry(it, closed = true, style = IconPathStyle.FILL) })
}

private fun roundedContour(points: List<IconPoint>, radius: Float): List<IconPoint> =
    points.flatMapIndexed { i, corner ->
        val previous = points[(i + points.size - 1) % points.size]
        val next = points[(i + 1) % points.size]
        fun inset(toward: IconPoint): IconPoint {
            val distance = hypot(toward.x - corner.x, toward.y - corner.y)
            return lerpPoint(corner, toward, minOf(.4f, radius / distance.coerceAtLeast(.001f)))
        }
        val start = inset(previous)
        val end = inset(next)
        (0..3).map { step ->
            val t = step / 3f
            lerpPoint(lerpPoint(start, corner, t), lerpPoint(corner, end, t), t)
        }
    }

private fun computeExpandCollapseGeometry(progress: Float): IconGeometry {
    val leftCollapsed = listOf(IconPoint(6f, 9f), IconPoint(12f, 15f))
    val leftExpanded = listOf(IconPoint(6f, 15f), IconPoint(12f, 9f))

    val rightCollapsed = listOf(IconPoint(18f, 9f), IconPoint(12f, 15f))
    val rightExpanded = listOf(IconPoint(18f, 15f), IconPoint(12f, 9f))

    return IconGeometry(
        paths = listOf(
            IconPathGeometry(
                points = lerpPoints(leftCollapsed, leftExpanded, progress),
                closed = false,
                style = IconPathStyle.STROKE,
            ),
            IconPathGeometry(
                points = lerpPoints(rightCollapsed, rightExpanded, progress),
                closed = false,
                style = IconPathStyle.STROKE,
            ),
        ),
    )
}

private data class CubicPathKeyframe(
    val start: IconPoint,
    val cubics: List<IconCubicSegment>,
) {
    fun toControlPoints(): List<IconPoint> = buildList(1 + cubics.size * 3) {
        add(start)
        for (segment in cubics) {
            add(segment.control1)
            add(segment.control2)
            add(segment.end)
        }
    }
}

private data class CubicPose(
    val progress: Float,
    val paths: List<CubicPathKeyframe>,
)

private fun interpolateCubicPaths(
    poses: List<CubicPose>,
    progress: Float,
): List<CubicPathKeyframe> {
    val p = sanitizeProgress(progress)
    val next = poses.indexOfFirst { it.progress >= p }.coerceAtLeast(1)
    val startPose = poses[next - 1]
    val endPose = poses[next]
    val span = endPose.progress - startPose.progress
    val fraction = if (span > 0f) ((p - startPose.progress) / span).coerceIn(0f, 1f) else 1f
    return startPose.paths.zip(endPose.paths) { a, b ->
        require(a.cubics.size == b.cubics.size) {
            "Cubic morph endpoints must have equal segment counts (${a.cubics.size} vs ${b.cubics.size})"
        }
        CubicPathKeyframe(
            start = lerpPoint(a.start, b.start, fraction),
            cubics = a.cubics.zip(b.cubics) { segA, segB ->
                IconCubicSegment(
                    control1 = lerpPoint(segA.control1, segB.control1, fraction),
                    control2 = lerpPoint(segA.control2, segB.control2, fraction),
                    end = lerpPoint(segA.end, segB.end, fraction),
                )
            },
        )
    }
}

internal fun searchBackStrokeWidth(progress: Float): Float {
    val p = sanitizeProgress(progress)
    val s = sin(PI * p)
    return (2.25 - 1.2 * s * s).toFloat()
}

// Opus 5.5 Crescent Fold: fixed 4-cubic head + 1-cubic shaft topology across 5 confirmed keyframes.
// Shaft control points are oriented junction -> handle tip (geometrically identical cubic curve)
// so both head and shaft start at the live attachment point and satisfy RTL arrow-tip semantics.
private val SearchCrescentFoldPoses = listOf(
    CubicPose(
        progress = 0f,
        paths = listOf(
            CubicPathKeyframe(
                start = IconPoint(13.82f, 13.82f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(11.71f, 15.93f), IconPoint(8.29f, 15.93f), IconPoint(6.18f, 13.82f)),
                    IconCubicSegment(IconPoint(4.07f, 11.71f), IconPoint(4.07f, 8.29f), IconPoint(6.18f, 6.18f)),
                    IconCubicSegment(IconPoint(8.29f, 4.07f), IconPoint(11.71f, 4.07f), IconPoint(13.82f, 6.18f)),
                    IconCubicSegment(IconPoint(15.93f, 8.29f), IconPoint(15.93f, 11.71f), IconPoint(13.82f, 13.82f)),
                ),
            ),
            CubicPathKeyframe(
                start = IconPoint(13.82f, 13.82f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(15.55f, 15.55f), IconPoint(17.27f, 17.27f), IconPoint(19f, 19f)),
                ),
            ),
        ),
    ),
    CubicPose(
        progress = 0.25f,
        paths = listOf(
            CubicPathKeyframe(
                start = IconPoint(11.71f, 13.31f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(10.41f, 14.97f), IconPoint(8.75f, 16.12f), IconPoint(7.89f, 15.61f)),
                    IconCubicSegment(IconPoint(5.74f, 14.31f), IconPoint(4.49f, 10.25f), IconPoint(5.79f, 7.74f)),
                    IconCubicSegment(IconPoint(7.15f, 5.39f), IconPoint(10.96f, 4.34f), IconPoint(13.36f, 5.74f)),
                    IconCubicSegment(IconPoint(14.02f, 7.95f), IconPoint(13.12f, 11.16f), IconPoint(11.71f, 13.31f)),
                ),
            ),
            CubicPathKeyframe(
                start = IconPoint(11.71f, 13.31f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(14.31f, 14.67f), IconPoint(16.9f, 16.04f), IconPoint(19.5f, 17.4f)),
                ),
            ),
        ),
    ),
    CubicPose(
        progress = 0.5f,
        paths = listOf(
            CubicPathKeyframe(
                start = IconPoint(9.6f, 12.8f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(9.1f, 14f), IconPoint(9.2f, 16.3f), IconPoint(9.6f, 17.4f)),
                    IconCubicSegment(IconPoint(7.4f, 16.9f), IconPoint(4.9f, 12.2f), IconPoint(5.4f, 9.3f)),
                    IconCubicSegment(IconPoint(6f, 6.7f), IconPoint(10.2f, 4.6f), IconPoint(12.9f, 5.3f)),
                    IconCubicSegment(IconPoint(12.1f, 7.6f), IconPoint(10.3f, 10.6f), IconPoint(9.6f, 12.8f)),
                ),
            ),
            CubicPathKeyframe(
                start = IconPoint(9.6f, 12.8f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(13.03f, 13.73f), IconPoint(16.47f, 14.67f), IconPoint(19.9f, 15.6f)),
                ),
            ),
        ),
    ),
    CubicPose(
        progress = 0.75f,
        paths = listOf(
            CubicPathKeyframe(
                start = IconPoint(7.3f, 12.4f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(8.22f, 14.17f), IconPoint(9.44f, 16.49f), IconPoint(10.8f, 18.2f)),
                    IconCubicSegment(IconPoint(8.54f, 16.79f), IconPoint(6.12f, 13.27f), IconPoint(5.2f, 10.65f)),
                    IconCubicSegment(IconPoint(6.67f, 8.19f), IconPoint(9.94f, 5.97f), IconPoint(12.45f, 5.15f)),
                    IconCubicSegment(IconPoint(10.89f, 7.47f), IconPoint(8.82f, 10.14f), IconPoint(7.3f, 12.4f)),
                ),
            ),
            CubicPathKeyframe(
                start = IconPoint(7.3f, 12.4f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(11.55f, 12.87f), IconPoint(15.8f, 13.33f), IconPoint(20.05f, 13.8f)),
                ),
            ),
        ),
    ),
    CubicPose(
        progress = 1f,
        paths = listOf(
            CubicPathKeyframe(
                start = IconPoint(5f, 12f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(7.33f, 14.33f), IconPoint(9.67f, 16.67f), IconPoint(12f, 19f)),
                    IconCubicSegment(IconPoint(9.67f, 16.67f), IconPoint(7.33f, 14.33f), IconPoint(5f, 12f)),
                    IconCubicSegment(IconPoint(7.33f, 9.67f), IconPoint(9.67f, 7.33f), IconPoint(12f, 5f)),
                    IconCubicSegment(IconPoint(9.67f, 7.33f), IconPoint(7.33f, 9.67f), IconPoint(5f, 12f)),
                ),
            ),
            CubicPathKeyframe(
                start = IconPoint(5f, 12f),
                cubics = listOf(
                    IconCubicSegment(IconPoint(10f, 12f), IconPoint(15f, 12f), IconPoint(20f, 12f)),
                ),
            ),
        ),
    ),
)

private fun computeSearchBackGeometry(progress: Float): IconGeometry {
    val strokeWidth = searchBackStrokeWidth(progress)
    val paths = interpolateCubicPaths(SearchCrescentFoldPoses, progress)
    return IconGeometry(
        paths = paths.map { keyframe ->
            IconPathGeometry(
                points = keyframe.toControlPoints(),
                closed = false,
                style = IconPathStyle.STROKE,
                strokeWidth = strokeWidth,
                cubics = keyframe.cubics,
            )
        },
    )
}

private fun computeAddDoneGeometry(progress: Float): IconGeometry {
    val horizontalBar = listOf(IconPoint(5f, 12f), IconPoint(19f, 12f))
    val checkLongLeg = listOf(IconPoint(9.5f, 17f), IconPoint(19f, 7.5f))

    val verticalBar = listOf(IconPoint(12f, 5f), IconPoint(12f, 19f))
    val checkShortLeg = listOf(IconPoint(5f, 12.5f), IconPoint(9.5f, 17f))

    return IconGeometry(
        paths = listOf(
            IconPathGeometry(
                points = lerpPoints(horizontalBar, checkLongLeg, progress),
                closed = false,
                style = IconPathStyle.STROKE,
            ),
            IconPathGeometry(
                points = lerpPoints(verticalBar, checkShortLeg, progress),
                closed = false,
                style = IconPathStyle.STROKE,
            ),
        ),
    )
}

private fun computeBookmarkGeometry(progress: Float): IconGeometry {
    val outlinePoints = listOf(
        IconPoint(6f, 4f),
        IconPoint(18f, 4f),
        IconPoint(18f, 20f),
        IconPoint(12f, 16f),
        IconPoint(6f, 20f),
    )
    val collapsedFill = listOf(
        IconPoint(6f, 4f),
        IconPoint(18f, 4f),
        IconPoint(18f, 4f),
        IconPoint(12f, 4f),
        IconPoint(6f, 4f),
    )

    return IconGeometry(
        paths = listOf(
            IconPathGeometry(
                points = lerpPoints(collapsedFill, outlinePoints, progress),
                closed = true,
                style = IconPathStyle.FILL,
            ),
            IconPathGeometry(
                points = outlinePoints,
                closed = true,
                style = IconPathStyle.STROKE,
            ),
        ),
    )
}

private fun computeTaskProgressGeometry(
    progress: Float,
    taskProgress: Float?,
): IconGeometry {
    val sweepFraction = resolveTaskSweepFraction(taskProgress)
    val arcPoints = sampleArcPoints(
        centerX = 12f,
        centerY = 12f,
        radius = 8f,
        startAngleDegrees = -90f,
        sweepAngleDegrees = sweepFraction * 360f,
        segments = TASK_ARC_SEGMENTS,
    )
    val checkPoints = sampleTwoSegmentPolyline(
        start = IconPoint(6f, 12.5f),
        middle = IconPoint(10f, 16.5f),
        end = IconPoint(18f, 8.5f),
        firstSegments = TASK_ARC_SEGMENTS / 3,
        secondSegments = TASK_ARC_SEGMENTS - TASK_ARC_SEGMENTS / 3,
    )

    return IconGeometry(
        paths = listOf(
            IconPathGeometry(
                points = lerpPoints(arcPoints, checkPoints, progress),
                closed = false,
                style = IconPathStyle.STROKE,
            ),
        ),
    )
}

private fun computeSelectedGeometry(progress: Float): IconGeometry {
    val circlePoints = sampleArcPoints(
        centerX = 12f,
        centerY = 12f,
        radius = 8f,
        startAngleDegrees = -90f,
        sweepAngleDegrees = 360f,
        segments = SELECTED_CIRCLE_SEGMENTS,
    )
    val collapsedCheck = listOf(
        IconPoint(12f, 4f),
        IconPoint(12f, 4f),
        IconPoint(12f, 4f),
    )
    val expandedCheck = listOf(
        IconPoint(7.5f, 12.5f),
        IconPoint(10.5f, 15.5f),
        IconPoint(16.5f, 9.5f),
    )

    return IconGeometry(
        paths = listOf(
            IconPathGeometry(
                points = circlePoints,
                closed = true,
                style = IconPathStyle.STROKE,
            ),
            IconPathGeometry(
                points = lerpPoints(collapsedCheck, expandedCheck, progress),
                closed = false,
                style = IconPathStyle.STROKE,
            ),
        ),
    )
}

private fun sampleArcPoints(
    centerX: Float,
    centerY: Float,
    radius: Float,
    startAngleDegrees: Float,
    sweepAngleDegrees: Float,
    segments: Int,
): List<IconPoint> = List(segments + 1) { index ->
    val fraction = index.toFloat() / segments.toFloat()
    val angleRad = ((startAngleDegrees + sweepAngleDegrees * fraction) * PI) / 180.0
    IconPoint(
        x = centerX + (radius * cos(angleRad)).toFloat(),
        y = centerY + (radius * sin(angleRad)).toFloat(),
    )
}

private fun sampleTwoSegmentPolyline(
    start: IconPoint,
    middle: IconPoint,
    end: IconPoint,
    firstSegments: Int,
    secondSegments: Int,
): List<IconPoint> {
    val points = ArrayList<IconPoint>(firstSegments + secondSegments + 1)
    for (i in 0 until firstSegments) {
        val t = i.toFloat() / firstSegments.toFloat()
        points.add(lerpPoint(start, middle, t))
    }
    for (i in 0..secondSegments) {
        val t = i.toFloat() / secondSegments.toFloat()
        points.add(lerpPoint(middle, end, t))
    }
    return points
}
