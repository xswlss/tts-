package com.example.data.network

import com.example.data.local.BookEntity
import com.example.data.local.BookSourceType
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class DeviceNotApprovedException(
    val deviceStatus: String,
    override val message: String
) : Exception(message)

data class StorageStatsDto(
    val enabled: Boolean = false,
    val configured: Boolean = false,
    val remote: String = "",
    val localCacheBytes: Long = 0L,
    val localCacheMaxBytes: Long = 0L,
    val totalBooks: Int = 0,
    val cloudBackedBooks: Int = 0
)

data class AudioSynthJobDto(
    val jobId: String = "",
    val bookId: String = "",
    val bookTitle: String = "",
    val chapterStart: Int = 0,
    val chapterEnd: Int = 0,
    val targetChapterIndices: List<Int>? = null,
    val skippedExistingCount: Int = 0,
    val ttsModel: String? = null,
    val ttsModelLabel: String? = null,
    val voiceId: String = "volc_tianmeitaozi_2.0",
    val voiceLabel: String = "甜美桃子 2.0 (Qwen3-TTS 1.7B)",
    val enginePreference: String? = "qwen3_t4",
    val resolvedEngine: String? = null,
    val fallbackReason: String? = null,
    val estimatedChars: Int? = null,
    val estimatedCu: Double? = null,
    val status: String = "pending",
    val totalChapters: Int = 0,
    val completedChapters: Int = 0,
    val currentChapterIndex: Int? = null,
    val currentChapterTitle: String? = null,
    val lastHeartbeatAt: Long? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val error: String? = null
)

data class AudioJobsListResponse(
    val ok: Boolean = false,
    val colabNotebookUrl: String = "",
    val jobs: List<AudioSynthJobDto> = emptyList()
)

data class CreateAudioJobResponse(
    val ok: Boolean = false,
    val autoDispatched: Boolean = false,
    val skippedAll: Boolean = false,
    val skippedExistingCount: Int = 0,
    val message: String? = null,
    val job: AudioSynthJobDto? = null,
    val uploadedToDrive: Boolean = false,
    val colabNotebookUrl: String = ""
)

data class ClearAudioJobsResponse(
    val ok: Boolean = false,
    val removedCount: Int = 0
)

data class DeleteBookAudioResponse(
    val ok: Boolean = false,
    val bookId: String = "",
    val deletedCount: Int = 0,
    val remainingAudioCount: Int = 0
)

data class BookAudioItemDto(
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val durationMs: Long = 0L,
    val voiceLabel: String = "",
    val ttsModel: String? = null,
    val ttsModelLabel: String? = null,
    val ttsEngine: String? = null,
    val alignmentMode: String = "",
    val cuesCount: Int = 0,
    val mimeType: String = "",
    val fileSizeBytes: Long = 0L,
    val updatedAt: Long = 0L
)

data class BookAudioListResponse(
    val ok: Boolean = false,
    val bookId: String = "",
    val cloudBacked: Boolean = false,
    val audioChaptersCount: Int = 0,
    @SerializedName(value = "chapters", alternate = ["audios"])
    val audios: List<BookAudioItemDto> = emptyList()
)

data class ColabUsageStatusDto(
    val ok: Boolean = false,
    val available: Boolean = false,
    val balanceUnits: Double? = null,
    val usageRatePerHr: Double? = null,
    val activeAssignments: Int = 0,
    val dispatcherBusy: Boolean = false,
    val activeJobId: String? = null,
    val warmSessionActive: Boolean = false,
    val idleShutdownAt: Long? = null,
    val activeEngineMode: String? = null,
    val activeTtsModel: String? = null,
    val defaultTtsModel: String? = null,
    val activeGpuType: String? = null,
    val fast2xCharThreshold: Int = 800,
    val vllmCharThreshold: Int = 8000,
    val lastT4Rate: Double? = null,
    val lastL4Rate: Double? = null,
    val l4CooldownUntil: Long? = null,
    val l4CooldownReason: String? = null,
    val vllmCacheReady: Boolean = false,
    val estimatedHoursQwen3T4: Double? = null,
    val estimatedHoursT4Fast: Double? = null,
    val estimatedHoursT4Vllm: Double? = null,
    val estimatedHoursL4: Double? = null,
    val estimatedHoursFast: Double? = null,
    val estimatedHoursVllm: Double? = null,
    val error: String? = null
)

data class McpHealthResponse(
    val ok: Boolean = false,
    val serverName: String = "",
    val version: String = "",
    val localBooksCount: Int = 0,
    val pendingTasksCount: Int = 0,
    val revision: Long = 0L,
    val mcpEndpoint: String = "/mcp",
    val storage: StorageStatsDto? = null
)

data class DeviceRequestResponse(
    val ok: Boolean = false,
    val status: String = "pending",
    val pairingCode: String = "",
    val deviceToken: String? = null,
    val autoRebound: Boolean = false,
    val message: String = ""
)

data class DeviceStatusResponse(
    val ok: Boolean = false,
    val status: String = "unregistered",
    val pairingCode: String = "",
    val deviceToken: String? = null
)

data class RemoteChapterSummary(
    val index: Int,
    val title: String,
    val url: String? = null,
    val wordCount: Int = 0,
    val hasAudio: Boolean = false,
    val audioDurationMs: Long = 0L,
    val audioVoiceLabel: String? = null,
    val audioTtsModel: String? = null,
    val audioTtsModelLabel: String? = null,
    val alignmentMode: String? = null
)

data class ChapterAudioCueDto(
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val text: String = "",
    val paragraphIndex: Int? = null,
    val charStart: Int? = null,
    val charEnd: Int? = null
)

data class RemoteChapterAudioMeta(
    val bookId: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val mimeType: String = "audio/mpeg",
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val voiceLabel: String = "云端精制音轨",
    val ttsModel: String? = null,
    val ttsModelLabel: String? = null,
    val ttsEngine: String? = null,
    val alignmentMode: String = "auto_weighted",
    val bodyCoverageRatio: Float = 0f,
    val streamPath: String = "",
    val externalUrl: String? = null,
    val cues: List<ChapterAudioCueDto> = emptyList(),
    val updatedAt: Long = 0L
)

data class RemoteChapterContent(
    val index: Int,
    val title: String,
    val content: String,
    val wordCount: Int = 0
)

data class ClientDownloadTaskDto(
    val id: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val title: String = "",
    val author: String = "佚名",
    val description: String = "",
    val category: String = "AI 投喂",
    val coverUrl: String? = null,
    val aiTags: List<String> = emptyList(),
    val aiReviewSummary: String = "",
    val aiWarningNotes: String = "",
    val aiRating: Float = 0f,
    val status: String = "pending",
    val bookId: String? = null,
    val error: String? = null,
    val serverError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

data class SyncBookDto(
    val id: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val description: String,
    val sourceType: String,
    val sourceId: String?,
    val remoteBookUrl: String?,
    val totalWordCount: Long,
    val totalChapters: Int,
    val currentChapterIndex: Int,
    val currentParagraphIndex: Int,
    val scrollOffset: Int,
    val lastReadTime: Long,
    val updatedAt: Long = lastReadTime,
    val aiTags: List<String>,
    val aiReviewSummary: String,
    val aiWarningNotes: String,
    val aiRating: Float,
    val aiUpdatedAt: Long,
    val category: String,
    val audioChaptersCount: Int = 0,
    val localFilePath: String? = null,
    val cloudFilePath: String? = null,
    val cloudChaptersJsonPath: String? = null,
    val cloudBacked: Boolean = false
) {
    val hasServerContent: Boolean
        get() = cloudBacked ||
            !cloudFilePath.isNullOrBlank() ||
            !cloudChaptersJsonPath.isNullOrBlank() ||
            !localFilePath.isNullOrBlank() ||
            audioChaptersCount > 0 ||
            (sourceType != BookSourceType.LOCAL_TXT.name && sourceType != BookSourceType.LOCAL_EPUB.name)
}

data class SyncPayload(
    val books: List<SyncBookDto>,
    val deletedBookIds: List<String> = emptyList()
)

data class SyncResultResponse(
    val ok: Boolean = false,
    val revision: Long = 0L,
    val syncedBooks: Int = 0,
    val books: List<SyncBookDto> = emptyList(),
    val deletedBookIds: List<String> = emptyList(),
    val pendingTasks: List<ClientDownloadTaskDto> = emptyList()
)

data class McpLiveEvent(
    val event: String,
    val revision: Long = 0L,
    val reason: String = "",
    val bookId: String? = null,
    val taskId: String? = null
)

class McpApiClient(
    private val httpClientOverride: OkHttpClient? = null
) {
    val gson: Gson = Gson()

    val httpClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        httpClientOverride ?: OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        httpClientOverride ?: httpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val sseClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        httpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    internal fun buildRequest(
        baseUrl: String,
        path: String,
        deviceId: String = "",
        deviceToken: String = "",
        method: String = "GET",
        jsonBody: String? = null,
        accept: String = "application/json"
    ): Request {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val url = if (path.startsWith("http")) path else "$cleanBase$path"
        val builder = Request.Builder()
            .url(url)
            .header("Accept", accept)
        if (deviceId.isNotBlank()) {
            builder.header("X-Device-Id", deviceId.trim())
        }
        if (deviceToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${deviceToken.trim()}")
        }
        when (method) {
            "POST" -> builder.post((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            "PUT" -> builder.put((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            "PATCH" -> builder.patch((jsonBody ?: "{}").toRequestBody(jsonMediaType))
            "DELETE" -> if (jsonBody != null) builder.delete(jsonBody.toRequestBody(jsonMediaType)) else builder.delete()
            else -> builder.get()
        }
        return builder.build()
    }

    private fun checkErrorResponse(code: Int, bodyStr: String, fallbackMsg: String) {
        if (code == 403) {
            val obj = runCatching { gson.fromJson(bodyStr, JsonObject::class.java) }.getOrNull()
            if (obj?.get("code")?.asString == "DEVICE_NOT_APPROVED") {
                val status = obj.get("deviceStatus")?.asString ?: "revoked"
                val msg = obj.get("error")?.asString ?: "当前设备尚未获服务器管理员同意，仅可使用本地功能"
                throw DeviceNotApprovedException(status, msg)
            }
        }
        error("$fallbackMsg (HTTP $code): ${bodyStr.take(120)}")
    }

    // ==================== Device Approval Pairing API ====================
    suspend fun requestDeviceAccess(
        baseUrl: String,
        deviceId: String,
        deviceName: String,
        model: String,
        appVersion: String,
        claimSecret: String,
        hardwareFingerprint: String = ""
    ): Result<DeviceRequestResponse> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "请先填写服务器地址" }
            val body = gson.toJson(
                mapOf(
                    "deviceId" to deviceId,
                    "deviceName" to deviceName,
                    "model" to model,
                    "appVersion" to appVersion,
                    "claimSecret" to claimSecret,
                    "hardwareFingerprint" to hardwareFingerprint
                )
            )
            val req = buildRequest(baseUrl, "/api/devices/request", method = "POST", jsonBody = body)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("提交接入申请失败 (HTTP ${resp.code}): ${bodyStr.take(120)}")
                }
                gson.fromJson(bodyStr, DeviceRequestResponse::class.java)
                    ?: error("服务端响应解析失败")
            }
        }
    }

    suspend fun checkDeviceStatus(
        baseUrl: String,
        deviceId: String,
        claimSecret: String
    ): Result<DeviceStatusResponse> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "未配置服务器地址" }
            val body = gson.toJson(mapOf("deviceId" to deviceId, "claimSecret" to claimSecret))
            val req = buildRequest(baseUrl, "/api/devices/status", method = "POST", jsonBody = body)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("查询审批状态失败 (HTTP ${resp.code})")
                }
                gson.fromJson(bodyStr, DeviceStatusResponse::class.java)
                    ?: error("状态响应解析失败")
            }
        }
    }

    // ==================== Protected Cloud Book API ====================
    suspend fun testConnection(
        baseUrl: String,
        deviceId: String,
        deviceToken: String
    ): Result<McpHealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "请先填写服务器地址" }
            val req = buildRequest(baseUrl, "/api/health", deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "连接失败")
                gson.fromJson(bodyStr, McpHealthResponse::class.java)
                    ?: error("服务端返回格式异常")
            }
        }
    }

    suspend fun triggerRescan(
        baseUrl: String,
        deviceId: String,
        deviceToken: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "请先填写服务器地址" }
            val req = buildRequest(baseUrl, "/api/scan", deviceId, deviceToken, method = "POST")
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "重扫失败")
                val obj = runCatching { gson.fromJson(bodyStr, JsonObject::class.java) }.getOrNull()
                val scanned = obj?.get("localBooksCount")?.asInt ?: 0
                "服务端书库重扫完成，当前共 $scanned 本书籍"
            }
        }
    }

    suspend fun syncWithServer(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        localBooks: List<BookEntity>,
        deletedBookIds: List<String> = emptyList()
    ): Result<SyncResultResponse> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "请先配置服务器地址" }
            val payload = SyncPayload(
                books = localBooks.map { it.toSyncDto(gson) },
                deletedBookIds = deletedBookIds
            )
            val req = buildRequest(
                baseUrl,
                "/api/sync",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "同步失败")
                gson.fromJson(bodyStr, SyncResultResponse::class.java)
                    ?: error("同步响应解析失败")
            }
        }
    }

    suspend fun fetchRemoteChapters(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String
    ): Result<List<RemoteChapterSummary>> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val req = buildRequest(baseUrl, "/api/books/$encodedId/chapters", deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "获取目录失败")
                val json = gson.fromJson(bodyStr, JsonObject::class.java)
                val arr = json.getAsJsonArray("chapters") ?: return@runCatching emptyList()
                val type = object : TypeToken<List<RemoteChapterSummary>>() {}.type
                gson.fromJson<List<RemoteChapterSummary>>(arr, type) ?: emptyList()
            }
        }
    }

    suspend fun fetchRemoteChaptersBatch(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        from: Int,
        limit: Int = 50
    ): Result<List<RemoteChapterContent>> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val req = buildRequest(
                baseUrl,
                "/api/books/$encodedId/chapters/batch?from=$from&limit=$limit",
                deviceId,
                deviceToken
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "批量拉取章节失败")
                val json = gson.fromJson(bodyStr, JsonObject::class.java)
                val arr = json.getAsJsonArray("chapters") ?: return@runCatching emptyList()
                val type = object : TypeToken<List<RemoteChapterContent>>() {}.type
                gson.fromJson<List<RemoteChapterContent>>(arr, type) ?: emptyList()
            }
        }
    }

    suspend fun fetchRemoteChapterContent(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        chapterIndex: Int
    ): Result<RemoteChapterContent> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val req = buildRequest(baseUrl, "/api/books/$encodedId/chapter/$chapterIndex", deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "拉取正文失败")
                gson.fromJson(bodyStr, RemoteChapterContent::class.java)
                    ?: error("章节正文解析失败")
            }
        }
    }

    suspend fun fetchChapterAudioMeta(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        chapterIndex: Int
    ): Result<RemoteChapterAudioMeta?> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val req = buildRequest(
                baseUrl,
                "/api/books/$encodedId/chapter/$chapterIndex/audio/meta",
                deviceId,
                deviceToken
            )
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) return@runCatching null
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "获取章节音频信息失败")
                val root = gson.fromJson(bodyStr, JsonObject::class.java)
                val audioElem = root?.get("audio") ?: return@runCatching null
                gson.fromJson(audioElem, RemoteChapterAudioMeta::class.java)
            }
        }
    }

    suspend fun downloadChapterAudioFile(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        streamPath: String,
        destFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val req = buildRequest(
                baseUrl,
                streamPath,
                deviceId,
                deviceToken,
                accept = "audio/*,application/octet-stream"
            )
            downloadClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    checkErrorResponse(resp.code, errText, "拉取章节音频失败")
                }
                val stream = resp.body?.byteStream() ?: error("音频响应流为空")
                destFile.parentFile?.mkdirs()
                val tmp = File(destFile.parentFile, "${destFile.name}.tmp")
                var total = 0L
                tmp.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        out.write(buf, 0, n)
                    }
                }
                if (total < 128L) {
                    tmp.delete()
                    error("下载到的章节音频为空")
                }
                if (destFile.exists()) destFile.delete()
                tmp.renameTo(destFile)
                destFile
            }
        }
    }

    suspend fun pushProgressToMcp(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        chapterIndex: Int,
        paragraphIndex: Int,
        scrollOffset: Int
    ) = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) return@withContext
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val body = gson.toJson(
                mapOf(
                    "chapterIndex" to chapterIndex,
                    "paragraphIndex" to paragraphIndex,
                    "scrollOffset" to scrollOffset,
                    "lastReadTime" to System.currentTimeMillis()
                )
            )
            val req = buildRequest(
                baseUrl,
                "/api/books/$encodedId/progress",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = body
            )
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun pushAiReviewToMcp(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        tags: List<String>,
        summary: String,
        warnings: String,
        rating: Float
    ) = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) return@withContext
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8")
            val body = gson.toJson(
                mapOf(
                    "aiTags" to tags,
                    "aiReviewSummary" to summary,
                    "aiWarningNotes" to warnings,
                    "aiRating" to rating
                )
            )
            val req = buildRequest(
                baseUrl,
                "/api/books/$encodedId/ai-review",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = body
            )
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun deleteRemoteBook(baseUrl: String, deviceId: String, deviceToken: String, bookId: String) =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) return@withContext
            runCatching {
                val encodedId = URLEncoder.encode(bookId, "UTF-8")
                val req = buildRequest(baseUrl, "/api/books/$encodedId", deviceId, deviceToken, method = "DELETE")
                httpClient.newCall(req).execute().close()
            }
        }

    suspend fun fetchDownloadTasks(
        baseUrl: String,
        deviceId: String,
        deviceToken: String
    ): Result<List<ClientDownloadTaskDto>> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseUrl.isNotBlank()) { "未配置服务器地址" }
            val req = buildRequest(baseUrl, "/api/tasks?status=all", deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "获取下载队列失败")
                val json = gson.fromJson(bodyStr, JsonObject::class.java)
                val arr = json.getAsJsonArray("tasks") ?: return@runCatching emptyList()
                val type = object : TypeToken<List<ClientDownloadTaskDto>>() {}.type
                gson.fromJson<List<ClientDownloadTaskDto>>(arr, type) ?: emptyList()
            }
        }
    }

    suspend fun reportTaskStatus(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        taskId: String,
        status: String,
        error: String? = null,
        bookId: String? = null
    ) = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) return@withContext
        runCatching {
            val encodedId = URLEncoder.encode(taskId, "UTF-8")
            val map = HashMap<String, Any>()
            map["status"] = status
            if (error != null) map["error"] = error
            if (bookId != null) map["bookId"] = bookId
            val req = buildRequest(
                baseUrl,
                "/api/tasks/$encodedId/status",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(map)
            )
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun completeTask(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        taskId: String,
        book: SyncBookDto,
        chapters: List<Map<String, String>>? = null
    ) = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) return@withContext
        runCatching {
            val encodedId = URLEncoder.encode(taskId, "UTF-8")
            val payload = HashMap<String, Any>()
            payload["book"] = book
            if (!chapters.isNullOrEmpty()) {
                payload["chapters"] = chapters
            }
            val req = buildRequest(
                baseUrl,
                "/api/tasks/$encodedId/complete",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            httpClient.newCall(req).execute().close()
        }
    }

    suspend fun downloadTaskFile(
        url: String,
        headers: Map<String, String>,
        destFile: File
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val builder = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
                )
            headers.forEach { (k, v) -> builder.header(k, v) }

            downloadClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("手机端下载失败 (HTTP ${resp.code})")
                }
                val contentLength = resp.body?.contentLength() ?: -1L
                val maxBytes = 100L * 1024L * 1024L
                if (contentLength > maxBytes) {
                    error("下载文件超过 100MB 上限")
                }
                val stream = resp.body?.byteStream() ?: error("下载响应体为空")
                var total = 0L
                destFile.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > maxBytes) error("下载体积超过 100MB 上限")
                        out.write(buf, 0, n)
                    }
                }
                if (total <= 0L) error("下载内容为空 (0 bytes)")
                guessDownloadFileName(resp.header("Content-Disposition"), url)
            }
        }
    }

    fun listenEventStreamBlocking(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        onCallCreated: (Call) -> Unit,
        onConnected: () -> Unit,
        onRevoked: () -> Unit,
        onAppUpdate: (String) -> Unit = {},
        onEvent: (McpLiveEvent) -> Unit
    ) {
        val req = buildRequest(
            baseUrl,
            "/api/events",
            deviceId,
            deviceToken,
            accept = "text/event-stream"
        )
        val call = sseClient.newCall(req)
        onCallCreated(call)
        call.execute().use { resp ->
            if (resp.code == 403) {
                onRevoked()
                return
            }
            if (!resp.isSuccessful) {
                error("SSE 连接失败 (HTTP ${resp.code})")
            }
            onConnected()
            val bodyStream = resp.body?.byteStream() ?: return
            BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                var currentEvent = "message"
                val dataBuf = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith(":") -> Unit
                        line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                            dataBuf.append(line.removePrefix("data:").trim())
                        }
                        line.isEmpty() -> {
                            if (dataBuf.isNotEmpty()) {
                                val raw = dataBuf.toString()
                                dataBuf.setLength(0)
                                if (currentEvent == "revoked") {
                                    onRevoked()
                                    return
                                }
                                if (currentEvent == "app_update") {
                                    onAppUpdate(raw)
                                    currentEvent = "message"
                                    continue
                                }
                                val parsed = runCatching {
                                    val obj = gson.fromJson(raw, JsonObject::class.java)
                                    McpLiveEvent(
                                        event = currentEvent,
                                        revision = obj?.get("revision")?.asLong ?: 0L,
                                        reason = obj?.get("reason")?.asString.orEmpty(),
                                        bookId = obj?.get("bookId")?.takeIf { !it.isJsonNull }?.asString,
                                        taskId = obj?.get("taskId")?.takeIf { !it.isJsonNull }?.asString
                                    )
                                }.getOrNull()
                                if (parsed != null) {
                                    onEvent(parsed)
                                }
                                currentEvent = "message"
                            }
                        }
                    }
                }
            }
        }
    }

    suspend fun fetchAudioJobs(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        refreshFromDrive: Boolean = true
    ): Result<AudioJobsListResponse> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「云端连接」绑定服务端"))
        }
        runCatching {
            val path = if (refreshFromDrive) "/api/audio/jobs?refresh=1" else "/api/audio/jobs"
            val req = buildRequest(baseUrl, path, deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "获取音频制作队列失败")
                gson.fromJson(bodyStr, AudioJobsListResponse::class.java) ?: AudioJobsListResponse()
            }
        }
    }

    suspend fun createAudioJob(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        chapterStart: Int,
        chapterEnd: Int,
        ttsModel: String = "qwen3_tts",
        voiceLabel: String? = null,
        enginePreference: String = "auto",
        targetChapterIndices: List<Int>? = null
    ): Result<CreateAudioJobResponse> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「云端连接」绑定服务端"))
        }
        runCatching {
            val payload = linkedMapOf<String, Any>(
                "bookId" to bookId,
                "chapterStart" to chapterStart,
                "chapterEnd" to chapterEnd,
                "ttsModel" to ttsModel,
                "enginePreference" to if (ttsModel == "qwen3_tts") "qwen3_t4" else enginePreference
            )
            if (!voiceLabel.isNullOrBlank()) {
                payload["voiceLabel"] = voiceLabel
            }
            if (!targetChapterIndices.isNullOrEmpty()) {
                payload["targetChapterIndices"] = targetChapterIndices
            }
            val req = buildRequest(
                baseUrl,
                "/api/audio/jobs",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "提交音频制作任务失败")
                gson.fromJson(bodyStr, CreateAudioJobResponse::class.java) ?: CreateAudioJobResponse()
            }
        }
    }

    suspend fun saveDefaultTtsModel(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        defaultTtsModel: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未绑定服务端"))
        }
        runCatching {
            val req = buildRequest(
                baseUrl,
                "/api/audio/colab-config",
                deviceId,
                deviceToken,
                method = "PUT",
                jsonBody = gson.toJson(mapOf("defaultTtsModel" to defaultTtsModel))
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "保存默认模型失败")
                defaultTtsModel
            }
        }
    }

    suspend fun deleteAudioJob(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        jobId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先绑定服务端"))
        }
        runCatching {
            val encodedId = URLEncoder.encode(jobId.trim(), "UTF-8")
            val req = buildRequest(
                baseUrl,
                "/api/audio/jobs/$encodedId",
                deviceId,
                deviceToken,
                method = "DELETE"
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "删除压制任务记录失败")
                true
            }
        }
    }

    suspend fun clearAudioJobs(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        statuses: List<String>
    ): Result<ClearAudioJobsResponse> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先绑定服务端"))
        }
        runCatching {
            val req = buildRequest(
                baseUrl,
                "/api/audio/jobs/clear",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(mapOf("statuses" to statuses))
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "批量清理压制记录失败")
                gson.fromJson(bodyStr, ClearAudioJobsResponse::class.java) ?: ClearAudioJobsResponse()
            }
        }
    }

    suspend fun fetchBookAudioList(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String
    ): Result<BookAudioListResponse> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先绑定服务端"))
        }
        runCatching {
            val encodedId = URLEncoder.encode(bookId.trim(), "UTF-8")
            val req = buildRequest(
                baseUrl,
                "/api/books/$encodedId/audio",
                deviceId,
                deviceToken,
                method = "GET"
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "获取书籍云端音频清单失败")
                gson.fromJson(bodyStr, BookAudioListResponse::class.java) ?: BookAudioListResponse()
            }
        }
    }

    suspend fun deleteBookChapterAudio(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        chapterIndices: List<Int>,
        clearAll: Boolean = false
    ): Result<DeleteBookAudioResponse> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先绑定服务端"))
        }
        runCatching {
            val encodedId = URLEncoder.encode(bookId.trim(), "UTF-8")
            val payload = mapOf(
                "chapterIndices" to chapterIndices,
                "clearAll" to clearAll
            )
            val req = buildRequest(
                baseUrl,
                "/api/books/$encodedId/audio",
                deviceId,
                deviceToken,
                method = "DELETE",
                jsonBody = gson.toJson(payload)
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "删除云端章节音频失败")
                gson.fromJson(bodyStr, DeleteBookAudioResponse::class.java) ?: DeleteBookAudioResponse()
            }
        }
    }

    suspend fun saveColabNotebookUrl(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        colabNotebookUrl: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「云端连接」绑定服务端"))
        }
        runCatching {
            val req = buildRequest(
                baseUrl,
                "/api/audio/colab-config",
                deviceId,
                deviceToken,
                method = "PUT",
                jsonBody = gson.toJson(mapOf("colabNotebookUrl" to colabNotebookUrl.trim()))
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "保存 Colab 链接失败")
                val obj = gson.fromJson(bodyStr, JsonObject::class.java)
                obj?.get("colabNotebookUrl")?.asString.orEmpty()
            }
        }
    }

    suspend fun fetchColabStatus(
        baseUrl: String,
        deviceId: String,
        deviceToken: String
    ): Result<ColabUsageStatusDto> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先绑定服务端"))
        }
        runCatching {
            val req = buildRequest(baseUrl, "/api/audio/colab-status", deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "获取 Colab 状态失败")
                gson.fromJson(bodyStr, ColabUsageStatusDto::class.java) ?: ColabUsageStatusDto()
            }
        }
    }

    suspend fun stopColabNow(
        baseUrl: String,
        deviceId: String,
        deviceToken: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先绑定服务端"))
        }
        runCatching {
            val req = buildRequest(baseUrl, "/api/audio/colab-stop", deviceId, deviceToken, method = "POST", jsonBody = "{}")
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "停止 Colab 失败")
                true
            }
        }
    }

    // ==================== Built-in Book-Hunting Agent Server APIs (Download & Book Dir Only) ====================
    suspend fun agentListServerBooks(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        query: String = ""
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「MewCP 云端连接」绑定并通过服务端审批"))
        }
        runCatching {
            val suffix = if (query.isNotBlank()) "?q=${URLEncoder.encode(query.trim(), "UTF-8")}" else ""
            val req = buildRequest(baseUrl, "/api/agent/books$suffix", deviceId, deviceToken)
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "查询服务器书架失败")
                gson.fromJson(bodyStr, JsonObject::class.java) ?: JsonObject()
            }
        }
    }

    suspend fun agentFetchFanqieMobileChapters(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        items: List<Map<String, String>>
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("VPS 尚未连接审批"))
        }
        runCatching {
            val payload = mapOf(
                "bookId" to bookId,
                "items" to items
            )
            val req = buildRequest(
                baseUrl,
                "/api/agent/search-engine/fanqie/chapters",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            downloadClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "VPS 番茄原生协议拉取失败")
                gson.fromJson(bodyStr, JsonObject::class.java) ?: JsonObject()
            }
        }
    }

    suspend fun agentServerDownload(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        payload: Map<String, Any?>
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「MewCP 云端连接」绑定并通过服务端审批"))
        }
        runCatching {
            val req = buildRequest(
                baseUrl,
                "/api/agent/download",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            downloadClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "服务器下载失败")
                gson.fromJson(bodyStr, JsonObject::class.java) ?: JsonObject()
            }
        }
    }

    suspend fun agentUploadBookToServer(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        payload: Map<String, Any?>
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「MewCP 云端连接」绑定并通过服务端审批"))
        }
        runCatching {
            val req = buildRequest(
                baseUrl,
                "/api/agent/upload-book",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            downloadClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "上传书籍到服务器失败")
                gson.fromJson(bodyStr, JsonObject::class.java) ?: JsonObject()
            }
        }
    }

    suspend fun agentPatchServerBook(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        payload: Map<String, Any?>
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「MewCP 云端连接」绑定并通过服务端审批"))
        }
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8").replace("+", "%20")
            val req = buildRequest(
                baseUrl,
                "/api/agent/books/$encodedId",
                deviceId,
                deviceToken,
                method = "PATCH",
                jsonBody = gson.toJson(payload)
            )
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "更新服务器书籍信息失败")
                gson.fromJson(bodyStr, JsonObject::class.java) ?: JsonObject()
            }
        }
    }

    suspend fun agentSetServerBookCover(
        baseUrl: String,
        deviceId: String,
        deviceToken: String,
        bookId: String,
        payload: Map<String, Any?>
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请先在「MewCP 云端连接」绑定并通过服务端审批"))
        }
        runCatching {
            val encodedId = URLEncoder.encode(bookId, "UTF-8").replace("+", "%20")
            val req = buildRequest(
                baseUrl,
                "/api/agent/books/$encodedId/cover",
                deviceId,
                deviceToken,
                method = "POST",
                jsonBody = gson.toJson(payload)
            )
            downloadClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) checkErrorResponse(resp.code, bodyStr, "设置服务器书籍封面失败")
                gson.fromJson(bodyStr, JsonObject::class.java) ?: JsonObject()
            }
        }
    }

    private fun guessDownloadFileName(contentDisposition: String?, url: String): String {
        if (!contentDisposition.isNullOrBlank()) {
            val utf8 = Regex("filename\\*=UTF-8''([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
                .find(contentDisposition)?.groupValues?.getOrNull(1)
            if (!utf8.isNullOrBlank()) {
                return runCatching { URLDecoder.decode(utf8.trim('"', '\''), "UTF-8") }.getOrDefault(utf8)
            }
            val plain = Regex("filename=\"?([^\";\\r\\n]+)\"?", RegexOption.IGNORE_CASE)
                .find(contentDisposition)?.groupValues?.getOrNull(1)
            if (!plain.isNullOrBlank()) return plain.trim()
        }
        val pathPart = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return runCatching { URLDecoder.decode(pathPart, "UTF-8") }
            .getOrDefault(pathPart)
            .ifBlank { "ai_download.txt" }
    }
}

fun BookEntity.toSyncDto(gson: Gson): SyncBookDto {
    val tags: List<String> = runCatching {
        val type = object : TypeToken<List<String>>() {}.type
        gson.fromJson<List<String>>(aiTagsJson, type) ?: emptyList()
    }.getOrDefault(emptyList())

    val syncSafeCoverUrl = coverUrl?.trim()?.takeIf { url ->
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("/api/")
    }

    return SyncBookDto(
        id = id,
        title = title,
        author = author,
        coverUrl = syncSafeCoverUrl,
        description = description,
        sourceType = sourceType,
        sourceId = sourceId,
        remoteBookUrl = remoteBookUrl,
        totalWordCount = totalWordCount,
        totalChapters = totalChapters,
        currentChapterIndex = currentChapterIndex,
        currentParagraphIndex = currentParagraphIndex,
        scrollOffset = scrollOffset,
        lastReadTime = lastReadTime,
        updatedAt = lastReadTime,
        aiTags = tags,
        aiReviewSummary = aiReviewSummary,
        aiWarningNotes = aiWarningNotes,
        aiRating = aiRating,
        aiUpdatedAt = aiUpdatedAt,
        category = category,
        audioChaptersCount = audioChaptersCount
    )
}

fun parseAiTags(aiTagsJson: String, gson: Gson = Gson()): List<String> {
    if (aiTagsJson.isBlank()) return emptyList()
    return runCatching {
        val type = object : TypeToken<List<String>>() {}.type
        gson.fromJson<List<String>>(aiTagsJson, type) ?: emptyList()
    }.getOrDefault(emptyList())
}
