package com.example.audio.cleanup

import java.util.regex.Pattern

data class CompiledCustomRule(
    val rule: CustomCleanupRule,
    val compiledPattern: Pattern?
)

data class SingleRuleTestResult(
    val valid: Boolean,
    val outputText: String,
    val changed: Boolean,
    val warningMessage: String? = null
)

/**
 * Local rule-based novel text cleanup engine designed with a conservative bias so plot lines,
 * dialogue, classical poetry, and meaningful punctuation are never mistakenly stripped.
 */
class NovelTextCleanupEngine {

    fun cleanTitle(
        rawTitle: String,
        config: TextCleanupConfig
    ): Triple<String, Boolean, List<CleanupHit>> {
        if (!config.enabled || !config.filterTitlePromo || rawTitle.isBlank()) {
            return Triple(rawTitle, false, emptyList())
        }
        val hits = ArrayList<CleanupHit>()
        var current = rawTitle.trim()

        val stripped = TITLE_PROMO_BRACKET_REGEX.replace(current, "").trim()
        val finalCandidate = TITLE_PROMO_TRAILING_REGEX.replace(stripped, "")
            .trim()
            .trimEnd('（', '(', '【', '[', '-', '—', '·', '，', ',')
            .trim()

        if (finalCandidate.isNotEmpty() && finalCandidate != current) {
            val removed = (current.length - finalCandidate.length).coerceAtLeast(0)
            hits.add(CleanupHit("title_promo", "标题求票宣传", removed))
            current = finalCandidate
        }

        if (current.isBlank()) {
            return Triple(rawTitle, false, emptyList())
        }
        return Triple(current, current != rawTitle.trim(), hits)
    }

    fun cleanParagraphs(
        rawTitle: String,
        rawParagraphs: List<String>,
        config: TextCleanupConfig,
        bookId: String? = null
    ): CleanupBatchResult {
        val (spokenTitle, titleModified, titleHits) = cleanTitle(rawTitle, config)
        if (!config.enabled || rawParagraphs.isEmpty()) {
            val passthrough = rawParagraphs.mapIndexed { idx, text ->
                val tracked = TrackedText.identity(text)
                ParagraphProcessingResult(
                    rawIndex = idx,
                    rawText = text,
                    spokenText = text,
                    filteredOut = false,
                    modified = false,
                    hits = emptyList(),
                    spokenCharRawStarts = tracked.rawStarts,
                    spokenCharRawEnds = tracked.rawEnds
                )
            }
            return CleanupBatchResult(
                rawTitle = rawTitle,
                spokenTitle = spokenTitle,
                titleModified = titleModified,
                titleHits = titleHits,
                results = passthrough,
                warnings = emptyList()
            )
        }

        val warnings = LinkedHashSet<String>()
        val compiledCustomRules = compileCustomRules(config.effectiveRulesForBook(bookId), warnings)
        val normRawTitle = normalizeForExactMatch(rawTitle)
        val normSpokenTitle = normalizeForExactMatch(spokenTitle)
        val recentNormalizedParagraphs = ArrayDeque<String>(DUPLICATE_WINDOW_SIZE)
        val results = ArrayList<ParagraphProcessingResult>(rawParagraphs.size)

        for (i in rawParagraphs.indices) {
            val raw = rawParagraphs[i]
            val hits = ArrayList<CleanupHit>()
            var tracked = TrackedText.identity(raw).trim()

            if (tracked.isEmpty()) {
                results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = false, hits = emptyList()))
                continue
            }

            // 1. Duplicate chapter title at the very start of chapter body (indices 0..1)
            if (config.filterDuplicateChapterTitle && i <= 1) {
                val normLine = normalizeForExactMatch(tracked.text)
                if (normLine.length >= 2 && (normLine == normRawTitle || normLine == normSpokenTitle)) {
                    hits.add(CleanupHit("dup_title", "重复章节标题", tracked.length))
                    results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                    continue
                }
            }

            // 2. Navigation / page-turn prompts (strict standalone lines only)
            if (config.filterNavigationText && isNavigationLine(tracked.text)) {
                hits.add(CleanupHit("navigation", "导航翻页提示", tracked.length))
                results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                continue
            }

            // 3. Site ads / watermarks / bare URLs (strip inline bracketed watermarks & URLs FIRST
            //    so normal story sentences containing an inline watermark are preserved!)
            if (config.filterSiteAdsAndUrls) {
                val mayHaveUrl = mayContainUrl(tracked.text)
                val hadInlineUrl = mayHaveUrl && INLINE_URL_REGEX.containsMatchIn(tracked.text)
                if (hasOpeningBracket(tracked.text)) {
                    val afterBracketAd = tracked.replaceRegex(INLINE_BRACKET_AD_REGEX, "").trim()
                    if (afterBracketAd.length < tracked.length) {
                        hits.add(CleanupHit("site_ad", "网站广告水印", tracked.length - afterBracketAd.length))
                        tracked = afterBracketAd
                    }
                }
                if (hadInlineUrl) {
                    val afterUrl = tracked.replaceRegex(INLINE_URL_REGEX, "").trim()
                    if (afterUrl.length < tracked.length) {
                        hits.add(CleanupHit("url", "推广网址链接", tracked.length - afterUrl.length))
                        tracked = afterUrl
                    }
                }
                if (tracked.isEmpty()) {
                    results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                    continue
                }
                if (isStandaloneSiteAdOrUrl(tracked.text, hadStrippedUrl = hadInlineUrl)) {
                    hits.add(CleanupHit("site_ad", "网站广告水印", tracked.length))
                    results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                    continue
                }
            }

            // 4. Author notes (high-risk, OFF by default in CONSERVATIVE)
            if (tracked.isNotEmpty() && config.filterAuthorNotes && isStandaloneAuthorNote(tracked.text)) {
                hits.add(CleanupHit("author_note", "作者感言备注", tracked.length))
                results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                continue
            }

            // 5. Ticket/collection/subscribe promos (guarded against plot & dialogue)
            if (tracked.isNotEmpty() && config.filterPromoTickets) {
                if (isStandalonePromoLine(tracked.text)) {
                    hits.add(CleanupHit("promo_ticket", "求票宣传内容", tracked.length))
                    results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                    continue
                }
                if (hasOpeningBracket(tracked.text)) {
                    val afterInlinePromo = tracked.replaceRegex(INLINE_BRACKET_PROMO_REGEX, "").trim()
                    if (afterInlinePromo.length < tracked.length && afterInlinePromo.isNotEmpty()) {
                        hits.add(CleanupHit("promo_ticket", "求票宣传内容", tracked.length - afterInlinePromo.length))
                        tracked = afterInlinePromo
                    }
                }
            }

            // 6. Decorative junk symbol dividers / excessive symbol runs (preserves …… —— ！？)
            if (tracked.isNotEmpty() && config.filterDecorativeSymbols) {
                if (isPureDecorativeDivider(tracked.text)) {
                    hits.add(CleanupHit("symbols", "无意义装饰符", tracked.length))
                    results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                    continue
                }
                val collapsed = collapseExcessiveDecorativeSymbols(tracked)
                if (collapsed.text != tracked.text) {
                    hits.add(CleanupHit("symbols", "无意义装饰符", (tracked.length - collapsed.length).coerceAtLeast(0)))
                    tracked = collapsed
                }
            }

            // 7. User-defined custom rules (global + book-scoped)
            if (tracked.isNotEmpty() && compiledCustomRules.isNotEmpty()) {
                val (afterCustom, customFiltered) = applyCustomRules(tracked, compiledCustomRules, hits, warnings)
                tracked = afterCustom
                if (customFiltered || tracked.text.isBlank()) {
                    results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                    continue
                }
            }

            // 8. High-confidence duplicate paragraph detection (high-risk, OFF by default in CONSERVATIVE)
            if (tracked.isNotEmpty() && config.filterDuplicateParagraphs) {
                val normPara = normalizeForExactMatch(tracked.text)
                if (isHighConfidenceDuplicateCandidate(tracked.text, normPara)) {
                    if (recentNormalizedParagraphs.contains(normPara)) {
                        hits.add(CleanupHit("dup_para", "高置信重复段", tracked.length))
                        results.add(ParagraphProcessingResult(i, raw, "", filteredOut = true, modified = true, hits = hits))
                        continue
                    }
                    if (recentNormalizedParagraphs.size >= DUPLICATE_WINDOW_SIZE) {
                        recentNormalizedParagraphs.removeFirst()
                    }
                    recentNormalizedParagraphs.addLast(normPara)
                }
            }

            val trimmedFinal = tracked.trim()
            val filteredOut = trimmedFinal.isEmpty()
            val modified = trimmedFinal.text != raw.trim()
            results.add(
                ParagraphProcessingResult(
                    rawIndex = i,
                    rawText = raw,
                    spokenText = if (filteredOut) "" else trimmedFinal.text,
                    filteredOut = filteredOut,
                    modified = modified,
                    hits = hits,
                    spokenCharRawStarts = if (filteredOut) null else trimmedFinal.rawStarts,
                    spokenCharRawEnds = if (filteredOut) null else trimmedFinal.rawEnds
                )
            )
        }

        return CleanupBatchResult(
            rawTitle = rawTitle,
            spokenTitle = spokenTitle,
            titleModified = titleModified,
            titleHits = titleHits,
            results = results,
            warnings = warnings.toList()
        )
    }

    fun testSingleRule(sampleText: String, rule: CustomCleanupRule): SingleRuleTestResult {
        val validation = SafeRegexRunner.validatePattern(rule.pattern, rule.isRegex)
        if (!validation.valid) {
            return SingleRuleTestResult(
                valid = false,
                outputText = sampleText,
                changed = false,
                warningMessage = validation.errorMessage
            )
        }
        val warnings = LinkedHashSet<String>()
        val compiled = compileCustomRules(listOf(rule.copy(enabled = true)), warnings)
        if (compiled.isEmpty()) {
            return SingleRuleTestResult(
                valid = false,
                outputText = sampleText,
                changed = false,
                warningMessage = warnings.firstOrNull() ?: "规则编译失败"
            )
        }
        val hits = ArrayList<CleanupHit>()
        val (out, filtered) = applyCustomRules(TrackedText.identity(sampleText), compiled, hits, warnings)
        val finalOut = if (filtered) "" else out.text
        return SingleRuleTestResult(
            valid = warnings.isEmpty(),
            outputText = finalOut,
            changed = finalOut != sampleText,
            warningMessage = warnings.firstOrNull()
        )
    }

    private fun compileCustomRules(
        rules: List<CustomCleanupRule>,
        warnings: MutableSet<String>
    ): List<CompiledCustomRule> {
        val list = ArrayList<CompiledCustomRule>(rules.size)
        for (rule in rules) {
            if (!rule.enabled || rule.pattern.isEmpty()) continue
            if (!rule.isRegex) {
                list.add(CompiledCustomRule(rule, null))
            } else {
                val validation = SafeRegexRunner.validatePattern(rule.pattern, isRegex = true)
                if (!validation.valid) {
                    warnings.add("规则「${rule.displayTitle}」已跳过：${validation.errorMessage}")
                    continue
                }
                val compiled = runCatching { Pattern.compile(rule.pattern) }.getOrNull()
                if (compiled == null) {
                    warnings.add("规则「${rule.displayTitle}」编译失败，已跳过")
                    continue
                }
                list.add(CompiledCustomRule(rule, compiled))
            }
        }
        return list
    }

    private fun applyCustomRules(
        input: TrackedText,
        rules: List<CompiledCustomRule>,
        hits: MutableList<CleanupHit>,
        warnings: MutableSet<String>
    ): Pair<TrackedText, Boolean> {
        var current = input
        for (entry in rules) {
            val rule = entry.rule
            if (current.isEmpty()) return TrackedText.EMPTY to true
            if (rule.matchWholeParagraph) {
                val matched = if (rule.isRegex) {
                    val res = SafeRegexRunner.safeContainsMatch(entry.compiledPattern!!, current.text)
                    if (res.errorMessage != null) {
                        warnings.add("规则「${rule.displayTitle}」已跳过：${res.errorMessage}")
                    }
                    res.value
                } else {
                    current.text.contains(rule.pattern)
                }
                if (matched) {
                    val label = "自定义:${rule.displayTitle.take(12)}"
                    if (rule.replacement.isEmpty()) {
                        hits.add(CleanupHit("custom_${rule.id}", label, current.length))
                        return TrackedText.EMPTY to true
                    } else {
                        val beforeLen = current.length
                        current = current.replaceWhole(rule.replacement)
                        hits.add(CleanupHit("custom_${rule.id}", label, (beforeLen - current.length).coerceAtLeast(0)))
                    }
                }
            } else {
                val replaced = if (rule.isRegex) {
                    val (updated, err) = current.replaceSafePattern(entry.compiledPattern!!, rule.replacement)
                    if (err != null) {
                        warnings.add("规则「${rule.displayTitle}」已跳过：$err")
                    }
                    updated
                } else {
                    current.replaceLiteral(rule.pattern, rule.replacement)
                }
                if (replaced.text != current.text) {
                    val removed = (current.length - replaced.length).coerceAtLeast(0)
                    hits.add(CleanupHit("custom_${rule.id}", "自定义:${rule.displayTitle.take(12)}", removed))
                    current = replaced.trim()
                }
            }
        }
        return current to current.isEmpty()
    }

    private fun isNavigationLine(text: String): Boolean {
        if (text.length > 36) return false
        if (hasDialogueQuote(text)) return false
        return NAVIGATION_LINE_REGEX.matches(text)
    }

    private fun isStandaloneSiteAdOrUrl(text: String, hadStrippedUrl: Boolean = false): Boolean {
        if (BARE_URL_LINE_REGEX.matches(text)) return true
        if (hasDialogueQuote(text) && !text.contains("http://") && !text.contains("https://") && !text.contains("www.")) {
            return false
        }
        if (text.length > 160) return false
        if (EXPLICIT_SITE_AD_LINE_REGEX.containsMatchIn(text)) return true
        if (AMBIGUOUS_ADDRESS_KEYWORD_REGEX.containsMatchIn(text)) {
            if (hadStrippedUrl) return true
            if (ADDRESS_PROMO_CONTEXT_REGEX.containsMatchIn(text)) return true
        }
        return false
    }

    private fun isStandaloneAuthorNote(text: String): Boolean {
        if (text.length > 320) return false
        if (hasDialogueQuote(text) && NARRATIVE_SUBJECT_VERB_REGEX.containsMatchIn(text)) return false
        return AUTHOR_NOTE_LINE_REGEX.containsMatchIn(text)
    }

    private fun isStandalonePromoLine(text: String): Boolean {
        if (text.length > 90) return false
        if (hasDialogueQuote(text)) return false
        if (NARRATIVE_SUBJECT_VERB_REGEX.containsMatchIn(text)) return false
        // Must NOT match normal prose mentioning voting in-story without explicit standalone promo form
        return PROMO_LINE_REGEX.matches(text)
    }

    private fun isPureDecorativeDivider(text: String): Boolean {
        if (text.length < 3) return false
        for (i in text.indices) {
            if (!isDecorativeDividerChar(text[i])) return false
        }
        return true
    }

    private fun isDecorativeDividerChar(ch: Char): Boolean {
        if (ch.isWhitespace()) return true
        return when (ch) {
            '=', '-', '*', '_', '~', '～', '·', '•', '★', '☆', '◆', '◇', '■', '□', '●', '○',
            '▲', '△', '▼', '▽', '※', '¤', '╬', '═', '─', '━', '┃', '┆', '┈', '┉', '┊',
            '…', '—', '+', '|', '/', '\\', '#' -> true
            else -> false
        }
    }

    private fun collapseExcessiveDecorativeSymbols(input: TrackedText): TrackedText {
        val text = input.text
        var hasExcessiveRun = false
        var hasMultiSpace = false
        var runCount = 0
        var dotRun = 0
        var spaceRun = 0
        for (i in text.indices) {
            val ch = text[i]
            if (ch.isWhitespace()) {
                spaceRun++
                if (spaceRun >= 2) hasMultiSpace = true
            } else {
                spaceRun = 0
            }
            if (ch == '.') {
                dotRun++
                if (dotRun >= 6) hasExcessiveRun = true
                runCount = 0
            } else {
                dotRun = 0
                if (isExcessiveSymbolChar(ch)) {
                    runCount++
                    if (runCount >= 5) hasExcessiveRun = true
                } else {
                    runCount = 0
                }
            }
        }
        if (!hasExcessiveRun && !hasMultiSpace) return input

        // Keep normal Chinese ellipsis (……) and em-dash (——), only collapse long junk runs (>= 5 chars)
        var out = if (hasExcessiveRun) {
            input.replaceRegex(EXCESSIVE_SYMBOL_RUN_REGEX) { m ->
                val ch = m.value[0]
                when (ch) {
                    '—' -> "——"
                    '…' -> "……"
                    '.' -> "..."
                    else -> ""
                }
            }
        } else {
            input
        }
        if (hasMultiSpace || hasExcessiveRun) {
            out = out.replaceRegex(MULTI_WHITESPACE_REGEX, " ").trim()
        }
        return out
    }

    private fun isExcessiveSymbolChar(ch: Char): Boolean = when (ch) {
        '=', '-', '*', '_', '~', '～', '·', '•', '★', '☆', '◆', '◇', '■', '□', '●', '○',
        '▲', '△', '▼', '▽', '※', '¤', '╬', '═', '─', '━', '┃', '┆', '┈', '┉', '┊',
        '—', '…', '#', '|', '^' -> true
        else -> false
    }

    private fun hasOpeningBracket(text: String): Boolean {
        for (i in text.indices) {
            when (text[i]) {
                '（', '(', '[', '【' -> return true
            }
        }
        return false
    }

    private fun mayContainUrl(text: String): Boolean {
        for (i in text.indices) {
            val c = text[i]
            if (c == '.' || c == ':') return true
        }
        return false
    }

    private fun isHighConfidenceDuplicateCandidate(raw: String, norm: String): Boolean {
        // Spare short refrains, dialogue exchanges, and short classical poetry lines
        if (norm.length < 12) return false
        if (hasDialogueQuote(raw) && raw.length <= 28) return false
        return true
    }

    private fun hasDialogueQuote(text: String): Boolean {
        for (i in text.indices) {
            when (text[i]) {
                '“', '”', '「', '」', '『', '』', '"' -> return true
            }
        }
        return false
    }

    private fun normalizeForExactMatch(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (ch.isLetterOrDigit() || ch.code in 0x4E00..0x9FFF) {
                append(ch.lowercaseChar())
            }
        }
    }

    data class CleanupBatchResult(
        val rawTitle: String,
        val spokenTitle: String,
        val titleModified: Boolean,
        val titleHits: List<CleanupHit>,
        val results: List<ParagraphProcessingResult>,
        val warnings: List<String>
    )

    companion object {
        private const val DUPLICATE_WINDOW_SIZE = 10

        private val TITLE_PROMO_BRACKET_REGEX = Regex(
            """[（(\[【]\s*(?:[^）)\]】]{0,16}(?:求月票|求推荐|求收藏|求订阅|求打赏|求追读|求鲜花|求评价|求票|加更|爆更|补更|万字更|万字大章|上架感言|新书求|感言|第[零一二三四五六七八九十两0-9]+更|(?:今日|今天|每日|保底|连续|已)[二两三四五六七八九十0-9]+更|[二两三四五]更(?:求|奉上|完毕|送上|到|！|!))[^）)\]】]{0,16}|[二两三四五]更)\s*[）)\]】]"""
        )

        private val TITLE_PROMO_TRAILING_REGEX = Regex(
            """[\s\-—·，,！!]+(?:求月票|求推荐票|求推荐|求收藏|求订阅|求打赏|求追读|求鲜花|求评价|求票)[！!。~～\s]*$"""
        )

        private val NAVIGATION_LINE_REGEX = Regex(
            """^[（(\[【<\s]*(?:上一章|下一章|返回目录|查看目录|返回书页|章节目录|加入书签|书签|章节报错|报错|本章完|本章未完(?:[，,\s]*(?:请)?(?:点击)?(?:翻页|下一页)继续阅读)?|未完待续|待续|请翻页继续阅读|请点击下一页继续阅读|点击下一页继续阅读|翻页继续阅读)[）)\]】>\s！!。~～，,、/|\-·]*$"""
        )

        private val BARE_URL_LINE_REGEX = Regex(
            """^(?:https?://\S+|www\.[a-zA-Z0-9\-]+\.[a-zA-Z]{2,}\S*|(?:[a-zA-Z0-9\-]+\.)+(?:com|cn|net|org|cc|me|tv|la|tw|hk|vip|info|top|xyz)(?:/\S*)?)$""",
            RegexOption.IGNORE_CASE
        )

        private val INLINE_URL_REGEX = Regex(
            """(?:https?://[^\s\u4e00-\u9fff，。！？；、）)】\]]+|www\.[a-zA-Z0-9\-]+\.[a-zA-Z]{2,}[^\s\u4e00-\u9fff，。！？；、）)】\]]*)""",
            RegexOption.IGNORE_CASE
        )

        private val EXPLICIT_SITE_AD_LINE_REGEX = Regex(
            """(?:本章由.{0,20}(?:提供|首发|整理|录入)|记住本站|一秒记住|请大家收藏|无弹窗|最快更新|正在手打中|请大家搜索|手机用户请访问|笔趣阁|看书网|顶点小说|飘天文学|新笔趣阁|推荐阅读[:：]|本小说网|免费阅读全文|小说阅读网|txt下载|百度搜索.{0,12}(?:免费阅读|最新章节))""",
            RegexOption.IGNORE_CASE
        )

        private val AMBIGUOUS_ADDRESS_KEYWORD_REGEX = Regex(
            """(?:最新网址|首发域名|永久地址|阅读网址)"""
        )

        private val ADDRESS_PROMO_CONTEXT_REGEX = Regex(
            """(?:[:：]|请记住|请访问|请收藏|收藏本站|本书|本站|防走丢|防失联|域名|手机版|官网|点击|复制|提供)"""
        )

        private val INLINE_BRACKET_AD_REGEX = Regex(
            """[（(\[【]\s*[^）)\]】]{0,28}(?:最新网址|一秒记住|无弹窗|最快更新|首发域名|笔趣阁|本章由|www\.|https?://)[^）)\]】]{0,28}\s*[）)\]】]""",
            RegexOption.IGNORE_CASE
        )

        private val AUTHOR_NOTE_LINE_REGEX = Regex(
            """^[（(\[【\s]*(?:作者有话说|作者的话|作者感言|作者碎碎念|上架感言|完本感言|题外话|请假条|卡文请假|ps|p\.s\.|p\.s)[:：\s，,。！!（(\-—]""",
            RegexOption.IGNORE_CASE
        )

        private val PROMO_LINE_REGEX = Regex(
            """^[（(\[【\s]*(?:(?:跪求|拜求|疯求|诚求|求一波|求一下|求个|求|大家有|各位|兄弟们|大佬们|书友们|麻烦|喜欢本书|觉得好看|支持一下)[^“”「」『』"]{0,32}(?:月票|推荐票|推荐|收藏|订阅|打赏|追读|鲜花|评价票|五星好评|催更|票票|票)|(?:月票|推荐票|收藏|订阅|打赏|追读|加更|爆更)[^“”「」『』"]{0,24}(?:加更|支持|谢谢|感谢|拜谢|冲榜|走起|投给))(?:[！!。~～，,、.\s·]*(?:兄弟们|大佬们|书友们|各位|大家|支持一下|谢谢|感谢|拜谢|多谢|加更|爆更|走起|冲榜|求月票|求推荐票|求推荐|求收藏|求订阅|求打赏|求追读))*[）)\]】\s！!。~～，,、.·]*$"""
        )

        private val INLINE_BRACKET_PROMO_REGEX = Regex(
            """[（(\[【]\s*(?:跪求|拜求|求一波|求个|求)(?:月票|推荐票|推荐|收藏|订阅|打赏|追读|鲜花|评价票|催更|票)[^）)\]】]{0,18}\s*[）)\]】]"""
        )

        private val NARRATIVE_SUBJECT_VERB_REGEX = Regex(
            """(?:他|她|它|他们|她们|林|众人|少年|青年|少女|男子|女子|老者|掌柜|弟子|主角)(?:向|对|朝|给|和|跟|看着|望着|对着).{0,10}(?:求|讨|要|投|说|道|笑|问|喊|叫|叹)"""
        )

        private val DECORATIVE_DIVIDER_REGEX = Regex(
            """^[=\-*_~～·•★☆◆◇■□●○▲△▼▽※¤╬═─━┃┆┈┉┊…—+|/\\#\s]{3,}$"""
        )

        private val EXCESSIVE_SYMBOL_RUN_REGEX = Regex(
            """([=\-*_~～·•★☆◆◇■□●○▲△▼▽※¤╬═─━┃┆┈┉┊—…#|^]{5,}|\.{6,})"""
        )

        private val MULTI_WHITESPACE_REGEX = Regex("""\s{2,}""")
    }
}
