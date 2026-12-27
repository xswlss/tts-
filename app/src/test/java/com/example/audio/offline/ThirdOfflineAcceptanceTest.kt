package com.example.audio.offline

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

/** 放入 app/src/test/java/com/example/audio/offline/ 。全部数据由测试创建，音频字节仅用于存取校验。 */
@RunWith(RobolectricTestRunner::class)
class ThirdOfflineAcceptanceTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: UserPreferencesRepository
    private val id = "third_" + UUID.randomUUID().toString()
    private val body = "屋外下雨了。\n林舟把门关好。"
    private var synthCalls = 0

    @Before fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = UserPreferencesRepository(ctx)
        runBlocking {
            db.bookDao().upsertBook(BookEntity(id=id, title="验收", author="测试",
                sourceType=BookSourceType.LOCAL_TXT.name, totalChapters=1))
        }
    }

    @After fun teardown() {
        db.close()
        // 只清理本测试创建的随机书号目录。
        File(OfflineAudioStorage.rootDir(ctx), OfflineAudioStorage.sanitizeSegment(id)).deleteRecursively()
    }

    private fun manager() = OfflineAudioManager(ctx, db, repo,
        chunkSynthesizer = { _, _, _ ->
            synthCalls++
            SynthesizedChunkResult(ByteArray(512) { 2 }, 2000L)
        }, wifiAvailableProvider = { false })

    private suspend fun replaceChapter(chId:Long = 101L, text:String? = body,
                                        title:String = "第一章", file:File? = null) {
        db.chapterDao().deleteChaptersForBook(id)
        db.chapterDao().insertChapters(listOf(ChapterEntity(id=chId, bookId=id, chapterIndex=0,
            title=title, content=text, isCached=text != null, audioLocalPath=file?.absolutePath,
            audioDurationMs=3100L, audioVoiceLabel="原有配音")))
    }

    private suspend fun generate(): ResolvedOfflineChapter {
        replaceChapter()
        val mgr = manager()
        mgr.enqueueChapters(id, listOf(0), OfflineTaskScope.CHAPTER, wifiOnly=false, autoStart=false)
        mgr.processQueueSuspending()
        assertTrue("对照章必须完成合成", synthCalls > 0)
        val result = mgr.resolveReadyPackageByChapter(id,0,repo.preferencesFlow.first())
        return requireNotNull(result) { "普通离线包应正常命中" }
    }

    @Test fun unchangedPackagePlaysAndChangedBodyIsRejected() = runBlocking {
        val saved = generate()
        replaceChapter(201L, "现在正文完全不同。")
        assertNull(manager().resolveReadyPackageByChapter(id,0,repo.preferencesFlow.first()))
        assertEquals("STALE", db.offlineAudioDao().getPackage(saved.entity.packageKey)?.status)
        assertTrue(saved.chunkFile(0).isFile)
    }

    @Test fun activeDirectoryProtectionPreventsDeletingPlayingFile() = runBlocking {
        val saved = generate()
        val mgr = manager()
        assertFalse(mgr.deleteOfflinePackage(saved.entity.packageKey, setOf(saved.directory.absolutePath)))
        assertTrue(saved.chunkFile(0).isFile)
        assertNotNull(db.offlineAudioDao().getPackage(saved.entity.packageKey))
    }

    @Test fun savedCraftAudioRemainsPlayableWhenOriginalCacheIsGone() = runBlocking {
        val original = folder.newFile("authorized.mp3")
        val bytes = ByteArray(1024) { it.toByte() }
        original.writeBytes(bytes)
        replaceChapter(file=original)
        val prefs = repo.preferencesFlow.first().copy(preferCloudChapterAudio=true)
        val saved = manager().saveAuthorizedCraftAudioOffline(id,0,prefs).getOrThrow()
        assertEquals("READY", saved.status)
        assertTrue(OfflineAudioStorage.verifyPackage(File(saved.directoryPath),1).isComplete)
        assertTrue(original.delete())
        val newManager = manager()
        val early = newManager.resolveReadyPackageByChapter(id,0,prefs)
        val later = newManager.resolveReadyPackage(bookId=id,rawContent=body,spokenContentHash=saved.spokenContentHash,
            prefs=prefs,chapterTitle="第一章",chapterIndex=0)
        assertEquals(0, synthCalls)
        val found = early ?: later
        assertNotNull("保存类型 " + saved.engineType + "，当前引擎 " + prefs.ttsEngineType +
            "，清理原文件后两个播放入口均未找到 READY 副本", found)
        assertArrayEquals(bytes, requireNotNull(found).chunkFile(0).readBytes())
    }

    @Test fun replacementWithoutBodyMustNotInheritAnUnrelatedChapterPackage() = runBlocking {
        val old = generate()
        // 模拟目录刷新后同一位置已换成无缓存的新章节。无任何重排映射可证明内容相同。
        replaceChapter(202L, null, "新目录的另一个章节")
        val result = manager().resolveReadyPackageByChapter(id,0,repo.preferencesFlow.first())
        assertTrue("新章 202 无正文，却命中旧章 " + old.entity.chapterId, result == null)
        assertTrue(old.chunkFile(0).isFile)
    }

    @Test fun manifestWithDifferentPackageAndVoiceMustNotBePlayed() = runBlocking {
        val saved = generate()
        val wrong = saved.manifest.copy(packageKey="foreign-package", voiceId="other-voice",
            spokenContentHash="another-spoken-version",
            chunks=saved.manifest.chunks.map { it.copy(voiceId="other-voice") })
        OfflineAudioStorage.writeManifestAtomically(saved.directory, wrong)
        val prefs=repo.preferencesFlow.first()
        val mgr=manager()
        val early=mgr.resolveReadyPackageByChapter(id,0,prefs)
        val later=mgr.resolveReadyPackage(id,body,saved.entity.spokenContentHash,prefs,
            chapterTitle="第一章",chapterIndex=0)
        assertTrue("清单与库记录的包、音色、朗读指纹都不一致，仍被返回 early=" +
            (early != null) + ", later=" + (later != null), early == null && later == null)
    }
}
