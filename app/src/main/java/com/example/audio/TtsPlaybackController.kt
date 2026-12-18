package com.example.audio

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.data.local.AppPreferences
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import com.example.data.parser.TextSegmenter
import com.example.data.repository.BookRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TtsPlaybackController(
    private val context: Context,
    private val repository: BookRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val engineManager = TtsEngineManager(context)

    private val _state = MutableStateFlow(AudioPlaybackState())
    val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    private var sleepTimerJob: Job? = null
    private var listeningTrackerJob: Job? = null

    init {
        engineManager.initialize { voices ->
            _state.update { it.copy(availableSystemVoices = voices) }
        }
        scope.launch {
            repository.preferences.preferencesFlow.collect { prefs ->
                _state.update { current ->
                    current.copy(
                        engineType = prefs.ttsEngineType,
                        voiceId = prefs.neuralVoiceId,
                        speechRate = prefs.ttsSpeechRate,
                        voiceDisplayName = resolveVoiceDisplayName(prefs, current.availableSystemVoices)
                    )
                }
                engineManager.updateSpeechRate(prefs.ttsSpeechRate)
            }
        }
    }

    private fun resolveVoiceDisplayName(
        prefs: AppPreferences,
        systemVoices: List<SystemVoiceInfo>
    ): String {
        return when (prefs.ttsEngineType) {
            TtsEngineType.SYSTEM_TTS -> {
                systemVoices.firstOrNull { it.name == prefs.systemVoiceName }?.displayName
                    ?: "系统默认语音"
            }
            TtsEngineType.EDGE_TTS_PROXY, TtsEngineType.AZURE_SPEECH -> {
                TtsVoicePresets.neuralVoices.firstOrNull { it.id == prefs.neuralVoiceId }
                    ?.let { "${it.name} · ${it.tomatoTag.substringBefore(" ·")}" }
                    ?: prefs.neuralVoiceId
            }
        }
    }

    fun startBookPlayback(
        bookId: String,
        chapterIndex: Int? = null,
        paragraphIndex: Int? = null
    ) {
        scope.launch {
            val book = repository.getBookById(bookId) ?: return@launch
            val targetChapter = (chapterIndex ?: book.currentChapterIndex).coerceAtLeast(0)
            val targetParagraph = (paragraphIndex ?: book.currentParagraphIndex).coerceAtLeast(0)

            _state.update {
                it.copy(
                    isActive = true,
                    bookId = book.id,
                    bookTitle = book.title,
                    bookAuthor = book.author,
                    coverUrl = book.coverUrl,
                    coverColorSeed = book.coverColorSeed,
                    totalChapters = book.totalChapters,
                    isBuffering = true,
                    errorMessage = null
                )
            }

            loadAndPlayChapter(book.id, targetChapter, targetParagraph, autoStart = true)
        }
    }

    private suspend fun loadAndPlayChapter(
        bookId: String,
        chapterIndex: Int,
        startParagraph: Int,
        autoStart: Boolean
    ) {
        val result = repository.loadChapterContent(bookId, chapterIndex)
        result.onSuccess { chapter ->
            val paragraphs = TextSegmenter.splitParagraphs(chapter.content)
            val safePara = startParagraph.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
            val book = repository.getBookById(bookId)

            _state.update {
                it.copy(
                    isActive = true,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapter.title,
                    totalChapters = book?.totalChapters ?: it.totalChapters,
                    paragraphs = paragraphs,
                    currentParagraphIndex = safePara,
                    isBuffering = false,
                    errorMessage = null
                )
            }

            if (autoStart) {
                playCurrentParagraph()
            }
        }.onFailure { err ->
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = err.message ?: "章节加载失败"
                )
            }
        }
    }

    fun togglePlayPause() {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        if (s.isPlaying) {
            pause()
        } else {
            playCurrentParagraph()
        }
    }

    fun resume() {
        if (_state.value.isActive && !_state.value.isPlaying) {
            playCurrentParagraph()
        }
    }

    fun pause() {
        engineManager.stopCurrent()
        stopListeningTracker()
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
    }

    fun stopAndDismiss() {
        pause()
        cancelSleepTimer()
        _state.update {
            it.copy(
                isActive = false,
                isPlaying = false,
                isBuffering = false,
                errorMessage = null
            )
        }
        runCatching {
            context.stopService(Intent(context, TtsPlaybackService::class.java))
        }
    }

    fun jumpToParagraph(index: Int) {
        val s = _state.value
        if (!s.isActive || s.paragraphs.isEmpty()) return
        val safe = index.coerceIn(0, s.paragraphs.lastIndex)
        _state.update { it.copy(currentParagraphIndex = safe, errorMessage = null) }
        playCurrentParagraph()
    }

    fun stepParagraph(delta: Int) {
        val s = _state.value
        if (!s.isActive || s.paragraphs.isEmpty()) return
        val target = s.currentParagraphIndex + delta
        when {
            target < 0 -> previousChapter()
            target >= s.paragraphs.size -> nextChapter()
            else -> jumpToParagraph(target)
        }
    }

    fun nextChapter() {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        val next = s.chapterIndex + 1
        if (s.totalChapters > 0 && next >= s.totalChapters) {
            pause()
            _state.update { it.copy(errorMessage = "已是最后一章") }
            return
        }
        scope.launch {
            engineManager.stopCurrent()
            _state.update { it.copy(isBuffering = true, errorMessage = null) }
            loadAndPlayChapter(s.bookId, next, 0, autoStart = true)
        }
    }

    fun previousChapter() {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        val prev = (s.chapterIndex - 1).coerceAtLeast(0)
        scope.launch {
            engineManager.stopCurrent()
            _state.update { it.copy(isBuffering = true, errorMessage = null) }
            loadAndPlayChapter(s.bookId, prev, 0, autoStart = true)
        }
    }

    fun setSleepTimer(mode: SleepTimerMode) {
        cancelSleepTimer()
        _state.update {
            it.copy(
                sleepTimerMode = mode,
                sleepRemainingSeconds = (mode.minutes?.takeIf { m -> m > 0 } ?: 0) * 60
            )
        }
        val mins = mode.minutes
        if (mins != null && mins > 0) {
            sleepTimerJob = scope.launch {
                var remaining = mins * 60
                while (remaining > 0 && isActive) {
                    delay(1000L)
                    remaining--
                    _state.update { it.copy(sleepRemainingSeconds = remaining) }
                }
                if (remaining <= 0) {
                    pause()
                    _state.update {
                        it.copy(
                            sleepTimerMode = SleepTimerMode.OFF,
                            sleepRemainingSeconds = 0
                        )
                    }
                }
            }
        }
    }

    private fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }

    fun switchEngineAndReplay(engineType: TtsEngineType, neuralVoiceId: String? = null, systemVoice: String? = null) {
        scope.launch {
            repository.preferences.updateTtsSettings(
                engineType = engineType,
                neuralVoiceId = neuralVoiceId,
                systemVoiceName = systemVoice
            )
            if (_state.value.isPlaying) {
                playCurrentParagraph()
            }
        }
    }

    fun updateSpeechRate(rate: Float) {
        val rounded = (Math.round(rate * 10f) / 10f).coerceIn(0.5f, 3.0f)
        scope.launch {
            repository.preferences.updateTtsSettings(speechRate = rounded)
        }
    }

    private fun playCurrentParagraph() {
        val s = _state.value
        if (s.paragraphs.isEmpty()) return
        val idx = s.currentParagraphIndex.coerceIn(0, s.paragraphs.lastIndex)
        val text = s.paragraphs[idx]
        val lookahead = s.paragraphs.drop(idx + 1).take(3)

        ensurePlaybackServiceStarted()
        _state.update { it.copy(isPlaying = true, errorMessage = null) }
        startListeningTracker()

        scope.launch {
            repository.saveProgress(s.bookId, s.chapterIndex, idx, 0)
            val prefs = repository.preferences.preferencesFlow.first()
            engineManager.speakParagraph(
                text = text,
                lookaheadParagraphs = lookahead,
                prefs = prefs,
                onBufferingChanged = { buffering ->
                    _state.update { it.copy(isBuffering = buffering) }
                },
                onDone = {
                    handleParagraphCompleted()
                },
                onError = { msg ->
                    stopListeningTracker()
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            errorMessage = msg
                        )
                    }
                }
            )
        }
    }

    private fun handleParagraphCompleted() {
        val s = _state.value
        if (!s.isPlaying) return
        val nextIdx = s.currentParagraphIndex + 1
        if (nextIdx < s.paragraphs.size) {
            _state.update { it.copy(currentParagraphIndex = nextIdx) }
            playCurrentParagraph()
        } else {
            // End of chapter reached
            if (s.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
                pause()
                _state.update { it.copy(sleepTimerMode = SleepTimerMode.OFF) }
            } else {
                nextChapter()
            }
        }
    }

    private fun startListeningTracker() {
        if (listeningTrackerJob?.isActive == true) return
        listeningTrackerJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(15_000L)
                if (_state.value.isPlaying) {
                    repository.recordDurationSeconds(listeningDelta = 15L)
                }
            }
        }
    }

    private fun stopListeningTracker() {
        listeningTrackerJob?.cancel()
        listeningTrackerJob = null
    }

    private fun ensurePlaybackServiceStarted() {
        runCatching {
            val intent = Intent(context, TtsPlaybackService::class.java).apply {
                action = TtsPlaybackService.ACTION_START_PLAYBACK
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
