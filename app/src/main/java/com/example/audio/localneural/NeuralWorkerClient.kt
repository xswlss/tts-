package com.example.audio.localneural

import android.content.*
import android.os.*
import kotlinx.coroutines.*
import java.io.File

/** All connection state lives on Main. Only a descriptor, never a large PCM buffer, crosses Binder. */
internal class NeuralWorkerClient(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var connection: Connection? = null
    private var nextId = 0
    private val idle = Runnable { disconnect() }

    private inner class Connection : ServiceConnection {
        val ready = CompletableDeferred<Messenger>()
        var pending: CompletableDeferred<Message>? = null
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            ready.complete(Messenger(binder))
        }
        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) = lost()
        fun lost() {
            if (connection === this) disconnect()
        }
    }

    private fun disconnect() {
        main.removeCallbacks(idle)
        val conn = connection ?: return
        connection = null
        val failure = IllegalStateException("本地语音进程已退出，请重试或切换系统语音")
        conn.ready.completeExceptionally(failure)
        conn.pending?.completeExceptionally(failure)
        runCatching { context.unbindService(conn) }
    }

    fun release() { main.post { disconnect() } }

    suspend fun generate(text: String, model: String, sid: Int, speed: Float): LocalSynthResult {
        val temp = File.createTempFile("neural-", ".pcm.wav", context.cacheDir)
        try {
            val reply = withContext(Dispatchers.Main.immediate) {
                main.removeCallbacks(idle)
                val conn = connection ?: Connection().also {
                    check(context.bindService(Intent(context, NeuralSpeechService::class.java),
                        it, Context.BIND_AUTO_CREATE)) { "无法启动本地合成服务" }
                    connection = it
                }
                val result = CompletableDeferred<Message>()
                conn.pending = result
                val id = ++nextId
                try {
                    withTimeoutOrNull(45_000L) {
                        val worker = conn.ready.await()
                        val receiver = Messenger(Handler(Looper.getMainLooper()) { msg ->
                            if (msg.arg1 == id) result.complete(Message.obtain(msg))
                            true
                        })
                        ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_WRITE_ONLY).use { fd ->
                            worker.send(Message.obtain().apply {
                                arg1 = id
                                replyTo = receiver
                                data = Bundle().apply {
                                    putString("text", text)
                                    putString("model", model)
                                    putFloat("speed", speed)
                                    putInt("speaker", sid)
                                    putParcelable("out", fd)
                                }
                            })
                        }
                        result.await()
                    } ?: run {
                        disconnect()
                        error("本地合成超时，建议切回内置 VITS 或系统语音")
                    }
                } catch (err: RemoteException) {
                    disconnect()
                    throw IllegalStateException("本地合成服务已断开，请重试", err)
                } finally {
                    if (conn.pending === result) conn.pending = null
                    if (conn === connection) main.postDelayed(idle, 60_000L)
                }
            }
            val rate = reply.arg2
            val failure = reply.data.getString("error")
            reply.recycle()
            if (!failure.isNullOrEmpty()) error(failure)
            check(rate in 8000..96000 && temp.length() > 128) { "合成结果为空，请重试" }
            val wav = temp.readBytes()
            return LocalSynthResult(wav, LocalOnnxTtsEngine.computeDurationMs((wav.size - 44) / 2, rate),
                rate, sid, model)
        } finally {
            temp.delete()
        }
    }
}
