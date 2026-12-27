package com.example.audio.localneural

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audio.EdgeChapterChunkPlan
import com.example.audio.TtsEngineManager
import com.example.data.local.AppPreferences
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeuralRepairTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val local = TtsEngineType.LOCAL_NEURAL_TTS

    @Test fun longParagraphIsBoundedAndNoSurrogateIsCut() {
        val text = ("夜".repeat(63) + "🌙月光照在河面上，一道白光闪过。").repeat(50)
        val parts = LocalSpeechText.split(text)
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.length <= 64 && !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })
        assertTrue(LocalSpeechText.split("——…… ！ ").isEmpty())
    }

    @Test fun presetsStayDistinctAndRoundTripAcrossModels() {
        val catalog = LocalNeuralModelCatalog
        for (model in catalog.MODELS) {
            val other = catalog.MODELS.single { it.id != model.id }
            val ids = catalog.PRESETS.map { catalog.resolveSpeakerId(it.id, model.id) }
            assertEquals(ids.size, ids.toSet().size)
            ids.forEach { sid ->
                val switched = catalog.switchSpeaker(sid, model.id, other.id)
                assertTrue(switched in 0 until other.numSpeakers)
                assertEquals(sid, catalog.switchSpeaker(switched, other.id, model.id))
            }
        }
    }

    @Test fun builtInVoiceFilesMatchWorkerChecksums() {
        val catalog = LocalNeuralModelCatalog
        assertTrue(LocalNeuralModelManager(context).isBuiltInVitsAvailable())
        for ((file, expected) in catalog.builtInFiles) {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            context.assets.open("${catalog.VITS_AISHELL3_ID}/$file").use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            assertEquals(file, expected, digest.digest().joinToString("") { "%02x".format(it) })
        }
    }

    @Test fun corruptImportPreservesInstalledFilesAndAllowsRetry() = runBlocking {
        val models = LocalNeuralModelManager(context)
        val model = LocalNeuralModelCatalog.KOKORO_V1_1_ID
        val dir = models.modelDir(model).apply { mkdirs() }
        val marker = java.io.File(dir, "existing").apply { writeText("original") }
        val broken = java.io.File(context.cacheDir, "damaged.tar.bz2").apply { writeText("incomplete") }
        try {
            val result = models.downloadAndInstallKokoro(source = android.net.Uri.fromFile(broken))
            assertTrue(result.isFailure)
            assertFalse(models.downloadState.value.isDownloading)
            assertEquals("original", marker.readText())
            assertFalse(java.io.File(context.cacheDir, "$model.tar.bz2.part").exists())
            assertFalse(models.isKokoroInstalled())

            // The release verification machine may supply the original 140 MiB distribution.
            // Regular CI remains fully offline and never downloads a voice model for a unit test.
            val archive = System.getProperty("tts.test.kokoroArchive")
            if (!archive.isNullOrBlank()) {
                val installed = models.downloadAndInstallKokoro(source =
                    android.net.Uri.fromFile(java.io.File(archive))).getOrThrow()
                assertTrue(models.isCompleteKokoro(installed))
                assertTrue(models.isKokoroInstalled())
                assertFalse(marker.exists())
                assertTrue(models.deleteKokoroModel())
                assertFalse(models.isKokoroInstalled())
            }
        } finally {
            broken.delete()
            marker.delete()
        }
    }

    @Test fun pickerDoesNotOverwriteOnlineVoice() = runBlocking {
        val store = UserPreferencesRepository(context)
        val old = store.preferencesFlow.first()
        try {
            store.updateTtsSettings(engineType = local, neuralVoiceId = "zh-CN-YunxiNeural")
            store.updateTtsSettings(localNeuralModelId = LocalNeuralModelCatalog.VITS_AISHELL3_ID,
                neuralVoiceId = "local_sid_173")
            val saved = store.preferencesFlow.first()
            assertEquals("local_sid_173", saved.speechVoiceId)
            assertEquals(173, saved.localNeuralSpeakerId)
            store.updateTtsSettings(engineType = TtsEngineType.EDGE_TTS_PROXY)
            assertEquals("zh-CN-YunxiNeural", store.preferencesFlow.first().speechVoiceId)
        } finally {
            store.updateTtsSettings(engineType = old.ttsEngineType, neuralVoiceId = old.neuralVoiceId,
                localNeuralSpeakerId = old.localNeuralSpeakerId, localNeuralModelId = old.localNeuralModelId)
        }
    }

    @Test fun selectedSpeakerReachesPlaybackAndExplicitRoleWins() {
        val manager = TtsEngineManager(context)
        try {
            val prefs = AppPreferences(ttsEngineType = local, localNeuralSpeakerId = 81)
            val voices = mutableListOf<String>()
            manager.paragraphSpeechDriverForTest = { _, engine, voice, _, done, _ ->
                assertEquals(local, engine)
                voices.add(voice)
                done()
                true
            }
            for (id in listOf(null, "local_sid_0", null)) {
                manager.speakParagraph("晚安", emptyList(), prefs, voiceIdOverride = id,
                    onBufferingChanged = {}, onDone = {}, onError = { fail(it) })
            }
            assertEquals(listOf("local_sid_81", "local_sid_0", "local_sid_81"), voices)
        } finally {
            manager.release()
        }
    }

    @Test fun offlineWavUsesOriginalSpeedAndMissingModelCannotPolluteCache() = runBlocking {
        val manager = TtsEngineManager(context)
        val chunk = EdgeChapterChunkPlan(0, listOf(0), "早上好。", 4, 1000L)
        val prefs = AppPreferences(ttsEngineType = local, localNeuralSpeakerId = 61, ttsSpeechRate = 1.75f)
        var calls = 0
        try {
            manager.localNeuralEngine.synthesizerOverrideForTest = { _, _, sid, speed ->
                calls++
                assertEquals(61, sid)
                assertEquals(1f, speed, 0f)
                FloatArray(8000) { 0.2f } to 8000
            }
            val audio = manager.synthesizeChunkForOffline(chunk, "", prefs)
            assertEquals(1000L, audio.durationMs)
            assertEquals(16044, audio.audioBytes.size)
            val error = runCatching { manager.synthesizeChunkForOffline(chunk, "",
                prefs.copy(localNeuralModelId = LocalNeuralModelCatalog.KOKORO_V1_1_ID)) }.exceptionOrNull()
            assertTrue(error is IllegalStateException && error.message.orEmpty().contains("VITS"))
            assertEquals(1, calls)
        } finally {
            manager.release()
        }
    }

    @Test fun stopDuringPreviewRejectsLateSynthesisAndLeavesBookCallbacksAlone() = runBlocking {
        val manager = TtsEngineManager(context)
        val started = CompletableDeferred<Int>()
        val resume = CountDownLatch(1)
        val prefs = AppPreferences(ttsEngineType = local, localNeuralSpeakerId = 77)
        try {
            manager.localNeuralEngine.synthesizerOverrideForTest = { _, _, sid, _ ->
                started.complete(sid)
                resume.await(5, TimeUnit.SECONDS)
                FloatArray(8000) { 0.2f } to 8000
            }
            val request = async(start = CoroutineStart.UNDISPATCHED) { manager.auditionText("测试语音。", prefs) }
            assertEquals(77, withTimeout(5000) { started.await() })
            manager.stopAudition()
            resume.countDown()
            assertTrue(withTimeout(5000) { request.await() }.exceptionOrNull() is CancellationException)
            var count = 0
            manager.paragraphSpeechDriverForTest = { _, _, _, _, done, _ -> done(); true }
            manager.speakParagraph("继续阅读", emptyList(), prefs, onBufferingChanged = {},
                onDone = { count++ }, onError = { fail(it) })
            assertEquals(1, count)
        } finally {
            resume.countDown()
            manager.release()
        }
    }
}
