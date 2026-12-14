package dev.opendroid.app.data.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.opendroid.app.domain.AppMode
import dev.opendroid.app.ui.theme.AppThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private val Context.dataStore by preferencesDataStore(name = "opendroid_settings")

/** Fixed OpenCode-Go standalone endpoint. OpenDroid standalone mode is
 *  OpenCode-Go-only: this endpoint is not user-configurable anywhere, and
 *  any previously stored base URL is discarded on load. */
const val GO_LLM_BASE_URL = "https://opencode.ai/inference/go/openai/v1"
const val DEFAULT_LLM_BASE_URL = GO_LLM_BASE_URL
const val DEFAULT_LLM_MODEL = "deepseek-v4.1-flash"

data class AppSettings(
    val mode: AppMode = AppMode.Standalone,
    /** Standalone OpenCode-Go LLM API key.
     *  Stored in DataStore preferences (plaintext) in v1 — see README security notes. */
    val llmApiKey: String = "",
    /** Fixed OpenCode-Go endpoint ([GO_LLM_BASE_URL]); always [DEFAULT_LLM_BASE_URL], never user-configured. */
    val llmBaseUrl: String = DEFAULT_LLM_BASE_URL,
    val llmModel: String = DEFAULT_LLM_MODEL,
    /** Base URL of a running OpenCode server, e.g. http://192.168.1.10:4096 or a Tailscale/https URL. */
    val serverUrl: String = "",
    /** `OPENCODE_PASSWORD` / service password. Sent as HTTP Basic `opencode:<password>`. */
    val password: String = "",
    val agentId: String = "build",
    /** "provider/model" or empty for the server's default model (Server mode). */
    val modelRef: String = "",
    val themeMode: AppThemeMode = AppThemeMode.System,
    /** On-device tools (files/shell/search/web) in Standalone mode. */
    val toolsEnabled: Boolean = true,
    /** When true, tool writes/edits/commands run without asking first. */
    val toolsAutoApprove: Boolean = false,
    val startOnBoot: Boolean = false,
    val sharedFolderUri: String = "",
) {
    val hasServer: Boolean get() = serverUrl.isNotBlank()
    val hasLlmKey: Boolean get() = llmApiKey.isNotBlank()

    /** Back-compat for older callers: true when the effective backend is Demo. */
    val demoMode: Boolean get() = mode == AppMode.Demo
}

class SettingsRepository(context: Context, scope: CoroutineScope) {

    private val store = context.applicationContext.dataStore

    val settings: StateFlow<AppSettings> = store.data.map { prefs ->
        val llmKey = prefs[KEY_LLM_KEY].orEmpty()
        val serverUrl = prefs[KEY_SERVER_URL].orEmpty()
        // Migration from v0.1.0 prefs (demo_mode boolean, no mode/llm keys):
        //  server configured + demo off -> Server;  key present -> Standalone;
        //  otherwise Demo content until the user picks Standalone in Settings.
        val legacyDemo = prefs[KEY_DEMO_MODE] ?: true
        val mode = when (prefs[KEY_MODE].orEmpty()) {
            "standalone" -> AppMode.Standalone
            "server" -> AppMode.Server
            "demo" -> AppMode.Demo
            else -> when {
                !legacyDemo && serverUrl.isNotBlank() -> AppMode.Server
                llmKey.isNotBlank() -> AppMode.Standalone
                prefs.contains(KEY_MODE) -> AppMode.Standalone
                else -> AppMode.Demo
            }
        }
        AppSettings(
            mode = mode,
            llmApiKey = llmKey,
            // Migration: Go-only fixed endpoint. Any legacy KEY_LLM_BASE value
            // (old pay-as-you-go/generic URL) is intentionally not read here
            // and is discarded; the exposed value is always GO_LLM_BASE_URL.
            llmBaseUrl = GO_LLM_BASE_URL,
            llmModel = prefs[KEY_LLM_MODEL].orEmpty().ifBlank { DEFAULT_LLM_MODEL },
            serverUrl = serverUrl,
            password = prefs[KEY_PASSWORD].orEmpty(),
            agentId = prefs[KEY_AGENT].orEmpty().ifBlank { "build" },
            modelRef = prefs[KEY_MODEL].orEmpty(),
            themeMode = runCatching { AppThemeMode.valueOf(prefs[KEY_THEME].orEmpty()) }
                .getOrElse { AppThemeMode.System },
            toolsEnabled = prefs[KEY_TOOLS_ENABLED] ?: true,
            toolsAutoApprove = prefs[KEY_TOOLS_AUTO_APPROVE] ?: false,
            startOnBoot = prefs[KEY_START_ON_BOOT] ?: false,
            sharedFolderUri = prefs[KEY_SHARED_FOLDER_URI].orEmpty(),
        )
    }.stateIn(scope, SharingStarted.Eagerly, AppSettings(mode = AppMode.Demo))

    suspend fun save(transform: (AppSettings) -> AppSettings) {
        val next = transform(settings.value)
        store.edit { prefs ->
            prefs[KEY_MODE] = next.mode.name.lowercase()
            prefs[KEY_LLM_KEY] = next.llmApiKey
            // Fixed Go endpoint: never persist a caller-supplied base URL.
            prefs[KEY_LLM_BASE] = GO_LLM_BASE_URL
            prefs[KEY_LLM_MODEL] = next.llmModel.trim()
            prefs[KEY_SERVER_URL] = next.serverUrl.trim()
            prefs[KEY_PASSWORD] = next.password
            prefs[KEY_DEMO_MODE] = next.mode == AppMode.Demo
            prefs[KEY_AGENT] = next.agentId
            prefs[KEY_MODEL] = next.modelRef
            prefs[KEY_THEME] = next.themeMode.name
            prefs[KEY_TOOLS_ENABLED] = next.toolsEnabled
            prefs[KEY_TOOLS_AUTO_APPROVE] = next.toolsAutoApprove
            prefs[KEY_START_ON_BOOT] = next.startOnBoot
            prefs[KEY_SHARED_FOLDER_URI] = next.sharedFolderUri
        }
    }

    suspend fun setMode(mode: AppMode) = save { it.copy(mode = mode) }

    /** Enables Standalone (OpenCode-Go-only) with the fixed [GO_LLM_BASE_URL] endpoint. */
    suspend fun setStandalone(apiKey: String, model: String) =
        save {
            it.copy(
                mode = AppMode.Standalone,
                llmBaseUrl = GO_LLM_BASE_URL,
                llmApiKey = apiKey.trim(),
                llmModel = model.trim().ifBlank { DEFAULT_LLM_MODEL },
            )
        }

    suspend fun setServer(url: String, password: String) =
        save { it.copy(mode = AppMode.Server, serverUrl = url.trim(), password = password) }

    suspend fun setAgent(agentId: String) = save { it.copy(agentId = agentId) }
    suspend fun setModel(modelRef: String) = save { it.copy(modelRef = modelRef) }
    suspend fun setThemeMode(mode: AppThemeMode) = save { it.copy(themeMode = mode) }
    suspend fun setToolsEnabled(enabled: Boolean) = save { it.copy(toolsEnabled = enabled) }
    suspend fun setToolsAutoApprove(autoApprove: Boolean) = save { it.copy(toolsAutoApprove = autoApprove) }
    suspend fun setStartOnBoot(enabled: Boolean) = save { it.copy(startOnBoot = enabled) }
    suspend fun setSharedFolderUri(uri: String) = save { it.copy(sharedFolderUri = uri) }

    private companion object {
        val KEY_MODE = stringPreferencesKey("mode")
        val KEY_LLM_KEY = stringPreferencesKey("llm_api_key")
        val KEY_LLM_BASE = stringPreferencesKey("llm_base_url")
        val KEY_LLM_MODEL = stringPreferencesKey("llm_model")
        val KEY_SERVER_URL = stringPreferencesKey("server_url")
        val KEY_PASSWORD = stringPreferencesKey("password")
        val KEY_DEMO_MODE = booleanPreferencesKey("demo_mode")
        val KEY_AGENT = stringPreferencesKey("agent_id")
        val KEY_MODEL = stringPreferencesKey("model_ref")
        val KEY_THEME = stringPreferencesKey("theme_mode")
        val KEY_TOOLS_ENABLED = booleanPreferencesKey("tools_enabled")
        val KEY_TOOLS_AUTO_APPROVE = booleanPreferencesKey("tools_auto_approve")
        val KEY_START_ON_BOOT = booleanPreferencesKey("start_on_boot")
        val KEY_SHARED_FOLDER_URI = stringPreferencesKey("shared_folder_uri")
    }
}
