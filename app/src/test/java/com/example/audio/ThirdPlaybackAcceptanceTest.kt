package com.example.audio

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.audio.offline.*
import com.example.data.local.*
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** 针对暂停、恢复和点段跳转的真实控制器回归。放在 app/src/test/java/com/example/audio/。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class ThirdPlaybackAcceptanceTest {
    private data class Started(val name:String, val startMs:Long,
        val tick:(Long,Long)->Unit, val done:()->Unit)
    private suspend fun drain(n:Int=12) {
        repeat(n) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20L))
            delay(15L)
        }
    }

    private fun exercise(assertions:suspend (TtsPlaybackController,List<Started>)->Unit) = runBlocking {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).allowMainThreadQueries().build()
        val id="third_callback_"+UUID.randomUUID().toString()
        val repo=UserPreferencesRepository(ctx)
        val original=repo.preferencesFlow.first()
        val lines=listOf("这是第一段。","这是第二段。")
        val text=lines.joinToString("\n")
        val title="第一章"
        val ctrl=TtsPlaybackController(ctx,BookRepository(ctx,db,repo,McpApiClient()))
        try {
            repo.updateMultiVoiceConfig(MultiVoiceConfig())
            repo.resetTextCleanupConfig()
            repo.resetPronunciationConfig()
            repo.updateSmartSegmentationConfig(SmartSegmentationConfig(enabled=true))
            db.bookDao().upsertBook(BookEntity(id=id,title="验收书",author="作者",
                sourceType=BookSourceType.LOCAL_TXT.name,totalChapters=1))
            db.chapterDao().insertChapters(listOf(ChapterEntity(id=101L,bookId=id,chapterIndex=0,
                title=title,content=text,isCached=true)))
            val mgr=OfflineAudioManager(ctx,db,repo,
                chunkSynthesizer={ _,_,_ -> error("本地夹具不应合成") },
                wifiAvailableProvider={false})
            val prefs=repo.preferencesFlow.first()
            val voice=prefs.speechVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
            val ver=mgr.plannerVersionFor(prefs,id)
            val sig=mgr.prosodySignatureFor(prefs)
            val rawHash=requireNotNull(ChapterContentFingerprint.compute(text))
            val spokenHash=com.example.audio.cleanup.SpeechTextPipeline().prepareChapter(
                title,lines,prefs.textCleanupConfig,id,pronunciationConfig=prefs.pronunciationConfig,
                segmentationConfig=prefs.smartSegmentationConfig).spokenContentFingerprint.orEmpty()
            val key=OfflineAudioStorage.buildPackageKey(bookId=id,rawContentHash=rawHash,
                spokenContentHash=spokenHash,engineType=prefs.ttsEngineType.name,voiceId=voice,
                speechRate=prefs.ttsSpeechRate,speechPitch=prefs.edgeTtsPitchHz,plannerVersion="$ver|$sig|")
            val dir=OfflineAudioStorage.packageDir(ctx,id,key).apply { mkdirs() }
            val chunks=lines.mapIndexed { index,line ->
                val file=File(dir,"chunk_$index.mp3").apply { writeBytes(ByteArray(512) { (it+index).toByte() }) }
                OfflineChunkManifest(index,file.name,file.length(),OfflineAudioStorage.sha256Hex(file),
                    line,voice,listOf(index),estimatedDurationMs=2000L,
                    cues=listOf(com.example.data.network.ChapterAudioCueDto(index*2000L,(index+1)*2000L,line,index)))
            }
            val manifest=OfflineAudioManifest(packageKey=key,bookId=id,chapterIndex=0,chapterTitle=title,
                rawContentHash=rawHash,spokenContentHash=spokenHash,engineType=prefs.ttsEngineType.name,
                voiceId=voice,speechRate=prefs.ttsSpeechRate,speechPitch=prefs.edgeTtsPitchHz,
                plannerVersion=ver,chunks=chunks,rawParagraphs=lines,rawContentText=text)
            val file=OfflineAudioStorage.writeManifestAtomically(dir,manifest)
            db.offlineAudioDao().upsertPackage(OfflineAudioPackageEntity(packageKey=key,bookId=id,
                chapterIndex=0,chapterId=101L,chapterTitle=title,rawContentHash=rawHash,
                spokenContentHash=spokenHash,engineType=prefs.ttsEngineType.name,voiceId=voice,
                speechRate=prefs.ttsSpeechRate,speechPitch=prefs.edgeTtsPitchHz,prosodySignature=sig,
                plannerVersion=ver,manifestPath=file.absolutePath,directoryPath=dir.absolutePath,
                chunkCount=2,totalBytes=1024L))
            val pkg=requireNotNull(mgr.resolveReadyPackageByChapter(id,0,prefs))
            assertEquals("夹具的第二段对应第二块起点",2000L,
                ChapterTimelineAligner.buildTimeline(title,lines,pkg.allCues(),4000L).startMsForParagraph(1))
            val events=mutableListOf<Started>()
            ctrl.offlineAudioManager=mgr
            ctrl.engineManager.chapterAudioDriverForTest={ audio,start,_,_,tick,done,_ ->
                events.add(Started(audio.name,start,tick,done)); true
            }
            ctrl.startBookPlayback(id)
            drain(40)
            assertEquals("chunk_0.mp3",events.first().name)
            assertions(ctrl,events)
        } finally {
            ctrl.stopAndDismiss()
            drain()
            db.close()
            repo.updateMultiVoiceConfig(original.multiVoiceConfig)
            repo.updateSmartSegmentationConfig(original.smartSegmentationConfig)
            repo.updateTextCleanupConfig(original.textCleanupConfig)
            repo.updatePronunciationConfig(original.pronunciationConfig)
            File(OfflineAudioStorage.rootDir(ctx),OfflineAudioStorage.sanitizeSegment(id)).deleteRecursively()
        }
        Unit
    }

    @Test fun afterSampleTakesPlayerResumeReopensOriginalChunk() = exercise { c, e ->
        e.last().tick(640L, 2000L)
        drain()
        c.pause()
        c.engineManager.stopCurrent()
        c.resume()
        drain()
        assertEquals(2, e.size)
        assertEquals("chunk_0.mp3", e.last().name)
        assertEquals(640L, e.last().startMs)
        assertTrue(c.state.value.isPlaying)
    }

    @Test fun seekWhilePausedWaitsForResume() = exercise { c, e ->
        c.pause()
        c.seekAudioPosition(2450L)
        drain()
        assertEquals(1, e.size)
        assertTrue(!c.state.value.isPlaying)
        c.resume()
        drain()
        assertEquals(2, e.size)
        assertEquals("chunk_1.mp3", e.last().name)
        assertEquals(450L, e.last().startMs)
    }

    @Test fun controlSliderSeekUsesSecondChunk() = exercise { c, e ->
        c.seekAudioPosition(2300L)
        drain()
        assertEquals("chunk_1.mp3",e.last().name)
        assertEquals(300L,e.last().startMs)
        e.last().tick(550L,2000L)
        assertEquals(2550L,c.state.value.audioPositionMs)
    }

    @Test fun progressStillMovesAfterPauseResume() = exercise { c, e ->
        e.last().tick(300L,2000L)
        assertEquals(300L,c.state.value.audioPositionMs)
        c.pause()
        drain()
        c.resume()
        drain()
        assertTrue(c.state.value.isPlaying)
        e.last().tick(850L,2000L)
        drain()
        assertEquals("恢复后有效进度回调仍应生效",850L,c.state.value.audioPositionMs)
    }

    @Test fun completionStillAdvancesAfterPauseResume() = exercise { c, e ->
        c.pause()
        drain()
        c.resume()
        drain()
        assertTrue(c.state.value.isPlaying)
        e.last().done()
        drain()
        assertEquals("恢复后第一块结束应继续第二块","chunk_1.mp3",e.last().name)
    }

    @Test fun paragraphClickLoadsTargetChunkAndKeepsCallbacks() = exercise { c, e ->
        c.jumpToParagraph(1)
        drain()
        assertEquals("点第二段需切换真实文件","chunk_1.mp3",e.last().name)
        assertEquals(0L,e.last().startMs)
        e.last().tick(400L,2000L)
        drain()
        assertEquals(2400L,c.state.value.audioPositionMs)
    }
}
