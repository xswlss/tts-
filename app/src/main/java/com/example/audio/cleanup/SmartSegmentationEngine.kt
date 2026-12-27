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
                val subStarts = if (s >= 0 && e <= tracked.rawStarts.size && e > s) {
                    tracked.rawStarts.copyOfRange(s, e)
                } else null
                val subEnds = if (s >= 0 && e <= tracked.rawEnds.size && e > s) {
                    tracked.rawEnds.copyOfRange(s, e)
                } else null
                val idx = out.size
                out.add(
                    SpokenUtteranceSegment(
                        segmentIndex = idx,
                        rawParagraphIndex = entry.rawIndex,
                        spokenStartInParagraph = s,
                        spokenEndInParagraph = e,
                        rawStartInParagraph = rawS,
                        rawEndInParagraph = rawE,
                        text = segText,
                        isParagraphEnd = isParaEnd,
                        isDialogue = isDialogue,
                        pauseAfterMs = pauseMs,
                        prosodyHint = prosodyHint,
                        originSegmentIndex = idx,
                        charRawStarts = subStarts,
                        charRawEnds = subEnds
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
                // Attach trailing whitespace after sentence boundaries to the preceding sentence
                while (end < len && text[end].isWhitespace()) {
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
                    var splitEnd = i + 1
                    while (splitEnd < len && text[splitEnd].isWhitespace()) {
                        splitEnd++
                    }
                    rawBounds.add(splitEnd)
                    i = splitEnd
                    continue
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
        return foldBlankAndOrphanRanges(text, finalRanges)
    }

    private fun foldBlankAndOrphanRanges(
        text: String,
        ranges: List<Pair<Int, Int>>
    ): List<Pair<Int, Int>> {
        if (ranges.size <= 1) return ranges
        val result = ArrayList<Pair<Int, Int>>(ranges.size)
        for ((s, e) in ranges) {
            if (e <= s) continue
            val slice = text.substring(s, e)
            val isBlank = slice.isBlank()
            val isOrphanTail = slice.length <= 4 && slice.all {
                it.isWhitespace() || isClosingQuoteOrBracket(it) || isSentenceTerminatorOrContinuation(text, s)
            }
            if ((isBlank || isOrphanTail) && result.isNotEmpty()) {
                val (ps, _) = result.removeAt(result.lastIndex)
                result.add(ps to e)
            } else {
                result.add(s to e)
            }
        }
        // If the very first range was blank, merge it forward into the next range
        if (result.size >= 2) {
            val (s0, e0) = result[0]
            if (text.substring(s0, e0).isBlank()) {
                val (_, e1) = result[1]
                result[1] = s0 to e1
                result.removeAt(0)
            }
        }
        return result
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
            val splitAt = findSafeWrapPoint(text, cur, maxChars, rangeEnd)
            out.add(cur to splitAt)
            cur = splitAt
        }
        if (cur < rangeEnd) {
            out.add(cur to rangeEnd)
        }
    }

    internal fun findSafeWrapPoint(
        text: String,
        start: Int,
        maxChars: Int,
        rangeEnd: Int
    ): Int {
        val safeMax = maxChars.coerceAtLeast(16)
        val rawLimit = (start + safeMax).coerceAtMost(rangeEnd)
        if (rawLimit >= rangeEnd) return rangeEnd
        val hardLimit = clampToGraphemeBoundary(text, rawLimit, start)

        // Prefer splitting after a soft clause boundary (comma, semicolon, colon, space) inside [start + maxChars/3, hardLimit]
        val minSoft = start + (safeMax / 3).coerceAtLeast(8)
        var splitAt = -1
        for (k in hardLimit downTo minSoft) {
            if (k <= start || k >= rangeEnd) continue
            val prev = text[k - 1]
            val curr = text[k]
            if (isSoftBreakChar(prev) && !isProtectedNumericPunct(text, k - 1) && !isClosingQuoteOrBracket(curr)) {
                if ((prev == '…' && curr == '…') || (prev == '—' && curr == '—')) continue
                splitAt = k
                break
            }
        }
        if (splitAt <= start) {
            splitAt = avoidSplittingTokenOrEmoji(text, start, hardLimit, rangeEnd)
        }
        // Keep trailing orphan punctuation/closing quotes attached to actual words
        val remaining = rangeEnd - splitAt
        if (remaining in 1..4) {
            val tail = text.substring(splitAt, rangeEnd)
            if (tail.all { it.isWhitespace() || isClosingQuoteOrBracket(it) || isPunctRunChar(it) }) {
                val pulled = (splitAt - 4).coerceAtLeast(start + 1)
                splitAt = clampToGraphemeBoundary(text, pulled, start)
            }
        }
        // Ensure a short remaining dialogue tail like "！”" isn't split across the boundary
        if (splitAt in (start + 2) until rangeEnd) {
            val nextSliceEnd = (splitAt + 4).coerceAtMost(rangeEnd)
            var trailEnd = splitAt
            while (trailEnd < nextSliceEnd && (isClosingQuoteOrBracket(text[trailEnd]) || isPunctRunChar(text[trailEnd]))) {
                trailEnd++
            }
            if (trailEnd > splitAt && trailEnd < rangeEnd && isPunctRunChar(text[splitAt - 1])) {
                // Step back before the expressive run + attached body char
                val pulled = avoidSplittingPunctRun(text, start, splitAt, rangeEnd)
                if (pulled > start) splitAt = pulled
            } else if (trailEnd > splitAt && trailEnd == rangeEnd) {
                val pulled = (splitAt - 4).coerceAtLeast(start + 1)
                splitAt = clampToGraphemeBoundary(text, pulled, start)
            }
        }
        if (splitAt <= start) {
            splitAt = advanceOneGrapheme(text, start).coerceAtMost(rangeEnd)
        }
        return splitAt
    }

    private fun avoidSplittingPunctRun(text: String, start: Int, pos: Int, rangeEnd: Int): Int {
        var back = pos
        val floor = (start + (pos - start) / 2).coerceAtLeast(start + 1)
        while (back > floor && isPunctRunChar(text[back - 1])) {
            back--
        }
        return if (back > floor && back < rangeEnd) clampToGraphemeBoundary(text, back, start) else pos
    }

    private fun avoidSplittingTokenOrEmoji(
        text: String,
        start: Int,
        limit: Int,
        rangeEnd: Int
    ): Int {
        var pos = clampToGraphemeBoundary(text, limit, start)
        val floor = (start + (limit - start) / 2).coerceAtLeast(start + 1)
        // Walk back before any consecutive expressive / paired punctuation run (……, ——, ！？, !!!)
        var punctBack = pos
        if (punctBack < rangeEnd && isPunctRunChar(text[punctBack]) &&
            punctBack > start && isPunctRunChar(text[punctBack - 1])
        ) {
            while (punctBack > floor && isPunctRunChar(text[punctBack - 1])) {
                punctBack--
            }
            if (punctBack > floor) {
                pos = punctBack
            }
        }
        // Walk back if we landed inside an ASCII/digit/version token like "12:30", "3.14", "v1.2.3"
        var back = pos
        while (back > floor && isAsciiTokenChar(text[back - 1]) && back < rangeEnd && isAsciiTokenChar(text[back])) {
            back--
        }
        if (back > floor) {
            pos = back
        }
        return clampToGraphemeBoundary(text, pos, start)
    }

    private fun isPunctRunChar(ch: Char): Boolean =
        ch == '…' || ch == '—' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '。' || ch == '.'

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

    private fun advanceOneGrapheme(text: String, index: Int): Int {
        if (index >= text.length) return text.length
        var i = advanceOneCodePoint(text, index)
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            when {
                cp == 0x200D -> { // ZWJ joins next code point into same grapheme
                    i = advanceOneCodePoint(text, i)
                    if (i < text.length) i = advanceOneCodePoint(text, i)
                }
                isGraphemeExtend(cp) -> {
                    i = advanceOneCodePoint(text, i)
                }
                else -> break
            }
        }
        return i
    }

    private fun isGraphemeExtend(cp: Int): Boolean =
        cp == 0xFE0E || cp == 0xFE0F ||
            cp in 0x1F3FB..0x1F3FF ||
            cp in 0x0300..0x036F ||
            cp in 0x1AB0..0x1AFF ||
            cp in 0x1DC0..0x1DFF ||
            cp in 0x20D0..0x20FF ||
            cp in 0xFE20..0xFE2F ||
            cp == 0x20E3

    private fun clampToGraphemeBoundary(text: String, pos: Int, minPos: Int): Int {
        var p = pos.coerceIn(minPos, text.length)
        if (p <= minPos || p >= text.length) return p
        // Never split a surrogate pair
        if (Character.isLowSurrogate(text[p]) && Character.isHighSurrogate(text[p - 1])) {
            p--
        }
        // Walk back out of ZWJ / variation selector / skin-tone / combining-mark grapheme cluster
        var changed = true
        while (changed && p > minPos && p < text.length) {
            changed = false
            val prevCp = Character.codePointBefore(text, p)
            val currCp = Character.codePointAt(text, p)
            if (prevCp == 0x200D || currCp == 0x200D || isGraphemeExtend(currCp)) {
                p -= Character.charCount(prevCp)
                changed = true
            }
        }
        return p.coerceAtLeast(minPos)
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
