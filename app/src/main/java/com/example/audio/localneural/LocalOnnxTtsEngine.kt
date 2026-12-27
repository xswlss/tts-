package com.example.audio.localneural

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class LocalSynthResult(
    val wavBytes: ByteArray,
    val durationMs: Long,
    val sampleRate: Int,
    val speakerId: Int,
    val effectiveModelId: String
)

/**
 * On-device multi-speaker neural TTS wrapper around official `sherpa-onnx` v2.0.4.
 *
 * Guarantees:
 * - Lazy initialization under a [Mutex]; never loads native `.so` in constructor or `Application.onCreate()`.
 * - Built-in `vits-icefall-zh-aishell3` (174 Chinese speakers) loads directly from APK assets.
 * - Optional downloaded `kokoro-int8-multi-lang-v1_1` loads from `filesDir`, with automatic
 *   fallback to built-in VITS if not yet installed.
 * - Produces clean 16-bit mono PCM WAV bytes compatible with Media3 ExoPlayer and offline chunk storage.
 */
class LocalOnnxTtsEngine(
    private val context: Context,
    private val modelManager: LocalNeuralModelManager
) {
    private val mutex = Mutex()
    private var loadedTts: OfflineTts? = null
    private var loadedModelId: String? = null
    private var loadedNumSpeakers: Int = 174

    /** Test seam for deterministic JVM unit tests without loading ARM64 native `.so`. */
    @Volatile
    internal var synthesizerOverrideForTest: (
        (text: String, modelId: String, speakerId: Int, speed: Float) -> Pair<FloatArray, Int>
    )? = null

    suspend fun synthesizeToWav(
        text: String,
        voiceId: String,
        speed: Float,
        preferredModelId: String,
        defaultSpeakerId: Int = 10
    ): LocalSynthResult = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty()) { "朗读文本不能为空" }
        val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
        val effectiveModelId = if (
            preferredModelId == LocalNeuralModelCatalog.KOKORO_V1_1_ID &&
            modelManager.isKokoroInstalled()
        ) {
            LocalNeuralModelCatalog.KOKORO_V1_1_ID
        } else {
            LocalNeuralModelCatalog.VITS_AISHELL3_ID
        }

        val testOverride = synthesizerOverrideForTest
        if (testOverride != null) {
            val numSpk = LocalNeuralModelCatalog.modelById(effectiveModelId).numSpeakers
            val sid = LocalNeuralModelCatalog.resolveSpeakerId(voiceId, effectiveModelId, defaultSpeakerId, numSpk)
            val (samples, sr) = testOverride(cleanText, effectiveModelId, sid, clampedSpeed)
            val wav = encodePcm16Wav(samples, sr)
            val durMs = computeDurationMs(samples.size, sr)
            return@withContext LocalSynthResult(wav, durMs, sr, sid, effectiveModelId)
        }

        mutex.withLock {
            val tts = ensureLoadedLocked(effectiveModelId)
            val sid = LocalNeuralModelCatalog.resolveSpeakerId(
                voiceId = voiceId,
                modelId = effectiveModelId,
                defaultSid = defaultSpeakerId,
                numSpeakers = loadedNumSpeakers
            )
            val generated = tts.generate(text = cleanText, sid = sid, speed = clampedSpeed)
            val sr = generated.sampleRate.coerceAtLeast(8000)
            val wav = encodePcm16Wav(generated.samples, sr)
            val durMs = computeDurationMs(generated.samples.size, sr)
            LocalSynthResult(wav, durMs, sr, sid, effectiveModelId)
        }
    }

    private fun ensureLoadedLocked(modelId: String): OfflineTts {
        val existing = loadedTts
        if (existing != null && loadedModelId == modelId) return existing
        existing?.release()
        loadedTts = null
        loadedModelId = null

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val created = if (modelId == LocalNeuralModelCatalog.KOKORO_V1_1_ID) {
            val dir = modelManager.modelDir(modelId)
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = "${dir.absolutePath}/${modelManager.kokoroModelFileName()}",
                        voices = "${dir.absolutePath}/voices.bin",
                        tokens = "${dir.absolutePath}/tokens.txt",
                        lexicon = modelManager.resolveKokoroLexiconPaths()
                    ),
                    numThreads = threads,
                    debug = false,
                    provider = "cpu"
                ),
                ruleFsts = modelManager.resolveKokoroRuleFsts()
            )
            OfflineTts(assetManager = null, config = config)
        } else {
            val assetDir = LocalNeuralModelCatalog.VITS_AISHELL3_ID
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = "$assetDir/model.onnx",
                        lexicon = "$assetDir/lexicon.txt",
                        tokens = "$assetDir/tokens.txt"
                    ),
                    numThreads = threads,
                    debug = false,
                    provider = "cpu"
                ),
                ruleFars = "$assetDir/rule.far"
            )
            OfflineTts(assetManager = context.assets, config = config)
        }
        loadedTts = created
        loadedModelId = modelId
        loadedNumSpeakers = created.numSpeakers().coerceAtLeast(1)
        return created
    }

    fun release() {
        runCatching { loadedTts?.release() }
        loadedTts = null
        loadedModelId = null
    }

    companion object {
        fun computeDurationMs(sampleCount: Int, sampleRate: Int): Long {
            if (sampleCount <= 0 || sampleRate <= 0) return 100L
            return ((sampleCount.toLong() * 1000L) / sampleRate.toLong()).coerceAtLeast(100L)
        }

        /** Encodes normalized float PCM samples `[-1f, 1f]` into a standard 16-bit mono WAV container. */
        fun encodePcm16Wav(samples: FloatArray, sampleRate: Int): ByteArray {
            val sr = sampleRate.coerceAtLeast(8000)
            val dataSize = samples.size * 2
            val totalSize = 44 + dataSize
            val out = ByteArrayOutputStream(totalSize)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataSize)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16) // PCM chunk size
            header.putShort(1) // PCM format
            header.putShort(1) // mono
            header.putInt(sr)
            header.putInt(sr * 2) // byte rate
            header.putShort(2) // block align
            header.putShort(16) // bits per sample
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataSize)
            out.write(header.array())

            val pcmBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val clamped = s.coerceIn(-1f, 1f)
                pcmBuf.putShort((clamped * 32767f).toInt().toShort())
            }
            out.write(pcmBuf.array())
            return out.toByteArray()
        }
    }
}
