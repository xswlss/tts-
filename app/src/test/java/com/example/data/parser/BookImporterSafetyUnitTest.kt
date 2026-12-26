package com.example.data.parser

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.ChapterEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BookImporterSafetyUnitTest {

    @Test
    fun mergeBookPreservingProgress_keepsReadingStateAndAiNotesOnReimport() {
        val existing = BookEntity(
            id = "book_1",
            title = "旧标题",
            author = "原作者",
            coverUrl = "/covers/existing.jpg",
            totalWordCount = 100_000L,
            totalChapters = 50,
            currentChapterIndex = 42,
            currentParagraphIndex = 7,
            currentPageIndex = 3,
            scrollOffset = 120,
            addedTime = 1_111L,
            lastReadTime = 2_222L,
            aiTagsJson = """["末世","杀伐果断"]""",
            aiReviewSummary = "开篇节奏紧凑",
            aiWarningNotes = "无明显毒点",
            aiRating = 8.9f,
            aiUpdatedAt = 3_333L,
            audioChaptersCount = 12
        )

        val incoming = BookEntity(
            id = "book_1",
            title = "新标题",
            author = "原作者",
            coverUrl = null,
            aiTagsJson = "[]",
            aiReviewSummary = "",
            aiWarningNotes = "",
            aiRating = 0f,
            aiUpdatedAt = 0L
        )

        val merged = BookImporter.mergeBookPreservingProgress(
            existing = existing,
            incoming = incoming,
            totalChapters = 30,
            totalWords = 88_000L,
            nowMs = 9_999L
        )

        assertEquals("新标题", merged.title)
        assertEquals("/covers/existing.jpg", merged.coverUrl)
        assertEquals(30, merged.totalChapters)
        assertEquals(88_000L, merged.totalWordCount)
        assertEquals(29, merged.currentChapterIndex)
        assertEquals(7, merged.currentParagraphIndex)
        assertEquals(3, merged.currentPageIndex)
        assertEquals(120, merged.scrollOffset)
        assertEquals(1_111L, merged.addedTime)
        assertEquals(9_999L, merged.lastReadTime)
        assertEquals("""["末世","杀伐果断"]""", merged.aiTagsJson)
        assertEquals("开篇节奏紧凑", merged.aiReviewSummary)
        assertEquals("无明显毒点", merged.aiWarningNotes)
        assertEquals(8.9f, merged.aiRating)
        assertEquals(3_333L, merged.aiUpdatedAt)
        assertEquals(12, merged.audioChaptersCount)
    }

    @Test
    fun mergeBookPreservingProgress_handlesFirstImportCleanly() {
        val incoming = BookEntity(
            id = "new_book",
            title = "新书",
            author = "本地导入"
        )
        val merged = BookImporter.mergeBookPreservingProgress(
            existing = null,
            incoming = incoming,
            totalChapters = 10,
            totalWords = 20_000L,
            nowMs = 5_555L
        )
        assertEquals(10, merged.totalChapters)
        assertEquals(20_000L, merged.totalWordCount)
        assertEquals(0, merged.currentChapterIndex)
        assertEquals(5_555L, merged.lastReadTime)
    }

    @Test
    fun reimport_sameContentPreservesAudio_changedContentInvalidatesWithoutDeletingFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        var committedBookId: String? = null
        val importer = BookImporter(context, db) { committedBookId = it }
        val tempDir = File(context.cacheDir, "imp_hash_${System.nanoTime()}").apply { mkdirs() }
        val audioDir = File(tempDir, "user_audio").apply { mkdirs() }
        val ch0Audio = File(audioDir, "ch0.mp3").apply { writeText("audio_bytes_0") }
        val ch1Audio = File(audioDir, "ch1.mp3").apply { writeText("audio_bytes_1") }
        val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
        val originalCoverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x01, 0x02, 0x03)
        val coverFile = File(coverDir, "existing_book.jpg").apply { writeBytes(originalCoverBytes) }

        try {
            val ch0Body = "林凡缓缓睁开了双眼，屋内一片寂静。"
            val ch1OldBody = "窗外下着细雨，主角决定立刻出发。"
            val ch1NewBody = "窗外下着大雨，主角决定立刻出发。" // Same length, 1 char changed in middle!

            db.bookDao().upsertBook(
                BookEntity(
                    id = "existing_book",
                    title = "原有老书",
                    author = "老作者",
                    coverUrl = coverFile.absolutePath,
                    totalWordCount = 32,
                    totalChapters = 2,
                    currentChapterIndex = 1,
                    currentParagraphIndex = 2,
                    currentPageIndex = 4,
                    audioChaptersCount = 2
                )
            )
            db.chapterDao().insertChapters(
                listOf(
                    ChapterEntity(
                        bookId = "existing_book",
                        chapterIndex = 0,
                        title = "第一章 原文",
                        content = ch0Body,
                        wordCount = ch0Body.length,
                        isCached = true,
                        hasCloudAudio = true,
                        audioDurationMs = 123_000L,
                        audioVoiceLabel = "桃子2.0",
                        audioLocalPath = ch0Audio.absolutePath,
                        audioAlignmentJson = """[{"startMs":0,"endMs":1000}]""",
                        audioAlignmentMode = "cues",
                        lastAudioPositionMs = 45_600L,
                        lastAudioParagraphIndex = 1
                    ),
                    ChapterEntity(
                        bookId = "existing_book",
                        chapterIndex = 1,
                        title = "第二章 原文",
                        content = ch1OldBody,
                        wordCount = ch1OldBody.length,
                        isCached = true,
                        hasCloudAudio = true,
                        audioDurationMs = 88_000L,
                        audioVoiceLabel = "桃子2.0",
                        audioLocalPath = ch1Audio.absolutePath,
                        audioAlignmentJson = """[{"startMs":0,"endMs":800}]""",
                        audioAlignmentMode = "cues",
                        lastAudioPositionMs = 12_000L,
                        lastAudioParagraphIndex = 1
                    )
                )
            )
            db.bookmarkDao().insertBookmark(
                BookmarkEntity(
                    bookId = "existing_book",
                    chapterIndex = 1,
                    chapterTitle = "第二章 原文",
                    paragraphIndex = 0,
                    excerpt = "重要书签"
                )
            )

            // Re-import: ch0 text IDENTICAL, ch1 text modified by 1 char (same length)
            val updatedTxt = File(tempDir, "updated.txt").apply {
                writeText("第一章 修订标题\n$ch0Body\n\n第二章 修订标题\n$ch1NewBody")
            }
            val okRes = importer.importDownloadedFile(
                file = updatedTxt,
                fileName = "updated.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "existing_book", title = "修订版标题")
            )
            assertTrue(okRes.isSuccess)
            assertEquals("existing_book", committedBookId)

            val bookAfter = db.bookDao().getBookById("existing_book")!!
            assertEquals("只有正文一致的1章保留云端音频计数", 1, bookAfter.audioChaptersCount)
            assertEquals(1, bookAfter.currentChapterIndex)
            assertEquals(4, bookAfter.currentPageIndex)
            assertArrayEquals(originalCoverBytes, coverFile.readBytes())
            assertEquals(1, db.bookmarkDao().observeBookmarksForBook("existing_book").first().size)

            val chsAfter = db.chapterDao().getAllChaptersOnce("existing_book")
            assertEquals(2, chsAfter.size)

            // Chapter 0: identical full content -> MUST retain audio, timeline & listening progress
            assertTrue(chsAfter[0].hasCloudAudio)
            assertEquals(ch0Audio.absolutePath, chsAfter[0].audioLocalPath)
            assertEquals("""[{"startMs":0,"endMs":1000}]""", chsAfter[0].audioAlignmentJson)
            assertEquals(45_600L, chsAfter[0].lastAudioPositionMs)
            assertEquals(1, chsAfter[0].lastAudioParagraphIndex)

            // Chapter 1: 1 char changed -> MUST invalidate audio, timeline & listening progress
            assertFalse(chsAfter[1].hasCloudAudio)
            assertNull(chsAfter[1].audioLocalPath)
            assertNull(chsAfter[1].audioAlignmentJson)
            assertNull(chsAfter[1].audioAlignmentMode)
            assertEquals(0L, chsAfter[1].audioDurationMs)
            assertEquals(0L, chsAfter[1].lastAudioPositionMs)
            assertEquals(0, chsAfter[1].lastAudioParagraphIndex)

            // Invalidation MUST NEVER delete user's original audio files on disk
            assertTrue("Original ch0 audio file must remain intact", ch0Audio.exists())
            assertTrue("Invalidated ch1 audio file must NOT be deleted", ch1Audio.exists())
        } finally {
            coverFile.delete()
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun reimport_chapterInsertionDeletionAndReordering_followsContentFingerprint() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_reorder_${System.nanoTime()}").apply { mkdirs() }
        val audioA = File(tempDir, "a.mp3").apply { writeText("A") }
        val audioB = File(tempDir, "b.mp3").apply { writeText("B") }
        val audioC = File(tempDir, "c.mp3").apply { writeText("C") }

        try {
            val bodyA = "这是原本第一章A的正文内容。"
            val bodyB = "这是原本第二章B的正文内容。"
            val bodyC = "这是原本第三章C的正文内容。"
            val bodyCModified = "这是原本第三章C已经被修改后的正文。"

            db.bookDao().upsertBook(BookEntity(id = "reorder_book", title = "重排书", audioChaptersCount = 3))
            db.chapterDao().insertChapters(
                listOf(
                    ChapterEntity(bookId = "reorder_book", chapterIndex = 0, title = "第1章 A", content = bodyA, wordCount = bodyA.length, isCached = true, hasCloudAudio = true, audioLocalPath = audioA.absolutePath, lastAudioPositionMs = 12_000L),
                    ChapterEntity(bookId = "reorder_book", chapterIndex = 1, title = "第2章 B", content = bodyB, wordCount = bodyB.length, isCached = true, hasCloudAudio = true, audioLocalPath = audioB.absolutePath, lastAudioPositionMs = 34_000L),
                    ChapterEntity(bookId = "reorder_book", chapterIndex = 2, title = "第3章 C", content = bodyC, wordCount = bodyC.length, isCached = true, hasCloudAudio = true, audioLocalPath = audioC.absolutePath, lastAudioPositionMs = 56_000L)
                )
            )

            // Re-import with: inserted prologue at 0, B moved to 1, A moved to 2, C rewritten at 3
            val reorderedTxt = File(tempDir, "reordered.txt").apply {
                writeText(
                    """
                    序章 新增引子
                    全新插入的序章正文。

                    第一章 移位后的B
                    $bodyB

                    第二章 移位后的A
                    $bodyA

                    第三章 改写后的C
                    $bodyCModified
                    """.trimIndent()
                )
            }
            val res = importer.importDownloadedFile(
                file = reorderedTxt,
                fileName = "reordered.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "reorder_book", title = "重排书")
            )
            assertTrue(res.isSuccess)

            val book = db.bookDao().getBookById("reorder_book")!!
            assertEquals(4, book.totalChapters)
            assertEquals(2, book.audioChaptersCount)

            val chs = db.chapterDao().getAllChaptersOnce("reorder_book")
            // Index 0: new prologue -> no audio
            assertFalse(chs[0].hasCloudAudio)
            assertNull(chs[0].audioLocalPath)
            // Index 1: body B -> audio B + 34_000ms
            assertTrue(chs[1].hasCloudAudio)
            assertEquals(audioB.absolutePath, chs[1].audioLocalPath)
            assertEquals(34_000L, chs[1].lastAudioPositionMs)
            // Index 2: body A -> audio A + 12_000ms
            assertTrue(chs[2].hasCloudAudio)
            assertEquals(audioA.absolutePath, chs[2].audioLocalPath)
            assertEquals(12_000L, chs[2].lastAudioPositionMs)
            // Index 3: rewritten C -> invalidated, physical file preserved
            assertFalse(chs[3].hasCloudAudio)
            assertNull(chs[3].audioLocalPath)
            assertEquals(0L, chs[3].lastAudioPositionMs)
            assertTrue(audioC.exists())
        } finally {
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun dbWriteFailureAfterFirstBatch_rollsBackEntireTransactionPreservingOriginalBook() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_tx_${System.nanoTime()}").apply { mkdirs() }
        try {
            // Seed existing book with progress, audio link, and bookmark
            db.bookDao().upsertBook(
                BookEntity(
                    id = "tx_book",
                    title = "原始事务书",
                    totalChapters = 2,
                    currentChapterIndex = 1,
                    currentPageIndex = 5,
                    audioChaptersCount = 1
                )
            )
            db.chapterDao().insertChapters(
                listOf(
                    ChapterEntity(bookId = "tx_book", chapterIndex = 0, title = "旧第1章", content = "旧内容A", wordCount = 4, isCached = true, hasCloudAudio = true, lastAudioPositionMs = 9_900L),
                    ChapterEntity(bookId = "tx_book", chapterIndex = 1, title = "旧第2章", content = "旧内容B", wordCount = 4, isCached = true)
                )
            )
            db.bookmarkDao().insertBookmark(
                BookmarkEntity(bookId = "tx_book", chapterIndex = 1, chapterTitle = "旧第2章", paragraphIndex = 0, excerpt = "绝不能丢的书签")
            )

            // Build 60-chapter TXT (batch size 40 -> batch 1 writes 40 chapters, batch 2 throws SQLiteException!)
            val bigTxt = File(tempDir, "sixty.txt").apply {
                val sb = StringBuilder()
                for (i in 1..60) {
                    sb.append("第").append(i).append("章 新标题").append(i).append("\n")
                    sb.append("这是新导入的第").append(i).append("章正文内容。\n\n")
                }
                writeText(sb.toString())
            }
            var batchSeen = 0
            importer.onBeforeBatchInsertForTest = { batchNumber ->
                batchSeen = batchNumber
                if (batchNumber == 2) {
                    throw SQLiteException("simulated disk full after batch 1")
                }
            }

            val res = importer.importDownloadedFile(
                file = bigTxt,
                fileName = "sixty.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "tx_book", title = "不应提交的标题")
            )
            assertTrue("Expected failure on batch 2", res.isFailure)
            assertEquals(2, batchSeen)

            // Transaction MUST have rolled back cleanly — original book & ALL progress intact
            val bookAfter = db.bookDao().getBookById("tx_book")!!
            assertEquals("原始事务书", bookAfter.title)
            assertEquals(2, bookAfter.totalChapters)
            assertEquals(1, bookAfter.currentChapterIndex)
            assertEquals(5, bookAfter.currentPageIndex)
            assertEquals(1, bookAfter.audioChaptersCount)

            val chsAfter = db.chapterDao().getAllChaptersOnce("tx_book")
            assertEquals(2, chsAfter.size)
            assertEquals("旧内容A", chsAfter[0].content)
            assertTrue(chsAfter[0].hasCloudAudio)
            assertEquals(9_900L, chsAfter[0].lastAudioPositionMs)
            assertEquals(1, db.bookmarkDao().observeBookmarksForBook("tx_book").first().size)
            assertEquals(0, context.cacheDir.listFiles { f -> f.name.startsWith("import_stage_") }.orEmpty().size)
        } finally {
            importer.onBeforeBatchInsertForTest = null
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun activeCancellationDuringImport_abortsCleanlyAndPreservesOriginalBook() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_cancel_${System.nanoTime()}").apply { mkdirs() }
        try {
            db.bookDao().upsertBook(BookEntity(id = "cancel_book", title = "取消测试原书", totalChapters = 1, currentChapterIndex = 0))
            db.chapterDao().insertChapters(
                listOf(ChapterEntity(bookId = "cancel_book", chapterIndex = 0, title = "旧章", content = "原汁原味", wordCount = 4, isCached = true))
            )

            val txt = File(tempDir, "cancel_input.txt").apply {
                val sb = StringBuilder()
                for (i in 1..200) {
                    sb.append("第").append(i).append("章 标题\n这是第 ").append(i).append(" 章的正文内容。\n\n")
                }
                writeText(sb.toString())
            }

            var sawCancelled = false
            val job = launch {
                try {
                    importer.importDownloadedFile(
                        file = txt,
                        fileName = "cancel_input.txt",
                        chapterRegexPattern = "",
                        metadata = BookImportMetadata(bookId = "cancel_book", title = "被取消的新标题"),
                        onProgress = { prog ->
                            if (prog.chaptersParsed >= 40) {
                                throw CancellationException("user cancelled mid-import")
                            }
                        }
                    )
                } catch (_: CancellationException) {
                    sawCancelled = true
                }
            }
            job.join()

            assertTrue("Expected cancellation during import", sawCancelled)
            val bookAfter = db.bookDao().getBookById("cancel_book")!!
            assertEquals("取消测试原书", bookAfter.title)
            val chsAfter = db.chapterDao().getAllChaptersOnce("cancel_book")
            assertEquals(1, chsAfter.size)
            assertEquals("原汁原味", chsAfter[0].content)
            assertEquals(0, context.cacheDir.listFiles { f -> f.name.startsWith("import_stage_") }.orEmpty().size)
        } finally {
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun epubCoverWriteFailure_preservesConsistencyAndOriginalCover() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_cover_fail_${System.nanoTime()}").apply { mkdirs() }
        val originalCover = File(tempDir, "orig_cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val coversPath = File(context.filesDir, "covers")
        try {
            // Make covers path a regular file so mkdirs() / writing new cover fails deterministically
            if (coversPath.exists()) coversPath.deleteRecursively()
            coversPath.writeText("not-a-directory")

            db.bookDao().upsertBook(
                BookEntity(id = "cover_book", title = "封面原书", coverUrl = originalCover.absolutePath, totalChapters = 1)
            )
            db.chapterDao().insertChapters(
                listOf(ChapterEntity(bookId = "cover_book", chapterIndex = 0, title = "旧章", content = "旧正文", wordCount = 3, isCached = true))
            )

            val epubFile = File(tempDir, "with_cover.epub")
            ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
                zos.putNextEntry(ZipEntry("mimetype"))
                zos.write("application/epub+zip".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("META-INF/container.xml"))
                zos.write(
                    """<container version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray()
                )
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
                zos.write(
                    """
                    <package version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>封面新书</dc:title></metadata>
                      <manifest>
                        <item id="c0" href="ch0.xhtml" media-type="application/xhtml+xml"/>
                        <item id="cov" href="cover.jpg" media-type="image/jpeg" properties="cover-image"/>
                      </manifest>
                      <spine><itemref idref="c0"/></spine>
                    </package>
                    """.trimIndent().toByteArray()
                )
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("OEBPS/ch0.xhtml"))
                zos.write("<html><body><h1>第一章</h1><p>有效正文内容。</p></body></html>".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("OEBPS/cover.jpg"))
                zos.write(byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1))
                zos.closeEntry()
            }

            val res = importer.importDownloadedFile(
                file = epubFile,
                fileName = "with_cover.epub",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "cover_book")
            )
            assertTrue("Import should still succeed with original cover preserved", res.isSuccess)
            val updated = db.bookDao().getBookById("cover_book")!!
            assertEquals(originalCover.absolutePath, updated.coverUrl)
            assertTrue(originalCover.exists())
        } finally {
            coversPath.deleteRecursively()
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun newBookImportFailure_leavesNoEmptyBookRecord() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_empty_${System.nanoTime()}").apply { mkdirs() }
        try {
            val whitespaceOnly = File(tempDir, "empty_text.txt").apply { writeText("   \n\n\t  ") }
            val res = importer.importDownloadedFile(
                file = whitespaceOnly,
                fileName = "empty_text.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "ghost_book", title = "不应残留的空书")
            )
            assertTrue(res.isFailure)
            assertNull(db.bookDao().getBookById("ghost_book"))
            assertEquals(0, db.chapterDao().getAllChaptersOnce("ghost_book").size)
        } finally {
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun largeEpubStreamingImport_importsAllChaptersWithoutBufferingLargeImages() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_large_epub_${System.nanoTime()}").apply { mkdirs() }
        val epubFile = File(tempDir, "large_book.epub")
        try {
            val chapterCount = 40
            val imageCount = 16
            val imageBytes = ByteArray(512 * 1024) { (it % 127).toByte() } // 8 MB media payload total

            ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
                zos.putNextEntry(ZipEntry("mimetype"))
                zos.write("application/epub+zip".toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("META-INF/container.xml"))
                zos.write(
                    """
                    <?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>
                    """.trimIndent().toByteArray()
                )
                zos.closeEntry()

                val manifestItems = StringBuilder()
                val spineItems = StringBuilder()
                for (i in 0 until chapterCount) {
                    manifestItems.append("""<item id="c$i" href="ch_$i.xhtml" media-type="application/xhtml+xml"/>""")
                    spineItems.append("""<itemref idref="c$i"/>""")
                }
                for (m in 0 until imageCount) {
                    manifestItems.append("""<item id="img$m" href="images/pic_$m.jpg" media-type="image/jpeg"/>""")
                }

                zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
                zos.write(
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>大体积EPUB流式测试</dc:title>
                        <dc:creator>压测作者</dc:creator>
                      </metadata>
                      <manifest>$manifestItems</manifest>
                      <spine>$spineItems</spine>
                    </package>
                    """.trimIndent().toByteArray()
                )
                zos.closeEntry()

                for (i in 0 until chapterCount) {
                    zos.putNextEntry(ZipEntry("OEBPS/ch_$i.xhtml"))
                    zos.write(
                        """
                        <html><head><title>第${i + 1}章</title></head><body>
                          <h1>第${i + 1}章 流式解析</h1>
                          <p>这是第 ${i + 1} 章的正文内容，用于验证 ZipFile 按需流式解析。</p>
                        </body></html>
                        """.trimIndent().toByteArray()
                    )
                    zos.closeEntry()
                }
                for (m in 0 until imageCount) {
                    zos.putNextEntry(ZipEntry("OEBPS/images/pic_$m.jpg"))
                    zos.write(imageBytes)
                    zos.closeEntry()
                }
            }

            val res = importer.importDownloadedFile(
                file = epubFile,
                fileName = "large_book.epub",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "large_epub_id")
            )
            assertTrue("Expected large EPUB import to succeed: ${res.exceptionOrNull()}", res.isSuccess)
            val book = res.getOrThrow()
            assertEquals("大体积EPUB流式测试", book.title)
            assertEquals(chapterCount, book.totalChapters)
            val chapters = db.chapterDao().getAllChaptersOnce("large_epub_id")
            assertEquals(chapterCount, chapters.size)
            assertTrue(chapters.last().content!!.contains("第 40 章"))

            val leftoverTemps = context.cacheDir.listFiles { f ->
                f.name.startsWith("epub_import_") || f.name.startsWith("import_stage_")
            }.orEmpty()
            assertEquals(0, leftoverTemps.size)
        } finally {
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun matchAndMergeChaptersByContentHash_handlesReorderingAndRejectsModifiedText() {
        val hashA = ChapterContentFingerprint.compute("正文A")!!
        val hashB = ChapterContentFingerprint.compute("正文B")!!
        val existing = listOf(
            BookImporter.Companion.ExistingChapterAudioSnapshot(
                contentHash = hashA,
                hasCloudAudio = true,
                audioDurationMs = 90_000L,
                audioVoiceLabel = "桃子",
                audioTtsModel = "qwen3_tts",
                audioLocalPath = "/tmp/a.mp3",
                lastAudioPositionMs = 12_345L,
                lastAudioParagraphIndex = 2
            ),
            BookImporter.Companion.ExistingChapterAudioSnapshot(
                contentHash = hashB,
                hasCloudAudio = true,
                audioDurationMs = 60_000L,
                audioLocalPath = "/tmp/b.mp3",
                lastAudioPositionMs = 22_000L
            )
        )
        val parsed = listOf(
            ChapterEntity(bookId = "b1", chapterIndex = 0, title = "新第一章B", content = "正文B", wordCount = 3),
            ChapterEntity(bookId = "b1", chapterIndex = 1, title = "新第二章A改写", content = "正文A修改", wordCount = 5)
        )
        val (merged, retainedCloudCount) = BookImporter.matchAndMergeChaptersByContentHash(existing, parsed)
        assertEquals(1, retainedCloudCount)
        assertTrue(merged[0].hasCloudAudio)
        assertEquals("/tmp/b.mp3", merged[0].audioLocalPath)
        assertEquals(22_000L, merged[0].lastAudioPositionMs)
        assertFalse(merged[1].hasCloudAudio)
        assertNull(merged[1].audioLocalPath)
        assertEquals(0L, merged[1].lastAudioPositionMs)
        assertNotEquals(hashA, ChapterContentFingerprint.compute("正文A修改"))
        assertNotNull(hashB)
    }
}
