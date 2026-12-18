package com.example.audio

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.data.local.AppPreferences
import com.example.data.local.TtsEngineType
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class TtsEngineManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    private val audioCacheDir: File by lazy {
        File(context.cacheDir, "tts_audio").apply { mkdirs() }
    }

    // Engine 2: Android Native System TTS
    private var systemTts: TextToSpeech? = null
    @Volatile
    private var systemTtsReady = false
    private var activeUtteranceId: String? = null
    private var pendingSystemSpeech: (() -> Unit)? = null

    // Engine 1: Media3 ExoPlayer for Neural TTS MP3 playback
    private var exoPlayer: ExoPlayer? = null
    private var currentPlaybackJob: Job? = null
    private val prefetchJobs = ConcurrentHashMap<String, Job>()

    private var onParagraphDoneCallback: (() -> Unit)? = null
    private var onPlaybackErrorCallback: ((String) -> Unit)? = null
    private var onVoicesLoadedCallback: ((List<SystemVoiceInfo>) -> Unit)? = null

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
                                if (playbackState == Player.STATE_ENDED) {
                                    onParagraphDoneCallback?.invoke()
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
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

    fun speakParagraph(
        text: String,
        lookaheadParagraphs: List<String>,
        prefs: AppPreferences,
        onBufferingChanged: (Boolean) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
        stopCurrent()
        onParagraphDoneCallback = onDone
        onPlaybackErrorCallback = onError

        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            mainHandler.post { onDone() }
            return
        }

        when (prefs.ttsEngineType) {
            TtsEngineType.SYSTEM_TTS -> {
                onBufferingChanged(false)
                speakWithSystemTts(cleanText, prefs)
            }
            TtsEngineType.AZURE_SPEECH, TtsEngineType.EDGE_TTS_PROXY -> {
                speakWithNeuralTts(cleanText, lookaheadParagraphs, prefs, onBufferingChanged, onError)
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

    private fun speakWithNeuralTts(
        text: String,
        lookaheadParagraphs: List<String>,
        prefs: AppPreferences,
        onBufferingChanged: (Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        // Trigger background lookahead pre-fetching for next 2~3 paragraphs immediately
        lookaheadParagraphs.take(3).forEach { nextText ->
            val trimmed = nextText.trim()
            if (trimmed.isNotEmpty()) {
                val key = cacheKey(prefs, trimmed)
                if (!File(audioCacheDir, "$key.mp3").exists() && !prefetchJobs.containsKey(key)) {
                    prefetchJobs[key] = scope.launch {
                        runCatching { fetchOrGetCachedAudioFile(trimmed, prefs) }
                        prefetchJobs.remove(key)
                    }
                }
            }
        }

        currentPlaybackJob = scope.launch {
            val cached = File(audioCacheDir, "${cacheKey(prefs, text)}.mp3")
            if (!cached.exists()) {
                withContext(Dispatchers.Main) { onBufferingChanged(true) }
            }
            val result = runCatching { fetchOrGetCachedAudioFile(text, prefs) }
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
                    onError(err.message ?: "Neural TTS 请求失败，可切换回系统 TTS")
                }
            }
        }
    }

    private fun fetchOrGetCachedAudioFile(text: String, prefs: AppPreferences): File {
        val key = cacheKey(prefs, text)
        val outFile = File(audioCacheDir, "$key.mp3")
        if (outFile.exists() && outFile.length() > 128) {
            outFile.setLastModified(System.currentTimeMillis())
            return outFile
        }

        val audioBytes = when (prefs.ttsEngineType) {
            TtsEngineType.AZURE_SPEECH -> requestAzureSpeech(text, prefs)
            TtsEngineType.EDGE_TTS_PROXY -> requestEdgeTtsProxy(text, prefs)
            TtsEngineType.SYSTEM_TTS -> error("Invalid state")
        }

        require(audioBytes.size > 128) { "TTS 服务返回的音频数据为空" }
        val tmpFile = File(audioCacheDir, "$key.tmp")
        tmpFile.writeBytes(audioBytes)
        tmpFile.renameTo(outFile)
        trimCacheIfNeeded()
        return outFile
    }

    private fun requestAzureSpeech(text: String, prefs: AppPreferences): ByteArray {
        require(prefs.azureApiKey.isNotBlank()) { "请先在「我的 → TTS 设置」填写 Azure Speech Key" }
        val region = prefs.azureRegion.ifBlank { "eastasia" }
        val voice = prefs.neuralVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
        val escaped = escapeXml(text)
        val ssml = """
            <speak version='1.0' xml:lang='zh-CN'>
                <voice xml:lang='zh-CN' name='$voice'>$escaped</voice>
            </speak>
        """.trimIndent()

        val req = Request.Builder()
            .url("https://$region.tts.speech.microsoft.com/cognitiveservices/v1")
            .header("Ocp-Apim-Subscription-Key", prefs.azureApiKey)
            .header("Content-Type", "application/ssml+xml")
            .header("X-Microsoft-OutputFormat", "audio-24khz-48kbitrate-mono-mp3")
            .header("User-Agent", "AIFreeAudioBook/1.0")
            .post(ssml.toRequestBody("application/ssml+xml; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Azure Speech 请求失败 (HTTP ${resp.code})，请检查 Key 与 Region")
            }
            return resp.body?.bytes() ?: error("Azure 返回空音频流")
        }
    }

    private fun requestEdgeTtsProxy(text: String, prefs: AppPreferences): ByteArray {
        require(prefs.edgeProxyUrl.isNotBlank()) { "请先在「我的 → TTS 设置」填写 Edge-TTS 代理接口 URL" }
        val base = prefs.edgeProxyUrl.trim().trimEnd('/')
        val url = if (base.endsWith("/v1/audio/speech")) base else "$base/v1/audio/speech"
        val voice = prefs.neuralVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }

        val payload = gson.toJson(
            mapOf(
                "model" to "tts-1",
                "input" to text,
                "voice" to voice,
                "response_format" to "mp3",
                "speed" to 1.0
            )
        )
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))

        if (prefs.edgeProxyApiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${prefs.edgeProxyApiKey}")
        }

        httpClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Edge-TTS 代理失败 (HTTP ${resp.code})，请确认接口地址支持 POST /v1/audio/speech")
            }
            return resp.body?.bytes() ?: error("Edge-TTS 代理返回空音频")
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
        val maxBytes = 60L * 1024L * 1024L // 60 MB LRU cap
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
        val raw = "${prefs.ttsEngineType.name}|${prefs.neuralVoiceId}|$text"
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
