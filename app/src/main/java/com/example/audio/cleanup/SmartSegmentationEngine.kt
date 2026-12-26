package com.example.audio.cleanup

/**
 * Sentence-, dialogue-, and punctuation-aware smart segmentation engine.
 *
 * Guarantees:
 * - Protects times (`12:30`), decimals (`3.14`), version numbers (`v1.2.3`),
 *   paired ellipses (`……`), em-dashes (`——`), consecutive punctuation (`！？`, `!!!`),
 *   and surrogate-pair emoji from ever being split mid-token.
 * - Keeps closing quotation marks attached to their spoken dialogue (`“等等……别走！”` | `他说。`).
 * - Safely splits punctuation-free ultra-long paragraphs (e.g., 2,000 consecutive chars)
 *   within `maxUtteranceChars` so progressive chunking always hits its 130/360/580 targets.
 * - Lossless: concatenating all segments for a paragraph reproduces its exact `spokenText`.
 */
class SmartSegmentationEngine {

    fun segmentChapter(
        entries: List<ParagraphProcessingResult>,
        config: SmartSegmentationConfig
    ): List<SpokenUtteranceSegment> {
        if (!config.enabled || entries.isEmpty()) return emptyList()
        val out = ArrayList<SpokenUtteranceSegment>(entries.size * 2)
        for (entry in entries) {
            if (entry.filteredOut || entry.spokenText.isEmpty()) continue
            val tracked = entry.toTrackedText()
            val rawLen = entry.rawText.length
            val ranges = splitParagraphIntoRanges(
                text = entry.spokenText,
                maxUtteranceChars = config.maxUtteranceChars,
                optimizeDialogueBreaks = config.optimizeDialogueBreaks
            )
            for (rIdx in ranges.indices) {
                val (s, e) = ranges[rIdx]
                if (e <= s) continue
                val segText = entry.spokenText.substring(s, e)
                val (rawS, rawE) = tracked.projectSpanToRaw(s, e, rawLen)
                val isParaEnd = (rIdx == ranges.lastIndex)
                val isDialogue = segText.contains('“') || segText.contains('”') ||
                    segText.contains('「') || segText.contains('」') ||
                    segText.contains('『') || segText.contains('』')
                val prosodyHint = resolveProsodyHint(segText, isDialogue, isParaEnd, config.prosodyStyle)
                val pauseMs = resolvePauseMs(segText, isDialogue, isParaEnd, config.pauseStrength, config.prosodyStyle)
                out.add(
                    SpokenUtteranceSegment(
                        segmentIndex = out.size,
                        rawParagraphIndex = entry.rawIndex,
                        spokenStartInParagraph = s,
                        spokenEndInParagraph = e,
                        rawStartInParagraph = rawS,
                        rawEndInParagraph = rawE,
                        text = segText,
                        isParagraphEnd = isParaEnd,
                        isDialogue = isDialogue,
                        pauseAfterMs = pauseMs,
                        prosodyHint = prosodyHint
                    )
                )
            }
        }
        return out
    }

    fun previewText(text: String, config: SmartSegmentationConfig): List<SpokenUtteranceSegment> {
        if (text.isEmpty()) return emptyList()
        val effConfig = if (config.enabled) config else config.copy(enabled = true)
        val tracked = TrackedText.identity(text)
        val entry = ParagraphProcessingResult(
            rawIndex = 0,
            rawText = text,
            spokenText = text,
            filteredOut = false,
            modified = false,
            hits = emptyList(),
            spokenCharRawStarts = tracked.rawStarts,
            spokenCharRawEnds = tracked.rawEnds
        )
        return segmentChapter(listOf(entry), effConfig)
    }

    internal fun splitParagraphIntoRanges(
        text: String,
        maxUtteranceChars: Int,
        optimizeDialogueBreaks: Boolean
    ): List<Pair<Int, Int>> {
        val len = text.length
        if (len == 0) return emptyList()
        val safeMax = maxUtteranceChars.coerceAtLeast(16)
        if (len <= safeMax && !optimizeDialogueBreaks) {
            return listOf(0 to len)
        }

        val rawBounds = ArrayList<Int>()
        var i = 0
        while (i < len) {
            val ch = text[i]
            // 1. Primary sentence terminators
            if (isSentenceTerminator(text, i)) {
                var end = i + 1
                // Consume consecutive terminators / ellipsis / dash runs (e.g. "！？", "!!!", "……")
                while (end < len && isSentenceTerminatorOrContinuation(text, end)) {
                    end++
                }
                // Keep closing quotes & brackets attached to their spoken sentence
                var sawClosingQuote = false
                while (end < len && isClosingQuoteOrBracket(text[end])) {
                    if (isClosingQuote(text[end])) sawClosingQuote = true
                    end++
                }
                if (end < len) {
                    // For dialogue optimization, always allow splitting right after closing quote of a terminated sentence
                    if (optimizeDialogueBreaks && sawClosingQuote) {
                        rawBounds.add(end)
                    } else if (!isProtectedDotContext(text, i)) {
                        rawBounds.add(end)
                    }
                }
                i = end
                continue
            }
            // 2. Hard dialogue boundary: closing quote followed immediately by narration or opening quote
            if (optimizeDialogueBreaks && isClosingQuote(ch) && i + 1 < len) {
                val prev = if (i > 0) text[i - 1] else '\u0000'
                val next = text[i + 1]
                if (isPunctuationBeforeQuoteEnd(prev) && !isClosingQuoteOrBracket(next)) {
                    rawBounds.add(i + 1)
                }
            }
            i = advanceOneCodePoint(text, i)
        }

        // Turn boundary points into contiguous non-empty [start, end) ranges that cover 100% of text losslessly
        val initialRanges = ArrayList<Pair<Int, Int>>()
        var start = 0
        for (b in rawBounds) {
            if (b > start && b <= len) {
                initialRanges.add(start to b)
                start = b
            }
        }
        if (start < len) {
            initialRanges.add(start to len)
        }
        if (initialRanges.isEmpty()) {
            initialRanges.add(0 to len)
        }

        // Enforce maxUtteranceChars on any overly long sentence using soft clauses first, then safe hard wrap
        val finalRanges = ArrayList<Pair<Int, Int>>(initialRanges.size)
        for ((rs, re) in initialRanges) {
            if (re - rs <= safeMax) {
                finalRanges.add(rs to re)
            } else {
                splitLongRange(text, rs, re, safeMax, finalRanges)
            }
        }
        return finalRanges
    }

    private fun splitLongRange(
        text: String,
        rangeStart: Int,
        rangeEnd: Int,
        maxChars: Int,
        out: MutableList<Pair<Int, Int>>
    ) {
        var cur = rangeStart
        while (rangeEnd - cur > maxChars) {
            val hardLimit = clampToCodePointBoundary(text, (cur + maxChars).coerceAtMost(rangeEnd), cur)
            // Prefer splitting after a soft clause boundary (comma, semicolon, colon, space) inside [cur + maxChars/3, hardLimit]
            val minSoft = cur + (maxChars / 3).coerceAtLeast(8)
            var splitAt = -1
            for (k in hardLimit downTo minSoft) {
                if (k <= cur || k >= rangeEnd) continue
                val prev = text[k - 1]
                val curr = text[k]
                if (isSoftBreakChar(prev) && !isProtectedNumericPunct(text, k - 1) && !isClosingQuoteOrBracket(curr)) {
                    // Never split inside paired ellipsis "……" or em-dash "——"
                    if ((prev == '…' && curr == '…') || (prev == '—' && curr == '—')) continue
                    splitAt = k
                    break
                }
            }
            if (splitAt <= cur) {
                // Safe codepoint-aligned fallback (never cuts surrogate-pair emoji or numbers like 12:30 / 3.14 / v1.2.3)
                splitAt = avoidSplittingTokenOrEmoji(text, cur, hardLimit, rangeEnd)
            }
            if (splitAt <= cur) {
                splitAt = advanceOneCodePoint(text, cur).coerceAtMost(rangeEnd)
            }
            out.add(cur to splitAt)
            cur = splitAt
        }
        if (cur < rangeEnd) {
            out.add(cur to rangeEnd)
        }
    }

    private fun avoidSplittingTokenOrEmoji(
        text: String,
        start: Int,
        limit: Int,
        rangeEnd: Int
    ): Int {
        var pos = clampToCodePointBoundary(text, limit, start)
        // Walk back slightly if we landed inside an ASCII/digit/version token like "12:30", "3.14", "v1.2.3"
        val floor = (start + (limit - start) / 2).coerceAtLeast(start + 1)
        var back = pos
        while (back > floor && isAsciiTokenChar(text[back - 1]) && back < rangeEnd && isAsciiTokenChar(text[back])) {
            back--
        }
        if (back > floor) {
            pos = back
        }
        return clampToCodePointBoundary(text, pos, start)
    }

    private fun isAsciiTokenChar(ch: Char): Boolean =
        ch.isLetterOrDigit() && ch.code < 128 || ch == '.' || ch == ':' || ch == '-' || ch == '_'

    private fun isSentenceTerminator(text: String, index: Int): Boolean {
        val ch = text[index]
        return when (ch) {
            '。', '！', '？', '!', '?', '；', ';' -> true
            '.' -> !isProtectedDotContext(text, index) &&
                (index + 1 >= text.length || !isMidWordOrNumericDot(text, index))
            else -> false
        }
    }

    private fun isSentenceTerminatorOrContinuation(text: String, index: Int): Boolean {
        val ch = text[index]
        return ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' ||
            ch == '；' || ch == ';' || ch == '…' || ch == '—' ||
            (ch == '.' && !isProtectedDotContext(text, index))
    }

    private fun isProtectedDotContext(text: String, index: Int): Boolean =
        isMidWordOrNumericDot(text, index) || isProtectedNumericPunct(text, index)

    private fun isMidWordOrNumericDot(text: String, index: Int): Boolean {
        if (text[index] != '.') return false
        val prev = if (index > 0) text[index - 1] else null
        val next = if (index + 1 < text.length) text[index + 1] else null
        if (prev != null && next != null && prev.isDigit() && next.isDigit()) return true
        // Version patterns like v1.2.3 or domains/abbreviations
        if (prev != null && next != null && prev.code < 128 && next.code < 128 &&
            (prev.isLetterOrDigit() && next.isLetterOrDigit())
        ) {
            return true
        }
        return false
    }

    private fun isProtectedNumericPunct(text: String, index: Int): Boolean {
        val ch = text[index]
        if (ch != ':' && ch != '.') return false
        val prev = if (index > 0) text[index - 1] else null
        val next = if (index + 1 < text.length) text[index + 1] else null
        return prev != null && next != null && prev.isDigit() && next.isDigit()
    }

    private fun isSoftBreakChar(ch: Char): Boolean =
        ch == '，' || ch == '、' || ch == ',' || ch == '：' || ch == ':' || ch.isWhitespace()

    private fun isPunctuationBeforeQuoteEnd(ch: Char): Boolean =
        ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '…' || ch == '—'

    private fun isClosingQuote(ch: Char): Boolean =
        ch == '”' || ch == '」' || ch == '』' || ch == '"'

    private fun isClosingQuoteOrBracket(ch: Char): Boolean =
        isClosingQuote(ch) || ch == '’' || ch == '）' || ch == ')' || ch == '】' || ch == ']'

    private fun advanceOneCodePoint(text: String, index: Int): Int {
        if (index >= text.length) return text.length
        return if (Character.isHighSurrogate(text[index]) &&
            index + 1 < text.length &&
            Character.isLowSurrogate(text[index + 1])
        ) {
            index + 2
        } else {
            index + 1
        }
    }

    private fun clampToCodePointBoundary(text: String, pos: Int, minPos: Int): Int {
        var p = pos.coerceIn(minPos, text.length)
        if (p > minPos && p < text.length &&
            Character.isLowSurrogate(text[p]) &&
            Character.isHighSurrogate(text[p - 1])
        ) {
            p--
        }
        return p
    }

    private fun resolveProsodyHint(
        segText: String,
        isDialogue: Boolean,
        isParaEnd: Boolean,
        style: ProsodyStyle
    ): String = when {
        segText.contains('？') || segText.contains('?') -> "question"
        segText.contains('！') || segText.contains('!') -> "exclaim"
        style == ProsodyStyle.DIALOGUE_ENHANCED && isDialogue -> "dialogue"
        style == ProsodyStyle.STORYTELLING && isParaEnd -> "narrative_break"
        else -> "normal"
    }

    private fun resolvePauseMs(
        segText: String,
        isDialogue: Boolean,
        isParaEnd: Boolean,
        strength: PauseStrength,
        style: ProsodyStyle
    ): Int {
        val base = when {
            isParaEnd -> strength.paragraphPauseMs
            isDialogue -> strength.dialoguePauseMs
            segText.endsWith('。') || segText.endsWith('！') || segText.endsWith('？') ||
                segText.endsWith('!') || segText.endsWith('?') -> strength.sentencePauseMs
            else -> (strength.sentencePauseMs * 0.55f).toInt().coerceAtLeast(80)
        }
        return when (style) {
            ProsodyStyle.STORYTELLING -> (base * 1.15f).toInt()
            ProsodyStyle.DIALOGUE_ENHANCED -> if (isDialogue) (base * 1.1f).toInt() else base
            ProsodyStyle.NATURAL -> base
        }
    }
}

class RuleBasedSmartSegmentationStage(
    private val engine: SmartSegmentationEngine = SmartSegmentationEngine()
) : SmartSegmentationStage {
    override val stageId: String = "smart_segmentation"

    override fun process(context: SpeechPipelineContext): SpeechPipelineContext {
        if (!context.segmentationConfig.enabled) return context
        val segments = engine.segmentChapter(context.entries, context.segmentationConfig)
        return context.copy(utteranceSegments = segments)
    }
}
