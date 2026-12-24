package com.example.audio

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.data.local.ActivitySessionType
import com.example.data.local.AppPreferences
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import com.example.data.parser.TextSegmenter
import com.example.data.repository.BookRepository
import com.example.data.repository.ResolvedChapterAudio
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

enum class ChapterCraftAudioState {
    READY_LOCAL,
    CLOUD_ONLY,
    NOT_CRAFTED
}

data class ChapterCraftInfo(
    val state: ChapterCraftAudioState = ChapterCraftAudioState.NOT_CRAFTED,
    val voiceLabel: String = "喵音精制 · CosyVoice 2",
    val isCloudApproved: Boolean = false,
    val isLocalOnlyBook: Boolean = false
)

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

    private var currentTimeline: ChapterAudioTimeline? = null
    private var activeResolvedAudio: ResolvedChapterAudio? = null
    private var lastSavedParagraph: Int = -1
    private var lastProgressSaveAt: Long = 0L

    private var activeListeningSessionId: Long = 0L
    private var activeListeningBookId: String = ""
    private var activeListeningChapterIdx: Int = -1
    private var activeListeningElapsedSec: Long = 0L
    private var activeListeningLastTickMs: Long = 0L

    init {
        engineManager.initialize { voices ->
            _state.update { it.copy(availableSystemVoices = voices) }
        }
        scope.launch {
            repository.preferences.preferencesFlow.collect { prefs ->
                val availableEngines = buildList {
                    add(TtsEngineType.SYSTEM_TTS)
                    if (prefs.edgeProxyUrl.isNotBlank()) add(TtsEngineType.EDGE_TTS_PROXY)
                    if (prefs.azureApiKey.isNotBlank()) add(TtsEngineType.AZURE_SPEECH)
                    if (prefs.customTtsUrl.isNotBlank()) add(TtsEngineType.CUSTOM_HTTP)
                }
                _state.update { current ->
                    current.copy(
                        engineType = prefs.ttsEngineType,
                        voiceId = if (prefs.ttsEngineType == TtsEngineType.CUSTOM_HTTP) prefs.customTtsVoice else prefs.neuralVoiceId,
                        speechRate = prefs.ttsSpeechRate,
                        voiceDisplayName = resolveVoiceDisplayName(prefs, current.availableSystemVoices),
                        availableEngines = availableEngines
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
            TtsEngineType.CUSTOM_HTTP -> {
                val name = prefs.customTtsName.ifBlank { "自定义接口" }
                val voice = prefs.customTtsVoice.ifBlank { "默认音色" }
                "$name · $voice"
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
        currentTimeline = null
        activeResolvedAudio = null
        lastSavedParagraph = -1

        val result = repository.loadChapterContent(bookId, chapterIndex)
        result.onSuccess { chapter ->
            val paragraphs = TextSegmenter.splitParagraphs(chapter.content)
            val safePara = startParagraph.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
            val book = repository.getBookById(bookId)
            val totalChapters = book?.totalChapters ?: _state.value.totalChapters
            val prefs = repository.preferences.preferencesFlow.first()

            _state.update {
                it.copy(
                    isActive = true,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapter.title,
                    totalChapters = totalChapters,
                    paragraphs = paragraphs,
                    currentParagraphIndex = safePara,
                    activeHighlightStart = 0,
                    activeHighlightEnd = paragraphs.getOrNull(safePara)?.length ?: 0,
                    audioPositionMs = 0L,
                    audioDurationMs = 0L,
                    playbackMode = AudioPlaybackMode.TTS_STREAM,
                    isExactTimelineAligned = false,
                    activeSourceBadge = "",
                    isBuffering = prefs.preferCloudChapterAudio && prefs.isCloudApproved,
                    errorMessage = null
                )
            }

            // Tier 1: Cloud/AI Pre-rendered Chapter Audio with Zero-Drift Timeline
            val resolvedAudio = if (prefs.preferCloudChapterAudio) {
                repository.resolveChapterAudio(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    forceCheckRemote = chapter.hasCloudAudio || (book?.audioChaptersCount ?: 0) > 0
                )
            } else {
                null
            }

            if (resolvedAudio != null && autoStart) {
                startChapterAudioPlayback(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapter.title,
                    totalChapters = totalChapters,
                    paragraphs = paragraphs,
                    startParagraph = safePara,
                    resolvedAudio = resolvedAudio,
                    prefs = prefs
                )
            } else {
                _state.update { it.copy(isBuffering = false) }
                if (autoStart) {
                    playCurrentParagraph()
                }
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

    private fun startChapterAudioPlayback(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        totalChapters: Int,
        paragraphs: List<String>,
        startParagraph: Int,
        resolvedAudio: ResolvedChapterAudio,
        prefs: AppPreferences
    ) {
        activeResolvedAudio = resolvedAudio
        val initialTimeline = ChapterTimelineAligner.buildTimeline(
            chapterTitle = chapterTitle,
            paragraphs = paragraphs,
            cues = resolvedAudio.cues,
            durationMs = resolvedAudio.durationMs
        )
        currentTimeline = initialTimeline

        val startMs = if (startParagraph > 0) initialTimeline.startMsForParagraph(startParagraph) else 0L
        val initSeg = initialTimeline.findSegmentAt(startMs)
        val alignBadge = if (initialTimeline.isExactAligned) "精准时间轴" else "智能语速对齐"
        val badge = "${resolvedAudio.voiceLabel.ifBlank { "云端音轨" }} · $alignBadge"

        ensurePlaybackServiceStarted()
        startListeningTracker()

        _state.update {
            it.copy(
                playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                isExactTimelineAligned = initialTimeline.isExactAligned,
                audioPositionMs = startMs,
                audioDurationMs = initialTimeline.totalDurationMs,
                activeSourceBadge = badge,
                currentParagraphIndex = initSeg?.paragraphIndex ?: startParagraph,
                activeHighlightStart = initSeg?.charStartInParagraph ?: 0,
                activeHighlightEnd = initSeg?.charEndInParagraph ?: (paragraphs.getOrNull(startParagraph)?.length ?: 0),
                isPlaying = true,
                isBuffering = false,
                errorMessage = null
            )
        }

        // Silently prefetch next N chapters' cloud audio in background
        repository.prefetchUpcomingChapterAudio(bookId, chapterIndex, totalChapters)

        engineManager.playChapterAudio(
            audioFile = resolvedAudio.audioFile,
            startMs = startMs,
            speechRate = prefs.ttsSpeechRate,
            onDurationReady = { realDurationMs ->
                val active = activeResolvedAudio
                val s = _state.value
                if (active != null && realDurationMs > 500L) {
                    val rebuilt = ChapterTimelineAligner.buildTimeline(
                        chapterTitle = s.chapterTitle,
                        paragraphs = s.paragraphs,
                        cues = active.cues,
                        durationMs = realDurationMs
                    )
                    currentTimeline = rebuilt
                    _state.update { it.copy(audioDurationMs = realDurationMs) }
                }
            },
            onPositionTick = { posMs, durMs ->
                handleChapterAudioTick(posMs, durMs)
            },
            onDone = {
                handleChapterAudioCompleted()
            },
            onError = { errMsg ->
                // Seamless fallback from broken chapter audio to Tier 2/3 TTS!
                activeResolvedAudio = null
                currentTimeline = null
                _state.update {
                    it.copy(
                        playbackMode = AudioPlaybackMode.TTS_STREAM,
                        isExactTimelineAligned = false,
                        activeSourceBadge = "云端音轨异常 · 已切实时朗读",
                        errorMessage = null
                    )
                }
                if (prefs.autoFallbackToSystemTts) {
                    playCurrentParagraph()
                } else {
                    stopListeningTracker()
                    _state.update { it.copy(isPlaying = false, isBuffering = false, errorMessage = errMsg) }
                }
            }
        )
    }

    private fun handleChapterAudioTick(posMs: Long, durMs: Long) {
        val timeline = currentTimeline ?: return
        val seg = timeline.findSegmentAt(posMs)
        val s = _state.value
        val effectiveDur = if (durMs > 0L) durMs else timeline.totalDurationMs
        val newPara = seg?.paragraphIndex?.coerceIn(0, (s.paragraphs.size - 1).coerceAtLeast(0)) ?: s.currentParagraphIndex
        val hStart = seg?.charStartInParagraph ?: 0
        val hEnd = seg?.charEndInParagraph ?: (s.paragraphs.getOrNull(newPara)?.length ?: 0)

        _state.update {
            it.copy(
                audioPositionMs = posMs,
                audioDurationMs = effectiveDur,
                currentParagraphIndex = newPara,
                activeHighlightStart = hStart,
                activeHighlightEnd = hEnd
            )
        }

        val now = System.currentTimeMillis()
        if (newPara != lastSavedParagraph && (now - lastProgressSaveAt >= 3000L || lastSavedParagraph < 0)) {
            lastSavedParagraph = newPara
            lastProgressSaveAt = now
            scope.launch {
                repository.saveProgress(s.bookId, s.chapterIndex, newPara, posMs.toInt())
            }
        }
    }

    private fun handleChapterAudioCompleted() {
        val s = _state.value
        if (!s.isPlaying) return
        if (s.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
            pause()
            _state.update { it.copy(sleepTimerMode = SleepTimerMode.OFF) }
        } else {
            nextChapter()
        }
    }

    fun togglePlayPause() {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        if (s.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    fun resume() {
        val s = _state.value
        if (!s.isActive || s.isPlaying) return
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive) {
            ensurePlaybackServiceStarted()
            startListeningTracker()
            engineManager.resumeChapterAudio(s.speechRate)
            _state.update { it.copy(isPlaying = true, errorMessage = null) }
        } else {
            playCurrentParagraph()
        }
    }

    fun pause() {
        val s = _state.value
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive) {
            engineManager.pauseChapterAudio()
        } else {
            engineManager.stopCurrent()
        }
        stopListeningTracker(exitedBook = false)
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
    }

    fun stopAndDismiss() {
        engineManager.stopCurrent()
        stopListeningTracker(exitedBook = true)
        cancelSleepTimer()
        currentTimeline = null
        activeResolvedAudio = null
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

        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive) {
            val timeline = currentTimeline
            if (timeline != null) {
                val targetMs = timeline.startMsForParagraph(safe)
                val seg = timeline.findSegmentAt(targetMs)
                _state.update {
                    it.copy(
                        currentParagraphIndex = safe,
                        audioPositionMs = targetMs,
                        activeHighlightStart = seg?.charStartInParagraph ?: 0,
                        activeHighlightEnd = seg?.charEndInParagraph ?: s.paragraphs[safe].length,
                        errorMessage = null
                    )
                }
                engineManager.seekChapterAudio(targetMs)
                if (!s.isPlaying) resume()
                return
            }
        }

        _state.update {
            it.copy(
                currentParagraphIndex = safe,
                activeHighlightStart = 0,
                activeHighlightEnd = s.paragraphs[safe].length,
                errorMessage = null
            )
        }
        playCurrentParagraph()
    }

    fun seekAudioPosition(positionMs: Long) {
        val s = _state.value
        if (!s.isActive || s.playbackMode != AudioPlaybackMode.CHAPTER_AUDIO) return
        val timeline = currentTimeline ?: return
        val clamped = positionMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(1L))
        val seg = timeline.findSegmentAt(clamped)
        val paraIdx = seg?.paragraphIndex?.coerceIn(0, (s.paragraphs.size - 1).coerceAtLeast(0)) ?: s.currentParagraphIndex
        _state.update {
            it.copy(
                audioPositionMs = clamped,
                currentParagraphIndex = paraIdx,
                activeHighlightStart = seg?.charStartInParagraph ?: 0,
                activeHighlightEnd = seg?.charEndInParagraph ?: (s.paragraphs.getOrNull(paraIdx)?.length ?: 0),
                errorMessage = null
            )
        }
        engineManager.seekChapterAudio(clamped)
    }

    fun stepAudioSeconds(deltaSec: Int) {
        val s = _state.value
        if (!s.isActive) return
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && currentTimeline != null) {
            val target = s.audioPositionMs + deltaSec * 1000L
            val dur = s.audioDurationMs.coerceAtLeast(currentTimeline?.totalDurationMs ?: 0L)
            when {
                target < -500L -> previousChapter()
                dur > 0L && target >= dur -> nextChapter()
                else -> seekAudioPosition(target.coerceAtLeast(0L))
            }
        } else {
            stepParagraph(if (deltaSec >= 0) 1 else -1)
        }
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

    fun jumpToChapter(chapterIndex: Int) {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        val safeIdx = chapterIndex.coerceAtLeast(0)
        scope.launch {
            engineManager.stopCurrent()
            _state.update { it.copy(isBuffering = true, errorMessage = null) }
            loadAndPlayChapter(s.bookId, safeIdx, 0, autoStart = true)
        }
    }

    suspend fun getCurrentBookChapters(): List<com.example.data.local.ChapterEntity> {
        val bookId = _state.value.bookId
        if (bookId.isBlank()) return emptyList()
        return repository.getBookChapters(bookId)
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
            // Switching TTS voice explicitly leaves chapter-audio mode for current chapter so user hears the chosen voice
            if (_state.value.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO) {
                engineManager.stopCurrent()
                currentTimeline = null
                activeResolvedAudio = null
                _state.update {
                    it.copy(
                        playbackMode = AudioPlaybackMode.TTS_STREAM,
                        isExactTimelineAligned = false,
                        activeSourceBadge = ""
                    )
                }
            }
            if (_state.value.isPlaying) {
                playCurrentParagraph()
            }
        }
    }

    suspend fun inspectCurrentChapterCraftInfo(refreshRemote: Boolean = true): ChapterCraftInfo {
        val s = _state.value
        val prefs = repository.preferences.preferencesFlow.first()
        if (s.bookId.isBlank()) {
            return ChapterCraftInfo(
                state = ChapterCraftAudioState.NOT_CRAFTED,
                isCloudApproved = prefs.isCloudApproved,
                isLocalOnlyBook = true
            )
        }
        val initialBook = repository.getBookById(s.bookId)
        val isBuiltin = initialBook == null || initialBook.id.startsWith("builtin_")
        val snap = repository.loadBookAudioStatus(
            bookId = s.bookId,
            refreshRemote = refreshRemote && prefs.isCloudApproved && !isBuiltin
        )
        val latestBook = repository.getBookById(s.bookId) ?: initialBook
        val isLocalOnly = latestBook == null ||
            latestBook.id.startsWith("builtin_") ||
            (latestBook.isLocal && !snap.cloudBackedOnServer && snap.cloudAudioIndices.isEmpty() && latestBook.audioChaptersCount <= 0)
        val chapter = getCurrentBookChapters().firstOrNull { it.chapterIndex == s.chapterIndex }
        val voiceLabel = chapter?.audioVoiceLabel?.takeIf { it.isNotBlank() } ?: "喵音精制 · CosyVoice 2"
        val craftState = when {
            s.chapterIndex in snap.localCachedIndices -> ChapterCraftAudioState.READY_LOCAL
            s.chapterIndex in snap.cloudAudioIndices -> ChapterCraftAudioState.CLOUD_ONLY
            else -> ChapterCraftAudioState.NOT_CRAFTED
        }
        return ChapterCraftInfo(
            state = craftState,
            voiceLabel = voiceLabel,
            isCloudApproved = prefs.isCloudApproved,
            isLocalOnlyBook = isLocalOnly
        )
    }

    suspend fun downloadCurrentChapterCraftAudio(): Result<ChapterCraftInfo> {
        val s = _state.value
        if (s.bookId.isBlank()) {
            return Result.failure(IllegalStateException("当前未加载书籍"))
        }
        val resolved = repository.resolveChapterAudio(
            bookId = s.bookId,
            chapterIndex = s.chapterIndex,
            forceCheckRemote = true
        )
        return if (resolved != null) {
            Result.success(inspectCurrentChapterCraftInfo(refreshRemote = false))
        } else {
            Result.failure(IllegalStateException("未能从云端缓存本章臻音，请检查网络连接后重试喵~"))
        }
    }

    fun switchToChapterCraftAudio(onComplete: (Boolean) -> Unit = {}) {
        val s = _state.value
        if (s.bookId.isBlank()) {
            onComplete(false)
            return
        }
        scope.launch {
            repository.preferences.updateTtsSettings(preferCloudChapterAudio = true)
            val prefs = repository.preferences.preferencesFlow.first()
            val resolved = repository.resolveChapterAudio(
                bookId = s.bookId,
                chapterIndex = s.chapterIndex,
                forceCheckRemote = false
            )
            if (resolved != null) {
                engineManager.stopCurrent()
                startChapterAudioPlayback(
                    bookId = s.bookId,
                    chapterIndex = s.chapterIndex,
                    chapterTitle = s.chapterTitle,
                    totalChapters = s.totalChapters,
                    paragraphs = s.paragraphs,
                    startParagraph = s.currentParagraphIndex,
                    resolvedAudio = resolved,
                    prefs = prefs
                )
                onComplete(true)
            } else {
                onComplete(false)
            }
        }
    }

    fun updateSpeechRate(rate: Float) {
        val rounded = (Math.round(rate * 10f) / 10f).coerceIn(0.5f, 3.0f)
        scope.launch {
            repository.preferences.updateTtsSettings(speechRate = rounded)
        }
    }

    private fun playCurrentParagraph(forceSystemFallback: Boolean = false) {
        val s = _state.value
        if (s.paragraphs.isEmpty()) return
        val idx = s.currentParagraphIndex.coerceIn(0, s.paragraphs.lastIndex)
        val text = s.paragraphs[idx]
        val lookahead = s.paragraphs.drop(idx + 1).take(3)

        ensurePlaybackServiceStarted()
        _state.update {
            it.copy(
                playbackMode = AudioPlaybackMode.TTS_STREAM,
                activeHighlightStart = 0,
                activeHighlightEnd = text.length,
                isPlaying = true,
                errorMessage = null
            )
        }
        startListeningTracker()

        scope.launch {
            repository.saveProgress(s.bookId, s.chapterIndex, idx, 0)
            val prefs = repository.preferences.preferencesFlow.first()
            val badge = when {
                forceSystemFallback -> "在线接口异常 · 已切系统语音兜底"
                prefs.ttsEngineType == TtsEngineType.CUSTOM_HTTP -> prefs.customTtsName.ifBlank { "自定义 HTTP TTS" }
                prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY -> "Edge-TTS 在线引擎"
                prefs.ttsEngineType == TtsEngineType.AZURE_SPEECH -> "Azure 神经语音"
                else -> "本地系统语音"
            }
            _state.update { it.copy(activeSourceBadge = badge) }

            engineManager.speakParagraph(
                text = text,
                lookaheadParagraphs = lookahead,
                prefs = prefs,
                forceEngineOverride = if (forceSystemFallback) TtsEngineType.SYSTEM_TTS else null,
                onBufferingChanged = { buffering ->
                    _state.update { it.copy(isBuffering = buffering) }
                },
                onDone = {
                    handleParagraphCompleted()
                },
                onError = { msg ->
                    // Tier 3 Seamless Auto-Fallback to System TTS when online engine fails
                    val shouldFallback = !forceSystemFallback &&
                        prefs.autoFallbackToSystemTts &&
                        prefs.ttsEngineType != TtsEngineType.SYSTEM_TTS
                    if (shouldFallback) {
                        playCurrentParagraph(forceSystemFallback = true)
                    } else {
                        stopListeningTracker()
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                errorMessage = msg
                            )
                        }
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
            activeListeningLastTickMs = System.currentTimeMillis()
            while (isActive) {
                delay(5_000L)
                val s = _state.value
                if (!s.isPlaying || s.bookId.isBlank()) {
                    activeListeningLastTickMs = System.currentTimeMillis()
                    continue
                }
                val now = System.currentTimeMillis()
                val deltaSec = ((now - activeListeningLastTickMs) / 1000L).coerceIn(1L, 10L)
                activeListeningLastTickMs = now

                repository.recordDurationSeconds(listeningDelta = deltaSec)

                if (activeListeningSessionId <= 0L ||
                    activeListeningBookId != s.bookId ||
                    activeListeningChapterIdx != s.chapterIndex
                ) {
                    if (activeListeningSessionId > 0L && activeListeningElapsedSec > 0L) {
                        repository.updateActivitySession(
                            sessionId = activeListeningSessionId,
                            durationSeconds = activeListeningElapsedSec,
                            endPage = 0,
                            paragraphIndex = s.currentParagraphIndex,
                            exitedBook = false
                        )
                    }
                    activeListeningBookId = s.bookId
                    activeListeningChapterIdx = s.chapterIndex
                    activeListeningElapsedSec = deltaSec
                    activeListeningSessionId = repository.startActivitySession(
                        bookId = s.bookId,
                        sessionType = ActivitySessionType.LISTENING,
                        chapterIndex = s.chapterIndex,
                        chapterTitle = s.chapterTitle,
                        startPage = 0,
                        paragraphIndex = s.currentParagraphIndex
                    )
                    repository.updateActivitySession(
                        sessionId = activeListeningSessionId,
                        durationSeconds = activeListeningElapsedSec,
                        endPage = 0,
                        paragraphIndex = s.currentParagraphIndex,
                        exitedBook = false
                    )
                } else {
                    activeListeningElapsedSec += deltaSec
                    repository.updateActivitySession(
                        sessionId = activeListeningSessionId,
                        durationSeconds = activeListeningElapsedSec,
                        endPage = 0,
                        paragraphIndex = s.currentParagraphIndex,
                        exitedBook = false
                    )
                }
            }
        }
    }

    private fun stopListeningTracker(exitedBook: Boolean = false) {
        listeningTrackerJob?.cancel()
        listeningTrackerJob = null
        val sid = activeListeningSessionId
        val elapsed = activeListeningElapsedSec
        val para = _state.value.currentParagraphIndex
        if (sid > 0L) {
            val extra = if (activeListeningLastTickMs > 0L) {
                ((System.currentTimeMillis() - activeListeningLastTickMs) / 1000L).coerceIn(0L, 5L)
            } else {
                0L
            }
            val finalElapsed = (elapsed + extra).coerceAtLeast(1L)
            activeListeningSessionId = 0L
            activeListeningElapsedSec = 0L
            activeListeningChapterIdx = -1
            scope.launch(Dispatchers.IO) {
                if (extra > 0L) {
                    repository.recordDurationSeconds(listeningDelta = extra)
                }
                repository.updateActivitySession(
                    sessionId = sid,
                    durationSeconds = finalElapsed,
                    endPage = 0,
                    paragraphIndex = para,
                    exitedBook = exitedBook
                )
            }
        }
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
