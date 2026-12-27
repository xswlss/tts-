package com.example.audio.localneural

import android.app.Service
import android.content.Intent
import android.os.*
import java.io.File
import java.security.MessageDigest

/** Remote private process. A native abort disconnects the client without taking down the reader. */
class NeuralSpeechService : Service() {
    private val thread = HandlerThread("voice-render")
    private val renderer = LocalVoiceRenderer()
    private lateinit var worker: Handler
    private lateinit var endpoint: Messenger

    override fun onCreate() {
        super.onCreate()
        thread.start()
        worker = Handler(thread.looper) { request ->
            val reply = Message.obtain().apply { arg1 = request.arg1 }
            val args = request.data
            @Suppress("DEPRECATION")
            val output = args.getParcelable<ParcelFileDescriptor>("out")
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(requireNotNull(output)).use { stream ->
                    val model = args.getString("model").orEmpty()
                    val dir = if (model == LocalNeuralModelCatalog.KOKORO_V1_1_ID) {
                        File(filesDir, "local_tts_models/$model")
                    } else {
                        require(model == LocalNeuralModelCatalog.VITS_AISHELL3_ID)
                        builtInFiles()
                    }
                    val audio = renderer.render(dir, model, args.getString("text").orEmpty(),
                        args.getInt("speaker"), args.getFloat("speed", 1f))
                    stream.write(audio.wavBytes)
                    reply.arg2 = audio.sampleRate
                }
            } catch (err: Throwable) {
                runCatching { renderer.close() }
                reply.data = Bundle().apply { putString("error", err.message?.take(180) ?: "本地模型无法启动") }
            }
            runCatching { request.replyTo.send(reply) }
            true
        }
        endpoint = Messenger(worker)
    }

    // Only unpack required files. The 181 MB rule archive is not used on mobile.
    private var installed: File? = null
    private fun builtInFiles(): File {
        installed?.let { return it }
        val dir = File(noBackupFilesDir, "vits-aishell3-v1")
        check(dir.isDirectory || dir.mkdirs()) { "无法创建语音目录，请检查存储空间" }
        for ((name, expected) in LocalNeuralModelCatalog.builtInFiles) {
            val dest = File(dir, name)
            fun good(file: File): Boolean {
                if (!file.isFile) return false
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { input ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                    }
                }
                return digest.digest().joinToString("") { "%02x".format(it) } == expected
            }
            if (!good(dest)) {
                val temp = File(dir, "$name.part")
                try {
                    assets.open("${LocalNeuralModelCatalog.VITS_AISHELL3_ID}/$name").use { input ->
                        temp.outputStream().use { input.copyTo(it, 65536) }
                    }
                    check(good(temp)) { "内置模型文件不完整，请重新安装完整安装包" }
                    check(temp.renameTo(dest)) { "无法写入模型文件，请保留至少 40 MB 空间" }
                } finally {
                    temp.delete()
                }
            }
        }
        installed = dir
        return dir
    }

    override fun onBind(intent: Intent) = endpoint.binder
    override fun onDestroy() {
        worker.post { renderer.close() }
        thread.quitSafely()
        super.onDestroy()
    }
}
