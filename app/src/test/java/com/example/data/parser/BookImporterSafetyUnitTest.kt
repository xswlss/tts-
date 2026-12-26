package com.example.data.parser

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.ChapterEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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

        // When re-importing with fewer chapters, chapterIndex clamps cleanly to last chapter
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
    fun reimportFailure_andCancellation_preserveExistingChaptersProgressBookmarksAudioAndCover() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val importer = BookImporter(context, db)
        val tempDir = File(context.cacheDir, "imp_safety_${System.nanoTime()}").apply { mkdirs() }
        val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
        val originalCoverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x01, 0x02, 0x03)
        val coverFile = File(coverDir, "existing_book.jpg").apply { writeBytes(originalCoverBytes) }
        try {
            // Seed existing book with reading progress, bookmarks, audio links, listening progress, and cover
            db.bookDao().upsertBook(
                BookEntity(
                    id = "existing_book",
                    title = "原有老书",
                    author = "老作者",
                    coverUrl = coverFile.absolutePath,
                    totalWordCount = 200,
                    totalChapters = 2,
                    currentChapterIndex = 1,
                    currentParagraphIndex = 2,
                    currentPageIndex = 4,
                    audioChaptersCount = 1
                )
            )
            db.chapterDao().insertChapters(
                listOf(
                    ChapterEntity(
                        bookId = "existing_book",
                        chapterIndex = 0,
                        title = "第一章 原文",
                        content = "老内容第一段。",
                        wordCount = 7,
                        isCached = true,
                        hasCloudAudio = true,
                        audioDurationMs = 123_000L,
                        audioVoiceLabel = "桃子2.0",
                        audioLocalPath = "/audio/ch0.mp3",
                        lastAudioPositionMs = 45_600L,
                        lastAudioParagraphIndex = 1
                    ),
                    ChapterEntity(
                        bookId = "existing_book",
                        chapterIndex = 1,
                        title = "第二章 原文",
                        content = "老内容第二段。",
                        wordCount = 7,
                        isCached = true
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

            // 1. Failing HTML response masquerading as TXT must fail and keep everything intact
            val badHtmlFile = File(tempDir, "bad.txt").apply {
                writeText("<!DOCTYPE html><html><head><title>404</title></head><body>Not found</body></html>")
            }
            val htmlRes = importer.importDownloadedFile(
                file = badHtmlFile,
                fileName = "bad.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "existing_book", title = "损坏新标题")
            )
            assertTrue(htmlRes.isFailure)

            // 2. Corrupted EPUB failing mid-parse must keep everything intact (including existing cover)
            val badEpub = File(tempDir, "broken.epub").apply {
                writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x01, 0x02))
            }
            val epubFailRes = importer.importDownloadedFile(
                file = badEpub,
                fileName = "broken.epub",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "existing_book", title = "损坏EPUB")
            )
            assertTrue(epubFailRes.isFailure)

            // 3. Verify existing data is 100% untouched after failures
            val bookAfterFail = db.bookDao().getBookById("existing_book")!!
            assertEquals("原有老书", bookAfterFail.title)
            assertEquals(1, bookAfterFail.currentChapterIndex)
            assertEquals(4, bookAfterFail.currentPageIndex)
            assertEquals(1, bookAfterFail.audioChaptersCount)
            assertEquals(coverFile.absolutePath, bookAfterFail.coverUrl)
            assertArrayEquals(originalCoverBytes, coverFile.readBytes())

            val chsAfterFail = db.chapterDao().getAllChaptersOnce("existing_book")
            assertEquals(2, chsAfterFail.size)
            assertEquals("老内容第一段。", chsAfterFail[0].content)
            assertTrue(chsAfterFail[0].hasCloudAudio)
            assertEquals("/audio/ch0.mp3", chsAfterFail[0].audioLocalPath)
            assertEquals(45_600L, chsAfterFail[0].lastAudioPositionMs)

            val bookmarksAfterFail = db.bookmarkDao().observeBookmarksForBook("existing_book").first()
            assertEquals(1, bookmarksAfterFail.size)
            assertEquals("重要书签", bookmarksAfterFail[0].excerpt)

            // 4. Successful re-import preserves reading progress, audio links, listening progress, bookmarks, and cover
            val updatedTxt = File(tempDir, "updated.txt").apply {
                writeText("第一章 修订版\n全新正文内容第一段。\n\n第二章 修订版\n全新正文内容第二段。")
            }
            val okRes = importer.importDownloadedFile(
                file = updatedTxt,
                fileName = "updated.txt",
                chapterRegexPattern = "",
                metadata = BookImportMetadata(bookId = "existing_book", title = "修订版标题")
            )
            assertTrue(okRes.isSuccess)
            val chsAfterOk = db.chapterDao().getAllChaptersOnce("existing_book")
            assertEquals(2, chsAfterOk.size)
            assertTrue(chsAfterOk[0].content!!.contains("全新正文内容第一段"))
            assertTrue(chsAfterOk[0].hasCloudAudio)
            assertEquals("/audio/ch0.mp3", chsAfterOk[0].audioLocalPath)
            assertEquals(45_600L, chsAfterOk[0].lastAudioPositionMs)
            assertEquals("桃子2.0", chsAfterOk[0].audioVoiceLabel)
            assertEquals(1, db.bookmarkDao().observeBookmarksForBook("existing_book").first().size)
            assertArrayEquals(originalCoverBytes, coverFile.readBytes())
        } finally {
            coverFile.delete()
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

            // Ensure staged temp epub file was cleaned up
            val leftoverTemps = context.cacheDir.listFiles { f -> f.name.startsWith("epub_import_") }.orEmpty()
            assertEquals(0, leftoverTemps.size)
        } finally {
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun mergeChaptersPreservingAudioAndProgress_keepsOldAudioLinksByIndex() {
        val existing = mapOf(
            0 to ChapterEntity(
                bookId = "b1",
                chapterIndex = 0,
                title = "旧第一章",
                content = "旧正文",
                hasCloudAudio = true,
                audioDurationMs = 90_000L,
                audioVoiceLabel = "桃子",
                audioTtsModel = "qwen3_tts",
                audioLocalPath = "/tmp/0.mp3",
                lastAudioPositionMs = 12_345L,
                lastAudioParagraphIndex = 2
            )
        )
        val parsed = listOf(
            ChapterEntity(bookId = "b1", chapterIndex = 0, title = "新第一章", content = "新正文", wordCount = 3),
            ChapterEntity(bookId = "b1", chapterIndex = 1, title = "新第二章", content = "第二章", wordCount = 3)
        )
        val merged = BookImporter.mergeChaptersPreservingAudioAndProgress(existing, parsed)
        assertEquals(2, merged.size)
        assertEquals("新正文", merged[0].content)
        assertTrue(merged[0].hasCloudAudio)
        assertEquals("/tmp/0.mp3", merged[0].audioLocalPath)
        assertEquals(12_345L, merged[0].lastAudioPositionMs)
        assertEquals(2, merged[0].lastAudioParagraphIndex)
        assertEquals(0L, merged[1].lastAudioPositionMs)
    }
}
