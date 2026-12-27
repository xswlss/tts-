package com.example.audio.cleanup

import com.example.data.local.TtsEngineType
import com.google.gson.Gson
import java.security.MessageDigest

enum class PauseStrength(
    val label: String,
    val sentencePauseMs: Int,
    val paragraphPauseMs: Int,
    val dialoguePauseMs: Int
) {
    COMPACT("紧凑", sentencePauseMs = 140, paragraphPauseMs = 260, dialoguePauseMs = 180),
    NATURAL("自然", sentencePauseMs = 240, paragraphPauseMs = 460, dialoguePauseMs = 300),
    RELAXED("舒缓", sentencePauseMs = 360, paragraphPauseMs = 680, dialoguePauseMs = 420)
}

enum class ProsodyStyle(val label: String) {
    NATURAL("自然平稳"),
    STORYTELLING("说书节奏"),
    DIALOGUE_ENHANCED("对白鲜明")
}

data class SmartSegmentationConfig(
    /**
     * Independent toggle, defaults to FALSE so upgrading users keep exact legacy chunking/caches.
     */
    val enabled: Boolean = false,
    val firstChunkMaxChars: Int = 130,
    val secondChunkMaxChars: Int = 360,
    val steadyChunkMaxChars: Int = 580,
    val maxUtteranceChars: Int = 120,
    val pauseStrength: PauseStrength = PauseStrength.NATURAL,
    val prosodyStyle: ProsodyStyle = ProsodyStyle.NATURAL,
    val optimizeDialogueBreaks: Boolean = true
) {
    fun activeSummary(): String {
        if (!enabled) return "已关闭"
        return "已启用 · ${pauseStrength.label}停顿 · ${prosodyStyle.label}"
    }

    /**
     * Deterministic signature covering all active chunking, pause, and prosody settings.
     * Returns empty string when disabled so legacy chunk caches remain byte-for-byte compatible.
     */
    fun configSignature(): String {
        if (!enabled) return ""
        val raw = "seg_v2|$firstChunkMaxChars|$secondChunkMaxChars|$steadyChunkMaxChars|$maxUtteranceChars|${pauseStrength.name}|${prosodyStyle.name}|${if (optimizeDialogueBreaks) '1' else '0'}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun toJson(): String = GSON.toJson(this)

    companion object {
        private val GSON = Gson()

        fun fromJson(json: String?): SmartSegmentationConfig {
            if (json.isNullOrBlank()) return SmartSegmentationConfig()
            return runCatching {
                val parsed = GSON.fromJson(json, SmartSegmentationConfig::class.java) ?: return SmartSegmentationConfig()
                parsed.copy(
                    firstChunkMaxChars = parsed.firstChunkMaxChars.coerceIn(60, 260),
                    secondChunkMaxChars = parsed.secondChunkMaxChars.coerceIn(180, 500),
                    steadyChunkMaxChars = parsed.steadyChunkMaxChars.coerceIn(260, 900),
                    maxUtteranceChars = parsed.maxUtteranceChars.coerceIn(40, 260),
                    pauseStrength = runCatching { parsed.pauseStrength }.getOrNull() ?: PauseStrength.NATURAL,
                    prosodyStyle = runCatching { parsed.prosodyStyle }.getOrNull() ?: ProsodyStyle.NATURAL
                )
            }.getOrDefault(SmartSegmentationConfig())
        }
    }
}

/**
 * Single spoken utterance produced by [SmartSegmentationEngine].
 * Carries exact originating coordinates in both spoken text and raw paragraph text
 * (projected through [TrackedText]) so highlights, click-to-read, seek, and resume
 * stay accurately aligned even when a single paragraph splits into multiple chunks.
 */
data class SpokenUtteranceSegment(
    val segmentIndex: Int,
    val rawParagraphIndex: Int,
    val spokenStartInParagraph: Int,
    val spokenEndInParagraph: Int,
    val rawStartInParagraph: Int,
    val rawEndInParagraph: Int,
    val text: String,
    val isParagraphEnd: Boolean,
    val isDialogue: Boolean,
    val pauseAfterMs: Int,
    val prosodyHint: String = "normal", // "normal" | "dialogue" | "narrative_break" | "exclaim" | "question"
    val originSegmentIndex: Int = segmentIndex,
    val charRawStarts: IntArray? = null,
    val charRawEnds: IntArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpokenUtteranceSegment) return false
        return segmentIndex == other.segmentIndex &&
            rawParagraphIndex == other.rawParagraphIndex &&
            spokenStartInParagraph == other.spokenStartInParagraph &&
            spokenEndInParagraph == other.spokenEndInParagraph &&
            rawStartInParagraph == other.rawStartInParagraph &&
            rawEndInParagraph == other.rawEndInParagraph &&
            text == other.text &&
            isParagraphEnd == other.isParagraphEnd &&
            isDialogue == other.isDialogue &&
            pauseAfterMs == other.pauseAfterMs &&
            prosodyHint == other.prosodyHint &&
            originSegmentIndex == other.originSegmentIndex &&
            (charRawStarts contentEquals other.charRawStarts) &&
            (charRawEnds contentEquals other.charRawEnds)
    }

    override fun hashCode(): Int {
        var result = segmentIndex
        result = 31 * result + rawParagraphIndex
        result = 31 * result + spokenStartInParagraph
        result = 31 * result + spokenEndInParagraph
        result = 31 * result + rawStartInParagraph
        result = 31 * result + rawEndInParagraph
        result = 31 * result + text.hashCode()
        result = 31 * result + isParagraphEnd.hashCode()
        result = 31 * result + isDialogue.hashCode()
        result = 31 * result + pauseAfterMs
        result = 31 * result + prosodyHint.hashCode()
        result = 31 * result + originSegmentIndex
        result = 31 * result + (charRawStarts?.contentHashCode() ?: 0)
        result = 31 * result + (charRawEnds?.contentHashCode() ?: 0)
        return result
    }
}

object SegmentationEngineCompatibility {
    fun supportsCustomPause(engineType: TtsEngineType): Boolean = when (engineType) {
        TtsEngineType.LOCAL_NEURAL_TTS -> true
        TtsEngineType.EDGE_TTS_PROXY -> false
        TtsEngineType.SYSTEM_TTS -> true
        TtsEngineType.CUSTOM_HTTP -> true
        TtsEngineType.AZURE_SPEECH -> true
    }

    fun formatBadge(engineType: TtsEngineType): String = when (engineType) {
        TtsEngineType.LOCAL_NEURAL_TTS -> "内置神经语音：极速离线逐句断句 + 自定义自然停顿 + 多角色"
        TtsEngineType.EDGE_TTS_PROXY -> "微软 Edge：智能分块首音加速（仅自然标点节奏，不支持自定义句间静音停顿）"
        TtsEngineType.SYSTEM_TTS -> "系统 TTS：逐句断句 + 独立静音停顿调度（不读标签）"
        TtsEngineType.CUSTOM_HTTP -> "自定义 HTTP：逐句断句 + 独立停顿调度（不读标签）"
        TtsEngineType.AZURE_SPEECH -> "Azure：逐句断句 + 原生 SSML <break> 停顿与韵律"
    }
}
