package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.ui.theme.CoverPalettePairs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

private val coverDominantColorCache = LruCache<String, Int>(32)

fun invalidateCoverColorCache(coverUrl: String? = null) {
    if (coverUrl == null) {
        coverDominantColorCache.evictAll()
    } else {
        coverDominantColorCache.remove(coverUrl)
    }
}

private fun isLocalCoverPath(url: String): Boolean =
    url.startsWith("/") || url.startsWith("file://")

private fun resolveLocalCacheKey(url: String): String {
    val path = url.removePrefix("file://")
    val mtime = runCatching { File(path).lastModified() }.getOrDefault(0L)
    return "$url#mtime=$mtime"
}

@Immutable
data class CoverAdaptiveTheme(
    val topColor: Color,
    val midColor: Color,
    val bottomColor: Color,
    val accentColor: Color,
    val surfaceTint: Color
)

@Composable
fun rememberCoverAdaptiveTheme(
    coverUrl: String?,
    colorSeed: Int
): CoverAdaptiveTheme {
    val context = LocalContext.current
    val fallbackTheme = remember(colorSeed) {
        val pair = CoverPalettePairs[abs(colorSeed) % CoverPalettePairs.size]
        buildAtmosphericThemeFromSeedColor(pair.first)
    }

    var targetTheme by remember(coverUrl, colorSeed) {
        val syncCached = if (!coverUrl.isNullOrBlank() && !isLocalCoverPath(coverUrl)) {
            coverDominantColorCache.get(coverUrl)?.let { buildAtmosphericThemeFromSeedColor(Color(it)) }
        } else {
            null
        }
        mutableStateOf(syncCached ?: fallbackTheme)
    }

    LaunchedEffect(coverUrl, colorSeed) {
        if (coverUrl.isNullOrBlank()) {
            targetTheme = fallbackTheme
            return@LaunchedEffect
        }
        val cacheKey = if (isLocalCoverPath(coverUrl)) {
            withContext(Dispatchers.IO) { resolveLocalCacheKey(coverUrl) }
        } else {
            coverUrl
        }
        val cachedArgb = coverDominantColorCache.get(cacheKey)
        if (cachedArgb != null) {
            targetTheme = buildAtmosphericThemeFromSeedColor(Color(cachedArgb))
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.IO) {
            runCatching {
                val loader = context.imageLoader
                val request = ImageRequest.Builder(context)
                    .data(coverUrl)
                    .size(48)
                    .allowHardware(false)
                    .build()
                val result = loader.execute(request)
                if (result is SuccessResult) {
                    val bmp = result.drawable.toBitmap(width = 48, height = 48, config = Bitmap.Config.ARGB_8888)
                    extractDominantColorFromBitmap(bmp)
                } else {
                    null
                }
            }.getOrNull()
        }
        targetTheme = if (extracted != null) {
            coverDominantColorCache.put(cacheKey, extracted.toArgb())
            buildAtmosphericThemeFromSeedColor(extracted)
        } else {
            fallbackTheme
        }
    }

    val top by animateColorAsState(targetTheme.topColor, animationSpec = tween(550), label = "coverTop")
    val mid by animateColorAsState(targetTheme.midColor, animationSpec = tween(550), label = "coverMid")
    val bottom by animateColorAsState(targetTheme.bottomColor, animationSpec = tween(550), label = "coverBottom")
    val accent by animateColorAsState(targetTheme.accentColor, animationSpec = tween(550), label = "coverAccent")
    val surface by animateColorAsState(targetTheme.surfaceTint, animationSpec = tween(550), label = "coverSurface")

    return CoverAdaptiveTheme(
        topColor = top,
        midColor = mid,
        bottomColor = bottom,
        accentColor = accent,
        surfaceTint = surface
    )
}

private fun extractDominantColorFromBitmap(bitmap: Bitmap): Color? {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return null

    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

    // 18 hue buckets (20 degrees each) weighted by saturation and pleasant luminance
    val bucketWeights = FloatArray(18)
    val bucketR = FloatArray(18)
    val bucketG = FloatArray(18)
    val bucketB = FloatArray(18)
    val hsv = FloatArray(3)

    var fallbackR = 0f
    var fallbackG = 0f
    var fallbackB = 0f
    var fallbackCount = 0

    for (pixel in pixels) {
        val alpha = AndroidColor.alpha(pixel)
        if (alpha < 180) continue
        val r = AndroidColor.red(pixel)
        val g = AndroidColor.green(pixel)
        val b = AndroidColor.blue(pixel)
        fallbackR += r
        fallbackG += g
        fallbackB += b
        fallbackCount++

        AndroidColor.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val value = hsv[2]

        // Skip near-pure black/white/gray for primary hue voting
        if (value < 0.14f || value > 0.96f || sat < 0.16f) continue

        val bucket = ((hue / 20f).toInt()).coerceIn(0, 17)
        val weight = (0.35f + sat * 1.4f) * (1f - abs(value - 0.56f))
        bucketWeights[bucket] += weight
        bucketR[bucket] += r * weight
        bucketG[bucket] += g * weight
        bucketB[bucket] += b * weight
    }

    var bestBucket = -1
    var maxWeight = 0f
    for (i in bucketWeights.indices) {
        if (bucketWeights[i] > maxWeight) {
            maxWeight = bucketWeights[i]
            bestBucket = i
        }
    }

    return if (bestBucket >= 0 && maxWeight > 0f) {
        val r = (bucketR[bestBucket] / maxWeight).toInt().coerceIn(0, 255)
        val g = (bucketG[bestBucket] / maxWeight).toInt().coerceIn(0, 255)
        val b = (bucketB[bestBucket] / maxWeight).toInt().coerceIn(0, 255)
        Color(r, g, b)
    } else if (fallbackCount > 0) {
        Color(
            (fallbackR / fallbackCount).toInt().coerceIn(0, 255),
            (fallbackG / fallbackCount).toInt().coerceIn(0, 255),
            (fallbackB / fallbackCount).toInt().coerceIn(0, 255)
        )
    } else {
        null
    }
}

private fun buildAtmosphericThemeFromSeedColor(seed: Color): CoverAdaptiveTheme {
    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(seed.toArgb(), hsv)
    val hue = hsv[0]
    val baseSat = hsv[1].coerceIn(0.22f, 0.72f)

    // Smooth Tomato-style immersive gradient: rich toned top -> velvety mid -> deep dark bottom
    val topColor = hsvToColor(hue, (baseSat * 0.88f).coerceIn(0.24f, 0.68f), 0.42f)
    val midColor = hsvToColor(hue, (baseSat * 0.78f).coerceIn(0.20f, 0.60f), 0.23f)
    val bottomColor = hsvToColor(hue, (baseSat * 0.62f).coerceIn(0.14f, 0.46f), 0.11f)
    val accentColor = hsvToColor(hue, (baseSat * 1.15f).coerceIn(0.42f, 0.84f), 0.94f)
    val surfaceTint = hsvToColor(hue, (baseSat * 0.55f).coerceIn(0.16f, 0.48f), 0.30f)

    return CoverAdaptiveTheme(
        topColor = topColor,
        midColor = midColor,
        bottomColor = bottomColor,
        accentColor = accentColor,
        surfaceTint = surfaceTint
    )
}

private fun hsvToColor(h: Float, s: Float, v: Float): Color {
    val argb = AndroidColor.HSVToColor(floatArrayOf(h, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))
    return Color(argb)
}
