package com.example.audio.localneural

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class LocalModelDownloadState(
    val isDownloading: Boolean = false,
    val modelId: String = "",
    val progress: Float = 0f,
    val statusText: String = "",
    val error: String? = null
)

/**
 * Manages built-in asset availability and optional on-device downloading/extraction
 * of the Kokoro int8 multi-language neural TTS model (`.tar.bz2`).
 */
class LocalNeuralModelManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val _downloadState = MutableStateFlow(LocalModelDownloadState())
    val downloadState: StateFlow<LocalModelDownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    private fun modelsRootDir(): File = File(context.filesDir, "local_tts_models").apply { mkdirs() }

    fun modelDir(modelId: String): File = File(modelsRootDir(), modelId)

    fun isBuiltInVitsAvailable(): Boolean = runCatching {
        context.assets.list(LocalNeuralModelCatalog.VITS_AISHELL3_ID)
            ?.contains("model.onnx") == true
    }.getOrDefault(false)

    fun isKokoroInstalled(): Boolean {
        val dir = modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID)
        val hasModel = File(dir, "model.int8.onnx").exists() || File(dir, "model.onnx").exists()
        return hasModel &&
            File(dir, "voices.bin").exists() &&
            File(dir, "tokens.txt").exists()
    }

    fun isModelReady(modelId: String): Boolean = when (modelId) {
        LocalNeuralModelCatalog.KOKORO_V1_1_ID -> isKokoroInstalled()
        else -> isBuiltInVitsAvailable()
    }

    fun kokoroModelFileName(): String {
        val dir = modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID)
        return if (File(dir, "model.int8.onnx").exists()) "model.int8.onnx" else "model.onnx"
    }

    fun resolveKokoroLexiconPaths(): String {
        val dir = modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID)
        val candidates = listOf("lexicon-us-en.txt", "lexicon-zh.txt", "lexicon.txt")
            .map { File(dir, it) }
            .filter { it.exists() }
        return candidates.joinToString(",") { it.absolutePath }
    }

    fun resolveKokoroRuleFsts(): String {
        val dir = modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID)
        val candidates = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst")
            .map { File(dir, it) }
            .filter { it.exists() }
        return candidates.joinToString(",") { it.absolutePath }
    }

    fun deleteKokoroModel(): Boolean {
        val dir = modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID)
        val ok = if (dir.exists()) dir.deleteRecursively() else true
        _downloadState.value = LocalModelDownloadState(statusText = "已移除 Kokoro 高清模型")
        return ok
    }

    fun cancelDownload() {
        activeJob?.cancel()
        activeJob = null
        _downloadState.value = LocalModelDownloadState(isDownloading = false, statusText = "已取消下载")
    }

    suspend fun downloadAndInstallKokoro(jobRef: Job? = null): Result<File> = withContext(Dispatchers.IO) {
        if (jobRef != null) activeJob = jobRef
        val modelId = LocalNeuralModelCatalog.KOKORO_V1_1_ID
        val archiveFile = File(context.cacheDir, "$modelId.tar.bz2.part")
        val stagingDir = File(modelsRootDir(), "${modelId}_staging_${System.currentTimeMillis()}")
        val finalDir = modelDir(modelId)

        try {
            _downloadState.value = LocalModelDownloadState(
                isDownloading = true,
                modelId = modelId,
                progress = 0.02f,
                statusText = "正在连接下载 Kokoro 高清模型 (~140MB)..."
            )
            val request = Request.Builder()
                .url(LocalNeuralModelCatalog.KOKORO_DOWNLOAD_URL)
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("下载失败：HTTP ${resp.code}")
                }
                val body = resp.body ?: error("下载响应为空")
                val total = body.contentLength().takeIf { it > 0L } ?: (141L * 1024L * 1024L)
                var downloaded = 0L
                val buf = ByteArray(64 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(archiveFile).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val p = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            _downloadState.value = LocalModelDownloadState(
                                isDownloading = true,
                                modelId = modelId,
                                progress = p * 0.85f,
                                statusText = "下载中 ${downloaded / (1024 * 1024)}MB / ${total / (1024 * 1024)}MB"
                            )
                        }
                    }
                }
            }

            _downloadState.value = LocalModelDownloadState(
                isDownloading = true,
                modelId = modelId,
                progress = 0.88f,
                statusText = "正在解压模型文件..."
            )
            stagingDir.mkdirs()
            extractTarBz2Safely(archiveFile, stagingDir)

            // Locate extracted model root (archive contains a single top-level folder)
            val extractedRoot = stagingDir.listFiles()?.firstOrNull { it.isDirectory } ?: stagingDir
            val hasModel = File(extractedRoot, "model.int8.onnx").exists() || File(extractedRoot, "model.onnx").exists()
            if (!hasModel || !File(extractedRoot, "voices.bin").exists() || !File(extractedRoot, "tokens.txt").exists()) {
                error("模型包校验失败：缺少核心文件")
            }

            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!extractedRoot.renameTo(finalDir)) {
                extractedRoot.copyRecursively(finalDir, overwrite = true)
            }

            _downloadState.value = LocalModelDownloadState(
                isDownloading = false,
                modelId = modelId,
                progress = 1f,
                statusText = "Kokoro 高清模型已就绪"
            )
            Result.success(finalDir)
        } catch (ce: CancellationException) {
            _downloadState.value = LocalModelDownloadState(isDownloading = false, statusText = "已取消下载")
            throw ce
        } catch (t: Throwable) {
            _downloadState.value = LocalModelDownloadState(
                isDownloading = false,
                modelId = modelId,
                error = t.message ?: "下载或解压失败"
            )
            Result.failure(t)
        } finally {
            archiveFile.delete()
            stagingDir.deleteRecursively()
            activeJob = null
        }
    }

    /**
     * Extracts a `.tar.bz2` archive into [destDir] with strict canonical path validation
     * to block path-traversal (Zip-Slip) entries.
     */
    internal fun extractTarBz2Safely(archiveFile: File, destDir: File) {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalFile
        BufferedInputStream(FileInputStream(archiveFile)).use { rawIn ->
            BZip2CompressorInputStream(rawIn).use { bzIn ->
                TarArchiveInputStream(bzIn).use { tarIn ->
                    while (true) {
                        val entry = tarIn.nextEntry ?: break
                        val name = entry.name ?: continue
                        val outFile = File(canonicalDest, name).canonicalFile
                        val inside = outFile.path == canonicalDest.path ||
                            outFile.path.startsWith(canonicalDest.path + File.separator)
                        if (!inside) {
                            throw SecurityException("Illegal archive entry path: $name")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { out ->
                                tarIn.copyTo(out)
                            }
                        }
                    }
                }
            }
        }
    }
}
