package com.example.audio.localneural

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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

/** Serializes inference in a private process. Only WAV data comes back to the player. */
class LocalOnnxTtsEngine(
    private val context: Context,
    private val modelManager: LocalNeuralModelManager
) {
    private val mutex = Mutex()
    private val client = NeuralWorkerClient(context.applicationContext)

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
        defaultSpeakerId: Int = 10,
        allowModelFallback: Boolean = true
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

        // Never put a VITS waveform under a Kokoro voice key or label it a Kokoro audition.
        check(allowModelFallback || preferredModelId == effectiveModelId) {
            "所选模型不可用，请切换到内置 VITS 或重新下载 Kokoro"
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

        val sid = LocalNeuralModelCatalog.resolveSpeakerId(voiceId, effectiveModelId, defaultSpeakerId)
        val parts = LocalSpeechText.split(cleanText)
        require(parts.isNotEmpty()) { "没有可朗读的文字" }
        var first: LocalSynthResult? = null
        val combined = if (parts.size > 1) ByteArrayOutputStream() else null
        for (part in parts) {
            ensureActive()
            val audio = mutex.withLock { client.generate(part, effectiveModelId, sid, clampedSpeed) }
            if (combined == null) return@withContext audio
            if (first == null) {
                first = audio
                combined.write(audio.wavBytes)
            } else {
                check(first.sampleRate == audio.sampleRate) { "语音采样率发生变化，请重试" }
                combined.write(audio.wavBytes, 44, audio.wavBytes.size - 44)
            }
        }
        val original = requireNotNull(first)
        val bytes = requireNotNull(combined).toByteArray()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(4, bytes.size - 8)
            putInt(40, bytes.size - 44)
        }
        original.copy(wavBytes = bytes, durationMs = computeDurationMs((bytes.size - 44) / 2, original.sampleRate))
    }

    fun release() = client.release()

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
            val header = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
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
            for (sample in samples) {
                val clamped = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
                header.putShort((clamped * 32767f).toInt().toShort())
            }
            return header.array()
        }
    }
}
