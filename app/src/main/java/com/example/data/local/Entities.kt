package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class BookSourceType(val label: String) {
    LOCAL_TXT("本地 TXT"),
    LOCAL_EPUB("本地 EPUB"),
    REMOTE_LOCAL("服务端本地"),
    REMOTE_SOURCE("在线书源")
}

enum class ReaderThemeMode(
    val displayName: String,
    val bgHex: Long,
    val textHex: Long,
    val secondaryTextHex: Long,
    val isDark: Boolean
) {
    PURE_WHITE("纯白", 0xFFFFFFFF, 0xFF1F2329, 0xFF6B7280, false),
    WARM_CREAM("暖米黄", 0xFFF7F1E3, 0xFF2E261E, 0xFF7B6D5D, false),
    PARCHMENT("羊皮纸", 0xFFEFE4CE, 0xFF33291E, 0xFF7C6B57, false),
    EYE_GREEN("豆沙绿", 0xFFCCE8CF, 0xFF1E3322, 0xFF4F6B54, false),
    AMOLED_BLACK("AMOLED 纯黑", 0xFF000000, 0xFFC9CDD4, 0xFF787F8A, true)
}

enum class PageTurnMode(val label: String) {
    VERTICAL_SCROLL("上下滚动"),
    HORIZONTAL_SLIDE("左右平移")
}

enum class TtsEngineType(val displayName: String, val subtitle: String) {
    SYSTEM_TTS("Android 系统 TTS", "开箱即用 · 兼容系统与 TTS Server"),
    EDGE_TTS_PROXY("Edge-TTS 代理接口", "兼容 OpenAI /v1/audio/speech · 微软晓晓主力"),
    AZURE_SPEECH("Azure Speech API", "微软官方 Neural 语音合成")
}

enum class SleepTimerMode(val label: String, val minutes: Int?) {
    OFF("关闭", null),
    MIN_15("15 分钟", 15),
    MIN_30("30 分钟", 30),
    MIN_60("60 分钟", 60),
    END_OF_CHAPTER("播完本章", -1)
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
            id = "zh-CN-XiaoyiNeural",
            name = "晓伊",
            tomatoTag = "柔和甜美 · 少女言情首选",
            gender = "女声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunxiNeural",
            name = "云希",
            tomatoTag = "阳光少年 · 都市玄幻适配",
            gender = "男声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunjianNeural",
            name = "云健",
            tomatoTag = "沉稳播音 · 历史悬疑质感",
            gender = "男声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-YunxiaNeural",
            name = "云夏",
            tomatoTag = "灵动活泼 · 轻小说推荐",
            gender = "男声"
        ),
        NeuralVoicePreset(
            id = "zh-CN-XiaoshuangNeural",
            name = "晓双",
            tomatoTag = "软萌清新 · 治愈日常风",
            gender = "女声"
        )
    )
}

@Entity(tableName = "books")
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
    val scrollOffset: Int = 0,
    val lastReadTime: Long = System.currentTimeMillis(),
    val addedTime: Long = System.currentTimeMillis(),
    val aiTagsJson: String = "[]",
    val aiReviewSummary: String = "",
    val aiWarningNotes: String = "",
    val aiRating: Float = 0f,
    val aiUpdatedAt: Long = 0L,
    val category: String = "未分类"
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
    val isCached: Boolean = false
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

@Entity(tableName = "book_sources")
data class BookSourceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val groupName: String = "默认分组",
    val baseUrl: String,
    val enabled: Boolean = true,
    val searchUrl: String = "",
    val searchListRule: String = "",
    val searchTitleRule: String = "",
    val searchAuthorRule: String = "",
    val searchBookUrlRule: String = "",
    val searchCoverRule: String = "",
    val searchIntroRule: String = "",
    val searchWordCountRule: String = "",
    val tocListRule: String = "",
    val tocTitleRule: String = "",
    val tocUrlRule: String = "",
    val contentRule: String = "",
    val headersJson: String = "{}",
    val weight: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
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
