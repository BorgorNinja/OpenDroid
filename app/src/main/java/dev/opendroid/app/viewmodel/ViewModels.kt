package dev.opendroid.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.opendroid.app.AppContainer
import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.Updater
import dev.opendroid.app.data.remote.RemoteAgentRepository
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.ChatUiState
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.Reducer
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.ui.theme.AppThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

class SessionListViewModel(
    private val container: AppContainer,
) : ViewModel() {

    data class UiState(
        val sessions: List<SessionItem> = emptyList(),
        val loading: Boolean = true,
        val error: String? = null,
        val demoMode: Boolean = true,
        val serverLabel: String = "",
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.settings.settings.collect { refreshNow(it) }
        }
    }

    suspend fun refreshNow(settings: AppSettings) {
        val repo = container.repositoryFor(settings)
        _state.update {
            it.copy(
                loading = true, demoMode = settings.demoMode || !settings.hasServer,
                serverLabel = if (settings.demoMode || !settings.hasServer) "Demo mode" else settings.serverUrl,
            )
        }
        try {
            val sessions = repo.listSessions()
            _state.update { it.copy(sessions = sessions, loading = false, error = null) }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.message ?: "Failed to load sessions") }
        }
    }

    fun refresh() = viewModelScope.launch { refreshNow(container.settings.settings.value) }

    fun createSession(onCreated: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val settings = container.settings.settings.value
                val created = container.repositoryFor(settings)
                    .createSession(title = null, agentId = settings.agentId)
                refreshNow(settings)
                onCreated(created.id)
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message) }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SessionListViewModel(container) as T
            }
    }
}

class ChatViewModel(
    private val container: AppContainer,
    private val sessionID: String,
) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private val _models = MutableStateFlow<List<ModelItem>>(emptyList())
    val models: StateFlow<List<ModelItem>> = _models.asStateFlow()

    private val _diff = MutableStateFlow<List<DiffFile>>(emptyList())
    val diff: StateFlow<List<DiffFile>> = _diff.asStateFlow()

    private var repo: AgentRepository = container.demoRepository
    private var collectJob: kotlinx.coroutines.Job? = null
    private var lastRefetchTick = 0

    init {
        viewModelScope.launch {
            container.settings.settings.collect { settings ->
                val newRepo = container.repositoryFor(settings)
                if (newRepo !== repo || collectJob == null) {
                    repo = newRepo
                    _state.update {
                        it.copy(
                            agentId = settings.agentId,
                            modelRef = settings.modelRef.ifBlank { null },
                        )
                    }
                    startCollecting()
                    loadAll()
                }
            }
        }
    }

    private fun startCollecting() {
        collectJob?.cancel()
        collectJob = viewModelScope.launch {
            try {
                repo.events().collect { event ->
                    if (event.sessionID != null && event.sessionID != sessionID) return@collect
                    val before = _state.value.refetchTick
                    _state.update { Reducer.applyEvent(it, event) }
                    val after = _state.value.refetchTick
                    // Server is authoritative: resync on server.connected / idle
                    // (demo mode keeps the streamed transcript instead).
                    if (after != before && _state.value.connection != dev.opendroid.app.domain.ConnectionState.Demo) {
                        lastRefetchTick = after
                        refetchMessages()
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message) }
            }
        }
    }

    private suspend fun loadAll() {
        val settings = container.settings.settings.value
        _state.update {
            it.copy(
                connection = if (repo === container.demoRepository) {
                    dev.opendroid.app.domain.ConnectionState.Demo
                } else {
                    dev.opendroid.app.domain.ConnectionState.Connecting
                },
                connectionDetail = if (repo === container.demoRepository) "Demo mode" else settings.serverUrl,
                agentId = settings.agentId,
                modelRef = settings.modelRef.ifBlank { it.modelRef },
            )
        }
        try {
            val messages = repo.fetchMessages(sessionID)
            _state.update {
                Reducer.applyMessages(it, messages).copy(
                    connection = if (repo === container.demoRepository) {
                        dev.opendroid.app.domain.ConnectionState.Demo
                    } else {
                        dev.opendroid.app.domain.ConnectionState.Connected
                    },
                )
            }
            try {
                val perms = repo.fetchPermissions(sessionID)
                var next = _state.value
                perms.forEach { next = Reducer.addPermission(next, it) }
                _state.value = next
            } catch (_: Exception) { /* permissions are best-effort on load */ }
            try { _models.value = repo.listModels() } catch (_: Exception) { _models.value = emptyList() }
            try { _diff.value = repo.fetchDiff(sessionID) } catch (_: Exception) { _diff.value = emptyList() }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    connection = dev.opendroid.app.domain.ConnectionState.Disconnected,
                    connectionDetail = e.message,
                    error = e.message,
                )
            }
        }
    }

    private fun refetchMessages() {
        viewModelScope.launch {
            try {
                val messages = repo.fetchMessages(sessionID)
                _state.update { Reducer.applyMessages(it, messages) }
            } catch (_: Exception) { /* keep streamed state on transient errors */ }
        }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val optimistic = ChatMessage(
            id = "local-${UUID.randomUUID()}",
            kind = MessageKind.User, text = trimmed,
            timeCreated = System.currentTimeMillis(), finished = true,
        )
        _state.update { it.copy(messages = it.messages + optimistic, busy = true, error = null) }
        viewModelScope.launch {
            try {
                repo.sendPrompt(sessionID, trimmed)
                // Remote: the delivered user message arrives via refetch on
                // idle/connected; demo: the repo stores its own copy, and demo
                // mode skips refetch — drop the optimistic twin then.
                if (repo === container.demoRepository) {
                    _state.update { st ->
                        st.copy(messages = st.messages.filterNot { it.id == optimistic.id })
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = false, error = e.message,
                        messages = it.messages.filterNot { m -> m.id == optimistic.id },
                    )
                }
            }
        }
    }

    fun interrupt() {
        _state.update { it.copy(busy = false) }
        viewModelScope.launch { runCatching { repo.interrupt(sessionID) } }
    }

    fun replyPermission(requestID: String, decision: String) {
        _state.update { Reducer.removePermission(it, requestID) }
        viewModelScope.launch {
            try {
                repo.replyPermission(sessionID, requestID, decision)
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message) }
            }
        }
    }

    fun selectAgent(agentId: String) {
        _state.update { it.copy(agentId = agentId) }
        viewModelScope.launch { runCatching { repo.switchAgent(sessionID, agentId) } }
    }

    fun selectModel(modelRef: String) {
        _state.update { it.copy(modelRef = modelRef) }
        viewModelScope.launch { runCatching { repo.switchModel(sessionID, modelRef) } }
    }

    fun refreshDiff() {
        viewModelScope.launch {
            try { _diff.value = repo.fetchDiff(sessionID) } catch (_: Exception) { }
        }
    }

    companion object {
        fun factory(container: AppContainer, sessionID: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    ChatViewModel(container, sessionID) as T
            }
    }
}

class SettingsViewModel(
    private val container: AppContainer,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = container.settings.settings

    data class UiState(
        val busy: Boolean = false,
        val message: String? = null,
        val error: String? = null,
        val update: Updater.ReleaseInfo? = null,
        val downloadedApk: File? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun saveServer(url: String, password: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                container.settings.setServer(url, password)
                _state.update { it.copy(busy = false, message = "Saved. Demo mode off — reconnecting…") }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun setDemoMode(enabled: Boolean) {
        viewModelScope.launch { container.settings.setDemoMode(enabled) }
    }

    fun setTheme(mode: AppThemeMode) {
        viewModelScope.launch { container.settings.setThemeMode(mode) }
    }

    fun setAgent(agentId: String) {
        viewModelScope.launch { container.settings.setAgent(agentId) }
    }

    /** Test with the values currently typed in the form (no save needed). */
    fun testConnection(url: String, password: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                val probe = RemoteAgentRepository(
                    settings = {
                        AppSettings(serverUrl = url.trim(), password = password, demoMode = false)
                    }
                )
                val summary = probe.testConnection()
                _state.update { it.copy(busy = false, message = summary) }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun redeemPairing(input: String, fallbackBase: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                val (origin, token) = container.remoteRepository.redeemPairing(input, fallbackBase)
                container.settings.setServer(origin, token)
                _state.update { it.copy(busy = false, message = "Paired with $origin") }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun checkForUpdate(currentVersion: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                val info = Updater.checkLatest(currentVersion)
                _state.update {
                    it.copy(
                        busy = false, update = info,
                        message = if (info.isNewer) "OpenDroid ${info.versionName} is available" else "You're on the latest version (${info.tag})",
                    )
                }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun downloadUpdate(context: android.content.Context) {
        val url = _state.value.update?.apkUrl ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = "Downloading update…") }
            try {
                val apk = Updater.downloadApk(context, url)
                _state.update { it.copy(busy = false, downloadedApk = apk, message = "Downloaded — tap Install") }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SettingsViewModel(container) as T
            }
    }
}

/** Helper so MainActivity can grab the container from the Application. */
fun Application.appContainer(): AppContainer =
    (this as dev.opendroid.app.OpenCodeApp).container

/** Keep the generic ServerEvent import referenced for documentation tooling. */
@Suppress("unused")
private val eventTypeMarker: ServerEvent? = null
