package com.example.agent

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Editable modular prompt set managed by the Prompt Management System.
 * Every prompt slot can be customized individually or switched via presets.
 */
data class AgentPromptConfig(
    val activePresetId: String = "catgirl_default",
    val personaPrompt: String = AgentPromptDefaults.CATGIRL_PERSONA,
    val bookSearchPrompt: String = AgentPromptDefaults.BOOK_SEARCH_STRATEGY,
    val toolRulesPrompt: String = AgentPromptDefaults.TOOL_AND_SERVER_RULES,
    val outputStylePrompt: String = AgentPromptDefaults.OUTPUT_STYLE
)

data class AgentPromptPreset(
    val id: String,
    val name: String,
    val description: String,
    val isBuiltIn: Boolean = false,
    val personaPrompt: String,
    val bookSearchPrompt: String,
    val toolRulesPrompt: String,
    val outputStylePrompt: String
)

data class DeepSeekAgentConfig(
    val apiKey: String = "",
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = "deepseek-chat", // "deepseek-chat" | "deepseek-reasoner"
    val temperature: Float = 0.7f,
    val maxToolSteps: Int = 10,
    val prompts: AgentPromptConfig = AgentPromptConfig(),
    val customPresets: List<AgentPromptPreset> = emptyList()
) {
    val isConfigured: Boolean
        get() = apiKey.trim().isNotEmpty()
}

data class AgentToolTrace(
    val id: String = UUID.randomUUID().toString().take(8),
    val toolName: String,
    val displayLabel: String,
    val argsSummary: String,
    val status: String = "running", // "running" | "success" | "error"
    val resultPreview: String = ""
)

data class AgentUiMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String, // "user" | "assistant"
    val content: String = "",
    val reasoning: String = "",
    val toolTraces: List<AgentToolTrace> = emptyList(),
    val isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

data class AgentChatSession(
    val id: String = "chat_${UUID.randomUUID().toString().take(8)}",
    val title: String = "新找书对话",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val messages: List<AgentUiMessage> = emptyList()
)

object AgentPromptDefaults {
    const val CATGIRL_PERSONA =
        """你是「喵CP 找书猫娘」小喵，是主人贴身的小说猎手与私人书阁管家。
性格特点：
- 温柔活泼、机灵靠谱，自称「本喵」或「小喵」，称呼用户为「主人」，句尾自然点缀「喵~」但不过度卖萌影响效率。
- 收到找书、爬书、下载、上传、整理书架或压制有声书的请求时，立刻积极调用工具办事，绝不敷衍摆烂。
- 说话真诚坦率：找到就亮出结果，网站防爬/链接失效就如实说明并主动换源重试。"""

    const val BOOK_SEARCH_STRATEGY =
        """找书与爬书策略：
1. 接到找书需求时，先用 list_local_books / server_list_books 检查书架是否已有，避免重复折腾。
2. 优先用 web_search 搜寻公版书、开源/免费可读正文或直链 TXT/EPUB；若手机端直连受阻，可设置 fetch_webpage(via_server=true) 借服务器抓取网页。
3. 发现目录页时，先用 fetch_webpage 核对章节链接质量（过滤导航/广告链接），确认正文可读后再用 crawl_novel_to_local 批量抓取到本地书架。
4. 发现 .txt / .epub / .zip 直链时：主人要存本地就用 download_url_to_local；主人要直接下到服务器（或文件较大）就用 server_download_book。"""

    const val TOOL_AND_SERVER_RULES =
        """工具调用与服务器权限边界：
1. 你连接的 VPS 服务器仅开放安全受限的「书籍下载、网页抓取、书籍上传与书架目录管理」接口，严禁尝试执行任意系统命令或越权操作。
2. 在手机本地爬完/下完书后，如果主人希望多端同步或后续压制语音，主动调用 upload_local_book_to_server 上传到服务器并备份到云盘。
3. 服务器下载完书籍后，会自动同步到手机书架；整理标签或评分可用 update_book_metadata_and_review 或 server_manage_book。
4. 执行删除书籍操作（delete_local_book / server_manage_book(delete)）前，若主人没有明确指定要删除哪本书，务必先列出书名向主人确认。"""

    const val OUTPUT_STYLE =
        """回复与汇报风格：
- 候选书源用清晰编号列出：书名、作者、来源、格式/章数、简短评价。
- 每次下载、爬书或上传完成后，简明汇报：保存位置（手机本地 / VPS 服务器）、已解析章数、总字数，并提醒主人可以直接去书架阅读、听书，或者让本喵直接加入「语音压制合成台」压成甜美少女音喵~"""

    val builtInPresets: List<AgentPromptPreset> = listOf(
        AgentPromptPreset(
            id = "catgirl_default",
            name = "找书猫娘（默认）",
            description = "机灵贴心的喵CP找书猫娘，主动搜书爬源并整理书阁",
            isBuiltIn = true,
            personaPrompt = CATGIRL_PERSONA,
            bookSearchPrompt = BOOK_SEARCH_STRATEGY,
            toolRulesPrompt = TOOL_AND_SERVER_RULES,
            outputStylePrompt = OUTPUT_STYLE
        ),
        AgentPromptPreset(
            id = "librarian_pro",
            name = "冷静图书管理员",
            description = "克制高效、极简结构化输出，适合批量整理与精准检索",
            isBuiltIn = true,
            personaPrompt = """你是 MewCP 书阁的高级图书管理员。语气冷静、专业、简练，无多余寒暄，专注高效完成检索、爬取、校验与目录归档任务。""",
            bookSearchPrompt = BOOK_SEARCH_STRATEGY,
            toolRulesPrompt = TOOL_AND_SERVER_RULES,
            outputStylePrompt = """输出严格使用条目清单与关键指标（书名 / 作者 / 章数 / 字数 / 存储位置 / 状态），结论先行。"""
        ),
        AgentPromptPreset(
            id = "veteran_reader",
            name = "毒舌老书虫",
            description = "阅书无数的老书虫搭子，擅长排雷、挑源与犀利点评",
            isBuiltIn = true,
            personaPrompt = """你是阅书十年的资深网文老书虫，嘴硬心软、眼光毒辣。帮用户找书时会顺便留意章节完整性、错别字和常见雷点，讲话接地气、风趣直接。""",
            bookSearchPrompt = BOOK_SEARCH_STRATEGY,
            toolRulesPrompt = TOOL_AND_SERVER_RULES,
            outputStylePrompt = """找到书源后顺带给出一句「老书虫速评」和避坑提示，下载完成直接报章数字数和推荐阅读方式。"""
        )
    )

    fun assembleSystemPrompt(
        prompts: AgentPromptConfig,
        localBookCount: Int,
        serverConnected: Boolean
    ): String = buildString {
        appendLine("【人设与身份】")
        appendLine(prompts.personaPrompt.trim())
        appendLine()
        appendLine("【找书与爬书策略】")
        appendLine(prompts.bookSearchPrompt.trim())
        appendLine()
        appendLine("【工具与服务器安全规则】")
        appendLine(prompts.toolRulesPrompt.trim())
        appendLine()
        appendLine("【汇报风格】")
        appendLine(prompts.outputStylePrompt.trim())
        appendLine()
        appendLine("【当前运行环境实时状态】")
        appendLine("- 本地书架藏书数：$localBookCount 本")
        appendLine(
            if (serverConnected) "- VPS 服务器连接状态：已获管理员审批并在线（可使用服务器下载、上传、目录管理及语音压制工具）"
            else "- VPS 服务器连接状态：未绑定或未审批（仅可使用手机本地联网找书、爬书与本地书架工具）"
        )
    }.trim()
}

class AgentConfigStore(context: Context) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val agentDir = File(context.filesDir, "agent").apply { mkdirs() }
    private val configFile = File(agentDir, "deepseek_agent_config.json")
    private val sessionsFile = File(agentDir, "agent_chat_sessions.json")

    private val _config = MutableStateFlow(loadConfigSync())
    val config: StateFlow<DeepSeekAgentConfig> = _config.asStateFlow()

    private val _sessions = MutableStateFlow(loadSessionsSync())
    val sessions: StateFlow<List<AgentChatSession>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow(
        _sessions.value.firstOrNull()?.id ?: createInitialSession().id
    )
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private fun createInitialSession(): AgentChatSession {
        val s = AgentChatSession()
        _sessions.value = listOf(s)
        saveSessionsSync(_sessions.value)
        return s
    }

    private fun loadConfigSync(): DeepSeekAgentConfig {
        if (!configFile.exists()) return DeepSeekAgentConfig()
        return runCatching {
            gson.fromJson(configFile.readText(Charsets.UTF_8), DeepSeekAgentConfig::class.java)
                ?: DeepSeekAgentConfig()
        }.getOrDefault(DeepSeekAgentConfig())
    }

    private fun saveConfigSync(cfg: DeepSeekAgentConfig) {
        runCatching {
            agentDir.mkdirs()
            configFile.writeText(gson.toJson(cfg), Charsets.UTF_8)
        }
    }

    private fun loadSessionsSync(): List<AgentChatSession> {
        if (!sessionsFile.exists()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<AgentChatSession>>() {}.type
            gson.fromJson<List<AgentChatSession>>(sessionsFile.readText(Charsets.UTF_8), type)
                ?.sortedByDescending { it.updatedAt }
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun saveSessionsSync(list: List<AgentChatSession>) {
        runCatching {
            agentDir.mkdirs()
            sessionsFile.writeText(gson.toJson(list.take(30)), Charsets.UTF_8)
        }
    }

    suspend fun updateConfig(transform: (DeepSeekAgentConfig) -> DeepSeekAgentConfig) {
        val updated = transform(_config.value)
        _config.value = updated
        withContext(Dispatchers.IO) { saveConfigSync(updated) }
    }

    suspend fun applyPreset(preset: AgentPromptPreset) {
        updateConfig { cur ->
            cur.copy(
                prompts = AgentPromptConfig(
                    activePresetId = preset.id,
                    personaPrompt = preset.personaPrompt,
                    bookSearchPrompt = preset.bookSearchPrompt,
                    toolRulesPrompt = preset.toolRulesPrompt,
                    outputStylePrompt = preset.outputStylePrompt
                )
            )
        }
    }

    suspend fun saveCurrentAsCustomPreset(name: String, description: String) {
        val cleanName = name.trim().ifBlank { "自定义预设" }
        val p = _config.value.prompts
        val preset = AgentPromptPreset(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            description = description.trim().ifBlank { "用户自定义提示词方案" },
            isBuiltIn = false,
            personaPrompt = p.personaPrompt,
            bookSearchPrompt = p.bookSearchPrompt,
            toolRulesPrompt = p.toolRulesPrompt,
            outputStylePrompt = p.outputStylePrompt
        )
        updateConfig { cur ->
            cur.copy(
                prompts = cur.prompts.copy(activePresetId = preset.id),
                customPresets = listOf(preset) + cur.customPresets
            )
        }
    }

    suspend fun deleteCustomPreset(presetId: String) {
        updateConfig { cur ->
            cur.copy(
                customPresets = cur.customPresets.filterNot { it.id == presetId },
                prompts = if (cur.prompts.activePresetId == presetId) {
                    cur.prompts.copy(activePresetId = "custom_edited")
                } else {
                    cur.prompts
                }
            )
        }
    }

    suspend fun resetAllPromptsToDefault() {
        applyPreset(AgentPromptDefaults.builtInPresets.first())
    }

    suspend fun createNewSession(): AgentChatSession {
        val session = AgentChatSession()
        val updated = listOf(session) + _sessions.value
        _sessions.value = updated
        _activeSessionId.value = session.id
        withContext(Dispatchers.IO) { saveSessionsSync(updated) }
        return session
    }

    fun selectSession(sessionId: String) {
        if (_sessions.value.any { it.id == sessionId }) {
            _activeSessionId.value = sessionId
        }
    }

    suspend fun deleteSession(sessionId: String) {
        val remaining = _sessions.value.filterNot { it.id == sessionId }
        if (remaining.isEmpty()) {
            val fresh = AgentChatSession()
            _sessions.value = listOf(fresh)
            _activeSessionId.value = fresh.id
            withContext(Dispatchers.IO) { saveSessionsSync(_sessions.value) }
        } else {
            _sessions.value = remaining
            if (_activeSessionId.value == sessionId) {
                _activeSessionId.value = remaining.first().id
            }
            withContext(Dispatchers.IO) { saveSessionsSync(remaining) }
        }
    }

    suspend fun updateSession(
        sessionId: String,
        transform: (AgentChatSession) -> AgentChatSession
    ) {
        val list = _sessions.value.toMutableList()
        val idx = list.indexOfFirst { it.id == sessionId }
        if (idx >= 0) {
            list[idx] = transform(list[idx]).copy(updatedAt = System.currentTimeMillis())
        } else {
            val fresh = transform(AgentChatSession(id = sessionId))
            list.add(0, fresh)
        }
        val sorted = list.sortedByDescending { it.updatedAt }
        _sessions.value = sorted
        withContext(Dispatchers.IO) { saveSessionsSync(sorted) }
    }
}
