package com.example.audio.localneural

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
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

    @Volatile private var activeCall: okhttp3.Call? = null
    private val installMutex = Mutex()

    private fun modelsRootDir(): File = File(context.filesDir, "local_tts_models").apply { mkdirs() }

    fun modelDir(modelId: String): File = File(modelsRootDir(), modelId)

    fun isBuiltInVitsAvailable(): Boolean = runCatching {
        val files = context.assets.list(LocalNeuralModelCatalog.VITS_AISHELL3_ID)?.toSet().orEmpty()
        files.containsAll(LocalNeuralModelCatalog.builtInFiles.keys)
    }.getOrDefault(false)

    internal fun isCompleteKokoro(dir: File): Boolean {
        val model = File(dir, "model.int8.onnx").takeIf { it.isFile } ?: File(dir, "model.onnx")
        return model.isFile && model.length() >= 100_000_000L &&
            File(dir, "voices.bin").length() == 53_790_720L &&
            listOf("tokens.txt", "lexicon-zh.txt", "lexicon-us-en.txt", "phone-zh.fst", "date-zh.fst", "number-zh.fst")
                .all { File(dir, it).let { f -> f.isFile && f.length() > 0 } }
    }

    fun isKokoroInstalled() = isCompleteKokoro(modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID))

    fun isModelReady(modelId: String): Boolean = when (modelId) {
        LocalNeuralModelCatalog.KOKORO_V1_1_ID -> isKokoroInstalled()
        else -> isBuiltInVitsAvailable()
    }

    suspend fun deleteKokoroModel(): Boolean = withContext(Dispatchers.IO) {
        installMutex.withLock {
            val dir = modelDir(LocalNeuralModelCatalog.KOKORO_V1_1_ID)
            val ok = !dir.exists() || dir.deleteRecursively()
            _downloadState.value = LocalModelDownloadState(
                statusText = if (ok) "已移除 Kokoro 高清模型" else "无法删除模型，请重试")
            ok
        }
    }

    fun cancelDownload() {
        activeJob?.cancel()
        activeCall?.cancel()
        _downloadState.value = LocalModelDownloadState(isDownloading = false, statusText = "已取消安装")
    }

    suspend fun downloadAndInstallKokoro(
        jobRef: Job? = null,
        source: android.net.Uri? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        installMutex.withLock {
            activeJob = jobRef ?: coroutineContext[Job]
            val job = coroutineContext[Job]
            val modelId = LocalNeuralModelCatalog.KOKORO_V1_1_ID
            val archiveFile = File(context.cacheDir, "$modelId.tar.bz2.part")
            val stagingDir = File(modelsRootDir(), "${modelId}_staging_${System.currentTimeMillis()}")
            val finalDir = modelDir(modelId)

            try {
                val action = if (source == null) "下载" else "导入"
                _downloadState.value = LocalModelDownloadState(
                    isDownloading = true, modelId = modelId, statusText = "正在准备${action}高清模型…"
                )
                require(archiveFile.parentFile!!.usableSpace > 450L * 1024 * 1024) { "空间不足，请至少预留 450 MB" }
                val digest = MessageDigest.getInstance("SHA-256")
                val expectedSize = 147082503L
                fun copyModel(input: java.io.InputStream) {
                    var copied = 0L
                    val buf = ByteArray(64 * 1024)
                    FileOutputStream(archiveFile).use { output ->
                        while (true) {
                            job?.ensureActive()
                            val read = input.read(buf)
                            if (read < 0) break
                            copied += read
                            require(copied <= expectedSize) { "文件过大，请选择原始 Kokoro v1.1 压缩包" }
                            output.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            _downloadState.value = LocalModelDownloadState(
                                isDownloading = true, modelId = modelId,
                                progress = 0.85f * copied / expectedSize,
                                statusText = "${action}中 ${copied / (1024 * 1024)} MB / 140 MB"
                            )
                        }
                    }
                    require(copied == expectedSize) { "文件不完整，请选择原始 Kokoro v1.1 压缩包" }
                }
                if (source != null) {
                    val input = context.contentResolver.openInputStream(source)
                        ?: error("无法读取文件，请重新选择压缩包")
                    input.use(::copyModel)
                } else {
                    val request = Request.Builder().url(LocalNeuralModelCatalog.KOKORO_DOWNLOAD_URL).build()
                    val call = httpClient.newCall(request)
                    activeCall = call
                    job?.ensureActive()
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) error("下载失败（HTTP ${resp.code}），可从文件导入")
                        val body = resp.body ?: error("下载响应为空")
                        body.byteStream().use(::copyModel)
                    }
                }

                _downloadState.value = LocalModelDownloadState(
                    isDownloading = true,
                    modelId = modelId,
                    progress = 0.88f,
                    statusText = "正在解压模型文件..."
                )
                val hex = digest.digest().joinToString("") { "%02x".format(it) }
                require(hex == "6ea79a9e7384721688b715d0fd4075a057559ca98e82b17760ead993918c777c") {
                    "模型包校验未通过，请选择未修改的 Kokoro v1.1 原始压缩包"
                }
                stagingDir.mkdirs()
                extractTarBz2Safely(archiveFile, stagingDir)

                // Locate extracted model root (archive contains a single top-level folder)
                val extractedRoot = stagingDir.listFiles()?.firstOrNull { it.isDirectory } ?: stagingDir
                check(isCompleteKokoro(extractedRoot)) { "模型包缺少文件，请重新下载" }
                job?.ensureActive()
                val previous = File(modelsRootDir(), "${modelId}_previous")
                if (previous.exists()) check(previous.deleteRecursively()) { "请清理存储空间后重试" }
                if (finalDir.exists()) check(finalDir.renameTo(previous)) { "模型正在使用，请稍后重试" }
                if (!extractedRoot.renameTo(finalDir)) {
                    previous.renameTo(finalDir)
                    error("无法安装模型，已保留原文件")
                }
                previous.deleteRecursively()

                _downloadState.value = LocalModelDownloadState(
                    isDownloading = false,
                    modelId = modelId,
                    progress = 1f,
                    statusText = "Kokoro 高清模型已就绪"
                )
                Result.success(finalDir)
            } catch (ce: CancellationException) {
                _downloadState.value = LocalModelDownloadState(isDownloading = false, statusText = "已取消安装")
                throw ce
            } catch (t: Throwable) {
                if (job?.isCancelled == true) {
                    _downloadState.value = LocalModelDownloadState(statusText = "已取消安装")
                    throw CancellationException("已取消安装")
                }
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
                activeCall = null
            }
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
                        activeJob?.ensureActive()
                        val entry = tarIn.nextEntry ?: break
                        if (entry.isSymbolicLink || entry.isLink) throw SecurityException("压缩包中存在链接")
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
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    activeJob?.ensureActive()
                                    val size = tarIn.read(buffer)
                                    if (size < 0) break
                                    out.write(buffer, 0, size)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
