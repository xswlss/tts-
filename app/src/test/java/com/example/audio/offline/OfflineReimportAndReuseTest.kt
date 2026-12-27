package com.example.audio.offline

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.EdgeChapterChunkPlan
import com.example.audio.multivoice.MultiVoiceChapterPlanner
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.audio.multivoice.MultiVoiceOrchestrator
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ChapterEntity
import com.example.data.local.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class OfflineReimportAndReuseTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var prefsRepo: UserPreferencesRepository

    @Before
    fun setup() {
        runBlocking {
            context = ApplicationProvider.getApplicationContext()
            db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            prefsRepo = UserPreferencesRepository(context)
            prefsRepo.updateMultiVoiceConfig(MultiVoiceConfig())
            File(context.filesDir, OfflineAudioStorage.ROOT_DIR_NAME).deleteRecursively()
        }
    }

    @After
    fun teardown() {
        runBlocking {
            prefsRepo.updateMultiVoiceConfig(MultiVoiceConfig())
            db.close()
            File(context.filesDir, OfflineAudioStorage.ROOT_DIR_NAME).deleteRecursively()
        }
    }

    private suspend fun seedBookAndChapter(bookId: String, chapterIndex: Int, title: String, content: String) {
        db.bookDao().upsertBook(
            BookEntity(
                id = bookId,
                title = "Test Book",
                author = "Author",
                sourceType = BookSourceType.LOCAL_TXT.name,
                totalChapters = 1
            )
        )
        db.chapterDao().insertChapters(
            listOf(
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    title = title,
                    content = content,
                    isCached = true,
                    wordCount = content.length
                )
            )
        )
    }

    @Test
    fun resolveReadyPackageByChapter_rejectsEditedContentAndMarksStale() = runBlocking {
        val bookId = "reimport_edit_book"
        val originalBody = "第一章原文。林舟推开木门，雨水打湿了窗台。"
        seedBookAndChapter(bookId, 0, "第一章", originalBody)

        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefsRepo,
            chunkSynthesizer = { chunk, _, _ ->
                SynthesizedChunkResult(ByteArray(128) { 1 }, 500L, emptyList())
            },
            wifiAvailableProvider = { true }
        )

        val prefs = prefsRepo.preferencesFlow.first()
        mgr.enqueueChapters(bookId, listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
        mgr.processQueueSuspending()

        val initial = mgr.resolveReadyPackageByChapter(bookId, 0, prefs)
        assertNotNull("初始离线包应可用", initial)

        // Simulate chapter content edited in local DB
        val editedBody = "第一章修改后正文。林舟合上木门，天空放晴了。"
        db.chapterDao().insertChapters(
            listOf(
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = 0,
                    title = "第一章",
                    content = editedBody,
                    isCached = true,
                    wordCount = editedBody.length
                )
            )
        )

        val afterEdit = mgr.resolveReadyPackageByChapter(bookId, 0, prefs)
        assertNull("正文修改后绝不能继续命中旧离线包", afterEdit)

        val pkg = db.offlineAudioDao().getPackage(initial!!.entity.packageKey)
        assertEquals(OfflinePackageStatus.STALE.name, pkg?.status)
    }

    @Test
    fun multiVoiceRoleChange_reusesUnchangedChunksFromPoolAndRejectsStaleSignature() = runBlocking {
        val bookId = "mv_pool_book"
        val body = "夜雨敲窗，林舟低声自语。\n林舟说：“先别动。”\n苏禾说：“我听到了。”"
        seedBookAndChapter(bookId, 0, "第一章", body)

        val mvCfg = MultiVoiceConfig(
            enabled = true,
            perBookEnabled = mapOf(bookId to true),
            narratorVoiceId = "zh-CN-XiaoxiaoNeural"
        )
        prefsRepo.updateMultiVoiceConfig(mvCfg)

        val orchestrator = MultiVoiceOrchestrator(db.multiVoiceDao())
        val synthCalls = mutableListOf<Pair<String, String>>()
        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefsRepo,
            chunkSynthesizer = { chunk: EdgeChapterChunkPlan, voiceId: String, _ ->
                synthCalls.add(voiceId to chunk.text)
                SynthesizedChunkResult(ByteArray(96) { 2 }, 400L, emptyList())
            },
            wifiAvailableProvider = { true }
        ).also { m ->
            m.multiVoicePlanHook = { bId, _, title, paras, p ->
                val hash = ChapterContentFingerprint.compute(paras.joinToString("\n")).orEmpty()
                val plan = orchestrator.prepareChapterPlan(bId, title, paras, hash, p)
                MultiVoiceChapterPlanner.toOfflineHookPayload(plan.chunks, p.edgeTtsRatePercent)
            }
            m.multiVoiceSignatureProvider = { bId, _, title, paras, p ->
                val hash = ChapterContentFingerprint.compute(paras.joinToString("\n")).orEmpty()
                orchestrator.computeEffectiveMultiVoiceSignature(bId, title, paras, hash, p)
            }
        }

        val prefs = prefsRepo.preferencesFlow.first()
        mgr.enqueueChapters(bookId, listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
        mgr.processQueueSuspending()

        val initialSynthCount = synthCalls.size
        assertTrue("首次合成应产生至少 2 个分块", initialSynthCount >= 2)

        val initialResolved = mgr.resolveReadyPackageByChapter(bookId, 0, prefs, isMultiVoice = true)
        assertNotNull("首次多角色离线包应命中", initialResolved)

        // Change ONLY Su He's voice (or first non-narrator role)
        val roles = db.multiVoiceDao().getRolesForBookOnce(bookId)
        val targetRole = roles.first { !it.isNarrator && !it.isUnknownDialogue }
        orchestrator.updateRoleVoice(bookId, targetRole.roleId, "zh-CN-YunjianNeural")

        // Old offline package MUST NOT be served under the new role voice signature
        val afterVoiceChange = mgr.resolveReadyPackageByChapter(bookId, 0, prefs, isMultiVoice = true)
        assertNull("角色音色修改后不得继续命中旧多角色离线包", afterVoiceChange)

        // Re-enqueue and verify unchanged chunks are reused from shared chunk pool
        synthCalls.clear()
        mgr.enqueueChapters(bookId, listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
        mgr.processQueueSuspending()

        assertTrue("应仅重合成改动角色的分块，而非全章（实际=${synthCalls.size}, 初始=$initialSynthCount）",
            synthCalls.isNotEmpty() && synthCalls.size < initialSynthCount
        )
        assertTrue("重合成的分块应全部使用新音色", synthCalls.all { it.first == "zh-CN-YunjianNeural" })
    }

    @Test
    fun deleteOfflinePackage_skipsProtectedActiveDirectory() = runBlocking {
        val bookId = "protected_del_book"
        val body = "第一段内容。"
        seedBookAndChapter(bookId, 0, "第一章", body)

        val mgr = OfflineAudioManager(
            context = context,
            database = db,
            preferences = prefsRepo,
            chunkSynthesizer = { _, _, _ ->
                SynthesizedChunkResult(ByteArray(64) { 3 }, 300L, emptyList())
            },
            wifiAvailableProvider = { true }
        )
        val prefs = prefsRepo.preferencesFlow.first()
        mgr.enqueueChapters(bookId, listOf(0), OfflineTaskScope.CHAPTER, wifiOnly = false, autoStart = false)
        mgr.processQueueSuspending()

        val resolved = requireNotNull(mgr.resolveReadyPackageByChapter(bookId, 0, prefs))
        val protectedSet = setOf(resolved.directory.absolutePath)

        val deleted = mgr.deleteOfflinePackage(resolved.entity.packageKey, protectedPaths = protectedSet)
        assertFalse("正在使用的离线包不得被删除", deleted)
        assertTrue("受保护目录应仍然存在", resolved.directory.exists())
        assertNotNull("受保护数据库记录应仍然存在", db.offlineAudioDao().getPackage(resolved.entity.packageKey))
    }
}
