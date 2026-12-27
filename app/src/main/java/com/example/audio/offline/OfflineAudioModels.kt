package com.example.audio.offline

import android.content.Context
import com.example.data.network.ChapterAudioCueDto
import com.google.gson.Gson
import java.io.File
import java.security.MessageDigest

enum class OfflinePackageStatus { READY, STALE, PARTIAL, FAILED }
enum class OfflineTaskStatus { QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED }
enum class OfflineTaskScope(val label: String) {
    CHAPTER("当前章节"),
    NEXT_N("后续章节"),
    RANGE("指定范围"),
    FULL_BOOK("整本书")
}

data class CacheBreakdown(
    val textCacheBytes: Long = 0L,
    val tempTtsCacheBytes: Long = 0L,
    val edgeCacheBytes: Long = 0L,
    val craftAudioBytes: Long = 0L,
    val offlineAudioBytes: Long = 0L
) {
    val temporaryTotalBytes: Long get() = textCacheBytes + tempTtsCacheBytes + edgeCacheBytes + craftAudioBytes
    val totalBytes: Long get() = temporaryTotalBytes + offlineAudioBytes
}

data class OfflineChunkManifest(
    val chunkIndex: Int,
    val fileName: String,
    val byteLength: Long,
    val sha256: String,
    val text: String,
    val voiceId: String,
    val paragraphIndices: List<Int>,
    val spokenStartInParagraph: Int = 0,
    val spokenEndInParagraph: Int = 0,
    val rawStartInParagraph: Int = 0,
    val rawEndInParagraph: Int = 0,
    val estimatedDurationMs: Long = 1000L,
    val cues: List<ChapterAudioCueDto> = emptyList(),
    val roleId: String? = null
)

data class OfflineAudioManifest(
    val schemaVersion: Int = 1,
    val packageKey: String,
    val bookId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val rawContentHash: String,
    val spokenContentHash: String,
    val engineType: String,
    val voiceId: String,
    val speechRate: Float,
    val speechPitch: Int,
    val plannerVersion: String,
    val chunks: List<OfflineChunkManifest>,
    val rawParagraphs: List<String> = emptyList(),
    val rawContentText: String = "",
    val multiVoiceRoleMapJson: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class OfflineVerificationResult(
    val isComplete: Boolean,
    val validChunks: List<Int>,
    val missingOrCorruptChunks: List<Int>,
    val manifest: OfflineAudioManifest?
)

class InsufficientStorageException(message: String) : IllegalStateException(message)

/**
 * Persistent private storage helper under `context.filesDir/offline_audio`.
 * Completely isolated from `context.cacheDir` so temporary cache clearing never touches
 * user-saved offline audiobook packages.
 */
object OfflineAudioStorage {
    private val gson = Gson()
    const val ROOT_DIR_NAME = "offline_audio"
    const val MANIFEST_FILE_NAME = "manifest.json"
    const val MIN_FREE_SPACE_BYTES = 2L * 1024L * 1024L // 2 MB safety floor

    fun rootDir(context: Context): File = File(context.filesDir, ROOT_DIR_NAME).apply { mkdirs() }

    fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64).ifBlank { "default" }

    fun packageDir(context: Context, bookId: String, packageKey: String): File =
        File(File(rootDir(context), sanitizeSegment(bookId)), sanitizeSegment(packageKey))

    fun manifestFile(dir: File): File = File(dir, MANIFEST_FILE_NAME)

    fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun buildPackageKey(
        bookId: String,
        rawContentHash: String,
        spokenContentHash: String,
        engineType: String,
        voiceId: String,
        speechRate: Float,
        speechPitch: Int,
        plannerVersion: String
    ): String {
        val raw = "$bookId|$rawContentHash|$spokenContentHash|$engineType|$voiceId|${"%.2f".format(speechRate)}|$speechPitch|$plannerVersion"
        return sha256Hex(raw.toByteArray(Charsets.UTF_8)).take(24)
    }

    fun writeChunkAtomically(
        dir: File,
        fileName: String,
        bytes: ByteArray,
        availableBytesProvider: (File) -> Long = { it.usableSpace },
        minRequiredBytes: Long = bytes.size.toLong() + MIN_FREE_SPACE_BYTES
    ): Pair<File, String> {
        dir.mkdirs()
        val available = availableBytesProvider(dir)
        if (available in 1 until minRequiredBytes) {
            throw InsufficientStorageException("存储空间不足（可用 ${available / 1024}KB，需要 ${minRequiredBytes / 1024}KB）")
        }
        if (available == 0L && bytes.isNotEmpty() && availableBytesProvider(dir) == 0L) {
            // Note: virtual/test dirs may report 0 only if explicitly mocked
            throw InsufficientStorageException("存储空间不足，无法写入离线音频")
        }
        val dest = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")
        try {
            tmp.writeBytes(bytes)
            val hash = sha256Hex(bytes)
            if (tmp.length() != bytes.size.toLong() || tmp.length() == 0L) {
                tmp.delete()
                error("离线音频分块校验失败：$fileName")
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return dest to hash
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun writeManifestAtomically(dir: File, manifest: OfflineAudioManifest): File {
        dir.mkdirs()
        val dest = manifestFile(dir)
        val tmp = File(dir, "$MANIFEST_FILE_NAME.tmp")
        try {
            tmp.writeText(gson.toJson(manifest), Charsets.UTF_8)
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return dest
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    fun readManifest(manifestFile: File): OfflineAudioManifest? {
        if (!manifestFile.exists() || manifestFile.length() == 0L) return null
        return runCatching {
            val raw = gson.fromJson(manifestFile.readText(Charsets.UTF_8), OfflineAudioManifest::class.java)
                ?: return null
            val rawChunks = (raw.chunks ?: emptyList()).map { ch ->
                ch.copy(
                    fileName = ch.fileName ?: "",
                    sha256 = ch.sha256 ?: "",
                    text = ch.text ?: "",
                    voiceId = ch.voiceId ?: "",
                    paragraphIndices = ch.paragraphIndices ?: emptyList(),
                    cues = ch.cues ?: emptyList()
                )
            }
            val sortedChunks = rawChunks.sortedBy { it.chunkIndex }
            val normalizedParagraphs = when {
                raw.rawParagraphs != null && raw.rawParagraphs.isNotEmpty() -> raw.rawParagraphs
                sortedChunks.isNotEmpty() -> sortedChunks.map { it.text }
                else -> emptyList()
            }
            val normalizedContentText = when {
                !raw.rawContentText.isNullOrEmpty() -> raw.rawContentText
                normalizedParagraphs.isNotEmpty() -> normalizedParagraphs.joinToString("\n")
                else -> ""
            }
            raw.copy(
                packageKey = raw.packageKey ?: "",
                bookId = raw.bookId ?: "",
                chapterTitle = raw.chapterTitle ?: "",
                rawContentHash = raw.rawContentHash ?: "",
                spokenContentHash = raw.spokenContentHash ?: "",
                engineType = raw.engineType ?: "",
                voiceId = raw.voiceId ?: "",
                plannerVersion = raw.plannerVersion ?: "",
                chunks = sortedChunks,
                rawParagraphs = normalizedParagraphs,
                rawContentText = normalizedContentText
            )
        }.getOrNull()
    }

    fun verifyPackage(dir: File, expectedChunkCount: Int? = null): OfflineVerificationResult {
        val rawManifest = readManifest(manifestFile(dir))
            ?: return OfflineVerificationResult(
                isComplete = false,
                validChunks = emptyList(),
                missingOrCorruptChunks = if (expectedChunkCount != null) (0 until expectedChunkCount).toList() else listOf(0),
                manifest = null
            )
        val sortedChunks = rawManifest.chunks.sortedBy { it.chunkIndex }
        val manifest = rawManifest.copy(chunks = sortedChunks)
        if (sortedChunks.isEmpty()) {
            return OfflineVerificationResult(
                isComplete = false,
                validChunks = emptyList(),
                missingOrCorruptChunks = listOf(0),
                manifest = manifest
            )
        }
        val targetCount = expectedChunkCount ?: sortedChunks.size
        val seenIndices = HashSet<Int>()
        val duplicateIndices = HashSet<Int>()
        val valid = ArrayList<Int>(sortedChunks.size)
        val bad = linkedSetOf<Int>()
        var prevCueStartMs = 0L
        for (chunk in sortedChunks) {
            if (!seenIndices.add(chunk.chunkIndex)) {
                duplicateIndices.add(chunk.chunkIndex)
                bad.add(chunk.chunkIndex)
                continue
            }
            var cuesMonotonic = true
            var chunkLastStartMs = prevCueStartMs
            for (cue in chunk.cues) {
                if (cue.startMs < 0L || cue.endMs < cue.startMs || cue.startMs < chunkLastStartMs) {
                    cuesMonotonic = false
                    break
                }
                chunkLastStartMs = cue.startMs
            }
            val f = File(dir, chunk.fileName)
            val ok = f.exists() &&
                f.length() == chunk.byteLength &&
                f.length() > 0L &&
                cuesMonotonic &&
                runCatching { sha256Hex(f) == chunk.sha256 }.getOrDefault(false)
            if (ok) {
                valid.add(chunk.chunkIndex)
                prevCueStartMs = chunkLastStartMs
            } else {
                bad.add(chunk.chunkIndex)
            }
        }
        // Require contiguous unique indices covering 0 until targetCount
        for (expectedIdx in 0 until targetCount) {
            if (expectedIdx !in seenIndices) {
                bad.add(expectedIdx)
            }
        }
        val countMismatch = sortedChunks.size != targetCount
        return OfflineVerificationResult(
            isComplete = bad.isEmpty() && duplicateIndices.isEmpty() && !countMismatch,
            validChunks = valid,
            missingOrCorruptChunks = bad.toList().sorted(),
            manifest = manifest
        )
    }

    fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
