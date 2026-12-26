package com.example

import android.app.Application
import com.example.agent.AgentConfigStore
import com.example.agent.BookAgentTools
import com.example.agent.BookSourceStore
import com.example.agent.DeepSeekAgentHarness
import com.example.agent.DomainHealthStore
import com.example.audio.TtsPlaybackController
import com.example.data.local.AppDatabase
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.McpApiClient
import com.example.data.repository.BookRepository

class AiAudioBookApp : Application() {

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

    lateinit var agentConfigStore: AgentConfigStore
        private set

    lateinit var bookSourceStore: BookSourceStore
        private set

    lateinit var domainHealthStore: DomainHealthStore
        private set

    lateinit var bookAgentTools: BookAgentTools
        private set

    lateinit var deepSeekAgentHarness: DeepSeekAgentHarness
        private set

    override fun onCreate() {
        super.onCreate()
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
        agentConfigStore = AgentConfigStore(this)
        bookSourceStore = BookSourceStore(this)
        domainHealthStore = DomainHealthStore(this)
        bookAgentTools = BookAgentTools(
            context = this,
            repository = repository,
            bookSourceStore = bookSourceStore,
            domainHealthStore = domainHealthStore,
            configStore = agentConfigStore
        )
        deepSeekAgentHarness = DeepSeekAgentHarness(
            configStore = agentConfigStore,
            tools = bookAgentTools,
            repository = repository
        )
    }
}
