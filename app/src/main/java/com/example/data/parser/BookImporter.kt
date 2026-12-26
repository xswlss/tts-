package com.example.data.parser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.example.data.local.ChapterEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.math.abs

data class ImportProgress(
    val fileName: String,
    val status: String,
    val chaptersParsed: Int
)

data class BookImportMetadata(
    val bookId: String? = null,
    val title: String? = null,
    val author: String? = null,
    val description: String? = null,
    val category: String? = null,
    val coverUrl: String? = null,
    val sourceType: String? = null,
    val remoteBookUrl: String? = null,
    val aiTagsJson: String = "[]",
    val aiReviewSummary: String = "",
    val aiWarningNotes: String = "",
    val aiRating: Float = 0f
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
        try {
            val fileName = queryDisplayName(uri) ?: "未命名书籍.txt"
            val lower = fileName.lowercase()
            val opener: () -> InputStream? = { context.contentResolver.openInputStream(uri) }
            val book = if (lower.endsWith(".epub")) {
                importEpub(opener, fileName, BookImportMetadata(), onProgress)
            } else {
                importTxt(opener, fileName, chapterRegexPattern, BookImportMetadata(), onProgress)
            }
            Result.success(book)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun importDownloadedFile(
        file: File,
        fileName: String,
        chapterRegexPattern: String,
        metadata: BookImportMetadata = BookImportMetadata(),
        onProgress: (ImportProgress) -> Unit = {}
    ): Result<BookEntity> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.length() > 0L) { "下载文件为空或不存在" }
            val isZipMagic = file.inputStream().use { ins ->
                val sig = ByteArray(4)
                val n = ins.read(sig)
                n >= 4 && sig[0] == 0x50.toByte() && sig[1] == 0x4B.toByte() &&
                    (sig[2] == 0x03.toByte() || sig[2] == 0x05.toByte())
            }

            if (isZipMagic) {
                var isEpub = false
                var bestInnerName: String? = null
                var bestInnerIsEpub = false
                var bestInnerSize = -1L

                ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val norm = entry.name.replace("\\", "/").lowercase()
                            if (norm == "meta-inf/container.xml" || norm.endsWith(".opf")) {
                                isEpub = true
                                break
                            }
                            if (norm.endsWith(".epub") || norm.endsWith(".txt")) {
                                val entryIsEpub = norm.endsWith(".epub")
                                val sz = entry.size
                                val shouldPick = bestInnerName == null ||
                                    (entryIsEpub && !bestInnerIsEpub) ||
                                    (entryIsEpub == bestInnerIsEpub && sz > bestInnerSize)
                                if (shouldPick) {
                                    bestInnerName = entry.name
                                    bestInnerIsEpub = entryIsEpub
                                    bestInnerSize = sz
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

                if (isEpub) {
                    return@runCatching importEpub(
                        openStream = { FileInputStream(file) },
                        fileName = fileName,
                        metadata = metadata,
                        onProgress = onProgress
                    )
                }

                val targetInner = bestInnerName
                    ?: error("下载文件是 ZIP 压缩包，但内部未找到 .txt 或 .epub 小说文件")
                val extracted = File(
                    context.cacheDir,
                    "extracted_${UUID.randomUUID().toString().take(8)}.${if (bestInnerIsEpub) "epub" else "txt"}"
                )
                try {
                    ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (entry.name == targetInner) {
                                extracted.outputStream().use { out ->
                                    zis.copyTo(out)
                                }
                                break
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                    val display = targetInner.substringAfterLast('/').ifBlank { fileName }
                    if (bestInnerIsEpub) {
                        importEpub({ FileInputStream(extracted) }, display, metadata, onProgress)
                    } else {
                        validateNotHtmlFile(extracted)
                        importTxt({ FileInputStream(extracted) }, display, chapterRegexPattern, metadata, onProgress)
                    }
                } finally {
                    extracted.delete()
                }
            } else {
                validateNotHtmlFile(file)
                importTxt({ FileInputStream(file) }, fileName, chapterRegexPattern, metadata, onProgress)
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun validateNotHtmlFile(file: File) {
        val sample = ByteArray(4096)
        val n = file.inputStream().use { it.read(sample) }
        if (n <= 0) error("下载内容为空")
        val charset = detectCharsetFromSample(sample, n)
        val head = String(sample, 0, n, charset).trim().lowercase()
        if (
            head.startsWith("<!doctype html") ||
            head.startsWith("<html") ||
            head.contains("<head>") ||
            (head.contains("<title>") && head.contains("<body"))
        ) {
            error("下载链接返回的是 HTML 网页（可能是防盗链、404 或跳转页），而非 TXT/EPUB 小说文件")
        }
    }

    private suspend fun importTxt(
        openStream: () -> InputStream?,
        fileName: String,
        chapterRegexPattern: String,
        metadata: BookImportMetadata,
        onProgress: (ImportProgress) -> Unit
    ): BookEntity {
        val baseTitle = metadata.title?.takeIf { it.isNotBlank() }
            ?: fileName.substringBeforeLast('.').ifBlank { "未命名小说" }
        val bookId = metadata.bookId?.takeIf { it.isNotBlank() }
            ?: "local_txt_${UUID.randomUUID().toString().take(12)}"
        val charset = detectCharset(openStream)
        val pattern = chapterRegexPattern.ifBlank { AppPreferences.DEFAULT_TXT_CHAPTER_REGEX }
        val regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }
            .getOrElse {
                Regex(
                    "^\\s*(?:第[零一二三四五六七八九十百千万两0-9]+[章回节卷集部篇].*|Chapter\\s+[0-9]+.*|(?:序章|楔子|引子|前言|尾声|后记|番外)[\\s：:.-]*.*)$",
                    RegexOption.IGNORE_CASE
                )
            }

        onProgress(ImportProgress(fileName, "已识别编码 ${charset.name()}，正在流式分章…", 0))

        val initialBook = BookEntity(
            id = bookId,
            title = baseTitle,
            author = metadata.author?.takeIf { it.isNotBlank() } ?: "本地导入",
            coverUrl = metadata.coverUrl,
            coverColorSeed = abs(baseTitle.hashCode()),
            description = metadata.description?.takeIf { it.isNotBlank() }
                ?: "TXT 小说（${charset.name()} 编码自动解析）",
            sourceType = metadata.sourceType ?: BookSourceType.LOCAL_TXT.name,
            remoteBookUrl = metadata.remoteBookUrl,
            aiTagsJson = metadata.aiTagsJson,
            aiReviewSummary = metadata.aiReviewSummary,
            aiWarningNotes = metadata.aiWarningNotes,
            aiRating = metadata.aiRating,
            aiUpdatedAt = if (metadata.aiReviewSummary.isNotBlank() || metadata.aiTagsJson.length > 2) {
                System.currentTimeMillis()
            } else {
                0L
            },
            category = metadata.category?.takeIf { it.isNotBlank() } ?: "本地书库"
        )

        // Stage parsed chapters completely in memory before touching DB so failed re-imports never corrupt existing data
        val parsedChapters = ArrayList<ChapterEntity>(64)
        val currentText = StringBuilder(8192)
        var currentTitle = "序言 / 引子"
        var chapterIndex = 0
        var totalWords = 0L
        var foundExplicitChapter = false
        val maxFallbackChars = 3500

        fun collectChapter(title: String, body: String) {
            val cleaned = body.trim()
            if (cleaned.isEmpty()) return
            val words = cleaned.count { !it.isWhitespace() }
            totalWords += words
            parsedChapters.add(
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
            if (chapterIndex % 40 == 0) {
                onProgress(ImportProgress(fileName, "正在解析章节…", chapterIndex))
            }
        }

        openStream()?.use { rawStream ->
            BufferedReader(InputStreamReader(rawStream, charset), 32 * 1024).use { reader ->
                var line = reader.readLine()
                var firstLine = true
                while (line != null) {
                    coroutineContext.ensureActive()
                    val sanitizedLine = if (firstLine) {
                        firstLine = false
                        line.removePrefix("\uFEFF")
                    } else {
                        line
                    }
                    val trimmed = sanitizedLine.trim()
                    val isChapterHeading = trimmed.isNotEmpty() &&
                        trimmed.length <= 64 &&
                        regex.matches(trimmed)

                    if (isChapterHeading) {
                        if (currentText.isNotBlank()) {
                            collectChapter(currentTitle, currentText.toString())
                            currentText.setLength(0)
                        }
                        currentTitle = trimmed
                        foundExplicitChapter = true
                    } else {
                        if (trimmed.isNotEmpty()) {
                            currentText.append(trimmed).append('\n')
                        }
                        if (!foundExplicitChapter && currentText.length >= maxFallbackChars) {
                            val fallbackTitle = "第 ${chapterIndex + 1} 节"
                            collectChapter(fallbackTitle, currentText.toString())
                            currentText.setLength(0)
                            currentTitle = "第 ${chapterIndex + 1} 节"
                        } else if (currentText.length >= 25_000) {
                            collectChapter(currentTitle, currentText.toString())
                            currentText.setLength(0)
                            currentTitle = "$currentTitle (续)"
                        }
                    }
                    line = reader.readLine()
                }
            }
        } ?: error("无法读取 TXT 文件流")

        if (currentText.isNotBlank()) {
            val finalTitle = if (!foundExplicitChapter && chapterIndex > 0) {
                "第 ${chapterIndex + 1} 节"
            } else if (!foundExplicitChapter) {
                "正文"
            } else {
                currentTitle
            }
            collectChapter(finalTitle, currentText.toString())
            currentText.setLength(0)
        }

        if (parsedChapters.isEmpty() || totalWords == 0L) {
            error("未能从文件中解析出有效小说正文")
        }

        onProgress(ImportProgress(fileName, "正在写入数据库…", parsedChapters.size))
        val finalBook = commitImportedBookAtomically(
            bookId = bookId,
            incomingBook = initialBook,
            parsedChapters = parsedChapters,
            totalWords = totalWords
        )
        onProgress(ImportProgress(fileName, "导入完成，共 ${parsedChapters.size} 章", parsedChapters.size))
        return finalBook
    }

    private suspend fun importEpub(
        openStream: () -> InputStream?,
        fileName: String,
        metadata: BookImportMetadata,
        onProgress: (ImportProgress) -> Unit
    ): BookEntity {
        val fallbackTitle = metadata.title?.takeIf { it.isNotBlank() }
            ?: fileName.substringBeforeLast('.').ifBlank { "未命名 EPUB" }
        val bookId = metadata.bookId?.takeIf { it.isNotBlank() }
            ?: "local_epub_${UUID.randomUUID().toString().take(12)}"
        onProgress(ImportProgress(fileName, "正在准备 EPUB 流式解析…", 0))

        // Spool EPUB to a temporary file and read entries on demand via ZipFile to avoid loading whole archive into RAM
        val tempEpub = File(context.cacheDir, "epub_import_${UUID.randomUUID().toString().take(8)}.epub")
        var tmpCoverFile: File? = null
        var finalCoverFile: File? = null
        try {
            openStream()?.use { raw ->
                tempEpub.outputStream().use { out ->
                    raw.copyTo(out, bufferSize = 32 * 1024)
                }
            } ?: error("无法读取 EPUB 文件流")

            if (!tempEpub.exists() || tempEpub.length() <= 0L) {
                error("EPUB 文件为空")
            }

            ZipFile(tempEpub).use { zipFile ->
                val entryMap = LinkedHashMap<String, ZipEntry>()
                val entriesEnum = zipFile.entries()
                while (entriesEnum.hasMoreElements()) {
                    val entry = entriesEnum.nextElement()
                    if (!entry.isDirectory) {
                        val normalizedName = entry.name.replace("\\", "/").removePrefix("/")
                        entryMap[normalizedName] = entry
                    }
                }

                fun readEntryText(path: String, maxBytes: Int = 8 * 1024 * 1024): String? {
                    val entry = entryMap[path]
                        ?: entryMap.entries.firstOrNull { it.key.equals(path, ignoreCase = true) }?.value
                        ?: return null
                    return readZipFileEntryBytes(zipFile, entry, maxBytes)?.toString(Charsets.UTF_8)
                }

                var opfPath: String? = null
                val containerXml = readEntryText("META-INF/container.xml", maxBytes = 1024 * 1024)
                if (containerXml != null) {
                    val doc = Jsoup.parse(containerXml, "", Parser.xmlParser())
                    opfPath = doc.selectFirst("rootfile")?.attr("full-path")?.trim()?.removePrefix("/")
                }
                if (opfPath.isNullOrBlank()) {
                    opfPath = entryMap.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
                }

                val opfDir = opfPath?.substringBeforeLast('/', "") ?: ""
                var title = fallbackTitle
                var author = metadata.author?.takeIf { it.isNotBlank() } ?: "未知作者"
                var description = metadata.description.orEmpty()
                val manifest = LinkedHashMap<String, ManifestItem>()
                val spineIds = ArrayList<String>()
                var coverItemId: String? = null

                val opfXml = opfPath?.let { readEntryText(it, maxBytes = 4 * 1024 * 1024) }
                if (opfXml != null) {
                    val opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser())
                    if (metadata.title.isNullOrBlank()) {
                        title = opfDoc.selectFirst("dc|title, title")?.text()?.trim().orEmpty().ifEmpty { fallbackTitle }
                    }
                    if (metadata.author.isNullOrBlank()) {
                        author = opfDoc.selectFirst("dc|creator, creator")?.text()?.trim().orEmpty().ifEmpty { "未知作者" }
                    }
                    if (description.isBlank()) {
                        description = opfDoc.selectFirst("dc|description, description")?.text()?.trim().orEmpty()
                    }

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

                val hrefToTitle = HashMap<String, String>()
                val ncxEntry = manifest.values.firstOrNull {
                    it.mediaType.contains("ncx", ignoreCase = true) || it.path.endsWith(".ncx", ignoreCase = true)
                }
                val ncxXml = ncxEntry?.let { readEntryText(it.path, maxBytes = 4 * 1024 * 1024) }
                if (ncxEntry != null && ncxXml != null) {
                    val ncxDir = ncxEntry.path.substringBeforeLast('/', "")
                    val ncxDoc = Jsoup.parse(ncxXml, "", Parser.xmlParser())
                    ncxDoc.select("navPoint").forEach { navPoint ->
                        val navLabel = navPoint.selectFirst("navLabel > text")?.text()?.trim().orEmpty()
                        val src = navPoint.selectFirst("content")?.attr("src")?.substringBefore('#')?.trim().orEmpty()
                        if (navLabel.isNotEmpty() && src.isNotEmpty()) {
                            hrefToTitle[resolveZipPath(ncxDir, src)] = navLabel
                        }
                    }
                }

                val chapterPaths = if (spineIds.isNotEmpty()) {
                    spineIds.mapNotNull { manifest[it]?.path }
                } else {
                    entryMap.keys.filter {
                        it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true)
                    }.sorted()
                }

                val parsedChapters = ArrayList<ChapterEntity>(chapterPaths.size.coerceAtLeast(16))
                var chapterIndex = 0
                var totalWords = 0L

                for (path in chapterPaths) {
                    coroutineContext.ensureActive()
                    val html = readEntryText(path, maxBytes = 6 * 1024 * 1024) ?: continue
                    val doc = Jsoup.parse(html)
                    doc.select("script, style").remove()

                    val headingTitle = hrefToTitle[path]
                        ?: doc.selectFirst("h1, h2, h3, title")?.text()?.trim()
                            ?.takeIf { it.isNotBlank() && it.length <= 60 }
                        ?: "第 ${chapterIndex + 1} 章"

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

                    parsedChapters.add(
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

                    if (chapterIndex % 30 == 0) {
                        onProgress(ImportProgress(fileName, "正在解析 EPUB 章节…", chapterIndex))
                    }
                }

                if (parsedChapters.isEmpty() || totalWords == 0L) {
                    error("未能从 EPUB 中解析出有效章节正文")
                }

                // Stage cover into a .tmp file and only replace existing cover AFTER DB transaction succeeds
                var localCoverPath: String? = metadata.coverUrl
                if (localCoverPath.isNullOrBlank()) {
                    val coverManifestItem = coverItemId?.let { manifest[it] }
                        ?: manifest.values.firstOrNull {
                            it.mediaType.startsWith("image/") && it.path.lowercase().contains("cover")
                        }
                    val coverEntry = coverManifestItem?.path?.let { p ->
                        entryMap[p] ?: entryMap.entries.firstOrNull { it.key.equals(p, ignoreCase = true) }?.value
                    }
                    if (coverManifestItem != null && coverEntry != null) {
                        val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
                        val ext = coverManifestItem.path.substringAfterLast('.', "jpg").take(5)
                        val targetCover = File(coverDir, "$bookId.$ext")
                        val stagedCover = File(coverDir, "$bookId.$ext.tmp")
                        val coverBytes = readZipFileEntryBytes(zipFile, coverEntry, maxBytes = 8 * 1024 * 1024)
                        if (coverBytes != null && coverBytes.isNotEmpty()) {
                            stagedCover.writeBytes(coverBytes)
                            tmpCoverFile = stagedCover
                            finalCoverFile = targetCover
                            localCoverPath = targetCover.absolutePath
                        }
                    }
                }

                val initialBook = BookEntity(
                    id = bookId,
                    title = title,
                    author = author,
                    coverUrl = localCoverPath,
                    coverColorSeed = abs(title.hashCode()),
                    description = description.ifBlank { "EPUB 电子书" },
                    sourceType = metadata.sourceType ?: BookSourceType.LOCAL_EPUB.name,
                    remoteBookUrl = metadata.remoteBookUrl,
                    aiTagsJson = metadata.aiTagsJson,
                    aiReviewSummary = metadata.aiReviewSummary,
                    aiWarningNotes = metadata.aiWarningNotes,
                    aiRating = metadata.aiRating,
                    aiUpdatedAt = if (metadata.aiReviewSummary.isNotBlank() || metadata.aiTagsJson.length > 2) {
                        System.currentTimeMillis()
                    } else {
                        0L
                    },
                    category = metadata.category?.takeIf { it.isNotBlank() } ?: "EPUB 精装"
                )

                onProgress(ImportProgress(fileName, "正在写入数据库…", parsedChapters.size))
                val finalBook = commitImportedBookAtomically(
                    bookId = bookId,
                    incomingBook = initialBook,
                    parsedChapters = parsedChapters,
                    totalWords = totalWords
                )
                // Transaction committed: now safely swap staged cover into place
                val staged = tmpCoverFile
                val target = finalCoverFile
                if (staged != null && target != null && staged.exists()) {
                    if (!staged.renameTo(target)) {
                        staged.copyTo(target, overwrite = true)
                        staged.delete()
                    }
                    tmpCoverFile = null
                }
                onProgress(ImportProgress(fileName, "EPUB 导入完成，共 ${parsedChapters.size} 章", parsedChapters.size))
                return finalBook
            }
        } catch (t: Throwable) {
            tmpCoverFile?.delete()
            throw t
        } finally {
            tmpCoverFile?.delete()
            tempEpub.delete()
        }
    }

    /**
     * Atomically replaces chapters and updates book metadata inside a single Room transaction,
     * preserving existing reading progress, audio progress, audio links, and AI notes whenever
     * an existing bookId is re-imported.
     */
    private suspend fun commitImportedBookAtomically(
        bookId: String,
        incomingBook: BookEntity,
        parsedChapters: List<ChapterEntity>,
        totalWords: Long
    ): BookEntity {
        lateinit var committed: BookEntity
        database.withTransaction {
            val existing = database.bookDao().getBookById(bookId)
            val existingChaptersByIndex = if (existing != null) {
                database.chapterDao().getAllChaptersOnce(bookId).associateBy { it.chapterIndex }
            } else {
                emptyMap()
            }
            val mergedChapters = mergeChaptersPreservingAudioAndProgress(
                existingByIndex = existingChaptersByIndex,
                parsedChapters = parsedChapters
            )
            val merged = mergeBookPreservingProgress(
                existing = existing,
                incoming = incomingBook,
                totalChapters = mergedChapters.size,
                totalWords = totalWords
            )
            database.bookDao().upsertBook(merged)
            database.chapterDao().deleteChaptersForBook(bookId)
            mergedChapters.chunked(40).forEach { chunk ->
                database.chapterDao().insertChapters(chunk)
            }
            committed = merged
        }
        return committed
    }

    private fun detectCharset(openStream: () -> InputStream?): Charset {
        val sample = ByteArray(32 * 1024)
        var readLen = 0
        openStream()?.use { stream ->
            var offset = 0
            while (offset < sample.size) {
                val n = stream.read(sample, offset, sample.size - offset)
                if (n <= 0) break
                offset += n
            }
            readLen = offset
        }
        return detectCharsetFromSample(sample, readLen)
    }

    private fun detectCharsetFromSample(sample: ByteArray, readLen: Int): Charset {
        if (readLen <= 0) return Charsets.UTF_8

        if (readLen >= 3 && sample[0] == 0xEF.toByte() && sample[1] == 0xBB.toByte() && sample[2] == 0xBF.toByte()) {
            return Charsets.UTF_8
        }
        if (readLen >= 2 && sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) {
            return Charsets.UTF_16LE
        }
        if (readLen >= 2 && sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) {
            return Charsets.UTF_16BE
        }

        // Only trim an incomplete trailing UTF-8 sequence when the buffer filled completely
        val safeLen = if (readLen == sample.size) trimIncompleteUtf8TailLen(sample, readLen) else readLen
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

    private fun trimIncompleteUtf8TailLen(buf: ByteArray, len: Int): Int {
        if (len <= 0) return 0
        var i = len - 1
        var contCount = 0
        while (i >= 0 && contCount < 3 && (buf[i].toInt() and 0xC0) == 0x80) {
            i--
            contCount++
        }
        if (i < 0) return len
        val lead = buf[i].toInt() and 0xFF
        val expectedLen = when {
            (lead and 0x80) == 0x00 -> 1
            (lead and 0xE0) == 0xC0 -> 2
            (lead and 0xF0) == 0xE0 -> 3
            (lead and 0xF8) == 0xF0 -> 4
            else -> return len
        }
        val actualLen = len - i
        return if (actualLen < expectedLen) i else len
    }

    private fun queryDisplayName(uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment
    }

    private fun readZipFileEntryBytes(zipFile: ZipFile, entry: ZipEntry, maxBytes: Int): ByteArray? {
        if (entry.size > maxBytes.toLong()) return null
        return zipFile.getInputStream(entry).use { ins ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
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

    companion object {
        internal fun mergeChaptersPreservingAudioAndProgress(
            existingByIndex: Map<Int, ChapterEntity>,
            parsedChapters: List<ChapterEntity>
        ): List<ChapterEntity> {
            if (existingByIndex.isEmpty()) return parsedChapters
            return parsedChapters.map { ch ->
                val old = existingByIndex[ch.chapterIndex] ?: return@map ch
                ch.copy(
                    hasCloudAudio = old.hasCloudAudio,
                    audioDurationMs = old.audioDurationMs,
                    audioVoiceLabel = old.audioVoiceLabel,
                    audioTtsModel = old.audioTtsModel,
                    audioTtsModelLabel = old.audioTtsModelLabel,
                    audioLocalPath = old.audioLocalPath,
                    audioAlignmentJson = old.audioAlignmentJson,
                    audioAlignmentMode = old.audioAlignmentMode,
                    lastAudioPositionMs = old.lastAudioPositionMs,
                    lastAudioParagraphIndex = old.lastAudioParagraphIndex,
                    lastAudioUpdatedAt = old.lastAudioUpdatedAt
                )
            }
        }

        internal fun mergeBookPreservingProgress(
            existing: BookEntity?,
            incoming: BookEntity,
            totalChapters: Int,
            totalWords: Long,
            nowMs: Long = System.currentTimeMillis()
        ): BookEntity {
            val safeChapterCount = totalChapters.coerceAtLeast(1)
            if (existing == null) {
                return incoming.copy(
                    totalWordCount = totalWords,
                    totalChapters = totalChapters,
                    lastReadTime = nowMs
                )
            }
            val keepAiTags = if (incoming.aiTagsJson.length > 2) incoming.aiTagsJson else existing.aiTagsJson
            val keepAiSummary = incoming.aiReviewSummary.ifBlank { existing.aiReviewSummary }
            val keepAiWarnings = incoming.aiWarningNotes.ifBlank { existing.aiWarningNotes }
            val keepAiRating = if (incoming.aiRating > 0f) incoming.aiRating else existing.aiRating
            val keepAiUpdated = if (incoming.aiUpdatedAt > 0L) incoming.aiUpdatedAt else existing.aiUpdatedAt
            return incoming.copy(
                coverUrl = incoming.coverUrl?.takeIf { it.isNotBlank() } ?: existing.coverUrl,
                totalWordCount = totalWords,
                totalChapters = totalChapters,
                currentChapterIndex = existing.currentChapterIndex.coerceIn(0, safeChapterCount - 1),
                currentParagraphIndex = existing.currentParagraphIndex.coerceAtLeast(0),
                currentPageIndex = existing.currentPageIndex.coerceAtLeast(0),
                scrollOffset = existing.scrollOffset.coerceAtLeast(0),
                addedTime = existing.addedTime,
                lastReadTime = nowMs,
                aiTagsJson = keepAiTags,
                aiReviewSummary = keepAiSummary,
                aiWarningNotes = keepAiWarnings,
                aiRating = keepAiRating,
                aiUpdatedAt = keepAiUpdated,
                audioChaptersCount = existing.audioChaptersCount
            )
        }
    }
}
