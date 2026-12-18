package com.example.audio

import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType

data class SystemVoiceInfo(
    val name: String,
    val locale: String,
    val displayName: String
)

data class AudioPlaybackState(
    val isActive: Boolean = false,
    val bookId: String = "",
    val bookTitle: String = "",
    val bookAuthor: String = "",
    val coverUrl: String? = null,
    val coverColorSeed: Int = 0,
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val totalChapters: Int = 0,
    val paragraphs: List<String> = emptyList(),
    val currentParagraphIndex: Int = 0,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val engineType: TtsEngineType = TtsEngineType.SYSTEM_TTS,
    val voiceId: String = "zh-CN-XiaoxiaoNeural",
    val voiceDisplayName: String = "系统默认语音",
    val speechRate: Float = 1.0f,
    val sleepTimerMode: SleepTimerMode = SleepTimerMode.OFF,
    val sleepRemainingSeconds: Int = 0,
    val errorMessage: String? = null,
    val availableSystemVoices: List<SystemVoiceInfo> = emptyList()
)
