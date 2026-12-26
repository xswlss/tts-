package com.example.audio

import com.example.audio.cleanup.SmartSegmentationEngine
import com.example.audio.cleanup.SpokenUtteranceSegment
import com.example.data.network.ChapterAudioCueDto
import kotlin.math.roundToLong

data class EdgeChapterChunkPlan(
    val chunkIndex: Int,
    val paragraphIndices: List<Int>,
    val text: String,
    val charCount: Int,
    val estimatedDurationMs: Long,
    val segments: List<SpokenUtteranceSegment> = emptyList()
)

/**
 * Packs a chapter's paragraphs into progressive-sized Edge-TTS chunks:
 * - Chunk 0 (~130 chars, ~25s audio): synthesizes in ~1s for instant start-of-playback.
 * - Chunk 1 (~360 chars, ~70s audio): ready long before Chunk 0 finishes.
 * - Chunk 2+ (~580 chars, ~115s audio): minimizes WebSocket round-trips (6 chunks vs 60 paragraphs)
 *   for completely gapless chapter listening and accurate second-level timeline seeking.
 */
object EdgeChapterPlanner {

    private const val FIRST_CHUNK_MAX_CHARS = 130
    private const val SECOND_CHUNK_MAX_CHARS = 360
    private const val STEADY_CHUNK_MAX_CHARS = 580

    fun buildPlan(
        paragraphs: List<String>,
        prosodyRatePercent: Int = 0
    ): List<EdgeChapterChunkPlan> {
        if (paragraphs.isEmpty()) return emptyList()

        val chunks = ArrayList<EdgeChapterChunkPlan>()
        val curIndices = ArrayList<Int>()
        val curText = StringBuilder()

        fun maxCharsFor(chunkIdx: Int): Int = when (chunkIdx) {
            0 -> FIRST_CHUNK_MAX_CHARS
            1 -> SECOND_CHUNK_MAX_CHARS
            else -> STEADY_CHUNK_MAX_CHARS
        }

        fun flush() {
            if (curIndices.isEmpty()) return
            val merged = curText.toString().trim()
            if (merged.isEmpty()) {
                curIndices.clear()
                curText.setLength(0)
                return
            }
            val idx = chunks.size
            val charCount = merged.count { !it.isWhitespace() }.coerceAtLeast(1)
            chunks.add(
                EdgeChapterChunkPlan(
                    chunkIndex = idx,
                    paragraphIndices = curIndices.toList(),
                    text = merged,
                    charCount = charCount,
                    estimatedDurationMs = estimateDurationMs(merged, prosodyRatePercent)
                )
            )
            curIndices.clear()
            curText.setLength(0)
        }

        for (i in paragraphs.indices) {
            val clean = paragraphs[i].trim()
            if (clean.isEmpty()) continue
            val limit = maxCharsFor(chunks.size)
            val candidateLen = if (curText.isEmpty()) clean.length else curText.length + 1 + clean.length
            if (curIndices.isNotEmpty() && candidateLen > limit) {
                flush()
            }
            if (curText.isNotEmpty()) curText.append('\n')
            curText.append(clean)
            curIndices.add(i)
        }
        flush()
        return chunks
    }

    /**
     * Progressive chunk packer over [SpokenUtteranceSegment] units so ultra-long single paragraphs
     * (with or without punctuation) strictly honor the 130 / 360 / 580 char targets for fast
     * first-byte playback while preserving exact originating paragraph & character spans.
     */
    fun buildPlanFromSegments(
        segments: List<SpokenUtteranceSegment>,
        prosodyRatePercent: Int = 0,
        firstMaxChars: Int = FIRST_CHUNK_MAX_CHARS,
        secondMaxChars: Int = SECOND_CHUNK_MAX_CHARS,
        steadyMaxChars: Int = STEADY_CHUNK_MAX_CHARS
    ): List<EdgeChapterChunkPlan> {
        if (segments.isEmpty()) return emptyList()
        val chunks = ArrayList<EdgeChapterChunkPlan>()
        val curSegments = ArrayList<SpokenUtteranceSegment>()
        val curParagraphSet = LinkedHashSet<Int>()
        val curText = StringBuilder()
        val segEngine = SmartSegmentationEngine()

        fun maxCharsFor(chunkIdx: Int): Int = when (chunkIdx) {
            0 -> firstMaxChars.coerceAtLeast(40)
            1 -> secondMaxChars.coerceAtLeast(firstMaxChars)
            else -> steadyMaxChars.coerceAtLeast(secondMaxChars)
        }

        fun flush() {
            if (curSegments.isEmpty()) return
            val merged = curText.toString()
            if (merged.isEmpty()) {
                curSegments.clear()
                curParagraphSet.clear()
                curText.setLength(0)
                return
            }
            val idx = chunks.size
            val charCount = merged.count { !it.isWhitespace() }.coerceAtLeast(1)
            chunks.add(
                EdgeChapterChunkPlan(
                    chunkIndex = idx,
                    paragraphIndices = curParagraphSet.toList(),
                    text = merged,
                    charCount = charCount,
                    estimatedDurationMs = estimateDurationMs(merged, prosodyRatePercent),
                    segments = curSegments.toList()
                )
            )
            curSegments.clear()
            curParagraphSet.clear()
            curText.setLength(0)
        }

        val queue = ArrayDeque<SpokenUtteranceSegment>()
        segments.forEach { if (it.text.isNotEmpty()) queue.addLast(it) }

        while (queue.isNotEmpty()) {
            val seg = queue.removeFirst()
            val segText = seg.text
            if (segText.isEmpty()) continue
            val limit = maxCharsFor(chunks.size)
            val needsNewline = curSegments.isNotEmpty() && curSegments.last().rawParagraphIndex != seg.rawParagraphIndex
            val sepLen = if (needsNewline) 1 else 0
            if (curSegments.isNotEmpty() && curText.length + sepLen + segText.length > limit) {
                flush()
                queue.addFirst(seg)
                continue
            }
            if (curSegments.isEmpty() && segText.length > limit) {
                val splitAt = segEngine.findSafeWrapPoint(segText, 0, limit, segText.length)
                if (splitAt in 1 until segText.length) {
                    val leftText = segText.substring(0, splitAt)
                    val rightText = segText.substring(splitAt)
                    val rawSpan = (seg.rawEndInParagraph - seg.rawStartInParagraph).coerceAtLeast(0)
                    val rawSplitOffset = ((splitAt.toDouble() / segText.length.toDouble()) * rawSpan).toInt().coerceIn(0, rawSpan)
                    val leftSeg = seg.copy(
                        spokenEndInParagraph = seg.spokenStartInParagraph + splitAt,
                        rawEndInParagraph = seg.rawStartInParagraph + rawSplitOffset,
                        text = leftText,
                        isParagraphEnd = false
                    )
                    val rightSeg = seg.copy(
                        spokenStartInParagraph = seg.spokenStartInParagraph + splitAt,
                        rawStartInParagraph = seg.rawStartInParagraph + rawSplitOffset,
                        text = rightText
                    )
                    queue.addFirst(rightSeg)
                    queue.addFirst(leftSeg)
                    continue
                }
            }
            if (curSegments.isNotEmpty() && curSegments.last().rawParagraphIndex != seg.rawParagraphIndex) {
                curText.append('\n')
            }
            curText.append(segText)
            curParagraphSet.add(seg.rawParagraphIndex)
            curSegments.add(seg)
        }
        flush()
        return chunks
    }

    fun estimateDurationMs(text: String, prosodyRatePercent: Int = 0): Long {
        var units = 0.0
        for (ch in text) {
            units += when {
                ch.isWhitespace() -> 0.0
                ch in "。！？；.!?\n" -> 1.6
                ch in "，、：,;:" -> 0.9
                ch.code <= 0x7F -> 0.45
                else -> 1.0
            }
        }
        val baseMs = (units * 200.0).coerceAtLeast(600.0)
        val rateFactor = (1.0 + prosodyRatePercent.coerceIn(-60, 100) / 100.0).coerceIn(0.4, 2.2)
        return (baseMs / rateFactor).roundToLong().coerceAtLeast(500L)
    }

    fun chunkStartMs(durationsMs: LongArray, chunkIndex: Int): Long {
        var sum = 0L
        val end = chunkIndex.coerceIn(0, durationsMs.size)
        for (i in 0 until end) {
            sum += durationsMs[i].coerceAtLeast(0L)
        }
        return sum
    }

    fun totalDurationMs(durationsMs: LongArray): Long {
        var sum = 0L
        for (d in durationsMs) sum += d.coerceAtLeast(0L)
        return sum
    }

    /**
     * Locates (chunkIndex, offsetInsideChunkMs) for a target chapter-global millisecond position.
     */
    fun locatePosition(durationsMs: LongArray, targetGlobalMs: Long): Pair<Int, Long> {
        if (durationsMs.isEmpty()) return 0 to 0L
        val clamped = targetGlobalMs.coerceAtLeast(0L)
        var acc = 0L
        for (i in durationsMs.indices) {
            val d = durationsMs[i].coerceAtLeast(100L)
            if (clamped < acc + d || i == durationsMs.lastIndex) {
                val offset = (clamped - acc).coerceIn(0L, (d - 100L).coerceAtLeast(0L))
                return i to offset
            }
            acc += d
        }
        return durationsMs.lastIndex to 0L
    }

    /**
     * Locates the approximate chapter-global startMs for a paragraph index before exact cues arrive.
     */
    fun estimateStartMsForParagraph(
        plan: List<EdgeChapterChunkPlan>,
        durationsMs: LongArray,
        paragraphIndex: Int
    ): Long {
        if (plan.isEmpty()) return 0L
        for (chunk in plan) {
            val posInChunk = chunk.paragraphIndices.indexOf(paragraphIndex)
            if (posInChunk >= 0) {
                val base = chunkStartMs(durationsMs, chunk.chunkIndex)
                if (posInChunk == 0 || chunk.paragraphIndices.size <= 1) return base
                val dur = durationsMs.getOrElse(chunk.chunkIndex) { chunk.estimatedDurationMs }
                val frac = posInChunk.toDouble() / chunk.paragraphIndices.size.toDouble()
                return base + (dur * frac).roundToLong()
            }
        }
        val next = plan.firstOrNull { (it.paragraphIndices.firstOrNull() ?: Int.MAX_VALUE) > paragraphIndex }
        return if (next != null) chunkStartMs(durationsMs, next.chunkIndex) else 0L
    }

    /**
     * Merges synthesized chunk cues (exact SentenceBoundary) and estimated paragraph spans (for not-yet-synthesized chunks)
     * into a unified chapter-wide cue list for ChapterTimelineAligner.
     */
    fun buildChapterCues(
        plan: List<EdgeChapterChunkPlan>,
        paragraphs: List<String>,
        durationsMs: LongArray,
        chunkCues: Array<List<EdgeSentenceCue>?>
    ): List<ChapterAudioCueDto> {
        val out = ArrayList<ChapterAudioCueDto>()
        var offsetMs = 0L
        for (chunk in plan) {
            val dur = durationsMs.getOrElse(chunk.chunkIndex) { chunk.estimatedDurationMs }.coerceAtLeast(100L)
            val realCues = chunkCues.getOrNull(chunk.chunkIndex)
            if (!realCues.isNullOrEmpty()) {
                for (c in realCues) {
                    val s = offsetMs + c.startMs.coerceIn(0L, dur)
                    val e = offsetMs + c.endMs.coerceIn(c.startMs + 40L, dur.coerceAtLeast(c.startMs + 40L))
                    out.add(ChapterAudioCueDto(startMs = s, endMs = e, text = c.text))
                }
            } else if (chunk.segments.isNotEmpty()) {
                // Segment-level proportional spans keep exact raw coordinates even when a single paragraph splits across chunks
                val weights = chunk.segments.map { seg ->
                    seg.text.count { !it.isWhitespace() }.coerceAtLeast(1)
                }
                val totalW = weights.sum().coerceAtLeast(1).toDouble()
                var cur = offsetMs
                for (j in chunk.segments.indices) {
                    val seg = chunk.segments[j]
                    val share = if (j == chunk.segments.lastIndex) {
                        (offsetMs + dur - cur).coerceAtLeast(50L)
                    } else {
                        ((weights[j] / totalW) * dur).roundToLong().coerceAtLeast(50L)
                    }
                    out.add(
                        ChapterAudioCueDto(
                            startMs = cur,
                            endMs = cur + share,
                            text = seg.text,
                            paragraphIndex = seg.rawParagraphIndex,
                            charStart = seg.spokenStartInParagraph,
                            charEnd = seg.spokenEndInParagraph
                        )
                    )
                    cur += share
                }
            } else {
                // Proportional span per paragraph inside pending chunk so scrubbing/highlighting works immediately
                val weights = chunk.paragraphIndices.map { idx ->
                    paragraphs.getOrNull(idx)?.count { !it.isWhitespace() }?.coerceAtLeast(1) ?: 1
                }
                val totalW = weights.sum().coerceAtLeast(1).toDouble()
                var cur = offsetMs
                for (j in chunk.paragraphIndices.indices) {
                    val pIdx = chunk.paragraphIndices[j]
                    val pText = paragraphs.getOrNull(pIdx).orEmpty()
                    val share = if (j == chunk.paragraphIndices.lastIndex) {
                        (offsetMs + dur - cur).coerceAtLeast(50L)
                    } else {
                        ((weights[j] / totalW) * dur).roundToLong().coerceAtLeast(50L)
                    }
                    out.add(
                        ChapterAudioCueDto(
                            startMs = cur,
                            endMs = cur + share,
                            text = pText,
                            paragraphIndex = pIdx,
                            charStart = 0,
                            charEnd = pText.length
                        )
                    )
                    cur += share
                }
            }
            offsetMs += dur
        }
        return out
    }
}
