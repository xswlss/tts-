package com.example.audio

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.audio.cleanup.PreparedSpeechChapter
import com.example.audio.cleanup.PronunciationConfig
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.data.local.ActivitySessionType
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.CloudTtsModels
import com.example.data.local.EdgeTtsStylePreset
import com.example.data.local.SleepTimerMode
import com.example.data.local.TtsEngineType
import com.example.data.local.TtsVoicePresets
import java.util.concurrent.ConcurrentHashMap
import com.example.data.parser.TextSegmenter
import com.example.data.repository.BookRepository
import com.example.data.repository.ResolvedChapterAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

enum class ChapterCraftAudioState {
    READY_LOCAL,
    CLOUD_ONLY,
    NOT_CRAFTED
}

data class ChapterCraftInfo(
    val state: ChapterCraftAudioState = ChapterCraftAudioState.NOT_CRAFTED,
    val voiceLabel: String = "甜美桃子 2.0 (Qwen3-TTS 1.7B)",
    val ttsModelId: String = "",
    val ttsModelLabel: String = "",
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
    private var lastSavedChapterSecond: Long = -1L
    private var lastProgressSaveAt: Long = 0L
    private data class CachedChapterProgress(
        val positionMs: Long,
        val paragraphIndex: Int,
        val contentHash: String?,
        val spokenContentHash: String? = null,
        val playbackSource: String = ""
    )

    // In-memory cache of per-chapter progress invalidated immediately if raw text,
    // playback source (CRAFT vs REALTIME), or spoken cleanup/pronunciation output changes.
    private val chapterProgressCache = ConcurrentHashMap<String, CachedChapterProgress>()
    private val speechTextPipeline = SpeechTextPipeline()
    private val playbackLoadVersion = AtomicLong(0L)
    private var activeChapterLoadJob: Job? = null
    private var activeRuleReloadJob: Job? = null
    @Volatile
    private var activeChapterContentHash: String? = null
    @Volatile
    private var activeSpokenContentHash: String? = null
    @Volatile
    private var activeCleanupSignature: String = ""
    @Volatile
    private var activeRawTitle: String = ""
    @Volatile
    private var activePreparedChapter: PreparedSpeechChapter? = null
    @Volatile
    private var consecutiveFullyFilteredChapters: Int = 0
    @Volatile
    private var preferRealtimeOverrideBookChapter: Pair<String, Int>? = null
    internal val onlineCircuitBreaker = OnlineTtsCircuitBreaker()

    internal var chapterBookLookupForTest: (suspend (String) -> BookEntity?)? = null

    /**
     * Test-only hook invoked right before real-time audio synthesis dispatch so unit tests can
     * verify the exact spoken text, start paragraph, and cache signature submitted to the engine.
     * Return true to intercept and skip actual network/ExoPlayer playback.
     */
    internal var engineDispatchInterceptorForTest: ((mode: String, title: String, spokenParagraphs: List<String>, startParagraphIndex: Int, cacheSignature: String) -> Boolean)? = null

    private fun currentPlaybackSourceKey(isCraft: Boolean, spokenHash: String?): String =
        if (isCraft) "CRAFT" else "REALTIME:${spokenHash.orEmpty()}"

    /**
     * Unified timeline identity for exact millisecond resume validation across memory & SQLite.
     * Any change to audio source (craft vs realtime), spoken output, voice, or prosody tuning
     * produces a different identity so resume falls back cleanly to original `paragraphIndex`.
     */
    internal fun computeTimelineIdentity(
        isCraft: Boolean,
        rawHash: String?,
        spokenHash: String?,
        prefs: AppPreferences,
        resolvedAudio: ResolvedChapterAudio? = null,
        outputSignature: String = ""
    ): String {
        if (isCraft && resolvedAudio != null) {
            return "CRAFT|${rawHash.orEmpty()}|${resolvedAudio.audioFile.name}|${resolvedAudio.voiceLabel}|${resolvedAudio.ttsModel}"
        }
        return when (prefs.ttsEngineType) {
            TtsEngineType.LOCAL_NEURAL_TTS -> {
                "LOCAL|${spokenHash.orEmpty()}|${prefs.localNeuralModelId}|${prefs.speechVoiceId}|pcm1|$outputSignature"
            }
            TtsEngineType.EDGE_TTS_PROXY -> {
                val prosody = com.example.data.local.ResolvedEdgeProsody.resolve(
                    styleName = prefs.edgeTtsStyle,
                    styleIntensity = prefs.edgeTtsStyleIntensity,
                    ratePercent = prefs.edgeTtsRatePercent,
                    pitchHz = prefs.edgeTtsPitchHz,
                    volumePercent = prefs.edgeTtsVolumePercent
                )
                "EDGE|${spokenHash.orEmpty()}|${prefs.neuralVoiceId}|${prosody.azureStyle}|${prosody.styleIntensity}|${prosody.rateAttr}|${prosody.pitchAttr}|${prosody.volumeAttr}|$outputSignature"
            }
            else -> {
                "PARA|${prefs.ttsEngineType.name}|${spokenHash.orEmpty()}|$outputSignature"
            }
        }
    }

    @Volatile
    private var activeTimelineIdentity: String? = null
    @Volatile
    private var activeOutputSignature: String = ""
    @Volatile
    private var activeSegmentIndex: Int = -1
    private var segmentPauseJob: Job? = null

    /**
     * Optional persistent offline audiobook resolver (Phase 2.4).
     * When a verified READY package matches the chapter's exact raw + spoken fingerprints
     * and active speech config, playback runs completely offline with ZERO network calls.
     */
    @Volatile
    var offlineAudioManager: com.example.audio.offline.OfflineAudioManager? = null

    @Volatile
    var activeOfflineChapter: com.example.audio.offline.ResolvedOfflineChapter? = null
        private set

    fun getActiveProtectedPaths(): Set<String> {
        val out = HashSet<String>()
        activeResolvedAudio?.audioFile?.absolutePath?.let { out.add(it) }
        activeOfflineChapter?.directory?.absolutePath?.let { out.add(it) }
        return out
    }

    @Volatile
    var multiVoiceOrchestrator: com.example.audio.multivoice.MultiVoiceOrchestrator? = null

    @Volatile
    var activeMultiVoiceChapter: com.example.audio.multivoice.PreparedMultiVoiceChapter? = null
        private set

    @Volatile
    private var activeMultiVoiceUtteranceIndex: Int = -1

    internal var multiVoiceDispatchInterceptorForTest: ((speakerName: String, voiceId: String, spokenText: String, rawParagraphIndex: Int, rawStart: Int, rawEnd: Int) -> Boolean)? = null

    internal var offlinePlaybackInterceptorForTest: ((chapterIndex: Int, packageKey: String, chunks: List<com.example.audio.offline.OfflineChunkManifest>, startChunkIndex: Int, offsetMs: Long) -> Boolean)? = null

    internal var auditionExecutorForTest: (suspend (String, AppPreferences) -> Result<String>)? = null
    internal var auditionVoiceExecutorForTest: (suspend (String, String?, AppPreferences) -> Result<String>)? = null
    internal var pauseDelayForTest: (suspend (Long) -> Unit)? = null

    suspend fun auditionSegments(segments: List<com.example.audio.cleanup.SpokenUtteranceSegment>): Result<String> {
        val speakable = segments.filter { it.text.isNotBlank() }
        if (speakable.isEmpty()) {
            return Result.failure(IllegalArgumentException("没有可试听的分段文本"))
        }
        val s = _state.value
        if (s.isActive) {
            if (s.isPlaying) {
                pause()
            } else {
                persistCurrentChapterAudioProgress()
            }
        }
        val prefs = repository.preferences.preferencesFlow.first()
        val testExec = auditionExecutorForTest
        return if (testExec != null) {
            testExec(speakable.joinToString("|") { "${it.text}#${it.pauseAfterMs}" }, prefs)
        } else {
            engineManager.auditionSegments(speakable, prefs)
        }
    }

    private suspend fun prepareChapterWithFullConfigs(
        rawTitle: String,
        rawParagraphs: List<String>,
        bookId: String,
        prefs: AppPreferences
    ): PreparedSpeechChapter = withContext(Dispatchers.Default) {
        speechTextPipeline.prepareChapter(
            rawTitle = rawTitle,
            rawParagraphs = rawParagraphs,
            config = prefs.textCleanupConfig,
            bookId = bookId,
            pronunciationConfig = prefs.pronunciationConfig,
            segmentationConfig = prefs.smartSegmentationConfig
        )
    }

    suspend fun auditionSampleText(text: String, voiceIdOverride: String? = null, localModel: String? = null): Result<String> {
        val sample = text.trim()
        if (sample.isEmpty()) {
            return Result.failure(IllegalArgumentException("试听文本为空"))
        }
        val s = _state.value
        if (s.isActive) {
            if (s.isPlaying) {
                pause()
            } else {
                persistCurrentChapterAudioProgress()
            }
        }
        val saved = repository.preferences.preferencesFlow.first()
        val prefs = if (localModel != null) saved.copy(ttsEngineType = TtsEngineType.LOCAL_NEURAL_TTS,
            localNeuralModelId = localModel) else saved
        val voiceExec = auditionVoiceExecutorForTest
        if (voiceExec != null) {
            return voiceExec(sample, voiceIdOverride, prefs)
        }
        val testExec = auditionExecutorForTest
        return if (testExec != null) {
            testExec(sample, prefs)
        } else {
            engineManager.auditionText(sample, prefs, voiceIdOverride = voiceIdOverride)
        }
    }

    fun stopAudition() {
        engineManager.stopAudition()
    }

    internal fun getActiveTimelineIdentityForTest(): String? = activeTimelineIdentity

    @Volatile
    private var progressWriteJobObserverForTest: ((kotlinx.coroutines.Job) -> Unit)? = null

    internal fun setProgressWriteJobObserverForTest(observer: ((kotlinx.coroutines.Job) -> Unit)?) {
        progressWriteJobObserverForTest = observer
    }

    internal fun setStateForTest(transform: (AudioPlaybackState) -> AudioPlaybackState) {
        _state.update(transform)
    }

    internal fun getCachedProgressForTest(bookId: String, chapterIndex: Int): Pair<Long, Int>? =
        chapterProgressCache[chapterProgressKey(bookId, chapterIndex)]?.let { it.positionMs to it.paragraphIndex }

    internal fun putCachedProgressForTest(
        bookId: String,
        chapterIndex: Int,
        positionMs: Long,
        paragraphIndex: Int,
        contentHash: String?,
        spokenContentHash: String? = contentHash,
        playbackSource: String = currentPlaybackSourceKey(isCraft = false, spokenHash = spokenContentHash)
    ) {
        chapterProgressCache[chapterProgressKey(bookId, chapterIndex)] =
            CachedChapterProgress(positionMs, paragraphIndex, contentHash, spokenContentHash, playbackSource)
    }

    internal fun getActivePreparedChapterForTest(): PreparedSpeechChapter? = activePreparedChapter

    internal fun isTimelinePresentForTest(): Boolean = currentTimeline != null

    private fun combinedConfigSignature(
        bookId: String,
        cleanup: TextCleanupConfig,
        pron: PronunciationConfig,
        seg: SmartSegmentationConfig = lastSegmentationConfig
    ): String = "${cleanup.configSignature(bookId)}||${pron.configSignature(bookId)}||${seg.configSignature()}"

    @Volatile
    private var lastSegmentationConfig: SmartSegmentationConfig = SmartSegmentationConfig()

    private fun countPronunciationHits(prepared: PreparedSpeechChapter): Int {
        var count = prepared.titleHits.count { it.ruleCode.startsWith("pron_") }
        for (entry in prepared.entries) {
            count += entry.hits.count { it.ruleCode.startsWith("pron_") }
        }
        return count
    }

    internal fun getActiveSegmentIndexForTest(): Int = activeSegmentIndex

    internal fun setActiveSegmentIndexForTest(index: Int) {
        activeSegmentIndex = index
    }

    internal fun triggerParagraphCompletedForTest() {
        handleParagraphCompleted()
    }

    internal fun playCurrentParagraphForTest(forceSystemFallback: Boolean = false) {
        playCurrentParagraph(forceSystemFallback = forceSystemFallback)
    }

    internal fun applyCleanupConfigChangeForTest(config: TextCleanupConfig, replayNow: Boolean = false) {
        handleSpeechConfigsChanged(config, lastPronunciationConfig, replayNow = replayNow)
    }

    internal fun applySpeechConfigsForTest(
        cleanupConfig: TextCleanupConfig,
        pronunciationConfig: PronunciationConfig,
        replayNow: Boolean = false,
        segmentationConfig: SmartSegmentationConfig = lastSegmentationConfig
    ) {
        handleSpeechConfigsChanged(cleanupConfig, pronunciationConfig, replayNow = replayNow, segConfig = segmentationConfig)
    }

    @Volatile
    private var lastCleanupConfig: TextCleanupConfig = TextCleanupConfig()
    @Volatile
    private var lastPronunciationConfig: PronunciationConfig = PronunciationConfig()

    internal fun loadPreparedChapterForTest(
        bookId: String,
        chapterIndex: Int,
        rawTitle: String,
        rawParagraphs: List<String>,
        config: TextCleanupConfig,
        isCraftChapterAudio: Boolean = false,
        pronunciationConfig: PronunciationConfig = PronunciationConfig(),
        segmentationConfig: SmartSegmentationConfig = SmartSegmentationConfig()
    ): PreparedSpeechChapter {
        val prepared = speechTextPipeline.prepareChapter(
            rawTitle = rawTitle,
            rawParagraphs = rawParagraphs,
            config = config,
            bookId = bookId,
            pronunciationConfig = pronunciationConfig,
            segmentationConfig = segmentationConfig
        )
        activeRawTitle = rawTitle
        activePreparedChapter = prepared
        activeChapterContentHash = prepared.rawContentFingerprint
        activeSpokenContentHash = prepared.spokenContentFingerprint
        activeOutputSignature = prepared.configSignature
        activeCleanupSignature = combinedConfigSignature(bookId, config, pronunciationConfig, segmentationConfig)
        lastCleanupConfig = config
        lastPronunciationConfig = pronunciationConfig
        lastSegmentationConfig = segmentationConfig
        val notice = buildCloudAudioCleanupNotice(isCraftChapterAudio, config, pronunciationConfig, segmentationConfig, prepared)
        _state.update {
            it.copy(
                isActive = true,
                bookId = bookId,
                chapterIndex = chapterIndex,
                chapterTitle = rawTitle,
                paragraphs = rawParagraphs,
                playbackMode = if (isCraftChapterAudio) AudioPlaybackMode.CHAPTER_AUDIO else it.playbackMode,
                isCraftChapterAudio = isCraftChapterAudio,
                filteredParagraphIndices = prepared.filteredRawIndices,
                cleanupActive = config.enabled,
                cleanupFilteredCount = prepared.filteredParagraphCount,
                pronunciationActive = pronunciationConfig.enabled,
                pronunciationHitCount = countPronunciationHits(prepared),
                segmentationActive = segmentationConfig.enabled,
                segmentationSegmentCount = prepared.utteranceSegments.size,
                cloudAudioCleanupNotice = notice
            )
        }
        return prepared
    }

    fun invalidateBookProgressCache(bookId: String) {
        val prefix = "$bookId#"
        chapterProgressCache.keys.removeAll { it.startsWith(prefix) }
        if (_state.value.bookId == bookId) {
            activeChapterContentHash = null
            activeSpokenContentHash = null
            activePreparedChapter = null
        }
    }

    private fun buildCloudAudioCleanupNotice(
        isCraftAudio: Boolean,
        config: TextCleanupConfig,
        pronConfig: PronunciationConfig,
        segConfig: SmartSegmentationConfig = lastSegmentationConfig,
        prepared: PreparedSpeechChapter
    ): String? {
        if (!isCraftAudio || (!config.enabled && !pronConfig.enabled && !segConfig.enabled)) return null
        if (!prepared.hasAnyEffect && !segConfig.enabled) return null
        val affected = prepared.filteredParagraphCount + prepared.modifiedParagraphCount +
            if (prepared.titleModified) 1 else 0
        val feature = buildList {
            if (config.enabled) add("净化")
            if (pronConfig.enabled) add("发音词典")
            if (segConfig.enabled) add("智能断句")
        }.joinToString("/")
        return if (affected > 0) {
            "云端成品音频无法直接应用$feature（检测到 ${affected} 处可处理内容）"
        } else {
            "云端成品音频无法直接应用$feature（可切换实时朗读）"
        }
    }

    private fun mapHighlightToRaw(paraIdx: Int, start: Int, end: Int): Pair<Int, Int> {
        val prepared = activePreparedChapter
        if (prepared != null && _state.value.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && !_state.value.isCraftChapterAudio) {
            return prepared.mapSpokenSpanToRawSpan(paraIdx, start, end)
        }
        val len = _state.value.paragraphs.getOrNull(paraIdx)?.length ?: 0
        val s = start.coerceIn(0, len)
        val e = end.coerceIn(s, len)
        return s to e
    }

    private fun handleSpeechConfigsChanged(
        config: TextCleanupConfig,
        pronConfig: PronunciationConfig,
        replayNow: Boolean = true,
        segConfig: SmartSegmentationConfig = lastSegmentationConfig
    ) {
        if (activeChapterLoadJob?.isActive == true) return
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank() || s.paragraphs.isEmpty()) return
        val newSig = combinedConfigSignature(s.bookId, config, pronConfig, segConfig)
        if (newSig == activeCleanupSignature && activePreparedChapter != null) return

        val myVersion = playbackLoadVersion.incrementAndGet()
        activeRuleReloadJob?.cancel()
        val snapshotBookId = s.bookId
        val snapshotChapterIndex = s.chapterIndex
        val snapshotTitle = activeRawTitle.ifBlank { s.chapterTitle }
        val snapshotParagraphs = s.paragraphs
        val snapshotCurrentPara = s.currentParagraphIndex
        val snapshotIsCraft = s.isCraftChapterAudio
        val snapshotIsPlaying = s.isPlaying
        val snapshotTotalChapters = s.totalChapters
        val snapshotSleepMode = s.sleepTimerMode

        if (snapshotIsCraft) {
            // Cloud craft audio stays intact: prepare off main thread just to update notice
            activeRuleReloadJob = scope.launch {
                val prepared = withContext(Dispatchers.Default) {
                    speechTextPipeline.prepareChapter(
                        rawTitle = snapshotTitle,
                        rawParagraphs = snapshotParagraphs,
                        config = config,
                        bookId = snapshotBookId,
                        pronunciationConfig = pronConfig,
                        segmentationConfig = segConfig
                    )
                }
                if (myVersion != playbackLoadVersion.get() ||
                    _state.value.bookId != snapshotBookId ||
                    _state.value.chapterIndex != snapshotChapterIndex
                ) return@launch
                activePreparedChapter = prepared
                activeSpokenContentHash = prepared.spokenContentFingerprint
                activeOutputSignature = prepared.configSignature
                activeCleanupSignature = newSig
                lastCleanupConfig = config
                lastPronunciationConfig = pronConfig
                lastSegmentationConfig = segConfig
                val notice = buildCloudAudioCleanupNotice(true, config, pronConfig, segConfig, prepared)
                _state.update {
                    it.copy(
                        filteredParagraphIndices = prepared.filteredRawIndices,
                        cleanupActive = config.enabled,
                        cleanupFilteredCount = prepared.filteredParagraphCount,
                        pronunciationActive = pronConfig.enabled,
                        pronunciationHitCount = countPronunciationHits(prepared),
                        segmentationActive = segConfig.enabled,
                        segmentationSegmentCount = prepared.utteranceSegments.size,
                        cloudAudioCleanupNotice = notice
                    )
                }
            }
            return
        }

        // Non-disruptive hot reload: compute in background FIRST without stopping playback!
        activeRuleReloadJob = scope.launch {
            val prepared = withContext(Dispatchers.Default) {
                speechTextPipeline.prepareChapter(
                    rawTitle = snapshotTitle,
                    rawParagraphs = snapshotParagraphs,
                    config = config,
                    bookId = snapshotBookId,
                    pronunciationConfig = pronConfig,
                    segmentationConfig = segConfig
                )
            }
            if (myVersion != playbackLoadVersion.get() ||
                !_state.value.isActive ||
                _state.value.bookId != snapshotBookId ||
                _state.value.chapterIndex != snapshotChapterIndex
            ) return@launch

            val audioOutputChanged = (prepared.spokenContentFingerprint != activeSpokenContentHash) ||
                (prepared.configSignature != activeOutputSignature)

            activePreparedChapter = prepared
            activeCleanupSignature = newSig
            lastCleanupConfig = config
            lastPronunciationConfig = pronConfig
            lastSegmentationConfig = segConfig

            if (!audioOutputChanged) {
                // Unused/unmatched rule change: keep playback session, prefetch, timeline & ms position 100% intact!
                _state.update {
                    it.copy(
                        filteredParagraphIndices = prepared.filteredRawIndices,
                        cleanupActive = config.enabled,
                        cleanupFilteredCount = prepared.filteredParagraphCount,
                        pronunciationActive = pronConfig.enabled,
                        pronunciationHitCount = countPronunciationHits(prepared),
                        cloudAudioCleanupNotice = null
                    )
                }
                return@launch
            }

            // Actual spoken audio changed -> tear down stale session & timeline now (including when paused!)
            segmentPauseJob?.cancel()
            activeSegmentIndex = -1
            engineManager.stopCurrent()
            currentTimeline = null
            activeSpokenContentHash = prepared.spokenContentFingerprint
            activeOutputSignature = prepared.configSignature

            val targetPara = if (prepared.isEntireChapterFiltered) {
                snapshotCurrentPara.coerceIn(0, (snapshotParagraphs.size - 1).coerceAtLeast(0))
            } else {
                prepared.nearestSpeakableRawIndex(snapshotCurrentPara).coerceAtLeast(0)
            }
            val prefs = repository.preferences.preferencesFlow.first()
            if (myVersion != playbackLoadVersion.get() ||
                !_state.value.isActive ||
                _state.value.bookId != snapshotBookId ||
                _state.value.chapterIndex != snapshotChapterIndex
            ) return@launch

            val newIdentity = computeTimelineIdentity(
                isCraft = false,
                rawHash = activeChapterContentHash,
                spokenHash = prepared.spokenContentFingerprint,
                prefs = prefs,
                outputSignature = prepared.configSignature
            )
            activeTimelineIdentity = newIdentity
            val key = chapterProgressKey(snapshotBookId, snapshotChapterIndex)
            chapterProgressCache[key] = CachedChapterProgress(
                positionMs = 0L,
                paragraphIndex = targetPara,
                contentHash = activeChapterContentHash,
                spokenContentHash = prepared.spokenContentFingerprint,
                playbackSource = newIdentity
            )

            val shouldReplayNow = replayNow && snapshotIsPlaying && _state.value.isPlaying
            _state.update {
                it.copy(
                    currentParagraphIndex = targetPara,
                    playbackMode = AudioPlaybackMode.TTS_STREAM,
                    isExactTimelineAligned = false,
                    audioPositionMs = 0L,
                    activeHighlightStart = 0,
                    activeHighlightEnd = snapshotParagraphs.getOrNull(targetPara)?.length ?: 0,
                    filteredParagraphIndices = prepared.filteredRawIndices,
                    cleanupActive = config.enabled,
                    cleanupFilteredCount = prepared.filteredParagraphCount,
                    pronunciationActive = pronConfig.enabled,
                    pronunciationHitCount = countPronunciationHits(prepared),
                    segmentationActive = segConfig.enabled,
                    segmentationSegmentCount = prepared.utteranceSegments.size,
                    cloudAudioCleanupNotice = null
                )
            }

            if (!shouldReplayNow) return@launch
            if (prepared.isEntireChapterFiltered) {
                handleEntireChapterFiltered(snapshotTotalChapters, snapshotSleepMode)
                return@launch
            }
            if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY) {
                if (prefs.autoFallbackToSystemTts && onlineCircuitBreaker.shouldBypassOnline()) {
                    playCurrentParagraph(forceSystemFallback = true)
                } else {
                    startEdgeChapterStreamingPlayback(
                        bookId = snapshotBookId,
                        chapterIndex = snapshotChapterIndex,
                        chapterTitle = prepared.spokenTitle,
                        rawParagraphs = snapshotParagraphs,
                        prepared = prepared,
                        startParagraph = targetPara,
                        savedPositionMs = 0L,
                        explicitStartParagraph = targetPara,
                        prefs = prefs
                    )
                }
            } else {
                playCurrentParagraph()
            }
        }
    }

    private fun handleEntireChapterFiltered(totalChapters: Int, sleepTimerMode: SleepTimerMode) {
        val next = _state.value.chapterIndex + 1
        val canAutoAdvance = consecutiveFullyFilteredChapters < 5 &&
            sleepTimerMode != SleepTimerMode.END_OF_CHAPTER &&
            (totalChapters <= 0 || next < totalChapters)
        if (canAutoAdvance) {
            consecutiveFullyFilteredChapters++
            _state.update {
                it.copy(
                    isBuffering = false,
                    activeSourceBadge = "整章已净化跳过"
                )
            }
            nextChapter(saveOutgoingProgress = false)
        } else {
            consecutiveFullyFilteredChapters = 0
            engineManager.stopCurrent()
            stopListeningTracker(exitedBook = false)
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    activeSourceBadge = "整章已净化",
                    errorMessage = "本章内容已全部净化过滤，已暂停（可关闭净化听原文）"
                )
            }
        }
    }

    private var activeListeningSessionId: Long = 0L
    private var activeListeningBookId: String = ""
    private var activeListeningChapterIdx: Int = -1
    private var activeListeningElapsedSec: Long = 0L
    private var activeListeningLastTickMs: Long = 0L

    init {
        engineManager.initialize { voices ->
            _state.update { it.copy(availableSystemVoices = voices) }
        }
        var hasObservedInitialSpeechPrefs = false
        scope.launch {
            repository.preferences.preferencesFlow.collect { prefs ->
                val availableEngines = buildList {
                    add(TtsEngineType.LOCAL_NEURAL_TTS)
                    add(TtsEngineType.EDGE_TTS_PROXY)
                    add(TtsEngineType.SYSTEM_TTS)
                    if (prefs.azureApiKey.isNotBlank()) add(TtsEngineType.AZURE_SPEECH)
                    if (prefs.customTtsUrl.isNotBlank()) add(TtsEngineType.CUSTOM_HTTP)
                }
                _state.update { current ->
                    current.copy(
                        engineType = prefs.ttsEngineType,
                        localNeuralModelId = prefs.localNeuralModelId,
                        voiceId = if (prefs.ttsEngineType == TtsEngineType.CUSTOM_HTTP) prefs.customTtsVoice else prefs.speechVoiceId,
                        speechRate = prefs.ttsSpeechRate,
                        edgeTtsStyle = prefs.edgeTtsStyle,
                        edgeTtsStyleIntensity = prefs.edgeTtsStyleIntensity,
                        edgeTtsRatePercent = prefs.edgeTtsRatePercent,
                        edgeTtsPitchHz = prefs.edgeTtsPitchHz,
                        edgeTtsVolumePercent = prefs.edgeTtsVolumePercent,
                        voiceDisplayName = resolveVoiceDisplayName(prefs, current.availableSystemVoices),
                        availableEngines = availableEngines
                    )
                }
                engineManager.updateSpeechRate(prefs.ttsSpeechRate)
                if (!hasObservedInitialSpeechPrefs) {
                    hasObservedInitialSpeechPrefs = true
                    if (activePreparedChapter == null) {
                        lastCleanupConfig = prefs.textCleanupConfig
                        lastPronunciationConfig = prefs.pronunciationConfig
                        lastSegmentationConfig = prefs.smartSegmentationConfig
                    }
                    return@collect
                }
                val activeState = _state.value
                lastCleanupConfig = prefs.textCleanupConfig
                lastPronunciationConfig = prefs.pronunciationConfig
                lastSegmentationConfig = prefs.smartSegmentationConfig
                if (activeState.isActive && activeState.paragraphs.isNotEmpty()) {
                    val newSig = combinedConfigSignature(
                        activeState.bookId,
                        prefs.textCleanupConfig,
                        prefs.pronunciationConfig,
                        prefs.smartSegmentationConfig
                    )
                    if (newSig != activeCleanupSignature) {
                        handleSpeechConfigsChanged(
                            prefs.textCleanupConfig,
                            prefs.pronunciationConfig,
                            replayNow = true,
                            segConfig = prefs.smartSegmentationConfig
                        )
                    }
                }
            }
        }
    }

    private fun resolveVoiceDisplayName(
        prefs: AppPreferences,
        systemVoices: List<SystemVoiceInfo>
    ): String {
        return when (prefs.ttsEngineType) {
            TtsEngineType.LOCAL_NEURAL_TTS -> {
                com.example.audio.localneural.LocalNeuralModelCatalog.labelForVoiceId(
                    voiceId = prefs.speechVoiceId,
                    modelId = prefs.localNeuralModelId,
                    defaultSid = prefs.localNeuralSpeakerId
                )
            }
            TtsEngineType.SYSTEM_TTS -> {
                systemVoices.firstOrNull { it.name == prefs.systemVoiceName }?.displayName
                    ?: "系统默认语音"
            }
            TtsEngineType.EDGE_TTS_PROXY, TtsEngineType.AZURE_SPEECH -> {
                val baseName = TtsVoicePresets.neuralVoices.firstOrNull { it.id == prefs.neuralVoiceId }
                    ?.let { "${it.name} · ${it.tomatoTag.substringBefore(" ·")}" }
                    ?: prefs.neuralVoiceId
                val stylePreset = EdgeTtsStylePreset.fromName(prefs.edgeTtsStyle)
                if (stylePreset != EdgeTtsStylePreset.DEFAULT) {
                    "$baseName · ${stylePreset.displayName}"
                } else {
                    baseName
                }
            }
            TtsEngineType.CUSTOM_HTTP -> {
                val name = prefs.customTtsName.ifBlank { "自定义接口" }
                val voice = prefs.customTtsVoice.ifBlank { "默认音色" }
                "$name · $voice"
            }
        }
    }

    private fun chapterProgressKey(bookId: String, chapterIndex: Int): String = "$bookId#$chapterIndex"

    private fun persistCurrentChapterAudioProgress(resetToZero: Boolean = false) {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        val key = chapterProgressKey(s.bookId, s.chapterIndex)
        val sourceKey = activeTimelineIdentity ?: currentPlaybackSourceKey(s.isCraftChapterAudio, activeSpokenContentHash)
        val dur = s.audioDurationMs.coerceAtLeast(currentTimeline?.totalDurationMs ?: 0L)
        val rawPosMs = when {
            resetToZero -> 0L
            s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO -> {
                if (dur > 3_000L && s.audioPositionMs >= dur - 1_500L) 0L
                else s.audioPositionMs.coerceAtLeast(0L)
            }
            else -> chapterProgressCache[key]?.takeIf {
                it.contentHash == activeChapterContentHash &&
                    it.spokenContentHash == activeSpokenContentHash &&
                    it.playbackSource == sourceKey
            }?.positionMs ?: 0L
        }
        val paraIdx = if (resetToZero) 0 else s.currentParagraphIndex.coerceAtLeast(0)
        chapterProgressCache[key] = CachedChapterProgress(
            positionMs = rawPosMs,
            paragraphIndex = paraIdx,
            contentHash = activeChapterContentHash,
            spokenContentHash = activeSpokenContentHash,
            playbackSource = sourceKey
        )
        val writeJob = scope.launch {
            repository.saveChapterAudioProgress(
                bookId = s.bookId,
                chapterIndex = s.chapterIndex,
                positionMs = rawPosMs,
                paragraphIndex = paraIdx,
                sourceIdentity = sourceKey
            )
        }
        progressWriteJobObserverForTest?.invoke(writeJob)
    }

    private fun cancelChapterLoad() {
        val previous = activeChapterLoadJob
        activeChapterLoadJob = null
        previous?.cancel()
    }

    private fun launchChapterLoad(
        saveOutgoingProgress: Boolean = true,
        load: suspend (Long) -> Unit
    ) {
        val version = playbackLoadVersion.incrementAndGet()
        val replacingLoad = activeChapterLoadJob?.isActive == true
        cancelChapterLoad()

        // Main.immediate can enter the loader before launch returns. Register its Job first.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!isCurrentChapterLoad(version)) return@launch
                activeRuleReloadJob?.cancel()
                segmentPauseJob?.cancel()
                if (saveOutgoingProgress && !replacingLoad) persistCurrentChapterAudioProgress()
                engineManager.stopCurrent()
                _state.update { it.copy(isPlaying = false, isBuffering = true, errorMessage = null) }
                if (isCurrentChapterLoad(version)) load(version)
            } finally {
                if (activeChapterLoadJob === coroutineContext[Job]) {
                    activeChapterLoadJob = null
                    if (version != playbackLoadVersion.get() && !_state.value.isPlaying) {
                        _state.update { it.copy(isBuffering = false) }
                    }
                }
            }
        }
        activeChapterLoadJob = job
        job.start()
    }

    private suspend fun isCurrentChapterLoad(version: Long): Boolean =
        coroutineContext.isActive && version == playbackLoadVersion.get()

    fun startBookPlayback(
        bookId: String,
        chapterIndex: Int? = null,
        paragraphIndex: Int? = null
    ) {
        launchChapterLoad { version ->
            loadAndPlayChapter(
                version = version,
                bookId = bookId,
                requestedChapterIndex = chapterIndex,
                explicitStartParagraph = paragraphIndex,
                fallbackToBookProgress = true,
                resumeSavedChapterProgress = paragraphIndex == null
            )
        }
    }

    private suspend fun loadAndPlayChapter(
        version: Long,
        bookId: String,
        requestedChapterIndex: Int?,
        explicitStartParagraph: Int? = null,
        fallbackToBookProgress: Boolean = false,
        autoStart: Boolean = true,
        resumeSavedChapterProgress: Boolean = true
    ) {
        val lookup = chapterBookLookupForTest
        val book = if (lookup != null) lookup(bookId) else repository.getBookById(bookId)
        if (!isCurrentChapterLoad(version)) return
        if (book == null) {
            _state.update { it.copy(isBuffering = false) }
            return
        }
        val chapterIndex = (requestedChapterIndex ?: book.currentChapterIndex).coerceAtLeast(0)
        val fallbackParagraph = (explicitStartParagraph ?: if (fallbackToBookProgress) book.currentParagraphIndex else 0)
            .coerceAtLeast(0)

        // Tier 0 (PRE-NETWORK): Check verified persistent offline package BEFORE calling repository.loadChapterContent()
        // so zero remote content / silent prefetch / metadata / audio calls occur on cold-start offline playback.
        val earlyPrefs = repository.preferences.preferencesFlow.first()
        if (!isCurrentChapterLoad(version)) return
        val earlyIsMv = earlyPrefs.multiVoiceConfig.isEnabledForBook(bookId)
        val earlyOfflinePkg = offlineAudioManager?.resolveReadyPackageByChapter(
            bookId = bookId,
            chapterIndex = chapterIndex,
            prefs = if (preferRealtimeOverrideBookChapter == (bookId to chapterIndex))
                earlyPrefs.copy(preferCloudChapterAudio = false) else earlyPrefs,
            isMultiVoice = earlyIsMv
        )
        if (!isCurrentChapterLoad(version)) return
        if (earlyOfflinePkg != null) {
            val localChapter = repository.getLocalChapterOnly(bookId, chapterIndex)
            if (!isCurrentChapterLoad(version)) return
            val manifestParas = earlyOfflinePkg.manifest.rawParagraphs.ifEmpty {
                val localRaw = earlyOfflinePkg.manifest.rawContentText.ifBlank {
                    localChapter?.content.orEmpty()
                }
                TextSegmenter.splitParagraphs(localRaw)
            }
            if (manifestParas.isNotEmpty()) {
                val preparedOffline = withContext(Dispatchers.Default) {
                    speechTextPipeline.prepareChapter(
                        rawTitle = earlyOfflinePkg.manifest.chapterTitle,
                        rawParagraphs = manifestParas,
                        config = earlyPrefs.textCleanupConfig,
                        bookId = bookId,
                        pronunciationConfig = earlyPrefs.pronunciationConfig,
                        segmentationConfig = earlyPrefs.smartSegmentationConfig
                    )
                }
                if (!isCurrentChapterLoad(version)) return
                resetChapterPlayback()
                activeOfflineChapter = earlyOfflinePkg
                activeRawTitle = earlyOfflinePkg.manifest.chapterTitle
                activePreparedChapter = preparedOffline
                activeChapterContentHash = earlyOfflinePkg.entity.rawContentHash
                activeSpokenContentHash = earlyOfflinePkg.entity.spokenContentHash
                val maxParaIdx = (manifestParas.size - 1).coerceAtLeast(0)
                val expectedIdentity = "offline|${earlyOfflinePkg.entity.packageKey}"
                val progKey = chapterProgressKey(bookId, chapterIndex)
                val cached = chapterProgressCache[progKey]?.takeIf {
                    it.contentHash == activeChapterContentHash && it.playbackSource == expectedIdentity
                }
                val persistedMs = if (
                    resumeSavedChapterProgress &&
                    localChapter != null &&
                    localChapter.lastAudioSourceIdentity == expectedIdentity &&
                    localChapter.lastAudioPositionMs > 0L
                ) {
                    localChapter.lastAudioPositionMs
                } else {
                    0L
                }
                val persistedParaIdx = if (resumeSavedChapterProgress && localChapter != null && localChapter.lastAudioParagraphIndex > 0) {
                    localChapter.lastAudioParagraphIndex.coerceIn(0, maxParaIdx)
                } else {
                    0
                }
                val initialPara = (explicitStartParagraph ?: cached?.paragraphIndex ?: if (persistedParaIdx > 0) persistedParaIdx else fallbackParagraph).coerceIn(0, maxParaIdx)
                val allCues = earlyOfflinePkg.allCues()
                val totalDur = earlyOfflinePkg.manifest.chunks.sumOf { it.estimatedDurationMs.coerceAtLeast(100L) }
                val timeline = ChapterTimelineAligner.buildTimeline(
                    chapterTitle = earlyOfflinePkg.manifest.chapterTitle,
                    paragraphs = manifestParas,
                    cues = allCues,
                    durationMs = totalDur
                )
                currentTimeline = timeline
                val startMs = when {
                    explicitStartParagraph != null -> timeline.startMsForParagraph(initialPara).coerceIn(0L, totalDur)
                    cached != null && resumeSavedChapterProgress -> cached.positionMs.coerceIn(0L, totalDur)
                    persistedMs > 0L -> persistedMs.coerceIn(0L, totalDur)
                    persistedParaIdx > 0 -> timeline.startMsForParagraph(persistedParaIdx).coerceIn(0L, totalDur)
                    fallbackParagraph > 0 -> timeline.startMsForParagraph(fallbackParagraph.coerceIn(0, maxParaIdx)).coerceIn(0L, totalDur)
                    else -> 0L
                }
                val startSeg = timeline.segments.lastOrNull { it.startMs <= startMs } ?: timeline.segments.firstOrNull()
                val initPara = startSeg?.paragraphIndex?.coerceIn(0, maxParaIdx) ?: initialPara
                val durations = earlyOfflinePkg.manifest.chunks.map { it.estimatedDurationMs.coerceAtLeast(100L) }.toLongArray()
                val (startChunkIdx, offsetInChunkMs) = EdgeChapterPlanner.locatePosition(durations, startMs)
                val savedCraft = earlyOfflinePkg.entity.engineType == "CRAFT_AUDIO"
                val initialSpeaker = if (earlyIsMv) resolveOfflineSpeakerName(earlyOfflinePkg.manifest, startChunkIdx) else null
                activeTimelineIdentity = expectedIdentity
                _state.update {
                    it.copy(
                        isActive = true,
                        bookId = bookId,
                        bookTitle = book.title,
                        bookAuthor = book.author,
                        coverUrl = book.coverUrl,
                        coverColorSeed = book.coverColorSeed,
                        chapterIndex = chapterIndex,
                        chapterTitle = earlyOfflinePkg.manifest.chapterTitle,
                        totalChapters = book.totalChapters,
                        paragraphs = manifestParas,
                        playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                        isCraftChapterAudio = savedCraft,
                        isExactTimelineAligned = !savedCraft && allCues.isNotEmpty(),
                        currentParagraphIndex = initPara,
                        activeHighlightStart = startSeg?.charStartInParagraph ?: 0,
                        activeHighlightEnd = startSeg?.charEndInParagraph ?: (manifestParas.getOrNull(initPara)?.length ?: 0),
                        audioPositionMs = startMs,
                        audioDurationMs = totalDur,
                        isPlaying = autoStart,
                        isBuffering = false,
                        activeSourceBadge = if (savedCraft) "离线精制音频" else if (earlyIsMv) "离线多角色听书（免流量）" else "离线听书（免流量）",
                        multiVoiceActive = earlyIsMv,
                        activeSpeakerName = initialSpeaker,
                        errorMessage = null
                    )
                }
                val intercepted = offlinePlaybackInterceptorForTest?.invoke(
                    chapterIndex,
                    earlyOfflinePkg.entity.packageKey,
                    earlyOfflinePkg.manifest.chunks,
                    startChunkIdx,
                    offsetInChunkMs
                ) == true
                if (intercepted || !isCurrentChapterLoad(version)) return
                if (autoStart) {
                    ensurePlaybackServiceStarted()
                    playOfflineChunk(earlyOfflinePkg, startChunkIdx, offsetInChunkMs, earlyPrefs.ttsSpeechRate, totalDur, version)
                }
                return
            }
        }

        val result = repository.loadChapterContent(bookId, chapterIndex)
        if (!isCurrentChapterLoad(version)) return
        result.onSuccess { chapter ->
            val prefs = repository.preferences.preferencesFlow.first()
            if (!isCurrentChapterLoad(version)) return@onSuccess
            val (paragraphs, prepared) = withContext(Dispatchers.Default) {
                val rawParas = TextSegmenter.splitParagraphs(chapter.content)
                val prep = speechTextPipeline.prepareChapter(
                    rawTitle = chapter.title,
                    rawParagraphs = rawParas,
                    config = prefs.textCleanupConfig,
                    bookId = bookId,
                    pronunciationConfig = prefs.pronunciationConfig,
                    segmentationConfig = prefs.smartSegmentationConfig
                )
                rawParas to prep
            }
            if (!isCurrentChapterLoad(version)) return@onSuccess

            val contentHash = prepared.rawContentFingerprint
            val maxParaIdx = (paragraphs.size - 1).coerceAtLeast(0)
            val progKey = chapterProgressKey(bookId, chapterIndex)
            val rawCached = chapterProgressCache[progKey]
            val cached = if (rawCached != null && rawCached.contentHash == contentHash) {
                rawCached
            } else {
                if (rawCached != null) chapterProgressCache.remove(progKey)
                null
            }
            val savedParaIdx = (cached?.paragraphIndex ?: chapter.lastAudioParagraphIndex).coerceIn(0, maxParaIdx)

            val initialPara = when {
                explicitStartParagraph != null -> explicitStartParagraph.coerceIn(0, maxParaIdx)
                resumeSavedChapterProgress && savedParaIdx > 0 -> savedParaIdx
                else -> fallbackParagraph.coerceIn(0, maxParaIdx)
            }

            val currentBook = repository.getBookById(bookId)
            if (!isCurrentChapterLoad(version)) return@onSuccess
            if (currentBook == null) {
                _state.update { it.copy(isBuffering = false) }
                return@onSuccess
            }
            val totalChapters = currentBook.totalChapters

            val realtimeOverride = preferRealtimeOverrideBookChapter == (bookId to chapterIndex)
            val isMvEnabled = prefs.multiVoiceConfig.isEnabledForBook(bookId)
            // Tier 0: Verified Persistent Offline Package (zero network calls!)
            val offlinePkg = offlineAudioManager?.resolveReadyPackage(
                bookId = bookId,
                rawContent = chapter.content.orEmpty(),
                spokenContentHash = prepared.spokenContentFingerprint.orEmpty(),
                prefs = prefs,
                isMultiVoice = isMvEnabled,
                chapterTitle = chapter.title,
                chapterIndex = chapterIndex
            )
            if (!isCurrentChapterLoad(version)) return@onSuccess

            val resolvedAudio = if (offlinePkg == null && prefs.preferCloudChapterAudio && !realtimeOverride) {
                repository.resolveChapterAudio(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    forceCheckRemote = chapter.hasCloudAudio || currentBook.audioChaptersCount > 0
                )
            } else {
                null
            }
            if (!isCurrentChapterLoad(version)) return@onSuccess

            resetChapterPlayback()
            activeRawTitle = chapter.title
            activePreparedChapter = prepared
            activeChapterContentHash = contentHash
            activeSpokenContentHash = prepared.spokenContentFingerprint
            activeCleanupSignature = combinedConfigSignature(bookId, prefs.textCleanupConfig, prefs.pronunciationConfig, prefs.smartSegmentationConfig)
            lastCleanupConfig = prefs.textCleanupConfig
            lastPronunciationConfig = prefs.pronunciationConfig
            lastSegmentationConfig = prefs.smartSegmentationConfig

            _state.update {
                it.copy(
                    isActive = true,
                    bookId = currentBook.id,
                    bookTitle = currentBook.title,
                    bookAuthor = currentBook.author,
                    coverUrl = currentBook.coverUrl,
                    coverColorSeed = currentBook.coverColorSeed,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapter.title,
                    totalChapters = totalChapters,
                    paragraphs = paragraphs,
                    currentParagraphIndex = initialPara,
                    activeHighlightStart = 0,
                    activeHighlightEnd = paragraphs.getOrNull(initialPara)?.length ?: 0,
                    audioPositionMs = 0L,
                    audioDurationMs = chapter.audioDurationMs.coerceAtLeast(0L),
                    playbackMode = AudioPlaybackMode.TTS_STREAM,
                    isExactTimelineAligned = false,
                    activeSourceBadge = "",
                    isBuffering = prefs.preferCloudChapterAudio && prefs.isCloudApproved,
                    errorMessage = null,
                    filteredParagraphIndices = prepared.filteredRawIndices,
                    cleanupActive = prefs.textCleanupConfig.enabled,
                    cleanupFilteredCount = prepared.filteredParagraphCount,
                    pronunciationActive = prefs.pronunciationConfig.enabled,
                    pronunciationHitCount = countPronunciationHits(prepared),
                    segmentationActive = prefs.smartSegmentationConfig.enabled,
                    segmentationSegmentCount = prepared.utteranceSegments.size,
                    cloudAudioCleanupNotice = null
                )
            }

            if (offlinePkg != null) {
                activeOfflineChapter = offlinePkg
                val allCues = offlinePkg.allCues()
                val totalDur = offlinePkg.manifest.chunks.sumOf { it.estimatedDurationMs.coerceAtLeast(100L) }
                val timeline = ChapterTimelineAligner.buildTimeline(
                    chapterTitle = chapter.title,
                    paragraphs = paragraphs,
                    cues = allCues,
                    durationMs = totalDur
                )
                currentTimeline = timeline
                val startMs = if (explicitStartParagraph != null) {
                    timeline.segments.firstOrNull { it.paragraphIndex >= initialPara }?.startMs ?: 0L
                } else {
                    (cached?.positionMs ?: chapter.lastAudioPositionMs).coerceIn(0L, totalDur)
                }
                val startSeg = timeline.segments.lastOrNull { it.startMs <= startMs } ?: timeline.segments.firstOrNull()
                val initPara = startSeg?.paragraphIndex?.coerceIn(0, maxParaIdx) ?: initialPara
                val durations = offlinePkg.manifest.chunks.map { it.estimatedDurationMs.coerceAtLeast(100L) }.toLongArray()
                val (startChunkIdx, offsetInChunkMs) = EdgeChapterPlanner.locatePosition(durations, startMs)
                val initialSpeaker = if (isMvEnabled) resolveOfflineSpeakerName(offlinePkg.manifest, startChunkIdx) else null
                activeTimelineIdentity = "offline|${offlinePkg.entity.packageKey}"
                _state.update {
                    it.copy(
                        playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                        isCraftChapterAudio = false,
                        isExactTimelineAligned = allCues.isNotEmpty(),
                        currentParagraphIndex = initPara,
                        activeHighlightStart = startSeg?.charStartInParagraph ?: 0,
                        activeHighlightEnd = startSeg?.charEndInParagraph ?: (paragraphs.getOrNull(initPara)?.length ?: 0),
                        audioPositionMs = startMs,
                        audioDurationMs = totalDur,
                        isPlaying = autoStart,
                        isBuffering = false,
                        activeSourceBadge = if (isMvEnabled) "离线多角色听书（免流量）" else "离线听书（免流量）",
                        multiVoiceActive = isMvEnabled,
                        activeSpeakerName = initialSpeaker,
                        errorMessage = null
                    )
                }
                val intercepted = offlinePlaybackInterceptorForTest?.invoke(
                    chapterIndex,
                    offlinePkg.entity.packageKey,
                    offlinePkg.manifest.chunks,
                    startChunkIdx,
                    offsetInChunkMs
                ) == true
                if (intercepted || !isCurrentChapterLoad(version)) return@onSuccess
                if (autoStart) {
                    ensurePlaybackServiceStarted()
                    playOfflineChunk(offlinePkg, startChunkIdx, offsetInChunkMs, prefs.ttsSpeechRate, totalDur, version)
                }
                return@onSuccess
            }

            // Strictly reuse millisecond position ONLY when exact timeline identity matches
            // (in memory OR persisted in SQLite). Legacy null identity or cross-source/voice/tuning
            // mismatch recovers cleanly at original paragraphIndex with positionMs = 0.
            val expectedIdentity = computeTimelineIdentity(
                isCraft = resolvedAudio != null,
                rawHash = contentHash,
                spokenHash = prepared.spokenContentFingerprint,
                prefs = prefs,
                resolvedAudio = resolvedAudio,
                outputSignature = prepared.configSignature
            )
            activeOutputSignature = prepared.configSignature
            activeTimelineIdentity = expectedIdentity
            val compatiblePosMs = when {
                cached != null && cached.playbackSource == expectedIdentity ->
                    cached.positionMs.coerceAtLeast(0L)
                cached == null && !chapter.lastAudioSourceIdentity.isNullOrBlank() &&
                    chapter.lastAudioSourceIdentity == expectedIdentity ->
                    chapter.lastAudioPositionMs.coerceAtLeast(0L)
                else -> 0L
            }
            val resumePosMs = if (explicitStartParagraph == null && resumeSavedChapterProgress && compatiblePosMs > 0L) {
                compatiblePosMs
            } else {
                0L
            }
            _state.update { it.copy(audioPositionMs = resumePosMs) }
            if (!isCurrentChapterLoad(version)) return@onSuccess

            if (resolvedAudio != null && autoStart) {
                consecutiveFullyFilteredChapters = 0
                val notice = buildCloudAudioCleanupNotice(true, prefs.textCleanupConfig, prefs.pronunciationConfig, prefs.smartSegmentationConfig, prepared)
                _state.update { it.copy(cloudAudioCleanupNotice = notice) }
                startChapterAudioPlayback(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    chapterTitle = chapter.title,
                    totalChapters = totalChapters,
                    paragraphs = paragraphs,
                    startParagraph = initialPara,
                    savedPositionMs = resumePosMs,
                    explicitStartParagraph = explicitStartParagraph,
                    resolvedAudio = resolvedAudio,
                    prefs = prefs
                )
            } else if (autoStart && prepared.isEntireChapterFiltered) {
                handleEntireChapterFiltered(totalChapters, _state.value.sleepTimerMode)
            } else if (autoStart && prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY) {
                consecutiveFullyFilteredChapters = 0
                val speakPara = prepared.nearestSpeakableRawIndex(initialPara).coerceAtLeast(0)
                if (prefs.autoFallbackToSystemTts && onlineCircuitBreaker.shouldBypassOnline()) {
                    _state.update { it.copy(isBuffering = false, currentParagraphIndex = speakPara) }
                    playCurrentParagraph(forceSystemFallback = true)
                } else {
                    startEdgeChapterStreamingPlayback(
                        bookId = bookId,
                        chapterIndex = chapterIndex,
                        chapterTitle = prepared.spokenTitle,
                        rawParagraphs = paragraphs,
                        prepared = prepared,
                        startParagraph = speakPara,
                        savedPositionMs = resumePosMs,
                        explicitStartParagraph = if (speakPara != initialPara) speakPara else explicitStartParagraph,
                        prefs = prefs
                    )
                }
            } else {
                consecutiveFullyFilteredChapters = 0
                val speakPara = if (prepared.spokenItems.isNotEmpty()) {
                    prepared.nearestSpeakableRawIndex(initialPara).coerceAtLeast(0)
                } else {
                    initialPara
                }
                _state.update { it.copy(isBuffering = false, currentParagraphIndex = speakPara) }
                if (autoStart) {
                    playCurrentParagraph()
                }
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = err.message ?: "章节加载失败"
                )
            }
        }
    }

    private fun resetChapterPlayback() {
        activeSegmentIndex = -1
        activeMultiVoiceUtteranceIndex = -1
        activeMultiVoiceChapter = null
        currentTimeline = null
        activeResolvedAudio = null
        activeOfflineChapter = null
        lastSavedParagraph = -1
        lastSavedChapterSecond = -1L
    }

    private fun startChapterAudioPlayback(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        totalChapters: Int,
        paragraphs: List<String>,
        startParagraph: Int,
        savedPositionMs: Long,
        explicitStartParagraph: Int?,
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

        val safeSavedMs = if (savedPositionMs > 0L) {
            val totalDur = initialTimeline.totalDurationMs
            if (totalDur > 3_000L && savedPositionMs >= totalDur - 1_500L) 0L else savedPositionMs
        } else {
            0L
        }
        val startMs = when {
            explicitStartParagraph != null && explicitStartParagraph > 0 ->
                initialTimeline.startMsForParagraph(explicitStartParagraph)
            safeSavedMs > 0L -> safeSavedMs
            startParagraph > 0 -> initialTimeline.startMsForParagraph(startParagraph)
            else -> 0L
        }
        lastSavedChapterSecond = startMs / 1000L
        val initSeg = initialTimeline.findSegmentAt(startMs)
        val alignBadge = if (initialTimeline.isExactAligned) "精准时间轴" else "智能语速对齐"
        val modelShort = CloudTtsModels.shortBadge(resolvedAudio.ttsModel, resolvedAudio.ttsModelLabel, resolvedAudio.voiceLabel)
        val badge = "$modelShort · ${resolvedAudio.voiceLabel.ifBlank { "云端音轨" }} · $alignBadge"

        ensurePlaybackServiceStarted()
        startListeningTracker()

        _state.update {
            it.copy(
                playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                isCraftChapterAudio = true,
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
                        isCraftChapterAudio = false,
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

    private fun startEdgeChapterStreamingPlayback(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        rawParagraphs: List<String>,
        prepared: PreparedSpeechChapter,
        startParagraph: Int,
        savedPositionMs: Long,
        explicitStartParagraph: Int?,
        prefs: AppPreferences
    ) {
        activeResolvedAudio = null
        val spokenParagraphs = prepared.spokenParagraphsAligned
        val prosody = com.example.data.local.ResolvedEdgeProsody.resolve(
            styleName = prefs.edgeTtsStyle,
            styleIntensity = prefs.edgeTtsStyleIntensity,
            ratePercent = prefs.edgeTtsRatePercent,
            pitchHz = prefs.edgeTtsPitchHz,
            volumePercent = prefs.edgeTtsVolumePercent
        )
        val initialPlan = if (prepared.utteranceSegments.isNotEmpty()) {
            EdgeChapterPlanner.buildPlanFromSegments(
                segments = prepared.utteranceSegments,
                prosodyRatePercent = prosody.ratePercent,
                firstMaxChars = prefs.smartSegmentationConfig.firstChunkMaxChars,
                secondMaxChars = prefs.smartSegmentationConfig.secondChunkMaxChars,
                steadyMaxChars = prefs.smartSegmentationConfig.steadyChunkMaxChars
            )
        } else {
            EdgeChapterPlanner.buildPlan(spokenParagraphs, prosody.ratePercent)
        }
        if (initialPlan.isEmpty()) {
            handleEntireChapterFiltered(_state.value.totalChapters, _state.value.sleepTimerMode)
            return
        }
        val initialDurations = LongArray(initialPlan.size) { initialPlan[it].estimatedDurationMs }
        val initialStartMs = when {
            explicitStartParagraph != null && explicitStartParagraph > 0 ->
                EdgeChapterPlanner.estimateStartMsForParagraph(initialPlan, initialDurations, explicitStartParagraph)
            savedPositionMs > 0L -> savedPositionMs
            startParagraph > 0 ->
                EdgeChapterPlanner.estimateStartMsForParagraph(initialPlan, initialDurations, startParagraph)
            else -> 0L
        }
        val initialTotalDur = EdgeChapterPlanner.totalDurationMs(initialDurations)
        lastSavedChapterSecond = initialStartMs / 1000L

        ensurePlaybackServiceStarted()
        startListeningTracker()

        _state.update {
            it.copy(
                playbackMode = AudioPlaybackMode.CHAPTER_AUDIO,
                isCraftChapterAudio = false,
                isExactTimelineAligned = true,
                audioPositionMs = initialStartMs,
                audioDurationMs = initialTotalDur,
                activeSourceBadge = if (prefs.textCleanupConfig.enabled && prepared.hasAnyEffect) {
                    "微软 Edge 语音 · 已净化"
                } else {
                    "微软 Edge 语音 · 无缝秒级流式"
                },
                currentParagraphIndex = startParagraph.coerceIn(0, (rawParagraphs.size - 1).coerceAtLeast(0)),
                activeHighlightStart = 0,
                activeHighlightEnd = rawParagraphs.getOrNull(startParagraph)?.length ?: 0,
                isPlaying = true,
                isBuffering = true,
                errorMessage = null,
                cloudAudioCleanupNotice = null
            )
        }

        if (prefs.multiVoiceConfig.isEnabledForBook(bookId) && multiVoiceOrchestrator != null) {
            playCurrentParagraph()
            return
        }

        val intercepted = engineDispatchInterceptorForTest?.invoke(
            "EDGE_CHAPTER",
            chapterTitle,
            spokenParagraphs,
            startParagraph,
            prepared.configSignature
        ) == true
        if (intercepted) {
            _state.update { it.copy(isBuffering = false) }
            return
        }

        engineManager.startEdgeChapterSession(
            bookId = bookId,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            paragraphs = spokenParagraphs,
            prefs = prefs,
            initialPositionMs = initialStartMs,
            cleanupSignature = prepared.configSignature,
            segments = prepared.utteranceSegments,
            onTimelineUpdated = { aligned ->
                onlineCircuitBreaker.recordOnlineSuccess()
                currentTimeline = aligned
                val curPos = _state.value.audioPositionMs
                val seg = aligned.findSegmentAt(curPos)
                val route = engineManager.lastEdgeRouteLabel
                _state.update { cur ->
                    val paraIdx = seg?.paragraphIndex?.coerceIn(0, (cur.paragraphs.size - 1).coerceAtLeast(0))
                        ?: cur.currentParagraphIndex
                    val (hs, he) = if (seg != null) {
                        mapHighlightToRaw(paraIdx, seg.charStartInParagraph, seg.charEndInParagraph)
                    } else {
                        cur.activeHighlightStart to cur.activeHighlightEnd
                    }
                    cur.copy(
                        audioDurationMs = aligned.totalDurationMs.coerceAtLeast(1000L),
                        isExactTimelineAligned = aligned.isExactAligned,
                        activeSourceBadge = if (prefs.textCleanupConfig.enabled && prepared.hasAnyEffect) {
                            "微软 Edge 语音 · $route · 已净化"
                        } else {
                            "微软 Edge 语音 · $route"
                        },
                        currentParagraphIndex = paraIdx,
                        activeHighlightStart = hs,
                        activeHighlightEnd = he
                    )
                }
            },
            onPositionTick = { posMs, durMs ->
                handleChapterAudioTick(posMs, durMs)
            },
            onBufferingChanged = { buffering ->
                _state.update { it.copy(isBuffering = buffering) }
            },
            onChapterDone = {
                handleChapterAudioCompleted()
            },
            onError = { errMsg ->
                currentTimeline = null
                _state.update {
                    it.copy(
                        playbackMode = AudioPlaybackMode.TTS_STREAM,
                        isCraftChapterAudio = false,
                        isExactTimelineAligned = false
                    )
                }
                if (prefs.autoFallbackToSystemTts) {
                    onlineCircuitBreaker.recordOnlineFailure(isImmediateBreak = true)
                    playCurrentParagraph(forceSystemFallback = true)
                } else {
                    stopListeningTracker()
                    _state.update { it.copy(isPlaying = false, isBuffering = false, errorMessage = errMsg) }
                }
            }
        )
    }

    internal fun handleChapterAudioTick(posMs: Long, durMs: Long) {
        val timeline = currentTimeline ?: return
        val seg = timeline.findSegmentAt(posMs)
        val s = _state.value
        val effectiveDur = if (durMs > 0L) durMs else timeline.totalDurationMs
        val newPara = seg?.paragraphIndex?.coerceIn(0, (s.paragraphs.size - 1).coerceAtLeast(0)) ?: s.currentParagraphIndex
        val (hStart, hEnd) = if (seg != null) {
            mapHighlightToRaw(newPara, seg.charStartInParagraph, seg.charEndInParagraph)
        } else {
            0 to (s.paragraphs.getOrNull(newPara)?.length ?: 0)
        }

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
        val posSec = posMs / 1000L
        val sourceKey = activeTimelineIdentity ?: currentPlaybackSourceKey(isCraft = s.isCraftChapterAudio, spokenHash = activeSpokenContentHash)
        if (posSec != lastSavedChapterSecond) {
            lastSavedChapterSecond = posSec
            chapterProgressCache[chapterProgressKey(s.bookId, s.chapterIndex)] =
                CachedChapterProgress(posMs, newPara, activeChapterContentHash, activeSpokenContentHash, sourceKey)
            scope.launch {
                repository.saveChapterAudioProgress(
                    bookId = s.bookId,
                    chapterIndex = s.chapterIndex,
                    positionMs = posMs,
                    paragraphIndex = newPara,
                    sourceIdentity = sourceKey
                )
            }
        }
        if (newPara != lastSavedParagraph && (now - lastProgressSaveAt >= 3000L || lastSavedParagraph < 0)) {
            lastSavedParagraph = newPara
            lastProgressSaveAt = now
            scope.launch {
                repository.saveProgress(s.bookId, s.chapterIndex, newPara, scrollOffset = 0)
            }
        }
    }

    private fun handleChapterAudioCompleted() {
        val s = _state.value
        if (!s.isPlaying) return
        // Reset finished chapter progress to 0 so re-entering it later starts cleanly from the beginning
        persistCurrentChapterAudioProgress(resetToZero = true)
        if (s.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
            pause()
            _state.update { it.copy(sleepTimerMode = SleepTimerMode.OFF) }
        } else {
            nextChapter(saveOutgoingProgress = false)
        }
    }

    fun togglePlayPause() {
        if (activeChapterLoadJob?.isActive == true) {
            pause()
            return
        }
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        if (s.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    fun resume() {
        if (activeChapterLoadJob?.isActive == true) return
        val s = _state.value
        if (!s.isActive || s.isPlaying) return
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive) {
            ensurePlaybackServiceStarted()
            startListeningTracker()
            engineManager.resumeChapterAudio(s.speechRate)
            _state.update { it.copy(isPlaying = true, errorMessage = null) }
        } else if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO &&
            activeOfflineChapter != null && currentTimeline != null
        ) {
            // An audition used the same player. Reopen the saved chunk at its actual offset.
            ensurePlaybackServiceStarted()
            _state.update { it.copy(isPlaying = true, isBuffering = false, errorMessage = null) }
            seekAudioPosition(s.audioPositionMs)
        } else if (s.engineType == TtsEngineType.EDGE_TTS_PROXY && s.paragraphs.isNotEmpty()) {
            val myVersion = playbackLoadVersion.incrementAndGet()
            activeRuleReloadJob?.cancel()
            val snapshotBookId = s.bookId
            val snapshotChapterIndex = s.chapterIndex
            val snapshotPara = s.currentParagraphIndex
            val snapshotPosMs = s.audioPositionMs.coerceAtLeast(0L)
            activeRuleReloadJob = scope.launch {
                val prefs = repository.preferences.preferencesFlow.first()
                val prepared = activePreparedChapter ?: withContext(Dispatchers.Default) {
                    speechTextPipeline.prepareChapter(
                        rawTitle = activeRawTitle.ifBlank { s.chapterTitle },
                        rawParagraphs = s.paragraphs,
                        config = prefs.textCleanupConfig,
                        bookId = snapshotBookId,
                        pronunciationConfig = prefs.pronunciationConfig,
                        segmentationConfig = prefs.smartSegmentationConfig
                    )
                }
                if (myVersion != playbackLoadVersion.get() ||
                    !_state.value.isActive ||
                    _state.value.bookId != snapshotBookId ||
                    _state.value.chapterIndex != snapshotChapterIndex
                ) return@launch
                activePreparedChapter = prepared
                activeSpokenContentHash = prepared.spokenContentFingerprint
                activeOutputSignature = prepared.configSignature
                activeCleanupSignature = combinedConfigSignature(snapshotBookId, prefs.textCleanupConfig, prefs.pronunciationConfig, prefs.smartSegmentationConfig)
                val expectedIdentity = computeTimelineIdentity(
                    isCraft = false,
                    rawHash = activeChapterContentHash,
                    spokenHash = prepared.spokenContentFingerprint,
                    prefs = prefs,
                    outputSignature = prepared.configSignature
                )
                val safeSavedMs = if (activeTimelineIdentity == expectedIdentity) snapshotPosMs else 0L
                activeTimelineIdentity = expectedIdentity
                if (prepared.isEntireChapterFiltered) {
                    handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
                    return@launch
                }
                val startPara = prepared.nearestSpeakableRawIndex(snapshotPara).coerceAtLeast(0)
                if (prefs.autoFallbackToSystemTts && onlineCircuitBreaker.shouldBypassOnline()) {
                    _state.update { it.copy(currentParagraphIndex = startPara) }
                    playCurrentParagraph(forceSystemFallback = true)
                } else {
                    startEdgeChapterStreamingPlayback(
                        bookId = snapshotBookId,
                        chapterIndex = snapshotChapterIndex,
                        chapterTitle = prepared.spokenTitle,
                        rawParagraphs = s.paragraphs,
                        prepared = prepared,
                        startParagraph = startPara,
                        savedPositionMs = safeSavedMs,
                        explicitStartParagraph = if (safeSavedMs > 0L && startPara == snapshotPara) null else startPara,
                        prefs = prefs
                    )
                }
            }
        } else {
            playCurrentParagraph()
        }
    }

    fun pause() {
        // Resuming an active audio file reuses its callbacks; invalidate only replaced sessions.
        if (activeChapterLoadJob?.isActive == true ||
            !(_state.value.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive)
        ) {
            playbackLoadVersion.incrementAndGet()
        }
        cancelChapterLoad()
        activeRuleReloadJob?.cancel()
        segmentPauseJob?.cancel()
        val s = _state.value
        persistCurrentChapterAudioProgress()
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive) {
            engineManager.pauseChapterAudio()
        } else {
            engineManager.stopCurrent()
        }
        stopListeningTracker(exitedBook = false)
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
    }

    fun stopAndDismiss() {
        playbackLoadVersion.incrementAndGet()
        cancelChapterLoad()
        activeRuleReloadJob?.cancel()
        segmentPauseJob?.cancel()
        activeSegmentIndex = -1
        activeMultiVoiceUtteranceIndex = -1
        activeMultiVoiceChapter = null
        persistCurrentChapterAudioProgress()
        engineManager.stopCurrent()
        stopListeningTracker(exitedBook = true)
        cancelSleepTimer()
        activeOfflineChapter = null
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
        if (activeChapterLoadJob?.isActive == true) return
        val s = _state.value
        if (!s.isActive || s.paragraphs.isEmpty()) return
        playbackLoadVersion.incrementAndGet()
        segmentPauseJob?.cancel()
        activeSegmentIndex = -1
        activeMultiVoiceUtteranceIndex = -1
        val prepared = activePreparedChapter
        val requested = index.coerceIn(0, s.paragraphs.lastIndex)
        val safe = if (prepared != null && !s.isCraftChapterAudio && !prepared.isEntireChapterFiltered) {
            prepared.nearestSpeakableRawIndex(requested).coerceIn(0, s.paragraphs.lastIndex)
        } else {
            requested
        }

        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && engineManager.isChapterAudioActive) {
            val timeline = currentTimeline
            if (timeline != null) {
                val targetMs = timeline.startMsForParagraph(safe)
                if (activeOfflineChapter != null) {
                    if (!s.isPlaying) {
                        ensurePlaybackServiceStarted()
                        _state.update { it.copy(isPlaying = true) }
                    }
                    seekAudioPosition(targetMs)
                    return
                }
                val seg = timeline.findSegmentAt(targetMs)
                val (hs, he) = if (seg != null) {
                    mapHighlightToRaw(safe, seg.charStartInParagraph, seg.charEndInParagraph)
                } else {
                    0 to s.paragraphs[safe].length
                }
                _state.update {
                    it.copy(
                        currentParagraphIndex = safe,
                        audioPositionMs = targetMs,
                        activeHighlightStart = hs,
                        activeHighlightEnd = he,
                        errorMessage = null
                    )
                }
                engineManager.seekChapterAudio(targetMs)
                persistCurrentChapterAudioProgress()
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
        persistCurrentChapterAudioProgress()
        playCurrentParagraph()
    }

    fun seekAudioPosition(positionMs: Long) {
        if (activeChapterLoadJob?.isActive == true) return
        val s = _state.value
        if (!s.isActive || s.playbackMode != AudioPlaybackMode.CHAPTER_AUDIO) return
        val timeline = currentTimeline ?: return
        val clamped = positionMs.coerceIn(0L, timeline.totalDurationMs.coerceAtLeast(1L))
        val seg = timeline.findSegmentAt(clamped)
        val paraIdx = seg?.paragraphIndex?.coerceIn(0, (s.paragraphs.size - 1).coerceAtLeast(0)) ?: s.currentParagraphIndex
        val (hs, he) = if (seg != null) {
            mapHighlightToRaw(paraIdx, seg.charStartInParagraph, seg.charEndInParagraph)
        } else {
            0 to (s.paragraphs.getOrNull(paraIdx)?.length ?: 0)
        }
        _state.update {
            it.copy(
                audioPositionMs = clamped,
                currentParagraphIndex = paraIdx,
                activeHighlightStart = hs,
                activeHighlightEnd = he,
                errorMessage = null
            )
        }
        lastSavedChapterSecond = clamped / 1000L
        val offlinePkg = activeOfflineChapter
        if (offlinePkg != null) {
            if (!s.isPlaying) {
                // Seeking a paused book must never start a new chunk until Resume.
                engineManager.stopCurrent()
                persistCurrentChapterAudioProgress()
                return
            }
            val myVersion = playbackLoadVersion.incrementAndGet()
            val durations = offlinePkg.manifest.chunks.map { it.estimatedDurationMs.coerceAtLeast(100L) }.toLongArray()
            val (targetChunkIdx, offsetInChunk) = EdgeChapterPlanner.locatePosition(durations, clamped)
            val intercepted = offlinePlaybackInterceptorForTest?.invoke(
                s.chapterIndex,
                offlinePkg.entity.packageKey,
                offlinePkg.manifest.chunks,
                targetChunkIdx,
                offsetInChunk
            ) == true
            if (!intercepted) {
                playOfflineChunk(offlinePkg, targetChunkIdx, offsetInChunk, s.speechRate, timeline.totalDurationMs, myVersion)
            }
        } else {
            engineManager.seekChapterAudio(clamped)
        }
        persistCurrentChapterAudioProgress()
    }

    private fun resolveOfflineSpeakerName(
        manifest: com.example.audio.offline.OfflineAudioManifest,
        chunkIdx: Int
    ): String? {
        val json = manifest.multiVoiceRoleMapJson ?: return null
        return runCatching {
            val arr = org.json.JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optInt("chunkIndex", -1) == chunkIdx) {
                    val name = obj.optString("speakerName").trim()
                    if (name.isNotEmpty()) return@runCatching name
                }
            }
            null
        }.getOrNull()
    }

    private fun playOfflineChunk(
        offlinePkg: com.example.audio.offline.ResolvedOfflineChapter,
        chunkIdx: Int,
        offsetInChunkMs: Long,
        speechRate: Float,
        totalDurMs: Long,
        expectedVersion: Long = playbackLoadVersion.get()
    ) {
        if (expectedVersion != playbackLoadVersion.get()) return
        val chunks = offlinePkg.manifest.chunks
        if (chunkIdx !in chunks.indices) {
            handleChapterAudioCompleted()
            return
        }
        val durations = chunks.map { it.estimatedDurationMs.coerceAtLeast(100L) }.toLongArray()
        val file = runCatching { offlinePkg.chunkFile(chunkIdx) }.getOrNull()
        if (file == null || !file.exists()) {
            stopListeningTracker()
            _state.update { it.copy(isPlaying = false, isBuffering = false, errorMessage = "离线音频分块缺失，请前往离线听书修复") }
            return
        }
        val speakerName = if (_state.value.multiVoiceActive) {
            resolveOfflineSpeakerName(offlinePkg.manifest, chunkIdx)
        } else null
        if (!speakerName.isNullOrBlank()) {
            _state.update {
                it.copy(
                    activeSpeakerName = speakerName
                )
            }
        }
        startListeningTracker()
        engineManager.playChapterAudio(
            audioFile = file,
            startMs = offsetInChunkMs,
            speechRate = speechRate,
            onDurationReady = { },
            onPositionTick = { posMs, _ ->
                if (expectedVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@playChapterAudio
                val globalPos = EdgeChapterPlanner.chunkStartMs(durations, chunkIdx) + posMs
                handleChapterAudioTick(globalPos, totalDurMs)
            },
            onDone = {
                if (expectedVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@playChapterAudio
                if (chunkIdx + 1 < chunks.size) {
                    playOfflineChunk(offlinePkg, chunkIdx + 1, 0L, _state.value.speechRate, totalDurMs, expectedVersion)
                } else {
                    handleChapterAudioCompleted()
                }
            },
            onError = { err ->
                if (expectedVersion != playbackLoadVersion.get()) return@playChapterAudio
                stopListeningTracker()
                _state.update { it.copy(isPlaying = false, isBuffering = false, errorMessage = err) }
            }
        )
    }

    /**
     * Unified seek entry point invoked by system MediaSession / Honor MagicOS Control Center scrub bar.
     * Supports true millisecond scrubbing in CHAPTER_AUDIO mode and proportional paragraph scrubbing in TTS_STREAM mode.
     */
    fun seekFromMediaSession(positionMs: Long) {
        val s = _state.value
        if (!s.isActive) return
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && currentTimeline != null) {
            seekAudioPosition(positionMs)
            return
        }
        if (s.paragraphs.isNotEmpty()) {
            val targetIdx = (positionMs.coerceAtLeast(0L) / 10_000L)
                .toInt()
                .coerceIn(0, s.paragraphs.lastIndex)
            jumpToParagraph(targetIdx)
        }
    }

    fun setSpeechRateFromMediaSession(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3.0f)
        _state.update { it.copy(speechRate = clamped) }
        engineManager.updateSpeechRate(clamped)
        scope.launch {
            repository.preferences.updateTtsSettings(speechRate = clamped)
        }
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
        val prepared = activePreparedChapter
        val target = if (prepared != null && !s.isCraftChapterAudio && delta != 0) {
            if (delta > 0) {
                prepared.nextSpeakableRawIndex(s.currentParagraphIndex + 1)
                    .let { if (it < 0) s.paragraphs.size else it }
            } else {
                prepared.prevSpeakableRawIndex(s.currentParagraphIndex - 1)
            }
        } else {
            s.currentParagraphIndex + delta
        }
        when {
            target < 0 -> previousChapter()
            target >= s.paragraphs.size -> nextChapter()
            else -> jumpToParagraph(target)
        }
    }

    fun nextChapter(saveOutgoingProgress: Boolean = true) {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        val next = s.chapterIndex + 1
        if (s.totalChapters > 0 && next >= s.totalChapters) {
            pause()
            _state.update { it.copy(errorMessage = "已是最后一章") }
            return
        }
        selectChapter(s.bookId, next, saveOutgoingProgress)
    }

    fun previousChapter() {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        selectChapter(s.bookId, (s.chapterIndex - 1).coerceAtLeast(0))
    }

    fun jumpToChapter(chapterIndex: Int) {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        selectChapter(s.bookId, chapterIndex.coerceAtLeast(0))
    }

    private fun selectChapter(bookId: String, chapterIndex: Int, saveOutgoingProgress: Boolean = true) {
        onlineCircuitBreaker.onChapterBoundary()
        launchChapterLoad(saveOutgoingProgress) { version ->
            loadAndPlayChapter(version, bookId, chapterIndex)
        }
    }

    suspend fun getCurrentBookChapters(): List<com.example.data.local.ChapterEntity> {
        val s = _state.value
        val bookId = s.bookId
        if (bookId.isBlank()) return emptyList()
        persistCurrentChapterAudioProgress()
        return repository.getBookChapters(bookId).map { ch ->
            val cached = chapterProgressCache[chapterProgressKey(bookId, ch.chapterIndex)]
            if (cached != null) {
                ch.copy(
                    lastAudioPositionMs = cached.positionMs,
                    lastAudioParagraphIndex = cached.paragraphIndex
                )
            } else {
                ch
            }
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

    fun switchEngineAndReplay(
        engineType: TtsEngineType,
        neuralVoiceId: String? = null,
        systemVoice: String? = null,
        localModel: String? = null,
        localSpeaker: Int? = null
    ) {
        engineManager.stopAudition()
        onlineCircuitBreaker.reset()
        val myVersion = playbackLoadVersion.incrementAndGet()
        activeRuleReloadJob?.cancel()
        val prevState = _state.value
        val snapshotBookId = prevState.bookId
        val snapshotChapterIndex = prevState.chapterIndex
        val prevIdentity = activeTimelineIdentity
        val prevPosMs = prevState.audioPositionMs.coerceAtLeast(0L)
        activeRuleReloadJob = scope.launch {
            persistCurrentChapterAudioProgress()
            repository.preferences.updateTtsSettings(
                engineType = engineType,
                neuralVoiceId = neuralVoiceId,
                localNeuralModelId = localModel,
                localNeuralSpeakerId = localSpeaker,
                systemVoiceName = systemVoice
            )
            val s = _state.value
            val prefs = repository.preferences.preferencesFlow.first()
            if (myVersion != playbackLoadVersion.get() ||
                !s.isActive ||
                s.bookId != snapshotBookId ||
                s.chapterIndex != snapshotChapterIndex
            ) return@launch
            val wasPlaying = s.isPlaying

            segmentPauseJob?.cancel()
            engineManager.stopCurrent()
            invalidateMultiVoicePlanCache()
            activeOfflineChapter = null
            currentTimeline = null
            activeResolvedAudio = null

            if (wasPlaying && s.isActive && s.paragraphs.isNotEmpty()) {
                val prepared = activePreparedChapter ?: withContext(Dispatchers.Default) {
                    speechTextPipeline.prepareChapter(
                        rawTitle = activeRawTitle.ifBlank { s.chapterTitle },
                        rawParagraphs = s.paragraphs,
                        config = prefs.textCleanupConfig,
                        bookId = s.bookId,
                        pronunciationConfig = prefs.pronunciationConfig,
                        segmentationConfig = prefs.smartSegmentationConfig
                    )
                }
                if (myVersion != playbackLoadVersion.get() ||
                    !_state.value.isActive ||
                    _state.value.bookId != snapshotBookId ||
                    _state.value.chapterIndex != snapshotChapterIndex
                ) return@launch
                activePreparedChapter = prepared
                activeSpokenContentHash = prepared.spokenContentFingerprint
                activeOutputSignature = prepared.configSignature
                activeCleanupSignature = combinedConfigSignature(s.bookId, prefs.textCleanupConfig, prefs.pronunciationConfig, prefs.smartSegmentationConfig)
                val expectedIdentity = computeTimelineIdentity(
                    isCraft = false,
                    rawHash = activeChapterContentHash,
                    spokenHash = prepared.spokenContentFingerprint,
                    prefs = prefs,
                    outputSignature = prepared.configSignature
                )
                val safeResumeMs = if (prevIdentity == expectedIdentity) prevPosMs else 0L
                activeTimelineIdentity = expectedIdentity
                if (prepared.isEntireChapterFiltered) {
                    handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
                    return@launch
                }
                val startPara = prepared.nearestSpeakableRawIndex(s.currentParagraphIndex).coerceAtLeast(0)
                if (engineType == TtsEngineType.EDGE_TTS_PROXY) {
                    startEdgeChapterStreamingPlayback(
                        bookId = s.bookId,
                        chapterIndex = s.chapterIndex,
                        chapterTitle = prepared.spokenTitle,
                        rawParagraphs = s.paragraphs,
                        prepared = prepared,
                        startParagraph = startPara,
                        savedPositionMs = safeResumeMs,
                        explicitStartParagraph = if (safeResumeMs > 0L && startPara == s.currentParagraphIndex) null else startPara,
                        prefs = prefs
                    )
                } else {
                    _state.update {
                        it.copy(
                            playbackMode = AudioPlaybackMode.TTS_STREAM,
                            isCraftChapterAudio = false,
                            isExactTimelineAligned = false,
                            activeSourceBadge = "",
                            audioPositionMs = 0L,
                            currentParagraphIndex = startPara
                        )
                    }
                    playCurrentParagraph()
                }
            } else {
                activeTimelineIdentity = null
                _state.update {
                    it.copy(
                        playbackMode = AudioPlaybackMode.TTS_STREAM,
                        isCraftChapterAudio = false,
                        isExactTimelineAligned = false,
                        activeSourceBadge = "",
                        audioPositionMs = 0L
                    )
                }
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
        val craftState = when {
            s.chapterIndex in snap.localCachedIndices -> ChapterCraftAudioState.READY_LOCAL
            s.chapterIndex in snap.cloudAudioIndices -> ChapterCraftAudioState.CLOUD_ONLY
            else -> ChapterCraftAudioState.NOT_CRAFTED
        }
        val rawVoice = snap.chapterVoiceLabels[s.chapterIndex]
            ?.takeIf { it.isNotBlank() }
            ?: chapter?.audioVoiceLabel?.takeIf { it.isNotBlank() }
        val defaultOpt = CloudTtsModels.optionFor(prefs.cloudTtsModel)
        val voiceLabel = rawVoice ?: defaultOpt.defaultVoiceLabel
        val resolvedModelId = if (craftState == ChapterCraftAudioState.NOT_CRAFTED) {
            defaultOpt.id
        } else {
            snap.chapterModelIds[s.chapterIndex]
                ?: CloudTtsModels.normalizeModelId(chapter?.audioTtsModel, voiceLabel = rawVoice)
        }
        val resolvedModelLabel = if (craftState == ChapterCraftAudioState.NOT_CRAFTED) {
            defaultOpt.label
        } else {
            snap.chapterModelLabels[s.chapterIndex]
                ?: CloudTtsModels.fullLabel(chapter?.audioTtsModel, chapter?.audioTtsModelLabel, rawVoice)
        }
        return ChapterCraftInfo(
            state = craftState,
            voiceLabel = voiceLabel,
            ttsModelId = resolvedModelId,
            ttsModelLabel = resolvedModelLabel,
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

    /**
     * Switches the current chapter from cloud craft audio to real-time TTS with active cleanup rules,
     * WITHOUT deleting or mutating any local or remote cloud audio assets.
     */
    fun switchToRealtimeCleanupPlayback(replayNow: Boolean = true) {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank() || s.paragraphs.isEmpty()) return
        val myVersion = playbackLoadVersion.incrementAndGet()
        activeRuleReloadJob?.cancel()
        activeMultiVoiceUtteranceIndex = -1
        activeMultiVoiceChapter = null
        val snapshotBookId = s.bookId
        val snapshotChapterIndex = s.chapterIndex
        preferRealtimeOverrideBookChapter = snapshotBookId to snapshotChapterIndex
        engineManager.stopCurrent()
        currentTimeline = null
        activeResolvedAudio = null
        activeTimelineIdentity = null
        _state.update {
            it.copy(
                playbackMode = AudioPlaybackMode.TTS_STREAM,
                isCraftChapterAudio = false,
                isExactTimelineAligned = false,
                audioPositionMs = 0L,
                cloudAudioCleanupNotice = null,
                activeSourceBadge = "已切实时朗读",
                errorMessage = null
            )
        }
        if (!replayNow) return
        activeRuleReloadJob = scope.launch {
            val prefs = repository.preferences.preferencesFlow.first()
            val prepared = prepareChapterWithFullConfigs(
                rawTitle = activeRawTitle.ifBlank { s.chapterTitle },
                rawParagraphs = s.paragraphs,
                bookId = snapshotBookId,
                prefs = prefs
            )
            if (myVersion != playbackLoadVersion.get() ||
                !_state.value.isActive ||
                _state.value.bookId != snapshotBookId ||
                _state.value.chapterIndex != snapshotChapterIndex
            ) return@launch
            activePreparedChapter = prepared
            activeSpokenContentHash = prepared.spokenContentFingerprint
            activeOutputSignature = prepared.configSignature
            activeCleanupSignature = combinedConfigSignature(
                snapshotBookId,
                prefs.textCleanupConfig,
                prefs.pronunciationConfig,
                prefs.smartSegmentationConfig
            )
            activeOutputSignature = prepared.configSignature
            activeCleanupSignature = combinedConfigSignature(snapshotBookId, prefs.textCleanupConfig, prefs.pronunciationConfig)
            activeTimelineIdentity = computeTimelineIdentity(
                isCraft = false,
                rawHash = activeChapterContentHash,
                spokenHash = prepared.spokenContentFingerprint,
                prefs = prefs,
                outputSignature = prepared.configSignature
            )
            if (prepared.isEntireChapterFiltered) {
                handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
                return@launch
            }
            val startPara = prepared.nearestSpeakableRawIndex(s.currentParagraphIndex).coerceAtLeast(0)
            _state.update {
                it.copy(
                    currentParagraphIndex = startPara,
                    filteredParagraphIndices = prepared.filteredRawIndices,
                    cleanupActive = prefs.textCleanupConfig.enabled,
                    cleanupFilteredCount = prepared.filteredParagraphCount,
                    pronunciationActive = prefs.pronunciationConfig.enabled,
                    pronunciationHitCount = countPronunciationHits(prepared)
                )
            }
            if (prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY) {
                if (prefs.autoFallbackToSystemTts && onlineCircuitBreaker.shouldBypassOnline()) {
                    playCurrentParagraph(forceSystemFallback = true)
                } else {
                    startEdgeChapterStreamingPlayback(
                        bookId = snapshotBookId,
                        chapterIndex = snapshotChapterIndex,
                        chapterTitle = prepared.spokenTitle,
                        rawParagraphs = s.paragraphs,
                        prepared = prepared,
                        startParagraph = startPara,
                        savedPositionMs = 0L,
                        explicitStartParagraph = startPara,
                        prefs = prefs
                    )
                }
            } else {
                playCurrentParagraph()
            }
        }
    }

    fun switchToChapterCraftAudio(onComplete: (Boolean) -> Unit = {}) {
        val s = _state.value
        if (s.bookId.isBlank()) {
            onComplete(false)
            return
        }
        val myVersion = playbackLoadVersion.incrementAndGet()
        activeRuleReloadJob?.cancel()
        val snapshotBookId = s.bookId
        val snapshotChapterIndex = s.chapterIndex
        preferRealtimeOverrideBookChapter = null
        activeRuleReloadJob = scope.launch {
            repository.preferences.updateTtsSettings(preferCloudChapterAudio = true)
            val prefs = repository.preferences.preferencesFlow.first()
            val resolved = repository.resolveChapterAudio(
                bookId = snapshotBookId,
                chapterIndex = snapshotChapterIndex,
                forceCheckRemote = false
            )
            if (myVersion != playbackLoadVersion.get() ||
                !_state.value.isActive ||
                _state.value.bookId != snapshotBookId ||
                _state.value.chapterIndex != snapshotChapterIndex
            ) {
                onComplete(false)
                return@launch
            }
            if (resolved != null) {
                engineManager.stopCurrent()
                val expectedCraftIdentity = computeTimelineIdentity(
                    isCraft = true,
                    rawHash = activeChapterContentHash,
                    spokenHash = activeSpokenContentHash,
                    prefs = prefs,
                    resolvedAudio = resolved
                )
                activeTimelineIdentity = expectedCraftIdentity
                val key = chapterProgressKey(snapshotBookId, snapshotChapterIndex)
                val cachedPos = chapterProgressCache[key]
                    ?.takeIf { it.playbackSource == expectedCraftIdentity }
                    ?.positionMs ?: 0L
                val notice = activePreparedChapter?.let {
                    buildCloudAudioCleanupNotice(true, prefs.textCleanupConfig, prefs.pronunciationConfig, prefs.smartSegmentationConfig, it)
                }
                _state.update { it.copy(cloudAudioCleanupNotice = notice) }
                startChapterAudioPlayback(
                    bookId = snapshotBookId,
                    chapterIndex = snapshotChapterIndex,
                    chapterTitle = s.chapterTitle,
                    totalChapters = s.totalChapters,
                    paragraphs = s.paragraphs,
                    startParagraph = s.currentParagraphIndex,
                    savedPositionMs = cachedPos,
                    explicitStartParagraph = if (cachedPos > 0L) null else s.currentParagraphIndex,
                    resolvedAudio = resolved,
                    prefs = prefs
                )
                onComplete(true)
            } else {
                onComplete(false)
            }
        }
    }

    /**
     * Invoked by [TtsPlaybackService] when device network connectivity is restored.
     * Clears any active online TTS circuit-breaker cooldown so playback automatically recovers
     * to the configured online engine on the next paragraph/chapter boundary.
     */
    fun onNetworkRestored(): Boolean {
        val recovered = onlineCircuitBreaker.onNetworkAvailable()
        if (recovered && _state.value.activeSourceBadge.contains("弱网保护")) {
            _state.update { it.copy(activeSourceBadge = "网络已恢复 · 即将切回在线语音") }
        }
        return recovered
    }

    fun updateSpeechRate(rate: Float) {
        val rounded = (Math.round(rate * 10f) / 10f).coerceIn(0.5f, 3.0f)
        scope.launch {
            repository.preferences.updateTtsSettings(speechRate = rounded)
        }
    }

    fun updateEdgeVoiceTuning(
        style: String? = null,
        styleIntensity: Float? = null,
        ratePercent: Int? = null,
        pitchHz: Int? = null,
        volumePercent: Int? = null,
        replayNow: Boolean = true
    ) {
        onlineCircuitBreaker.reset()
        val myVersion = playbackLoadVersion.incrementAndGet()
        activeRuleReloadJob?.cancel()
        val prevState = _state.value
        val snapshotBookId = prevState.bookId
        val snapshotChapterIndex = prevState.chapterIndex
        val prevIdentity = activeTimelineIdentity
        val prevPosMs = prevState.audioPositionMs.coerceAtLeast(0L)
        activeRuleReloadJob = scope.launch {
            persistCurrentChapterAudioProgress()
            repository.preferences.updateTtsSettings(
                edgeTtsStyle = style,
                edgeTtsStyleIntensity = styleIntensity,
                edgeTtsRatePercent = ratePercent,
                edgeTtsPitchHz = pitchHz,
                edgeTtsVolumePercent = volumePercent
            )
            val s = _state.value
            val prefs = repository.preferences.preferencesFlow.first()
            if (myVersion != playbackLoadVersion.get() ||
                !s.isActive ||
                s.bookId != snapshotBookId ||
                s.chapterIndex != snapshotChapterIndex
            ) return@launch
            if (replayNow && s.isPlaying && !s.isCraftChapterAudio) {
                if (s.engineType == TtsEngineType.EDGE_TTS_PROXY && s.paragraphs.isNotEmpty()) {
                    val prepared = activePreparedChapter ?: prepareChapterWithFullConfigs(
                        rawTitle = activeRawTitle.ifBlank { s.chapterTitle },
                        rawParagraphs = s.paragraphs,
                        bookId = s.bookId,
                        prefs = prefs
                    )
                    if (myVersion != playbackLoadVersion.get() ||
                        !_state.value.isActive ||
                        _state.value.bookId != snapshotBookId ||
                        _state.value.chapterIndex != snapshotChapterIndex
                    ) return@launch
                    activePreparedChapter = prepared
                    activeSpokenContentHash = prepared.spokenContentFingerprint
                    activeOutputSignature = prepared.configSignature
                    activeCleanupSignature = combinedConfigSignature(
                        s.bookId,
                        prefs.textCleanupConfig,
                        prefs.pronunciationConfig,
                        prefs.smartSegmentationConfig
                    )
                    val expectedIdentity = computeTimelineIdentity(
                        isCraft = false,
                        rawHash = activeChapterContentHash,
                        spokenHash = prepared.spokenContentFingerprint,
                        prefs = prefs,
                        outputSignature = prepared.configSignature
                    )
                    val safeSavedMs = if (prevIdentity == expectedIdentity) prevPosMs else 0L
                    activeTimelineIdentity = expectedIdentity
                    if (prepared.isEntireChapterFiltered) {
                        handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
                        return@launch
                    }
                    val startPara = prepared.nearestSpeakableRawIndex(s.currentParagraphIndex).coerceAtLeast(0)
                    startEdgeChapterStreamingPlayback(
                        bookId = s.bookId,
                        chapterIndex = s.chapterIndex,
                        chapterTitle = prepared.spokenTitle,
                        rawParagraphs = s.paragraphs,
                        prepared = prepared,
                        startParagraph = startPara,
                        savedPositionMs = safeSavedMs,
                        explicitStartParagraph = if (safeSavedMs > 0L && startPara == s.currentParagraphIndex) null else startPara,
                        prefs = prefs
                    )
                } else if (s.engineType == TtsEngineType.AZURE_SPEECH) {
                    playCurrentParagraph()
                }
            }
        }
    }

    fun resetEdgeVoiceTuning(replayNow: Boolean = true) {
        updateEdgeVoiceTuning(
            style = EdgeTtsStylePreset.DEFAULT.name,
            styleIntensity = 1.0f,
            ratePercent = 0,
            pitchHz = 0,
            volumePercent = 0,
            replayNow = replayNow
        )
    }

    fun invalidateMultiVoicePlanCache() {
        activeMultiVoiceChapter = null
        activeMultiVoiceUtteranceIndex = -1
    }

    fun switchToSingleVoice() {
        val s = _state.value
        if (!s.isActive || s.bookId.isBlank()) return
        launchChapterLoad { version ->
            val prefs = repository.preferences.preferencesFlow.first()
            if (!isCurrentChapterLoad(version)) return@launchChapterLoad
            val curCfg = prefs.multiVoiceConfig
            repository.preferences.updateMultiVoiceConfig(curCfg.withBookEnabled(s.bookId, false))
            if (!isCurrentChapterLoad(version)) return@launchChapterLoad
            _state.update { it.copy(multiVoiceActive = false, activeSpeakerName = null) }
            loadAndPlayChapter(
                version = version,
                bookId = s.bookId,
                requestedChapterIndex = s.chapterIndex,
                explicitStartParagraph = s.currentParagraphIndex,
                autoStart = s.isPlaying,
                resumeSavedChapterProgress = false
            )
        }
    }

    private fun playCurrentParagraph(forceSystemFallback: Boolean = false, explicitUtteranceIndex: Int? = null) {
        val s = _state.value
        if (s.paragraphs.isEmpty()) return
        val prepared = activePreparedChapter
        if (prepared != null && prepared.isEntireChapterFiltered) {
            handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
            return
        }
        val requestedIdx = s.currentParagraphIndex.coerceIn(0, s.paragraphs.lastIndex)
        val idx = if (prepared != null) {
            prepared.nearestSpeakableRawIndex(requestedIdx).let {
                if (it < 0) {
                    handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
                    return
                }
                it
            }
        } else {
            requestedIdx
        }
        val rawText = s.paragraphs[idx]
        val segments = prepared?.utteranceSegments.orEmpty()
        val activeSeg = if (segments.isNotEmpty()) {
            val resolvedSegIdx = when {
                !forceSystemFallback &&
                    activeSegmentIndex in segments.indices &&
                    segments[activeSegmentIndex].rawParagraphIndex == idx -> activeSegmentIndex
                s.activeHighlightStart > 0 -> {
                    // When falling back mid-paragraph from Edge -> System, pick the segment covering activeHighlightStart
                    segments.indexOfFirst {
                        it.rawParagraphIndex == idx &&
                            s.activeHighlightStart in it.rawStartInParagraph until it.rawEndInParagraph.coerceAtLeast(it.rawStartInParagraph + 1)
                    }.takeIf { it >= 0 }
                        ?: segments.indexOfFirst { it.rawParagraphIndex >= idx }.takeIf { it >= 0 }
                        ?: 0
                }
                else -> segments.indexOfFirst { it.rawParagraphIndex >= idx }.takeIf { it >= 0 } ?: 0
            }
            activeSegmentIndex = resolvedSegIdx
            segments[resolvedSegIdx]
        } else {
            activeSegmentIndex = -1
            null
        }
        if (activeSeg != null && activeSeg.text.isBlank()) {
            val nextNonBlank = segments.indices.firstOrNull { it > activeSegmentIndex && segments[it].text.isNotBlank() }
            if (nextNonBlank != null) {
                activeSegmentIndex = nextNonBlank
                _state.update { it.copy(currentParagraphIndex = segments[nextNonBlank].rawParagraphIndex) }
                playCurrentParagraph(forceSystemFallback)
            } else {
                handleParagraphCompleted()
            }
            return
        }
        val spokenText = activeSeg?.text?.takeIf { it.isNotBlank() }
            ?: prepared?.spokenTextAt(idx)?.takeIf { it.isNotBlank() }
            ?: run {
                val nextIdx = prepared?.nextSpeakableRawIndex(idx + 1) ?: -1
                if (nextIdx >= 0 && nextIdx < s.paragraphs.size) {
                    _state.update { it.copy(currentParagraphIndex = nextIdx) }
                    playCurrentParagraph(forceSystemFallback)
                } else {
                    handleEntireChapterFiltered(s.totalChapters, s.sleepTimerMode)
                }
                return
            }
        val lookahead = if (activeSeg != null) {
            segments.drop(activeSegmentIndex + 1).take(3).map { it.text }.filter { it.isNotBlank() }
        } else {
            prepared?.nextSpeakableTexts(idx, 3) ?: s.paragraphs.drop(idx + 1).take(3)
        }
        val hlStart = activeSeg?.rawStartInParagraph?.coerceIn(0, rawText.length) ?: 0
        val hlEnd = activeSeg?.rawEndInParagraph?.coerceIn(hlStart, rawText.length) ?: rawText.length

        ensurePlaybackServiceStarted()
        _state.update {
            it.copy(
                playbackMode = AudioPlaybackMode.TTS_STREAM,
                isCraftChapterAudio = false,
                currentParagraphIndex = idx,
                activeHighlightStart = hlStart,
                activeHighlightEnd = hlEnd,
                isPlaying = true,
                errorMessage = null
            )
        }
        startListeningTracker()
        val requestVersion = playbackLoadVersion.get()

        scope.launch {
            if (requestVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@launch
            repository.saveProgress(s.bookId, s.chapterIndex, idx, scrollOffset = 0)
            if (requestVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@launch
            val key = chapterProgressKey(s.bookId, s.chapterIndex)
            val keepPosMs = chapterProgressCache[key]
                ?.takeIf {
                    it.contentHash == activeChapterContentHash && it.spokenContentHash == activeSpokenContentHash
                }?.positionMs ?: 0L
            chapterProgressCache[key] = CachedChapterProgress(keepPosMs, idx, activeChapterContentHash, activeSpokenContentHash)
            repository.saveChapterAudioProgress(s.bookId, s.chapterIndex, keepPosMs, idx)
            val prefs = repository.preferences.preferencesFlow.first()
            if (requestVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@launch
            val isOfflineEngine = prefs.ttsEngineType == TtsEngineType.SYSTEM_TTS ||
                prefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS
            val circuitOpen = !forceSystemFallback &&
                prefs.autoFallbackToSystemTts &&
                !isOfflineEngine &&
                onlineCircuitBreaker.shouldBypassOnline()
            val useSystemFallback = forceSystemFallback || circuitOpen
            val cleanupTag = if (prefs.textCleanupConfig.enabled && prepared?.hasAnyEffect == true) " · 已净化" else ""
            val badge = when {
                circuitOpen -> "弱网保护 · 系统语音续播$cleanupTag"
                forceSystemFallback -> "在线接口异常 · 已切系统语音兜底$cleanupTag"
                prefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS -> {
                    val mTag = if (prefs.localNeuralModelId == com.example.audio.localneural.LocalNeuralModelCatalog.KOKORO_V1_1_ID) "Kokoro 高清" else "内置 VITS"
                    "$mTag · 本地朗读$cleanupTag"
                }
                prefs.ttsEngineType == TtsEngineType.CUSTOM_HTTP -> "${prefs.customTtsName.ifBlank { "自定义 HTTP TTS" }}$cleanupTag"
                prefs.ttsEngineType == TtsEngineType.EDGE_TTS_PROXY -> "微软 Edge 官方语音$cleanupTag"
                prefs.ttsEngineType == TtsEngineType.AZURE_SPEECH -> "Azure 神经语音$cleanupTag"
                else -> "本地系统语音$cleanupTag"
            }
            _state.update { it.copy(activeSourceBadge = badge) }

            val mvEnabled = prefs.multiVoiceConfig.isEnabledForBook(s.bookId)
            val mvOrch = multiVoiceOrchestrator
            if (mvEnabled && mvOrch != null && !useSystemFallback) {
                val myVersion = requestVersion
                val mvHash = activeChapterContentHash.orEmpty()
                val mvPlan = activeMultiVoiceChapter?.takeIf {
                    it.bookId == s.bookId && it.chapterHash == mvHash
                } ?: mvOrch.prepareChapterPlan(
                    bookId = s.bookId,
                    rawTitle = activeRawTitle.ifBlank { s.chapterTitle },
                    rawParagraphs = s.paragraphs,
                    chapterHash = mvHash,
                    prefs = prefs
                )
                if (myVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@launch
                activeMultiVoiceChapter = mvPlan
                if (mvPlan.utterances.isNotEmpty()) {
                    val uIdx = when {
                        explicitUtteranceIndex != null && explicitUtteranceIndex in mvPlan.utterances.indices -> explicitUtteranceIndex
                        activeMultiVoiceUtteranceIndex in mvPlan.utterances.indices &&
                            mvPlan.utterances[activeMultiVoiceUtteranceIndex].segment.rawParagraphIndex == idx -> activeMultiVoiceUtteranceIndex
                        else -> mvPlan.utterances.indexOfFirst { it.segment.rawParagraphIndex >= idx }.coerceAtLeast(0)
                    }
                    activeMultiVoiceUtteranceIndex = uIdx
                    val utt = mvPlan.utterances[uIdx]
                    val rawP = s.paragraphs.getOrNull(utt.segment.rawParagraphIndex).orEmpty()
                    val hlS = utt.segment.rawStartInParagraph.coerceIn(0, rawP.length)
                    val hlE = utt.segment.rawEndInParagraph.coerceIn(hlS, rawP.length)
                    _state.update {
                        it.copy(
                            playbackMode = AudioPlaybackMode.TTS_STREAM,
                            isCraftChapterAudio = false,
                            multiVoiceActive = true,
                            activeSpeakerName = utt.speakerName,
                            currentParagraphIndex = utt.segment.rawParagraphIndex,
                            activeHighlightStart = hlS,
                            activeHighlightEnd = hlE,
                            activeSourceBadge = "多角色 · ${utt.speakerName}",
                            isPlaying = true,
                            isBuffering = false,
                            errorMessage = null
                        )
                    }
                    val intercepted = multiVoiceDispatchInterceptorForTest?.invoke(
                        utt.speakerName,
                        utt.voiceId,
                        utt.segment.text,
                        utt.segment.rawParagraphIndex,
                        hlS,
                        hlE
                    ) == true
                    if (intercepted) return@launch
                    val nextLookahead = mvPlan.utterances.asSequence().drop(uIdx + 1).take(2)
                        .takeWhile { it.voiceId == utt.voiceId }.map { it.segment.text }.toList()
                    engineManager.speakParagraph(
                        text = utt.segment.text,
                        lookaheadParagraphs = nextLookahead,
                        prefs = prefs,
                        voiceIdOverride = utt.voiceId,
                        onBufferingChanged = { b -> _state.update { it.copy(isBuffering = b) } },
                        onDone = {
                            if (myVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@speakParagraph
                            if (uIdx + 1 < mvPlan.utterances.size) {
                                val nextIdx = uIdx + 1
                                val pauseMs = utt.segment.pauseAfterMs.coerceAtLeast(0)
                                if (pauseMs > 0) {
                                    segmentPauseJob?.cancel()
                                    segmentPauseJob = scope.launch {
                                        kotlinx.coroutines.delay(pauseMs.toLong())
                                        if (myVersion == playbackLoadVersion.get() && _state.value.isPlaying) {
                                            activeMultiVoiceUtteranceIndex = nextIdx
                                            playCurrentParagraph(explicitUtteranceIndex = nextIdx)
                                        }
                                    }
                                } else {
                                    activeMultiVoiceUtteranceIndex = nextIdx
                                    playCurrentParagraph(explicitUtteranceIndex = nextIdx)
                                }
                            } else {
                                activeMultiVoiceUtteranceIndex = -1
                                handleChapterAudioCompleted()
                            }
                        },
                        onError = { msg ->
                            if (myVersion != playbackLoadVersion.get()) return@speakParagraph
                            stopListeningTracker()
                            _state.update { it.copy(isPlaying = false, isBuffering = false, errorMessage = msg) }
                        }
                    )
                    return@launch
                }
            }

            val intercepted = engineDispatchInterceptorForTest?.invoke(
                if (useSystemFallback) "SYSTEM_TTS" else prefs.ttsEngineType.name,
                activeRawTitle.ifBlank { s.chapterTitle },
                listOf(spokenText),
                idx,
                prepared?.configSignature.orEmpty()
            ) == true
            if (intercepted) {
                _state.update { it.copy(isBuffering = false) }
                return@launch
            }

            engineManager.speakParagraph(
                text = spokenText,
                lookaheadParagraphs = lookahead,
                prefs = prefs,
                forceEngineOverride = if (useSystemFallback) TtsEngineType.SYSTEM_TTS else null,
                onBufferingChanged = { buffering ->
                    _state.update { it.copy(isBuffering = buffering) }
                },
                onDone = {
                    if (requestVersion != playbackLoadVersion.get() || !_state.value.isPlaying) return@speakParagraph
                    if (!useSystemFallback && !isOfflineEngine) {
                        onlineCircuitBreaker.recordOnlineSuccess()
                    }
                    handleParagraphCompleted()
                },
                onError = { msg ->
                    if (requestVersion != playbackLoadVersion.get()) return@speakParagraph
                    // Tier 3 Seamless Auto-Fallback to System TTS with circuit breaker cooldown
                    val shouldFallback = !useSystemFallback &&
                        prefs.autoFallbackToSystemTts &&
                        !isOfflineEngine
                    if (shouldFallback) {
                        onlineCircuitBreaker.recordOnlineFailure()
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
        val prepared = activePreparedChapter
        val segments = prepared?.utteranceSegments.orEmpty()
        if (segments.isNotEmpty() && !s.isCraftChapterAudio && activeSegmentIndex in segments.indices) {
            val finishedSeg = segments[activeSegmentIndex]
            val nextSegIdx = activeSegmentIndex + 1
            if (nextSegIdx < segments.size) {
                val nextSeg = segments[nextSegIdx]
                val pauseMs = finishedSeg.pauseAfterMs.coerceIn(0, 1200).toLong()
                // Advance activeSegmentIndex & state BEFORE awaiting inter-segment pause so pausing
                // during the wait and resuming starts cleanly at nextSeg (never replaying finishedSeg).
                activeSegmentIndex = nextSegIdx
                val nextRawPara = s.paragraphs.getOrNull(nextSeg.rawParagraphIndex).orEmpty()
                val nextHlStart = nextSeg.rawStartInParagraph.coerceIn(0, nextRawPara.length)
                val nextHlEnd = nextSeg.rawEndInParagraph.coerceIn(nextHlStart, nextRawPara.length)
                _state.update {
                    it.copy(
                        currentParagraphIndex = nextSeg.rawParagraphIndex,
                        activeHighlightStart = nextHlStart,
                        activeHighlightEnd = nextHlEnd
                    )
                }
                val mySpokenHash = activeSpokenContentHash
                val myOutputSig = activeOutputSignature
                if (pauseMs > 0L) {
                    segmentPauseJob?.cancel()
                    segmentPauseJob = scope.launch {
                        val customDelay = pauseDelayForTest
                        if (customDelay != null) {
                            customDelay(pauseMs)
                        } else {
                            delay(pauseMs)
                        }
                        if (!_state.value.isPlaying) return@launch
                        if (activeSpokenContentHash != mySpokenHash || activeOutputSignature != myOutputSig) return@launch
                        playCurrentParagraph()
                    }
                } else {
                    playCurrentParagraph()
                }
                return
            }
        }
        val nextIdx = if (prepared != null && !s.isCraftChapterAudio) {
            prepared.nextSpeakableRawIndex(s.currentParagraphIndex + 1)
                .let { if (it < 0) s.paragraphs.size else it }
        } else {
            s.currentParagraphIndex + 1
        }
        activeSegmentIndex = -1
        if (nextIdx < s.paragraphs.size) {
            _state.update { it.copy(currentParagraphIndex = nextIdx) }
            playCurrentParagraph()
        } else {
            if (s.sleepTimerMode == SleepTimerMode.END_OF_CHAPTER) {
                persistCurrentChapterAudioProgress(resetToZero = true)
                pause()
                _state.update { it.copy(sleepTimerMode = SleepTimerMode.OFF) }
            } else {
                persistCurrentChapterAudioProgress(resetToZero = true)
                nextChapter(saveOutgoingProgress = false)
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
