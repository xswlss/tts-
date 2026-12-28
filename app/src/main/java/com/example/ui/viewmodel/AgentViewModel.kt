package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AiAudioBookApp
import com.example.agent.AgentChatSession
import com.example.agent.AgentPromptConfig
import com.example.agent.AgentPromptPreset
import com.example.agent.AgentStepSnapshot
import com.example.agent.AgentUiMessage
import com.example.agent.DeepSeekAgentConfig
import com.example.agent.LegadoBookSource
import com.example.agent.LlmProviderRegistry
import com.example.agent.ProviderCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class AgentViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    private val configStore = app.agentConfigStore
    private val bookSourceStore = app.bookSourceStore
    private val domainHealthStore = app.domainHealthStore
    private val harness = app.deepSeekAgentHarness

    private val sourceImportClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    val config: StateFlow<DeepSeekAgentConfig> = configStore.config
    val bookSources: StateFlow<List<LegadoBookSource>> = bookSourceStore.sources
    val blockedDomainCount: StateFlow<Int> = domainHealthStore.blockedCount
    val sessions: StateFlow<List<AgentChatSession>> = configStore.sessions
    val activeSessionId: StateFlow<String> = configStore.activeSessionId

    val activeSession: StateFlow<AgentChatSession?> = combine(sessions, activeSessionId) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val prefs = app.repository.preferences.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.data.local.AppPreferences())

    val localBookCount = app.repository.observeBookCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _isImportingSources = MutableStateFlow(false)
    val isImportingSources: StateFlow<Boolean> = _isImportingSources.asStateFlow()

    private val _liveSnapshot = MutableStateFlow<AgentStepSnapshot?>(null)
    val liveSnapshot: StateFlow<AgentStepSnapshot?> = _liveSnapshot.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _pendingDraft = MutableStateFlow<String?>(null)
    val pendingDraft: StateFlow<String?> = _pendingDraft.asStateFlow()

    fun setPendingDraft(text: String) {
        _pendingDraft.value = text
    }

    fun consumePendingDraft(text: String) {
        _pendingDraft.compareAndSet(text, null)
    }

    private var activeRunJob: Job? = null

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || _isRunning.value) return

        val sessionId = activeSessionId.value
        val existingMessages = activeSession.value?.messages.orEmpty()
        val userMsg = AgentUiMessage(role = "user", content = text)

        activeRunJob?.cancel()
        activeRunJob = viewModelScope.launch {
            _isRunning.value = true
            _liveSnapshot.value = AgentStepSnapshot(statusLine = "小喵思考中...")

            configStore.updateSession(sessionId) { s ->
                val newTitle = if (s.messages.isEmpty()) text.take(18) else s.title
                s.copy(title = newTitle, messages = s.messages + userMsg)
            }

            try {
                val finalSnap = harness.runTurn(
                    historyMessages = existingMessages,
                    userInput = text,
                    onProgress = { snap -> _liveSnapshot.value = snap }
                )
                val assistantMsg = AgentUiMessage(
                    role = "assistant",
                    content = finalSnap.assistantText,
                    reasoning = finalSnap.reasoningText,
                    toolTraces = finalSnap.toolTraces
                )
                configStore.updateSession(sessionId) { s ->
                    s.copy(messages = s.messages + assistantMsg)
                }
            } catch (_: CancellationException) {
                val partial = _liveSnapshot.value
                val partialText = partial?.assistantText?.trim().orEmpty()
                val content = if (partialText.isNotEmpty()) {
                    "$partialText\n\n（已按主人要求停止继续生成喵~）"
                } else {
                    "已按主人要求停止当前操作喵~"
                }
                val cancelMsg = AgentUiMessage(
                    role = "assistant",
                    content = content,
                    reasoning = partial?.reasoningText.orEmpty(),
                    toolTraces = partial?.toolTraces.orEmpty()
                )
                configStore.updateSession(sessionId) { s ->
                    s.copy(messages = s.messages + cancelMsg)
                }
            } catch (t: Throwable) {
                val partial = _liveSnapshot.value
                val errMsg = AgentUiMessage(
                    role = "assistant",
                    content = "执行出错了喵：${t.message ?: "未知错误"}",
                    reasoning = partial?.reasoningText.orEmpty(),
                    toolTraces = partial?.toolTraces.orEmpty(),
                    isError = true
                )
                configStore.updateSession(sessionId) { s ->
                    s.copy(messages = s.messages + errMsg)
                }
            } finally {
                _liveSnapshot.value = null
                _isRunning.value = false
            }
        }
    }

    fun stopRunning() {
        activeRunJob?.cancel()
    }

    fun createNewSession() {
        if (_isRunning.value) stopRunning()
        viewModelScope.launch {
            configStore.createNewSession()
        }
    }

    fun selectSession(sessionId: String) {
        if (_isRunning.value) stopRunning()
        configStore.selectSession(sessionId)
    }

    fun deleteSession(sessionId: String) {
        if (_isRunning.value && activeSessionId.value == sessionId) stopRunning()
        viewModelScope.launch {
            configStore.deleteSession(sessionId)
        }
    }

    fun clearCurrentSession() {
        if (_isRunning.value) stopRunning()
        val id = activeSessionId.value
        viewModelScope.launch {
            configStore.updateSession(id) { it.copy(title = "新找书对话", messages = emptyList()) }
            _toastMessage.value = "已清空当前对话记录"
        }
    }

    fun saveApiSettings(
        providerId: String,
        apiKey: String,
        baseUrl: String,
        model: String,
        streamEnabled: Boolean,
        thinkingEnabled: Boolean,
        reasoningEffort: String,
        useDeepSeekSearchApi: Boolean = true,
        temperature: Float,
        maxToolSteps: Int
    ) {
        val preset = LlmProviderRegistry.findById(providerId)
        val cleanKey = apiKey.trim()
        val cleanUrl = baseUrl.trim().ifBlank { preset.defaultBaseUrl }
        val cleanModel = LlmProviderRegistry.resolveEffectiveModel(preset.id, model)
        val cleanEffort = LlmProviderRegistry.normalizeReasoningEffort(reasoningEffort)

        viewModelScope.launch {
            configStore.updateConfig { cur ->
                val updatedProfiles = cur.providerProfiles.toMutableMap().apply {
                    put(
                        preset.id,
                        ProviderCredential(
                            apiKey = cleanKey,
                            baseUrl = cleanUrl,
                            model = cleanModel
                        )
                    )
                }
                cur.copy(
                    providerId = preset.id,
                    apiKey = cleanKey,
                    baseUrl = cleanUrl,
                    model = cleanModel,
                    streamEnabled = streamEnabled,
                    thinkingEnabled = thinkingEnabled,
                    reasoningEffort = cleanEffort,
                    useDeepSeekSearchApi = useDeepSeekSearchApi,
                    temperature = temperature.coerceIn(0f, 1.5f),
                    maxToolSteps = maxToolSteps.coerceIn(1, 20),
                    providerProfiles = updatedProfiles
                )
            }
            val modelDisplay = LlmProviderRegistry.formatModelBadge(preset.id, cleanModel)
            _toastMessage.value = "${preset.name}（$modelDisplay）配置已保存"
        }
    }

    fun savePrompts(prompts: AgentPromptConfig) {
        viewModelScope.launch {
            configStore.updateConfig { cur -> cur.copy(prompts = prompts) }
            _toastMessage.value = "提示词配置已保存并立即生效喵~"
        }
    }

    fun applyPreset(preset: AgentPromptPreset) {
        viewModelScope.launch {
            configStore.applyPreset(preset)
            _toastMessage.value = "已切换提示词预设：${preset.name}"
        }
    }

    fun saveCurrentAsCustomPreset(name: String, description: String) {
        viewModelScope.launch {
            configStore.saveCurrentAsCustomPreset(name, description)
            _toastMessage.value = "已保存为自定义预设：$name"
        }
    }

    fun deleteCustomPreset(presetId: String) {
        viewModelScope.launch {
            configStore.deleteCustomPreset(presetId)
            _toastMessage.value = "已删除自定义预设"
        }
    }

    fun resetAllPromptsToDefault() {
        viewModelScope.launch {
            configStore.resetAllPromptsToDefault()
            _toastMessage.value = "已恢复默认找书猫娘提示词"
        }
    }

    fun importBookSources(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || _isImportingSources.value) return
        viewModelScope.launch {
            _isImportingSources.value = true
            try {
                val jsonText = if (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    withContext(Dispatchers.IO) {
                        val req = Request.Builder()
                            .url(trimmed)
                            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/132.0.0.0 Mobile Safari/537.36")
                            .get()
                            .build()
                        sourceImportClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("拉取书源链接失败 (HTTP ${resp.code})")
                            resp.body?.string().orEmpty()
                        }
                    }
                } else {
                    trimmed
                }
                val count = bookSourceStore.importSourcesJson(jsonText)
                _toastMessage.value = "成功导入 $count 个自定义书源（AI 找书与按标签发现将自动优先使用）"
            } catch (t: Throwable) {
                _toastMessage.value = "导入书源失败：${t.message ?: "请检查 JSON 或链接格式"}"
            } finally {
                _isImportingSources.value = false
            }
        }
    }

    fun toggleBookSource(sourceUrl: String, enabled: Boolean) {
        viewModelScope.launch {
            bookSourceStore.setSourceEnabled(sourceUrl, enabled)
        }
    }

    fun deleteBookSource(sourceUrl: String) {
        viewModelScope.launch {
            bookSourceStore.deleteSource(sourceUrl)
            _toastMessage.value = "已移除该自定义书源"
        }
    }

    fun clearAllBookSources() {
        viewModelScope.launch {
            bookSourceStore.clearAllSources()
            _toastMessage.value = "已清空全部自定义书源"
        }
    }

    fun clearBlockedDomains() {
        domainHealthStore.clearAll()
        _toastMessage.value = "已清空失效/反爬域名黑名单"
    }
}
