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
import com.example.agent.LlmProviderRegistry
import com.example.agent.ProviderCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AgentViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    private val configStore = app.agentConfigStore
    private val harness = app.deepSeekAgentHarness

    val config: StateFlow<DeepSeekAgentConfig> = configStore.config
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

    private val _liveSnapshot = MutableStateFlow<AgentStepSnapshot?>(null)
    val liveSnapshot: StateFlow<AgentStepSnapshot?> = _liveSnapshot.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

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
}
