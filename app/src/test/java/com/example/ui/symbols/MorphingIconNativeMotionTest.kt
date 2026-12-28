package com.example.ui.symbols

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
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
class MorphingIconNativeMotionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val symbols = listOf(MorphingSymbol.PLAY_PAUSE, MorphingSymbol.SEARCH_BACK)

    @Test
    fun drawProductionFramesAndCheckReverseAtIdenticalPositions() {
        val output = File("build/reports/motion-v4").apply { mkdirs() }
        for (symbol in symbols) {
            val anchors = mutableMapOf<Int, IntArray>()
            for (i in 0..96) {
                val bitmap = render(symbol, i / 96f)
                try {
                    val path = output.resolve("${symbol.name}-${i.toString().padStart(2, '0')}.png")
                    path.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    if (i % 12 == 0) anchors[i] = bitmap.pixels()
                } finally {
                    bitmap.recycle()
                }
            }
            for (reverseIndex in 0..96 step 12) {
                val index = 96 - reverseIndex
                val bitmap = render(symbol, index / 96f)
                try {
                    assertArrayEquals("$symbol reverses at frame $index", anchors.getValue(index), bitmap.pixels())
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    @Test
    fun retargetFromCurrentPoseAndResolveReducedMotionWithoutAnIntermediate() {
        val spec = tween<Float>(DEFAULT_MORPH_DURATION_MS, easing = FastOutSlowInEasing)
        val forward = TargetBasedAnimation(spec, Float.VectorConverter, 0f, 1f)
        val interrupted = forward.getValueFromNanos(80_000_000)
        assertTrue(interrupted in 0.05f..0.95f)
        val reverse = TargetBasedAnimation(spec, Float.VectorConverter, interrupted, 0f)
        assertEquals(interrupted, reverse.getValueFromNanos(0), 0f)
        val reversed = reverse.getValueFromNanos(40_000_000)
        assertTrue(reversed > 0f && reversed < interrupted)
        val resume = TargetBasedAnimation(spec, Float.VectorConverter, reversed, 1f)
        assertEquals(reversed, resume.getValueFromNanos(0), 0f)
        for (symbol in symbols) {
            assertEquals(computeSymbolGeometry(symbol, interrupted), computeSymbolGeometry(symbol, reverse.getValueFromNanos(0)))
            assertEquals(computeSymbolGeometry(symbol, 1f), computeSymbolGeometry(symbol,
                resolveMorphProgress(active = true, animatedProgress = interrupted, reducedMotion = true, gestureProgress = null)))
            assertEquals(computeSymbolGeometry(symbol, 0f), computeSymbolGeometry(symbol,
                resolveMorphProgress(active = false, animatedProgress = interrupted, reducedMotion = true, gestureProgress = null)))
        }
    }

    @Test
    fun searchBackCrescentFold_renderedFramesAreContinuousOpaqueAndPreserveEndpoints() {
        val steps = 96
        val inkCounts = IntArray(steps + 1)
        val frameDeltas = DoubleArray(steps)
        var prevPixels: IntArray? = null

        for (i in 0..steps) {
            val p = i / steps.toFloat()
            val bitmap = render(MorphingSymbol.SEARCH_BACK, p)
            try {
                val pixels = bitmap.pixels()
                var ink = 0
                var darkestLuma = 255
                for (px in pixels) {
                    val r = android.graphics.Color.red(px)
                    val g = android.graphics.Color.green(px)
                    val b = android.graphics.Color.blue(px)
                    val luma = (r + g + b) / 3
                    if (luma < darkestLuma) darkestLuma = luma
                    if (luma < 128) ink++
                }
                // Full opacity (opacity = 1): core ink pixels must remain pure solid black, no alpha fade
                assertEquals("Frame $i must preserve full opacity=1 ink", 0, darkestLuma)
                assertTrue("Frame $i must draw visible stroke", ink > 500)
                inkCounts[i] = ink

                prevPixels?.let { prev ->
                    var diffSum = 0L
                    for (idx in pixels.indices) {
                        val dr = kotlin.math.abs(android.graphics.Color.red(pixels[idx]) - android.graphics.Color.red(prev[idx]))
                        diffSum += dr
                    }
                    frameDeltas[i - 1] = diffSum.toDouble() / (pixels.size * 255.0)
                }
                prevPixels = pixels
            } finally {
                bitmap.recycle()
            }
        }

        val maxDelta = frameDeltas.maxOrNull() ?: 0.0
        val meanDelta = frameDeltas.average()
        val maxBoundaryDelta = listOf(0, 23, 24, 47, 48, 71, 72, 95).maxOf { frameDeltas[it] }

        println(
            "CRESCENT_FOLD_NATIVE_FRAMES " +
                "ink[0]=${inkCounts[0]} ink[24]=${inkCounts[24]} ink[48]=${inkCounts[48]} " +
                "ink[72]=${inkCounts[72]} ink[96]=${inkCounts[96]} " +
                "meanDelta=${"%.5f".format(meanDelta)} maxDelta=${"%.5f".format(maxDelta)} " +
                "maxBoundaryDelta=${"%.5f".format(maxBoundaryDelta)}",
        )

        // Aggressive thinning at midpoint (1.05dp) vs endpoints (2.25dp) must visibly thin rendered ink
        assertTrue("Midpoint ink (${inkCounts[48]}) should be substantially thinner than search endpoint (${inkCounts[0]})", inkCounts[48] < inkCounts[0] * 0.72)
        assertTrue("Midpoint ink (${inkCounts[48]}) should be substantially thinner than back endpoint (${inkCounts[96]})", inkCounts[48] < inkCounts[96] * 0.78)
        // Smooth frame-to-frame continuity with no hard cut or keyframe pop
        assertTrue("Unexpected frame discontinuity: maxDelta=$maxDelta", maxDelta < 0.03)
        assertTrue("Unexpected boundary pop: maxBoundaryDelta=$maxBoundaryDelta", maxBoundaryDelta < 0.03)

        // Verify RTL horizontal mirror renders mirrored pixels at back endpoint (t = 1)
        val ltr = render(MorphingSymbol.SEARCH_BACK, 1f, mirror = false)
        val rtl = render(MorphingSymbol.SEARCH_BACK, 1f, mirror = true)
        try {
            val ltrPx = ltr.pixels()
            val rtlPx = rtl.pixels()
            var mirroredDiff = 0
            val w = ltr.width
            val h = ltr.height
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val a = android.graphics.Color.red(ltrPx[y * w + x])
                    val b = android.graphics.Color.red(rtlPx[y * w + (w - 1 - x)])
                    if (kotlin.math.abs(a - b) > 16) mirroredDiff++
                }
            }
            assertTrue("RTL back icon should mirror LTR horizontally (diffPixels=$mirroredDiff)", mirroredDiff < 40)
        } finally {
            ltr.recycle()
            rtl.recycle()
        }
    }

    @Test
    fun searchBackComposeSemantics_preservesProductAccessibilityAndReducedMotion() {
        var active by mutableStateOf(false)
        var description by mutableStateOf<String?>(null)
        var reducedMotion by mutableStateOf(false)

        composeRule.setContent {
            MorphingIcon(
                symbol = MorphingSymbol.SEARCH_BACK,
                active = active,
                contentDescription = description,
                modifier = Modifier.testTag("search_back_morph_icon"),
                reducedMotion = reducedMotion,
            )
        }

        // Decorative search bar leading icon (active=false, contentDescription=null)
        composeRule.onNodeWithTag("search_back_morph_icon")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))

        // Transition to detail back button (active=true, contentDescription="返回书目结果")
        composeRule.runOnIdle {
            active = true
            description = "返回书目结果"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_back_morph_icon")
            .assertContentDescriptionEquals("返回书目结果")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))

        // Reduced motion snaps cleanly back to search endpoint without losing semantics contract
        composeRule.runOnIdle {
            reducedMotion = true
            active = false
            description = "搜索"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_back_morph_icon")
            .assertContentDescriptionEquals("搜索")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
    }

    private fun render(symbol: MorphingSymbol, progress: Float, mirror: Boolean = false): Bitmap {
        val extent = 192
        val bitmap = ImageBitmap(extent, extent)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(extent.toFloat(), extent.toFloat())) {
            drawRect(Color.White)
            drawIconGeometry(computeSymbolGeometry(symbol, progress, mirrorHorizontally = mirror), Color.Black)
        }
        return bitmap.asAndroidBitmap()
    }

    private fun Bitmap.pixels(): IntArray = IntArray(width * height).also {
        getPixels(it, 0, width, 0, 0, width, height)
    }
}
