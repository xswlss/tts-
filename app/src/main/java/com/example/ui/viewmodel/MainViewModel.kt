package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AiAudioBookApp
import com.example.audio.AudioPlaybackState
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.BookSourceEntity
import com.example.data.local.TotalStatsSummary
import com.example.data.local.TtsEngineType
import com.example.data.network.DiscoverBookItem
import com.example.data.network.McpHealthResponse
import com.example.data.parser.ImportProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DiscoverUiState(
    val query: String = "",
    val minWords: Long = 0L,
    val selectedTag: String = "",
    val isLoading: Boolean = false,
    val books: List<DiscoverBookItem> = emptyList(),
    val errorMessage: String? = null,
    val addingBookIds: Set<String> = emptySet()
)

data class McpUiState(
    val isTesting: Boolean = false,
    val isSyncing: Boolean = false,
    val isScanning: Boolean = false,
    val health: McpHealthResponse? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    val repository = app.repository
    val playbackController = app.playbackController

    val books: StateFlow<List<BookEntity>> = repository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookCount: StateFlow<Int> = repository.observeBookCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val sources: StateFlow<List<BookSourceEntity>> = repository.observeBookSources()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val prefs: StateFlow<AppPreferences> = repository.preferences.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())

    val stats: StateFlow<TotalStatsSummary> = repository.observeTotalStats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TotalStatsSummary())

    val audioState: StateFlow<AudioPlaybackState> = playbackController.state

    private val _importProgress = MutableStateFlow<ImportProgress?>(null)
    val importProgress: StateFlow<ImportProgress?> = _importProgress.asStateFlow()

    private val _discoverState = MutableStateFlow(DiscoverUiState())
    val discoverState: StateFlow<DiscoverUiState> = _discoverState.asStateFlow()

    private val _mcpState = MutableStateFlow(McpUiState())
    val mcpState: StateFlow<McpUiState> = _mcpState.asStateFlow()

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        refreshCacheSize()
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun importLocalFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            var successCount = 0
            var lastError: String? = null
            val results = repository.importLocalBooks(uris) { progress ->
                _importProgress.value = progress
            }
            results.forEach { res ->
                res.onSuccess { successCount++ }
                    .onFailure { lastError = it.message }
            }
            _importProgress.value = null
            _snackbarMessage.value = when {
                successCount == uris.size -> "成功导入 $successCount 本书籍至书架"
                successCount > 0 -> "已导入 $successCount/${uris.size} 本，部分失败：${lastError.orEmpty()}"
                else -> "导入失败：${lastError ?: "不支持的文件格式"}"
            }
        }
    }

    fun deleteBooks(ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.deleteBooks(ids)
            _snackbarMessage.value = "已从书架移除 ${ids.size} 本书籍"
        }
    }

    fun toggleBookshelfGridMode() {
        viewModelScope.launch {
            val current = prefs.value.bookshelfGridMode
            repository.preferences.setBookshelfGridMode(!current)
        }
    }

    fun setDarkMode(enabled: Boolean) {
        viewModelScope.launch {
            repository.preferences.setDarkMode(enabled)
        }
    }

    fun updateBookAiReview(
        bookId: String,
        tags: List<String>,
        summary: String,
        warnings: String,
        rating: Float
    ) {
        viewModelScope.launch {
            repository.updateBookAiReview(bookId, tags, summary, warnings, rating)
            _snackbarMessage.value = "AI 排雷简评与标签已保存"
        }
    }

    // Discover & Book Source actions
    fun updateDiscoverQuery(query: String) {
        _discoverState.update { it.copy(query = query) }
    }

    fun updateDiscoverFilter(minWords: Long? = null, tag: String? = null) {
        _discoverState.update {
            it.copy(
                minWords = minWords ?: it.minWords,
                selectedTag = tag ?: it.selectedTag
            )
        }
        loadDiscoverBooks()
    }

    fun loadDiscoverBooks() {
        viewModelScope.launch {
            val current = _discoverState.value
            _discoverState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = repository.discoverOrSearch(
                query = current.query.trim(),
                minWords = current.minWords,
                tag = current.selectedTag
            )
            result.onSuccess { list ->
                _discoverState.update {
                    it.copy(isLoading = false, books = list, errorMessage = null)
                }
            }.onFailure { err ->
                _discoverState.update {
                    it.copy(isLoading = false, errorMessage = err.message)
                }
            }
        }
    }

    fun addDiscoverBookToShelf(item: DiscoverBookItem) {
        viewModelScope.launch {
            _discoverState.update { it.copy(addingBookIds = it.addingBookIds + item.id) }
            val res = repository.addDiscoverBookToShelf(item)
            _discoverState.update { it.copy(addingBookIds = it.addingBookIds - item.id) }
            res.onSuccess {
                _snackbarMessage.value = "《${item.title}》已加入书架"
            }.onFailure { err ->
                _snackbarMessage.value = "加入书架失败：${err.message}"
            }
        }
    }

    fun upsertBookSource(source: BookSourceEntity) {
        viewModelScope.launch {
            repository.upsertBookSource(source)
            _snackbarMessage.value = "书源「${source.name}」已保存"
        }
    }

    fun toggleBookSource(id: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleBookSource(id, enabled)
        }
    }

    fun deleteBookSource(id: String) {
        viewModelScope.launch {
            repository.deleteBookSource(id)
            _snackbarMessage.value = "书源已删除"
        }
    }

    fun importBookSourcesJson(json: String) {
        viewModelScope.launch {
            repository.importBookSourcesFromJson(json)
                .onSuccess { count -> _snackbarMessage.value = "成功导入 $count 个书源" }
                .onFailure { err -> _snackbarMessage.value = err.message ?: "书源 JSON 解析失败" }
        }
    }

    fun exportBookSourcesJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = repository.exportBookSourcesToJson()
            onReady(json)
        }
    }

    // MCP Connect actions
    fun saveMcpConfig(url: String, token: String) {
        viewModelScope.launch {
            repository.preferences.updateMcpConfig(url, token)
        }
    }

    fun testMcpConnection(url: String, token: String) {
        viewModelScope.launch {
            repository.preferences.updateMcpConfig(url, token)
            _mcpState.update { it.copy(isTesting = true, statusMessage = null, isError = false) }
            repository.testMcpConnection(url, token)
                .onSuccess { health ->
                    _mcpState.update {
                        it.copy(
                            isTesting = false,
                            health = health,
                            statusMessage = "已连接 ${health.serverName.ifBlank { "mcp-server" }} v${health.version}（本地书库 ${health.localBooksCount} 本 · 书源 ${health.sourcesCount} 个）",
                            isError = false
                        )
                    }
                    loadDiscoverBooks()
                }
                .onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isTesting = false,
                            health = null,
                            statusMessage = err.message ?: "连接 MCP 服务端失败",
                            isError = true
                        )
                    }
                }
        }
    }

    fun syncWithMcp(url: String, token: String) {
        viewModelScope.launch {
            repository.preferences.updateMcpConfig(url, token)
            _mcpState.update { it.copy(isSyncing = true, statusMessage = null, isError = false) }
            repository.syncWithMcp(url, token)
                .onSuccess { res ->
                    _mcpState.update {
                        it.copy(
                            isSyncing = false,
                            statusMessage = "双向同步成功：书架 ${res.syncedBooks} 本，书源 ${res.syncedSources} 个",
                            isError = false
                        )
                    }
                    loadDiscoverBooks()
                }
                .onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isSyncing = false,
                            statusMessage = err.message ?: "同步失败",
                            isError = true
                        )
                    }
                }
        }
    }

    fun rescanMcpLibrary(url: String, token: String) {
        viewModelScope.launch {
            repository.preferences.updateMcpConfig(url, token)
            _mcpState.update { it.copy(isScanning = true, statusMessage = null, isError = false) }
            repository.triggerMcpRescan(url, token)
                .onSuccess { msg ->
                    _mcpState.update {
                        it.copy(isScanning = false, statusMessage = msg, isError = false)
                    }
                    loadDiscoverBooks()
                }
                .onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isScanning = false,
                            statusMessage = err.message ?: "触发重扫失败",
                            isError = true
                        )
                    }
                }
        }
    }

    // Me / Settings actions
    fun updateTtsConfig(
        engineType: TtsEngineType? = null,
        neuralVoiceId: String? = null,
        systemVoiceName: String? = null,
        azureKey: String? = null,
        azureRegion: String? = null,
        edgeProxyUrl: String? = null,
        edgeProxyKey: String? = null,
        speechRate: Float? = null
    ) {
        viewModelScope.launch {
            repository.preferences.updateTtsSettings(
                engineType = engineType,
                neuralVoiceId = neuralVoiceId,
                systemVoiceName = systemVoiceName,
                azureApiKey = azureKey,
                azureRegion = azureRegion,
                edgeProxyUrl = edgeProxyUrl,
                edgeProxyApiKey = edgeProxyKey,
                speechRate = speechRate
            )
            _snackbarMessage.value = "TTS 听书设置已更新"
        }
    }

    fun updateImportAndCacheSettings(regex: String, preCacheCount: Int) {
        viewModelScope.launch {
            repository.preferences.updateImportAndCacheSettings(regex, preCacheCount)
            _snackbarMessage.value = "分章正则与预缓存配置已保存"
        }
    }

    fun refreshCacheSize() {
        viewModelScope.launch {
            _cacheSizeBytes.value = repository.calculateCacheSizeBytes()
        }
    }

    fun clearLocalCaches() {
        viewModelScope.launch {
            repository.clearLocalCaches()
            _cacheSizeBytes.value = repository.calculateCacheSizeBytes()
            _snackbarMessage.value = "在线章节缓存与音频缓存已清理"
        }
    }

    fun startListeningBook(bookId: String) {
        playbackController.startBookPlayback(bookId)
    }

    fun ensureInitialDiscoverLoaded() {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            if (p.mcpServerUrl.isNotBlank() && _discoverState.value.books.isEmpty()) {
                loadDiscoverBooks()
            }
        }
    }
}
