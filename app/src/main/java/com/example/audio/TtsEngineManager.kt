package com.example.audio

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.audio.cleanup.SpokenUtteranceSegment
import com.example.data.local.AppPreferences
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.TtsEngineType
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.example.audio.localneural.LocalSpeechText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class TtsEngineManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gson = Gson()
    private val httpClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
    private val edgeDirectClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        httpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
    private val edgeTtsClient: EdgeTtsClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        EdgeTtsClient(edgeDirectClient)
    }
    val localModelManager: com.example.audio.localneural.LocalNeuralModelManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.audio.localneural.LocalNeuralModelManager(context)
    }
    val localNeuralEngine: com.example.audio.localneural.LocalOnnxTtsEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.audio.localneural.LocalOnnxTtsEngine(context, localModelManager)
    }
    @Volatile
    private var preferVpsEdgeRelay: Boolean = false
    @Volatile
    var lastEdgeRouteLabel: String = "微软官方直连"
        private set

    private val audioCacheDir: File by lazy {
        File(context.cacheDir, "tts_audio").apply { mkdirs() }
    }
    private val edgeChapterCacheDir: File by lazy {
        File(context.cacheDir, "edge_chapters").apply { mkdirs() }
    }

    // Engine: Android Native System TTS
    private var systemTts: TextToSpeech? = null
    @Volatile
    private var systemTtsReady = false
    private var activeUtteranceId: String? = null
    private var pendingSystemSpeech: (() -> Unit)? = null

    // Engine: Media3 ExoPlayer for Neural/Custom TTS and Full-Chapter Audio
    private var exoPlayer: ExoPlayer? = null
    private var currentPlaybackJob: Job? = null
    private var positionTickerJob: Job? = null
    private val prefetchJobs = ConcurrentHashMap<String, Job>()
    private val inFlightAudioJobs = ConcurrentHashMap<String, Deferred<File>>()
    private val edgeSessionIdGen = AtomicLong(0L)
    private val playbackToken = AtomicLong(0L)
    private val auditionVersion = AtomicLong(0L)
    @Volatile
    private var isAuditionActive = false
    private var activeAuditionJob: Job? = null
    private var previewCompletion: CompletableDeferred<Unit>? = null
    private var segmentPreviewJob: Job? = null

    private data class EdgeChunkMetaJson(
        val durationMs: Long = 0L,
        val cues: List<EdgeSentenceCue> = emptyList()
    )

    private class EdgeChapterSession(
        val sessionId: Long,
        val chapterDir: File,
        val chapterTitle: String,
        val paragraphs: List<String>,
        val prefs: AppPreferences,
        val plan: List<EdgeChapterChunkPlan>,
        val durationsMs: LongArray,
        val chunkFiles: Array<File?>,
        val chunkCues: Array<List<EdgeSentenceCue>?>,
        val onTimelineUpdated: (ChapterAudioTimeline) -> Unit,
        val onBufferingChanged: (Boolean) -> Unit,
        val onChapterDone: () -> Unit,
        val onError: (String) -> Unit
    ) {
        val chunkDeferreds = ConcurrentHashMap<Int, Deferred<File>>()
        val synthSemaphore = Semaphore(2)
        val seekVersion = AtomicLong(0L)
        @Volatile var queuedStartChunkIdx: Int = 0
        @Volatile var queuedEndChunkIdx: Int = -1
        @Volatile var awaitingNextChunk: Boolean = false
        @Volatile var prefetchJob: Job? = null
        @Volatile var activeSeekJob: Job? = null
        @Volatile var cancelled: Boolean = false

        fun cancelAll() {
            cancelled = true
            prefetchJob?.cancel()
            prefetchJob = null
            activeSeekJob?.cancel()
            activeSeekJob = null
            chunkDeferreds.values.forEach { it.cancel() }
            chunkDeferreds.clear()
        }
    }

    @Volatile
    private var activeEdgeSession: EdgeChapterSession? = null

    @Volatile
    var isChapterAudioActive: Boolean = false
        private set

    val isEdgeChapterActive: Boolean
        get() = activeEdgeSession != null

    private var onParagraphDoneCallback: (() -> Unit)? = null
    private var onPlaybackErrorCallback: ((String) -> Unit)? = null
    private var onVoicesLoadedCallback: ((List<SystemVoiceInfo>) -> Unit)? = null
    private var onChapterDurationReadyCallback: ((Long) -> Unit)? = null
    private var onChapterPositionTickCallback: ((Long, Long) -> Unit)? = null
    private var chapterDurationNotified = false

    fun initialize(onVoicesLoaded: (List<SystemVoiceInfo>) -> Unit) {
        onVoicesLoadedCallback = onVoicesLoaded
        mainHandler.post {
            if (systemTts == null) {
                systemTts = TextToSpeech(context.applicationContext) { status ->
                    systemTtsReady = (status == TextToSpeech.SUCCESS)
                    if (systemTtsReady) {
                        val tts = systemTts
                        val result = tts?.setLanguage(Locale.SIMPLIFIED_CHINESE)
                        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                            tts?.setLanguage(Locale.CHINESE)
                        }
                        setupUtteranceListener()
                        notifyAvailableSystemVoices()
                        pendingSystemSpeech?.invoke()
                        pendingSystemSpeech = null
                    }
                }
            }
            if (exoPlayer == null) {
                val attrs = AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .setUsage(C.USAGE_MEDIA)
                    .build()
                exoPlayer = ExoPlayer.Builder(context.applicationContext)
                    .setAudioAttributes(attrs, false)
                    .build().apply {
                        addListener(object : Player.Listener {
                            override fun onPlaybackStateChanged(playbackState: Int) {
                                if (isAuditionActive) {
                                    if (playbackState == Player.STATE_ENDED) previewCompletion?.complete(Unit)
                                    return
                                }
                                val edgeSession = activeEdgeSession
                                if (edgeSession != null) {
                                    if (playbackState == Player.STATE_READY) {
                                        edgeSession.onBufferingChanged(false)
                                    } else if (playbackState == Player.STATE_ENDED) {
                                        handleEdgeSessionPlaybackEnded(edgeSession)
                                    }
                                    return
                                }
                                if (playbackState == Player.STATE_READY && isChapterAudioActive) {
                                    val dur = duration
                                    if (dur != C.TIME_UNSET && dur > 0L && !chapterDurationNotified) {
                                        chapterDurationNotified = true
                                        onChapterDurationReadyCallback?.invoke(dur)
                                    }
                                } else if (playbackState == Player.STATE_ENDED) {
                                    stopPositionTicker()
                                    onParagraphDoneCallback?.invoke()
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                if (isAuditionActive) {
                                    previewCompletion?.completeExceptionally(IllegalStateException(
                                        "试听解码失败 (${error.errorCodeName})，请重试"))
                                    return
                                }
                                stopPositionTicker()
                                val edgeSession = activeEdgeSession
                                if (edgeSession != null) {
                                    edgeSession.onBufferingChanged(false)
                                    edgeSession.onError("音频解码播放异常：${error.localizedMessage ?: "未知错误"}")
                                } else {
                                    onPlaybackErrorCallback?.invoke("音频解码播放异常：${error.localizedMessage ?: "未知错误"}")
                                }
                            }
                        })
                    }
            }
        }
    }

    private fun setupUtteranceListener() {
        systemTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                if (utteranceId == null || utteranceId.startsWith("audition_utt_") || isAuditionActive) return
                if (utteranceId == activeUtteranceId) {
                    mainHandler.post { onParagraphDoneCallback?.invoke() }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == null || utteranceId.startsWith("audition_utt_") || isAuditionActive) return
                if (utteranceId == activeUtteranceId) {
                    mainHandler.post { onPlaybackErrorCallback?.invoke("系统 TTS 朗读失败，请检查设备语音引擎") }
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == null || utteranceId.startsWith("audition_utt_") || isAuditionActive) return
                if (utteranceId == activeUtteranceId) {
                    mainHandler.post { onPlaybackErrorCallback?.invoke("系统 TTS 错误 (code=$errorCode)") }
                }
            }
        })
    }

    private fun notifyAvailableSystemVoices() {
        val tts = systemTts ?: return
        val list = runCatching {
            tts.voices
                ?.filter { !it.isNetworkConnectionRequired || it.locale.language.startsWith("zh", true) }
                ?.sortedWith(
                    compareByDescending<android.speech.tts.Voice> {
                        it.locale.language.startsWith("zh", true)
                    }.thenBy { it.name }
                )
                ?.take(30)
                ?.map { v ->
                    val label = buildString {
                        append(v.locale.displayName.ifBlank { v.locale.toLanguageTag() })
                        append(" · ")
                        append(v.name.substringAfterLast('-').ifBlank { v.name })
                    }
                    SystemVoiceInfo(
                        name = v.name,
                        locale = v.locale.toLanguageTag(),
                        displayName = label
                    )
                } ?: emptyList()
        }.getOrDefault(emptyList())
        onVoicesLoadedCallback?.invoke(list)
    }

    @Volatile
    internal var chapterAudioDriverForTest: (
        (
            audioFile: File,
            startMs: Long,
            speechRate: Float,
            onDurationReady: (Long) -> Unit,
            onPositionTick: (Long, Long) -> Unit,
            onDone: () -> Unit,
            onError: (String) -> Unit
        ) -> Boolean
    )? = null

    @Volatile
    internal var paragraphSpeechDriverForTest: (
        (
            text: String,
            effectiveEngine: TtsEngineType,
            effectiveVoiceId: String,
            onBufferingChanged: (Boolean) -> Unit,
            onDone: () -> Unit,
            onError: (String) -> Unit
        ) -> Boolean
    )? = null

    // ==================== Tier 1: Full-Chapter Audio Playback ====================
    fun playChapterAudio(
        audioFile: File,
        startMs: Long,
        speechRate: Float,
        onDurationReady: (Long) -> Unit,
        onPositionTick: (Long, Long) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
        stopCurrent()
        isChapterAudioActive = true
        chapterDurationNotified = false
        onChapterDurationReadyCallback = onDurationReady
        onChapterPositionTickCallback = onPositionTick
        onParagraphDoneCallback = onDone
        onPlaybackErrorCallback = onError

        val driver = chapterAudioDriverForTest
        if (driver != null && driver(audioFile, startMs, speechRate, onDurationReady, onPositionTick, onDone, onError)) {
            return
        }

        val token = playbackToken.get()
        mainHandler.post {
            if (token != playbackToken.get() || !isChapterAudioActive) return@post
            val player = exoPlayer
            if (player == null) {
                isChapterAudioActive = false
                onError("音频播放器未就绪")
                return@post
            }
            if (!audioFile.exists() || audioFile.length() <= 128L) {
                isChapterAudioActive = false
                onError("章节音频文件无效或尚未缓存完成")
                return@post
            }
            player.stop()
            player.clearMediaItems()
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(audioFile)))
            player.playbackParameters = PlaybackParameters(speechRate.coerceIn(0.5f, 3.0f))
            player.prepare()
            if (startMs > 0L) {
                player.seekTo(startMs)
            }
            player.play()
            startPositionTicker()
        }
    }

    fun seekChapterAudio(positionMs: Long) {
        val edgeSession = activeEdgeSession
        if (edgeSession != null) {
            seekEdgeChapterPosition(edgeSession, positionMs)
            return
        }
        mainHandler.post {
            val player = exoPlayer ?: return@post
            if (!isChapterAudioActive) return@post
            val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
            val safePos = positionMs.coerceIn(0L, dur)
            player.seekTo(safePos)
            onChapterPositionTickCallback?.invoke(safePos, if (dur == Long.MAX_VALUE) 0L else dur)
        }
    }

    fun pauseChapterAudio() {
        stopPositionTicker()
        val token = playbackToken.get()
        mainHandler.post {
            if (token != playbackToken.get() || !isChapterAudioActive) return@post
            runCatching { exoPlayer?.pause() }
        }
    }

    fun resumeChapterAudio(speechRate: Float) {
        mainHandler.post {
            val player = exoPlayer ?: return@post
            if (!isChapterAudioActive) return@post
            player.playbackParameters = PlaybackParameters(speechRate.coerceIn(0.5f, 3.0f))
            player.play()
            startPositionTicker()
        }
    }

    // ==================== Tier 1.5: Gapless Edge-TTS Whole-Chapter Streaming ====================
    fun startEdgeChapterSession(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        paragraphs: List<String>,
        prefs: AppPreferences,
        initialPositionMs: Long,
        onTimelineUpdated: (ChapterAudioTimeline) -> Unit,
        onPositionTick: (Long, Long) -> Unit,
        onBufferingChanged: (Boolean) -> Unit,
        onChapterDone: () -> Unit,
        onError: (String) -> Unit,
        cleanupSignature: String = "",
        segments: List<SpokenUtteranceSegment> = emptyList()
    ) {
        stopCurrent()
        val prosody = resolveProsody(prefs)
        val plan = if (segments.isNotEmpty()) {
            val segCfg = prefs.smartSegmentationConfig
            EdgeChapterPlanner.buildPlanFromSegments(
                segments = segments,
                prosodyRatePercent = prosody.ratePercent,
                firstMaxChars = segCfg.firstChunkMaxChars,
                secondMaxChars = segCfg.secondChunkMaxChars,
                steadyMaxChars = segCfg.steadyChunkMaxChars
            )
        } else {
            EdgeChapterPlanner.buildPlan(paragraphs, prosody.ratePercent)
        }
        if (plan.isEmpty()) {
            mainHandler.post { onChapterDone() }
            return
        }

        val sessionId = edgeSessionIdGen.incrementAndGet()
        val chapterKey = edgeChapterCacheKey(bookId, chapterIndex, paragraphs, prefs, prosody, cleanupSignature)
        val chapterDir = File(edgeChapterCacheDir, chapterKey).apply { mkdirs() }
        val durations = LongArray(plan.size) { plan[it].estimatedDurationMs }
        val chunkFiles = arrayOfNulls<File>(plan.size)
        val chunkCues = arrayOfNulls<List<EdgeSentenceCue>>(plan.size)

        // Pre-populate any already-cached chunks on disk for instant 0ms resume
        for (chunk in plan) {
            val mp3 = File(chapterDir, "chunk_${chunk.chunkIndex}.mp3")
            val meta = File(chapterDir, "chunk_${chunk.chunkIndex}.meta.json")
            if (mp3.exists() && mp3.length() > 128L) {
                chunkFiles[chunk.chunkIndex] = mp3
                val parsed = runCatching {
                    if (meta.exists()) gson.fromJson(meta.readText(Charsets.UTF_8), EdgeChunkMetaJson::class.java)
                    else null
                }.getOrNull()
                if (parsed != null && parsed.durationMs > 100L) {
                    durations[chunk.chunkIndex] = parsed.durationMs
                    if (parsed.cues.isNotEmpty()) chunkCues[chunk.chunkIndex] = parsed.cues
                } else {
                    durations[chunk.chunkIndex] = maxOf((mp3.length() * 8L) / 48L, 100L)
                }
            }
        }

        val session = EdgeChapterSession(
            sessionId = sessionId,
            chapterDir = chapterDir,
            chapterTitle = chapterTitle,
            paragraphs = paragraphs,
            prefs = prefs,
            plan = plan,
            durationsMs = durations,
            chunkFiles = chunkFiles,
            chunkCues = chunkCues,
            onTimelineUpdated = onTimelineUpdated,
            onBufferingChanged = onBufferingChanged,
            onChapterDone = onChapterDone,
            onError = onError
        )
        activeEdgeSession = session
        isChapterAudioActive = true
        onChapterPositionTickCallback = onPositionTick
        onParagraphDoneCallback = onChapterDone
        onPlaybackErrorCallback = onError

        publishEdgeTimeline(session)
        val totalEst = EdgeChapterPlanner.totalDurationMs(session.durationsMs)
        val safeInitMs = if (totalEst > 3_000L && initialPositionMs >= totalEst - 1_500L) 0L else initialPositionMs.coerceAtLeast(0L)
        seekEdgeChapterPosition(session, safeInitMs)
    }

    private fun publishEdgeTimeline(session: EdgeChapterSession) {
        if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId) return
        val cues = EdgeChapterPlanner.buildChapterCues(
            plan = session.plan,
            paragraphs = session.paragraphs,
            durationsMs = session.durationsMs,
            chunkCues = session.chunkCues
        )
        val totalDur = EdgeChapterPlanner.totalDurationMs(session.durationsMs)
        val aligned = ChapterTimelineAligner.buildTimeline(
            chapterTitle = session.chapterTitle,
            paragraphs = session.paragraphs,
            cues = cues,
            durationMs = totalDur
        )
        mainHandler.post {
            if (!session.cancelled && activeEdgeSession?.sessionId == session.sessionId) {
                session.onTimelineUpdated(aligned)
            }
        }
    }

    private fun seekEdgeChapterPosition(session: EdgeChapterSession, targetGlobalMs: Long) {
        if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId) return
        val totalDur = EdgeChapterPlanner.totalDurationMs(session.durationsMs)
        val clampedGlobal = targetGlobalMs.coerceIn(0L, (totalDur - 200L).coerceAtLeast(0L))
        val (targetChunkIdx, offsetInChunkMs) = EdgeChapterPlanner.locatePosition(session.durationsMs, clampedGlobal)

        // Fast-path: target chunk is ALREADY mounted in the live ExoPlayer playlist -> 0ms instant seek!
        val canFastSeek = session.queuedEndChunkIdx >= session.queuedStartChunkIdx &&
            targetChunkIdx in session.queuedStartChunkIdx..session.queuedEndChunkIdx &&
            !session.awaitingNextChunk
        if (canFastSeek) {
            val windowIdx = targetChunkIdx - session.queuedStartChunkIdx
            mainHandler.post {
                if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId) return@post
                val player = exoPlayer ?: return@post
                if (windowIdx in 0 until player.mediaItemCount) {
                    val safeOffset = offsetInChunkMs.coerceIn(
                        0L,
                        (session.durationsMs[targetChunkIdx] - 150L).coerceAtLeast(0L)
                    )
                    player.seekTo(windowIdx, safeOffset)
                    if (!player.isPlaying) {
                        player.playbackParameters = PlaybackParameters(session.prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                        player.play()
                    }
                    onChapterPositionTickCallback?.invoke(clampedGlobal, totalDur)
                    startPositionTicker()
                }
            }
            return
        }

        // Otherwise prioritize fetching targetChunkIdx, mount it + contiguous cached tail, and stream forward
        val mySeekVer = session.seekVersion.incrementAndGet()
        session.activeSeekJob?.cancel()
        session.prefetchJob?.cancel()

        val alreadyCached = session.chunkFiles[targetChunkIdx]?.let { it.exists() && it.length() > 128L } == true
        if (!alreadyCached) {
            mainHandler.post {
                if (!session.cancelled && activeEdgeSession?.sessionId == session.sessionId) {
                    session.onBufferingChanged(true)
                }
            }
        }

        session.activeSeekJob = scope.launch {
            try {
                val firstFile = ensureEdgeChunkReady(session, targetChunkIdx)
                if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId || session.seekVersion.get() != mySeekVer) {
                    return@launch
                }
                val realDur = session.durationsMs[targetChunkIdx].coerceAtLeast(200L)
                val clampedOffset = offsetInChunkMs.coerceIn(0L, (realDur - 150L).coerceAtLeast(0L))

                // Collect targetChunkIdx plus any contiguous chunks already cached on disk
                val initialFiles = ArrayList<File>()
                initialFiles.add(firstFile)
                var endIdx = targetChunkIdx
                while (endIdx + 1 < session.plan.size) {
                    val nextF = session.chunkFiles[endIdx + 1]
                    if (nextF != null && nextF.exists() && nextF.length() > 128L) {
                        initialFiles.add(nextF)
                        endIdx++
                    } else {
                        break
                    }
                }

                withContext(Dispatchers.Main) {
                    if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId || session.seekVersion.get() != mySeekVer) {
                        return@withContext
                    }
                    val player = exoPlayer
                    if (player == null) {
                        session.onBufferingChanged(false)
                        session.onError("音频播放器未就绪")
                        return@withContext
                    }
                    session.queuedStartChunkIdx = targetChunkIdx
                    session.queuedEndChunkIdx = endIdx
                    session.awaitingNextChunk = false

                    player.stop()
                    player.clearMediaItems()
                    player.setMediaItems(
                        initialFiles.map { MediaItem.fromUri(Uri.fromFile(it)) },
                        0,
                        clampedOffset
                    )
                    player.playbackParameters = PlaybackParameters(session.prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                    player.prepare()
                    player.play()
                    session.onBufferingChanged(false)
                    val newGlobalPos = EdgeChapterPlanner.chunkStartMs(session.durationsMs, targetChunkIdx) + clampedOffset
                    onChapterPositionTickCallback?.invoke(
                        newGlobalPos,
                        EdgeChapterPlanner.totalDurationMs(session.durationsMs)
                    )
                    startPositionTicker()
                }

                // Kick off 2-way pipelined prefetch for all subsequent chunks so transitions are 100% gapless
                launchEdgeForwardPrefetch(session, fromChunkIdx = targetChunkIdx + 1, seekVer = mySeekVer)
            } catch (_: CancellationException) {
                // superseded by newer seek or stop
            } catch (err: Throwable) {
                if (!session.cancelled && activeEdgeSession?.sessionId == session.sessionId && session.seekVersion.get() == mySeekVer) {
                    withContext(Dispatchers.Main) {
                        session.onBufferingChanged(false)
                        session.onError(err.message ?: "微软 Edge 语音连接失败")
                    }
                }
            }
        }
    }

    private fun launchEdgeForwardPrefetch(session: EdgeChapterSession, fromChunkIdx: Int, seekVer: Long) {
        if (fromChunkIdx >= session.plan.size) return
        session.prefetchJob?.cancel()
        session.prefetchJob = scope.launch {
            val jobs = ArrayList<Job>()
            for (idx in fromChunkIdx until session.plan.size) {
                if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId || session.seekVersion.get() != seekVer) {
                    break
                }
                if (session.chunkFiles[idx]?.let { it.exists() && it.length() > 128L } == true) {
                    mainHandler.post { flushEdgeQueuedTailOnMain(session) }
                    continue
                }
                val j = launch {
                    runCatching {
                        ensureEdgeChunkReady(session, idx)
                        mainHandler.post { flushEdgeQueuedTailOnMain(session) }
                    }
                }
                jobs.add(j)
                // Always keep next immediate chunk prioritized first before fanning out
                if (idx == fromChunkIdx) {
                    j.join()
                }
            }
            jobs.forEach { it.join() }
            trimEdgeChapterCacheIfNeeded(keepDir = session.chapterDir)
        }
    }

    private suspend fun ensureEdgeChunkReady(session: EdgeChapterSession, chunkIdx: Int): File {
        val existing = session.chunkFiles[chunkIdx]
        if (existing != null && existing.exists() && existing.length() > 128L) {
            existing.setLastModified(System.currentTimeMillis())
            return existing
        }
        val deferred = session.chunkDeferreds.computeIfAbsent(chunkIdx) {
            scope.async {
                session.synthSemaphore.withPermit {
                    val planChunk = session.plan[chunkIdx]
                    val mp3File = File(session.chapterDir, "chunk_$chunkIdx.mp3")
                    val metaFile = File(session.chapterDir, "chunk_$chunkIdx.meta.json")
                    if (mp3File.exists() && mp3File.length() > 128L) {
                        session.chunkFiles[chunkIdx] = mp3File
                        return@withPermit mp3File
                    }
                    val timed = requestEdgeTtsTimed(planChunk.text, session.prefs)
                    require(timed.audioBytes.size > 128) { "微软 Edge 语音返回音频为空" }

                    val tmpMp3 = File(session.chapterDir, "chunk_$chunkIdx.mp3.tmp")
                    tmpMp3.writeBytes(timed.audioBytes)
                    if (mp3File.exists()) mp3File.delete()
                    if (!tmpMp3.renameTo(mp3File)) {
                        tmpMp3.copyTo(mp3File, overwrite = true)
                        tmpMp3.delete()
                    }
                    runCatching {
                        val metaJson = gson.toJson(EdgeChunkMetaJson(timed.durationMs, timed.cues))
                        metaFile.writeText(metaJson, Charsets.UTF_8)
                    }
                    session.chapterDir.setLastModified(System.currentTimeMillis())
                    session.chunkFiles[chunkIdx] = mp3File
                    session.durationsMs[chunkIdx] = timed.durationMs
                    if (timed.cues.isNotEmpty()) {
                        session.chunkCues[chunkIdx] = timed.cues
                    }
                    publishEdgeTimeline(session)
                    mp3File
                }
            }
        }
        return try {
            deferred.await()
        } catch (t: Throwable) {
            session.chunkDeferreds.remove(chunkIdx, deferred)
            throw t
        }
    }

    private fun flushEdgeQueuedTailOnMain(session: EdgeChapterSession) {
        if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId) return
        val player = exoPlayer ?: return
        if (session.queuedEndChunkIdx < session.queuedStartChunkIdx) return

        var addedCount = 0
        var nextIdx = session.queuedEndChunkIdx + 1
        while (nextIdx < session.plan.size) {
            val f = session.chunkFiles[nextIdx] ?: break
            if (!f.exists() || f.length() <= 128L) break
            player.addMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
            session.queuedEndChunkIdx = nextIdx
            addedCount++
            nextIdx++
        }

        if (addedCount > 0 && session.awaitingNextChunk) {
            session.awaitingNextChunk = false
            val resumeWindow = (player.mediaItemCount - addedCount).coerceAtLeast(0)
            player.seekTo(resumeWindow, 0L)
            player.playbackParameters = PlaybackParameters(session.prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
            player.prepare()
            player.play()
            session.onBufferingChanged(false)
            startPositionTicker()
        }
    }

    private fun handleEdgeSessionPlaybackEnded(session: EdgeChapterSession) {
        if (session.cancelled || activeEdgeSession?.sessionId != session.sessionId) return
        // First try flushing any ready chunks that arrived right before boundary
        flushEdgeQueuedTailOnMain(session)
        if (!session.awaitingNextChunk && session.queuedEndChunkIdx < session.plan.lastIndex) {
            val nextChunkIdx = session.queuedEndChunkIdx + 1
            val readyFile = session.chunkFiles[nextChunkIdx]
            if (readyFile != null && readyFile.exists() && readyFile.length() > 128L) {
                session.awaitingNextChunk = true
                flushEdgeQueuedTailOnMain(session)
                return
            }
            // Still synthesizing next chunk -> wait briefly without prematurely ending chapter
            session.awaitingNextChunk = true
            stopPositionTicker()
            session.onBufferingChanged(true)
            val mySeekVer = session.seekVersion.get()
            scope.launch {
                try {
                    ensureEdgeChunkReady(session, nextChunkIdx)
                    if (!session.cancelled && activeEdgeSession?.sessionId == session.sessionId && session.seekVersion.get() == mySeekVer) {
                        mainHandler.post { flushEdgeQueuedTailOnMain(session) }
                    }
                } catch (_: CancellationException) {
                    // ignore
                } catch (err: Throwable) {
                    if (!session.cancelled && activeEdgeSession?.sessionId == session.sessionId) {
                        mainHandler.post {
                            session.awaitingNextChunk = false
                            session.onBufferingChanged(false)
                            session.onError(err.message ?: "后续分段语音获取失败")
                        }
                    }
                }
            }
            return
        }
        if (session.queuedEndChunkIdx >= session.plan.lastIndex) {
            stopPositionTicker()
            session.onChapterDone()
        }
    }

    private fun startPositionTicker() {
        stopPositionTicker()
        positionTickerJob = mainScope.launch {
            while (isActive && isChapterAudioActive) {
                val player = exoPlayer
                // An unprepared player reports zero. Do not overwrite the last confirmed offset.
                if (player != null && player.currentMediaItem != null && player.playbackState != Player.STATE_IDLE) {
                    val edgeSession = activeEdgeSession
                    if (edgeSession != null) {
                        if (!edgeSession.awaitingNextChunk && edgeSession.queuedEndChunkIdx >= edgeSession.queuedStartChunkIdx) {
                            val winIdx = player.currentMediaItemIndex.coerceAtLeast(0)
                            val chunkIdx = (edgeSession.queuedStartChunkIdx + winIdx)
                                .coerceIn(0, edgeSession.plan.lastIndex)
                            val localPos = player.currentPosition.coerceAtLeast(0L)
                            val globalPos = EdgeChapterPlanner.chunkStartMs(edgeSession.durationsMs, chunkIdx) + localPos
                            val totalDur = EdgeChapterPlanner.totalDurationMs(edgeSession.durationsMs)
                            onChapterPositionTickCallback?.invoke(
                                globalPos.coerceIn(0L, totalDur.coerceAtLeast(globalPos)),
                                totalDur
                            )
                        }
                    } else {
                        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        if (dur > 0L && !chapterDurationNotified) {
                            chapterDurationNotified = true
                            onChapterDurationReadyCallback?.invoke(dur)
                        }
                        onChapterPositionTickCallback?.invoke(pos, dur)
                    }
                }
                delay(80L)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    // ==================== Tier 2 & 3: Paragraph TTS Playback ====================
    fun speakParagraph(
        text: String,
        lookaheadParagraphs: List<String>,
        prefs: AppPreferences,
        forceEngineOverride: TtsEngineType? = null,
        voiceIdOverride: String? = null,
        onBufferingChanged: (Boolean) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
        stopAudition()
        stopCurrent()
        isChapterAudioActive = false
        onParagraphDoneCallback = onDone
        onPlaybackErrorCallback = onError

        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            mainHandler.post { onDone() }
            return
        }

        val effectiveEngine = forceEngineOverride ?: prefs.ttsEngineType
        val effectivePrefs = prefs.copy(
            ttsEngineType = effectiveEngine,
            neuralVoiceId = voiceIdOverride?.takeIf { it.isNotBlank() } ?: prefs.speechVoiceId
        )

        val driver = paragraphSpeechDriverForTest
        if (driver != null && driver(cleanText, effectiveEngine, effectivePrefs.neuralVoiceId, onBufferingChanged, onDone, onError)) {
            return
        }

        when (effectiveEngine) {
            TtsEngineType.SYSTEM_TTS -> {
                onBufferingChanged(false)
                speakWithSystemTts(cleanText, effectivePrefs)
            }
            TtsEngineType.LOCAL_NEURAL_TTS -> speakLocal(
                cleanText, effectivePrefs, onBufferingChanged, onDone, onError)
            TtsEngineType.AZURE_SPEECH, TtsEngineType.EDGE_TTS_PROXY, TtsEngineType.CUSTOM_HTTP -> {
                speakWithOnlineTts(cleanText, lookaheadParagraphs, effectivePrefs, onBufferingChanged, onError)
            }
        }
    }

    private fun speakWithSystemTts(text: String, prefs: AppPreferences) {
        val execute: () -> Unit = {
            val tts = systemTts
            if (tts == null || !systemTtsReady) {
                onPlaybackErrorCallback?.invoke("系统 TTS 引擎尚未初始化完成，请稍后重试")
            } else {
                tts.setSpeechRate(prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                if (prefs.systemVoiceName.isNotBlank()) {
                    runCatching {
                        val voice = tts.voices?.firstOrNull { it.name == prefs.systemVoiceName }
                        if (voice != null) tts.voice = voice
                    }
                }
                val utteranceId = "utt_${UUID.randomUUID()}"
                activeUtteranceId = utteranceId
                val params = Bundle()
                val res = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                if (res == TextToSpeech.ERROR) {
                    onPlaybackErrorCallback?.invoke("系统 TTS 调用失败，请确认设备已安装中文语音包或 TTS Server")
                }
            }
        }
        val token = playbackToken.get()
        mainHandler.post {
            if (token != playbackToken.get()) return@post
            if (systemTtsReady) {
                execute()
            } else {
                pendingSystemSpeech = execute
                mainHandler.postDelayed({
                    if (token == playbackToken.get() && pendingSystemSpeech === execute) {
                        pendingSystemSpeech = null
                        onPlaybackErrorCallback?.invoke("系统语音未就绪，请检查中文语音包或更换引擎")
                    }
                }, 8000L)
            }
        }
    }

    // Keep only the current and next small piece in flight. A cancelled paragraph owns neither
    // the player nor its callbacks. Play at the selected rate only once, in Media3.
    private fun speakLocal(
        text: String, prefs: AppPreferences, buffering: (Boolean) -> Unit,
        done: () -> Unit, failed: (String) -> Unit
    ) {
        val token = playbackToken.get()
        currentPlaybackJob = mainScope.launch {
            var playedPieces = 0
            try {
                val pieces = withContext(Dispatchers.Default) { LocalSpeechText.split(text) }
                if (pieces.isEmpty()) {
                    if (token == playbackToken.get()) done()
                    return@launch
                }
                fun prepare(index: Int) = async(Dispatchers.IO) {
                    runCatching { fetchOrGetCachedAudioFile(pieces[index], prefs) }
                }
                var next = prepare(0)
                for (i in pieces.indices) {
                    if (!next.isCompleted) buffering(true)
                    val file = next.await().getOrThrow()
                    if (!isActive || token != playbackToken.get()) return@launch
                    val player = checkNotNull(exoPlayer) { "音频播放器未就绪，请重试" }
                    val end = CompletableDeferred<Unit>()
                    onParagraphDoneCallback = { end.complete(Unit) }
                    onPlaybackErrorCallback = { end.completeExceptionally(IllegalStateException(it)) }
                    player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                    player.playbackParameters = PlaybackParameters(prefs.ttsSpeechRate.coerceIn(0.5f, 3f))
                    player.prepare()
                    player.play()
                    buffering(false)
                    if (i < pieces.lastIndex) next = prepare(i + 1)
                    try {
                        // A missing decode callback must not leave the player permanently stuck.
                        val maxWait = 15000L + file.length() / 8L
                        check(withTimeoutOrNull(maxWait) { end.await() } != null) { "本地音频播放超时" }
                        playedPieces++
                    } catch (err: Throwable) {
                        if (err !is CancellationException) {
                            withContext(Dispatchers.IO) { file.delete() }
                        }
                        throw err
                    }
                }
                if (isActive && token == playbackToken.get()) done()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                if (token == playbackToken.get()) {
                    buffering(false)
                    exoPlayer?.stop()
                    if (playedPieces == 0 && prefs.autoFallbackToSystemTts && systemTtsReady) {
                        onParagraphDoneCallback = done
                        onPlaybackErrorCallback = failed
                        android.widget.Toast.makeText(context, "本地语音不可用，改用系统语音朗读本段",
                            android.widget.Toast.LENGTH_SHORT).show()
                        speakWithSystemTts(text, prefs)
                    } else {
                        failed(err.message ?: "本地语音播放失败，请尝试系统语音")
                    }
                }
            }
        }
    }

    private fun scheduleLookaheadPrefetch(lookaheadParagraphs: List<String>, prefs: AppPreferences) {
        lookaheadParagraphs.take(3).forEach { nextText ->
            val trimmed = nextText.trim()
            if (trimmed.isNotEmpty()) {
                val key = cacheKey(prefs, trimmed)
                val ext = if (prefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS) "wav" else "audio"
                if (!File(audioCacheDir, "$key.$ext").exists() && !prefetchJobs.containsKey(key)) {
                    prefetchJobs[key] = scope.launch {
                        runCatching { fetchOrGetCachedAudioFileAsync(trimmed, prefs) }
                        prefetchJobs.remove(key)
                    }
                }
            }
        }
    }

    private fun speakWithOnlineTts(
        text: String,
        lookaheadParagraphs: List<String>,
        prefs: AppPreferences,
        onBufferingChanged: (Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        val currentCached = File(audioCacheDir, "${cacheKey(prefs, text)}.audio")
        val hasCurrentCache = currentCached.exists() && currentCached.length() > 128L
        if (hasCurrentCache) {
            scheduleLookaheadPrefetch(lookaheadParagraphs, prefs)
        }

        currentPlaybackJob = scope.launch {
            if (!hasCurrentCache) {
                withContext(Dispatchers.Main) { onBufferingChanged(true) }
            }
            val result = runCatching { fetchOrGetCachedAudioFileAsync(text, prefs) }
            if (result.isSuccess && !hasCurrentCache) {
                scheduleLookaheadPrefetch(lookaheadParagraphs, prefs)
            }
            withContext(Dispatchers.Main) {
                onBufferingChanged(false)
                result.onSuccess { audioFile ->
                    val player = exoPlayer
                    if (player == null) {
                        onError("音频播放器未就绪")
                        return@onSuccess
                    }
                    player.stop()
                    player.clearMediaItems()
                    player.setMediaItem(MediaItem.fromUri(Uri.fromFile(audioFile)))
                    player.playbackParameters = PlaybackParameters(prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                    player.prepare()
                    player.play()
                }.onFailure { err ->
                    onError(err.message ?: "在线 TTS 请求失败")
                }
            }
        }
    }

    suspend fun testCustomHttpTts(prefs: AppPreferences, sampleText: String = "你好，自定义语音接口连接成功，现在开始为你朗读。"): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                val started = System.currentTimeMillis()
                val bytes = requestCustomHttpTts(sampleText, prefs)
                require(bytes.size > 128) { "接口返回的音频数据过小 (${bytes.size} 字节)" }
                val latency = System.currentTimeMillis() - started
                val previewFile = File(audioCacheDir, "custom_tts_preview.audio")
                previewFile.writeBytes(bytes)
                withContext(Dispatchers.Main) {
                    stopCurrent()
                    val player = exoPlayer
                    if (player != null) {
                        player.stop()
                        player.clearMediaItems()
                        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(previewFile)))
                        player.playbackParameters = PlaybackParameters(prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                        player.prepare()
                        player.play()
                    }
                }
                latency
            }
        }

    fun stopAudition() {
        segmentPreviewJob?.cancel()
        segmentPreviewJob = null
        previewCompletion?.cancel()
        previewCompletion = null
        auditionVersion.incrementAndGet()
        activeAuditionJob?.cancel()
        activeAuditionJob = null
        if (isAuditionActive) {
            isAuditionActive = false
            val myToken = playbackToken.incrementAndGet()
            val stopBlock = {
                if (myToken == playbackToken.get()) {
                    runCatching { systemTts?.stop() }
                    runCatching { exoPlayer?.stop() }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                stopBlock()
            } else {
                mainHandler.post(stopBlock)
            }
        }
    }

    /**
     * Auditions a sequence of segmented utterances with real inter-segment pause scheduling
     * for non-Edge engines, isolated from main book playback.
     */
    suspend fun auditionSegments(
        segments: List<SpokenUtteranceSegment>,
        prefs: AppPreferences
    ): Result<String> {
        val speakable = segments.filter { it.text.isNotBlank() }
        if (speakable.isEmpty()) {
            return Result.failure(IllegalArgumentException("没有可试听的分段文本"))
        }
        stopAudition()
        val job = scope.launch {
            for ((idx, seg) in speakable.withIndex()) {
                if (!isActive) break
                val result = withContext(Dispatchers.Main) { auditionText(seg.text, prefs, seg.pauseAfterMs) }
                if (result.isFailure) break
                if (idx < speakable.lastIndex) {
                    val estimate = if (prefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS) 0L
                        else EdgeChapterPlanner.estimateDurationMs(seg.text, prefs.edgeTtsRatePercent).coerceAtMost(4500L)
                    delay(estimate + seg.pauseAfterMs.coerceIn(0, 1200))
                }
            }
        }
        segmentPreviewJob = job
        return Result.success("已开始分段试听（${speakable.size} 段）")
    }

    suspend fun auditionText(
        text: String,
        prefs: AppPreferences,
        pauseAfterMs: Int = 0,
        voiceIdOverride: String? = null
    ): Result<String> {
        val sample = text.trim()
        if (sample.isEmpty()) {
            return Result.failure(IllegalArgumentException("试听文本为空"))
        }
        val effectivePrefs = prefs.copy(
            neuralVoiceId = voiceIdOverride?.takeIf { it.isNotBlank() } ?: prefs.speechVoiceId)
        val myAudVer = auditionVersion.incrementAndGet()
        activeAuditionJob?.cancel()
        activeAuditionJob = null
        stopCurrent()
        isAuditionActive = true
        val myToken = playbackToken.incrementAndGet()

        return when (effectivePrefs.ttsEngineType) {
            TtsEngineType.SYSTEM_TTS -> {
                val res = withContext(Dispatchers.Main) {
                    if (myAudVer != auditionVersion.get() || myToken != playbackToken.get()) {
                        return@withContext Result.failure<String>(CancellationException("试听已取消"))
                    }
                    val tts = systemTts
                    if (tts == null || !systemTtsReady) {
                        isAuditionActive = false
                        return@withContext Result.failure<String>(IllegalStateException("系统语音引擎尚未就绪，请稍后重试"))
                    }
                    tts.setSpeechRate(effectivePrefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                    if (effectivePrefs.systemVoiceName.isNotBlank()) {
                        runCatching {
                            val voice = tts.voices?.firstOrNull { it.name == effectivePrefs.systemVoiceName }
                            if (voice != null) tts.voice = voice
                        }
                    }
                    val uid = "audition_utt_${UUID.randomUUID()}"
                    val code = tts.speak(sample, TextToSpeech.QUEUE_FLUSH, Bundle(), uid)
                    if (code == TextToSpeech.ERROR) {
                        isAuditionActive = false
                        Result.failure(IllegalStateException("系统 TTS 试听失败"))
                    } else {
                        Result.success("已使用系统 TTS 试听")
                    }
                }
                res
            }
            TtsEngineType.LOCAL_NEURAL_TTS,
            TtsEngineType.EDGE_TTS_PROXY, TtsEngineType.CUSTOM_HTTP, TtsEngineType.AZURE_SPEECH -> {
                val local = effectivePrefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS
                val finished = if (local) CompletableDeferred<Unit>() else null
                previewCompletion = finished
                val deferred = scope.async(Dispatchers.IO) {
                    val started = System.currentTimeMillis()
                    val (label, bytes, previewName) = when (effectivePrefs.ttsEngineType) {
                        TtsEngineType.LOCAL_NEURAL_TTS -> {
                            val res = localNeuralEngine.synthesizeToWav(
                                text = sample,
                                voiceId = effectivePrefs.neuralVoiceId,
                                speed = 1.0f,
                                preferredModelId = effectivePrefs.localNeuralModelId,
                                defaultSpeakerId = effectivePrefs.localNeuralSpeakerId,
                                allowModelFallback = false
                            )
                            Triple("内置神经语音试听", res.wavBytes, "local_neural_preview.wav")
                        }
                        TtsEngineType.EDGE_TTS_PROXY -> {
                            val b = requestEdgeTtsProxy(sample, effectivePrefs)
                            Triple("微软 Edge 试听", b, "edge_pron_preview.audio")
                        }
                        TtsEngineType.CUSTOM_HTTP -> {
                            val b = requestCustomHttpTts(sample, effectivePrefs)
                            Triple("自定义 HTTP 试听", b, "custom_pron_preview.audio")
                        }
                        else -> {
                            val b = requestAzureSpeech(sample, effectivePrefs, pauseAfterMs)
                            Triple("Azure 试听", b, "azure_pron_preview.audio")
                        }
                    }
                    if (myAudVer != auditionVersion.get()) {
                        throw CancellationException("试听已被新请求替代")
                    }
                    require(bytes.size > 128) { "$label 返回音频数据为空" }
                    val latency = System.currentTimeMillis() - started
                    val previewFile = File(audioCacheDir, if (local) "sample-$myAudVer.wav" else previewName)
                    try {
                        previewFile.writeBytes(bytes)
                        withContext(Dispatchers.Main) {
                            if (myAudVer != auditionVersion.get() || myToken != playbackToken.get()) {
                                throw CancellationException("试听已被取消")
                            }
                            val player = exoPlayer
                                ?: run {
                                    isAuditionActive = false
                                    error("音频播放器未就绪")
                                }
                            player.stop()
                            player.clearMediaItems()
                            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(previewFile)))
                            player.playbackParameters = PlaybackParameters(effectivePrefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
                            player.prepare()
                            player.play()
                        }
                        if (finished != null) {
                            check(withTimeoutOrNull(90_000L) { finished.await() } != null) { "试听超时，请更换音色后再试" }
                        }
                        "$label（${latency}ms）"
                    } finally {
                        if (local) previewFile.delete()
                    }
                }
                activeAuditionJob = deferred
                try {
                    Result.success(deferred.await())
                } catch (ce: CancellationException) {
                    Result.failure(ce)
                } catch (t: Throwable) {
                    if (myAudVer == auditionVersion.get()) {
                        isAuditionActive = false
                    }
                    Result.failure(t)
                } finally {
                    if (finished != null && myAudVer == auditionVersion.get() && myToken == playbackToken.get()) {
                        isAuditionActive = false
                        previewCompletion = null
                        if (!finished.isCompleted) mainHandler.post {
                            if (myToken == playbackToken.get()) exoPlayer?.stop()
                        }
                    }
                    if (activeAuditionJob === deferred) {
                        activeAuditionJob = null
                    }
                }
            }
        }
    }

    suspend fun previewEdgeVoice(
        voiceId: String,
        speechRate: Float = 1.0f,
        prefs: AppPreferences? = null,
        sampleText: String = "你好，这是内置的微软官方语音试听，无需配置外部接口，开箱即可流畅听书。"
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val started = System.currentTimeMillis()
            val resolvedVoice = voiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
            val bytes = if (prefs != null) {
                requestEdgeTtsProxy(sampleText, prefs.copy(neuralVoiceId = resolvedVoice))
            } else {
                lastEdgeRouteLabel = "微软官方直连"
                edgeTtsClient.synthesize(sampleText, resolvedVoice)
            }
            require(bytes.size > 128) { "微软官方语音返回音频数据为空" }
            val latency = System.currentTimeMillis() - started
            val previewFile = File(audioCacheDir, "edge_voice_preview.audio")
            previewFile.writeBytes(bytes)
            withContext(Dispatchers.Main) {
                stopCurrent()
                val player = exoPlayer
                if (player != null) {
                    player.stop()
                    player.clearMediaItems()
                    player.setMediaItem(MediaItem.fromUri(Uri.fromFile(previewFile)))
                    player.playbackParameters = PlaybackParameters(speechRate.coerceIn(0.5f, 3.0f))
                    player.prepare()
                    player.play()
                }
            }
            latency
        }
    }

    private suspend fun fetchOrGetCachedAudioFileAsync(text: String, prefs: AppPreferences): File {
        val key = cacheKey(prefs, text)
        val ext = if (prefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS) "wav" else "audio"
        val outFile = File(audioCacheDir, "$key.$ext")
        if (outFile.exists() && outFile.length() > 128) {
            outFile.setLastModified(System.currentTimeMillis())
            return outFile
        }
        val deferred = inFlightAudioJobs.computeIfAbsent(key) {
            scope.async {
                fetchOrGetCachedAudioFile(text, prefs)
            }
        }
        return try {
            deferred.await()
        } finally {
            inFlightAudioJobs.remove(key, deferred)
        }
    }

    private suspend fun fetchOrGetCachedAudioFile(text: String, prefs: AppPreferences): File {
        val key = cacheKey(prefs, text)
        val ext = if (prefs.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS) "wav" else "audio"
        val outFile = File(audioCacheDir, "$key.$ext")
        if (outFile.exists() && outFile.length() > 128) {
            outFile.setLastModified(System.currentTimeMillis())
            return outFile
        }

        val audioBytes = when (prefs.ttsEngineType) {
            TtsEngineType.LOCAL_NEURAL_TTS -> localNeuralEngine.synthesizeToWav(
                text = text,
                voiceId = prefs.neuralVoiceId,
                speed = 1.0f,
                preferredModelId = prefs.localNeuralModelId,
                defaultSpeakerId = prefs.localNeuralSpeakerId,
                allowModelFallback = false
            ).wavBytes
            TtsEngineType.AZURE_SPEECH -> requestAzureSpeech(text, prefs)
            TtsEngineType.EDGE_TTS_PROXY -> requestEdgeTtsProxy(text, prefs)
            TtsEngineType.CUSTOM_HTTP -> requestCustomHttpTts(text, prefs)
            TtsEngineType.SYSTEM_TTS -> error("Invalid state")
        }

        require(audioBytes.size > 128) { "TTS 服务返回的音频数据为空" }
        val tmpFile = File.createTempFile(key, ".tmp", audioCacheDir)
        try {
            tmpFile.writeBytes(audioBytes)
            check(tmpFile.renameTo(outFile)) { "写入语音缓存失败，请检查可用空间" }
        } finally {
            tmpFile.delete()
        }
        trimCacheIfNeeded()
        return outFile
    }

    private fun resolveProsody(prefs: AppPreferences): ResolvedEdgeProsody =
        ResolvedEdgeProsody.resolve(
            styleName = prefs.edgeTtsStyle,
            styleIntensity = prefs.edgeTtsStyleIntensity,
            ratePercent = prefs.edgeTtsRatePercent,
            pitchHz = prefs.edgeTtsPitchHz,
            volumePercent = prefs.edgeTtsVolumePercent
        )

    private fun requestAzureSpeech(text: String, prefs: AppPreferences, pauseAfterMs: Int = 0): ByteArray {
        require(prefs.azureApiKey.isNotBlank()) { "请先在「我的 → 朗读音色与接口」填写 Azure Speech Key" }
        val region = prefs.azureRegion.ifBlank { "eastasia" }
        val voice = prefs.neuralVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
        val prosody = resolveProsody(prefs)
        val escaped = escapeXml(text)
        val breakTag = if (pauseAfterMs > 0) "<break time='${pauseAfterMs.coerceIn(50, 2000)}ms'/>" else ""
        val innerProsody =
            "<prosody rate='${prosody.rateAttr}' pitch='${prosody.pitchAttr}' volume='${prosody.volumeAttr}'>$escaped$breakTag</prosody>"
        val voiceBody = if (prosody.azureStyle.isNotBlank()) {
            val deg = String.format(Locale.US, "%.2f", prosody.styleIntensity)
            "<mstts:express-as style='${prosody.azureStyle}' styledegree='$deg'>$innerProsody</mstts:express-as>"
        } else {
            innerProsody
        }
        val ssml = """
            <speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='https://www.w3.org/2001/mstts' xml:lang='zh-CN'>
                <voice xml:lang='zh-CN' name='$voice'>$voiceBody</voice>
            </speak>
        """.trimIndent()

        val req = Request.Builder()
            .url("https://$region.tts.speech.microsoft.com/cognitiveservices/v1")
            .header("Ocp-Apim-Subscription-Key", prefs.azureApiKey)
            .header("Content-Type", "application/ssml+xml")
            .header("X-Microsoft-OutputFormat", "audio-24khz-48kbitrate-mono-mp3")
            .header("User-Agent", "AIFreeAudioBook/2.2")
            .post(ssml.toRequestBody("application/ssml+xml; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Azure Speech 请求失败 (HTTP ${resp.code})，请检查 Key 与 Region")
            }
            return resp.body?.bytes() ?: error("Azure 返回空音频流")
        }
    }

    private fun requestEdgeTtsViaVps(
        text: String,
        voice: String,
        prosody: ResolvedEdgeProsody,
        prefs: AppPreferences
    ): ByteArray {
        val baseUrl = prefs.mcpServerUrl.trim().trimEnd('/')
        require(prefs.isCloudApproved && baseUrl.isNotEmpty()) {
            "当前设备未绑定已审批服务器，无法启用云端中转"
        }
        val payload = gson.toJson(
            mapOf(
                "text" to text,
                "voice" to voice,
                "rate" to prosody.rateAttr,
                "pitch" to prosody.pitchAttr,
                "volume" to prosody.volumeAttr
            )
        )
        val req = Request.Builder()
            .url("$baseUrl/api/tts/edge")
            .header("Accept", "audio/mpeg")
            .header("X-Device-Id", prefs.deviceId.trim())
            .header("Authorization", "Bearer ${prefs.deviceToken.trim()}")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = runCatching { resp.body?.string()?.take(180) }.getOrNull().orEmpty()
                error("服务器 Edge-TTS 中转失败 (HTTP ${resp.code})${if (errBody.isNotBlank()) ": $errBody" else ""}")
            }
            val bytes = resp.body?.bytes() ?: error("服务器 Edge-TTS 中转返回空音频")
            require(bytes.size > 128) { "服务器 Edge-TTS 中转返回音频数据过小" }
            return bytes
        }
    }

    private fun parseTimedEdgeFrame(raw: ByteArray, headerDurationMs: Long?): EdgeTimedSynthesisResult {
        if (raw.size > 8 &&
            raw[0] == 'E'.code.toByte() &&
            raw[1] == 'T'.code.toByte() &&
            raw[2] == 'T'.code.toByte() &&
            raw[3] == 'S'.code.toByte()
        ) {
            val metaLen = ByteBuffer.wrap(raw, 4, 4).order(ByteOrder.BIG_ENDIAN).int
            if (metaLen in 2..(raw.size - 9)) {
                val metaStr = String(raw, 8, metaLen, Charsets.UTF_8)
                val audioBytes = raw.copyOfRange(8 + metaLen, raw.size)
                val parsed = runCatching { gson.fromJson(metaStr, EdgeChunkMetaJson::class.java) }.getOrNull()
                val cues = parsed?.cues ?: emptyList()
                val dur = parsed?.durationMs?.takeIf { it > 100L }
                    ?: headerDurationMs?.takeIf { it > 100L }
                    ?: maxOf((audioBytes.size.toLong() * 8L) / 48L, cues.lastOrNull()?.endMs ?: 0L, 100L)
                return EdgeTimedSynthesisResult(audioBytes, dur, cues)
            }
        }
        val dur = headerDurationMs?.takeIf { it > 100L } ?: maxOf((raw.size.toLong() * 8L) / 48L, 100L)
        return EdgeTimedSynthesisResult(raw, dur, emptyList())
    }

    private fun requestEdgeTtsTimedViaVps(
        text: String,
        voice: String,
        prosody: ResolvedEdgeProsody,
        prefs: AppPreferences
    ): EdgeTimedSynthesisResult {
        val baseUrl = prefs.mcpServerUrl.trim().trimEnd('/')
        require(prefs.isCloudApproved && baseUrl.isNotEmpty()) {
            "当前设备未绑定已审批服务器，无法启用云端中转"
        }
        val payload = gson.toJson(
            mapOf(
                "text" to text,
                "voice" to voice,
                "rate" to prosody.rateAttr,
                "pitch" to prosody.pitchAttr,
                "volume" to prosody.volumeAttr
            )
        )
        val req = Request.Builder()
            .url("$baseUrl/api/tts/edge-timed")
            .header("Accept", "application/octet-stream")
            .header("X-Device-Id", prefs.deviceId.trim())
            .header("Authorization", "Bearer ${prefs.deviceToken.trim()}")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (resp.code == 404) {
                // Backward compatibility with older VPS server lacking /api/tts/edge-timed
                val legacyBytes = requestEdgeTtsViaVps(text, voice, prosody, prefs)
                return parseTimedEdgeFrame(legacyBytes, null)
            }
            if (!resp.isSuccessful) {
                val errBody = runCatching { resp.body?.string()?.take(180) }.getOrNull().orEmpty()
                error("服务器 Edge-TTS 中转失败 (HTTP ${resp.code})${if (errBody.isNotBlank()) ": $errBody" else ""}")
            }
            val raw = resp.body?.bytes() ?: error("服务器 Edge-TTS 中转返回空音频")
            val hdrDur = resp.header("X-Audio-Duration-Ms")?.toLongOrNull()
            val parsed = parseTimedEdgeFrame(raw, hdrDur)
            require(parsed.audioBytes.size > 128) { "服务器 Edge-TTS 中转返回音频数据过小" }
            return parsed
        }
    }

    private fun requestEdgeTtsTimed(text: String, prefs: AppPreferences): EdgeTimedSynthesisResult {
        val voice = prefs.neuralVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
        val prosody = resolveProsody(prefs)
        val canUseVps = prefs.isCloudApproved

        if (preferVpsEdgeRelay && canUseVps) {
            val vpsResult = runCatching { requestEdgeTtsTimedViaVps(text, voice, prosody, prefs) }
            if (vpsResult.isSuccess) {
                lastEdgeRouteLabel = "服务器极速中转"
                return vpsResult.getOrThrow()
            }
            val directResult = runCatching {
                edgeTtsClient.synthesizeTimed(
                    rawText = text,
                    voiceId = voice,
                    rate = prosody.rateAttr,
                    pitch = prosody.pitchAttr,
                    volume = prosody.volumeAttr
                )
            }
            if (directResult.isSuccess) {
                preferVpsEdgeRelay = false
                lastEdgeRouteLabel = "微软官方直连"
                return directResult.getOrThrow()
            }
            throw IllegalStateException(
                vpsResult.exceptionOrNull()?.message
                    ?: directResult.exceptionOrNull()?.message
                    ?: "微软 Edge 语音连接失败"
            )
        }

        val directResult = runCatching {
            edgeTtsClient.synthesizeTimed(
                rawText = text,
                voiceId = voice,
                rate = prosody.rateAttr,
                pitch = prosody.pitchAttr,
                volume = prosody.volumeAttr
            )
        }
        if (directResult.isSuccess) {
            lastEdgeRouteLabel = "微软官方直连"
            return directResult.getOrThrow()
        }

        if (canUseVps) {
            val vpsResult = runCatching { requestEdgeTtsTimedViaVps(text, voice, prosody, prefs) }
            if (vpsResult.isSuccess) {
                preferVpsEdgeRelay = true
                lastEdgeRouteLabel = "服务器极速中转"
                return vpsResult.getOrThrow()
            }
            throw IllegalStateException(
                "微软直连与服务器中转均失败：${vpsResult.exceptionOrNull()?.message ?: directResult.exceptionOrNull()?.message}"
            )
        }

        val errMsg = directResult.exceptionOrNull()?.message ?: "微软 Edge 语音直连失败"
        throw IllegalStateException("$errMsg（建议开启代理、绑定服务器中转，或切换为本地系统语音）")
    }

    private fun requestEdgeTtsProxy(text: String, prefs: AppPreferences): ByteArray =
        requestEdgeTtsTimed(text, prefs).audioBytes

    private fun requestCustomHttpTts(text: String, prefs: AppPreferences): ByteArray {
        val rawUrl = prefs.customTtsUrl.trim()
        require(rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            "请先填写以 http:// 或 https:// 开头的自定义 TTS 接口地址"
        }

        val voice = prefs.customTtsVoice.trim()
        val speedStr = String.format(Locale.US, "%.2f", prefs.ttsSpeechRate.coerceIn(0.5f, 3.0f))
        val encodedText = URLEncoder.encode(text, "UTF-8")
        val encodedVoice = URLEncoder.encode(voice, "UTF-8")

        val finalUrl = rawUrl
            .replace("{{text}}", encodedText)
            .replace("{{voice}}", encodedVoice)
            .replace("{{speed}}", speedStr)

        val method = prefs.customTtsMethod.trim().uppercase(Locale.US).ifBlank { "POST" }
        val builder = Request.Builder().url(finalUrl)

        val headersMap = parseCustomHeaders(prefs.customTtsHeaders)
        headersMap.forEach { (k, v) ->
            val resolvedVal = v.replace("{{voice}}", voice)
            builder.header(k, resolvedVal)
        }

        if (method == "GET") {
            builder.get()
        } else {
            val escapedTextJson = escapeJsonInner(text)
            val escapedVoiceJson = escapeJsonInner(voice)
            val template = prefs.customTtsBodyTemplate.trim()
            val bodyStr = if (template.isNotEmpty()) {
                template
                    .replace("{{text}}", escapedTextJson)
                    .replace("{{voice}}", escapedVoiceJson)
                    .replace("{{speed}}", speedStr)
            } else {
                gson.toJson(mapOf("input" to text, "voice" to voice, "speed" to prefs.ttsSpeechRate))
            }
            val contentType = headersMap.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
                ?: "application/json; charset=utf-8"
            builder.post(bodyStr.toRequestBody(contentType.toMediaType()))
        }

        httpClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = runCatching { resp.body?.string()?.take(180) }.getOrNull().orEmpty()
                error("自定义 TTS 请求失败 (HTTP ${resp.code})${if (errBody.isNotBlank()) ": $errBody" else ""}")
            }
            val bodyBytes = resp.body?.bytes() ?: error("自定义 TTS 返回空响应")
            val format = prefs.customTtsResponseFormat.trim().lowercase(Locale.US)
            return when (format) {
                "json_base64" -> {
                    val jsonStr = bodyBytes.toString(Charsets.UTF_8)
                    val value = extractJsonStringByPath(jsonStr, prefs.customTtsJsonAudioField.ifBlank { "audio" })
                        ?: error("响应 JSON 中未找到音频字段「${prefs.customTtsJsonAudioField}」")
                    val pureB64 = value.substringAfter("base64,", value).trim()
                    Base64.decode(pureB64, Base64.DEFAULT)
                }
                "json_hex" -> {
                    val jsonStr = bodyBytes.toString(Charsets.UTF_8)
                    val hex = extractJsonStringByPath(jsonStr, prefs.customTtsJsonAudioField.ifBlank { "data.audio" })
                        ?: error("响应 JSON 中未找到 Hex 音频字段「${prefs.customTtsJsonAudioField}」")
                    decodeHex(hex.trim())
                }
                "json_url" -> {
                    val jsonStr = bodyBytes.toString(Charsets.UTF_8)
                    val audioUrl = extractJsonStringByPath(jsonStr, prefs.customTtsJsonAudioField.ifBlank { "url" })
                        ?: error("响应 JSON 中未找到音频链接字段「${prefs.customTtsJsonAudioField}」")
                    val dlReq = Request.Builder().url(audioUrl.trim()).get().build()
                    httpClient.newCall(dlReq).execute().use { dlResp ->
                        if (!dlResp.isSuccessful) error("拉取音频链接失败 (HTTP ${dlResp.code})")
                        dlResp.body?.bytes() ?: error("音频链接返回空数据")
                    }
                }
                else -> bodyBytes
            }
        }
    }

    private fun parseCustomHeaders(raw: String): Map<String, String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyMap()
        if (trimmed.startsWith("{")) {
            runCatching {
                val obj = JsonParser.parseString(trimmed).asJsonObject
                val map = LinkedHashMap<String, String>()
                for ((k, v) in obj.entrySet()) {
                    if (v.isJsonPrimitive) map[k.trim()] = v.asString.trim()
                }
                return map
            }
        }
        val map = LinkedHashMap<String, String>()
        trimmed.lines().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun extractJsonStringByPath(jsonStr: String, dotPath: String): String? {
        val root: JsonElement = runCatching { JsonParser.parseString(jsonStr) }.getOrNull() ?: return null
        var cur: JsonElement? = root
        for (part in dotPath.split('.').map { it.trim() }.filter { it.isNotEmpty() }) {
            cur = when {
                cur == null -> null
                cur.isJsonObject -> cur.asJsonObject.get(part)
                cur.isJsonArray -> part.toIntOrNull()?.let { idx ->
                    val arr = cur.asJsonArray
                    if (idx in 0 until arr.size()) arr[idx] else null
                }
                else -> null
            }
        }
        return cur?.takeIf { it.isJsonPrimitive }?.asString
    }

    private fun decodeHex(hex: String): ByteArray {
        val clean = hex.removePrefix("0x").replace(Regex("\\s+"), "")
        require(clean.length >= 2 && clean.length % 2 == 0) { "Hex 音频数据格式无效" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Hex 音频数据包含非法字符" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun escapeJsonInner(raw: String): String {
        val quoted = gson.toJson(raw)
        return if (quoted.length >= 2 && quoted.startsWith("\"") && quoted.endsWith("\"")) {
            quoted.substring(1, quoted.length - 1)
        } else {
            quoted
        }
    }

    fun updateSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 3.0f)
        mainHandler.post {
            systemTts?.setSpeechRate(clamped)
            exoPlayer?.playbackParameters = PlaybackParameters(clamped)
        }
    }

    fun stopCurrent() {
        val myToken = playbackToken.incrementAndGet()
        isAuditionActive = false
        activeAuditionJob?.cancel()
        activeAuditionJob = null
        activeUtteranceId = null
        pendingSystemSpeech = null
        onParagraphDoneCallback = null
        onPlaybackErrorCallback = null
        onChapterDurationReadyCallback = null
        onChapterPositionTickCallback = null
        activeEdgeSession?.cancelAll()
        activeEdgeSession = null
        isChapterAudioActive = false
        stopPositionTicker()
        currentPlaybackJob?.cancel()
        currentPlaybackJob = null
        val stopBlock = {
            if (myToken == playbackToken.get()) {
                runCatching { systemTts?.stop() }
                runCatching { exoPlayer?.stop() }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopBlock()
        } else {
            mainHandler.post(stopBlock)
        }
    }

    fun release() {
        stopAudition()
        stopCurrent()
        prefetchJobs.values.forEach { it.cancel() }
        prefetchJobs.clear()
        inFlightAudioJobs.values.forEach { it.cancel() }
        inFlightAudioJobs.clear()
        localNeuralEngine.release()
        mainHandler.post {
            runCatching { systemTts?.shutdown() }
            systemTts = null
            systemTtsReady = false
            runCatching { exoPlayer?.release() }
            exoPlayer = null
        }
    }

    internal fun edgeChapterCacheKey(
        bookId: String,
        chapterIndex: Int,
        paragraphs: List<String>,
        prefs: AppPreferences,
        prosody: ResolvedEdgeProsody,
        cleanupSignature: String = ""
    ): String {
        // Keyed on FULL normalized spoken chapter content SHA-256 (NOT chapterIndex!) plus optional
        // cleanup signature so:
        // - any single character edit or cleanup rule toggle invalidates the old Edge audio cache immediately;
        // - cleanup disabled keeps the exact legacy key format;
        // - chapter insertion/deletion/reordering with unchanged text reuses the valid cache.
        val contentFingerprint = ChapterContentFingerprint.computeFromParagraphs(paragraphs).orEmpty()
        val sigPart = if (cleanupSignature.isNotBlank()) "|cleanup:$cleanupSignature" else ""
        val raw = "$bookId|$contentFingerprint$sigPart|${prefs.neuralVoiceId}|${prosody.azureStyle}|${prosody.styleIntensity}|${prosody.rateAttr}|${prosody.pitchAttr}|${prosody.volumeAttr}"
        val md = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun trimEdgeChapterCacheIfNeeded(keepDir: File? = null) {
        val dirs = edgeChapterCacheDir.listFiles()?.filter { it.isDirectory } ?: return
        var total = dirs.sumOf { d -> d.listFiles()?.sumOf { it.length() } ?: 0L }
        val maxBytes = 120L * 1024L * 1024L
        if (total <= maxBytes) return
        for (dir in dirs.sortedBy { it.lastModified() }) {
            if (total <= maxBytes / 2) break
            if (keepDir != null && dir.absolutePath == keepDir.absolutePath) continue
            val size = dir.listFiles()?.sumOf { it.length() } ?: 0L
            if (dir.deleteRecursively()) {
                total -= size
            }
        }
    }

    private fun trimCacheIfNeeded() {
        val files = audioCacheDir.listFiles()?.filter { it.isFile && it.extension != "tmp" && !it.name.startsWith("sample-") } ?: return
        val total = files.sumOf { it.length() }
        val maxBytes = 60L * 1024L * 1024L
        if (total > maxBytes) {
            var current = total
            for (f in files.sortedBy { it.lastModified() }) {
                if (current <= maxBytes / 2) break
                val len = f.length()
                if (f.delete()) current -= len
            }
        }
    }

    private fun cacheKey(prefs: AppPreferences, text: String): String {
        val voiceKey = when (prefs.ttsEngineType) {
            TtsEngineType.LOCAL_NEURAL_TTS -> {
                val sid = com.example.audio.localneural.LocalNeuralModelCatalog.resolveSpeakerId(
                    voiceId = prefs.neuralVoiceId,
                    modelId = prefs.localNeuralModelId,
                    defaultSid = prefs.localNeuralSpeakerId
                )
                "pcm1|${prefs.localNeuralModelId}|sid=$sid"
            }
            TtsEngineType.CUSTOM_HTTP -> "${prefs.customTtsUrl}|${prefs.customTtsVoice}|${prefs.customTtsBodyTemplate}"
            TtsEngineType.EDGE_TTS_PROXY, TtsEngineType.AZURE_SPEECH -> {
                val p = resolveProsody(prefs)
                "${prefs.neuralVoiceId}|${p.azureStyle}|${p.styleIntensity}|${p.rateAttr}|${p.pitchAttr}|${p.volumeAttr}"
            }
            else -> prefs.neuralVoiceId
        }
        val raw = "${prefs.ttsEngineType.name}|$voiceKey|$text"
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }
    }

    /**
     * Synthesizes a single chapter chunk for persistent offline storage (Phase 2.4).
     * Returns real audio bytes, duration estimate/measurement, and Edge SentenceBoundary cues.
     */
    suspend fun synthesizeChunkForOffline(
        chunk: EdgeChapterChunkPlan,
        voiceId: String,
        prefs: AppPreferences
    ): com.example.audio.offline.SynthesizedChunkResult = withContext(Dispatchers.IO) {
        val effectivePrefs = prefs.copy(neuralVoiceId = voiceId.ifBlank { prefs.speechVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" } })
        val pauseMs = chunk.segments.lastOrNull()?.pauseAfterMs ?: 0
        when (effectivePrefs.ttsEngineType) {
            TtsEngineType.LOCAL_NEURAL_TTS -> {
                val res = localNeuralEngine.synthesizeToWav(
                    text = chunk.text,
                    voiceId = effectivePrefs.neuralVoiceId,
                    speed = 1.0f,
                    preferredModelId = effectivePrefs.localNeuralModelId,
                    defaultSpeakerId = effectivePrefs.localNeuralSpeakerId,
                    allowModelFallback = false
                )
                com.example.audio.offline.SynthesizedChunkResult(
                    audioBytes = res.wavBytes,
                    durationMs = res.durationMs
                )
            }
            TtsEngineType.EDGE_TTS_PROXY -> {
                val prosody = resolveProsody(effectivePrefs)
                val res = edgeTtsClient.synthesizeTimed(
                    rawText = chunk.text,
                    voiceId = effectivePrefs.neuralVoiceId,
                    rate = prosody.rateAttr,
                    pitch = prosody.pitchAttr,
                    volume = prosody.volumeAttr
                )
                val estDur = res.durationMs.takeIf { it > 0L }
                    ?: EdgeChapterPlanner.estimateDurationMs(chunk.text, effectivePrefs.edgeTtsRatePercent)
                com.example.audio.offline.SynthesizedChunkResult(
                    audioBytes = res.audioBytes,
                    durationMs = estDur,
                    cues = res.cues
                )
            }
            TtsEngineType.AZURE_SPEECH -> {
                val bytes = requestAzureSpeech(chunk.text, effectivePrefs, pauseMs)
                com.example.audio.offline.SynthesizedChunkResult(
                    audioBytes = bytes,
                    durationMs = EdgeChapterPlanner.estimateDurationMs(chunk.text, effectivePrefs.edgeTtsRatePercent)
                )
            }
            TtsEngineType.CUSTOM_HTTP -> {
                val bytes = requestCustomHttpTts(chunk.text, effectivePrefs)
                com.example.audio.offline.SynthesizedChunkResult(
                    audioBytes = bytes,
                    durationMs = EdgeChapterPlanner.estimateDurationMs(chunk.text, effectivePrefs.edgeTtsRatePercent)
                )
            }
            TtsEngineType.SYSTEM_TTS -> {
                error("系统 TTS 引擎不支持离线文件预生成，请切换微软 Edge / Azure / 自定义 HTTP 引擎")
            }
        }
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
