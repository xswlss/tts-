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
import com.example.data.local.AppPreferences
import com.example.data.local.ResolvedEdgeProsody
import com.example.data.local.TtsEngineType
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class TtsEngineManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()
    private val edgeDirectClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val edgeTtsClient = EdgeTtsClient(edgeDirectClient)
    @Volatile
    private var preferVpsEdgeRelay: Boolean = false
    @Volatile
    var lastEdgeRouteLabel: String = "微软官方直连"
        private set

    private val audioCacheDir: File by lazy {
        File(context.cacheDir, "tts_audio").apply { mkdirs() }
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

    @Volatile
    var isChapterAudioActive: Boolean = false
        private set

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
                                stopPositionTicker()
                                onPlaybackErrorCallback?.invoke("音频解码播放异常：${error.localizedMessage ?: "未知错误"}")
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
                if (utteranceId == activeUtteranceId) {
                    mainHandler.post { onParagraphDoneCallback?.invoke() }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == activeUtteranceId) {
                    mainHandler.post { onPlaybackErrorCallback?.invoke("系统 TTS 朗读失败，请检查设备语音引擎") }
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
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

        mainHandler.post {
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
        mainHandler.post {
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

    private fun startPositionTicker() {
        stopPositionTicker()
        positionTickerJob = mainScope.launch {
            while (isActive && isChapterAudioActive) {
                val player = exoPlayer
                if (player != null) {
                    val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    if (dur > 0L && !chapterDurationNotified) {
                        chapterDurationNotified = true
                        onChapterDurationReadyCallback?.invoke(dur)
                    }
                    onChapterPositionTickCallback?.invoke(pos, dur)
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
        onBufferingChanged: (Boolean) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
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
        val effectivePrefs = if (forceEngineOverride != null) prefs.copy(ttsEngineType = forceEngineOverride) else prefs

        when (effectiveEngine) {
            TtsEngineType.SYSTEM_TTS -> {
                onBufferingChanged(false)
                speakWithSystemTts(cleanText, effectivePrefs)
            }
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
        mainHandler.post {
            if (systemTtsReady) {
                execute()
            } else {
                pendingSystemSpeech = execute
            }
        }
    }

    private fun scheduleLookaheadPrefetch(lookaheadParagraphs: List<String>, prefs: AppPreferences) {
        lookaheadParagraphs.take(3).forEach { nextText ->
            val trimmed = nextText.trim()
            if (trimmed.isNotEmpty()) {
                val key = cacheKey(prefs, trimmed)
                if (!File(audioCacheDir, "$key.audio").exists() && !prefetchJobs.containsKey(key)) {
                    prefetchJobs[key] = scope.launch {
                        runCatching { fetchOrGetCachedAudioFile(trimmed, prefs) }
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
            val result = runCatching { fetchOrGetCachedAudioFile(text, prefs) }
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

    private fun fetchOrGetCachedAudioFile(text: String, prefs: AppPreferences): File {
        val key = cacheKey(prefs, text)
        val outFile = File(audioCacheDir, "$key.audio")
        if (outFile.exists() && outFile.length() > 128) {
            outFile.setLastModified(System.currentTimeMillis())
            return outFile
        }

        val audioBytes = when (prefs.ttsEngineType) {
            TtsEngineType.AZURE_SPEECH -> requestAzureSpeech(text, prefs)
            TtsEngineType.EDGE_TTS_PROXY -> requestEdgeTtsProxy(text, prefs)
            TtsEngineType.CUSTOM_HTTP -> requestCustomHttpTts(text, prefs)
            TtsEngineType.SYSTEM_TTS -> error("Invalid state")
        }

        require(audioBytes.size > 128) { "TTS 服务返回的音频数据为空" }
        val tmpFile = File(audioCacheDir, "$key.tmp")
        tmpFile.writeBytes(audioBytes)
        if (outFile.exists()) outFile.delete()
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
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

    private fun requestAzureSpeech(text: String, prefs: AppPreferences): ByteArray {
        require(prefs.azureApiKey.isNotBlank()) { "请先在「我的 → 朗读音色与接口」填写 Azure Speech Key" }
        val region = prefs.azureRegion.ifBlank { "eastasia" }
        val voice = prefs.neuralVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
        val prosody = resolveProsody(prefs)
        val escaped = escapeXml(text)
        val innerProsody =
            "<prosody rate='${prosody.rateAttr}' pitch='${prosody.pitchAttr}' volume='${prosody.volumeAttr}'>$escaped</prosody>"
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

    private fun requestEdgeTtsProxy(text: String, prefs: AppPreferences): ByteArray {
        val voice = prefs.neuralVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
        val prosody = resolveProsody(prefs)
        val canUseVps = prefs.isCloudApproved

        if (preferVpsEdgeRelay && canUseVps) {
            val vpsResult = runCatching { requestEdgeTtsViaVps(text, voice, prosody, prefs) }
            if (vpsResult.isSuccess) {
                lastEdgeRouteLabel = "服务器极速中转"
                return vpsResult.getOrThrow()
            }
            // VPS relay failed transiently; fall back to direct once
            val directResult = runCatching {
                edgeTtsClient.synthesize(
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
            edgeTtsClient.synthesize(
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
            val vpsResult = runCatching { requestEdgeTtsViaVps(text, voice, prosody, prefs) }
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
        activeUtteranceId = null
        isChapterAudioActive = false
        stopPositionTicker()
        currentPlaybackJob?.cancel()
        currentPlaybackJob = null
        mainHandler.post {
            runCatching { systemTts?.stop() }
            runCatching { exoPlayer?.stop() }
        }
    }

    fun release() {
        stopCurrent()
        prefetchJobs.values.forEach { it.cancel() }
        prefetchJobs.clear()
        mainHandler.post {
            runCatching { systemTts?.shutdown() }
            systemTts = null
            systemTtsReady = false
            runCatching { exoPlayer?.release() }
            exoPlayer = null
        }
    }

    private fun trimCacheIfNeeded() {
        val files = audioCacheDir.listFiles()?.filter { it.isFile } ?: return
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

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
