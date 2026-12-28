package com.example.ui.symbols

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

class MorphingIconGeometryTest {

    private val epsilon = 1e-4f

    @Test
    fun sanitizeProgress_clampsFiniteValuesAndHandlesNonFinite() {
        assertEquals(0f, sanitizeProgress(null), epsilon)
        assertEquals(0f, sanitizeProgress(Float.NaN), epsilon)
        assertEquals(0f, sanitizeProgress(Float.POSITIVE_INFINITY), epsilon)
        assertEquals(0f, sanitizeProgress(Float.NEGATIVE_INFINITY), epsilon)
        assertEquals(1f, sanitizeProgress(Float.NaN, fallback = 1f), epsilon)
        assertEquals(0f, sanitizeProgress(Float.NaN, fallback = Float.NaN), epsilon)

        assertEquals(0f, sanitizeProgress(-2.5f), epsilon)
        assertEquals(0f, sanitizeProgress(0f), epsilon)
        assertEquals(0.42f, sanitizeProgress(0.42f), epsilon)
        assertEquals(1f, sanitizeProgress(1f), epsilon)
        assertEquals(1f, sanitizeProgress(3.2f), epsilon)
    }

    @Test
    fun resolveMorphProgress_prefersFiniteGestureAndHonorsReducedMotion() {
        assertEquals(
            0.35f,
            resolveMorphProgress(
                active = true,
                animatedProgress = 0.9f,
                reducedMotion = true,
                gestureProgress = 0.35f,
            ),
            epsilon,
        )
        assertEquals(
            1f,
            resolveMorphProgress(
                active = false,
                animatedProgress = 0.2f,
                reducedMotion = false,
                gestureProgress = 1.8f,
            ),
            epsilon,
        )
        assertEquals(
            1f,
            resolveMorphProgress(
                active = true,
                animatedProgress = 0.2f,
                reducedMotion = true,
                gestureProgress = Float.NaN,
            ),
            epsilon,
        )
        assertEquals(
            0f,
            resolveMorphProgress(
                active = false,
                animatedProgress = 0.7f,
                reducedMotion = true,
                gestureProgress = null,
            ),
            epsilon,
        )
        assertEquals(
            0.65f,
            resolveMorphProgress(
                active = true,
                animatedProgress = 0.65f,
                reducedMotion = false,
                gestureProgress = Float.POSITIVE_INFINITY,
            ),
            epsilon,
        )
    }

    @Test
    fun lerpPoint_endpointsAndMidpointAreExact() {
        val start = IconPoint(4f, 8f)
        val end = IconPoint(20f, 16f)

        assertPointEquals(start, lerpPoint(start, end, 0f))
        assertPointEquals(IconPoint(12f, 12f), lerpPoint(start, end, 0.5f))
        assertPointEquals(end, lerpPoint(start, end, 1f))
        assertPointEquals(start, lerpPoint(start, end, -1f))
        assertPointEquals(end, lerpPoint(start, end, 2f))
    }

    @Test
    fun reversingProgress_producesIdenticalGeometryForAllSymbols() {
        val sampleProgresses = listOf(0f, 0.2f, 0.5f, 0.8f, 1f)
        for (symbol in MorphingSymbol.values()) {
            for (p in sampleProgresses) {
                val forward = computeSymbolGeometry(symbol, progress = p, taskProgress = 0.6f)
                val reversed = computeSymbolGeometry(symbol, progress = 1f - (1f - p), taskProgress = 0.6f)
                assertGeometryEquals(forward, reversed)
            }
        }
    }

    @Test
    fun allSymbols_geometryIsFiniteAndOnGridAcrossProgressRange() {
        val progresses = listOf(-0.5f, 0f, 0.25f, 0.5f, 0.75f, 1f, 1.5f, Float.NaN, Float.POSITIVE_INFINITY)
        for (symbol in MorphingSymbol.values()) {
            for (progress in progresses) {
                val geometry = computeSymbolGeometry(
                    symbol = symbol,
                    progress = progress,
                    taskProgress = if (symbol == MorphingSymbol.TASK_PROGRESS) 0.5f else null,
                )
                assertTrue("Symbol $symbol should have paths", geometry.paths.isNotEmpty())
                for (path in geometry.paths) {
                    assertTrue("Symbol $symbol path should have points", path.points.isNotEmpty())
                    assertTrue("Stroke width must be finite and positive", path.strokeWidth.isFinite() && path.strokeWidth > 0f)
                    for (pt in path.points) {
                        assertTrue("X must be finite for $symbol", pt.x.isFinite())
                        assertTrue("Y must be finite for $symbol", pt.y.isFinite())
                        assertTrue("X=${pt.x} out of 24x24 grid for $symbol", pt.x in 0f..ICON_VIEWPORT_SIZE)
                        assertTrue("Y=${pt.y} out of 24x24 grid for $symbol", pt.y in 0f..ICON_VIEWPORT_SIZE)
                    }
                }
            }
        }
    }

    @Test
    fun playPause_morphsFromConnectedTriangleToSeparatedPauseBars() {
        val play = computeSymbolGeometry(MorphingSymbol.PLAY_PAUSE, progress = 0f)
        assertEquals(2, play.paths.size)
        val leftPlayMaxX = play.paths[0].points.maxOf { it.x }
        val rightPlayMinX = play.paths[1].points.minOf { it.x }
        assertEquals(leftPlayMaxX, rightPlayMinX, epsilon)

        val pause = computeSymbolGeometry(MorphingSymbol.PLAY_PAUSE, progress = 1f)
        assertEquals(2, pause.paths.size)
        val leftPauseMaxX = pause.paths[0].points.maxOf { it.x }
        val rightPauseMinX = pause.paths[1].points.minOf { it.x }
        assertTrue("Pause bars must be separated", leftPauseMaxX < rightPauseMinX)
        assertEquals(ICON_VIEWPORT_SIZE - leftPauseMaxX, rightPauseMinX, epsilon)
    }

    @Test
    fun rtlMirror_onlyAppliesToSearchBackAndMirrorsXCoordinates() {
        for (symbol in MorphingSymbol.values()) {
            assertFalse(shouldMirrorSymbol(symbol, isRtl = false))
            if (symbol == MorphingSymbol.SEARCH_BACK) {
                assertTrue(shouldMirrorSymbol(symbol, isRtl = true))
            } else {
                assertFalse(shouldMirrorSymbol(symbol, isRtl = true))
            }
        }

        val ltrBack = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = 1f, mirrorHorizontally = false)
        val rtlBack = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = 1f, mirrorHorizontally = true)

        assertPointEquals(IconPoint(5f, 12f), ltrBack.paths[1].points.first())
        assertPointEquals(IconPoint(19f, 12f), rtlBack.paths[1].points.first())
        assertGeometryEquals(ltrBack, mirrorGeometry(rtlBack))
    }

    @Test
    fun taskProgress_nullUsesStableIndeterminateArcAndFullProgressDoesNotImplyCompletion() {
        assertEquals(INDETERMINATE_ARC_FRACTION, resolveTaskSweepFraction(null), epsilon)
        assertEquals(INDETERMINATE_ARC_FRACTION, resolveTaskSweepFraction(Float.NaN), epsilon)
        assertEquals(INDETERMINATE_ARC_FRACTION, resolveTaskSweepFraction(Float.POSITIVE_INFINITY), epsilon)
        assertEquals(0f, resolveTaskSweepFraction(-0.2f), epsilon)
        assertEquals(0.75f, resolveTaskSweepFraction(0.75f), epsilon)
        assertEquals(1f, resolveTaskSweepFraction(1.5f), epsilon)

        assertFalse(isTaskConfirmedComplete(active = false, taskProgress = 1f))
        assertTrue(isTaskConfirmedComplete(active = true, taskProgress = 0.25f))

        val fullUnconfirmed = computeSymbolGeometry(
            symbol = MorphingSymbol.TASK_PROGRESS,
            progress = 0f,
            taskProgress = 1f,
        )
        val confirmedCheck = computeSymbolGeometry(
            symbol = MorphingSymbol.TASK_PROGRESS,
            progress = 1f,
            taskProgress = 1f,
        )

        val ringStart = fullUnconfirmed.paths.single().points.first()
        val ringEnd = fullUnconfirmed.paths.single().points.last()
        assertPointEquals(IconPoint(12f, 4f), ringStart)
        assertPointEquals(IconPoint(12f, 4f), ringEnd)

        val checkStart = confirmedCheck.paths.single().points.first()
        val checkEnd = confirmedCheck.paths.single().points.last()
        assertPointEquals(IconPoint(6f, 12.5f), checkStart)
        assertPointEquals(IconPoint(18f, 8.5f), checkEnd)
    }

    @Test
    fun searchBackCrescentFold_matchesFiveOpusKeyframesWithFixedTopologyAndJunction() {
        val expectedJunctions = listOf(
            0f to IconPoint(13.82f, 13.82f),
            0.25f to IconPoint(11.71f, 13.31f),
            0.5f to IconPoint(9.6f, 12.8f),
            0.75f to IconPoint(7.3f, 12.4f),
            1f to IconPoint(5f, 12f),
        )
        val expectedTips = listOf(
            0f to IconPoint(19f, 19f),
            0.25f to IconPoint(19.5f, 17.4f),
            0.5f to IconPoint(19.9f, 15.6f),
            0.75f to IconPoint(20.05f, 13.8f),
            1f to IconPoint(20f, 12f),
        )

        for (i in expectedJunctions.indices) {
            val (t, junction) = expectedJunctions[i]
            val tip = expectedTips[i].second
            val geom = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = t)
            assertEquals(2, geom.paths.size)

            val head = geom.paths[0]
            val shaft = geom.paths[1]
            assertEquals(IconPathStyle.STROKE, head.style)
            assertEquals(IconPathStyle.STROKE, shaft.style)
            assertFalse(head.closed)
            assertFalse(shaft.closed)
            assertEquals(4, head.cubics.size)
            assertEquals(13, head.points.size)
            assertEquals(1, shaft.cubics.size)
            assertEquals(4, shaft.points.size)

            assertPointEquals(junction, head.points.first())
            assertPointEquals(junction, head.points.last())
            assertPointEquals(junction, shaft.points.first())
            assertPointEquals(tip, shaft.points.last())
        }

        // Exact Opus midpoint crescent control points (t = 0.5)
        val mid = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = 0.5f)
        val midHead = mid.paths[0].cubics
        assertPointEquals(IconPoint(9.1f, 14f), midHead[0].control1)
        assertPointEquals(IconPoint(9.2f, 16.3f), midHead[0].control2)
        assertPointEquals(IconPoint(9.6f, 17.4f), midHead[0].end)
        assertPointEquals(IconPoint(7.4f, 16.9f), midHead[1].control1)
        assertPointEquals(IconPoint(4.9f, 12.2f), midHead[1].control2)
        assertPointEquals(IconPoint(5.4f, 9.3f), midHead[1].end)
        assertPointEquals(IconPoint(6f, 6.7f), midHead[2].control1)
        assertPointEquals(IconPoint(10.2f, 4.6f), midHead[2].control2)
        assertPointEquals(IconPoint(12.9f, 5.3f), midHead[2].end)
        assertPointEquals(IconPoint(12.1f, 7.6f), midHead[3].control1)
        assertPointEquals(IconPoint(10.3f, 10.6f), midHead[3].control2)
        assertPointEquals(IconPoint(9.6f, 12.8f), midHead[3].end)

        // Exact Opus back endpoint chevron tips (t = 1.0)
        val back = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = 1f)
        assertPointEquals(IconPoint(12f, 19f), back.paths[0].cubics[0].end)
        assertPointEquals(IconPoint(5f, 12f), back.paths[0].cubics[1].end)
        assertPointEquals(IconPoint(12f, 5f), back.paths[0].cubics[2].end)
        assertPointEquals(IconPoint(5f, 12f), back.paths[0].cubics[3].end)
        assertPointEquals(IconPoint(20f, 12f), back.paths[1].cubics[0].end)

        // Fixed topology & continuous attachment across 201 dense samples
        for (step in 0..200) {
            val p = step / 200f
            val geom = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = p)
            assertEquals(2, geom.paths.size)
            assertEquals(4, geom.paths[0].cubics.size)
            assertEquals(13, geom.paths[0].points.size)
            assertEquals(1, geom.paths[1].cubics.size)
            assertEquals(4, geom.paths[1].points.size)
            assertPointEquals(geom.paths[0].points.first(), geom.paths[1].points.first())
            assertPointEquals(geom.paths[0].points.last(), geom.paths[1].points.first())
        }
    }

    @Test
    fun searchBackCrescentFold_strokeWidthFollowsAggressiveFormulaAndMovesContinuously() {
        assertEquals(2.25f, searchBackStrokeWidth(0f), epsilon)
        assertEquals(1.65f, searchBackStrokeWidth(0.25f), epsilon)
        assertEquals(1.05f, searchBackStrokeWidth(0.5f), epsilon)
        assertEquals(1.65f, searchBackStrokeWidth(0.75f), epsilon)
        assertEquals(2.25f, searchBackStrokeWidth(1f), epsilon)

        var previous = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = 0f)
        var maxPointStep = 0f
        var maxStrokeStep = 0f
        for (step in 1..200) {
            val p = step / 200f
            val current = computeSymbolGeometry(MorphingSymbol.SEARCH_BACK, progress = p)
            val expectedStroke = (2.25 - 1.2 * sin(PI * p) * sin(PI * p)).toFloat()
            assertEquals(expectedStroke, current.paths[0].strokeWidth, epsilon)
            assertEquals(expectedStroke, current.paths[1].strokeWidth, epsilon)

            val strokeDelta = abs(current.paths[0].strokeWidth - previous.paths[0].strokeWidth)
            if (strokeDelta > maxStrokeStep) maxStrokeStep = strokeDelta

            for (pathIndex in current.paths.indices) {
                val prevPts = previous.paths[pathIndex].points
                val currPts = current.paths[pathIndex].points
                for (ptIndex in currPts.indices) {
                    val d = hypot(currPts[ptIndex].x - prevPts[ptIndex].x, currPts[ptIndex].y - prevPts[ptIndex].y)
                    if (d > maxPointStep) maxPointStep = d
                }
            }
            previous = current
        }

        println("SEARCH_BACK_CONTINUITY maxPointStep=${"%.4f".format(maxPointStep)} maxStrokeStep=${"%.4f".format(maxStrokeStep)}")
        assertTrue("Control-point step jumped too far: $maxPointStep", maxPointStep < 0.25f)
        assertTrue("Stroke-width step jumped too far: $maxStrokeStep", maxStrokeStep < 0.025f)
    }

    private fun assertPointEquals(expected: IconPoint, actual: IconPoint) {
        assertEquals(expected.x, actual.x, epsilon)
        assertEquals(expected.y, actual.y, epsilon)
    }

    private fun assertGeometryEquals(expected: IconGeometry, actual: IconGeometry) {
        assertEquals(expected.paths.size, actual.paths.size)
        for (i in expected.paths.indices) {
            val expPath = expected.paths[i]
            val actPath = actual.paths[i]
            assertEquals(expPath.closed, actPath.closed)
            assertEquals(expPath.style, actPath.style)
            assertEquals(expPath.strokeWidth, actPath.strokeWidth, epsilon)
            assertEquals(expPath.points.size, actPath.points.size)
            for (j in expPath.points.indices) {
                assertPointEquals(expPath.points[j], actPath.points[j])
            }
            assertEquals(expPath.cubics.size, actPath.cubics.size)
            for (j in expPath.cubics.indices) {
                assertPointEquals(expPath.cubics[j].control1, actPath.cubics[j].control1)
                assertPointEquals(expPath.cubics[j].control2, actPath.cubics[j].control2)
                assertPointEquals(expPath.cubics[j].end, actPath.cubics[j].end)
            }
        }
    }
}
