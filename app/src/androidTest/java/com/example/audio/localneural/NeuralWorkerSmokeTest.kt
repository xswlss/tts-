package com.example.audio.localneural

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.audio.TtsEngineManager
import com.example.data.local.AppPreferences
import com.example.data.local.TtsEngineType
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** On an arm64 target, exercise the shipped model, native process, Binder and real Media3 listener. */
@RunWith(AndroidJUnit4::class)
class NeuralWorkerSmokeTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun builtInSpeakerProducesAudiblePcmAndCanRebind() = runBlocking {
        val models = LocalNeuralModelManager(context)
        assertTrue(models.isBuiltInVitsAvailable())
        val engine = LocalOnnxTtsEngine(context, models)
        for (sid in listOf(10, 173)) {
            try {
                val wav = withTimeout(60_000L) {
                    engine.synthesizeToWav("窗外的雨停了。", "local_sid_$sid", 1f,
                        LocalNeuralModelCatalog.VITS_AISHELL3_ID)
                }
                assertEquals(sid, wav.speakerId)
                assertTrue(wav.durationMs > 300L)
                val bytes = ByteBuffer.wrap(wav.wavBytes).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(wav.wavBytes.size - 44, bytes.getInt(40))
                assertTrue((44 until wav.wavBytes.size step 2).any { kotlin.math.abs(bytes.getShort(it).toInt()) > 80 })
            } finally {
                engine.release()
            }
        }
    }

    @Test fun previewAndParagraphFinishWithNoSystemOrNetworkFallback() = runBlocking {
        val manager = TtsEngineManager(context)
        val prefs = AppPreferences(ttsEngineType = TtsEngineType.LOCAL_NEURAL_TTS,
            localNeuralSpeakerId = 10, autoFallbackToSystemTts = false)
        try {
            manager.initialize {}
            withTimeout(120_000L) {
                withContext(Dispatchers.Main) {
                    manager.auditionText("你好，这是试听。", prefs).getOrThrow()
                    val done = CompletableDeferred<Unit>()
                    manager.speakParagraph("清晨的第一缕阳光照进屋内，街道上已经传来了熟悉的脚步声。".repeat(3),
                        emptyList(), prefs, onBufferingChanged = {},
                        onDone = { done.complete(Unit) },
                        onError = { done.completeExceptionally(IllegalStateException(it)) })
                    done.await()
                }
            }
        } finally {
            withContext(Dispatchers.Main) { manager.release() }
        }
    }
}
