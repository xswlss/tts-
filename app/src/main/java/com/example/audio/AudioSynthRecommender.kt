package com.example.audio

import com.example.data.local.BookEntity
import com.example.data.local.ReadingActivitySessionEntity
import com.example.data.network.AudioSynthJobDto
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class SynthRecommendation(
    val recommendedCount: Int,
    val reasonText: String,
    val dailyListeningMinutes: Int,
    val triggersVllm: Boolean,
    val estimatedDaysCovered: Float,
    val estimatedTotalChars: Long
)

data class ChapterBatchPlan(
    val startChapterIndex: Int,
    val targetIndices: List<Int>,
    val skippedInRange: List<Int>,
    val remainingMissingCount: Int,
    val allRemainingMissingIndices: List<Int>
)

object AudioSynthRecommender {

    private val CLEAN_PRESETS = listOf(3, 5, 10, 15, 20, 30, 50, 80, 100, 150, 200)
    private const val WINDOW_MS = 14L * 24L * 60L * 60L * 1000L
    private const val BASE_CHARS_PER_MIN = 290f

    fun collectActiveQueuedChapters(jobs: List<AudioSynthJobDto>, bookId: String): Set<Int> {
        val queued = LinkedHashSet<Int>()
        for (job in jobs) {
            if (job.bookId != bookId) continue
            if (job.status != "pending" && job.status != "running") continue
            val targets = job.targetChapterIndices
            if (!targets.isNullOrEmpty()) {
                queued.addAll(targets)
            } else {
                for (i in job.chapterStart..job.chapterEnd) {
                    if (i >= 0) queued.add(i)
                }
            }
        }
        return queued
    }

    fun computeChapterBatchPlan(
        totalChapters: Int,
        startChapterIndex: Int,
        desiredCount: Int,
        existingAudioIndices: Set<Int>,
        activeQueuedIndices: Set<Int>
    ): ChapterBatchPlan {
        val safeTotal = max(1, totalChapters)
        val safeStart = startChapterIndex.coerceIn(0, safeTotal - 1)
        val blocked = existingAudioIndices + activeQueuedIndices

        val allMissing = ArrayList<Int>()
        for (i in safeStart until safeTotal) {
            if (i !in blocked) allMissing.add(i)
        }

        val cappedDesired = desiredCount.coerceIn(0, allMissing.size)
        val targets = if (cappedDesired <= 0) emptyList() else allMissing.take(cappedDesired)

        val skipped = if (targets.isEmpty()) {
            emptyList()
        } else {
            val end = targets.last()
            (safeStart..end).filter { it in blocked }
        }

        return ChapterBatchPlan(
            startChapterIndex = safeStart,
            targetIndices = targets,
            skippedInRange = skipped,
            remainingMissingCount = allMissing.size,
            allRemainingMissingIndices = allMissing
        )
    }

    fun recommendSweetSpot(
        book: BookEntity,
        sessions: List<ReadingActivitySessionEntity>,
        speechRate: Float,
        existingAudioIndices: Set<Int>,
        activeQueuedIndices: Set<Int>,
        startChapterIndex: Int,
        remainingCuBalance: Double? = null,
        vllmCharThreshold: Int = 8000,
        nowMs: Long = System.currentTimeMillis()
    ): SynthRecommendation {
        val safeTotal = max(1, book.totalChapters)
        val safeStart = startChapterIndex.coerceIn(0, safeTotal - 1)
        val blocked = existingAudioIndices + activeQueuedIndices
        val remainingMissing = (safeStart until safeTotal).count { it !in blocked }

        if (remainingMissing <= 0) {
            return SynthRecommendation(
                recommendedCount = 0,
                reasonText = "后续章节均已压制或排队中喵~",
                dailyListeningMinutes = 0,
                triggersVllm = false,
                estimatedDaysCovered = 0f,
                estimatedTotalChars = 0L
            )
        }

        val cutoff = nowMs - WINDOW_MS
        val recentListening = sessions.filter {
            it.sessionType.equals("LISTENING", ignoreCase = true) &&
                it.startedAt >= cutoff &&
                it.durationSeconds >= 30L
        }
        val bookListening = recentListening.filter { it.bookId == book.id }

        fun dailyAvgMinutes(list: List<ReadingActivitySessionEntity>): Float? {
            if (list.isEmpty()) return null
            val totalSec = list.sumOf { it.durationSeconds }.toFloat()
            val activeDays = list.map { it.startedAt / (24L * 60L * 60L * 1000L) }.distinct().size.coerceAtLeast(1)
            return (totalSec / 60f) / activeDays.toFloat()
        }

        val globalDailyMin = dailyAvgMinutes(recentListening)
        val bookDailyMin = dailyAvgMinutes(bookListening)

        val blendedDailyMin = when {
            bookListening.size >= 2 && bookDailyMin != null && globalDailyMin != null ->
                bookDailyMin * 0.7f + globalDailyMin * 0.3f
            bookDailyMin != null -> bookDailyMin
            globalDailyMin != null -> globalDailyMin
            else -> 35f // Cold-start default: 35 min/day commuter listening
        }.coerceIn(10f, 360f)

        val avgSessionMin = if (recentListening.isNotEmpty()) {
            (recentListening.sumOf { it.durationSeconds }.toFloat() / 60f / recentListening.size)
                .coerceIn(8f, 180f)
        } else {
            22f
        }

        val avgChapterChars = if (book.totalWordCount > 0L && book.totalChapters > 0) {
            (book.totalWordCount.toDouble() / book.totalChapters.toDouble()).toFloat().coerceIn(700f, 12000f)
        } else {
            2800f
        }

        val effectiveCharsPerMin = BASE_CHARS_PER_MIN * speechRate.coerceIn(0.6f, 2.5f)
        val dailyChapters = (blendedDailyMin * effectiveCharsPerMin) / avgChapterChars
        val sessionChapters = (avgSessionMin * effectiveCharsPerMin) / avgChapterChars

        // Sweet spot target: ~1.5 days of listening or 2 full listening sessions
        var rawTarget = max(dailyChapters * 1.5f, sessionChapters * 2.0f)

        // If user listens >= 15 min/day, snap lower bound up to vLLM threshold so they unlock highest CU efficiency
        val vllmMinChapters = ceil(vllmCharThreshold.toDouble() / avgChapterChars.toDouble()).toInt().coerceAtLeast(1)
        if (blendedDailyMin >= 15f && rawTarget < vllmMinChapters) {
            rawTarget = vllmMinChapters.toFloat()
        }

        // Round to nearest clean preset
        var snapped = CLEAN_PRESETS.minByOrNull { kotlin.math.abs(it - rawTarget) } ?: 10
        if (blendedDailyMin >= 15f && snapped < vllmMinChapters) {
            snapped = CLEAN_PRESETS.firstOrNull { it >= vllmMinChapters } ?: vllmMinChapters
        }

        // Guard against exceeding 60% of remaining CU balance (vLLM ~ 174k chars/CU)
        if (remainingCuBalance != null && remainingCuBalance > 0.05) {
            val safeCharsBudget = remainingCuBalance * 0.60 * 174_000.0
            val maxByCu = max(1, (safeCharsBudget / avgChapterChars).toInt())
            snapped = min(snapped, maxByCu)
        }

        val finalCount = snapped.coerceIn(1, remainingMissing)
        val estimatedTotalChars = (finalCount * avgChapterChars).toLong()
        val triggersVllm = estimatedTotalChars >= vllmCharThreshold
        val estimatedDays = if (dailyChapters > 0.1f) finalCount / dailyChapters else 1.5f

        val daysLabel = when {
            estimatedDays < 0.8f -> "约半天听量"
            estimatedDays < 1.3f -> "约够听 1 天"
            else -> "约够听 ${estimatedDays.roundToInt().coerceAtLeast(1)} 天"
        }
        val historyTag = if (recentListening.isEmpty()) "按日听35分估算" else "按你日均听 ${blendedDailyMin.roundToInt()} 分"
        val vllmTag = if (triggersVllm) "，直达 vLLM 省算力" else ""

        return SynthRecommendation(
            recommendedCount = finalCount,
            reasonText = "$historyTag · $daysLabel$vllmTag",
            dailyListeningMinutes = blendedDailyMin.roundToInt(),
            triggersVllm = triggersVllm,
            estimatedDaysCovered = estimatedDays,
            estimatedTotalChars = estimatedTotalChars
        )
    }
}
