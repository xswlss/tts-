package com.example.agent

import com.example.data.repository.BookRepository
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class AgentStepSnapshot(
    val assistantText: String = "",
    val reasoningText: String = "",
    val toolTraces: List<AgentToolTrace> = emptyList(),
    val statusLine: String = "",
    val isStreamingText: Boolean = false
)

internal data class LlmTurnResult(
    val content: String,
    val reasoning: String,
    val toolCalls: JsonArray
)

/**
 * Pure, testable OpenAI/DeepSeek SSE delta accumulator supporting:
 * - incremental `delta.content`
 * - incremental `delta.reasoning_content` / `delta.reasoning`
 * - fragmented `delta.tool_calls` merged by `index`
 */
internal class SseStreamAccumulator {
    private data class ToolCallBuilder(
        var id: String = "",
        var type: String = "function",
        val name: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder()
    )

    val contentBuilder = StringBuilder()
    val reasoningBuilder = StringBuilder()
    private val toolCallsByIndex = TreeMap<Int, ToolCallBuilder>()

    /**
     * Feeds a single SSE `data:` JSON payload (without leading `data:`).
     * Returns true if text/reasoning grew and UI should refresh.
     */
    fun acceptDataPayload(payload: String): Boolean {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return false
        val root = runCatching { JsonParser.parseString(trimmed).asJsonObject }.getOrNull() ?: return false
        val choices = root.getAsJsonArray("choices") ?: return false
        if (choices.size() == 0) return false
        val choice = choices[0].asJsonObject
        val delta = choice.getAsJsonObject("delta") ?: choice.getAsJsonObject("message") ?: return false

        var textChanged = false

        val reasoningChunk = delta.get("reasoning_content")?.takeIf { !it.isJsonNull }?.asString
            ?: delta.get("reasoning")?.takeIf { !it.isJsonNull }?.asString
        if (!reasoningChunk.isNullOrEmpty()) {
            reasoningBuilder.append(reasoningChunk)
            textChanged = true
        }

        val contentChunk = delta.get("content")?.takeIf { !it.isJsonNull }?.asString
        if (!contentChunk.isNullOrEmpty()) {
            contentBuilder.append(contentChunk)
            textChanged = true
        }

        val tcArray = delta.getAsJsonArray("tool_calls")
        if (tcArray != null) {
            for (el in tcArray) {
                val tc = el.asJsonObject
                val idx = tc.get("index")?.takeIf { !it.isJsonNull }?.asInt ?: toolCallsByIndex.size
                val acc = toolCallsByIndex.getOrPut(idx) { ToolCallBuilder() }
                tc.get("id")?.takeIf { !it.isJsonNull && it.asString.isNotBlank() }?.let { acc.id = it.asString }
                tc.get("type")?.takeIf { !it.isJsonNull && it.asString.isNotBlank() }?.let { acc.type = it.asString }
                val fn = tc.getAsJsonObject("function")
                if (fn != null) {
                    fn.get("name")?.takeIf { !it.isJsonNull }?.asString?.let { acc.name.append(it) }
                    fn.get("arguments")?.takeIf { !it.isJsonNull }?.asString?.let { acc.arguments.append(it) }
                }
            }
        }
        return textChanged
    }

    fun hasToolCalls(): Boolean = toolCallsByIndex.isNotEmpty()

    fun buildResult(): LlmTurnResult {
        val toolCalls = JsonArray()
        for ((idx, acc) in toolCallsByIndex) {
            val fnName = acc.name.toString().trim()
            if (fnName.isEmpty()) continue
            val fnObj = JsonObject().apply {
                addProperty("name", fnName)
                addProperty("arguments", acc.arguments.toString())
            }
            val tcObj = JsonObject().apply {
                addProperty("id", acc.id.ifBlank { "call_${idx}_${System.nanoTime()}" })
                addProperty("type", acc.type.ifBlank { "function" })
                add("function", fnObj)
            }
            toolCalls.add(tcObj)
        }
        return LlmTurnResult(
            content = contentBuilder.toString(),
            reasoning = reasoningBuilder.toString(),
            toolCalls = toolCalls
        )
    }
}

/**
 * Built-in Multi-Provider OpenAI-Compatible Agent Harness with real SSE token streaming.
 *
 * - Supports DeepSeek, OpenAI, OpenRouter, SiliconFlow, Zhipu GLM, Qwen, Moonshot, Gemini OpenAI-compat, and Custom relays.
 * - Real SSE (`stream=true`) incremental text, reasoning_content, and tool_calls streaming with graceful non-stream JSON fallback.
 * - Instant HTTP call cancellation when the user taps Stop.
 */
class DeepSeekAgentHarness(
    private val configStore: AgentConfigStore,
    private val tools: BookAgentTools,
    private val repository: BookRepository
) {
    private val gson: Gson = repository.mcpClient.gson
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val apiClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun runTurn(
        historyMessages: List<AgentUiMessage>,
        userInput: String,
        onProgress: (AgentStepSnapshot) -> Unit
    ): AgentStepSnapshot = withContext(Dispatchers.IO) {
        val cfg = configStore.config.value
        val provider = LlmProviderRegistry.findById(cfg.providerId)
        val apiKey = cfg.apiKey.trim()
        require(apiKey.isNotEmpty()) { "请先点击右上角设置图标填入你的 ${provider.name} API Key 喵~" }

        val prefs = repository.preferences.preferencesFlow.first()
        val localCount = repository.database.bookDao().getAllBooksOnce().size
        val systemPrompt = AgentPromptDefaults.assembleSystemPrompt(
            prompts = cfg.prompts,
            localBookCount = localCount,
            serverConnected = prefs.isCloudApproved
        )

        val includeReasoningContent = provider.supportsThinkingToggle && cfg.thinkingEnabled
        val apiMessages = buildInitialMessages(
            systemPrompt = systemPrompt,
            historyMessages = historyMessages,
            userInput = userInput,
            includeReasoningContentOnHistory = includeReasoningContent
        )

        val toolDefs = tools.buildToolDefinitionsJson()
        val traces = mutableListOf<AgentToolTrace>()
        val reasoningHistory = StringBuilder()
        var finalAnswer = ""
        val maxSteps = cfg.maxToolSteps.coerceIn(1, 20)

        for (step in 1..maxSteps) {
            coroutineContext.ensureActive()
            val prevReasoningSnapshot = reasoningHistory.toString().trim()
            onProgress(
                AgentStepSnapshot(
                    assistantText = finalAnswer,
                    reasoningText = prevReasoningSnapshot,
                    toolTraces = traces.toList(),
                    statusLine = if (step == 1) "小喵连接 ${provider.shortName} 思考中..." else "第 $step 轮工具结果分析中...",
                    isStreamingText = false
                )
            )

            val turnResult = callLlm(
                cfg = cfg,
                apiKey = apiKey,
                messages = apiMessages,
                toolDefs = toolDefs,
                onStreamDelta = { liveContent, liveReasoning, hasPendingTools ->
                    val mergedReasoning = mergeReasoning(prevReasoningSnapshot, liveReasoning)
                    val status = when {
                        hasPendingTools -> "小喵正在准备调用找书工具..."
                        liveContent.isNotEmpty() -> "小喵回复中（SSE 实时流式输出）..."
                        liveReasoning.isNotEmpty() -> "小喵深度思考中..."
                        else -> "小喵思考中..."
                    }
                    onProgress(
                        AgentStepSnapshot(
                            assistantText = liveContent,
                            reasoningText = mergedReasoning,
                            toolTraces = traces.toList(),
                            statusLine = status,
                            isStreamingText = liveContent.isNotEmpty() && !hasPendingTools
                        )
                    )
                }
            )

            val content = turnResult.content
            val reasoning = turnResult.reasoning
            if (reasoning.isNotBlank()) {
                if (reasoningHistory.isNotEmpty()) reasoningHistory.append("\n\n")
                reasoningHistory.append(reasoning.trim())
            }

            val toolCalls = turnResult.toolCalls
            if (toolCalls.size() == 0) {
                finalAnswer = content.ifBlank { "任务已处理完毕喵~" }
                return@withContext AgentStepSnapshot(
                    assistantText = finalAnswer,
                    reasoningText = reasoningHistory.toString().trim(),
                    toolTraces = traces.toList(),
                    statusLine = "",
                    isStreamingText = false
                )
            }

            // Append assistant message with tool_calls (preserving reasoning_content for thinking/reasoning models)
            val assistantMsg = JsonObject().apply {
                addProperty("role", "assistant")
                addProperty("content", content)
                if (reasoning.isNotBlank() || includeReasoningContent) {
                    addProperty("reasoning_content", reasoning)
                }
                add("tool_calls", toolCalls)
            }
            apiMessages.add(assistantMsg)

            // Execute each requested tool call sequentially and emit live progress
            for (el in toolCalls) {
                coroutineContext.ensureActive()
                val tc = el.asJsonObject
                val callId = tc.get("id")?.asString ?: "call_${System.nanoTime()}"
                val fn = tc.getAsJsonObject("function")
                val fnName = fn?.get("name")?.asString.orEmpty()
                val fnArgs = fn?.get("arguments")?.asString.orEmpty()

                val trace = AgentToolTrace(
                    toolName = fnName,
                    displayLabel = tools.humanLabel(fnName),
                    argsSummary = summarizeArgs(fnArgs),
                    status = "running"
                )
                traces.add(trace)
                val traceIdx = traces.lastIndex
                onProgress(
                    AgentStepSnapshot(
                        assistantText = content,
                        reasoningText = reasoningHistory.toString().trim(),
                        toolTraces = traces.toList(),
                        statusLine = "正在执行：${trace.displayLabel}...",
                        isStreamingText = false
                    )
                )

                val toolResultStr = try {
                    val res = tools.executeTool(fnName, fnArgs) { subStatus ->
                        traces[traceIdx] = traces[traceIdx].copy(resultPreview = subStatus)
                        onProgress(
                            AgentStepSnapshot(
                                assistantText = content,
                                reasoningText = reasoningHistory.toString().trim(),
                                toolTraces = traces.toList(),
                                statusLine = subStatus,
                                isStreamingText = false
                            )
                        )
                    }
                    res.fold(
                        onSuccess = { out ->
                            traces[traceIdx] = traces[traceIdx].copy(
                                status = "success",
                                resultPreview = summarizeToolOutput(out)
                            )
                            out
                        },
                        onFailure = { err ->
                            val msg = err.message ?: "工具执行失败"
                            traces[traceIdx] = traces[traceIdx].copy(
                                status = "error",
                                resultPreview = msg.take(180)
                            )
                            gson.toJson(mapOf("ok" to false, "error" to msg))
                        }
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val msg = t.message ?: "工具异常"
                    traces[traceIdx] = traces[traceIdx].copy(status = "error", resultPreview = msg.take(180))
                    gson.toJson(mapOf("ok" to false, "error" to msg))
                }

                val toolMsg = JsonObject().apply {
                    addProperty("role", "tool")
                    addProperty("tool_call_id", callId)
                    addProperty("content", toolResultStr.take(14_000))
                }
                apiMessages.add(toolMsg)

                onProgress(
                    AgentStepSnapshot(
                        assistantText = content,
                        reasoningText = reasoningHistory.toString().trim(),
                        toolTraces = traces.toList(),
                        statusLine = "已完成：${trace.displayLabel}",
                        isStreamingText = false
                    )
                )
            }
        }

        AgentStepSnapshot(
            assistantText = finalAnswer.ifBlank { "本轮已达到最大工具调用步数（$maxSteps 步），以上是当前抓取/换源操作结果喵~ 如果需要继续，可以让我接着处理！" },
            reasoningText = reasoningHistory.toString().trim(),
            toolTraces = traces.toList(),
            statusLine = "",
            isStreamingText = false
        )
    }

    private suspend fun callLlm(
        cfg: DeepSeekAgentConfig,
        apiKey: String,
        messages: JsonArray,
        toolDefs: JsonArray,
        onStreamDelta: (liveContent: String, liveReasoning: String, hasPendingTools: Boolean) -> Unit
    ): LlmTurnResult {
        val provider = LlmProviderRegistry.findById(cfg.providerId)
        val endpoint = LlmProviderRegistry.resolveChatCompletionsUrl(cfg.baseUrl, cfg.providerId)
        val useStream = cfg.streamEnabled
        val body = buildChatCompletionRequestBody(cfg = cfg, messages = messages, toolDefs = toolDefs)

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", if (useStream) "text/event-stream, application/json" else "application/json")
            .post(gson.toJson(body).toRequestBody(jsonMediaType))

        if (cfg.providerId == "openrouter" || endpoint.contains("openrouter.ai", ignoreCase = true)) {
            reqBuilder.header("X-Title", "MewCP Book Agent")
        }

        val call = apiClient.newCall(reqBuilder.build())
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val raw = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    val errMsg = runCatching {
                        JsonParser.parseString(raw).asJsonObject
                            .getAsJsonObject("error")?.get("message")?.asString
                    }.getOrNull() ?: raw.take(240)
                    error("${provider.name} API 错误 (HTTP ${resp.code}): $errMsg")
                }

                val respBody = resp.body ?: error("${provider.name} 返回空响应体")
                val contentType = resp.header("Content-Type").orEmpty().lowercase()

                // Graceful fallback if provider ignored stream=true and returned a regular JSON object
                if (!useStream || contentType.contains("application/json")) {
                    val raw = respBody.string()
                    return parseNonStreamingResponse(raw, provider.name)
                }

                val acc = SseStreamAccumulator()
                var lastEmitTime = 0L
                val reader = BufferedReader(InputStreamReader(respBody.byteStream(), Charsets.UTF_8))
                val dataBuffer = StringBuilder()

                while (true) {
                    coroutineContext.ensureActive()
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("data:") -> {
                            val chunk = line.removePrefix("data:").trim()
                            if (chunk == "[DONE]") break
                            if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                            dataBuffer.append(chunk)
                            // Most OpenAI-compatible streams send single-line JSON per `data:` line
                            if (chunk.startsWith("{") && chunk.endsWith("}")) {
                                val changed = acc.acceptDataPayload(dataBuffer.toString())
                                dataBuffer.clear()
                                val now = System.currentTimeMillis()
                                if (changed && now - lastEmitTime >= 35L) {
                                    lastEmitTime = now
                                    onStreamDelta(
                                        acc.contentBuilder.toString(),
                                        acc.reasoningBuilder.toString(),
                                        acc.hasToolCalls()
                                    )
                                }
                            }
                        }
                        line.isBlank() -> {
                            if (dataBuffer.isNotEmpty()) {
                                val changed = acc.acceptDataPayload(dataBuffer.toString())
                                dataBuffer.clear()
                                val now = System.currentTimeMillis()
                                if (changed && now - lastEmitTime >= 35L) {
                                    lastEmitTime = now
                                    onStreamDelta(
                                        acc.contentBuilder.toString(),
                                        acc.reasoningBuilder.toString(),
                                        acc.hasToolCalls()
                                    )
                                }
                            }
                        }
                        line.trimStart().startsWith("{") -> {
                            // Some relays omit `data:` and return raw JSON despite missing content-type
                            return parseNonStreamingResponse(line + reader.readText(), provider.name)
                        }
                    }
                }

                if (dataBuffer.isNotEmpty()) {
                    acc.acceptDataPayload(dataBuffer.toString())
                }

                // Final flush so trailing tokens are never dropped by throttle
                onStreamDelta(
                    acc.contentBuilder.toString(),
                    acc.reasoningBuilder.toString(),
                    acc.hasToolCalls()
                )
                return acc.buildResult()
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun parseNonStreamingResponse(raw: String, providerName: String): LlmTurnResult {
        val respJson = JsonParser.parseString(raw).asJsonObject
        val choices = respJson.getAsJsonArray("choices")
        if (choices == null || choices.size() == 0) {
            error("$providerName 返回空响应")
        }
        val message = choices[0].asJsonObject.getAsJsonObject("message")
            ?: error("$providerName 响应缺少 message 字段")

        val content = message.get("content")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val reasoning = message.get("reasoning_content")?.takeIf { !it.isJsonNull }?.asString
            ?: message.get("reasoning")?.takeIf { !it.isJsonNull }?.asString
            ?: ""
        val toolCalls = message.getAsJsonArray("tool_calls") ?: JsonArray()
        return LlmTurnResult(content = content, reasoning = reasoning, toolCalls = toolCalls)
    }

    private fun mergeReasoning(prev: String, current: String): String {
        val p = prev.trim()
        val c = current.trim()
        return when {
            p.isEmpty() -> c
            c.isEmpty() -> p
            else -> "$p\n\n$c"
        }
    }

    private fun summarizeArgs(rawArgs: String): String {
        return runCatching {
            val obj = JsonParser.parseString(rawArgs).asJsonObject
            obj.entrySet().joinToString(" · ") { (k, v) ->
                val valueStr = if (v.isJsonPrimitive) v.asString else v.toString()
                "$k=${valueStr.take(40)}"
            }.take(110)
        }.getOrElse { rawArgs.take(80) }
    }

    private fun summarizeToolOutput(raw: String): String {
        return runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            val ok = obj.get("ok")?.asBoolean ?: true
            val blocked = obj.get("blocked")?.asBoolean ?: false
            if (blocked) {
                val reason = obj.get("blockReason")?.asString
                    ?: obj.get("error")?.asString
                    ?: "受限/反爬，触发换源"
                return "需换源：${reason.take(100)}"
            }
            if (!ok) return "失败：${obj.get("error")?.asString.orEmpty().take(120)}"
            val parts = mutableListOf<String>()
            obj.get("matchedRule")?.takeIf { !it.isJsonNull && it.asString.isNotBlank() }?.let { parts.add(it.asString) }
            obj.get("crawlableMirrorCount")?.takeIf { !it.isJsonNull }?.let { parts.add("可用镜像源 ${it.asInt} 个") }
            obj.get("count")?.takeIf { !it.isJsonNull }?.let { parts.add("命中 ${it.asInt} 条") }
            obj.get("chaptersCount")?.takeIf { !it.isJsonNull && it.asInt > 0 }?.let { parts.add("目录 ${it.asInt} 章") }
            obj.get("title")?.takeIf { !it.isJsonNull && it.asString.isNotBlank() }?.let { parts.add("《${it.asString.take(24)}》") }
            obj.get("platformTagBooksCount")?.takeIf { !it.isJsonNull && it.asInt > 0 }?.let { parts.add("真实标签书库 ${it.asInt} 本") }
            obj.get("mobileApiDecodedChapters")?.takeIf { !it.isJsonNull && it.asInt > 0 }?.let { parts.add("番茄原生协议 ${it.asInt} 章") }
            obj.get("fanqieDirectDecodedChapters")?.takeIf { !it.isJsonNull && it.asInt > 0 }?.let { parts.add("番茄网页解码 ${it.asInt} 章") }
            obj.get("mirrorSupplementedChapters")?.takeIf { !it.isJsonNull && it.asInt > 0 }?.let { parts.add("镜像补全 ${it.asInt} 章") }
            obj.get("chaptersCrawled")?.takeIf { !it.isJsonNull }?.let { parts.add("爬取 ${it.asInt} 章") }
            obj.get("totalChapters")?.takeIf { !it.isJsonNull }?.let { parts.add("共 ${it.asInt} 章") }
            obj.get("totalWordCount")?.takeIf { !it.isJsonNull }?.let { parts.add("${it.asLong} 字") }
            obj.get("savedTo")?.takeIf { !it.isJsonNull }?.let { parts.add(it.asString) }
            obj.get("matchedCount")?.takeIf { !it.isJsonNull }?.let { parts.add("服务器匹配 ${it.asInt} 本") }
            obj.get("matched")?.takeIf { !it.isJsonNull }?.let { parts.add("本地匹配 ${it.asInt} 本") }
            if (parts.isNotEmpty()) parts.joinToString(" · ") else "执行成功"
        }.getOrElse { "执行成功" }
    }

    companion object {
        private fun msgObj(
            role: String,
            content: String,
            reasoningContent: String? = null
        ): JsonObject = JsonObject().apply {
            addProperty("role", role)
            addProperty("content", content)
            if (reasoningContent != null) {
                addProperty("reasoning_content", reasoningContent)
            }
        }

        /**
         * Builds the initial OpenAI-compatible message list.
         * When DeepSeek V4.1 thinking mode is active alongside tools, every previous assistant
         * turn must carry `reasoning_content` back to avoid HTTP 400 errors.
         */
        internal fun buildInitialMessages(
            systemPrompt: String,
            historyMessages: List<AgentUiMessage>,
            userInput: String,
            includeReasoningContentOnHistory: Boolean
        ): JsonArray {
            val apiMessages = JsonArray()
            apiMessages.add(msgObj("system", systemPrompt))

            // Keep recent 16 conversation messages to stay lean on tokens & memory
            for (m in historyMessages.takeLast(16)) {
                if (m.role == "user") {
                    apiMessages.add(msgObj("user", m.content))
                } else if (m.role == "assistant" && m.content.isNotBlank() && !m.isError) {
                    apiMessages.add(
                        msgObj(
                            role = "assistant",
                            content = m.content,
                            reasoningContent = if (includeReasoningContentOnHistory) m.reasoning else null
                        )
                    )
                }
            }
            apiMessages.add(msgObj("user", userInput))
            return apiMessages
        }

        /**
         * Builds the `/chat/completions` JSON payload.
         * Enforces the locked latest model on DeepSeek official (`deepseek-flash` -> DeepSeek-V4.1-Flash-1214),
         * attaches `thinking` & `reasoning_effort`, and omits `temperature` when thinking mode is active.
         */
        internal fun buildChatCompletionRequestBody(
            cfg: DeepSeekAgentConfig,
            messages: JsonArray,
            toolDefs: JsonArray
        ): JsonObject {
            val provider = LlmProviderRegistry.findById(cfg.providerId)
            val modelId = LlmProviderRegistry.resolveEffectiveModel(provider.id, cfg.model)
            val supportsThinking = provider.supportsThinkingToggle
            val thinkingActive = supportsThinking && cfg.thinkingEnabled

            return JsonObject().apply {
                addProperty("model", modelId)
                add("messages", messages)
                add("tools", toolDefs)
                addProperty("tool_choice", "auto")
                addProperty("stream", cfg.streamEnabled)
                if (supportsThinking) {
                    add(
                        "thinking",
                        JsonObject().apply {
                            addProperty("type", if (cfg.thinkingEnabled) "enabled" else "disabled")
                        }
                    )
                    if (cfg.thinkingEnabled) {
                        addProperty(
                            "reasoning_effort",
                            LlmProviderRegistry.normalizeReasoningEffort(cfg.reasoningEffort)
                        )
                    }
                }
                if (!thinkingActive && !LlmProviderRegistry.isReasoningModel(modelId)) {
                    addProperty("temperature", cfg.temperature.coerceIn(0f, 1.5f))
                }
            }
        }
    }
}
