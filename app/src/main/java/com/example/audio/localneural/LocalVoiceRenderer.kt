package com.example.audio.localneural

import android.content.res.AssetManager
import java.io.File
import java.lang.reflect.InvocationTargetException

/**
 * Single owner on the worker's synthesis thread. Never call native release from UI callbacks.
 *
 * Uses reflection to bridge `com.k2fsa.sherpa.onnx.*` so the app still compiles and runs in
 * environments where the gitignored `app/libs/sherpa-onnx-*.aar` is not present (while preserving
 * identical native execution whenever the AAR is packaged, such as in CI/release builds).
 */
internal class LocalVoiceRenderer : AutoCloseable {
    private var loaded: Any? = null
    private var key: String? = null

    fun render(dir: File, model: String, text: String, speaker: Int, speed: Float): LocalSynthResult {
        val kokoro = model == LocalNeuralModelCatalog.KOKORO_V1_1_ID
        fun path(name: String): String = File(dir, name).also {
            require(it.isFile && it.length() > 0) { "模型缺少 $name，请重新安装模型" }
        }.absolutePath
        val modelPath = path(if (kokoro && File(dir, "model.int8.onnx").isFile) "model.int8.onnx" else "model.onnx")
        val identity = "$modelPath|${File(modelPath).lastModified()}"
        if (key != identity) {
            close()
            val offlineTtsClass = loadSherpaClass("com.k2fsa.sherpa.onnx.OfflineTts")
            val ttsConfigClass = loadSherpaClass("com.k2fsa.sherpa.onnx.OfflineTtsConfig")
            val modelConfigClass = loadSherpaClass("com.k2fsa.sherpa.onnx.OfflineTtsModelConfig")

            val tokens = path("tokens.txt")
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 3)

            val modelConfig = modelConfigClass.getDeclaredConstructor().newInstance()
            if (kokoro) {
                val kokoroClass = loadSherpaClass("com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig")
                val kokoroConfig = kokoroClass.getDeclaredConstructor().newInstance()
                invokeSetter(kokoroConfig, "setModel", String::class.java, modelPath)
                invokeSetter(kokoroConfig, "setVoices", String::class.java, path("voices.bin"))
                invokeSetter(kokoroConfig, "setTokens", String::class.java, tokens)
                invokeSetter(
                    kokoroConfig,
                    "setLexicon",
                    String::class.java,
                    listOf("lexicon-zh.txt", "lexicon-us-en.txt").joinToString(",") { path(it) }
                )
                invokeSetter(modelConfig, "setKokoro", kokoroClass, kokoroConfig)
            } else {
                val vitsClass = loadSherpaClass("com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig")
                val vitsConfig = vitsClass.getDeclaredConstructor().newInstance()
                invokeSetter(vitsConfig, "setModel", String::class.java, modelPath)
                invokeSetter(vitsConfig, "setTokens", String::class.java, tokens)
                invokeSetter(vitsConfig, "setLexicon", String::class.java, path("lexicon.txt"))
                invokeSetter(modelConfig, "setVits", vitsClass, vitsConfig)
            }
            invokeSetter(modelConfig, "setNumThreads", Int::class.javaPrimitiveType!!, threads)
            invokeSetter(modelConfig, "setProvider", String::class.java, "cpu")

            val rules = if (kokoro) listOf("phone-zh", "date-zh", "number-zh")
                else listOf("phone", "date", "number", "new_heteronym")
            val ttsConfig = ttsConfigClass.getDeclaredConstructor().newInstance()
            invokeSetter(ttsConfig, "setModel", modelConfigClass, modelConfig)
            invokeSetter(ttsConfig, "setRuleFsts", String::class.java, rules.joinToString(",") { path("$it.fst") })

            // Resolve the runtime packaged with this JNI build first.
            try {
                System.loadLibrary("onnxruntime")
            } catch (err: UnsatisfiedLinkError) {
                throw IllegalStateException("当前安装包未包含离线语音运行库，请切换微软 Edge 语音或系统语音", err)
            }
            val ctor = offlineTtsClass.getConstructor(AssetManager::class.java, ttsConfigClass)
            loaded = unwrapInvocation { ctor.newInstance(null, ttsConfig) }
            key = identity
        }
        val tts = checkNotNull(loaded)
        val count = unwrapInvocation {
            tts.javaClass.getMethod("numSpeakers").invoke(tts) as Int
        }
        require(speaker in 0 until count) { "音色编号 $speaker 不可用，请在 0 到 ${count - 1} 之间选择" }
        val audio = unwrapInvocation {
            tts.javaClass.getMethod(
                "generate",
                String::class.java,
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType
            ).invoke(tts, text, speaker, speed)
        } ?: error("当前音色没有生成可播放的声音，请更换音色或改用系统语音")
        val samples = unwrapInvocation {
            audio.javaClass.getMethod("getSamples").invoke(audio) as FloatArray
        }
        val rate = unwrapInvocation {
            audio.javaClass.getMethod("getSampleRate").invoke(audio) as Int
        }
        require(rate in 8000..96000 && samples.isNotEmpty() &&
            samples.any { it.isFinite() && kotlin.math.abs(it) > 0.0001f }) {
            "当前音色没有生成可播放的声音，请更换音色或改用系统语音"
        }
        return LocalSynthResult(LocalOnnxTtsEngine.encodePcm16Wav(samples, rate),
            LocalOnnxTtsEngine.computeDurationMs(samples.size, rate), rate, speaker, model)
    }

    override fun close() {
        val old = loaded
        loaded = null
        key = null
        if (old != null) {
            runCatching { old.javaClass.getMethod("release").invoke(old) }
        }
    }

    private fun loadSherpaClass(name: String): Class<*> = try {
        Class.forName(name)
    } catch (err: ClassNotFoundException) {
        throw IllegalStateException("当前安装包未包含本地离线语音引擎，请先切换为微软 Edge 语音或系统语音", err)
    }

    private fun invokeSetter(target: Any, methodName: String, paramType: Class<*>, value: Any?) {
        unwrapInvocation {
            target.javaClass.getMethod(methodName, paramType).invoke(target, value)
        }
    }

    private inline fun <T> unwrapInvocation(block: () -> T): T = try {
        block()
    } catch (e: InvocationTargetException) {
        throw (e.targetException ?: e)
    }
}

/** Bound the input to a single native call, even if smart segmentation is disabled. */
internal object LocalSpeechText {
    private const val BREAKS = "。！？；，、：…!?;,\n "
    fun split(input: String, limit: Int = 64): List<String> {
        require(limit >= 4)
        val text = input.trim()
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + limit, text.length)
            if (end < text.length) {
                if (text[end].isLowSurrogate()) end--
                val split = (end - 1 downTo start + limit / 2).firstOrNull { text[it] in BREAKS }
                if (split != null) end = split + 1
            }
            val part = text.substring(start, end).trim()
            if (part.any { it.isLetterOrDigit() }) result.add(part)
            start = end
        }
        return result
    }
}
