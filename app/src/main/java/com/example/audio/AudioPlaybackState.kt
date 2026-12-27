package com.example.audio

import com.example.data.local.EdgeTtsStylePreset
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType

enum class AudioPlaybackMode {
    CHAPTER_AUDIO,
    TTS_STREAM
}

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
    val activeHighlightStart: Int = 0,
    val activeHighlightEnd: Int = 0,
    val playbackMode: AudioPlaybackMode = AudioPlaybackMode.TTS_STREAM,
    val isCraftChapterAudio: Boolean = false,
    val isExactTimelineAligned: Boolean = false,
    val audioPositionMs: Long = 0L,
    val audioDurationMs: Long = 0L,
    val activeSourceBadge: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val engineType: TtsEngineType = TtsEngineType.LOCAL_NEURAL_TTS,
    val localNeuralModelId: String = "vits-icefall-zh-aishell3",
    val voiceId: String = "local_sid_10",
    val voiceDisplayName: String = "内置神经语音 · 旁白男声",
    val speechRate: Float = 1.0f,
    val edgeTtsStyle: String = EdgeTtsStylePreset.DEFAULT.name,
    val edgeTtsStyleIntensity: Float = 1.0f,
    val edgeTtsRatePercent: Int = 0,
    val edgeTtsPitchHz: Int = 0,
    val edgeTtsVolumePercent: Int = 0,
    val multiVoiceActive: Boolean = false,
    val activeSpeakerName: String? = null,
    val sleepTimerMode: SleepTimerMode = SleepTimerMode.OFF,
    val sleepRemainingSeconds: Int = 0,
    val errorMessage: String? = null,
    val availableSystemVoices: List<SystemVoiceInfo> = emptyList(),
    val availableEngines: List<TtsEngineType> = listOf(
        TtsEngineType.LOCAL_NEURAL_TTS,
        TtsEngineType.EDGE_TTS_PROXY,
        TtsEngineType.SYSTEM_TTS
    ),
    val filteredParagraphIndices: Set<Int> = emptySet(),
    val cleanupActive: Boolean = false,
    val cleanupFilteredCount: Int = 0,
    val pronunciationActive: Boolean = false,
    val pronunciationHitCount: Int = 0,
    val segmentationActive: Boolean = false,
    val segmentationSegmentCount: Int = 0,
    val cloudAudioCleanupNotice: String? = null
)
