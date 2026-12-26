package com.example.audio.multivoice

import com.example.audio.cleanup.SpokenUtteranceSegment
import com.google.gson.Gson
import java.security.MessageDigest

enum class MultiVoiceRecognitionMode(val label: String) {
    LOCAL_RULES("本地规则（离线零流量）"),
    AI_ASSISTED("AI 辅助识别（需授权）")
}

enum class AttributionSource {
    LOCAL,
    AI,
    MANUAL
}

data class MultiVoiceConfig(
    /** Default OFF so existing users keep single-voice behavior. */
    val enabled: Boolean = false,
    val perBookEnabled: Map<String, Boolean> = emptyMap(),
    val recognitionMode: MultiVoiceRecognitionMode = MultiVoiceRecognitionMode.LOCAL_RULES,
    val narratorVoiceId: String = "zh-CN-YunxiNeural",
    val fallbackDialogueVoiceId: String = "zh-CN-XiaoxiaoNeural",
    val aiConsentGranted: Boolean = false
) {
    fun isEnabledForBook(bookId: String): Boolean {
        if (!enabled) return false
        return perBookEnabled[bookId] ?: true
    }

    fun withBookEnabled(bookId: String, bookOn: Boolean): MultiVoiceConfig {
        val next = perBookEnabled.toMutableMap()
        next[bookId] = bookOn
        return copy(perBookEnabled = next)
    }

    fun configSignature(bookId: String): String {
        if (!isEnabledForBook(bookId)) return ""
        val raw = "mv_v1|${recognitionMode.name}|$narratorVoiceId|$fallbackDialogueVoiceId|${if (aiConsentGranted) '1' else '0'}"
        return sha256(raw).take(16)
    }

    fun toJson(): String = GSON.toJson(this)

    companion object {
        private val GSON = Gson()
        fun fromJson(json: String?): MultiVoiceConfig {
            if (json.isNullOrBlank()) return MultiVoiceConfig()
            return runCatching {
                GSON.fromJson(json, MultiVoiceConfig::class.java) ?: MultiVoiceConfig()
            }.getOrDefault(MultiVoiceConfig())
        }
    }
}

data class VoiceRoleProfile(
    val roleId: String,
    val bookId: String,
    val canonicalName: String,
    val aliases: List<String> = emptyList(),
    val voiceId: String,
    val speechRateDelta: Int = 0,
    val pitchDelta: Int = 0,
    val isNarrator: Boolean = false,
    val isUnknownDialogue: Boolean = false
) {
    fun matchesName(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        return clean == canonicalName || aliases.any { it.trim() == clean }
    }

    companion object {
        const val NARRATOR_ROLE_ID = "role_narrator"
        const val UNKNOWN_DIALOGUE_ROLE_ID = "role_unknown_dialogue"

        fun defaultNarrator(bookId: String, voiceId: String = "zh-CN-YunxiNeural") = VoiceRoleProfile(
            roleId = NARRATOR_ROLE_ID,
            bookId = bookId,
            canonicalName = "旁白",
            aliases = emptyList(),
            voiceId = voiceId,
            isNarrator = true
        )

        fun defaultUnknownDialogue(bookId: String, voiceId: String = "zh-CN-XiaoxiaoNeural") = VoiceRoleProfile(
            roleId = UNKNOWN_DIALOGUE_ROLE_ID,
            bookId = bookId,
            canonicalName = "未识别对白",
            aliases = emptyList(),
            voiceId = voiceId,
            isUnknownDialogue = true
        )
    }
}

data class ManualSpeakerOverride(
    val bookId: String,
    val chapterHash: String,
    val segmentId: Int,
    val roleId: String
)

data class MultiVoiceUtterance(
    val segment: SpokenUtteranceSegment,
    val roleId: String,
    val speakerName: String,
    val confidence: Float,
    val source: AttributionSource,
    val isDialogue: Boolean,
    val voiceId: String,
    val speechRateDelta: Int = 0,
    val pitchDelta: Int = 0
)

data class MultiVoiceChunkPlan(
    val chunkIndex: Int,
    val roleId: String,
    val speakerName: String,
    val voiceId: String,
    val speechRateDelta: Int,
    val pitchDelta: Int,
    val text: String,
    val paragraphIndices: List<Int>,
    val utterances: List<MultiVoiceUtterance>,
    val cacheKey: String
)

internal fun sha256(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}
