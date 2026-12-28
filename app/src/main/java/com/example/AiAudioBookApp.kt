package com.example

import android.app.Application
import com.example.agent.AgentConfigStore
import com.example.agent.BookAgentTools
import com.example.agent.BookSourceStore
import com.example.agent.DeepSeekAgentHarness
import com.example.agent.DomainHealthStore
import com.example.audio.TtsPlaybackController
import com.example.audio.multivoice.AiProviderAuth
import com.example.audio.multivoice.AiSpeakerAttributionClient
import com.example.audio.multivoice.MultiVoiceChapterPlanner
import com.example.audio.multivoice.MultiVoiceOrchestrator
import com.example.audio.offline.OfflineAudioManager
import com.example.data.local.AppDatabase
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.research.ResearchStore
import java.io.File
import com.example.data.repository.BookRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AiAudioBookApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: AppDatabase
        private set

    lateinit var preferences: UserPreferencesRepository
        private set

    lateinit var mcpApiClient: McpApiClient
        private set

    lateinit var repository: BookRepository
        private set

    lateinit var playbackController: TtsPlaybackController
        private set

    lateinit var offlineAudioManager: OfflineAudioManager
        private set

    lateinit var multiVoiceOrchestrator: MultiVoiceOrchestrator
        private set

    internal val researchStore by lazy {
        ResearchStore(File(noBackupFilesDir, "research"), mcpApiClient.gson)
    }

    val agentConfigStore: AgentConfigStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgentConfigStore(this)
    }

    val bookSourceStore: BookSourceStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BookSourceStore(this)
    }

    val domainHealthStore: DomainHealthStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DomainHealthStore(this)
    }

    val bookAgentTools: BookAgentTools by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BookAgentTools(
            context = this,
            repository = repository,
            bookSourceStore = bookSourceStore,
            domainHealthStore = domainHealthStore,
            configStore = agentConfigStore
        )
    }

    val deepSeekAgentHarness: DeepSeekAgentHarness by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DeepSeekAgentHarness(
            configStore = agentConfigStore,
            tools = bookAgentTools,
            repository = repository
        )
    }

    override fun onCreate() {
        super.onCreate()
        // The speech service must not start another Room, DataStore, player or download queue.
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else runCatching {
            java.io.File("/proc/self/cmdline").readText().substringBefore(0.toChar())
        }.getOrNull()
        if (process == "$packageName:neural") return
        if (BuildConfig.PERF_HARNESS_ENABLED) {
            com.example.perf.ColdAnimPerfCollector.onProcessCreate(this)
        }
        database = AppDatabase.getInstance(this)
        preferences = UserPreferencesRepository(this)
        mcpApiClient = McpApiClient()
        repository = BookRepository(
            context = this,
            database = database,
            preferences = preferences,
            mcpClient = mcpApiClient
        )
        playbackController = TtsPlaybackController(
            context = this,
            repository = repository
        )
        repository.onBookContentChangedListener = { bookId ->
            playbackController.invalidateBookProgressCache(bookId)
        }
        // Eagerly wire OfflineAudioManager & MultiVoiceOrchestrator at Application cold start
        multiVoiceOrchestrator = MultiVoiceOrchestrator(
            multiVoiceDao = database.multiVoiceDao(),
            aiClient = AiSpeakerAttributionClient(
                authProvider = {
                    val cfg = runCatching { agentConfigStore.config.value }.getOrNull() ?: return@AiSpeakerAttributionClient null
                    val key = cfg.apiKey.trim()
                    if (key.isEmpty()) null else AiProviderAuth(cfg.baseUrl.trim(), key, cfg.model.trim())
                }
            )
        )
        offlineAudioManager = OfflineAudioManager(
            context = this,
            database = database,
            preferences = preferences,
            chunkSynthesizer = { chunk, voiceId, prefs ->
                playbackController.engineManager.synthesizeChunkForOffline(chunk, voiceId, prefs)
            },
            chapterContentLoader = { bookId, chIdx ->
                repository.loadChapterContent(bookId, chIdx)
            }
        ).also { mgr ->
            mgr.multiVoicePlanHook = { bookId, _, rawTitle, rawParas, prefs ->
                if (!prefs.multiVoiceConfig.isEnabledForBook(bookId)) {
                    Triple(emptyList(), emptyMap(), null)
                } else {
                    val hash = ChapterContentFingerprint.computeFromParagraphs(rawParas).orEmpty()
                    val mv = multiVoiceOrchestrator.prepareChapterPlan(bookId, rawTitle, rawParas, hash, prefs)
                    MultiVoiceChapterPlanner.toOfflineHookPayload(mv.chunks, prefs.edgeTtsRatePercent)
                }
            }
            mgr.multiVoiceSignatureProvider = { bookId, _, rawTitle, rawParas, prefs ->
                if (!prefs.multiVoiceConfig.isEnabledForBook(bookId)) {
                    ""
                } else {
                    val hash = ChapterContentFingerprint.computeFromParagraphs(rawParas).orEmpty()
                    multiVoiceOrchestrator.computeEffectiveMultiVoiceSignature(bookId, rawTitle, rawParas, hash, prefs)
                }
            }
        }
        playbackController.offlineAudioManager = offlineAudioManager
        playbackController.multiVoiceOrchestrator = multiVoiceOrchestrator
        appScope.launch {
            offlineAudioManager.recoverAfterRestart(autoResume = true)
        }
        appScope.launch {
            // Warm lightweight JSON stores off the main thread so Agent screen opens instantaneously
            runCatching {
                agentConfigStore
                bookSourceStore
                domainHealthStore
            }
        }
    }
}
