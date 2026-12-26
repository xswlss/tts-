package com.example.audio

import com.example.data.network.ChapterAudioCueDto
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

data class AlignedAudioSegment(
    val startMs: Long,
    val endMs: Long,
    val paragraphIndex: Int,
    val charStartInParagraph: Int,
    val charEndInParagraph: Int,
    val text: String
)

data class ChapterAudioTimeline(
    val segments: List<AlignedAudioSegment>,
    val totalDurationMs: Long,
    val isExactAligned: Boolean
) {
    fun findSegmentAt(positionMs: Long): AlignedAudioSegment? {
        if (segments.isEmpty()) return null
        val pos = positionMs.coerceAtLeast(0L)
        var lo = 0
        var hi = segments.lastIndex
        var candidate: AlignedAudioSegment? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val seg = segments[mid]
            if (pos < seg.startMs) {
                hi = mid - 1
            } else if (pos >= seg.endMs) {
                candidate = seg
                lo = mid + 1
            } else {
                return seg
            }
        }
        return candidate ?: segments.first()
    }

    fun startMsForParagraph(paragraphIndex: Int): Long {
        if (segments.isEmpty()) return 0L
        val exact = segments.firstOrNull { it.paragraphIndex == paragraphIndex }
        if (exact != null) return exact.startMs
        val next = segments.firstOrNull { it.paragraphIndex > paragraphIndex }
        if (next != null) return next.startMs
        return segments.last().startMs
    }

    fun nextSegmentStartMs(positionMs: Long): Long {
        if (segments.isEmpty()) return positionMs
        val next = segments.firstOrNull { it.startMs > positionMs + 150L }
        return next?.startMs ?: totalDurationMs
    }

    fun prevSegmentStartMs(positionMs: Long): Long {
        if (segments.isEmpty()) return 0L
        val prev = segments.lastOrNull { it.startMs < positionMs - 1500L }
        return prev?.startMs ?: 0L
    }
}

/**
 * Zero-drift chapter audio-to-text timeline aligner.
 *
 * Separates spoken body sentences inside each paragraph (ignoring blank/decorative divider lines)
 * and maps either:
 * 1) Exact millisecond cues (from AI/MCP JSON cues or SRT/VTT/LRC subtitles) directly onto
 *    the exact (paragraphIndex, charStart, charEnd) spans in the chapter body; OR
 * 2) When raw chapter audio has no subtitle cues, builds a weighted Chinese/English spoken-cadence
 *    timeline calibrated to ExoPlayer's true durationMs.
 */
object ChapterTimelineAligner {

    private data class NormalizedCharPos(
        val normChar: Char,
        val paragraphIndex: Int,
        val charIndex: Int
    )

    private data class SentenceSpan(
        val paragraphIndex: Int,
        val charStart: Int,
        val charEnd: Int,
        val text: String,
        val weight: Double
    )

    fun buildTimeline(
        chapterTitle: String,
        paragraphs: List<String>,
        cues: List<ChapterAudioCueDto>,
        durationMs: Long
    ): ChapterAudioTimeline {
        if (paragraphs.isEmpty()) {
            return ChapterAudioTimeline(emptyList(), durationMs.coerceAtLeast(0L), isExactAligned = false)
        }
        val validCues = cues
            .filter { it.endMs > it.startMs && it.text.isNotBlank() }
            .sortedBy { it.startMs }

        if (validCues.isNotEmpty()) {
            val aligned = alignExactCues(chapterTitle, paragraphs, validCues, durationMs)
            if (aligned.segments.isNotEmpty()) {
                return aligned
            }
        }
        return buildWeightedTimeline(paragraphs, durationMs)
    }

    private fun alignExactCues(
        chapterTitle: String,
        paragraphs: List<String>,
        cues: List<ChapterAudioCueDto>,
        reportedDurationMs: Long
    ): ChapterAudioTimeline {
        val normMap = buildNormalizedBodyMap(paragraphs)
        val normBodyString = buildString(normMap.size) {
            normMap.forEach { append(it.normChar) }
        }
        val normTitle = normalizeForMatch(chapterTitle)

        var cursor = 0
        var lastParagraphIndex = 0
        val rawSegments = ArrayList<AlignedAudioSegment>(cues.size)

        for (cue in cues) {
            // 1. Prefer server-verified exact coordinates when valid inside paragraph bounds
            val serverPara = cue.paragraphIndex
            if (serverPara != null && serverPara in paragraphs.indices) {
                val pText = paragraphs[serverPara]
                val s = (cue.charStart ?: 0).coerceIn(0, pText.length)
                val e = (cue.charEnd ?: pText.length).coerceIn(s, pText.length)
                if (e > s) {
                    rawSegments.add(
                        AlignedAudioSegment(
                            startMs = cue.startMs.coerceAtLeast(0L),
                            endMs = cue.endMs.coerceAtLeast(cue.startMs + 50L),
                            paragraphIndex = serverPara,
                            charStartInParagraph = s,
                            charEndInParagraph = e,
                            text = pText.substring(s, e)
                        )
                    )
                    lastParagraphIndex = serverPara
                    // Advance local cursor past half-open [0, e) so stripped punctuation at e-1 never skips next sentence's first char
                    while (cursor < normMap.size &&
                        normMap[cursor].paragraphIndex == serverPara &&
                        normMap[cursor].charIndex < e
                    ) {
                        cursor++
                    }
                    continue
                }
            }

            // 2. Local verbatim sliding-window alignment onto chapter body
            val normCue = normalizeForMatch(cue.text)
            if (normCue.isEmpty()) {
                rawSegments.add(
                    AlignedAudioSegment(
                        startMs = cue.startMs.coerceAtLeast(0L),
                        endMs = cue.endMs.coerceAtLeast(cue.startMs + 50L),
                        paragraphIndex = lastParagraphIndex,
                        charStartInParagraph = 0,
                        charEndInParagraph = paragraphs[lastParagraphIndex].length,
                        text = cue.text
                    )
                )
                continue
            }

            // If audio starts by reading the chapter title before paragraph 0
            if (cursor == 0 && normTitle.isNotEmpty() && (normCue == normTitle || normTitle.contains(normCue) || normCue.contains(normTitle))) {
                rawSegments.add(
                    AlignedAudioSegment(
                        startMs = cue.startMs.coerceAtLeast(0L),
                        endMs = cue.endMs.coerceAtLeast(cue.startMs + 50L),
                        paragraphIndex = 0,
                        charStartInParagraph = 0,
                        charEndInParagraph = 0,
                        text = chapterTitle.ifBlank { cue.text }
                    )
                )
                continue
            }

            val windowEnd = min(normBodyString.length, cursor + max(260, normCue.length * 6))
            var foundIdx = -1
            if (cursor < windowEnd) {
                foundIdx = normBodyString.indexOf(normCue, startIndex = cursor)
                if (foundIdx > windowEnd) foundIdx = -1
            }

            // Partial prefix/suffix anchor fallback when minor punctuation/ASR mismatch occurs
            if (foundIdx == -1 && normCue.length >= 4 && cursor < windowEnd) {
                val anchorLen = min(8, normCue.length)
                val prefix = normCue.substring(0, anchorLen)
                val idx = normBodyString.indexOf(prefix, startIndex = cursor)
                if (idx in cursor..windowEnd) {
                    foundIdx = idx
                }
            }
            if (foundIdx == -1 && normCue.length >= 6 && cursor < windowEnd) {
                val midStart = normCue.length / 3
                val midAnchor = normCue.substring(midStart, min(normCue.length, midStart + 6))
                val idx = normBodyString.indexOf(midAnchor, startIndex = cursor)
                if (idx in cursor..windowEnd) {
                    foundIdx = max(cursor, idx - midStart)
                }
            }

            if (foundIdx != -1 && foundIdx < normMap.size) {
                val startPos = normMap[foundIdx]
                val endNormIdx = (foundIdx + normCue.length - 1).coerceIn(foundIdx, normMap.lastIndex)
                val endPos = normMap[endNormIdx]
                val paraIdx = startPos.paragraphIndex
                val pText = paragraphs[paraIdx]
                val charStart = startPos.charIndex.coerceIn(0, pText.length)
                val rawEnd = if (endPos.paragraphIndex == paraIdx) {
                    expandTrailingPunctuation(pText, endPos.charIndex + 1)
                } else {
                    pText.length
                }
                val charEnd = rawEnd.coerceIn(charStart, pText.length)

                rawSegments.add(
                    AlignedAudioSegment(
                        startMs = cue.startMs.coerceAtLeast(0L),
                        endMs = cue.endMs.coerceAtLeast(cue.startMs + 50L),
                        paragraphIndex = paraIdx,
                        charStartInParagraph = charStart,
                        charEndInParagraph = charEnd,
                        text = pText.substring(charStart, charEnd)
                    )
                )
                lastParagraphIndex = endPos.paragraphIndex
                cursor = (endNormIdx + 1).coerceAtMost(normMap.size)
            } else {
                // Keep progress monotonic even if a cue is an intro/outro or unrecognized ad-lib
                val pText = paragraphs[lastParagraphIndex]
                rawSegments.add(
                    AlignedAudioSegment(
                        startMs = cue.startMs.coerceAtLeast(0L),
                        endMs = cue.endMs.coerceAtLeast(cue.startMs + 50L),
                        paragraphIndex = lastParagraphIndex,
                        charStartInParagraph = 0,
                        charEndInParagraph = pText.length,
                        text = cue.text
                    )
                )
            }
        }

        val maxEnd = rawSegments.maxOfOrNull { it.endMs } ?: 0L
        val totalDur = max(reportedDurationMs, maxEnd).coerceAtLeast(1000L)
        return ChapterAudioTimeline(
            segments = rawSegments,
            totalDurationMs = totalDur,
            isExactAligned = true
        )
    }

    private fun buildWeightedTimeline(
        paragraphs: List<String>,
        durationMs: Long
    ): ChapterAudioTimeline {
        val sentences = ArrayList<SentenceSpan>()
        paragraphs.forEachIndexed { pIdx, rawPara ->
            if (!hasSpokenContent(rawPara)) return@forEachIndexed
            val spans = splitParagraphIntoSentences(pIdx, rawPara)
            if (spans.isEmpty()) {
                val w = computeSpokenWeight(rawPara) + 1.35
                sentences.add(SentenceSpan(pIdx, 0, rawPara.length, rawPara, w))
            } else {
                spans.forEachIndexed { sIdx, sp ->
                    val paraBreakBonus = if (sIdx == spans.lastIndex) 1.35 else 0.0
                    sentences.add(sp.copy(weight = sp.weight + paraBreakBonus))
                }
            }
        }

        if (sentences.isEmpty()) {
            return ChapterAudioTimeline(emptyList(), durationMs.coerceAtLeast(1000L), isExactAligned = false)
        }

        val totalWeight = sentences.sumOf { it.weight }.coerceAtLeast(1.0)
        // Estimate realistic duration if ExoPlayer hasn't reported real duration yet (~235ms per CJK weight unit)
        val effectiveDuration = if (durationMs > 500L) durationMs else (totalWeight * 235.0).roundToLong().coerceAtLeast(2000L)

        var accumWeight = 0.0
        val segments = sentences.mapIndexed { idx, sp ->
            val startMs = ((accumWeight / totalWeight) * effectiveDuration).roundToLong()
            accumWeight += sp.weight
            val endMs = if (idx == sentences.lastIndex) {
                effectiveDuration
            } else {
                ((accumWeight / totalWeight) * effectiveDuration).roundToLong().coerceAtLeast(startMs + 40L)
            }
            AlignedAudioSegment(
                startMs = startMs,
                endMs = endMs,
                paragraphIndex = sp.paragraphIndex,
                charStartInParagraph = sp.charStart,
                charEndInParagraph = sp.charEnd,
                text = sp.text
            )
        }

        return ChapterAudioTimeline(
            segments = segments,
            totalDurationMs = effectiveDuration,
            isExactAligned = false
        )
    }

    private fun splitParagraphIntoSentences(paragraphIndex: Int, text: String): List<SentenceSpan> {
        val result = ArrayList<SentenceSpan>()
        val len = text.length
        var start = 0
        var i = 0
        while (i < len) {
            val ch = text[i]
            val isTerminator = ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
                ch == '!' || ch == '?' || ch == ';' || ch == '…' ||
                (ch == '.' && (i + 1 >= len || text[i + 1].isWhitespace()))
            if (isTerminator) {
                var end = i + 1
                while (end < len && isClosingQuoteOrPunct(text[end])) {
                    end++
                }
                val slice = text.substring(start, end)
                if (hasSpokenContent(slice)) {
                    val trimmedStart = start + slice.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                    val trimmedEnd = start + (slice.indexOfLast { !it.isWhitespace() } + 1).coerceAtLeast(1)
                    val clean = text.substring(trimmedStart, trimmedEnd)
                    result.add(SentenceSpan(paragraphIndex, trimmedStart, trimmedEnd, clean, computeSpokenWeight(clean)))
                }
                start = end
                i = end
                continue
            }
            i++
        }
        if (start < len) {
            val tail = text.substring(start, len)
            if (hasSpokenContent(tail)) {
                val trimmedStart = start + tail.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                val trimmedEnd = start + (tail.indexOfLast { !it.isWhitespace() } + 1).coerceAtLeast(1)
                val clean = text.substring(trimmedStart, trimmedEnd)
                result.add(SentenceSpan(paragraphIndex, trimmedStart, trimmedEnd, clean, computeSpokenWeight(clean)))
            }
        }
        return result
    }

    private fun computeSpokenWeight(text: String): Double {
        var weight = 0.0
        for (ch in text) {
            weight += when {
                isCjk(ch) -> 1.0
                ch.isDigit() -> 1.05
                ch.isLetter() -> 0.28
                ch == '，' || ch == '、' || ch == '：' || ch == ',' || ch == ':' -> 0.55
                ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '!' || ch == '?' || ch == ';' -> 1.05
                ch == '…' || ch == '—' -> 0.7
                else -> 0.0
            }
        }
        return weight.coerceAtLeast(0.8)
    }

    private fun buildNormalizedBodyMap(paragraphs: List<String>): List<NormalizedCharPos> {
        val list = ArrayList<NormalizedCharPos>()
        paragraphs.forEachIndexed { pIdx, pText ->
            pText.forEachIndexed { cIdx, ch ->
                if (isSpokenMatchChar(ch)) {
                    list.add(NormalizedCharPos(ch.lowercaseChar(), pIdx, cIdx))
                }
            }
        }
        return list
    }

    private fun normalizeForMatch(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            if (isSpokenMatchChar(ch)) {
                append(ch.lowercaseChar())
            }
        }
    }

    private fun isSpokenMatchChar(ch: Char): Boolean =
        isCjk(ch) || ch.isLetterOrDigit()

    private fun hasSpokenContent(text: String): Boolean =
        text.any { isSpokenMatchChar(it) }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) || (code in 0x3400..0x4DBF) || (code in 0xF900..0xFAFF)
    }

    private fun isClosingQuoteOrPunct(ch: Char): Boolean =
        ch == '”' || ch == '’' || ch == '」' || ch == '』' || ch == '）' || ch == '】' ||
            ch == '"' || ch == '\'' || ch == ')' || ch == ']' || ch == '。' || ch == '！' ||
            ch == '？' || ch == '…'

    private fun expandTrailingPunctuation(text: String, fromIndex: Int): Int {
        var end = fromIndex.coerceIn(0, text.length)
        while (end < text.length && (isClosingQuoteOrPunct(text[end]) || text[end] == '，' || text[end] == '；' || text[end] == ',' || text[end] == '.')) {
            end++
        }
        return end
    }
}
