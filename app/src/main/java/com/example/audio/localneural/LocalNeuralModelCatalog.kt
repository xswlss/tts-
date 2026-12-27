package com.example.audio.localneural

import kotlin.math.abs

data class LocalNeuralModelSpec(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val numSpeakers: Int,
    val isBuiltInAsset: Boolean,
    val downloadUrl: String = "",
    val approxSizeMb: Int = 30
)

data class LocalVoicePreset(
    val id: String,
    val label: String,
    val description: String,
    val aishell3Sid: Int,
    val kokoroSid: Int
)

/**
 * Catalog of built-in and downloadable sherpa-onnx offline multi-speaker TTS models
 * plus deterministic speaker ID mapping across curated presets and legacy Edge voice IDs.
 */
object LocalNeuralModelCatalog {
    const val VITS_AISHELL3_ID = "vits-icefall-zh-aishell3"
    const val KOKORO_V1_1_ID = "kokoro-int8-multi-lang-v1_1"

    const val KOKORO_DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_1.tar.bz2"

    internal val builtInFiles = mapOf(
        "date.fst" to "eb8aa079ae3cb81d8f4404992f39d61a0cb990947512b5b8d1e54d1f6980e718",
        "lexicon.txt" to "ab2e61d357551e7b24ddd965d924aca784c20165ff58c150794e539c6b5e9e35",
        "model.onnx" to "5511d651b7840c0a93a6bbfd4afd070a2c7f39ca1ec3ff2ecd73191519bbb852",
        "new_heteronym.fst" to "ca14b2127e27baa571664e4bb791e143e7425f56a6bc29db08d74f97e6aa4e29",
        "number.fst" to "743f402181fcfebf76cc2f0546b71fa26476e626fbe4e460fb7b4c3a7a8bd5bd",
        "phone.fst" to "1ac2b6fa56b1442320c4de7db08353bab8963a2b57f365eebcdd3a2d3562f8d7",
        "tokens.txt" to "50b45a7b7de1752fd3c7b4755661c285f1547f59186eca2281089a81307ad953"
    )

    val MODELS: List<LocalNeuralModelSpec> = listOf(
        LocalNeuralModelSpec(
            id = VITS_AISHELL3_ID,
            displayName = "中文极速 VITS（内置）",
            subtitle = "174 个中文音色，离线运行。首次使用需要准备模型文件。",
            numSpeakers = 174,
            isBuiltInAsset = true,
            approxSizeMb = 30
        ),
        LocalNeuralModelSpec(
            id = KOKORO_V1_1_ID,
            displayName = "Kokoro 高清多语种",
            subtitle = "103 个高拟真中英说话人，适合精听长篇小说（需下载）",
            numSpeakers = 103,
            isBuiltInAsset = false,
            downloadUrl = KOKORO_DOWNLOAD_URL,
            approxSizeMb = 140
        )
    )

    // Model speaker numbers are unrelated. Keep role presets distinct for each model.
    val PRESETS: List<LocalVoicePreset> = listOf(
        LocalVoicePreset("local_narrator_calm", "旁白 · 沉稳男声", "低沉平稳，适合玄幻/悬疑旁白", aishell3Sid = 10, kokoroSid = 100),
        LocalVoicePreset("local_female_gentle", "女主 · 温柔女声", "柔和自然，适合现代/古言对白", aishell3Sid = 0, kokoroSid = 45),
        LocalVoicePreset("local_male_young", "男主 · 青年男声", "清朗干练，适合主角对白", aishell3Sid = 40, kokoroSid = 98),
        LocalVoicePreset("local_female_bright", "少女 · 清亮女声", "活泼明快，适合配角/少女", aishell3Sid = 35, kokoroSid = 46),
        LocalVoicePreset("local_male_deep", "长者 · 厚重男声", "厚重沧桑，适合师尊/反派", aishell3Sid = 58, kokoroSid = 102),
        LocalVoicePreset("local_female_cool", "御姐 · 清冷女声", "克制干脆，适合高冷角色", aishell3Sid = 72, kokoroSid = 47),
        LocalVoicePreset("local_male_story", "说书 · 叙事男声", "起伏自然，适合长篇听书", aishell3Sid = 46, kokoroSid = 99),
        LocalVoicePreset("local_female_soft", "温婉 · 轻柔女声", "轻柔细腻，适合睡前听书", aishell3Sid = 112, kokoroSid = 48)
    )

    private val EDGE_TO_PRESET: Map<String, LocalVoicePreset> = mapOf(
        "zh-CN-YunxiNeural" to PRESETS[2],
        "zh-CN-XiaoxiaoNeural" to PRESETS[1],
        "zh-CN-YunyangNeural" to PRESETS[0],
        "zh-CN-XiaoyiNeural" to PRESETS[3],
        "zh-CN-YunjianNeural" to PRESETS[4],
        "zh-CN-XiaochenNeural" to PRESETS[5],
        "zh-CN-YunxiaNeural" to PRESETS[6],
        "zh-CN-XiaohanNeural" to PRESETS[7]
    )

    fun modelById(modelId: String): LocalNeuralModelSpec =
        MODELS.firstOrNull { it.id == modelId } ?: MODELS.first()

    fun switchSpeaker(sid: Int, from: String, to: String): Int {
        val matched = PRESETS.firstOrNull { resolveSpeakerId(it.id, from) == sid }
        return if (matched == null) sid.coerceIn(0, modelById(to).numSpeakers - 1)
            else resolveSpeakerId(matched.id, to)
    }

    fun labelForVoiceId(voiceId: String, modelId: String, defaultSid: Int): String {
        val preset = PRESETS.firstOrNull { it.id == voiceId }
        if (preset != null) return preset.label
        val edgeMapped = EDGE_TO_PRESET[voiceId]
        if (edgeMapped != null) return edgeMapped.label
        val sid = resolveSpeakerId(voiceId, modelId, defaultSid, modelById(modelId).numSpeakers)
        val modelTag = if (modelId == KOKORO_V1_1_ID) "Kokoro" else "VITS"
        return "$modelTag 音色 #$sid"
    }

    /**
     * Resolves a role/preference voiceId into a valid speaker index `[0, numSpeakers)`.
     * Supports:
     * 1. Explicit `"local_sid_<N>"`
     * 2. Curated preset ID (`"local_narrator_calm"`, etc.)
     * 3. Legacy Edge voice IDs (`"zh-CN-YunxiNeural"`, etc.) so existing multi-voice
     *    book role tables automatically get distinct local speakers without reconfiguration.
     * 4. Deterministic hash fallback so unknown custom IDs stay stable across chapters.
     */
    fun resolveSpeakerId(
        voiceId: String,
        modelId: String,
        defaultSid: Int = 10,
        numSpeakers: Int = modelById(modelId).numSpeakers
    ): Int {
        val cap = numSpeakers.coerceAtLeast(1)
        val clean = voiceId.trim()
        val isKokoro = modelId == KOKORO_V1_1_ID

        if (clean.isEmpty()) {
            return defaultSid.coerceIn(0, cap - 1)
        }
        if (clean.startsWith("local_sid_")) {
            val parsed = clean.removePrefix("local_sid_").toIntOrNull()
            if (parsed != null) return ((parsed % cap) + cap) % cap
        }
        PRESETS.firstOrNull { it.id == clean }?.let { preset ->
            val raw = if (isKokoro) preset.kokoroSid else preset.aishell3Sid
            return raw.coerceIn(0, cap - 1)
        }
        EDGE_TO_PRESET[clean]?.let { preset ->
            val raw = if (isKokoro) preset.kokoroSid else preset.aishell3Sid
            return raw.coerceIn(0, cap - 1)
        }
        val numeric = clean.toIntOrNull()
        if (numeric != null) {
            return ((numeric % cap) + cap) % cap
        }
        // Deterministic positive FNV-1a-like hash across models
        var hash = 2166136261L
        for (ch in clean) {
            hash = hash xor ch.code.toLong()
            hash = (hash * 16777619L) and 0xFFFFFFFFL
        }
        return (abs(hash) % cap.toLong()).toInt()
    }
}
