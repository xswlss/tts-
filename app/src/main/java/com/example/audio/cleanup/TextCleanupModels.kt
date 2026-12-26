package com.example.audio.cleanup

import com.google.gson.Gson
import java.security.MessageDigest
import java.util.UUID

enum class TextCleanupPreset(val label: String) {
    CONSERVATIVE("保守"),
    STANDARD("标准"),
    CUSTOM("自定义")
}

enum class RuleScopeSelection {
    GLOBAL,
    ORIGINAL_BOOK,
    CURRENT_BOOK
}

object RuleScopeHelper {
    fun initialScopeSelection(originalBookId: String?, currentPreviewBookId: String?): RuleScopeSelection {
        val orig = originalBookId?.takeIf { it.isNotBlank() }
        val curr = currentPreviewBookId?.takeIf { it.isNotBlank() }
        return when {
            orig == null -> RuleScopeSelection.GLOBAL
            curr != null && orig == curr -> RuleScopeSelection.CURRENT_BOOK
            else -> RuleScopeSelection.ORIGINAL_BOOK
        }
    }

    fun canUseCurrentBookScope(currentPreviewBookId: String?): Boolean =
        !currentPreviewBookId.isNullOrBlank()

    fun resolveSavedBookId(
        originalBookId: String?,
        currentPreviewBookId: String?,
        selection: RuleScopeSelection
    ): String? {
        val orig = originalBookId?.takeIf { it.isNotBlank() }
        val curr = currentPreviewBookId?.takeIf { it.isNotBlank() }
        return when (selection) {
            RuleScopeSelection.GLOBAL -> null
            RuleScopeSelection.ORIGINAL_BOOK -> orig
            RuleScopeSelection.CURRENT_BOOK -> curr ?: orig
        }
    }
}

data class CustomCleanupRule(
    val id: String = UUID.randomUUID().toString().take(12),
    val name: String = "",
    val pattern: String = "",
    val replacement: String = "",
    val isRegex: Boolean = false,
    val enabled: Boolean = true,
    val bookId: String? = null,
    val matchWholeParagraph: Boolean = false
) {
    val displayTitle: String
        get() = name.trim().ifBlank { pattern.trim().take(24).ifBlank { "未命名规则" } }

    val isBookScoped: Boolean
        get() = !bookId.isNullOrBlank()
}

data class TextCleanupConfig(
    /**
     * Default FALSE so upgrading users retain 100% original playback behavior until they opt in.
     */
    val enabled: Boolean = false,
    val preset: TextCleanupPreset = TextCleanupPreset.CONSERVATIVE,
    val filterPromoTickets: Boolean = true,
    val filterSiteAdsAndUrls: Boolean = true,
    val filterNavigationText: Boolean = true,
    val filterTitlePromo: Boolean = true,
    val filterDecorativeSymbols: Boolean = true,
    val filterDuplicateChapterTitle: Boolean = true,
    /** High-risk rules default OFF in CONSERVATIVE mode. */
    val filterAuthorNotes: Boolean = false,
    val filterDuplicateParagraphs: Boolean = false,
    val customRules: List<CustomCleanupRule> = emptyList()
) {
    fun withPreset(target: TextCleanupPreset): TextCleanupConfig = when (target) {
        TextCleanupPreset.CONSERVATIVE -> copy(
            preset = TextCleanupPreset.CONSERVATIVE,
            filterPromoTickets = true,
            filterSiteAdsAndUrls = true,
            filterNavigationText = true,
            filterTitlePromo = true,
            filterDecorativeSymbols = true,
            filterDuplicateChapterTitle = true,
            filterAuthorNotes = false,
            filterDuplicateParagraphs = false
        )
        TextCleanupPreset.STANDARD -> copy(
            preset = TextCleanupPreset.STANDARD,
            filterPromoTickets = true,
            filterSiteAdsAndUrls = true,
            filterNavigationText = true,
            filterTitlePromo = true,
            filterDecorativeSymbols = true,
            filterDuplicateChapterTitle = true,
            filterAuthorNotes = true,
            filterDuplicateParagraphs = true
        )
        TextCleanupPreset.CUSTOM -> copy(preset = TextCleanupPreset.CUSTOM)
    }

    fun effectiveRulesForBook(bookId: String?): List<CustomCleanupRule> {
        if (customRules.isEmpty()) return emptyList()
        return customRules.filter { rule ->
            rule.enabled &&
                rule.pattern.isNotEmpty() &&
                (rule.bookId.isNullOrBlank() || (!bookId.isNullOrBlank() && rule.bookId == bookId))
        }
    }

    fun activeRuleSummary(): String {
        if (!enabled) return "已关闭"
        val builtinCount = listOf(
            filterPromoTickets,
            filterSiteAdsAndUrls,
            filterNavigationText,
            filterTitlePromo,
            filterDecorativeSymbols,
            filterDuplicateChapterTitle,
            filterAuthorNotes,
            filterDuplicateParagraphs
        ).count { it }
        val customCount = customRules.count { it.enabled && it.pattern.isNotEmpty() }
        return if (customCount > 0) {
            "${preset.label} · ${builtinCount}项内置 + ${customCount}条自定义"
        } else {
            "${preset.label} · ${builtinCount}项内置"
        }
    }

    /**
     * Deterministic cache signature over all active settings & book-scoped custom rules.
     * Returns empty string when disabled so legacy cache keys remain byte-for-byte compatible.
     */
    fun configSignature(bookId: String?): String {
        if (!enabled) return ""
        val sb = StringBuilder(192)
        sb.append("v1|")
        sb.append(if (filterPromoTickets) '1' else '0')
        sb.append(if (filterSiteAdsAndUrls) '1' else '0')
        sb.append(if (filterNavigationText) '1' else '0')
        sb.append(if (filterTitlePromo) '1' else '0')
        sb.append(if (filterDecorativeSymbols) '1' else '0')
        sb.append(if (filterDuplicateChapterTitle) '1' else '0')
        sb.append(if (filterAuthorNotes) '1' else '0')
        sb.append(if (filterDuplicateParagraphs) '1' else '0')
        val activeRules = effectiveRulesForBook(bookId)
        for (rule in activeRules) {
            sb.append('|')
                .append(if (rule.isRegex) 'R' else 'K')
                .append(if (rule.matchWholeParagraph) 'W' else 'I')
                .append(':')
                .append(rule.pattern.length)
                .append(':')
                .append(rule.pattern)
                .append("->")
                .append(rule.replacement.length)
                .append(':')
                .append(rule.replacement)
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sb.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun toJson(): String = GSON.toJson(this)

    companion object {
        private val GSON = Gson()

        fun fromJson(json: String?): TextCleanupConfig {
            if (json.isNullOrBlank()) return TextCleanupConfig()
            return runCatching {
                val parsed = GSON.fromJson(json, TextCleanupConfig::class.java) ?: return TextCleanupConfig()
                val safePreset = runCatching { parsed.preset }.getOrNull() ?: TextCleanupPreset.CONSERVATIVE
                val safeRules = runCatching {
                    parsed.customRules.orEmpty().mapNotNull { r ->
                        if (r == null) null
                        else r.copy(
                            id = r.id.orEmpty().ifBlank { UUID.randomUUID().toString().take(12) },
                            name = r.name.orEmpty(),
                            pattern = r.pattern.orEmpty(),
                            replacement = r.replacement.orEmpty(),
                            bookId = r.bookId?.takeIf { it.isNotBlank() }
                        )
                    }
                }.getOrDefault(emptyList())
                parsed.copy(
                    preset = safePreset,
                    customRules = safeRules
                )
            }.getOrDefault(TextCleanupConfig())
        }
    }
}

data class CleanupHit(
    val ruleCode: String,
    val reasonLabel: String,
    val removedChars: Int
)

data class ParagraphProcessingResult(
    val rawIndex: Int,
    val rawText: String,
    val spokenText: String,
    val filteredOut: Boolean,
    val modified: Boolean,
    val hits: List<CleanupHit>,
    val spokenCharRawStarts: IntArray? = null,
    val spokenCharRawEnds: IntArray? = null
) {
    fun toTrackedText(): TrackedText {
        val s = spokenCharRawStarts
        val e = spokenCharRawEnds
        return if (s != null && e != null && s.size == spokenText.length && e.size == spokenText.length) {
            TrackedText.fromRawArrays(spokenText, s, e)
        } else {
            TrackedText.identity(spokenText)
        }
    }
}

data class SpokenParagraphItem(
    val spokenIndex: Int,
    val rawParagraphIndex: Int,
    val spokenText: String
)

data class PreparedSpeechChapter(
    val rawTitle: String,
    val spokenTitle: String,
    val titleModified: Boolean,
    val titleHits: List<CleanupHit>,
    val rawParagraphs: List<String>,
    /**
     * Same length as [rawParagraphs]. Filtered paragraphs are replaced with "" so
     * [com.example.audio.EdgeChapterPlanner] and [com.example.audio.ChapterTimelineAligner]
     * preserve exact original `rawParagraphIndex` coordinates with zero drift.
     */
    val spokenParagraphsAligned: List<String>,
    val entries: List<ParagraphProcessingResult>,
    val spokenItems: List<SpokenParagraphItem>,
    val rawToSpokenIndex: IntArray,
    val spokenToRawIndex: IntArray,
    val rawContentFingerprint: String?,
    val spokenContentFingerprint: String?,
    val configSignature: String,
    val filteredParagraphCount: Int,
    val modifiedParagraphCount: Int,
    val removedCharCount: Int,
    val hitsByReason: Map<String, Int>,
    val ruleWarnings: List<String> = emptyList(),
    val utteranceSegments: List<SpokenUtteranceSegment> = emptyList()
) {
    val filteredRawIndices: Set<Int> by lazy {
        entries.filter { it.filteredOut }.mapTo(LinkedHashSet()) { it.rawIndex }
    }

    val isEntireChapterFiltered: Boolean
        get() = rawParagraphs.isNotEmpty() && spokenItems.isEmpty()

    val hasAnyEffect: Boolean
        get() = titleModified || filteredParagraphCount > 0 || modifiedParagraphCount > 0

    fun spokenTextAt(rawIndex: Int): String =
        spokenParagraphsAligned.getOrNull(rawIndex).orEmpty()

    fun nextSpeakableRawIndex(fromRawIndex: Int): Int {
        if (spokenItems.isEmpty()) return -1
        for (i in fromRawIndex.coerceAtLeast(0) until spokenParagraphsAligned.size) {
            if (spokenParagraphsAligned[i].isNotBlank()) return i
        }
        return -1
    }

    fun prevSpeakableRawIndex(fromRawIndex: Int): Int {
        if (spokenItems.isEmpty()) return -1
        val start = fromRawIndex.coerceAtMost(spokenParagraphsAligned.lastIndex)
        for (i in start downTo 0) {
            if (spokenParagraphsAligned[i].isNotBlank()) return i
        }
        return -1
    }

    fun nearestSpeakableRawIndex(targetRawIndex: Int): Int {
        if (spokenItems.isEmpty()) return -1
        val safe = targetRawIndex.coerceIn(0, spokenParagraphsAligned.lastIndex)
        if (spokenParagraphsAligned[safe].isNotBlank()) return safe
        val forward = nextSpeakableRawIndex(safe + 1)
        if (forward >= 0) return forward
        return prevSpeakableRawIndex(safe - 1)
    }

    fun nextSpeakableTexts(afterRawIndex: Int, limit: Int): List<String> {
        if (limit <= 0 || spokenItems.isEmpty()) return emptyList()
        val result = ArrayList<String>(limit)
        for (i in (afterRawIndex + 1).coerceAtLeast(0) until spokenParagraphsAligned.size) {
            val t = spokenParagraphsAligned[i]
            if (t.isNotBlank()) {
                result.add(t)
                if (result.size >= limit) break
            }
        }
        return result
    }

    /**
     * Projects a character highlight span inside the spoken paragraph back onto the original
     * raw paragraph using exact per-character origin intervals recorded during every edit stage.
     * Handles repeated phrases, deletions, shortening, and lengthening replacements without drift.
     */
    fun mapSpokenSpanToRawSpan(rawIndex: Int, spokenStart: Int, spokenEnd: Int): Pair<Int, Int> {
        val raw = rawParagraphs.getOrNull(rawIndex) ?: return 0 to 0
        if (raw.isEmpty()) return 0 to 0
        val entry = entries.getOrNull(rawIndex)
        val spoken = spokenParagraphsAligned.getOrNull(rawIndex).orEmpty()
        if (spoken.isEmpty()) return 0 to 0

        val starts = entry?.spokenCharRawStarts
        val ends = entry?.spokenCharRawEnds
        if (starts != null && ends != null && starts.size == spoken.length && ends.size == spoken.length) {
            return TrackedText.fromRawArrays(spoken, starts, ends)
                .projectSpanToRaw(spokenStart, spokenEnd, raw.length)
        }

        if (spoken == raw) {
            val s = spokenStart.coerceIn(0, raw.length)
            val e = spokenEnd.coerceIn(s, raw.length)
            return s to e
        }
        val sSafe = spokenStart.coerceIn(0, spoken.length)
        val eSafe = spokenEnd.coerceIn(sSafe, spoken.length)
        if (eSafe > sSafe) {
            val slice = spoken.substring(sSafe, eSafe)
            val exact = raw.indexOf(slice)
            if (exact >= 0) {
                return exact to (exact + slice.length).coerceAtMost(raw.length)
            }
        }
        val rawStart = ((sSafe.toDouble() / spoken.length.toDouble()) * raw.length).toInt().coerceIn(0, raw.length)
        val rawEnd = ((eSafe.toDouble() / spoken.length.toDouble()) * raw.length).toInt().coerceIn(rawStart, raw.length)
        return rawStart to rawEnd
    }
}
