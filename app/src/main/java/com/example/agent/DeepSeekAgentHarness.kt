package com.example.agent

import com.example.data.repository.BookRepository
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class AgentStepSnapshot(
    val assistantText: String = "",
    val reasoningText: String = "",
    val toolTraces: List<AgentToolTrace> = emptyList(),
    val statusLine: String = ""
)

/**
 * Built-in DeepSeek Agent Harness executing a real multi-turn OpenAI Function-Calling loop.
 *
 * - Dynamically injects modular custom system prompts from [AgentConfigStore].
 * - Injects all book-hunting & restricted VPS book tools from [BookAgentTools].
 * - Supports both `deepseek-chat` (V3) and `deepseek-reasoner` (R1, preserving `reasoning_content`).
 */
class DeepSeekAgentHarness(
    private val configStore: AgentConfigStore,
    private val tools: BookAgentTools,
    private val repository: BookRepository
) {
    private val gson: Gson = repository.mcpClient.gson
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val apiClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun runTurn(
        historyMessages: List<AgentUiMessage>,
        userInput: String,
        onProgress: (AgentStepSnapshot) -> Unit
    ): AgentStepSnapshot = withContext(Dispatchers.IO) {
        val cfg = configStore.config.value
        val apiKey = cfg.apiKey.trim()
        require(apiKey.isNotEmpty()) { "请先点击右上角设置图标填入你的 DeepSeek API Key 喵~" }

        val prefs = repository.preferences.preferencesFlow.first()
        val localCount = repository.database.bookDao().getAllBooksOnce().size
        val systemPrompt = AgentPromptDefaults.assembleSystemPrompt(
            prompts = cfg.prompts,
            localBookCount = localCount,
            serverConnected = prefs.isCloudApproved
        )

        val apiMessages = JsonArray()
        apiMessages.add(msgObj("system", systemPrompt))

        // Keep recent 16 conversation messages to stay lean on tokens & memory
        for (m in historyMessages.takeLast(16)) {
            if (m.role == "user" || (m.role == "assistant" && m.content.isNotBlank() && !m.isError)) {
                apiMessages.add(msgObj(m.role, m.content))
            }
        }
        apiMessages.add(msgObj("user", userInput))

        val toolDefs = tools.buildToolDefinitionsJson()
        val traces = mutableListOf<AgentToolTrace>()
        val reasoningAcc = StringBuilder()
        var finalAnswer = ""
        val maxSteps = cfg.maxToolSteps.coerceIn(1, 15)

        for (step in 1..maxSteps) {
            coroutineContext.ensureActive()
            onProgress(
                AgentStepSnapshot(
                    assistantText = finalAnswer,
                    reasoningText = reasoningAcc.toString().trim(),
                    toolTraces = traces.toList(),
                    statusLine = if (step == 1) "小喵思考中..." else "第 $step 轮工具分析中..."
                )
            )

            val respJson = callDeepSeek(
                cfg = cfg,
                apiKey = apiKey,
                messages = apiMessages,
                toolDefs = toolDefs
            )

            val choices = respJson.getAsJsonArray("choices")
            if (choices == null || choices.size() == 0) {
                error("DeepSeek 返回空响应")
            }
            val message = choices[0].asJsonObject.getAsJsonObject("message")
                ?: error("DeepSeek 响应缺少 message 字段")

            val content = message.get("content")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val reasoning = message.get("reasoning_content")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            if (reasoning.isNotBlank()) {
                if (reasoningAcc.isNotEmpty()) reasoningAcc.append("\n\n")
                reasoningAcc.append(reasoning.trim())
            }

            val toolCalls = message.getAsJsonArray("tool_calls")
            if (toolCalls == null || toolCalls.size() == 0) {
                finalAnswer = content.ifBlank { "任务已处理完毕喵~" }
                return@withContext AgentStepSnapshot(
                    assistantText = finalAnswer,
                    reasoningText = reasoningAcc.toString().trim(),
                    toolTraces = traces.toList(),
                    statusLine = ""
                )
            }

            // Append assistant message with tool_calls (preserving reasoning_content for deepseek-reasoner)
            val assistantMsg = JsonObject().apply {
                addProperty("role", "assistant")
                addProperty("content", content)
                if (reasoning.isNotBlank()) addProperty("reasoning_content", reasoning)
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
                        reasoningText = reasoningAcc.toString().trim(),
                        toolTraces = traces.toList(),
                        statusLine = "正在执行：${trace.displayLabel}..."
                    )
                )

                val toolResultStr = try {
                    val res = tools.executeTool(fnName, fnArgs) { subStatus ->
                        traces[traceIdx] = traces[traceIdx].copy(resultPreview = subStatus)
                        onProgress(
                            AgentStepSnapshot(
                                assistantText = content,
                                reasoningText = reasoningAcc.toString().trim(),
                                toolTraces = traces.toList(),
                                statusLine = subStatus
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

                // Append bounded tool result back into message history
                val toolMsg = JsonObject().apply {
                    addProperty("role", "tool")
                    addProperty("tool_call_id", callId)
                    addProperty("content", toolResultStr.take(12_000))
                }
                apiMessages.add(toolMsg)

                onProgress(
                    AgentStepSnapshot(
                        assistantText = content,
                        reasoningText = reasoningAcc.toString().trim(),
                        toolTraces = traces.toList(),
                        statusLine = "已完成：${trace.displayLabel}"
                    )
                )
            }
        }

        AgentStepSnapshot(
            assistantText = finalAnswer.ifBlank { "本轮已达到最大工具调用步数（$maxSteps 步），以上是当前抓取/操作结果喵~ 如果需要继续，可以让我接着处理！" },
            reasoningText = reasoningAcc.toString().trim(),
            toolTraces = traces.toList(),
            statusLine = ""
        )
    }

    private fun callDeepSeek(
        cfg: DeepSeekAgentConfig,
        apiKey: String,
        messages: JsonArray,
        toolDefs: JsonArray
    ): JsonObject {
        val base = cfg.baseUrl.trim().trimEnd('/').ifBlank { "https://api.deepseek.com" }
        val endpoint = if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"

        val body = JsonObject().apply {
            addProperty("model", cfg.model.ifBlank { "deepseek-chat" })
            add("messages", messages)
            add("tools", toolDefs)
            addProperty("tool_choice", "auto")
            if (cfg.model != "deepseek-reasoner") {
                addProperty("temperature", cfg.temperature.coerceIn(0f, 1.5f))
            }
        }

        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(gson.toJson(body).toRequestBody(jsonMediaType))
            .build()

        apiClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JsonParser.parseString(raw).asJsonObject
                        .getAsJsonObject("error")?.get("message")?.asString
                }.getOrNull() ?: raw.take(220)
                error("DeepSeek API 错误 (HTTP ${resp.code}): $errMsg")
            }
            return JsonParser.parseString(raw).asJsonObject
        }
    }

    private fun msgObj(role: String, content: String): JsonObject = JsonObject().apply {
        addProperty("role", role)
        addProperty("content", content)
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
            if (!ok) return "失败：${obj.get("error")?.asString.orEmpty().take(120)}"
            val parts = mutableListOf<String>()
            obj.get("count")?.takeIf { !it.isJsonNull }?.let { parts.add("命中 ${it.asInt} 条") }
            obj.get("title")?.takeIf { !it.isJsonNull && it.asString.isNotBlank() }?.let { parts.add("《${it.asString.take(24)}》") }
            obj.get("chaptersCrawled")?.takeIf { !it.isJsonNull }?.let { parts.add("爬取 ${it.asInt} 章") }
            obj.get("totalChapters")?.takeIf { !it.isJsonNull }?.let { parts.add("共 ${it.asInt} 章") }
            obj.get("totalWordCount")?.takeIf { !it.isJsonNull }?.let { parts.add("${it.asLong} 字") }
            obj.get("savedTo")?.takeIf { !it.isJsonNull }?.let { parts.add(it.asString) }
            obj.get("matchedCount")?.takeIf { !it.isJsonNull }?.let { parts.add("服务器匹配 ${it.asInt} 本") }
            obj.get("matched")?.takeIf { !it.isJsonNull }?.let { parts.add("本地匹配 ${it.asInt} 本") }
            if (parts.isNotEmpty()) parts.joinToString(" · ") else "执行成功"
        }.getOrElse { "执行成功" }
    }
}
