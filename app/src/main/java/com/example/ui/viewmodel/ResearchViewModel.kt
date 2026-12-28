package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AiAudioBookApp
import com.example.data.research.ResearchAccount
import com.example.data.research.ResearchApi
import com.example.data.research.ResearchIntent
import com.example.data.research.ResearchSession
import com.example.data.research.ResearchState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class ResearchViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AiAudioBookApp
    private val active = MutableStateFlow(false)
    private val mutable = MutableStateFlow(0 to ResearchState(issue = "LOADING"))
    val state = mutable.asStateFlow()
    private var session: ResearchSession? = null
    private data class Connection(val account: ResearchAccount? = null, val issue: String? = null)

    init {
        val connection = app.preferences.preferencesFlow.map {
            val url = ResearchAccount.url(it.mcpServerUrl)
            when {
                it.mcpServerUrl.isBlank() -> Connection(issue = "UNCONFIGURED")
                url == null -> Connection(issue = "INVALID_ADDRESS")
                !it.isCloudApproved || it.deviceId.isBlank() -> Connection(issue = "AUTH")
                else -> Connection(account = ResearchAccount(url, it.deviceId.trim(), it.deviceToken.trim()))
            }
        }.distinctUntilChanged()
        viewModelScope.launch {
            var previous: Connection? = null
            var generation = 0
            connection.combine(active) { settings, visible -> settings to visible }
                .collectLatest { (settings, visible) ->
                    session = null
                    if (previous != settings) generation++
                    previous = settings
                    mutable.value = generation to ResearchState(issue = settings.issue,
                        busy = visible && settings.account != null)
                    if (visible && settings.account != null) coroutineScope {
                        val current = ResearchSession(this, settings.account, ResearchApi(app.mcpApiClient),
                            app.researchStore)
                        session = current
                        current.open()
                        current.state.collect { mutable.value = generation to it }
                    }
                }
        }
    }

    fun visible(value: Boolean) {
        if (!value) session = null
        active.value = value
    }
    fun create(intent: ResearchIntent) { session?.create(intent) }
    fun select(key: String) { session?.select(key) }
    fun control(action: String) { session?.control(action) }
    fun refresh() { session?.open() }
}
