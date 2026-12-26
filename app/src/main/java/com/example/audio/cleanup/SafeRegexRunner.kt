package com.example.audio.cleanup

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

data class RegexValidationResult(
    val valid: Boolean,
    val errorMessage: String? = null
)

data class SafeRegexResult<T>(
    val value: T,
    val timedOut: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Hard-bounded regex execution guard to prevent malformed or catastrophic backtracking (ReDoS)
 * user-defined regex rules from freezing playback or the UI thread.
 */
object SafeRegexRunner {

    const val MAX_PATTERN_LENGTH = 256
    const val DEFAULT_MAX_STEPS = 200_000
    const val DEFAULT_TIMEOUT_MS = 40L

    private val NESTED_QUANTIFIER_PATTERNS = listOf(
        // e.g. (a+)+, (.*)+, ([a-z]+)*, (a{1,5})+, (a|aa)+
        Regex("""\([^()]*[+*][^()]*\)\s*(?:[+*]|\{\d+,?\d*\})"""),
        Regex("""\([^()]*\{\d+,\d*\}[^()]*\)\s*(?:[+*]|\{\d+,?\d*\})"""),
        // Overlapping alternation with outer quantifier, e.g. (a|a)+ or (ab|a)+
        Regex("""\(([^()|]+)\|([^()|]+)\)\s*[+*]""")
    )
    private val BACKREF_PATTERN = Regex("""\\[1-9]""")

    private class RegexBudgetExceededException(message: String) : RuntimeException(message)

    private class BoundedCharSequence(
        private val delegate: CharSequence,
        private val maxSteps: Int,
        private val deadlineNanos: Long
    ) : CharSequence {
        private var steps = 0

        override val length: Int
            get() = delegate.length

        override fun get(index: Int): Char {
            steps++
            if (steps > maxSteps) {
                throw RegexBudgetExceededException("正则匹配步数超限")
            }
            if ((steps and 0xFFF) == 0 && System.nanoTime() > deadlineNanos) {
                throw RegexBudgetExceededException("正则匹配超时")
            }
            return delegate[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BoundedCharSequence(delegate.subSequence(startIndex, endIndex), maxSteps - steps, deadlineNanos)

        override fun toString(): String = delegate.toString()
    }

    fun validatePattern(pattern: String, isRegex: Boolean): RegexValidationResult {
        if (pattern.isEmpty()) {
            return RegexValidationResult(false, "匹配内容不能为空")
        }
        if (pattern.length > MAX_PATTERN_LENGTH) {
            return RegexValidationResult(false, "规则长度不能超过 $MAX_PATTERN_LENGTH 个字符")
        }
        if (!isRegex) {
            return RegexValidationResult(true)
        }
        if (hasCatastrophicQuantifierRisk(pattern)) {
            return RegexValidationResult(false, "检测到可能导致卡死的嵌套量词或复杂回溯正则")
        }
        return try {
            Pattern.compile(pattern)
            RegexValidationResult(true)
        } catch (e: PatternSyntaxException) {
            val detail = e.description?.takeIf { it.isNotBlank() } ?: "语法错误"
            RegexValidationResult(false, "正则表达式无效：$detail")
        }
    }

    private fun hasCatastrophicQuantifierRisk(pattern: String): Boolean {
        if (NESTED_QUANTIFIER_PATTERNS[0].containsMatchIn(pattern)) return true
        if (NESTED_QUANTIFIER_PATTERNS[1].containsMatchIn(pattern)) return true
        if (BACKREF_PATTERN.containsMatchIn(pattern)) return true
        val altMatch = NESTED_QUANTIFIER_PATTERNS[2].find(pattern)
        if (altMatch != null) {
            val left = altMatch.groupValues[1]
            val right = altMatch.groupValues[2]
            if (left.isNotEmpty() && right.isNotEmpty() &&
                (left == right || left.startsWith(right) || right.startsWith(left))
            ) {
                return true
            }
        }
        return false
    }

    fun safeContainsMatch(
        pattern: Pattern,
        input: CharSequence,
        maxSteps: Int = DEFAULT_MAX_STEPS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): SafeRegexResult<Boolean> {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(5L) * 1_000_000L
        return try {
            val bounded = BoundedCharSequence(input, maxSteps, deadline)
            val matched = pattern.matcher(bounded).find()
            SafeRegexResult(matched)
        } catch (e: RegexBudgetExceededException) {
            SafeRegexResult(false, timedOut = true, errorMessage = e.message)
        } catch (t: Throwable) {
            SafeRegexResult(false, timedOut = false, errorMessage = t.message ?: "正则执行异常")
        }
    }

    fun safeFindRanges(
        pattern: Pattern,
        input: CharSequence,
        maxSteps: Int = DEFAULT_MAX_STEPS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): SafeRegexResult<List<Pair<Int, Int>>> {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(5L) * 1_000_000L
        return try {
            val bounded = BoundedCharSequence(input, maxSteps, deadline)
            val matcher = pattern.matcher(bounded)
            val ranges = ArrayList<Pair<Int, Int>>()
            while (matcher.find()) {
                val s = matcher.start()
                val e = matcher.end()
                if (e > s) {
                    ranges.add(s to e)
                } else if (e == s && s >= input.length) {
                    break
                }
            }
            SafeRegexResult(ranges)
        } catch (e: RegexBudgetExceededException) {
            SafeRegexResult(emptyList(), timedOut = true, errorMessage = e.message)
        } catch (t: Throwable) {
            SafeRegexResult(emptyList(), timedOut = false, errorMessage = t.message ?: "正则匹配异常")
        }
    }

    fun safeReplace(
        pattern: Pattern,
        input: String,
        replacement: String,
        maxSteps: Int = DEFAULT_MAX_STEPS,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): SafeRegexResult<String> {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(5L) * 1_000_000L
        return try {
            val bounded = BoundedCharSequence(input, maxSteps, deadline)
            val matcher = pattern.matcher(bounded)
            val out = StringBuffer(input.length)
            var found = false
            while (matcher.find()) {
                found = true
                matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement))
            }
            if (!found) {
                SafeRegexResult(input)
            } else {
                matcher.appendTail(out)
                SafeRegexResult(out.toString())
            }
        } catch (e: RegexBudgetExceededException) {
            SafeRegexResult(input, timedOut = true, errorMessage = e.message)
        } catch (t: Throwable) {
            SafeRegexResult(input, timedOut = false, errorMessage = t.message ?: "正则替换异常")
        }
    }
}
