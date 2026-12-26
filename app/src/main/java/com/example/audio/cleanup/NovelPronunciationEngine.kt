package com.example.audio.cleanup

data class PronunciationPreviewResult(
    val rawText: String,
    val spokenText: String,
    val changed: Boolean,
    val hits: List<CleanupHit>
)

/**
 * Single-pass, longest-match-first novel pronunciation dictionary engine.
 *
 * Guarantees:
 * - Zero cascading/chained replacements (each original matched span is consumed once).
 * - At any starting position, longest `term` wins; equal terms honor book > global > built-in.
 * - Uses [TrackedText] so every shortening/lengthening alias replacement preserves exact
 *   character-level highlight mapping back onto the raw paragraph.
 */
class NovelPronunciationEngine {

    fun buildIndex(rules: List<PronunciationRule>): Map<Char, List<PronunciationRule>> {
        if (rules.isEmpty()) return emptyMap()
        val byFirst = LinkedHashMap<Char, MutableList<PronunciationRule>>()
        for (rule in rules) {
            if (rule.term.isEmpty() || rule.spokenAlias.isEmpty()) continue
            val first = rule.term[0]
            byFirst.getOrPut(first) { ArrayList() }.add(rule)
        }
        // Sort each bucket longest-term-first so greedy prefix check always picks longest match
        byFirst.values.forEach { list ->
            list.sortByDescending { it.term.length }
        }
        return byFirst
    }

    fun applyToTracked(
        input: TrackedText,
        indexByFirstChar: Map<Char, List<PronunciationRule>>,
        hitsOut: MutableList<CleanupHit>
    ): TrackedText {
        if (input.isEmpty() || indexByFirstChar.isEmpty()) return input
        val text = input.text
        val len = text.length
        var pos = 0
        var edits: ArrayList<TextRangeEdit>? = null

        while (pos < len) {
            val candidates = indexByFirstChar[text[pos]]
            if (candidates == null) {
                pos++
                continue
            }
            var matched: PronunciationRule? = null
            for (rule in candidates) {
                val term = rule.term
                if (pos + term.length <= len && text.regionMatches(pos, term, 0, term.length, ignoreCase = false)) {
                    matched = rule
                    break
                }
            }
            if (matched != null) {
                val term = matched.term
                val alias = matched.spokenAlias
                if (edits == null) edits = ArrayList()
                edits.add(TextRangeEdit(pos, pos + term.length, alias))
                hitsOut.add(
                    CleanupHit(
                        ruleCode = "pron_${matched.id}",
                        reasonLabel = "发音:${term}→${alias}",
                        removedChars = 0
                    )
                )
                // Consume the matched raw span once — prevents cascading/chained replacements!
                pos += term.length
            } else {
                pos++
            }
        }

        return if (edits.isNullOrEmpty()) input else input.applyEdits(edits)
    }

    fun previewSentence(
        sentence: String,
        config: PronunciationConfig,
        bookId: String? = null
    ): PronunciationPreviewResult {
        val activeRules = config.effectiveRulesForBook(bookId)
        if (sentence.isEmpty() || activeRules.isEmpty()) {
            return PronunciationPreviewResult(sentence, sentence, changed = false, hits = emptyList())
        }
        val index = buildIndex(activeRules)
        val hits = ArrayList<CleanupHit>()
        val result = applyToTracked(TrackedText.identity(sentence), index, hits)
        return PronunciationPreviewResult(
            rawText = sentence,
            spokenText = result.text,
            changed = result.text != sentence,
            hits = hits
        )
    }
}

class DictionaryPronunciationStage(
    private val engine: NovelPronunciationEngine = NovelPronunciationEngine()
) : PronunciationStage {
    override val stageId: String = "pronunciation_dictionary"

    override fun process(context: SpeechPipelineContext): SpeechPipelineContext {
        val activeRules = context.pronunciationConfig.effectiveRulesForBook(context.bookId)
        if (activeRules.isEmpty()) return context

        val index = engine.buildIndex(activeRules)
        if (index.isEmpty()) return context

        // Apply to chapter title
        val titleHits = ArrayList<CleanupHit>()
        val updatedTitleTracked = engine.applyToTracked(TrackedText.identity(context.spokenTitle), index, titleHits)
        val titleChanged = updatedTitleTracked.text != context.spokenTitle

        // Apply to every non-filtered paragraph while preserving exact origin arrays
        val updatedEntries = context.entries.map { entry ->
            if (entry.filteredOut || entry.spokenText.isBlank()) {
                entry
            } else {
                val pHits = ArrayList<CleanupHit>()
                val updated = engine.applyToTracked(entry.toTrackedText(), index, pHits)
                if (pHits.isEmpty()) {
                    entry
                } else {
                    entry.copy(
                        spokenText = updated.text,
                        modified = entry.modified || updated.text != entry.rawText,
                        hits = if (entry.hits.isEmpty()) pHits else entry.hits + pHits,
                        spokenCharRawStarts = updated.rawStarts,
                        spokenCharRawEnds = updated.rawEnds
                    )
                }
            }
        }

        return context.copy(
            spokenTitle = updatedTitleTracked.text,
            titleModified = context.titleModified || titleChanged,
            titleHits = if (titleHits.isEmpty()) context.titleHits else context.titleHits + titleHits,
            entries = updatedEntries
        )
    }
}
