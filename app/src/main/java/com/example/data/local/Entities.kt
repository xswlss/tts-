package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class BookSourceType(val label: String) {
    LOCAL_TXT("本地 TXT"),
    LOCAL_EPUB("本地 EPUB"),
    REMOTE_LOCAL("服务端书库"),
    AI_URL("AI 下载"),
    AI_TEXT("AI 直传")
}

enum class ReaderThemeMode(
    val displayName: String,
    val bgHex: Long,
    val textHex: Long,
    val secondaryTextHex: Long,
    val isDark: Boolean
) {
    PURE_WHITE("纯白", 0xFFF7F7F7, 0xFF1F2329, 0xFF6B7280, false),
    WARM_CREAM("暖米黄", 0xFFF5EFE4, 0xFF2E261E, 0xFF7B6D5D, false),
    PARCHMENT("牛皮纸", 0xFFEAE0CC, 0xFF33291E, 0xFF7C6B57, false),
    EYE_GREEN("豆沙绿", 0xFFCCE8CF, 0xFF1E3322, 0xFF4F6B54, false),
    MIST_BLUE("静谧蓝", 0xFFD2DCE8, 0xFF1D2939, 0xFF536478, false),
    DARK_SLATE("深夜灰", 0xFF222428, 0xFFC5C9D1, 0xFF7C838E, true),
    AMOLED_BLACK("纯黑夜", 0xFF111214, 0xFFB8BDC5, 0xFF727882, true)
}

enum class PageTurnMode(val label: String) {
    SIMULATION("仿真"),
    COVER("覆盖"),
    HORIZONTAL_SLIDE("平移"),
    VERTICAL_SCROLL("上下"),
    NONE("无动画");

    val isHorizontalPaged: Boolean
        get() = this != VERTICAL_SCROLL
}

enum class ReaderFontStyle(val label: String) {
    SYSTEM("系统字体"),
    SERIF("书阁宋体"),
    SANS("清雅黑体"),
    MONOSPACE("等宽手稿")
}

enum class ReaderBackgroundTexture(val label: String) {
    NONE("纯色"),
    BAMBOO("竹影"),
    INK_MOUNTAIN("远山"),
    SILK_WAVE("云纹"),
    STARLIGHT("星夜")
}

enum class TtsEngineType(val displayName: String, val subtitle: String) {
    LOCAL_NEURAL_TTS("内置神经语音（离线）", "174 个中文音色，可选下载 Kokoro 高清模型"),
    EDGE_TTS_PROXY("微软 Edge 语音（内置直连）", "免配置直连微软官方神经音色 · 晓晓/云希等开箱即用"),
    SYSTEM_TTS("Android 系统语音", "离线兜底 · 兼容系统与本机第三方语音插件"),
    AZURE_SPEECH("微软 Azure Speech API", "官方高拟真 Neural 语音合成（需密钥）"),
    CUSTOM_HTTP("自定义 HTTP TTS 接口", "自由对接 GPT-SoVITS / Fish-Speech / CosyVoice / 火山 / MiniMax 等")
}

data class CustomTtsPreset(
    val id: String,
    val name: String,
    val method: String,
    val urlHint: String,
    val headersTemplate: String,
    val bodyTemplate: String,
    val defaultVoice: String,
    val responseFormat: String, // "audio" | "json_base64" | "json_hex" | "json_url"
    val jsonAudioField: String
)

object CustomTtsPresets {
    val all = listOf(
        CustomTtsPreset(
            id = "openai_compat",
            name = "OpenAI / 兼容接口",
            method = "POST",
            urlHint = "https://api.openai.com/v1/audio/speech",
            headersTemplate = "Authorization: Bearer YOUR_API_KEY",
            bodyTemplate = """{"model":"tts-1-hd","input":"{{text}}","voice":"{{voice}}","speed":{{speed}},"response_format":"mp3"}""",
            defaultVoice = "alloy",
            responseFormat = "audio",
            jsonAudioField = ""
        ),
        CustomTtsPreset(
            id = "gpt_sovits",
            name = "GPT-SoVITS",
            method = "POST",
            urlHint = "http://127.0.0.1:9880/tts",
            headersTemplate = "",
            bodyTemplate = """{"text":"{{text}}","text_lang":"zh","ref_audio_path":"{{voice}}","prompt_lang":"zh","speed_factor":{{speed}},"media_type":"mp3"}""",
            defaultVoice = "ref.wav",
            responseFormat = "audio",
            jsonAudioField = ""
        ),
        CustomTtsPreset(
            id = "fish_speech",
            name = "Fish-Speech",
            method = "POST",
            urlHint = "http://127.0.0.1:8080/v1/tts",
            headersTemplate = "Authorization: Bearer YOUR_KEY",
            bodyTemplate = """{"text":"{{text}}","reference_id":"{{voice}}","format":"mp3"}""",
            defaultVoice = "default",
            responseFormat = "audio",
            jsonAudioField = ""
        ),
        CustomTtsPreset(
            id = "cosyvoice",
            name = "CosyVoice / IndexTTS",
            method = "POST",
            urlHint = "http://127.0.0.1:50000/tts",
            headersTemplate = "",
            bodyTemplate = """{"text":"{{text}}","speaker":"{{voice}}","speed":{{speed}}}""",
            defaultVoice = "中文女",
            responseFormat = "audio",
            jsonAudioField = ""
        ),
        CustomTtsPreset(
            id = "minimax",
            name = "MiniMax 语音",
            method = "POST",
            urlHint = "https://api.minimax.chat/v1/t2a_v2",
            headersTemplate = "Authorization: Bearer YOUR_API_KEY",
            bodyTemplate = """{"model":"speech-02-hd","text":"{{text}}","voice_setting":{"voice_id":"{{voice}}","speed":{{speed}}},"audio_setting":{"format":"mp3"}}""",
            defaultVoice = "female-shaonv",
            responseFormat = "json_hex",
            jsonAudioField = "data.audio"
        ),
        CustomTtsPreset(
            id = "elevenlabs",
            name = "ElevenLabs",
            method = "POST",
            urlHint = "https://api.elevenlabs.io/v1/text-to-speech/{{voice}}",
            headersTemplate = "xi-api-key: YOUR_API_KEY\nAccept: audio/mpeg",
            bodyTemplate = """{"text":"{{text}}","model_id":"eleven_multilingual_v2"}""",
            defaultVoice = "21m00Tcm4TlvDq8ikWAM",
            responseFormat = "audio",
            jsonAudioField = ""
        )
    )
}

enum class SleepTimerMode(val label: String, val minutes: Int?) {
    OFF("关闭", null),
    MIN_15("15 分钟", 15),
    MIN_30("30 分钟", 30),
    MIN_60("60 分钟", 60),
    END_OF_CHAPTER("播完本章", -1)
}

enum class EdgeTtsStylePreset(
    val displayName: String,
    val description: String,
    val rateDeltaPercent: Int,
    val pitchDeltaHz: Int,
    val volumeDeltaPercent: Int,
    val azureStyle: String
) {
    DEFAULT("自然原声", "均衡清晰，适合日常长篇听书", 0, 0, 0, ""),
    GENTLE("温柔哄睡", "放缓节奏、低柔轻声，助眠治愈", -14, -6, -12, "gentle"),
    CHEERFUL("活泼甜美", "语调明快上扬，轻松甜宠日常", 8, 12, 8, "cheerful"),
    AFFECTIONATE("深情宠溺", "温暖绵长，适合纯爱细腻感情戏", -10, -4, -5, "affectionate"),
    SAD("伤感抒情", "低沉缓行，渲染虐恋与离别氛围", -18, -10, -10, "sad"),
    SERIOUS("悬疑冷峻", "压低声线、克制沉稳，悬疑推理感", -8, -14, 5, "serious"),
    EXCITED("激昂热血", "节奏提速、饱满有力，燃向打斗", 16, 10, 18, "excited"),
    NARRATION("说书播音", "稳健有力，评书旁白演播质感", 4, -3, 10, "narration-relaxed");

    companion object {
        fun fromName(name: String?): EdgeTtsStylePreset =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DEFAULT
    }
}

data class ResolvedEdgeProsody(
    val ratePercent: Int,
    val pitchHz: Int,
    val volumePercent: Int,
    val azureStyle: String,
    val styleIntensity: Float
) {
    val rateAttr: String get() = "${if (ratePercent >= 0) "+" else ""}${ratePercent}%"
    val pitchAttr: String get() = "${if (pitchHz >= 0) "+" else ""}${pitchHz}Hz"
    val volumeAttr: String get() = "${if (volumePercent >= 0) "+" else ""}${volumePercent}%"

    companion object {
        fun resolve(
            styleName: String,
            styleIntensity: Float,
            ratePercent: Int,
            pitchHz: Int,
            volumePercent: Int
        ): ResolvedEdgeProsody {
            val preset = EdgeTtsStylePreset.fromName(styleName)
            val intensity = styleIntensity.coerceIn(0.5f, 2.0f)
            val finalRate = (Math.round(preset.rateDeltaPercent * intensity) + ratePercent).coerceIn(-60, 100)
            val finalPitch = (Math.round(preset.pitchDeltaHz * intensity) + pitchHz).coerceIn(-50, 50)
            val finalVolume = (Math.round(preset.volumeDeltaPercent * intensity) + volumePercent).coerceIn(-60, 60)
            return ResolvedEdgeProsody(
                ratePercent = finalRate,
                pitchHz = finalPitch,
                volumePercent = finalVolume,
                azureStyle = preset.azureStyle,
                styleIntensity = intensity
            )
        }
    }
}

data class NeuralVoicePreset(
    val id: String,
    val name: String,
    val tomatoTag: String,
    val gender: String,
    val recommended: Boolean = false
)

object TtsVoicePresets {
    val neuralVoices = listOf(
        NeuralVoicePreset(
            id = "zh-CN-XiaoxiaoNeural",
            name = "晓晓",
            tomatoTag = "甜美清脆 · 感染力主力推荐",
            gender = "女声",
            recommended = true
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunxiNeural",
            name = "云希",
            tomatoTag = "阳光少年 · 都市玄幻适配",
            gender = "男声",
            recommended = true
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunjianNeural",
            name = "云健",
            tomatoTag = "沉稳播音 · 历史悬疑质感",
            gender = "男声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-XiaoyiNeural",
            name = "晓伊",
            tomatoTag = "柔和甜美 · 少女言情首选",
            gender = "女声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunyangNeural",
            name = "云扬",
            tomatoTag = "专业播音 · 大气旁白解说",
            gender = "男声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunxiaNeural",
            name = "云夏",
            tomatoTag = "灵动活泼 · 轻小说推荐",
            gender = "男声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-liaoning-XiaobeiNeural",
            name = "晓北",
            tomatoTag = "东北腔调 · 幽默爽文特色",
            gender = "女声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-shaanxi-XiaoniNeural",
            name = "晓妮",
            tomatoTag = "陕西风味 · 接地气评书感",
            gender = "女声"
        ),
        NeuralVoicePreset(
            id = "zh-TW-HsiaoChenNeural",
            name = "晓臻",
            tomatoTag = "温柔台湾腔 · 治愈舒缓",
            gender = "女声"
        ),
        NeuralVoicePreset(
            id = "zh-TW-HsiaoYuNeural",
            name = "晓雨",
            tomatoTag = "清甜台湾腔 · 软萌日常风",
            gender = "女声"
        ),
        NeuralVoicePreset(
            id = "zh-HK-HiuGaaiNeural",
            name = "晓佳",
            tomatoTag = "自然粤语 · 港风剧场感",
            gender = "女声"
        )
    )
}

@Entity(tableName = "book_groups")
data class BookGroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "books",
    indices = [Index(value = ["groupId"])]
)
data class BookEntity(
    @PrimaryKey val id: String,
    val title: String,
    val author: String = "佚名",
    val coverUrl: String? = null,
    val coverColorSeed: Int = 0,
    val description: String = "",
    val sourceType: String = BookSourceType.LOCAL_TXT.name,
    val sourceId: String? = null,
    val remoteBookUrl: String? = null,
    val totalWordCount: Long = 0L,
    val totalChapters: Int = 0,
    val currentChapterIndex: Int = 0,
    val currentParagraphIndex: Int = 0,
    val currentPageIndex: Int = 0,
    val scrollOffset: Int = 0,
    val lastReadTime: Long = System.currentTimeMillis(),
    val addedTime: Long = System.currentTimeMillis(),
    val aiTagsJson: String = "[]",
    val aiReviewSummary: String = "",
    val aiWarningNotes: String = "",
    val aiRating: Float = 0f,
    val aiUpdatedAt: Long = 0L,
    val category: String = "未分类",
    val audioChaptersCount: Int = 0,
    val groupId: String? = null
) {
    val isLocal: Boolean
        get() = sourceType == BookSourceType.LOCAL_TXT.name || sourceType == BookSourceType.LOCAL_EPUB.name

    val progressPercent: Int
        get() = if (totalChapters <= 1) {
            if (currentParagraphIndex > 0) 100 else 0
        } else {
            (((currentChapterIndex + 1).toFloat() / totalChapters.toFloat()) * 100f)
                .toInt()
                .coerceIn(0, 100)
        }
}

data class CloudTtsModelOption(
    val id: String,
    val label: String,
    val shortBadge: String,
    val defaultVoiceLabel: String,
    val subtitle: String,
    val speedHighlight: String,
    val recommended: Boolean = false
)

object CloudTtsModels {
    const val QWEN3_TTS = "qwen3_tts"
    const val COSYVOICE2 = "cosyvoice2"

    val all: List<CloudTtsModelOption> = listOf(
        CloudTtsModelOption(
            id = QWEN3_TTS,
            label = "Qwen3-TTS 1.7B",
            shortBadge = "Qwen3 1.7B",
            defaultVoiceLabel = "甜美桃子 2.0 (Qwen3-TTS 1.7B)",
            subtitle = "甜美桃子 2.0 克隆音色 · 标准 T4 秒抢必有货 · 44s 极速冷启",
            speedHighlight = "Batch=16 · 5x 速 · 0.26 CU/h",
            recommended = true
        ),
        CloudTtsModelOption(
            id = COSYVOICE2,
            label = "CosyVoice2-0.5B",
            shortBadge = "CosyVoice2",
            defaultVoiceLabel = "甜美少女音 (CosyVoice2)",
            subtitle = "经典甜美少女音 · 支持 T4/L4 四档动态调度",
            speedHighlight = "vLLM 0.56 CU/h · 兼容多档",
            recommended = false
        )
    )

    fun optionFor(id: String?): CloudTtsModelOption {
        val norm = normalizeModelId(id)
        return all.firstOrNull { it.id == norm } ?: all.first()
    }

    fun normalizeModelId(raw: String?, engineHint: String? = null, voiceLabel: String? = null): String {
        val m = raw.orEmpty().trim().lowercase()
        val e = engineHint.orEmpty().trim().lowercase()
        val v = voiceLabel.orEmpty().trim().lowercase()
        return when {
            m == QWEN3_TTS || m.contains("qwen3") || e == "qwen3_t4" || v.contains("qwen3") || v.contains("桃子") -> QWEN3_TTS
            m == COSYVOICE2 || m.contains("cosy") || v.contains("cosy") ||
                e in setOf("t4_1x", "t4_2x", "t4_vllm", "l4_4x", "fast_1x", "fast_2x", "vllm", "l4") -> COSYVOICE2
            else -> COSYVOICE2
        }
    }

    fun isQwen3(ttsModel: String?, ttsModelLabel: String? = null, voiceLabel: String? = null): Boolean {
        val m = ttsModel.orEmpty().lowercase()
        val l = ttsModelLabel.orEmpty().lowercase()
        val v = voiceLabel.orEmpty().lowercase()
        return m.contains("qwen3") || l.contains("qwen3") || v.contains("qwen3") || v.contains("桃子")
    }

    fun shortBadge(ttsModel: String?, ttsModelLabel: String? = null, voiceLabel: String? = null): String {
        return when {
            isQwen3(ttsModel, ttsModelLabel, voiceLabel) -> "Qwen3 1.7B"
            !ttsModelLabel.isNullOrBlank() && !ttsModelLabel.contains("cosy", ignoreCase = true) -> ttsModelLabel.take(14)
            else -> "CosyVoice2"
        }
    }

    fun fullLabel(ttsModel: String?, ttsModelLabel: String? = null, voiceLabel: String? = null): String {
        return when {
            isQwen3(ttsModel, ttsModelLabel, voiceLabel) -> "Qwen3-TTS 1.7B"
            !ttsModelLabel.isNullOrBlank() -> ttsModelLabel
            else -> "CosyVoice2-0.5B"
        }
    }
}

@Entity(
    tableName = "chapters",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("bookId"), Index(value = ["bookId", "chapterIndex"], unique = true)]
)
data class ChapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val chapterIndex: Int,
    val title: String,
    val remoteUrl: String? = null,
    val content: String? = null,
    val wordCount: Int = 0,
    val isCached: Boolean = false,
    val hasCloudAudio: Boolean = false,
    val audioDurationMs: Long = 0L,
    val audioVoiceLabel: String? = null,
    val audioTtsModel: String? = null,
    val audioTtsModelLabel: String? = null,
    val audioLocalPath: String? = null,
    val audioAlignmentJson: String? = null,
    val audioAlignmentMode: String? = null,
    val lastAudioPositionMs: Long = 0L,
    val lastAudioParagraphIndex: Int = 0,
    val lastAudioUpdatedAt: Long = 0L,
    val lastAudioSourceIdentity: String? = null
)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("bookId")]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val paragraphIndex: Int,
    val excerpt: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "reading_stats")
data class ReadingStatsEntity(
    @PrimaryKey val dateKey: String,
    val readingSeconds: Long = 0L,
    val listeningSeconds: Long = 0L
)

data class TotalStatsSummary(
    val totalReadingSeconds: Long = 0L,
    val totalListeningSeconds: Long = 0L
)

enum class ActivitySessionType(val label: String) {
    READING("看书"),
    LISTENING("听书")
}

@Entity(
    tableName = "reading_activity_sessions",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("bookId"), Index(value = ["bookId", "startedAt"])]
)
data class ReadingActivitySessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val sessionType: String = ActivitySessionType.READING.name,
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val startPage: Int = 0,
    val endPage: Int = 0,
    val paragraphIndex: Int = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val endedAt: Long = System.currentTimeMillis(),
    val durationSeconds: Long = 0L,
    val exitedBook: Boolean = false
)

@Entity(
    tableName = "offline_audio_packages",
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "chapterIndex"]),
        Index(value = ["bookId", "rawContentHash", "spokenContentHash"])
    ]
)
data class OfflineAudioPackageEntity(
    @PrimaryKey val packageKey: String,
    val bookId: String,
    val chapterIndex: Int,
    val chapterId: Long = 0L,
    val chapterTitle: String = "",
    val rawContentHash: String,
    val spokenContentHash: String,
    val engineType: String,
    val voiceId: String,
    val speechRate: Float,
    val speechPitch: Int,
    val prosodySignature: String = "",
    val multiVoiceSignature: String = "",
    val plannerVersion: String,
    val manifestPath: String,
    val directoryPath: String,
    val totalBytes: Long = 0L,
    val chunkCount: Int = 0,
    val status: String = "READY", // READY | STALE | PARTIAL | FAILED
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "offline_download_tasks",
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "chapterIndex"]),
        Index(value = ["status"])
    ]
)
data class OfflineDownloadTaskEntity(
    @PrimaryKey val taskId: String,
    val bookId: String,
    val chapterIndex: Int,
    val chapterId: Long = 0L,
    val chapterTitle: String = "",
    val scopeType: String = "CHAPTER", // CHAPTER | NEXT_N | RANGE | FULL_BOOK
    val status: String = "QUEUED", // QUEUED | RUNNING | PAUSED | COMPLETED | FAILED | CANCELLED
    val wifiOnly: Boolean = true,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val errorMessage: String? = null,
    val retryCount: Int = 0,
    val configSignature: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "book_voice_roles",
    primaryKeys = ["bookId", "roleId"],
    indices = [Index(value = ["bookId"])]
)
data class BookVoiceRoleEntity(
    val roleId: String,
    val bookId: String,
    val canonicalName: String,
    val aliasesJson: String = "[]",
    val voiceId: String,
    val speechRateDelta: Int = 0,
    val pitchDelta: Int = 0,
    val isNarrator: Boolean = false,
    val isUnknownDialogue: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "chapter_multi_voice_cache",
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "chapterHash"])
    ]
)
data class ChapterMultiVoiceCacheEntity(
    @PrimaryKey val cacheKey: String,
    val bookId: String,
    val chapterHash: String,
    val configSignature: String,
    val assignmentsJson: String = "{}",
    val manualOverridesJson: String = "{}",
    val updatedAt: Long = System.currentTimeMillis()
)
