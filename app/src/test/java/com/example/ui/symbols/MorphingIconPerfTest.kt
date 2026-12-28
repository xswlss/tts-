package com.example.ui.symbols

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MorphingIconPerfTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun searchBackDirectDrawMatchesIndependentReferencePixelForPixelInLtrRtlAndNonSquare() {
        val reusedPath = Path()
        val canvasSizes = listOf(96 to 96, 120 to 72)
        for ((w, h) in canvasSizes) {
            for (rtl in listOf(false, true)) {
                for (step in 0..48) {
                    val p = step / 48f
                    val ref = renderIndependentReference(p, rtl, w, h)
                    val direct = renderDirect(p, rtl, reusedPath, w, h)
                    try {
                        assertArrayEquals(
                            "Direct Crescent Fold draw must match independent reference pixel-for-pixel at p=$p rtl=$rtl size=${w}x${h}",
                            ref.pixels(),
                            direct.pixels(),
                        )
                    } finally {
                        ref.recycle()
                        direct.recycle()
                    }
                }
            }
        }
    }

    @Test
    fun searchBackDirectDrawHandlesEdgeAndNonFiniteProgressSafely() {
        val reusedPath = Path()
        val edgeProgresses = listOf(-0.5f, 0f, 0.5f, 1f, 1.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (p in edgeProgresses) {
            val safeP = if (p.isFinite()) p.coerceIn(0f, 1f) else 0f
            val expected = renderIndependentReference(safeP, rtl = false, width = 96, height = 96)
            val actual = renderDirect(if (p.isFinite()) p else 0f, rtl = false, scratchPath = reusedPath, width = 96, height = 96)
            val rawNonFinite = renderDirect(p, rtl = false, scratchPath = reusedPath, width = 96, height = 96)
            try {
                assertArrayEquals("Finite edge progress p=$p should match clamped reference", expected.pixels(), actual.pixels())
                assertEquals(96 * 96, rawNonFinite.pixels().size)
            } finally {
                expected.recycle()
                actual.recycle()
                rawNonFinite.recycle()
            }
        }
    }

    @Test
    fun morphingIconOwnBodyDefersReadsToDrawPhaseWithoutPerFrameRecomposition() {
        var active by mutableStateOf(false)
        var ownCompositions = 0
        composeRule.mainClock.autoAdvance = false

        morphingIconCompositionProbe = { symbol ->
            if (symbol == MorphingSymbol.SEARCH_BACK) ownCompositions++
        }
        try {
            composeRule.setContent {
                MorphingIcon(
                    symbol = MorphingSymbol.SEARCH_BACK,
                    active = active,
                    contentDescription = if (active) "返回" else "搜索",
                    modifier = Modifier.testTag("perf_search_back_icon"),
                )
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            val afterInitial = ownCompositions

            composeRule.runOnIdle { active = true }
            repeat(2) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            val afterToggle = ownCompositions

            // Advance through the entire 180ms morph across 15 animation frames
            repeat(15) {
                composeRule.mainClock.advanceTimeBy(16L)
                composeRule.waitForIdle()
            }
            val afterAnimation = ownCompositions

            assertTrue(
                "MorphingIcon own body must compose only on initial + toggle (initial=$afterInitial, toggle=$afterToggle, end=$afterAnimation)",
                afterInitial == 1 && afterToggle == 2 && afterAnimation == 2,
            )
        } finally {
            morphingIconCompositionProbe = null
        }
    }

    @Test
    fun eagerReadNegativeControlRecomposesPerAnimationFrame() {
        var active by mutableStateOf(false)
        var eagerCompositions = 0
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            EagerAnimatedControl(
                active = active,
                onComposed = { eagerCompositions++ },
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val afterInitial = eagerCompositions

        composeRule.runOnIdle { active = true }
        repeat(15) {
            composeRule.mainClock.advanceTimeBy(16L)
            composeRule.waitForIdle()
        }
        val afterAnimation = eagerCompositions

        assertTrue(
            "Negative control must prove test clock drives per-frame recomposition when animated state is read eagerly (initial=$afterInitial, end=$afterAnimation)",
            afterInitial == 1 && afterAnimation >= 6,
        )
    }

    @Composable
    private fun EagerAnimatedControl(
        active: Boolean,
        onComposed: () -> Unit,
    ) {
        val eagerProgress by animateFloatAsState(
            targetValue = if (active) 1f else 0f,
            animationSpec = tween(durationMillis = 180),
            label = "eager_negative_control",
        )
        val current = eagerProgress
        SideEffect { onComposed() }
        Canvas(modifier = Modifier.size((24f + current).dp)) {
            drawCircle(color = Color.Black, radius = size.minDimension * 0.25f)
        }
    }

    /**
     * Truly independent reference renderer allocating brand-new Path() instances
     * per subpath (does NOT share scratchPath with production drawIconGeometry).
     */
    private fun renderIndependentReference(progress: Float, rtl: Boolean, width: Int, height: Int): Bitmap {
        val image = ImageBitmap(width, height)
        CanvasDrawScope().draw(Density(4f), LayoutDirection.Ltr, ComposeCanvas(image), Size(width.toFloat(), height.toFloat())) {
            val geom = computeSymbolGeometry(
                symbol = MorphingSymbol.SEARCH_BACK,
                progress = progress,
                mirrorHorizontally = rtl,
            )
            val scaleX = size.width / ICON_VIEWPORT_SIZE
            val scaleY = size.height / ICON_VIEWPORT_SIZE
            val strokeScale = minOf(scaleX, scaleY)
            val tint = Color(0xFF1F2430)

            for (subpath in geom.paths) {
                val first = subpath.points.firstOrNull() ?: continue
                val independentPath = Path()
                independentPath.moveTo(first.x * scaleX, first.y * scaleY)
                if (subpath.cubics.isNotEmpty()) {
                    for (seg in subpath.cubics) {
                        independentPath.cubicTo(
                            seg.control1.x * scaleX,
                            seg.control1.y * scaleY,
                            seg.control2.x * scaleX,
                            seg.control2.y * scaleY,
                            seg.end.x * scaleX,
                            seg.end.y * scaleY,
                        )
                    }
                } else {
                    for (idx in 1 until subpath.points.size) {
                        val pt = subpath.points[idx]
                        independentPath.lineTo(pt.x * scaleX, pt.y * scaleY)
                    }
                }
                if (subpath.closed) independentPath.close()
                if (subpath.style == IconPathStyle.STROKE) {
                    drawPath(
                        path = independentPath,
                        color = tint,
                        style = Stroke(
                            width = subpath.strokeWidth * strokeScale,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                } else {
                    drawPath(path = independentPath, color = tint)
                }
            }
        }
        return image.asAndroidBitmap()
    }

    private fun renderDirect(progress: Float, rtl: Boolean, scratchPath: Path, width: Int, height: Int): Bitmap {
        val image = ImageBitmap(width, height)
        CanvasDrawScope().draw(Density(4f), LayoutDirection.Ltr, ComposeCanvas(image), Size(width.toFloat(), height.toFloat())) {
            drawSearchBackDirect(
                progress = progress,
                tint = Color(0xFF1F2430),
                mirrorHorizontally = rtl,
                scratchPath = scratchPath,
            )
        }
        return image.asAndroidBitmap()
    }

    private fun Bitmap.pixels(): IntArray = IntArray(width * height).also {
        getPixels(it, 0, width, 0, 0, width, height)
    }
}
