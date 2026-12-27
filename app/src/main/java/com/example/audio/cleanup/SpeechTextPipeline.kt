package com.example.audio.cleanup

import com.example.data.local.ChapterContentFingerprint

/**
 * Shared mutable context flowing through each stage of the speech-text processing pipeline:
 * raw text -> cleanup -> pronunciation (reserved) -> smart segmentation (reserved) -> TTS.
 */
data class SpeechPipelineContext(
    val bookId: String?,
    val config: TextCleanupConfig,
    val rawTitle: String,
    val spokenTitle: String,
    val titleModified: Boolean,
    val titleHits: List<CleanupHit>,
    val rawParagraphs: List<String>,
    val entries: List<ParagraphProcessingResult>,
    val warnings: List<String> = emptyList(),
    val pronunciationConfig: PronunciationConfig = PronunciationConfig(),
    val segmentationConfig: SmartSegmentationConfig = SmartSegmentationConfig(),
    val utteranceSegments: List<SpokenUtteranceSegment> = emptyList()
)

interface SpeechTextStage {
    val stageId: String
    fun process(context: SpeechPipelineContext): SpeechPipelineContext
}

/** Reserved extension point for Phase 2.2 pronunciation / polyphone dictionary. */
interface PronunciationStage : SpeechTextStage

/** Reserved extension point for smart sentence segmentation / pause tuning. */
interface SmartSegmentationStage : SpeechTextStage

object NoOpPronunciationStage : PronunciationStage {
    override val stageId: String = "pronunciation_noop"
    override fun process(context: SpeechPipelineContext): SpeechPipelineContext = context
}

object NoOpSmartSegmentationStage : SmartSegmentationStage {
    override val stageId: String = "segmentation_noop"
    override fun process(context: SpeechPipelineContext): SpeechPipelineContext = context
}

class TextCleanupStage(
    private val engine: NovelTextCleanupEngine = NovelTextCleanupEngine()
) : SpeechTextStage {
    override val stageId: String = "text_cleanup"

    override fun process(context: SpeechPipelineContext): SpeechPipelineContext {
        val result = engine.cleanParagraphs(
            rawTitle = context.rawTitle,
            rawParagraphs = context.rawParagraphs,
            config = context.config,
            bookId = context.bookId
        )
        return context.copy(
            spokenTitle = result.spokenTitle,
            titleModified = result.titleModified,
            titleHits = result.titleHits,
            entries = result.results,
            warnings = if (result.warnings.isEmpty()) context.warnings else context.warnings + result.warnings
        )
    }
}

class SpeechTextPipeline(
    private val stages: List<SpeechTextStage> = defaultStages()
) {
    fun prepareChapter(
        rawTitle: String,
        rawParagraphs: List<String>,
        config: TextCleanupConfig,
        bookId: String? = null,
        pronunciationConfig: PronunciationConfig = PronunciationConfig(),
        segmentationConfig: SmartSegmentationConfig = SmartSegmentationConfig()
    ): PreparedSpeechChapter {
        val seedEntries = if (stages.firstOrNull() is TextCleanupStage) {
            emptyList()
        } else {
            rawParagraphs.mapIndexed { idx, text ->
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
        }
        var ctx = SpeechPipelineContext(
            bookId = bookId,
            config = config,
            rawTitle = rawTitle,
            spokenTitle = rawTitle,
            titleModified = false,
            titleHits = emptyList(),
            rawParagraphs = rawParagraphs,
            entries = seedEntries,
            pronunciationConfig = pronunciationConfig,
            segmentationConfig = segmentationConfig
        )
        for (stage in stages) {
            ctx = stage.process(ctx)
        }

        val entries = ctx.entries
        val aligned = ArrayList<String>(entries.size)
        val spokenItems = ArrayList<SpokenParagraphItem>(entries.size)
        val rawToSpoken = IntArray(entries.size) { -1 }
        val spokenToRawList = ArrayList<Int>(entries.size)
        val hitsByReason = LinkedHashMap<String, Int>()
        var filteredCount = 0
        var modifiedCount = 0
        var removedChars = 0

        for (hit in ctx.titleHits) {
            hitsByReason[hit.reasonLabel] = (hitsByReason[hit.reasonLabel] ?: 0) + 1
            removedChars += hit.removedChars
        }

        for (entry in entries) {
            if (entry.filteredOut || entry.spokenText.isBlank()) {
                aligned.add("")
                filteredCount++
            } else {
                val spokenIdx = spokenItems.size
                aligned.add(entry.spokenText)
                spokenItems.add(
                    SpokenParagraphItem(
                        spokenIndex = spokenIdx,
                        rawParagraphIndex = entry.rawIndex,
                        spokenText = entry.spokenText
                    )
                )
                rawToSpoken[entry.rawIndex] = spokenIdx
                spokenToRawList.add(entry.rawIndex)
                if (entry.modified) modifiedCount++
            }
            for (hit in entry.hits) {
                hitsByReason[hit.reasonLabel] = (hitsByReason[hit.reasonLabel] ?: 0) + 1
                removedChars += hit.removedChars
            }
        }

        val rawHash = ChapterContentFingerprint.computeFromParagraphs(rawParagraphs)
        val segSig = segmentationConfig.configSignature()
        val anyStageChangedOutput = ctx.titleModified ||
            ctx.spokenTitle != rawTitle ||
            entries.any { it.modified || it.filteredOut || it.spokenText != it.rawText }
        // Audio identity is derived purely from THIS chapter's actual spoken output plus active
        // segmentation/pause settings, NEVER from unused/unmatched global or book rules!
        val spokenHash = if (!anyStageChangedOutput && segSig.isBlank()) {
            rawHash
        } else {
            ChapterContentFingerprint.computeSpoken(
                spokenTitle = ctx.spokenTitle,
                spokenParagraphs = aligned,
                configSignature = segSig
            )
        }
        val effectiveSig = when {
            !anyStageChangedOutput && segSig.isBlank() -> ""
            segSig.isNotBlank() -> "${spokenHash.orEmpty().take(12)}_$segSig"
            else -> spokenHash.orEmpty().take(16)
        }

        return PreparedSpeechChapter(
            rawTitle = rawTitle,
            spokenTitle = ctx.spokenTitle,
            titleModified = ctx.titleModified,
            titleHits = ctx.titleHits,
            rawParagraphs = rawParagraphs,
            spokenParagraphsAligned = aligned,
            entries = entries,
            spokenItems = spokenItems,
            rawToSpokenIndex = rawToSpoken,
            spokenToRawIndex = spokenToRawList.toIntArray(),
            rawContentFingerprint = rawHash,
            spokenContentFingerprint = spokenHash,
            configSignature = effectiveSig,
            filteredParagraphCount = filteredCount,
            modifiedParagraphCount = modifiedCount,
            removedCharCount = removedChars,
            hitsByReason = hitsByReason,
            ruleWarnings = ctx.warnings.distinct(),
            utteranceSegments = ctx.utteranceSegments
        )
    }

    companion object {
        fun defaultStages(
            cleanupEngine: NovelTextCleanupEngine = NovelTextCleanupEngine(),
            pronunciationStage: PronunciationStage = DictionaryPronunciationStage(),
            segmentationStage: SmartSegmentationStage = RuleBasedSmartSegmentationStage()
        ): List<SpeechTextStage> = listOf(
            TextCleanupStage(cleanupEngine),
            pronunciationStage,
            segmentationStage
        )
    }
}
