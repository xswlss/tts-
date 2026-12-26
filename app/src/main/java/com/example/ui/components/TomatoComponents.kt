package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.example.audio.AudioPlaybackState
import com.example.data.local.BookEntity
import com.example.data.network.parseAiTags
import com.example.ui.theme.CoverPalettePairs
import com.example.ui.theme.TomatoGradientBrush
import com.example.ui.theme.TomatoOrange
import com.example.ui.theme.TomatoRed
import com.example.ui.theme.WarmGold
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

fun formatWordCount(words: Long): String {
    return when {
        words <= 0L -> ""
        words >= 10_000L -> String.format(Locale.US, "%.1f万字", words / 10_000.0)
        else -> "${words}字"
    }
}

fun formatDurationZh(totalSeconds: Long): String {
    val minutes = totalSeconds / 60
    val hours = minutes / 60
    val remMins = minutes % 60
    return when {
        hours > 0 -> "${hours}小时${remMins}分"
        minutes > 0 -> "${minutes}分钟"
        totalSeconds > 0 -> "${totalSeconds}秒"
        else -> "0分钟"
    }
}

@Composable
fun BookCoverCard(
    title: String,
    author: String,
    coverUrl: String?,
    colorSeed: Int,
    modifier: Modifier = Modifier,
    wordCount: Long = 0L,
    sourceBadge: String? = null,
    showWordCountBadge: Boolean = true,
    showSourceBadge: Boolean = true,
    cornerRadius: Dp = 8.dp,
    preserveAspectRatio: Boolean = true,
    showShadow: Boolean = true
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .then(if (preserveAspectRatio) Modifier.aspectRatio(0.75f) else Modifier)
            .then(if (showShadow) Modifier.shadow(elevation = 3.dp, shape = shape, clip = false) else Modifier)
            .then(if (cornerRadius > 0.dp) Modifier.clip(shape) else Modifier)
    ) {
        val model: Any? = remember(coverUrl) {
            when {
                coverUrl.isNullOrBlank() -> null
                coverUrl.startsWith("http://") || coverUrl.startsWith("https://") -> coverUrl
                else -> File(coverUrl).takeIf { it.exists() }
            }
        }

        if (model != null) {
            SubcomposeAsyncImage(
                model = model,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                error = {
                    TypographicBookCover(title = title, author = author, colorSeed = colorSeed)
                },
                loading = {
                    TypographicBookCover(title = title, author = author, colorSeed = colorSeed)
                }
            )
        } else {
            TypographicBookCover(title = title, author = author, colorSeed = colorSeed)
        }

        if (showWordCountBadge && wordCount > 0L) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.56f))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = formatWordCount(wordCount),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    maxLines = 1
                )
            }
        }

        if (showSourceBadge && !sourceBadge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        if (sourceBadge == "本地") Color(0xFF1F2937).copy(alpha = 0.72f)
                        else TomatoRed.copy(alpha = 0.88f)
                    )
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = sourceBadge,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun TypographicBookCover(
    title: String,
    author: String,
    colorSeed: Int,
    modifier: Modifier = Modifier
) {
    val pair = CoverPalettePairs[abs(colorSeed) % CoverPalettePairs.size]
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(pair.first, pair.second)
                )
            )
    ) {
        // Book spine highlight strip
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(6.dp)
                .background(Color.White.copy(alpha = 0.16f))
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 10.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)
                .border(0.75.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        lineHeight = 17.sp
                    ),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Column {
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height(2.dp)
                            .background(Color.White.copy(alpha = 0.65f))
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = author.ifBlank { "佚名" },
                        color = Color.White.copy(alpha = 0.84f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun AnimatedAudioWave(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = TomatoRed
) {
    // Single phase ticker only while actively playing (0 CPU / 0 recompositions when paused)
    val phaseState = if (isPlaying) {
        val infinite = rememberInfiniteTransition(label = "audio_wave")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1050, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wave_phase"
        )
    } else {
        null
    }

    Canvas(
        modifier = modifier
            .width(20.dp)
            .height(16.dp)
    ) {
        val count = 4
        val gapPx = 2.5.dp.toPx()
        val barW = ((size.width - gapPx * (count - 1)) / count).coerceAtLeast(1.5.dp.toPx())
        val radius = CornerRadius(barW * 0.5f, barW * 0.5f)
        val phase = phaseState?.value ?: 0f

        for (i in 0 until count) {
            val fraction = if (phaseState != null) {
                val wave = sin(phase + i * 1.15f + if (i == 2) 0.5f else 0f)
                0.28f + 0.70f * ((wave + 1f) * 0.5f)
            } else {
                0.30f + (i % 2) * 0.22f
            }
            val barH = (size.height * fraction).coerceAtLeast(barW)
            val x = i * (barW + gapPx)
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, size.height - barH),
                size = Size(barW, barH),
                cornerRadius = radius
            )
        }
    }
}

@Composable
fun FloatingMiniAudioBar(
    state: AudioPlaybackState,
    onOpenPlayer: () -> Unit,
    onTogglePlay: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .pressScaleFeedback(pressedScale = 0.98f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenPlayer)
            .testTag("mini_audio_bar"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCoverCard(
                title = state.bookTitle,
                author = state.bookAuthor,
                coverUrl = state.coverUrl,
                colorSeed = state.coverColorSeed,
                modifier = Modifier.width(34.dp),
                cornerRadius = 6.dp
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = state.bookTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    AnimatedAudioWave(isPlaying = state.isPlaying)
                }
                Text(
                    text = state.chapterTitle.ifBlank { state.voiceDisplayName },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier.testTag("mini_audio_toggle_button")
            ) {
                if (state.isBuffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = TomatoRed
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(TomatoGradientBrush),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = state.isPlaying,
                            transitionSpec = {
                                (scaleIn(initialScale = 0.72f, animationSpec = tween(160)) + fadeIn(tween(140))) togetherWith
                                    (scaleOut(targetScale = 0.72f, animationSpec = tween(120)) + fadeOut(tween(120)))
                            },
                            label = "mini_play_pause_icon"
                        ) { playing ->
                            Icon(
                                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playing) "暂停听书" else "继续听书",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("mini_audio_close_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "关闭迷你听书条",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

fun sourceBadgeLabel(sourceType: String): String = when (sourceType) {
    "LOCAL_TXT", "LOCAL_EPUB" -> "本地"
    "AI_URL" -> "AI下载"
    "AI_TEXT" -> "AI直传"
    else -> "服务端"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BookDetailAiSheet(
    book: BookEntity,
    onDismiss: () -> Unit,
    onReadNow: () -> Unit,
    onListenNow: () -> Unit,
    onDownloadOffline: (() -> Unit)? = null,
    onQuickSynthAudio: (() -> Unit)? = null,
    onSaveAiReview: (tags: List<String>, summary: String, warnings: String, rating: Float) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initialTags = remember(book.aiTagsJson) { parseAiTags(book.aiTagsJson) }
    var editingAi by remember { mutableStateOf(false) }
    var tagsInput by remember(book.id, book.aiTagsJson) { mutableStateOf(initialTags.joinToString("，")) }
    var summaryInput by remember(book.id, book.aiReviewSummary) { mutableStateOf(book.aiReviewSummary) }
    var warningsInput by remember(book.id, book.aiWarningNotes) { mutableStateOf(book.aiWarningNotes) }
    var ratingInput by remember(book.id, book.aiRating) {
        mutableStateOf(if (book.aiRating > 0f) book.aiRating.toString() else "8.8")
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                BookCoverCard(
                    title = book.title,
                    author = book.author,
                    coverUrl = book.coverUrl,
                    colorSeed = book.coverColorSeed,
                    wordCount = book.totalWordCount,
                    sourceBadge = sourceBadgeLabel(book.sourceType),
                    modifier = Modifier.width(88.dp)
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${book.author} · ${book.category}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "共 ${book.totalChapters} 章 · 已读 ${book.progressPercent}%（第 ${book.currentChapterIndex + 1} 章）",
                        style = MaterialTheme.typography.bodySmall,
                        color = TomatoRed
                    )
                    if (book.description.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = book.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // AI Tags & Anti-Mine Review Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = TomatoRed,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "AI 自定义标签与排雷简评",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = { editingAi = !editingAi }) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "编辑 AI 排雷简评",
                                tint = TomatoRed,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (!editingAi) {
                        if (book.aiRating > 0f) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.Star,
                                    contentDescription = null,
                                    tint = WarmGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = String.format(Locale.US, "AI 综合推荐指数 %.1f / 10", book.aiRating),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = WarmGold
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                        }

                        if (initialTags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                initialTags.forEach { tag ->
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = MaterialTheme.colorScheme.surface
                                    ) {
                                        Text(
                                            text = "# $tag",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = TomatoRed,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }

                        if (book.aiReviewSummary.isNotBlank()) {
                            Text(
                                text = book.aiReviewSummary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            Text(
                                text = "暂无简评，点右上角记录笔记或让 AI 试读生成。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (book.aiWarningNotes.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.WarningAmber,
                                        contentDescription = null,
                                        tint = WarmGold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "排雷提示：${book.aiWarningNotes}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = tagsInput,
                            onValueChange = { tagsInput = it },
                            label = { Text("自定义标签（逗号分隔）") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = ratingInput,
                            onValueChange = { ratingInput = it },
                            label = { Text("推荐评分 (0-10)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = summaryInput,
                            onValueChange = { summaryInput = it },
                            label = { Text("AI 简评摘要") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = warningsInput,
                            onValueChange = { warningsInput = it },
                            label = { Text("毒点 / 排雷说明") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                val parsedTags = tagsInput
                                    .split(",", "，", "、", " ")
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                val rating = ratingInput.toFloatOrNull()?.coerceIn(0f, 10f) ?: 0f
                                onSaveAiReview(parsedTags, summaryInput.trim(), warningsInput.trim(), rating)
                                editingAi = false
                            },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text("保存 AI 简评")
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(14.dp))

            val isCloudSyncedBook = !book.isLocal || book.audioChaptersCount > 0
            val showOffline = isCloudSyncedBook && onDownloadOffline != null
            val showQuickSynth = isCloudSyncedBook && onQuickSynthAudio != null
            if (showOffline || showQuickSynth) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (showOffline) {
                        OutlinedButton(
                            onClick = onDownloadOffline!!,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("sheet_download_offline_button"),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("整本离线", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (showQuickSynth) {
                        OutlinedButton(
                            onClick = onQuickSynthAudio!!,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("sheet_quick_synth_button"),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Icon(Icons.Filled.GraphicEq, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (book.audioChaptersCount > 0) "压制语音 (${book.audioChaptersCount})" else "压制语音",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onReadNow,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .pressScaleFeedback(pressedScale = 0.96f)
                        .testTag("sheet_read_button"),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("开始阅读")
                }
                Button(
                    onClick = onListenNow,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .pressScaleFeedback(pressedScale = 0.96f)
                        .testTag("sheet_listen_button"),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = TomatoRed)
                ) {
                    Icon(Icons.Filled.Headphones, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("立即听书")
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
