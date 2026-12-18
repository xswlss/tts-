package com.example.data.parser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.math.abs

data class ImportProgress(
    val fileName: String,
    val status: String,
    val chaptersParsed: Int
)

object TextSegmenter {
    fun splitParagraphs(content: String?): List<String> {
        if (content.isNullOrBlank()) return emptyList()
        return content
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split("\n")
            .map { it.trim().replace("\u3000", " ").trim() }
            .filter { it.isNotEmpty() }
    }
}

class BookImporter(
    private val context: Context,
    private val database: AppDatabase
) {
    suspend fun importUri(
        uri: Uri,
        chapterRegexPattern: String,
        onProgress: (ImportProgress) -> Unit = {}
    ): Result<BookEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = queryDisplayName(uri) ?: "未命名书籍.txt"
            val lower = fileName.lowercase()
            if (lower.endsWith(".epub")) {
                importEpub(uri, fileName, onProgress)
            } else {
                importTxt(uri, fileName, chapterRegexPattern, onProgress)
            }
        }
    }

    private suspend fun importTxt(
        uri: Uri,
        fileName: String,
        chapterRegexPattern: String,
        onProgress: (ImportProgress) -> Unit
    ): BookEntity {
        val baseTitle = fileName.substringBeforeLast('.').ifBlank { "未命名小说" }
        val bookId = "local_txt_${UUID.randomUUID().toString().take(12)}"
        val charset = detectCharset(uri)
        val regex = runCatching { Regex(chapterRegexPattern) }
            .getOrElse { Regex("^\\s*第[零一二三四五六七八九十百千万0-9]+[章回节卷集部篇].*$") }

        onProgress(ImportProgress(fileName, "已识别编码 ${charset.name()}，正在流式分章…", 0))

        // Insert placeholder book first to satisfy foreign key constraints during streaming chapter writes
        val initialBook = BookEntity(
            id = bookId,
            title = baseTitle,
            author = "本地导入",
            coverColorSeed = abs(baseTitle.hashCode()),
            description = "来自本地 TXT 导入（${charset.name()} 编码自动解析）",
            sourceType = BookSourceType.LOCAL_TXT.name,
            category = "本地书库"
        )
        database.bookDao().upsertBook(initialBook)

        val chapterDao = database.chapterDao()
        val batchBuffer = ArrayList<ChapterEntity>(40)
        val currentText = StringBuilder(8192)
        var currentTitle = "序言 / 引子"
        var chapterIndex = 0
        var totalWords = 0L
        var foundExplicitChapter = false
        val maxFallbackChars = 3500

        suspend fun flushChapter(title: String, body: String) {
            val cleaned = body.trim()
            if (cleaned.isEmpty()) return
            val words = cleaned.count { !it.isWhitespace() }
            totalWords += words
            batchBuffer.add(
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    title = title.take(80),
                    content = cleaned,
                    wordCount = words,
                    isCached = true
                )
            )
            chapterIndex++
            if (batchBuffer.size >= 40) {
                chapterDao.insertChapters(batchBuffer.toList())
                batchBuffer.clear()
                onProgress(ImportProgress(fileName, "正在写入数据库…", chapterIndex))
            }
        }

        context.contentResolver.openInputStream(uri)?.use { rawStream ->
            BufferedReader(InputStreamReader(rawStream, charset), 32 * 1024).use { reader ->
                var line = reader.readLine()
                var firstLine = true
                while (line != null) {
                    val sanitizedLine = if (firstLine) {
                        firstLine = false
                        line.removePrefix("\uFEFF")
                    } else {
                        line
                    }
                    val trimmed = sanitizedLine.trim()
                    val isChapterHeading = trimmed.isNotEmpty() &&
                        trimmed.length <= 60 &&
                        regex.matches(trimmed)

                    if (isChapterHeading) {
                        if (currentText.isNotBlank()) {
                            flushChapter(currentTitle, currentText.toString())
                            currentText.setLength(0)
                        }
                        currentTitle = trimmed
                        foundExplicitChapter = true
                    } else {
                        if (trimmed.isNotEmpty()) {
                            currentText.append(trimmed).append('\n')
                        }
                        // Fallback auto-splitting for massive TXT files without chapter headings
                        if (!foundExplicitChapter && currentText.length >= maxFallbackChars) {
                            val fallbackTitle = "第 ${chapterIndex + 1} 节"
                            flushChapter(fallbackTitle, currentText.toString())
                            currentText.setLength(0)
                            currentTitle = "第 ${chapterIndex + 1} 节"
                        } else if (currentText.length >= 25_000) {
                            // Safety guard against single super-long unsplit chapter causing CursorWindow limits
                            flushChapter(currentTitle, currentText.toString())
                            currentText.setLength(0)
                            currentTitle = "$currentTitle (续)"
                        }
                    }
                    line = reader.readLine()
                }
            }
        } ?: error("无法读取所选 TXT 文件流")

        if (currentText.isNotBlank()) {
            val finalTitle = if (!foundExplicitChapter && chapterIndex > 0) {
                "第 ${chapterIndex + 1} 节"
            } else if (!foundExplicitChapter) {
                "正文"
            } else {
                currentTitle
            }
            flushChapter(finalTitle, currentText.toString())
            currentText.setLength(0)
        }

        if (batchBuffer.isNotEmpty()) {
            chapterDao.insertChapters(batchBuffer.toList())
            batchBuffer.clear()
        }

        if (chapterIndex == 0) {
            chapterDao.insertChapters(
                listOf(
                    ChapterEntity(
                        bookId = bookId,
                        chapterIndex = 0,
                        title = "正文",
                        content = "（该文件暂无可显示的文本内容）",
                        wordCount = 0,
                        isCached = true
                    )
                )
            )
            chapterIndex = 1
        }

        val finalBook = initialBook.copy(
            totalWordCount = totalWords,
            totalChapters = chapterIndex,
            lastReadTime = System.currentTimeMillis()
        )
        database.bookDao().upsertBook(finalBook)
        onProgress(ImportProgress(fileName, "导入完成，共 $chapterIndex 章", chapterIndex))
        return finalBook
    }

    private suspend fun importEpub(
        uri: Uri,
        fileName: String,
        onProgress: (ImportProgress) -> Unit
    ): BookEntity {
        val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { "未命名 EPUB" }
        val bookId = "local_epub_${UUID.randomUUID().toString().take(12)}"
        onProgress(ImportProgress(fileName, "正在解压解析 EPUB 结构…", 0))

        // Pass 1: Extract container.xml, OPF, NCX/NAV, and HTML entries metadata safely into temp map / disk
        val entryBytes = LinkedHashMap<String, ByteArray>()
        var containerXml: String? = null
        var opfPath: String? = null

        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val normalizedName = entry.name.replace("\\", "/").removePrefix("/")
                        val bytes = readZipEntryBytes(zis, maxBytes = 12 * 1024 * 1024)
                        if (bytes != null) {
                            if (normalizedName.equals("META-INF/container.xml", ignoreCase = true)) {
                                containerXml = bytes.toString(Charsets.UTF_8)
                            } else {
                                entryBytes[normalizedName] = bytes
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } ?: error("无法读取所选 EPUB 文件流")

        if (containerXml != null) {
            val doc = Jsoup.parse(containerXml!!, "", Parser.xmlParser())
            opfPath = doc.selectFirst("rootfile")?.attr("full-path")?.trim()
        }
        if (opfPath.isNullOrBlank()) {
            opfPath = entryBytes.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
        }

        val opfDir = opfPath?.substringBeforeLast('/', "") ?: ""
        var title = fallbackTitle
        var author = "未知作者"
        var description = ""
        val manifest = LinkedHashMap<String, ManifestItem>()
        val spineIds = ArrayList<String>()
        var coverItemId: String? = null

        if (opfPath != null && entryBytes.containsKey(opfPath)) {
            val opfXml = entryBytes[opfPath]!!.toString(Charsets.UTF_8)
            val opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser())
            title = opfDoc.selectFirst("dc|title, title")?.text()?.trim().orEmpty().ifEmpty { fallbackTitle }
            author = opfDoc.selectFirst("dc|creator, creator")?.text()?.trim().orEmpty().ifEmpty { "未知作者" }
            description = opfDoc.selectFirst("dc|description, description")?.text()?.trim().orEmpty()

            coverItemId = opfDoc.select("meta[name=cover]").firstOrNull()?.attr("content")?.trim()

            opfDoc.select("manifest > item").forEach { item ->
                val id = item.attr("id")
                val href = item.attr("href")
                val mediaType = item.attr("media-type")
                val props = item.attr("properties")
                if (props.contains("cover-image", ignoreCase = true) && coverItemId.isNullOrBlank()) {
                    coverItemId = id
                }
                manifest[id] = ManifestItem(id, resolveZipPath(opfDir, href), mediaType)
            }
            opfDoc.select("spine > itemref").forEach { itemref ->
                val idref = itemref.attr("idref")
                if (idref.isNotBlank()) spineIds.add(idref)
            }
        }

        // Parse NCX titles map if present
        val hrefToTitle = HashMap<String, String>()
        val ncxEntry = manifest.values.firstOrNull {
            it.mediaType.contains("ncx", ignoreCase = true) || it.path.endsWith(".ncx", ignoreCase = true)
        }
        if (ncxEntry != null && entryBytes.containsKey(ncxEntry.path)) {
            val ncxDir = ncxEntry.path.substringBeforeLast('/', "")
            val ncxDoc = Jsoup.parse(entryBytes[ncxEntry.path]!!.toString(Charsets.UTF_8), "", Parser.xmlParser())
            ncxDoc.select("navPoint").forEach { navPoint ->
                val navLabel = navPoint.selectFirst("navLabel > text")?.text()?.trim().orEmpty()
                val src = navPoint.selectFirst("content")?.attr("src")?.substringBefore('#')?.trim().orEmpty()
                if (navLabel.isNotEmpty() && src.isNotEmpty()) {
                    hrefToTitle[resolveZipPath(ncxDir, src)] = navLabel
                }
            }
        }

        // Save cover image locally if found
        var localCoverPath: String? = null
        val coverManifestItem = coverItemId?.let { manifest[it] }
            ?: manifest.values.firstOrNull {
                it.mediaType.startsWith("image/") && it.path.lowercase().contains("cover")
            }
        if (coverManifestItem != null && entryBytes.containsKey(coverManifestItem.path)) {
            val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
            val ext = coverManifestItem.path.substringAfterLast('.', "jpg").take(5)
            val coverFile = File(coverDir, "$bookId.$ext")
            coverFile.writeBytes(entryBytes[coverManifestItem.path]!!)
            localCoverPath = coverFile.absolutePath
        }

        val initialBook = BookEntity(
            id = bookId,
            title = title,
            author = author,
            coverUrl = localCoverPath,
            coverColorSeed = abs(title.hashCode()),
            description = description.ifBlank { "来自本地 EPUB 电子书导入" },
            sourceType = BookSourceType.LOCAL_EPUB.name,
            category = "EPUB 精装"
        )
        database.bookDao().upsertBook(initialBook)

        val chapterPaths = if (spineIds.isNotEmpty()) {
            spineIds.mapNotNull { manifest[it]?.path }
        } else {
            entryBytes.keys.filter {
                it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true)
            }.sorted()
        }

        val chapterDao = database.chapterDao()
        val batch = ArrayList<ChapterEntity>(30)
        var chapterIndex = 0
        var totalWords = 0L

        for (path in chapterPaths) {
            val htmlBytes = entryBytes[path] ?: continue
            val doc = Jsoup.parse(htmlBytes.toString(Charsets.UTF_8))
            doc.select("script, style").remove()

            val headingTitle = hrefToTitle[path]
                ?: doc.selectFirst("h1, h2, h3, title")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() && it.length <= 60 }
                ?: "第 ${chapterIndex + 1} 章"

            // Extract clean paragraphs
            val paragraphNodes = doc.select("p, div, h1, h2, h3, li")
            val bodyText = if (paragraphNodes.isNotEmpty()) {
                val lines = LinkedHashSet<String>()
                for (node in paragraphNodes) {
                    if (node.children().any { it.tagName() in setOf("p", "div") }) continue
                    val t = node.text().trim()
                    if (t.isNotEmpty()) lines.add(t)
                }
                lines.joinToString("\n")
            } else {
                doc.body()?.text()?.trim().orEmpty()
            }

            if (bodyText.isBlank()) continue
            val words = bodyText.count { !it.isWhitespace() }
            totalWords += words

            batch.add(
                ChapterEntity(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    title = headingTitle,
                    content = bodyText,
                    wordCount = words,
                    isCached = true
                )
            )
            chapterIndex++

            if (batch.size >= 30) {
                chapterDao.insertChapters(batch.toList())
                batch.clear()
                onProgress(ImportProgress(fileName, "正在解析 EPUB 章节…", chapterIndex))
            }
        }

        if (batch.isNotEmpty()) {
            chapterDao.insertChapters(batch.toList())
            batch.clear()
        }

        val finalBook = initialBook.copy(
            totalWordCount = totalWords,
            totalChapters = chapterIndex.coerceAtLeast(1),
            lastReadTime = System.currentTimeMillis()
        )
        database.bookDao().upsertBook(finalBook)
        onProgress(ImportProgress(fileName, "EPUB 导入完成，共 $chapterIndex 章", chapterIndex))
        return finalBook
    }

    private fun detectCharset(uri: Uri): Charset {
        val sample = ByteArray(32 * 1024)
        var readLen = 0
        context.contentResolver.openInputStream(uri)?.use { stream ->
            readLen = stream.read(sample)
        }
        if (readLen <= 0) return Charsets.UTF_8

        // BOM check
        if (readLen >= 3 && sample[0] == 0xEF.toByte() && sample[1] == 0xBB.toByte() && sample[2] == 0xBF.toByte()) {
            return Charsets.UTF_8
        }
        if (readLen >= 2 && sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) {
            return Charsets.UTF_16LE
        }
        if (readLen >= 2 && sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) {
            return Charsets.UTF_16BE
        }

        // Strict UTF-8 validation on sample bytes (trim last 3 bytes to avoid cutting multi-byte char)
        val safeLen = if (readLen > 64) readLen - 4 else readLen
        val utf8Valid = try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(sample, 0, safeLen))
            true
        } catch (_: Exception) {
            false
        }
        if (utf8Valid) return Charsets.UTF_8

        return runCatching { Charset.forName("GB18030") }
            .getOrElse { runCatching { Charset.forName("GBK") }.getOrElse { Charsets.UTF_8 } }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment
    }

    private fun readZipEntryBytes(zis: ZipInputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = zis.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun resolveZipPath(baseDir: String, href: String): String {
        val decoded = Uri.decode(href).substringBefore('#').trim()
        val combined = if (baseDir.isBlank()) decoded else "$baseDir/$decoded"
        val parts = ArrayList<String>()
        combined.split("/").forEach { seg ->
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private data class ManifestItem(
        val id: String,
        val path: String,
        val mediaType: String
    )
}
