package com.example

import android.app.Application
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
    }
}
