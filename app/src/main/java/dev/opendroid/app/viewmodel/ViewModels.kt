package dev.opendroid.app.viewmodel

import android.app.Application
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.opendroid.app.AppContainer
import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.Updater
import dev.opendroid.app.data.notify.AgentNotifier
import dev.opendroid.app.data.remote.RemoteAgentRepository
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.data.tools.ToolApprovalGate
import dev.opendroid.app.data.tools.UserQuestionGate
import dev.opendroid.app.domain.AttachmentPart
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.ChatUiState
import dev.opendroid.app.domain.DiffFile
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.Reducer
import dev.opendroid.app.domain.ServerEvent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.ui.theme.AppThemeMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

data class PendingToolApproval(val name: String, val argsPreview: String)

/**
 * Bridges blocking tool-approval requests from the standalone repository
 * (background scope) to the chat UI (main thread). One pending approval at
 * a time: a new [approve] denies any previous waiter. [resolve] completes
 * the current waiter; timeout/cancellation denies and clears [pending].
 */
class ToolApprovalBus : ToolApprovalGate {
    val pending = MutableStateFlow<PendingToolApproval?>(null)

    private val lock = Any()
    private var current: CompletableDeferred<Boolean>? = null

    override suspend fun approve(toolName: String, argsPreview: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        synchronized(lock) {
            current?.takeIf { !it.isCompleted }?.complete(false)
            current = deferred
            pending.value = PendingToolApproval(toolName, argsPreview.take(800))
        }
        try {
            return withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { deferred.await() } ?: false
        } finally {
            synchronized(lock) {
                if (current === deferred) {
                    current = null
                    pending.value = null
                }
            }
        }
    }

    fun resolve(allowed: Boolean) {
        synchronized(lock) {
            val deferred = current
            current = null
            pending.value = null
            deferred?.complete(allowed)
        }
    }

    private companion object {
        const val APPROVAL_TIMEOUT_MS = 5 * 60 * 1000L
    }
}

data class PendingQuestion(val question: String, val options: List<String>)

class QuestionBus : UserQuestionGate {
    val pending = MutableStateFlow<PendingQuestion?>(null)

    private val lock = Any()
    private var deferred: CompletableDeferred<String?>? = null

    override suspend fun ask(question: String, options: List<String>): String? {
        val current = CompletableDeferred<String?>()
        synchronized(lock) {
            deferred?.takeIf { !it.isCompleted }?.complete(null)
            deferred = current
            pending.value = PendingQuestion(question, options.toList())
        }
        try {
            return withTimeoutOrNull(QUESTION_TIMEOUT_MS) { current.await() }
        } finally {
            synchronized(lock) {
                if (deferred === current) {
                    deferred = null
                    pending.value = null
                }
            }
        }
    }

    fun resolve(answer: String?) {
        synchronized(lock) {
            val waiter = deferred
            deferred = null
            pending.value = null
            waiter?.complete(answer)
        }
    }

    private companion object {
        const val QUESTION_TIMEOUT_MS = 10 * 60 * 1000L
    }
}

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
                loading = true,
                demoMode = repo === container.demoRepository,
                serverLabel = repo.label,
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

    private val _modelsLoading = MutableStateFlow(false)
    val modelsLoading: StateFlow<Boolean> = _modelsLoading.asStateFlow()

    private val _modelsError = MutableStateFlow<String?>(null)
    val modelsError: StateFlow<String?> = _modelsError.asStateFlow()

    /** (Re)fetch the model list from the active backend (Go `/models` in
     *  Standalone) and publish it to [models]. Returns the fetched list. */
    suspend fun refreshModels(): List<ModelItem> {
        _modelsLoading.value = true
        _modelsError.value = null
        return try {
            val fetched = repo.listModels()
            _models.value = fetched
            fetched
        } catch (e: Exception) {
            _modelsError.value = e.message
            throw e
        } finally {
            _modelsLoading.value = false
        }
    }

    private val _diff = MutableStateFlow<List<DiffFile>>(emptyList())
    val diff: StateFlow<List<DiffFile>> = _diff.asStateFlow()

    private val _pendingAttachments = MutableStateFlow<List<AttachmentPart>>(emptyList())
    val pendingAttachments: StateFlow<List<AttachmentPart>> = _pendingAttachments.asStateFlow()

    val pendingApproval: StateFlow<PendingToolApproval?> = container.toolApprovalBus.pending

    val pendingQuestion: StateFlow<PendingQuestion?> = container.questionBus.pending

    @Volatile
    private var wasBusy = false

    fun addPendingAttachments(attachments: List<AttachmentPart>) {
        if (attachments.isEmpty()) return
        _pendingAttachments.update { it + attachments }
    }

    fun addPendingAttachment(attachment: AttachmentPart) =
        addPendingAttachments(listOf(attachment))

    fun removePendingAttachment(attachment: AttachmentPart) {
        _pendingAttachments.update { list ->
            val index = list.indexOfFirst { it === attachment || it == attachment }
            if (index < 0) list else list.toMutableList().also { it.removeAt(index) }
        }
    }

    fun removePendingAttachment(id: String) {
        _pendingAttachments.update { list -> list.filterNot { it.id == id } }
    }

    fun removePendingAttachment(index: Int) {
        _pendingAttachments.update { list ->
            if (index !in list.indices) list else list.toMutableList().also { it.removeAt(index) }
        }
    }

    fun clearPendingAttachments() {
        _pendingAttachments.value = emptyList()
    }

    fun resolveApproval(allowed: Boolean) {
        container.toolApprovalBus.resolve(allowed)
    }

    fun answerQuestion(text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) container.questionBus.resolve(t)
    }

    private fun onBusyTransition(previous: Boolean, current: Boolean) {
        if (previous && !current && wasBusy) {
            wasBusy = false
            val success = _state.value.error == null
            AgentNotifier.notifyTaskDone(
                container.appContext,
                if (success) "Task finished" else "Task failed",
                success,
            )
        }
    }

    private fun drainPendingAttachments(): List<AttachmentPart> {
        var drained: List<AttachmentPart> = emptyList()
        _pendingAttachments.update { current ->
            drained = current
            emptyList()
        }
        return drained
    }

    private var repo: AgentRepository = container.demoRepository
    private var collectJob: kotlinx.coroutines.Job? = null
    private var lastRefetchTick = 0

    init {
        viewModelScope.launch {
            var previous = false
            snapshotFlow { _state.value.busy }.distinctUntilChanged().collect { current ->
                onBusyTransition(previous, current)
                previous = current
            }
        }
        viewModelScope.launch {
            var previous = false
            _state.map { it.busy }.distinctUntilChanged().collect { current ->
                onBusyTransition(previous, current)
                previous = current
            }
        }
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
                    if (after != before && !repo.isLocal) {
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
                connectionDetail = repo.label,
                agentId = settings.agentId,
                modelRef = settings.modelRef.ifBlank { settings.llmModel.ifBlank { it.modelRef } },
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
            try { refreshModels() } catch (_: Exception) { _models.value = emptyList() }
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
        val drained = drainPendingAttachments()
        if (trimmed.isEmpty() && drained.isEmpty()) return
        // Local backends (standalone/demo) store the user message themselves
        // and echo it as a message.updated event — no optimistic copy needed.
        // Remote: optimistic copy now, replaced by the server transcript on
        // the refetch that follows idle/server.connected.
        val optimistic = if (repo.isLocal) null else ChatMessage(
            id = "local-${UUID.randomUUID()}",
            kind = MessageKind.User, text = trimmed,
            timeCreated = System.currentTimeMillis(), finished = true,
        )
        wasBusy = true
        _state.update {
            it.copy(
                messages = if (optimistic != null) it.messages + optimistic else it.messages,
                busy = true, error = null,
            )
        }
        viewModelScope.launch {
            try {
                repo.promptWithAttachments(sessionID, trimmed, drained)
            } catch (e: Exception) {
                if (drained.isNotEmpty()) {
                    _pendingAttachments.update { drained + it }
                }
                _state.update {
                    it.copy(
                        busy = false, error = e.message,
                        messages = if (optimistic != null) {
                            it.messages.filterNot { m -> m.id == optimistic.id }
                        } else it.messages,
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
        viewModelScope.launch {
            runCatching { repo.switchModel(sessionID, modelRef) }
            // Standalone (Go): picking a model in chat also makes it the
            // default for new sessions, like opencode-cli.
            val settings = container.settings.settings.value
            if (settings.mode == dev.opendroid.app.domain.AppMode.Standalone) {
                val bareId = modelRef.substringAfterLast('/')
                runCatching { container.settings.setStandalone(settings.llmApiKey, bareId) }
            }
        }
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
        val models: List<ModelItem> = emptyList(),
        val modelsLoading: Boolean = false,
        val modelsError: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun saveServer(url: String, password: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                container.settings.setServer(url, password)
                _state.update { it.copy(busy = false, message = "Saved — connecting to your server…") }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun setMode(mode: dev.opendroid.app.domain.AppMode) {
        viewModelScope.launch { container.settings.setMode(mode) }
    }

    fun saveStandalone(apiKey: String, model: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                container.settings.setStandalone(apiKey, model)
                val effectiveModel = model.trim().ifBlank { container.settings.settings.value.llmModel }
                _state.update { state ->
                    val count = state.models.size
                    state.copy(
                        busy = false,
                        message = buildString {
                            append(
                                if (apiKey.isBlank()) "Saved. Add a key to activate Standalone (showing Demo until then)."
                                else "Saved — Standalone active",
                            )
                            append(" · model: $effectiveModel")
                            if (count > 0) append(" · $count models available")
                        },
                    )
                }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    /** Test the typed key/model without saving (GET Go /models); populates picker models on success. */
    fun testStandalone(apiKey: String, model: String) {
        viewModelScope.launch {
            _state.update {
                it.copy(busy = true, modelsLoading = true, error = null, modelsError = null, message = null)
            }
            try {
                val fetched = fetchGoModels(apiKey.trim(), model)
                val effectiveModel = model.trim().ifBlank { container.settings.settings.value.llmModel }
                _state.update {
                    it.copy(
                        busy = false,
                        modelsLoading = false,
                        models = fetched,
                        modelsError = null,
                        message = "Connected · ${fetched.size} models available · using $effectiveModel",
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(busy = false, modelsLoading = false, error = e.message, modelsError = e.message)
                }
            }
        }
    }

    fun loadGoModels(apiKey: String? = null) {
        val key = (apiKey ?: container.settings.settings.value.llmApiKey).trim()
        if (key.isBlank()) {
            _state.update {
                it.copy(modelsLoading = false, modelsError = "Paste your OpenCode Go API key first")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(modelsLoading = true, modelsError = null) }
            try {
                val fetched = fetchGoModels(key, container.settings.settings.value.llmModel)
                _state.update { it.copy(modelsLoading = false, models = fetched, modelsError = null) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(modelsLoading = false, modelsError = e.message ?: "Failed to load Go models")
                }
            }
        }
    }

    private suspend fun fetchGoModels(apiKey: String, model: String): List<ModelItem> {
        val stored = container.settings.settings.value
        val effectiveModel = model.trim().ifBlank { stored.llmModel }
        val probe = dev.opendroid.app.data.direct.DirectLlmRepository(
            context = container.applicationContext,
            settings = { stored.copy(llmApiKey = apiKey.trim(), llmModel = effectiveModel) },
        )
        probe.testConnection()
        return probe.listModels()
    }

    fun setTheme(mode: AppThemeMode) {
        viewModelScope.launch { container.settings.setThemeMode(mode) }
    }

    fun setAgent(agentId: String) {
        viewModelScope.launch { container.settings.setAgent(agentId) }
    }

    fun setToolsEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settings.setToolsEnabled(enabled) }
    }

    fun setToolsAutoApprove(autoApprove: Boolean) {
        viewModelScope.launch { container.settings.setToolsAutoApprove(autoApprove) }
    }

    fun setStartOnBoot(v: Boolean) {
        viewModelScope.launch { container.settings.setStartOnBoot(v) }
    }

    fun setSharedFolderUri(v: String) {
        viewModelScope.launch { container.settings.setSharedFolderUri(v) }
    }

    /** Test with the values currently typed in the form (no save needed). */
    fun testConnection(url: String, password: String) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            try {
                val probe = RemoteAgentRepository(
                    settings = {
                        AppSettings(
                            mode = dev.opendroid.app.domain.AppMode.Server,
                            serverUrl = url.trim(), password = password,
                        )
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
