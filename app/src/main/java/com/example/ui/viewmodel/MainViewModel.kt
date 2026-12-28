package com.example.ui.viewmodel

import com.example.agent.keepBookResultOrder
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AiAudioBookApp
import com.example.BuildConfig
import com.example.audio.AudioPlaybackState
import com.example.data.local.AppPreferences
import com.example.data.local.BookEntity
import com.example.data.local.BookGroupEntity
import com.example.data.local.ReadingActivitySessionEntity
import com.example.data.local.TotalStatsSummary
import com.example.data.local.TtsEngineType
import com.example.data.network.AudioSynthJobDto
import com.example.data.network.ClientDownloadTaskDto
import com.example.data.network.ColabUsageStatusDto
import com.example.data.network.CreateAudioJobResponse
import com.example.data.network.McpHealthResponse
import com.example.data.parser.ImportProgress
import com.example.data.repository.BookRepository
import com.example.data.update.AppReleaseInfo
import com.example.data.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import java.util.concurrent.ConcurrentHashMap

data class BookshelfSortLockState(
    val isLocked: Boolean = false,
    val remainingSeconds: Int = 0,
    val lockedOrderIds: List<String> = emptyList()
)

sealed interface BookshelfShelfItem {
    val stableKey: String
    val sortTimestamp: Long

    data class GroupItem(
        val group: BookGroupEntity,
        val books: List<BookEntity>,
        override val sortTimestamp: Long
    ) : BookshelfShelfItem {
        override val stableKey: String get() = "group_${group.id}"
        /** Up to 3 most recently read books in this group, ordered front-to-back. */
        val recentCovers: List<BookEntity> get() = books.take(3)
    }

    data class SingleBookItem(
        val book: BookEntity,
        override val sortTimestamp: Long = book.lastReadTime
    ) : BookshelfShelfItem {
        override val stableKey: String get() = "book_${book.id}"
    }
}

internal fun buildBookshelfShelfItems(
    books: List<BookEntity>,
    groups: List<BookGroupEntity>,
    sortLock: BookshelfSortLockState = BookshelfSortLockState()
): List<BookshelfShelfItem> {
    val validGroupIds = groups.map { it.id }.toSet()
    val groupedBooksMap = HashMap<String, MutableList<BookEntity>>()
    val ungroupedBooks = ArrayList<BookEntity>()

    for (book in books) {
        val gid = book.groupId
        if (gid != null && gid in validGroupIds) {
            groupedBooksMap.getOrPut(gid) { ArrayList() }.add(book)
        } else {
            ungroupedBooks.add(book)
        }
    }

    val items = ArrayList<BookshelfShelfItem>(groups.size + ungroupedBooks.size)
    for (group in groups) {
        val members = groupedBooksMap[group.id]
            .orEmpty()
            .sortedWith(compareByDescending<BookEntity> { it.lastReadTime }.thenByDescending { it.addedTime })
        val latestTs = members.firstOrNull()?.lastReadTime ?: group.updatedAt
        items.add(
            BookshelfShelfItem.GroupItem(
                group = group,
                books = members,
                sortTimestamp = maxOf(latestTs, group.updatedAt)
            )
        )
    }
    for (book in ungroupedBooks) {
        items.add(BookshelfShelfItem.SingleBookItem(book = book, sortTimestamp = book.lastReadTime))
    }

    if (sortLock.isLocked && sortLock.lockedOrderIds.isNotEmpty()) {
        val orderRank = HashMap<String, Int>(sortLock.lockedOrderIds.size)
        sortLock.lockedOrderIds.forEachIndexed { idx, id -> orderRank[id] = idx }
        return items.sortedWith(
            compareBy<BookshelfShelfItem> { item ->
                when (item) {
                    is BookshelfShelfItem.SingleBookItem -> orderRank[item.book.id] ?: Int.MAX_VALUE
                    is BookshelfShelfItem.GroupItem -> item.books.minOfOrNull { orderRank[it.id] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE
                }
            }.thenByDescending { it.sortTimestamp }
        )
    }

    return items.sortedByDescending { it.sortTimestamp }
}

data class McpUiState(
    val isRequestingAccess: Boolean = false,
    val isTesting: Boolean = false,
    val isSyncing: Boolean = false,
    val isScanning: Boolean = false,
    val isLiveConnected: Boolean = false,
    val health: McpHealthResponse? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: AppReleaseInfo? = null,
    val showDialog: Boolean = false,
    val errorMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    val repository = app.repository
    val playbackController = app.playbackController
    private val updateManager = AppUpdateManager(application)

    val books: StateFlow<List<BookEntity>> = repository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookGroups: StateFlow<List<BookGroupEntity>> = repository.observeBookGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _sortLockState = MutableStateFlow(BookshelfSortLockState())
    val sortLockState: StateFlow<BookshelfSortLockState> = _sortLockState.asStateFlow()

    val displayedBooks: StateFlow<List<BookEntity>> = combine(books, _sortLockState) { list, lock ->
        if (!lock.isLocked || lock.lockedOrderIds.isEmpty()) {
            list
        } else {
            val byId = list.associateBy { it.id }
            val ordered = ArrayList<BookEntity>(list.size)
            val seen = HashSet<String>(list.size)
            for (id in lock.lockedOrderIds) {
                val b = byId[id]
                if (b != null) {
                    ordered.add(b)
                    seen.add(id)
                }
            }
            for (b in list) {
                if (b.id !in seen) ordered.add(b)
            }
            ordered
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val shelfItems: StateFlow<List<BookshelfShelfItem>> = combine(books, bookGroups, _sortLockState) { allBooks, groups, lock ->
        buildBookshelfShelfItems(allBooks, groups, lock)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookCount: StateFlow<Int> = repository.observeBookCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val prefs: StateFlow<AppPreferences> = repository.preferences.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())

    val stats: StateFlow<TotalStatsSummary> = repository.observeTotalStats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TotalStatsSummary())

    val allActivitySessions: StateFlow<List<ReadingActivitySessionEntity>> =
        repository.observeAllActivitySessions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val audioState: StateFlow<AudioPlaybackState> = playbackController.state

    private val _importProgress = MutableStateFlow<ImportProgress?>(null)
    val importProgress: StateFlow<ImportProgress?> = _importProgress.asStateFlow()

    private val _backgroundStatus = MutableStateFlow<String?>(null)
    val backgroundStatus: StateFlow<String?> = _backgroundStatus.asStateFlow()

    private val _downloadTasks = MutableStateFlow<List<ClientDownloadTaskDto>>(emptyList())
    val downloadTasks: StateFlow<List<ClientDownloadTaskDto>> = _downloadTasks.asStateFlow()

    private val _mcpState = MutableStateFlow(McpUiState())
    val mcpState: StateFlow<McpUiState> = _mcpState.asStateFlow()

    private val _audioJobs = MutableStateFlow<List<AudioSynthJobDto>>(emptyList())
    val audioJobs: StateFlow<List<AudioSynthJobDto>> = _audioJobs.asStateFlow()

    private val _colabNotebookUrl = MutableStateFlow("")
    val colabNotebookUrl: StateFlow<String> = _colabNotebookUrl.asStateFlow()

    private val _isLoadingAudioJobs = MutableStateFlow(false)
    val isLoadingAudioJobs: StateFlow<Boolean> = _isLoadingAudioJobs.asStateFlow()

    private val _isCreatingAudioJob = MutableStateFlow(false)
    val isCreatingAudioJob: StateFlow<Boolean> = _isCreatingAudioJob.asStateFlow()

    private val _colabStatus = MutableStateFlow<ColabUsageStatusDto?>(null)
    val colabStatus: StateFlow<ColabUsageStatusDto?> = _colabStatus.asStateFlow()

    private val _isStoppingColab = MutableStateFlow(false)
    val isStoppingColab: StateFlow<Boolean> = _isStoppingColab.asStateFlow()

    private val _bookAudioStatusMap = MutableStateFlow<Map<String, BookRepository.BookAudioStatusSnapshot>>(emptyMap())
    val bookAudioStatusMap: StateFlow<Map<String, BookRepository.BookAudioStatusSnapshot>> = _bookAudioStatusMap.asStateFlow()

    private val _isLoadingBookAudioStatus = MutableStateFlow(false)
    val isLoadingBookAudioStatus: StateFlow<Boolean> = _isLoadingBookAudioStatus.asStateFlow()

    private val _isDeletingAudio = MutableStateFlow(false)
    val isDeletingAudio: StateFlow<Boolean> = _isDeletingAudio.asStateFlow()

    private val _updateState = MutableStateFlow(AppUpdateUiState())
    val updateState: StateFlow<AppUpdateUiState> = _updateState.asStateFlow()

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    private val _cacheBreakdown = MutableStateFlow(com.example.audio.offline.CacheBreakdown())
    val cacheBreakdown: StateFlow<com.example.audio.offline.CacheBreakdown> = _cacheBreakdown.asStateFlow()

    val offlineAudioManager: com.example.audio.offline.OfflineAudioManager = app.offlineAudioManager

    val offlineTasks: StateFlow<List<com.example.data.local.OfflineDownloadTaskEntity>> =
        offlineAudioManager.tasksFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val offlinePackages: StateFlow<List<com.example.data.local.OfflineAudioPackageEntity>> =
        offlineAudioManager.packagesFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isOfflineQueuePaused: StateFlow<Boolean> = offlineAudioManager.isPaused

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _isTestingCustomTts = MutableStateFlow(false)
    val isTestingCustomTts: StateFlow<Boolean> = _isTestingCustomTts.asStateFlow()

    private val syncMutex = Mutex()
    private val activeTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val recentBookSwitchEvents = ArrayDeque<Pair<Long, String>>()
    private var sortLockCooldownJob: Job? = null
    private var sseJob: Job? = null
    private var fallbackPollJob: Job? = null
    private var approvalPollJob: Job? = null
    @Volatile
    private var currentSseCall: Call? = null
    @Volatile
    private var isForeground: Boolean = false
    private var hasAutoCheckedUpdate: Boolean = false

    init {
        refreshCacheSize()
        viewModelScope.launch {
            repository.preferences.ensureDeviceIdentity()
            repository.ensureDefaultGuideBookSeeded()
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    /**
     * Frequent-switch sort desensitization:
     * When the user switches between different books >= 3 times within 60 seconds,
     * freeze the current bookshelf visual order temporarily so covers stop jumping around.
     * Automatically resumes normal recency sorting after 2 minutes of calm browsing.
     */
    fun recordBookSwitch(bookId: String) {
        val now = System.currentTimeMillis()
        while (recentBookSwitchEvents.isNotEmpty() && now - recentBookSwitchEvents.first().first > 60_000L) {
            recentBookSwitchEvents.removeFirst()
        }
        val lastBookId = recentBookSwitchEvents.lastOrNull()?.second
        if (lastBookId != bookId) {
            recentBookSwitchEvents.addLast(now to bookId)
        }

        val distinctRecent = recentBookSwitchEvents.map { it.second }.toSet().size
        val shouldLock = recentBookSwitchEvents.size >= 3 && distinctRecent >= 2

        if (_sortLockState.value.isLocked) {
            // Keep order frozen while user continues switching rapidly; reset calm-down timer
            if (lastBookId != bookId) {
                restartSortLockCooldown()
            }
        } else if (shouldLock) {
            val currentSnapshot = displayedBooks.value.ifEmpty { books.value }.map { it.id }
            _sortLockState.value = BookshelfSortLockState(
                isLocked = true,
                remainingSeconds = 120,
                lockedOrderIds = currentSnapshot
            )
            restartSortLockCooldown()
        }
    }

    fun releaseSortLockNow() {
        sortLockCooldownJob?.cancel()
        sortLockCooldownJob = null
        recentBookSwitchEvents.clear()
        _sortLockState.value = BookshelfSortLockState()
    }

    private fun restartSortLockCooldown() {
        sortLockCooldownJob?.cancel()
        _sortLockState.update { it.copy(remainingSeconds = 120) }
        sortLockCooldownJob = viewModelScope.launch {
            var remaining = 120
            while (remaining > 0 && isActive) {
                delay(1_000L)
                remaining--
                _sortLockState.update { state ->
                    if (!state.isLocked) state else state.copy(remainingSeconds = remaining)
                }
            }
            if (_sortLockState.value.isLocked) {
                recentBookSwitchEvents.clear()
                _sortLockState.value = BookshelfSortLockState()
            }
        }
    }

    // ==================== Lifecycle Auto-Sync, Approval Polling & Live SSE ====================
    fun onAppForegrounded() {
        isForeground = true
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            when {
                p.isCloudApproved -> {
                    stopApprovalPolling()
                    syncSilently(notifyOnChanges = true)
                    startRealtimeListener(p.mcpServerUrl, p.deviceId, p.deviceToken)
                }
                p.deviceApprovalStatus == "pending" && p.mcpServerUrl.isNotBlank() -> {
                    stopRealtimeListener()
                    startApprovalPolling()
                }
                else -> {
                    stopRealtimeListener()
                    stopApprovalPolling()
                }
            }
            if (!hasAutoCheckedUpdate) {
                hasAutoCheckedUpdate = true
                checkAppUpdate(manual = false)
            }
        }
    }

    fun onAppBackgrounded() {
        isForeground = false
        stopRealtimeListener()
        stopApprovalPolling()
    }

    private fun startApprovalPolling() {
        stopApprovalPolling()
        approvalPollJob = viewModelScope.launch {
            while (isActive && isForeground) {
                val p = repository.preferences.preferencesFlow.first()
                if (p.deviceApprovalStatus != "pending" || p.mcpServerUrl.isBlank()) break

                repository.pollCloudApproval().onSuccess { resp ->
                    when (resp.status) {
                        "approved" -> {
                            val updated = repository.preferences.preferencesFlow.first()
                            if (updated.isCloudApproved) {
                                _mcpState.update {
                                    it.copy(
                                        statusMessage = "服务器已同意本设备接入，Google Drive 云端书库已解锁！",
                                        isError = false
                                    )
                                }
                                _snackbarMessage.value = "服务器已同意本设备接入，云端书库功能已解锁！"
                                startRealtimeListener(updated.mcpServerUrl, updated.deviceId, updated.deviceToken)
                                syncSilently(notifyOnChanges = true)
                                stopApprovalPolling()
                            }
                        }
                        "rejected", "revoked" -> {
                            _mcpState.update {
                                it.copy(
                                    statusMessage = "服务器管理员已拒绝或吊销本设备的云端接入，当前仅可使用本地功能",
                                    isError = true
                                )
                            }
                            _snackbarMessage.value = "接入申请已被拒绝，当前仅可使用本地功能"
                            stopApprovalPolling()
                        }
                    }
                }
                delay(5_000L)
            }
        }
    }

    private fun stopApprovalPolling() {
        approvalPollJob?.cancel()
        approvalPollJob = null
    }

    private fun startRealtimeListener(url: String, deviceId: String, deviceToken: String) {
        stopRealtimeListener()
        if (url.isBlank() || deviceId.isBlank() || deviceToken.isBlank()) return

        sseJob = viewModelScope.launch(Dispatchers.IO) {
            var backoffMs = 5_000L
            while (isActive && isForeground) {
                var wasRevoked = false
                try {
                    repository.mcpClient.listenEventStreamBlocking(
                        baseUrl = url,
                        deviceId = deviceId,
                        deviceToken = deviceToken,
                        onCallCreated = { call -> currentSseCall = call },
                        onConnected = {
                            backoffMs = 5_000L
                            _mcpState.update { it.copy(isLiveConnected = true) }
                        },
                        onRevoked = {
                            wasRevoked = true
                            viewModelScope.launch {
                                repository.preferences.saveDeviceRevoked("revoked")
                                stopRealtimeListener()
                                _downloadTasks.value = emptyList()
                                _mcpState.update {
                                    it.copy(
                                        isLiveConnected = false,
                                        health = null,
                                        statusMessage = "本设备云端权限已被管理员吊销，已自动切回仅本地模式",
                                        isError = true
                                    )
                                }
                                _snackbarMessage.value = "云端权限已被服务器吊销，已切换为仅本地模式"
                            }
                        },
                        onAppUpdate = { rawJson ->
                            val pushed = updateManager.parseServerPushRelease(rawJson, url)
                            if (pushed != null && pushed.versionCode > BuildConfig.VERSION_CODE) {
                                _updateState.update {
                                    it.copy(
                                        availableRelease = pushed,
                                        showDialog = true,
                                        errorMessage = null
                                    )
                                }
                            }
                        },
                        onEvent = { evt ->
                            if (evt.event == "update" || evt.event == "audio_updated") {
                                viewModelScope.launch {
                                    syncSilently(notifyOnChanges = true)
                                }
                            }
                        }
                    )
                } catch (_: Throwable) {
                    // Network dropped or canceled
                } finally {
                    currentSseCall = null
                    _mcpState.update { it.copy(isLiveConnected = false) }
                }
                if (wasRevoked || !isActive || !isForeground) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }

        fallbackPollJob = viewModelScope.launch {
            while (isActive && isForeground) {
                delay(30_000L)
                val p = repository.preferences.preferencesFlow.first()
                if (!p.isCloudApproved) break
                if (!_mcpState.value.isLiveConnected) {
                    syncSilently(notifyOnChanges = true)
                }
            }
        }
    }

    private fun stopRealtimeListener() {
        sseJob?.cancel()
        sseJob = null
        fallbackPollJob?.cancel()
        fallbackPollJob = null
        runCatching { currentSseCall?.cancel() }
        currentSseCall = null
        _mcpState.update { it.copy(isLiveConnected = false) }
    }

    override fun onCleared() {
        stopRealtimeListener()
        stopApprovalPolling()
        super.onCleared()
    }

    private suspend fun syncSilently(notifyOnChanges: Boolean) {
        val p = repository.preferences.preferencesFlow.first()
        if (!p.isCloudApproved) return
        syncMutex.withLock {
            repository.syncWithMcp()
                .onSuccess { outcome ->
                    if (notifyOnChanges) {
                        when {
                            outcome.addedTitles.size == 1 ->
                                _snackbarMessage.value = "AI 已将《${outcome.addedTitles.first()}》加入书架"
                            outcome.addedTitles.size > 1 ->
                                _snackbarMessage.value = "AI 已新增 ${outcome.addedTitles.size} 本书籍至书架"
                            outcome.removedCount > 0 ->
                                _snackbarMessage.value = "已同步移出 ${outcome.removedCount} 本书籍"
                        }
                    }
                    refreshDownloadTasks()
                    if (outcome.pendingTasks.isNotEmpty()) {
                        enqueueClientFallbackDownloads(outcome.pendingTasks)
                    }
                }
        }
    }

    fun syncLibrarySilently() {
        viewModelScope.launch {
            syncSilently(notifyOnChanges = false)
        }
    }

    private fun refreshDownloadTasks() {
        viewModelScope.launch {
            repository.fetchDownloadTasks()
                .onSuccess { tasks -> _downloadTasks.value = tasks }
        }
    }

    private fun enqueueClientFallbackDownloads(tasks: List<ClientDownloadTaskDto>) {
        for (task in tasks) {
            if (!activeTaskIds.add(task.id)) continue
            viewModelScope.launch {
                try {
                    val res = repository.executeClientDownloadTask(task) { status ->
                        _backgroundStatus.value = status
                    }
                    res.onSuccess { book ->
                        _snackbarMessage.value = "手机端已下载《${book.title}》并加入书架（共 ${book.totalChapters} 章）"
                    }.onFailure { err ->
                        _snackbarMessage.value = "AI 下发下载失败：${err.message ?: "链接不可用，AI 可改用正文直传"}"
                    }
                } finally {
                    _backgroundStatus.value = null
                    activeTaskIds.remove(task.id)
                    refreshDownloadTasks()
                }
            }
        }
    }

    fun retryDownloadTask(task: ClientDownloadTaskDto) {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            if (!p.isCloudApproved) {
                _snackbarMessage.value = "当前仅可使用本地功能，需服务器同意接入后才能下载云端任务"
                return@launch
            }
            enqueueClientFallbackDownloads(listOf(task))
        }
    }

    fun downloadBookOffline(bookId: String) {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            if (!p.isCloudApproved) {
                _snackbarMessage.value = "当前为本地模式，先去「MewCP」完成书阁审批喵~"
                return@launch
            }
            val book = repository.getBookById(bookId) ?: return@launch
            _backgroundStatus.value = "正在从 MewCP 书阁缓存《${book.title}》全文喵…"
            val res = repository.downloadFullBookOffline(bookId) { cached, total ->
                _backgroundStatus.value = "正在离线缓存《${book.title}》：$cached / $total 章"
            }
            _backgroundStatus.value = null
            res.onSuccess { count ->
                _snackbarMessage.value = "《${book.title}》整本离线缓存完成啦（共 $count 章）喵~"
                refreshCacheSize()
            }.onFailure { err ->
                _snackbarMessage.value = "离线下载失败了喵：${err.message}"
            }
        }
    }

    fun triggerQuickSync() {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            if (!p.isCloudApproved) {
                _snackbarMessage.value = if (p.deviceApprovalStatus == "pending") {
                    "等待管理员放行（核对码 ${p.pairingCode}），审批前先用本地功能喵~"
                } else {
                    "当前处于仅本地模式，去「MewCP」连上书阁喵~"
                }
                return@launch
            }
            syncWithMcp()
        }
    }

    /**
     * Suspend server-sync entry point for the bookshelf push-down pull-to-refresh layout.
     * Reuses the exact same MCP sync pipeline, mutex lock, and state updates, returning a
     * concise non-blocking feedback message to display once the refresh slot collapses.
     */
    suspend fun syncBookshelfForPullRefresh(): String {
        val p = repository.preferences.preferencesFlow.first()
        if (!p.isCloudApproved) {
            return if (p.deviceApprovalStatus == "pending") {
                "云端审批中（核对码 ${p.pairingCode}）喵"
            } else {
                "当前为本地模式，去「MewCP」连上书阁喵~"
            }
        }
        val result = performMcpSyncInternal()
        return result.fold(
            onSuccess = { outcome ->
                when {
                    outcome.addedTitles.isNotEmpty() -> "书架已同步，新捉到 ${outcome.addedTitles.size} 本喵~"
                    outcome.removedCount > 0 || outcome.pendingTasks.isNotEmpty() -> "书架已同步喵~"
                    else -> "书架已是最新啦喵~"
                }
            },
            onFailure = { "同步失败了喵，请检查网络" }
        )
    }

    // ==================== Device Approval Actions ====================
    fun requestCloudAccess(serverUrl: String, deviceName: String) {
        viewModelScope.launch {
            _mcpState.update { it.copy(isRequestingAccess = true, statusMessage = null, isError = false) }
            repository.requestCloudAccess(serverUrl, deviceName)
                .onSuccess { resp ->
                    val updated = repository.preferences.preferencesFlow.first()
                    if (updated.isCloudApproved) {
                        _mcpState.update {
                            it.copy(
                                isRequestingAccess = false,
                                statusMessage = "本设备已获服务器授权，云端书库已连接",
                                isError = false
                            )
                        }
                        if (isForeground) {
                            startRealtimeListener(updated.mcpServerUrl, updated.deviceId, updated.deviceToken)
                        }
                        syncSilently(notifyOnChanges = true)
                    } else {
                        _mcpState.update {
                            it.copy(
                                isRequestingAccess = false,
                                statusMessage = resp.message.ifBlank {
                                    "已提交接入申请（核对码 ${resp.pairingCode}），请等待服务器管理员同意"
                                },
                                isError = false
                            )
                        }
                        if (isForeground) {
                            startApprovalPolling()
                        }
                    }
                }
                .onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isRequestingAccess = false,
                            statusMessage = err.message ?: "提交接入申请失败",
                            isError = true
                        )
                    }
                }
        }
    }

    fun checkApprovalNow() {
        viewModelScope.launch {
            _mcpState.update { it.copy(isTesting = true, statusMessage = null, isError = false) }
            repository.pollCloudApproval()
                .onSuccess { resp ->
                    val updated = repository.preferences.preferencesFlow.first()
                    when (resp.status) {
                        "approved" -> {
                            _mcpState.update {
                                it.copy(
                                    isTesting = false,
                                    statusMessage = "已获服务器同意，云端书库功能已解锁！",
                                    isError = false
                                )
                            }
                            if (isForeground && updated.isCloudApproved) {
                                startRealtimeListener(updated.mcpServerUrl, updated.deviceId, updated.deviceToken)
                                syncSilently(notifyOnChanges = true)
                            }
                        }
                        "pending" -> {
                            _mcpState.update {
                                it.copy(
                                    isTesting = false,
                                    statusMessage = "仍在等待服务器管理员同意（核对码：${resp.pairingCode}），审批前仅可使用本地功能",
                                    isError = false
                                )
                            }
                        }
                        else -> {
                            _mcpState.update {
                                it.copy(
                                    isTesting = false,
                                    statusMessage = "接入申请被拒绝或尚未登记，当前仅可使用本地功能",
                                    isError = true
                                )
                            }
                        }
                    }
                }
                .onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isTesting = false,
                            statusMessage = err.message ?: "检查审批状态失败",
                            isError = true
                        )
                    }
                }
        }
    }

    fun disconnectCloud() {
        viewModelScope.launch {
            stopRealtimeListener()
            stopApprovalPolling()
            repository.preferences.disconnectCloud()
            _downloadTasks.value = emptyList()
            _mcpState.update {
                it.copy(
                    isLiveConnected = false,
                    health = null,
                    statusMessage = "已退出云端绑定，当前处于仅本地模式",
                    isError = false
                )
            }
            _snackbarMessage.value = "已断开云端书库，仅保留本地阅读与听书"
        }
    }

    // ==================== Protected Cloud Operations ====================
    fun testMcpConnection() {
        viewModelScope.launch {
            _mcpState.update { it.copy(isTesting = true, statusMessage = null, isError = false) }
            repository.testMcpConnection()
                .onSuccess { health ->
                    val storageHint = when {
                        health.storage?.configured == true -> " · Google Drive 已连接"
                        health.storage?.enabled == true -> " · 云盘待授权"
                        else -> ""
                    }
                    _mcpState.update {
                        it.copy(
                            isTesting = false,
                            health = health,
                            statusMessage = "云端已连接 v${health.version}（书库 ${health.localBooksCount} 本$storageHint）",
                            isError = false
                        )
                    }
                    val p = repository.preferences.preferencesFlow.first()
                    if (isForeground && p.isCloudApproved) {
                        startRealtimeListener(p.mcpServerUrl, p.deviceId, p.deviceToken)
                    }
                    syncSilently(notifyOnChanges = true)
                }
                .onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isTesting = false,
                            health = null,
                            statusMessage = err.message ?: "连接服务端失败",
                            isError = true
                        )
                    }
                }
        }
    }

    fun syncWithMcp() {
        viewModelScope.launch {
            performMcpSyncInternal()
        }
    }

    private suspend fun performMcpSyncInternal(): Result<com.example.data.repository.SyncOutcome> {
        _mcpState.update { it.copy(isSyncing = true, statusMessage = null, isError = false) }
        return try {
            syncMutex.withLock {
                val res = repository.syncWithMcp()
                res.onSuccess { outcome ->
                    _mcpState.update {
                        it.copy(
                            isSyncing = false,
                            statusMessage = "同步成功：云端书架共 ${outcome.response.syncedBooks} 本，待下载任务 ${outcome.pendingTasks.size} 个",
                            isError = false
                        )
                    }
                    val p = repository.preferences.preferencesFlow.first()
                    if (isForeground && p.isCloudApproved && !_mcpState.value.isLiveConnected) {
                        startRealtimeListener(p.mcpServerUrl, p.deviceId, p.deviceToken)
                    }
                    refreshDownloadTasks()
                    if (outcome.pendingTasks.isNotEmpty()) {
                        enqueueClientFallbackDownloads(outcome.pendingTasks)
                    }
                }.onFailure { err ->
                    _mcpState.update {
                        it.copy(
                            isSyncing = false,
                            statusMessage = err.message ?: "同步失败",
                            isError = true
                        )
                    }
                }
                res
            }
        } catch (t: Throwable) {
            _mcpState.update {
                it.copy(
                    isSyncing = false,
                    statusMessage = t.message ?: "同步失败",
                    isError = true
                )
            }
            throw t
        }
    }

    fun rescanMcpLibrary() {
        viewModelScope.launch {
            _mcpState.update { it.copy(isScanning = true, statusMessage = null, isError = false) }
            repository.triggerMcpRescan()
                .onSuccess { msg ->
                    _mcpState.update {
                        it.copy(isScanning = false, statusMessage = msg, isError = false)
                    }
                    syncSilently(notifyOnChanges = true)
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

    // ==================== Local Bookshelf Actions (Always Available Offline) ====================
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
                successCount == uris.size -> "成功导入 $successCount 本本地书籍至书架"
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

    fun createBookGroupAndMove(name: String, bookIds: List<String>, onCreated: (BookGroupEntity) -> Unit = {}) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            _snackbarMessage.value = "请输入分组名称"
            return
        }
        viewModelScope.launch {
            val created = repository.createBookGroup(cleanName, bookIds)
            _snackbarMessage.value = if (bookIds.isNotEmpty()) {
                "已新建分组「${created.name}」并移入 ${bookIds.size} 本书籍"
            } else {
                "已新建分组「${created.name}」"
            }
            onCreated(created)
        }
    }

    fun moveBooksToGroup(bookIds: List<String>, groupId: String?, groupName: String? = null) {
        if (bookIds.isEmpty()) return
        viewModelScope.launch {
            repository.moveBooksToGroup(bookIds, groupId)
            _snackbarMessage.value = if (groupId != null) {
                val label = groupName?.takeIf { it.isNotBlank() } ?: "目标分组"
                "已将 ${bookIds.size} 本书籍移入「$label」"
            } else {
                "已将 ${bookIds.size} 本书籍移出分组"
            }
        }
    }

    fun renameBookGroup(groupId: String, newName: String) {
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) {
            _snackbarMessage.value = "分组名称不能为空"
            return
        }
        viewModelScope.launch {
            val ok = repository.renameBookGroup(groupId, cleanName)
            if (ok) {
                _snackbarMessage.value = "分组已重命名为「$cleanName」"
            }
        }
    }

    fun dissolveBookGroup(groupId: String, groupName: String) {
        viewModelScope.launch {
            repository.dissolveBookGroup(groupId)
            _snackbarMessage.value = "已解散分组「$groupName」，书籍已放回主书架"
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

    // ==================== Me / Settings Actions ====================
    fun updateTtsConfig(
        engineType: TtsEngineType? = null,
        neuralVoiceId: String? = null,
        edgeTtsStyle: String? = null,
        edgeTtsStyleIntensity: Float? = null,
        edgeTtsRatePercent: Int? = null,
        edgeTtsPitchHz: Int? = null,
        edgeTtsVolumePercent: Int? = null,
        systemVoiceName: String? = null,
        azureKey: String? = null,
        azureRegion: String? = null,
        edgeProxyUrl: String? = null,
        edgeProxyKey: String? = null,
        speechRate: Float? = null,
        customTtsName: String? = null,
        customTtsUrl: String? = null,
        customTtsMethod: String? = null,
        customTtsHeaders: String? = null,
        customTtsBodyTemplate: String? = null,
        customTtsVoice: String? = null,
        customTtsResponseFormat: String? = null,
        customTtsJsonAudioField: String? = null,
        preferCloudChapterAudio: Boolean? = null,
        autoFallbackToSystemTts: Boolean? = null,
        audioPrefetchChapterCount: Int? = null,
        silent: Boolean = false
    ) {
        if (engineType != null) stopAudition()
        viewModelScope.launch {
            repository.preferences.updateTtsSettings(
                engineType = engineType,
                neuralVoiceId = neuralVoiceId,
                edgeTtsStyle = edgeTtsStyle,
                edgeTtsStyleIntensity = edgeTtsStyleIntensity,
                edgeTtsRatePercent = edgeTtsRatePercent,
                edgeTtsPitchHz = edgeTtsPitchHz,
                edgeTtsVolumePercent = edgeTtsVolumePercent,
                systemVoiceName = systemVoiceName,
                azureApiKey = azureKey,
                azureRegion = azureRegion,
                edgeProxyUrl = edgeProxyUrl,
                edgeProxyApiKey = edgeProxyKey,
                speechRate = speechRate,
                customTtsName = customTtsName,
                customTtsUrl = customTtsUrl,
                customTtsMethod = customTtsMethod,
                customTtsHeaders = customTtsHeaders,
                customTtsBodyTemplate = customTtsBodyTemplate,
                customTtsVoice = customTtsVoice,
                customTtsResponseFormat = customTtsResponseFormat,
                customTtsJsonAudioField = customTtsJsonAudioField,
                preferCloudChapterAudio = preferCloudChapterAudio,
                autoFallbackToSystemTts = autoFallbackToSystemTts,
                audioPrefetchChapterCount = audioPrefetchChapterCount
            )
            if (!silent) {
                _snackbarMessage.value = "听书引擎与调度配置已保存"
            }
        }
    }

    fun saveAndTestCustomTts(
        name: String,
        url: String,
        method: String,
        headers: String,
        bodyTemplate: String,
        voice: String,
        responseFormat: String,
        jsonAudioField: String
    ) {
        if (_isTestingCustomTts.value) return
        viewModelScope.launch {
            _isTestingCustomTts.value = true
            repository.preferences.updateTtsSettings(
                engineType = TtsEngineType.CUSTOM_HTTP,
                customTtsName = name,
                customTtsUrl = url,
                customTtsMethod = method,
                customTtsHeaders = headers,
                customTtsBodyTemplate = bodyTemplate,
                customTtsVoice = voice,
                customTtsResponseFormat = responseFormat,
                customTtsJsonAudioField = jsonAudioField
            )
            val updated = repository.preferences.preferencesFlow.first()
            val result = playbackController.engineManager.testCustomHttpTts(updated)
            _isTestingCustomTts.value = false
            result.onSuccess { latencyMs ->
                _snackbarMessage.value = "接口试听成功（响应 ${latencyMs} ms），正在播放试听语音"
            }.onFailure { err ->
                _snackbarMessage.value = "试听失败：${err.message ?: "请检查接口地址、请求头与返回格式"}"
            }
        }
    }

    fun previewEdgeVoice(voiceId: String) {
        if (_isTestingCustomTts.value) return
        viewModelScope.launch {
            _isTestingCustomTts.value = true
            val currentPrefs = repository.preferences.preferencesFlow.first()
            val result = playbackController.engineManager.previewEdgeVoice(
                voiceId = voiceId,
                speechRate = currentPrefs.ttsSpeechRate,
                prefs = currentPrefs
            )
            _isTestingCustomTts.value = false
            result.onSuccess { latencyMs ->
                val voiceName = com.example.data.local.TtsVoicePresets.neuralVoices
                    .firstOrNull { it.id == voiceId }?.name ?: voiceId
                val route = playbackController.engineManager.lastEdgeRouteLabel
                _snackbarMessage.value = "正在试听「$voiceName」（$route ${latencyMs} ms）"
            }.onFailure { err ->
                _snackbarMessage.value = "微软官方语音试听失败：${err.message ?: "请检查网络连接"}"
            }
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
            val bd = repository.calculateCacheBreakdown()
            _cacheBreakdown.value = bd
            _cacheSizeBytes.value = bd.temporaryTotalBytes
        }
    }

    fun clearLocalCaches() {
        viewModelScope.launch {
            val protectedPaths = playbackController.getActiveProtectedPaths() + offlineAudioManager.getActiveProtectedPaths()
            repository.clearTemporaryCaches(protectedPaths)
            val bd = repository.calculateCacheBreakdown()
            _cacheBreakdown.value = bd
            _cacheSizeBytes.value = bd.temporaryTotalBytes
            _snackbarMessage.value = "临时缓存已清理（离线听书与在播文件已保留）"
        }
    }

    fun enqueueOfflineChapter(bookId: String, chapterIndex: Int, wifiOnly: Boolean) {
        viewModelScope.launch {
            offlineAudioManager.enqueueChapters(bookId, listOf(chapterIndex), com.example.audio.offline.OfflineTaskScope.CHAPTER, wifiOnly)
            _snackbarMessage.value = "已加入离线队列"
        }
    }

    fun enqueueOfflineNextN(bookId: String, startIndex: Int, count: Int, wifiOnly: Boolean) {
        viewModelScope.launch {
            offlineAudioManager.enqueueNextN(bookId, startIndex, count, wifiOnly)
            _snackbarMessage.value = "已将后续 $count 章加入离线队列"
        }
    }

    fun enqueueOfflineFullBook(bookId: String, wifiOnly: Boolean) {
        viewModelScope.launch {
            offlineAudioManager.enqueueFullBook(bookId, wifiOnly)
            _snackbarMessage.value = "已将整本书加入离线队列"
        }
    }

    fun enqueueOfflineRange(bookId: String, startInclusive: Int, endInclusive: Int, wifiOnly: Boolean) {
        viewModelScope.launch {
            offlineAudioManager.enqueueRange(bookId, startInclusive, endInclusive, wifiOnly)
            _snackbarMessage.value = "已将第 ${startInclusive + 1}–${endInclusive + 1} 章加入离线队列"
        }
    }

    fun cancelOfflineTask(taskId: String) {
        viewModelScope.launch {
            offlineAudioManager.cancelTask(taskId)
            _snackbarMessage.value = "已取消离线任务"
        }
    }

    fun setMultiVoiceBookEnabled(bookId: String, enabled: Boolean) {
        viewModelScope.launch {
            val next = prefs.value.multiVoiceConfig.withBookEnabled(bookId, enabled)
            repository.preferences.updateMultiVoiceConfig(next)
            _snackbarMessage.value = if (enabled) "已在本书启用多角色朗读" else "已切回单音色朗读"
        }
    }

    data class BookSearchUiState(
        val query: String = "",
        val mode: com.example.agent.BookSearchMode = com.example.agent.BookSearchMode.TITLE,
        val author: String = "",
        val isSearching: Boolean = false,
        val hasSearched: Boolean = false,
        val wasStopped: Boolean = false,
        val statusMessage: String = "",
        val items: List<com.example.agent.DiscoveredBookItem> = emptyList(),
        val diagnostics: List<com.example.agent.SourceSearchDiagnostic> = emptyList(),
        val errorMessage: String? = null
    )

    private val _bookSearchState = MutableStateFlow(BookSearchUiState())
    val bookSearchState: StateFlow<BookSearchUiState> = _bookSearchState.asStateFlow()

    private var bookSearchJob: Job? = null
    private var bookSearchGeneration = 0L

    fun searchBooks(
        query: String,
        mode: com.example.agent.BookSearchMode = com.example.agent.BookSearchMode.TITLE,
        author: String = ""
    ) {
        val clean = query.trim()
        val cleanAuthor = author.trim()
        if (clean.isEmpty() && cleanAuthor.isEmpty()) return
        val generation = ++bookSearchGeneration
        bookSearchJob?.cancel()
        _bookSearchState.value = BookSearchUiState(
            query = clean, mode = mode, author = cleanAuthor,
            isSearching = true, hasSearched = true, statusMessage = "正在并发检索书源..."
        )
        bookSearchJob = viewModelScope.launch {
            val result = app.bookAgentTools.searchBooksForUi(
                query = clean, mode = mode, author = cleanAuthor, limit = 20,
                onPartial = { partial ->
                    if (isActive && generation == bookSearchGeneration) {
                        _bookSearchState.update { current ->
                            current.copy(
                                items = keepBookResultOrder(current.items, partial.items),
                                diagnostics = partial.diagnostics
                            )
                        }
                    }
                },
                onStatus = { message ->
                    if (generation == bookSearchGeneration) {
                        _bookSearchState.update { it.copy(statusMessage = message) }
                    }
                }
            )
            if (!isActive || generation != bookSearchGeneration) return@launch
            _bookSearchState.update { current ->
                val evaluationFailed = result.errorMessage != null && result.diagnostics.isEmpty()
                current.copy(
                    isSearching = false,
                    items = if (evaluationFailed) current.items else keepBookResultOrder(current.items, result.items),
                    diagnostics = if (evaluationFailed) current.diagnostics else result.diagnostics,
                    errorMessage = result.errorMessage
                )
            }
        }
    }

    fun stopBookSearch() {
        if (!_bookSearchState.value.isSearching) return
        bookSearchGeneration++
        bookSearchJob?.cancel()
        _bookSearchState.update { it.copy(isSearching = false, wasStopped = true) }
    }

    fun clearBookSearch() {
        bookSearchGeneration++
        bookSearchJob?.cancel()
        _bookSearchState.value = BookSearchUiState()
    }

    fun toggleOfflineQueuePause() {
        viewModelScope.launch {
            if (offlineAudioManager.isPaused.value) {
                offlineAudioManager.resumeAll()
            } else {
                offlineAudioManager.pauseAll()
            }
        }
    }

    fun retryFailedOfflineTasks() {
        viewModelScope.launch {
            val count = offlineAudioManager.retryFailedTasks()
            _snackbarMessage.value = if (count > 0) "已重新排队 $count 个失败任务" else "没有失败的任务"
        }
    }

    fun deleteOfflinePackage(packageKey: String) {
        viewModelScope.launch {
            val protectedPaths = playbackController.getActiveProtectedPaths() + offlineAudioManager.getActiveProtectedPaths()
            offlineAudioManager.deleteOfflinePackage(packageKey, protectedPaths = protectedPaths)
            refreshCacheSize()
        }
    }

    fun deleteOfflineAudioForBook(bookId: String) {
        viewModelScope.launch {
            val protectedPaths = playbackController.getActiveProtectedPaths() + offlineAudioManager.getActiveProtectedPaths()
            offlineAudioManager.deleteOfflineAudioForBook(bookId, protectedPaths = protectedPaths)
            refreshCacheSize()
        }
    }

    fun saveAuthorizedCraftAudioOffline(bookId: String, chapterIndex: Int) {
        viewModelScope.launch {
            val res = offlineAudioManager.saveAuthorizedCraftAudioOffline(bookId, chapterIndex, prefs.value)
            if (res.isSuccess) {
                refreshCacheSize()
            }
        }
    }

    fun startListeningBook(bookId: String) {
        playbackController.startBookPlayback(bookId)
    }

    fun restoreDefaultGuideBook() {
        viewModelScope.launch {
            repository.restoreDefaultGuideBook()
            _snackbarMessage.value = "已把《喵CP阅读 · 快速上手手册》放回书架喵~"
        }
    }

    // ==================== In-App Update Check, Push, Download & Install ====================
    fun checkAppUpdate(manual: Boolean = true) {
        viewModelScope.launch {
            if (_updateState.value.isChecking) return@launch
            _updateState.update { it.copy(isChecking = true, errorMessage = null) }
            val serverUrl = repository.preferences.preferencesFlow.first().mcpServerUrl
            updateManager.checkForUpdate(serverUrl)
                .onSuccess { release ->
                    val hasNewer = release != null && release.versionCode > BuildConfig.VERSION_CODE
                    _updateState.update {
                        it.copy(
                            isChecking = false,
                            availableRelease = if (hasNewer) release else it.availableRelease,
                            showDialog = if (hasNewer) true else it.showDialog
                        )
                    }
                    if (manual && !hasNewer) {
                        _snackbarMessage.value = "已经是最新版本啦 (v${BuildConfig.VERSION_NAME}) 喵~"
                    }
                }
                .onFailure { err ->
                    _updateState.update { it.copy(isChecking = false) }
                    if (manual) {
                        _snackbarMessage.value = "检查更新失败：${err.message ?: "请检查网络"}"
                    }
                }
        }
    }

    fun dismissUpdateDialog() {
        _updateState.update { it.copy(showDialog = false) }
    }

    fun openUpdateReleasePage() {
        val release = _updateState.value.availableRelease ?: return
        val opened = updateManager.openReleasePage(release)
        if (opened) {
            _updateState.update { it.copy(showDialog = false) }
        } else {
            _snackbarMessage.value = "无法打开系统浏览器，请手动访问更新发布页"
        }
    }

    fun refreshAudioJobs(refreshFromDrive: Boolean = true) {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            if (p.mcpServerUrl.isBlank() || p.deviceId.isBlank() || p.deviceToken.isBlank()) return@launch
            _isLoadingAudioJobs.value = true
            repository.mcpClient
                .fetchAudioJobs(p.mcpServerUrl, p.deviceId, p.deviceToken, refreshFromDrive)
                .onSuccess { resp ->
                    val prevCompleted = _audioJobs.value.sumOf { it.completedChapters }
                    val newCompleted = resp.jobs.sumOf { it.completedChapters }
                    _audioJobs.value = resp.jobs
                    if (resp.colabNotebookUrl.isNotBlank()) {
                        _colabNotebookUrl.value = resp.colabNotebookUrl
                    }
                    if (newCompleted > prevCompleted) {
                        syncSilently(notifyOnChanges = false)
                    }
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "刷新音频制作队列失败"
                }
            repository.mcpClient
                .fetchColabStatus(p.mcpServerUrl, p.deviceId, p.deviceToken)
                .onSuccess { st -> _colabStatus.value = st }
            _isLoadingAudioJobs.value = false
        }
    }

    fun stopColabNow() {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            _isStoppingColab.value = true
            repository.mcpClient
                .stopColabNow(p.mcpServerUrl, p.deviceId, p.deviceToken)
                .onSuccess {
                    _snackbarMessage.value = "已向服务端发送强制停机指令，正在释放 Colab 显卡"
                    refreshAudioJobs(refreshFromDrive = false)
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "停止 Colab 失败"
                }
            _isStoppingColab.value = false
        }
    }

    fun saveColabNotebookUrl(url: String) {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            repository.mcpClient
                .saveColabNotebookUrl(p.mcpServerUrl, p.deviceId, p.deviceToken, url)
                .onSuccess { saved ->
                    _colabNotebookUrl.value = saved
                    _snackbarMessage.value = "Colab 运行链接已保存"
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "保存 Colab 链接失败"
                }
        }
    }

    fun setCloudTtsModel(modelId: String) {
        viewModelScope.launch {
            repository.preferences.updateCloudTtsModel(modelId)
            val p = repository.preferences.preferencesFlow.first()
            if (p.isCloudApproved) {
                repository.mcpClient.saveDefaultTtsModel(
                    baseUrl = p.mcpServerUrl,
                    deviceId = p.deviceId,
                    deviceToken = p.deviceToken,
                    defaultTtsModel = modelId
                )
            }
        }
    }

    fun createAudioJob(
        bookId: String,
        chapterStart: Int,
        chapterEnd: Int,
        ttsModel: String? = null,
        enginePreference: String = "auto",
        targetChapterIndices: List<Int>? = null,
        onResult: (Result<CreateAudioJobResponse>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            val resolvedModel = ttsModel?.takeIf { it.isNotBlank() } ?: p.cloudTtsModel
            val modelOpt = com.example.data.local.CloudTtsModels.optionFor(resolvedModel)
            _isCreatingAudioJob.value = true
            val res = repository.mcpClient.createAudioJob(
                baseUrl = p.mcpServerUrl,
                deviceId = p.deviceId,
                deviceToken = p.deviceToken,
                bookId = bookId,
                chapterStart = chapterStart,
                chapterEnd = chapterEnd,
                ttsModel = modelOpt.id,
                voiceLabel = modelOpt.defaultVoiceLabel,
                enginePreference = if (modelOpt.id == com.example.data.local.CloudTtsModels.QWEN3_TTS) "qwen3_t4" else enginePreference,
                targetChapterIndices = targetChapterIndices
            )
            res.onSuccess { created ->
                if (created.colabNotebookUrl.isNotBlank()) {
                    _colabNotebookUrl.value = created.colabNotebookUrl
                }
                if (created.skippedAll) {
                    _snackbarMessage.value = created.message?.takeIf { it.isNotBlank() }
                        ?: "所选章节均已压制或正在队列中，已自动跳过免耗算力喵~"
                } else {
                    created.job?.let { newJob ->
                        _audioJobs.value = listOf(newJob) + _audioJobs.value.filterNot { it.jobId == newJob.jobId }
                    }
                    val skipHint = if (created.skippedExistingCount > 0) {
                        "（已自动跳过 ${created.skippedExistingCount} 章已压内容）"
                    } else ""
                    _snackbarMessage.value = when {
                        created.autoDispatched -> "VPS 已按 ${modelOpt.shortBadge} 调度 Colab 显卡$skipHint，可随时锁屏喵~"
                        created.uploadedToDrive -> "已入队并推送至 Google Drive$skipHint"
                        else -> "已创建压制任务$skipHint"
                    }
                }
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "创建音频制作任务失败"
            }
            _isCreatingAudioJob.value = false
            onResult(res)
        }
    }

    fun refreshBookAudioStatus(bookId: String, refreshRemote: Boolean = true) {
        if (bookId.isBlank()) return
        viewModelScope.launch {
            _isLoadingBookAudioStatus.value = true
            runCatching {
                repository.loadBookAudioStatus(bookId, refreshRemote = refreshRemote)
            }.onSuccess { snap ->
                _bookAudioStatusMap.update { it + (bookId to snap) }
            }
            _isLoadingBookAudioStatus.value = false
        }
    }

    fun deleteChapterAudios(
        bookId: String,
        chapterIndices: List<Int>,
        deleteCloudToo: Boolean,
        onDone: (Boolean) -> Unit = {}
    ) {
        if (bookId.isBlank() || chapterIndices.isEmpty()) return
        viewModelScope.launch {
            _isDeletingAudio.value = true
            val res = repository.deleteChapterAudios(bookId, chapterIndices, deleteCloudToo)
            res.onSuccess { count ->
                val scopeLabel = if (deleteCloudToo) "云端与本地缓存" else "本地缓存"
                _snackbarMessage.value = "已删除 $count 章音频（$scopeLabel），空间清爽啦喵~"
                refreshBookAudioStatus(bookId, refreshRemote = deleteCloudToo)
                onDone(true)
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "删除章节音频失败"
                onDone(false)
            }
            _isDeletingAudio.value = false
        }
    }

    fun deleteAudioJob(jobId: String) {
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            repository.mcpClient
                .deleteAudioJob(p.mcpServerUrl, p.deviceId, p.deviceToken, jobId)
                .onSuccess {
                    _audioJobs.update { list -> list.filterNot { it.jobId == jobId } }
                    _snackbarMessage.value = "已删除该条任务记录喵~"
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "删除任务记录失败"
                }
        }
    }

    fun clearAudioJobs(statuses: List<String>) {
        if (statuses.isEmpty()) return
        viewModelScope.launch {
            val p = repository.preferences.preferencesFlow.first()
            repository.mcpClient
                .clearAudioJobs(p.mcpServerUrl, p.deviceId, p.deviceToken, statuses)
                .onSuccess { resp ->
                    val statusSet = statuses.toSet()
                    _audioJobs.update { list -> list.filterNot { it.status in statusSet } }
                    _snackbarMessage.value = if (resp.removedCount > 0) {
                        "已清理 ${resp.removedCount} 条历史记录喵~"
                    } else {
                        "当前没有可清理的历史记录"
                    }
                }
                .onFailure { err ->
                    _snackbarMessage.value = err.message ?: "清理任务记录失败"
                }
        }
    }

    // ==================== Speech Text Smart Cleanup ====================
    fun updateTextCleanupConfig(config: com.example.audio.cleanup.TextCleanupConfig) {
        viewModelScope.launch {
            repository.preferences.updateTextCleanupConfig(config)
        }
    }

    fun resetTextCleanupConfig() {
        viewModelScope.launch {
            repository.preferences.resetTextCleanupConfig()
            _snackbarMessage.value = "已恢复默认净化设置"
        }
    }

    fun updatePronunciationConfig(config: com.example.audio.cleanup.PronunciationConfig) {
        viewModelScope.launch {
            repository.preferences.updatePronunciationConfig(config)
        }
    }

    fun resetPronunciationConfig() {
        viewModelScope.launch {
            repository.preferences.resetPronunciationConfig()
            _snackbarMessage.value = "已恢复默认发音设置"
        }
    }

    private var auditionJob: Job? = null

    fun auditionPronunciationText(text: String) {
        auditionJob?.cancel()
        auditionJob = viewModelScope.launch {
            playbackController.auditionSampleText(text)
                .onSuccess { msg -> _snackbarMessage.value = msg }
                .onFailure { err ->
                    if (err !is kotlinx.coroutines.CancellationException) {
                        _snackbarMessage.value = err.message ?: "试听失败"
                    }
                }
        }
    }

    fun auditionSegmentedText(segments: List<com.example.audio.cleanup.SpokenUtteranceSegment>) {
        auditionJob?.cancel()
        auditionJob = viewModelScope.launch {
            playbackController.auditionSegments(segments)
                .onSuccess { msg -> _snackbarMessage.value = msg }
                .onFailure { err ->
                    if (err !is kotlinx.coroutines.CancellationException) {
                        _snackbarMessage.value = err.message ?: "分段试听失败"
                    }
                }
        }
    }

    fun stopAudition() {
        _localPreview.value = LocalPreview()
        auditionJob?.cancel()
        auditionJob = null
        playbackController.stopAudition()
    }

    fun updateSmartSegmentationConfig(config: com.example.audio.cleanup.SmartSegmentationConfig) {
        viewModelScope.launch {
            repository.preferences.updateSmartSegmentationConfig(config)
        }
    }

    fun resetSmartSegmentationConfig() {
        viewModelScope.launch {
            repository.preferences.resetSmartSegmentationConfig()
            _snackbarMessage.value = "已恢复默认断句设置"
        }
    }

    val localModelManager: com.example.audio.localneural.LocalNeuralModelManager =
        playbackController.engineManager.localModelManager

    val localModelDownloadState: StateFlow<com.example.audio.localneural.LocalModelDownloadState> =
        localModelManager.downloadState

    private val _isKokoroModelInstalled = MutableStateFlow(localModelManager.isKokoroInstalled())
    val isKokoroModelInstalled: StateFlow<Boolean> = _isKokoroModelInstalled.asStateFlow()

    private var kokoroDownloadJob: Job? = null

    fun refreshLocalModelStatus() {
        _isKokoroModelInstalled.value = localModelManager.isKokoroInstalled()
    }

    data class LocalPreview(val busy: Boolean = false, val message: String = "", val failed: Boolean = false)
    private val _localPreview = MutableStateFlow(LocalPreview())
    val localPreview = _localPreview.asStateFlow()
    private val _deletingLocalModel = MutableStateFlow(false)
    val deletingLocalModel = _deletingLocalModel.asStateFlow()

    fun selectReadingEngine(engine: TtsEngineType) {
        if (engine == prefs.value.ttsEngineType) return
        stopAudition()
        playbackController.switchEngineAndReplay(engine)
    }

    fun selectLocalNeuralModel(modelId: String) {
        stopAudition()
        if (modelId == com.example.audio.localneural.LocalNeuralModelCatalog.KOKORO_V1_1_ID &&
            !localModelManager.isKokoroInstalled()
        ) {
            _snackbarMessage.value = "请先下载 Kokoro 高清模型后再切换"
            return
        }
        val saved = prefs.value
        if (modelId == saved.localNeuralModelId) return
        val sid = com.example.audio.localneural.LocalNeuralModelCatalog.switchSpeaker(
            saved.localNeuralSpeakerId, saved.localNeuralModelId, modelId)
        playbackController.switchEngineAndReplay(TtsEngineType.LOCAL_NEURAL_TTS,
            localModel = modelId, localSpeaker = sid)
    }

    fun selectLocalNeuralSpeaker(sid: Int) {
        stopAudition()
        val spec = com.example.audio.localneural.LocalNeuralModelCatalog.modelById(prefs.value.localNeuralModelId)
        val chosen = sid.coerceIn(0, spec.numSpeakers - 1)
        playbackController.switchEngineAndReplay(TtsEngineType.LOCAL_NEURAL_TTS,
            localModel = spec.id, localSpeaker = chosen)
    }

    fun downloadKokoroModel(source: android.net.Uri? = null) {
        if (kokoroDownloadJob?.isActive == true || _deletingLocalModel.value) return
        kokoroDownloadJob = viewModelScope.launch {
            val res = localModelManager.downloadAndInstallKokoro(coroutineContext[Job], source)
            _isKokoroModelInstalled.value = localModelManager.isKokoroInstalled()
            res.onSuccess {
                _snackbarMessage.value = "Kokoro 高清模型已安装，可立即切换使用"
            }.onFailure { err ->
                if (err !is kotlinx.coroutines.CancellationException) {
                    _snackbarMessage.value = err.message ?: "Kokoro 模型下载失败"
                }
            }
        }
    }

    fun cancelKokoroDownload() {
        kokoroDownloadJob?.cancel()
        kokoroDownloadJob = null
        localModelManager.cancelDownload()
    }

    fun deleteKokoroModel() {
        if (_deletingLocalModel.value || kokoroDownloadJob?.isActive == true) return
        stopAudition()
        _deletingLocalModel.value = true
        viewModelScope.launch {
            try {
                val saved = prefs.value
                val catalog = com.example.audio.localneural.LocalNeuralModelCatalog
                if (saved.localNeuralModelId == catalog.KOKORO_V1_1_ID) {
                    if (saved.ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS && audioState.value.isPlaying) {
                        playbackController.pause()
                    }
                    repository.preferences.updateTtsSettings(localNeuralModelId = catalog.VITS_AISHELL3_ID,
                        localNeuralSpeakerId = catalog.switchSpeaker(saved.localNeuralSpeakerId,
                            saved.localNeuralModelId, catalog.VITS_AISHELL3_ID))
                }
                playbackController.engineManager.localNeuralEngine.release()
                val ok = localModelManager.deleteKokoroModel()
                refreshLocalModelStatus()
                _snackbarMessage.value = if (ok) "已删除 Kokoro 模型" else "删除失败，请稍后重试"
            } finally {
                _deletingLocalModel.value = false
            }
        }
    }

    fun previewLocalSpeaker(modelId: String, sid: Int, sample: String) {
        stopAudition()
        val text = sample.trim().take(80).ifBlank { "窗外的雨停了，远处传来一阵清脆的钟声。" }
        _localPreview.value = LocalPreview(true, "正在合成或播放 #$sid，初次加载需要一些时间")
        auditionJob = viewModelScope.launch {
            val result = playbackController.auditionSampleText(text, "local_sid_$sid", localModel = modelId)
            if (!kotlin.coroutines.coroutineContext[Job]!!.isActive) return@launch
            _localPreview.value = result.fold(
                onSuccess = { LocalPreview(message = "音色 #$sid 试听结束") },
                onFailure = { err ->
                    if (err is kotlinx.coroutines.CancellationException) LocalPreview()
                    else LocalPreview(message = err.message ?: "试听失败，请换用其他音色", failed = true)
                })
        }
    }

    val multiVoiceOrchestrator: com.example.audio.multivoice.MultiVoiceOrchestrator = app.multiVoiceOrchestrator

    fun updateMultiVoiceConfig(config: com.example.audio.multivoice.MultiVoiceConfig) {
        viewModelScope.launch {
            repository.preferences.updateMultiVoiceConfig(config)
        }
    }

    suspend fun loadMultiVoiceRoles(bookId: String): List<com.example.audio.multivoice.VoiceRoleProfile> {
        val cfg = prefs.value.multiVoiceConfig
        return multiVoiceOrchestrator.getRolesForBook(bookId, cfg)
    }

    fun updateMultiVoiceRoleVoice(bookId: String, roleId: String, newVoiceId: String) {
        viewModelScope.launch {
            multiVoiceOrchestrator.updateRoleVoice(bookId, roleId, newVoiceId)
            playbackController.invalidateMultiVoicePlanCache()
            _snackbarMessage.value = "已更新角色音色（仅重做该角色分块）"
        }
    }

    fun auditionRoleVoice(role: com.example.audio.multivoice.VoiceRoleProfile) {
        auditionJob?.cancel()
        auditionJob = viewModelScope.launch {
            playbackController.auditionSampleText(
                text = "${role.canonicalName}，你好，这是该角色所选音色的试听。",
                voiceIdOverride = role.voiceId
            )
                .onSuccess { msg -> _snackbarMessage.value = msg }
                .onFailure { err ->
                    if (err !is kotlinx.coroutines.CancellationException) {
                        _snackbarMessage.value = err.message ?: "角色试听失败"
                    }
                }
        }
    }

    fun addMultiVoiceRole(bookId: String, name: String, voiceId: String) {
        viewModelScope.launch {
            runCatching { multiVoiceOrchestrator.addCustomRole(bookId, name, voiceId) }
                .onSuccess { _snackbarMessage.value = "已添加角色「${it.canonicalName}」" }
                .onFailure { _snackbarMessage.value = it.message ?: "添加角色失败" }
        }
    }

    fun renameMultiVoiceRole(bookId: String, roleId: String, newName: String) {
        viewModelScope.launch {
            multiVoiceOrchestrator.renameRole(bookId, roleId, newName)
            _snackbarMessage.value = "已重命名角色"
        }
    }

    fun mergeMultiVoiceAlias(bookId: String, targetRoleId: String, aliasName: String) {
        viewModelScope.launch {
            multiVoiceOrchestrator.mergeRoleAlias(bookId, targetRoleId, aliasName)
            _snackbarMessage.value = "已合并别名「$aliasName」"
        }
    }

    fun resetMultiVoiceRoles(bookId: String) {
        viewModelScope.launch {
            multiVoiceOrchestrator.resetBookRoles(bookId, prefs.value.multiVoiceConfig)
            playbackController.invalidateMultiVoicePlanCache()
            _snackbarMessage.value = "已重置本书角色表"
        }
    }

    suspend fun loadCurrentChapterMultiVoiceUtterances(
        bookId: String,
        chapterIndex: Int
    ): Pair<String, List<com.example.audio.multivoice.MultiVoiceUtterance>> {
        val ch = repository.getLocalChapterOnly(bookId, chapterIndex) ?: return "" to emptyList()
        val body = ch.content.orEmpty()
        if (body.isBlank()) return "" to emptyList()
        val paras = com.example.data.parser.TextSegmenter.splitParagraphs(body)
        val hash = com.example.data.local.ChapterContentFingerprint.compute(body).orEmpty()
        val plan = multiVoiceOrchestrator.prepareChapterPlan(
            bookId = bookId,
            rawTitle = ch.title,
            rawParagraphs = paras,
            chapterHash = hash,
            prefs = prefs.value
        )
        return hash to plan.utterances
    }

    fun setManualSpeakerOverride(
        bookId: String,
        chapterHash: String,
        segmentId: Int,
        roleId: String
    ) {
        if (chapterHash.isBlank()) return
        viewModelScope.launch {
            multiVoiceOrchestrator.setManualOverride(
                bookId = bookId,
                chapterHash = chapterHash,
                config = prefs.value.multiVoiceConfig,
                segmentId = segmentId,
                roleId = roleId
            )
            playbackController.invalidateMultiVoicePlanCache()
            _snackbarMessage.value = "已更新单句说话人"
        }
    }

    suspend fun loadPreviewChapterForCleanup(
        preferredBookId: String? = null,
        preferredChapterIndex: Int? = null
    ): Triple<String?, String, List<String>> {
        val targetBook = if (!preferredBookId.isNullOrBlank()) {
            repository.getBookById(preferredBookId)
        } else {
            books.value.firstOrNull { !it.id.startsWith("builtin_") } ?: books.value.firstOrNull()
        } ?: return Triple(null, "", emptyList())
        val chIdx = (preferredChapterIndex ?: targetBook.currentChapterIndex).coerceAtLeast(0)
        val ch = repository.loadChapterContent(targetBook.id, chIdx).getOrNull()
            ?: return Triple(targetBook.id, "", emptyList())
        val paras = com.example.data.parser.TextSegmenter.splitParagraphs(ch.content)
        return Triple(targetBook.id, ch.title, paras)
    }
}
