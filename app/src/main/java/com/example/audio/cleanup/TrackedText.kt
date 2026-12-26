package com.example.audio.cleanup

import java.util.regex.Pattern

/**
 * Tracks the exact originating `[rawStart, rawEnd)` interval in the raw paragraph for every
 * character in the current transformed string across arbitrary deletions, shortening replacements,
 * lengthening replacements, and trimming.
 *
 * Guarantees O(1) exact highlight projection back onto the original text even when identical
 * phrases repeat in the same paragraph.
 */
class TrackedText private constructor(
    val text: String,
    val rawStarts: IntArray,
    val rawEnds: IntArray
) {
    val length: Int get() = text.length
    fun isEmpty(): Boolean = text.isEmpty()
    fun isNotEmpty(): Boolean = text.isNotEmpty()

    fun trim(): TrackedText {
        var start = 0
        var end = text.length
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start == 0 && end == text.length) return this
        if (start >= end) return EMPTY
        return TrackedText(
            text = text.substring(start, end),
            rawStarts = rawStarts.copyOfRange(start, end),
            rawEnds = rawEnds.copyOfRange(start, end)
        )
    }

    /**
     * Applies a non-overlapping, ascending list of `(start, end, replacement)` edits in a single pass.
     */
    fun applyEdits(edits: List<TextRangeEdit>): TrackedText {
        if (edits.isEmpty()) return this
        val sorted = if (edits.size <= 1) edits else edits.sortedBy { it.start }
        var outLen = text.length
        for (e in sorted) {
            outLen += e.replacement.length - (e.end - e.start)
        }
        val sb = StringBuilder(outLen.coerceAtLeast(0))
        val newStarts = IntArray(outLen.coerceAtLeast(0))
        val newEnds = IntArray(outLen.coerceAtLeast(0))
        var cursor = 0
        var outPos = 0

        for (e in sorted) {
            val s = e.start.coerceIn(cursor, text.length)
            val en = e.end.coerceIn(s, text.length)
            if (s > cursor) {
                val copyLen = s - cursor
                sb.append(text, cursor, s)
                System.arraycopy(rawStarts, cursor, newStarts, outPos, copyLen)
                System.arraycopy(rawEnds, cursor, newEnds, outPos, copyLen)
                outPos += copyLen
            }
            val origStart: Int
            val origEnd: Int
            if (en > s) {
                origStart = rawStarts[s]
                origEnd = rawEnds[en - 1]
            } else {
                origStart = if (s > 0) rawEnds[s - 1] else 0
                origEnd = origStart
            }
            val rep = e.replacement
            if (rep.isNotEmpty()) {
                sb.append(rep)
                for (k in rep.indices) {
                    newStarts[outPos] = origStart
                    newEnds[outPos] = origEnd
                    outPos++
                }
            }
            cursor = en
        }
        if (cursor < text.length) {
            val tailLen = text.length - cursor
            sb.append(text, cursor, text.length)
            System.arraycopy(rawStarts, cursor, newStarts, outPos, tailLen)
            System.arraycopy(rawEnds, cursor, newEnds, outPos, tailLen)
            outPos += tailLen
        }
        val finalStarts = if (outPos == newStarts.size) newStarts else newStarts.copyOf(outPos)
        val finalEnds = if (outPos == newEnds.size) newEnds else newEnds.copyOf(outPos)
        return TrackedText(sb.toString(), finalStarts, finalEnds)
    }

    fun replaceRegex(regex: Regex, replacement: String): TrackedText =
        replaceRegex(regex) { replacement }

    fun replaceRegex(regex: Regex, transform: (MatchResult) -> String): TrackedText {
        val edits = ArrayList<TextRangeEdit>()
        for (m in regex.findAll(text)) {
            edits.add(TextRangeEdit(m.range.first, m.range.last + 1, transform(m)))
        }
        return if (edits.isEmpty()) this else applyEdits(edits)
    }

    fun replaceLiteral(target: String, replacement: String): TrackedText {
        if (target.isEmpty() || text.isEmpty()) return this
        val edits = ArrayList<TextRangeEdit>()
        var idx = text.indexOf(target, 0)
        while (idx >= 0) {
            edits.add(TextRangeEdit(idx, idx + target.length, replacement))
            idx = text.indexOf(target, idx + target.length)
        }
        return if (edits.isEmpty()) this else applyEdits(edits)
    }

    fun replaceSafePattern(
        pattern: Pattern,
        replacement: String
    ): Pair<TrackedText, String?> {
        val matchRes = SafeRegexRunner.safeFindRanges(pattern, text)
        if (matchRes.errorMessage != null) {
            return this to matchRes.errorMessage
        }
        val ranges = matchRes.value
        if (ranges.isEmpty()) return this to null
        val edits = ranges.map { (s, e) -> TextRangeEdit(s, e, replacement) }
        return applyEdits(edits) to null
    }

    fun replaceWhole(newText: String): TrackedText {
        if (newText.isEmpty()) return EMPTY
        val origStart = if (rawStarts.isNotEmpty()) rawStarts.first() else 0
        val origEnd = if (rawEnds.isNotEmpty()) rawEnds.last() else 0
        return TrackedText(
            text = newText,
            rawStarts = IntArray(newText.length) { origStart },
            rawEnds = IntArray(newText.length) { origEnd }
        )
    }

    fun projectSpanToRaw(spokenStart: Int, spokenEnd: Int, rawLength: Int): Pair<Int, Int> {
        if (rawLength <= 0 || text.isEmpty() || rawStarts.isEmpty()) return 0 to 0
        val s = spokenStart.coerceIn(0, text.length)
        val e = spokenEnd.coerceIn(s, text.length)
        if (e <= s) {
            val anchor = if (s < rawStarts.size) rawStarts[s] else rawEnds.last()
            val clamped = anchor.coerceIn(0, rawLength)
            return clamped to clamped
        }
        val rs = rawStarts[s].coerceIn(0, rawLength)
        val re = rawEnds[(e - 1).coerceAtMost(rawEnds.lastIndex)].coerceIn(rs, rawLength)
        return rs to re
    }

    companion object {
        val EMPTY = TrackedText("", IntArray(0), IntArray(0))

        fun identity(raw: String): TrackedText {
            if (raw.isEmpty()) return EMPTY
            val starts = IntArray(raw.length) { it }
            val ends = IntArray(raw.length) { it + 1 }
            return TrackedText(raw, starts, ends)
        }

        fun fromRawArrays(text: String, rawStarts: IntArray, rawEnds: IntArray): TrackedText {
            if (text.isEmpty() || rawStarts.size != text.length || rawEnds.size != text.length) {
                return identity(text)
            }
            return TrackedText(text, rawStarts, rawEnds)
        }
    }
}

data class TextRangeEdit(
    val start: Int,
    val end: Int,
    val replacement: String
)
