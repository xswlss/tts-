package com.example.audio.localneural

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.EdgeChapterChunkPlan
import com.example.audio.offline.OfflineAudioManager
import com.example.audio.offline.OfflineTaskScope
import com.example.audio.offline.SynthesizedChunkResult
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterEntity
import com.example.data.local.TtsEngineType
import com.example.data.local.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalNeuralTtsUnitTest {

    @Test
    fun encodePcm16Wav_writesValidHeaderAndClampsSamples() {
        val samples = floatArrayOf(-2.0f, -0.5f, 0.0f, 0.5f, 2.0f)
        val wav = LocalOnnxTtsEngine.encodePcm16Wav(samples, 22050)
        assertEquals(44 + samples.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(22050, buf.getInt(24))
        assertEquals(16.toShort(), buf.getShort(34))
        assertEquals((-32767).toShort(), buf.getShort(44))
        assertEquals(0.toShort(), buf.getShort(48))
        assertEquals(32767.toShort(), buf.getShort(52))
        assertEquals(1000L, LocalOnnxTtsEngine.computeDurationMs(22050, 22050))
    }

    @Test
    fun resolveSpeakerId_mapsPresetsLegacyEdgeVoicesAndHashesDeterministically() {
        val vits = LocalNeuralModelCatalog.VITS_AISHELL3_ID
        val kokoro = LocalNeuralModelCatalog.KOKORO_V1_1_ID

        assertEquals(42, LocalNeuralModelCatalog.resolveSpeakerId("local_sid_42", vits, 0, 174))
        assertEquals(42 % 103, LocalNeuralModelCatalog.resolveSpeakerId("local_sid_145", kokoro, 0, 103))

        val narrator = LocalNeuralModelCatalog.resolveSpeakerId("zh-CN-YunyangNeural", vits, 0, 174)
        val linzhou = LocalNeuralModelCatalog.resolveSpeakerId("zh-CN-YunxiNeural", vits, 0, 174)
        val suhe = LocalNeuralModelCatalog.resolveSpeakerId("zh-CN-XiaoxiaoNeural", vits, 0, 174)
        assertNotEquals(narrator, linzhou)
        assertNotEquals(linzhou, suhe)
        assertNotEquals(narrator, suhe)

        val h1 = LocalNeuralModelCatalog.resolveSpeakerId("custom_char_alpha", vits, 0, 174)
        val h2 = LocalNeuralModelCatalog.resolveSpeakerId("custom_char_alpha", vits, 0, 174)
        assertEquals(h1, h2)
        assertTrue(h1 in 0 until 174)
    }

    @Test
    fun synthesizeToWav_fallsBackToVitsWhenKokoroMissingAndClampsSpeed() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mgr = LocalNeuralModelManager(context)
        val engine = LocalOnnxTtsEngine(context, mgr)
        var capturedModel = ""
        var capturedSpeed = 0f
        var capturedSid = -1
        engine.synthesizerOverrideForTest = { _, modelId, sid, speed ->
            capturedModel = modelId
            capturedSid = sid
            capturedSpeed = speed
            FloatArray(1600) { 0.1f } to 16000
        }

        val res = engine.synthesizeToWav(
            text = "夜风拂过青石板路。",
            voiceId = "zh-CN-YunxiNeural",
            speed = 9.0f,
            preferredModelId = LocalNeuralModelCatalog.KOKORO_V1_1_ID,
            defaultSpeakerId = 10
        )
        assertEquals(LocalNeuralModelCatalog.VITS_AISHELL3_ID, capturedModel)
        assertEquals(LocalNeuralModelCatalog.VITS_AISHELL3_ID, res.effectiveModelId)
        assertEquals(2.5f, capturedSpeed, 0.001f)
        // The male protagonist preset uses the auditioned AISHELL-3 speaker 40.
        // An explicit numeric choice must not be remapped by the role preset.
        assertEquals(40, capturedSid)
        assertEquals(40, res.speakerId)
        val explicit = engine.synthesizeToWav("夜风拂过青石板路。", "local_sid_22", 1f,
            LocalNeuralModelCatalog.VITS_AISHELL3_ID)
        assertEquals(22, capturedSid)
        assertEquals(22, explicit.speakerId)
        assertTrue(res.wavBytes.size > 44)
        assertEquals(100L, res.durationMs)
    }

    @Test
    fun extractTarBz2Safely_extractsValidEntryAndRejectsZipSlip() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mgr = LocalNeuralModelManager(context)
        val tmpDir = File(context.cacheDir, "tar_test_${System.nanoTime()}").apply { mkdirs() }
        val goodArchive = File(tmpDir, "good.tar.bz2")
        val badArchive = File(tmpDir, "bad.tar.bz2")
        val destDir = File(tmpDir, "out")
        try {
            FileOutputStream(goodArchive).use { fos ->
                BZip2CompressorOutputStream(fos).use { bzos ->
                    TarArchiveOutputStream(bzos).use { tos ->
                        val payload = "hello".toByteArray()
                        val entry = TarArchiveEntry("model/tokens.txt")
                        entry.size = payload.size.toLong()
                        tos.putArchiveEntry(entry)
                        tos.write(payload)
                        tos.closeArchiveEntry()
                    }
                }
            }
            mgr.extractTarBz2Safely(goodArchive, destDir)
            assertTrue(File(destDir, "model/tokens.txt").exists())

            FileOutputStream(badArchive).use { fos ->
                BZip2CompressorOutputStream(fos).use { bzos ->
                    TarArchiveOutputStream(bzos).use { tos ->
                        val payload = "evil".toByteArray()
                        val entry = TarArchiveEntry("../escape.txt")
                        entry.size = payload.size.toLong()
                        tos.putArchiveEntry(entry)
                        tos.write(payload)
                        tos.closeArchiveEntry()
                    }
                }
            }
            var threwSecurity = false
            try {
                mgr.extractTarBz2Safely(badArchive, destDir)
            } catch (_: SecurityException) {
                threwSecurity = true
            }
            assertTrue("Zip-Slip path traversal must throw SecurityException", threwSecurity)
            assertFalse(File(tmpDir, "escape.txt").exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun offlineAudioManager_distinguishesLocalModelAndSpeakerInPackageSignature() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefsRepo = UserPreferencesRepository(context)
        try {
            prefsRepo.updateTtsSettings(
                engineType = TtsEngineType.LOCAL_NEURAL_TTS,
                localNeuralModelId = LocalNeuralModelCatalog.VITS_AISHELL3_ID,
                localNeuralSpeakerId = 10
            )
            val basePrefs = prefsRepo.preferencesFlow.first()
            val mgr = OfflineAudioManager(
                context = context,
                database = db,
                preferences = prefsRepo,
                chunkSynthesizer = { _: EdgeChapterChunkPlan, _, _ ->
                    SynthesizedChunkResult(ByteArray(128) { 1 }, 500L)
                },
                wifiAvailableProvider = { false }
            )
            val sigVits10 = mgr.prosodySignatureFor(basePrefs)
            val sigVits22 = mgr.prosodySignatureFor(basePrefs.copy(localNeuralSpeakerId = 22))
            val sigKokoro = mgr.prosodySignatureFor(basePrefs.copy(localNeuralModelId = LocalNeuralModelCatalog.KOKORO_V1_1_ID))
            assertNotEquals(sigVits10, sigVits22)
            assertNotEquals(sigVits10, sigKokoro)
            assertTrue(mgr.plannerVersionFor(basePrefs).contains("ln:${LocalNeuralModelCatalog.VITS_AISHELL3_ID}"))

            // Zero-network offline package creation check
            db.bookDao().upsertBook(BookEntity(id = "b_local", title = "本地神经测试", author = "作者", sourceType = BookSourceType.LOCAL_TXT.name, totalChapters = 1))
            db.chapterDao().insertChapters(listOf(ChapterEntity(bookId = "b_local", chapterIndex = 0, title = "第一章", content = "测试离线神经合成。", isCached = true)))
            mgr.enqueueChapters("b_local", listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
            mgr.processQueueSuspending()
            assertEquals(1, db.offlineAudioDao().getPackagesForBook("b_local").size)
        } finally {
            prefsRepo.updateTtsSettings(engineType = TtsEngineType.LOCAL_NEURAL_TTS)
            db.close()
        }
    }
}
