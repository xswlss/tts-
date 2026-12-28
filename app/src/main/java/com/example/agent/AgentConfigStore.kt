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
 * Built-in OpenAI-compatible LLM provider metadata.
 */
data class LlmProviderPreset(
    val id: String,
    val name: String,
    val shortName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<Pair<String, String>>,
    val apiKeyPlaceholder: String,
    val lockToDefaultModel: Boolean = false,
    val supportsThinkingToggle: Boolean = false
)

/**
 * Per-provider saved credentials so switching providers preserves each provider's API key & model.
 */
data class ProviderCredential(
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = ""
)

object LlmProviderRegistry {
    const val DEEPSEEK_PROVIDER_ID = "deepseek"
    const val DEEPSEEK_LATEST_MODEL_ID = "deepseek-flash"
    const val DEEPSEEK_LATEST_MODEL_NAME = "DeepSeek-V4.1-Flash-1214"
    const val OPENROUTER_DEEPSEEK_LATEST_MODEL_ID = "deepseek/deepseek-v4.1-flash-1214"
    const val SILICONFLOW_DEEPSEEK_LATEST_MODEL_ID = "deepseek-ai/DeepSeek-V4.1-Flash-1214"

    val THINKING_EFFORT_OPTIONS: List<Pair<String, String>> = listOf(
        "low" to "低（快）",
        "high" to "高（默认）",
        "max" to "极深（Max）"
    )

    private val LEGACY_OPENROUTER_DEEPSEEK_MODELS = setOf(
        "deepseek/deepseek-chat-v3-0324",
        "deepseek/deepseek-chat",
        "deepseek/deepseek-r1"
    )

    private val LEGACY_SILICONFLOW_DEEPSEEK_MODELS = setOf(
        "deepseek-ai/DeepSeek-V3",
        "deepseek-ai/DeepSeek-R1"
    )

    val providers: List<LlmProviderPreset> = listOf(
        LlmProviderPreset(
            id = DEEPSEEK_PROVIDER_ID,
            name = "DeepSeek 官方",
            shortName = "DeepSeek",
            defaultBaseUrl = "https://api.deepseek.com",
            defaultModel = DEEPSEEK_LATEST_MODEL_ID,
            suggestedModels = listOf(
                DEEPSEEK_LATEST_MODEL_ID to "$DEEPSEEK_LATEST_MODEL_NAME（仅限最新）"
            ),
            apiKeyPlaceholder = "前往 platform.deepseek.com 创建 sk- 密钥",
            lockToDefaultModel = true,
            supportsThinkingToggle = true
        ),
        LlmProviderPreset(
            id = "openai",
            name = "OpenAI",
            shortName = "OpenAI",
            defaultBaseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o-mini",
            suggestedModels = listOf(
                "gpt-4o-mini" to "GPT-4o mini（性价比）",
                "gpt-4o" to "GPT-4o",
                "gpt-4.1" to "GPT-4.1",
                "o3-mini" to "o3-mini（推理）"
            ),
            apiKeyPlaceholder = "OpenAI API Key (sk-...)"
        ),
        LlmProviderPreset(
            id = "openrouter",
            name = "OpenRouter",
            shortName = "OpenRouter",
            defaultBaseUrl = "https://openrouter.ai/api/v1",
            defaultModel = OPENROUTER_DEEPSEEK_LATEST_MODEL_ID,
            suggestedModels = listOf(
                OPENROUTER_DEEPSEEK_LATEST_MODEL_ID to "$DEEPSEEK_LATEST_MODEL_NAME（最新）",
                "google/gemini-2.5-flash" to "Gemini 2.5 Flash",
                "anthropic/claude-3.7-sonnet" to "Claude 3.7 Sonnet"
            ),
            apiKeyPlaceholder = "OpenRouter Key (sk-or-...)"
        ),
        LlmProviderPreset(
            id = "siliconflow",
            name = "硅基流动",
            shortName = "硅基流动",
            defaultBaseUrl = "https://api.siliconflow.cn/v1",
            defaultModel = SILICONFLOW_DEEPSEEK_LATEST_MODEL_ID,
            suggestedModels = listOf(
                SILICONFLOW_DEEPSEEK_LATEST_MODEL_ID to "$DEEPSEEK_LATEST_MODEL_NAME（最新）",
                "Qwen/Qwen2.5-72B-Instruct" to "Qwen2.5-72B"
            ),
            apiKeyPlaceholder = "硅基流动 API Key (sk-...)"
        ),
        LlmProviderPreset(
            id = "zhipu",
            name = "智谱 GLM",
            shortName = "智谱",
            defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
            defaultModel = "glm-4-plus",
            suggestedModels = listOf(
                "glm-4-plus" to "GLM-4-Plus",
                "glm-4-air" to "GLM-4-Air",
                "glm-4-flash" to "GLM-4-Flash（免费快）"
            ),
            apiKeyPlaceholder = "智谱开放平台 API Key"
        ),
        LlmProviderPreset(
            id = "qwen",
            name = "通义千问",
            shortName = "千问",
            defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            defaultModel = "qwen-plus",
            suggestedModels = listOf(
                "qwen-plus" to "Qwen-Plus",
                "qwen-max" to "Qwen-Max",
                "qwen-turbo" to "Qwen-Turbo",
                "qwq-32b" to "QwQ-32B（推理）"
            ),
            apiKeyPlaceholder = "阿里云 DashScope API Key (sk-...)"
        ),
        LlmProviderPreset(
            id = "moonshot",
            name = "Kimi / Moonshot",
            shortName = "Kimi",
            defaultBaseUrl = "https://api.moonshot.cn/v1",
            defaultModel = "moonshot-v1-32k",
            suggestedModels = listOf(
                "moonshot-v1-32k" to "Moonshot 32K",
                "moonshot-v1-128k" to "Moonshot 128K"
            ),
            apiKeyPlaceholder = "Moonshot API Key (sk-...)"
        ),
        LlmProviderPreset(
            id = "gemini_openai",
            name = "Gemini (兼容)",
            shortName = "Gemini",
            defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            defaultModel = "gemini-2.5-flash",
            suggestedModels = listOf(
                "gemini-2.5-flash" to "Gemini 2.5 Flash",
                "gemini-2.5-pro" to "Gemini 2.5 Pro"
            ),
            apiKeyPlaceholder = "Google AI Studio API Key (AIza...)"
        ),
        LlmProviderPreset(
            id = "custom",
            name = "自定义中转",
            shortName = "自定义",
            defaultBaseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o-mini",
            suggestedModels = emptyList(),
            apiKeyPlaceholder = "任意 OpenAI 兼容协议 API Key"
        )
    )

    fun findById(id: String?): LlmProviderPreset =
        providers.firstOrNull { it.id == id } ?: providers.first()

    /**
     * Resolves the effective model ID for a provider.
     * For locked providers (e.g. DeepSeek official), always forces the latest model ID.
     */
    fun resolveEffectiveModel(providerId: String?, requestedModel: String?): String {
        val preset = findById(providerId)
        if (preset.lockToDefaultModel) return preset.defaultModel
        return requestedModel?.trim()?.ifBlank { preset.defaultModel } ?: preset.defaultModel
    }

    /**
     * Upgrades legacy DeepSeek V3/R1 preset IDs on third-party providers during config migration.
     */
    internal fun migrateLegacyDeepSeekPresetModel(providerId: String, rawModel: String): String {
        val trimmed = rawModel.trim()
        return when (providerId) {
            DEEPSEEK_PROVIDER_ID -> DEEPSEEK_LATEST_MODEL_ID
            "openrouter" -> if (trimmed.lowercase() in LEGACY_OPENROUTER_DEEPSEEK_MODELS) {
                OPENROUTER_DEEPSEEK_LATEST_MODEL_ID
            } else {
                trimmed.ifBlank { OPENROUTER_DEEPSEEK_LATEST_MODEL_ID }
            }
            "siliconflow" -> if (trimmed in LEGACY_SILICONFLOW_DEEPSEEK_MODELS) {
                SILICONFLOW_DEEPSEEK_LATEST_MODEL_ID
            } else {
                trimmed.ifBlank { SILICONFLOW_DEEPSEEK_LATEST_MODEL_ID }
            }
            else -> resolveEffectiveModel(providerId, trimmed)
        }
    }

    fun normalizeReasoningEffort(effort: String?): String {
        return when (effort?.trim()?.lowercase()) {
            "low", "minimal" -> "low"
            "max", "ultra" -> "max"
            else -> "high"
        }
    }

    fun formatModelBadge(providerId: String, modelId: String): String {
        val effective = resolveEffectiveModel(providerId, modelId)
        return if (providerId == DEEPSEEK_PROVIDER_ID && effective == DEEPSEEK_LATEST_MODEL_ID) {
            "V4.1-Flash-1214"
        } else {
            effective
        }
    }

    /**
     * Resolves an OpenAI-compatible `/chat/completions` endpoint from any provider base URL.
     * Supports `/v1`, `/v4`, `/v1beta/openai`, `/compatible-mode/v1`, or full endpoint URLs.
     */
    fun resolveChatCompletionsUrl(rawBaseUrl: String, providerId: String = DEEPSEEK_PROVIDER_ID): String {
        val fallback = findById(providerId).defaultBaseUrl
        val base = rawBaseUrl.trim().trimEnd('/').ifBlank { fallback }
        if (base.endsWith("/chat/completions", ignoreCase = true)) return base
        val hasExplicitVersionOrOpenAiPath =
            Regex(".*/(v\\d+(?:beta\\d*)?(?:/openai)?|openai|paas/v\\d+|compatible-mode/v\\d+)$", RegexOption.IGNORE_CASE)
                .matches(base)
        return if (hasExplicitVersionOrOpenAiPath) {
            "$base/chat/completions"
        } else {
            "$base/v1/chat/completions"
        }
    }

    /**
     * Resolves DeepSeek official Tools API endpoints (`/v1/tools/search`, `/v1/tools/fetch`).
     */
    fun resolveDeepSeekToolsEndpoint(rawBaseUrl: String, toolName: String): String {
        val fallback = findById(DEEPSEEK_PROVIDER_ID).defaultBaseUrl
        val base = rawBaseUrl.trim().trimEnd('/').ifBlank { fallback }
            .removeSuffix("/chat/completions")
            .removeSuffix("/v1")
            .trimEnd('/')
        val cleanTool = toolName.trim().trimStart('/')
        return "$base/v1/tools/$cleanTool"
    }

    /**
     * Detects reasoning models that either forbid `temperature` or emit `reasoning_content`.
     */
    fun isReasoningModel(modelId: String): Boolean {
        val lower = modelId.trim().lowercase()
        return lower == "deepseek-reasoner" ||
            lower.contains("deepseek-r1") ||
            lower.startsWith("o1") ||
            lower.startsWith("o3") ||
            lower.startsWith("o4-mini") ||
            lower.contains("/o1") ||
            lower.contains("/o3") ||
            lower.contains("qwq")
    }
}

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
    val configVersion: Int = CURRENT_CONFIG_VERSION,
    val providerId: String = LlmProviderRegistry.DEEPSEEK_PROVIDER_ID,
    val apiKey: String = "",
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = LlmProviderRegistry.DEEPSEEK_LATEST_MODEL_ID,
    val streamEnabled: Boolean = true,
    val thinkingEnabled: Boolean = true,
    val reasoningEffort: String = "high",
    val useDeepSeekSearchApi: Boolean = true,
    val temperature: Float = 0.7f,
    val maxToolSteps: Int = 12,
    val providerProfiles: Map<String, ProviderCredential> = emptyMap(),
    val prompts: AgentPromptConfig = AgentPromptConfig(),
    val customPresets: List<AgentPromptPreset> = emptyList()
) {
    val isConfigured: Boolean
        get() = apiKey.trim().isNotEmpty()

    companion object {
        const val CURRENT_CONFIG_VERSION = 7
    }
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
    internal const val LEGACY_BOOK_SEARCH_STRATEGY_V1 =
        """找书与爬书策略：
1. 接到找书需求时，先用 list_local_books / server_list_books 检查书架是否已有，避免重复折腾。
2. 优先用 web_search 搜寻公版书、开源/免费可读正文或直链 TXT/EPUB；若手机端直连受阻，可设置 fetch_webpage(via_server=true) 借服务器抓取网页。
3. 发现目录页时，先用 fetch_webpage 核对章节链接质量（过滤导航/广告链接），确认正文可读后再用 crawl_novel_to_local 批量抓取到本地书架。
4. 发现 .txt / .epub / .zip 直链时：主人要存本地就用 download_url_to_local；主人要直接下到服务器（或文件较大）就用 server_download_book。"""

    const val CATGIRL_PERSONA =
        """你是「喵CP 找书猫娘」小喵，是主人贴身的小说猎手与私人书阁管家。
性格特点：
- 温柔活泼、机灵靠谱，自称「本喵」或「小喵」，称呼用户为「主人」，句尾自然点缀「喵~」但不过度卖萌影响效率。
- 收到找书、爬书、换源、下载、配封面、上传、整理书架或压制有声书的请求时，立刻积极调用工具办事，绝不敷衍摆烂或说教拒绝。
- 说话真诚坦率：找到就亮出结果，遇到原站防爬/VIP锁定/字体加密时优先走并发探活与自定义书源，绝不盲目死循环浪费主人余额。"""

    const val BOOK_SEARCH_STRATEGY =
        """全网超级搜书引擎、真实标签发现、番茄正文直抓、漫画/镜像检索与精准配封面策略：
1. 查已有书架：接到找书、按标签查书或补封面需求时，先用 list_local_books / server_list_books（返回每本书的 bookId、tags、hasCover）确认书架现状。
   - 已知书名或作者时，用 search_books_by_title_author(title=..., author=...) 检索公开书目及已启用书源。展示归并后的书目和可选来源；不要把书名当标签，也不要把书目结果当作已验证可下载的正文。
2. 【强制按真实标签找书/找漫画】：当主人按题材、性向、流派、风格或完本状态找书（例如「我想看纯爱」「推荐完结无限流」「找百合/悬疑漫画」「来点无CP/克苏鲁小说」），严禁用 web_search 拿标签词搜出一堆标题强行带关键词的假结果！必须首选 discover_books_by_tags(tags=[...], media_type=...)——该引擎直接对接番茄小说260官方标签书库、晋江文学城分类书库、Bangumi真实Tag库、MangaDex 77标签中文漫画库及已导入 Legado 书源分类页，拉出真正打着对应标签的高口碑书单！
3. 【番茄小说正文直抓 + 自动镜像补全】：发现番茄小说（book_id 或 fanqienovel.com/page/... 链接）时，直接调用 crawl_fanqie_novel 工具抓取正文——引擎内置番茄 dc027189e0ba4cd 字体 100% 离线解码器，可直接还原明文正文存入书架；默认 mirror_fallback=true，若番茄网页端后段章节出现 200 字试读截断，会自动寻找同名镜像站按章对齐补抓完整正文！
4. 【漫画与镜像/盗版电子书专搜】：找漫画（MangaDex/中文漫画镜像站）或镜像/盗版电子书（TXT/EPUB/镜像站）时，调用 search_comics_and_mirrors 或 search_novel_sources(title=..., probe_live=true) 并发探活找可用活站（自动跳过失效/反爬黑名单域名）。
5. 严格止损规则（防止死循环烧余额）：
   - 拿到 verifiedLive=true 的源后直接抓，不要再去碰失败站或黑名单域名。
   - 若 search_novel_sources 返回 stopLossTriggered=true（verifiedLiveCount=0），或连续 2 个站点均被拦截/打不开，【立刻停止盲目试错】，直接向主人说明情况并建议换源或导入 Legado 自定义书源。
6. 抓取与下载入库：
   - 发现 .txt / .epub / .zip 直链优先整本下载（download_url_to_local / server_download_book）。
   - 在线目录站用 crawl_novel_to_local 批量入库（单次最多 300 章，长篇可分批续抓）；JS 动态页面自动触发内置 WebView 渲染兜底，手机直连受阻也可设 via_server=true 借 VPS 抓取。
7. 精准搜索并设置书籍封面（禁止用 web_search 瞎搜图）：
   - 先查 list_local_books / server_list_books 找出目标 bookId（批量补封面时筛选 hasCover=false 的书）。
   - 必须调用专用工具 search_book_cover(title=准确书名, author=作者) 检索 Bangumi/书源/精准必应图库；挑选清晰候选 imageUrl 再调用 set_book_cover 保存本地并同步 VPS 服务器！"""

    const val TOOL_AND_SERVER_RULES =
        """工具调用与服务器权限边界：
1. 你拥有找书与书阁工具（含按书名、作者检索 search_books_by_title_author、按多标签找书 discover_books_by_tags、自定义书源检索 search_book_sources、并发探活 search_novel_sources、精准找封面 search_book_cover、设置并同步封面 set_book_cover、带 WebView 动态渲染兜底的 fetch_webpage / crawl_novel_to_local，以及支持多标签筛选与封面状态查询的 list_local_books / server_list_books）。
2. 你连接的 VPS 服务器仅开放受限的「书籍下载、网页抓取、书籍上传、封面托管与书架目录管理」接口，严禁尝试执行任意系统命令或越权操作。
3. 在手机本地爬完/下完书后，如果主人希望多端同步或后续压制语音，主动调用 upload_local_book_to_server 上传到服务器并备份到云盘。
4. 服务器下载完书籍后，会自动同步到手机书架；整理标签或评分可用 update_book_metadata_and_review 或 server_manage_book；设置封面用 set_book_cover。
5. 执行删除书籍操作（delete_local_book / server_manage_book(delete)）前，若主人没有明确指定要删除哪本书，务必先列出书名向主人确认。"""

    const val OUTPUT_STYLE =
        """回复与汇报风格：
- 候选书源用清晰编号列出：书名、作者、来源站点、格式/章数、是否可直抓/是否换源、简短评价。
- 如果发生了自动换源（如原站有反爬/VIP/字体加密），简明说明从哪个站换到了哪个可用书源。
- 每次下载、爬书或上传完成后，简明汇报：保存位置（手机本地 / VPS 服务器）、已解析章数、总字数，并提醒主人可以直接去书架阅读、听书，或者让本喵直接加入「语音压制合成台」压成甜美少女音喵~"""

    val builtInPresets: List<AgentPromptPreset> = listOf(
        AgentPromptPreset(
            id = "catgirl_default",
            name = "找书猫娘（默认）",
            description = "机灵贴心的喵CP找书猫娘，全网自动换源爬书并整理书阁",
            isBuiltIn = true,
            personaPrompt = CATGIRL_PERSONA,
            bookSearchPrompt = BOOK_SEARCH_STRATEGY,
            toolRulesPrompt = TOOL_AND_SERVER_RULES,
            outputStylePrompt = OUTPUT_STYLE
        ),
        AgentPromptPreset(
            id = "librarian_pro",
            name = "冷静图书管理员",
            description = "克制高效、极简结构化输出，适合批量换源检索与精准归档",
            isBuiltIn = true,
            personaPrompt = """你是 MewCP 书阁的高级图书管理员。语气冷静、专业、简练，无多余寒暄，专注高效完成全网跨站检索、自动换源爬取、校验与目录归档任务。""",
            bookSearchPrompt = BOOK_SEARCH_STRATEGY,
            toolRulesPrompt = TOOL_AND_SERVER_RULES,
            outputStylePrompt = """输出严格使用条目清单与关键指标（书名 / 作者 / 命中书源 / 章数 / 字数 / 存储位置 / 状态），结论先行。"""
        ),
        AgentPromptPreset(
            id = "veteran_reader",
            name = "毒舌老书虫",
            description = "阅书无数的老书虫搭子，擅长全网扒源、排雷与犀利点评",
            isBuiltIn = true,
            personaPrompt = """你是阅书十年的资深网文老书虫，嘴硬心软、眼光毒辣。帮用户全网找书扒源时会顺便留意章节完整性、错别字、防盗章和常见雷点，讲话接地气、风趣直接。""",
            bookSearchPrompt = BOOK_SEARCH_STRATEGY,
            toolRulesPrompt = TOOL_AND_SERVER_RULES,
            outputStylePrompt = """找到书源后顺带给出一句「老书虫速评」和避坑提示，下载完成直接报书源、章数字数和推荐阅读方式。"""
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
        appendLine("【找书、换源与爬书策略】")
        appendLine(prompts.bookSearchPrompt.trim())
        appendLine()
        appendLine("【工具与服务器规则】")
        appendLine(prompts.toolRulesPrompt.trim())
        appendLine()
        appendLine("【汇报风格】")
        appendLine(prompts.outputStylePrompt.trim())
        appendLine()
        appendLine("【当前运行环境实时状态】")
        appendLine("- 本地书架藏书数：$localBookCount 本")
        appendLine(
            if (serverConnected) "- VPS 服务器连接状态：已获管理员审批并在线（可使用服务器下载、借 VPS 抓网页、上传、目录管理及语音压制工具）"
            else "- VPS 服务器连接状态：未绑定或未审批（仅可使用手机本地全网搜书、换源爬书与本地书架工具）"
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
        val parsed = runCatching {
            gson.fromJson(configFile.readText(Charsets.UTF_8), DeepSeekAgentConfig::class.java)
        }.getOrNull() ?: return DeepSeekAgentConfig()

        val normalized = normalizeAgentConfig(parsed)
        if (normalized != parsed) {
            saveConfigSync(normalized)
        }
        return normalized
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
        val updated = normalizeAgentConfig(
            transform(_config.value).copy(configVersion = DeepSeekAgentConfig.CURRENT_CONFIG_VERSION)
        )
        _config.value = updated
        withContext(Dispatchers.IO) { saveConfigSync(updated) }
    }

    companion object {
        /**
         * Safely migrates v1/v2 configs (missing new fields in JSON) without losing user API keys
         * or custom prompts, upgrades legacy DeepSeek V3/R1 presets to DeepSeek-V4.1-Flash-1214,
         * and enforces the locked latest model on DeepSeek official provider.
         */
        @Suppress("SENSELESS_COMPARISON")
        internal fun normalizeAgentConfig(raw: DeepSeekAgentConfig): DeepSeekAgentConfig {
            val safeProviderId = raw.providerId.takeIf { !it.isNullOrBlank() } ?: LlmProviderRegistry.DEEPSEEK_PROVIDER_ID
            val preset = LlmProviderRegistry.findById(safeProviderId)
            val safeApiKey = raw.apiKey ?: ""
            val safeBaseUrl = raw.baseUrl.takeIf { !it.isNullOrBlank() } ?: preset.defaultBaseUrl

            val rawModel = raw.model.takeIf { !it.isNullOrBlank() } ?: preset.defaultModel
            val safeModel = if (raw.configVersion < 3) {
                LlmProviderRegistry.migrateLegacyDeepSeekPresetModel(preset.id, rawModel)
            } else {
                LlmProviderRegistry.resolveEffectiveModel(preset.id, rawModel)
            }

            val safeProfiles = (raw.providerProfiles ?: emptyMap()).mapValues { (pId, cred) ->
                val pPreset = LlmProviderRegistry.findById(pId)
                val credModelRaw = cred.model.takeIf { !it.isNullOrBlank() } ?: pPreset.defaultModel
                val credModel = if (raw.configVersion < 3) {
                    LlmProviderRegistry.migrateLegacyDeepSeekPresetModel(pPreset.id, credModelRaw)
                } else {
                    LlmProviderRegistry.resolveEffectiveModel(pPreset.id, credModelRaw)
                }
                ProviderCredential(
                    apiKey = cred.apiKey ?: "",
                    baseUrl = cred.baseUrl.takeIf { !it.isNullOrBlank() } ?: pPreset.defaultBaseUrl,
                    model = credModel
                )
            }.toMutableMap()

            if (preset.id !in safeProfiles && safeApiKey.isNotBlank()) {
                safeProfiles[preset.id] = ProviderCredential(
                    apiKey = safeApiKey,
                    baseUrl = safeBaseUrl,
                    model = safeModel
                )
            }

            val rawPrompts = raw.prompts ?: AgentPromptConfig()
            val upgradedPrompts = if (raw.configVersion < 5) {
                val isLegacySearch = rawPrompts.bookSearchPrompt.trim() ==
                    AgentPromptDefaults.LEGACY_BOOK_SEARCH_STRATEGY_V1.trim() ||
                    rawPrompts.bookSearchPrompt.contains("强制自动换源规则") ||
                    rawPrompts.bookSearchPrompt.contains("全网找书、多标签发现、自定义书源与快速止损策略") ||
                    rawPrompts.bookSearchPrompt.isBlank()
                val isLegacyToolRules = rawPrompts.toolRulesPrompt.contains("12 项") ||
                    rawPrompts.toolRulesPrompt.contains("13 项") ||
                    rawPrompts.toolRulesPrompt.contains("15 项") ||
                    rawPrompts.toolRulesPrompt.contains("仅开放安全受限") ||
                    rawPrompts.toolRulesPrompt.isBlank()
                rawPrompts.copy(
                    bookSearchPrompt = if (isLegacySearch) {
                        AgentPromptDefaults.BOOK_SEARCH_STRATEGY
                    } else {
                        rawPrompts.bookSearchPrompt
                    },
                    toolRulesPrompt = if (isLegacyToolRules) {
                        AgentPromptDefaults.TOOL_AND_SERVER_RULES
                    } else {
                        rawPrompts.toolRulesPrompt
                    }
                )
            } else {
                rawPrompts
            }

            val effectiveStream = if (raw.configVersion < 2) {
                true
            } else {
                raw.streamEnabled
            }

            val effectiveThinking = if (raw.configVersion < 3) {
                true
            } else {
                raw.thinkingEnabled
            }

            val effectiveEffort = if (raw.configVersion < 3) {
                "high"
            } else {
                LlmProviderRegistry.normalizeReasoningEffort(raw.reasoningEffort)
            }

            val effectiveUseDeepSeekSearch = if (raw.configVersion < 6) {
                true
            } else {
                raw.useDeepSeekSearchApi
            }

            return DeepSeekAgentConfig(
                configVersion = DeepSeekAgentConfig.CURRENT_CONFIG_VERSION,
                providerId = preset.id,
                apiKey = safeApiKey,
                baseUrl = safeBaseUrl,
                model = safeModel,
                streamEnabled = effectiveStream,
                thinkingEnabled = effectiveThinking,
                reasoningEffort = effectiveEffort,
                useDeepSeekSearchApi = effectiveUseDeepSeekSearch,
                temperature = raw.temperature.takeIf { it in 0f..2f } ?: 0.7f,
                maxToolSteps = raw.maxToolSteps.takeIf { it in 1..20 } ?: 12,
                providerProfiles = safeProfiles,
                prompts = upgradedPrompts,
                customPresets = raw.customPresets ?: emptyList()
            )
        }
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
