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

/** Default standalone base URL: OpenCode Console (pay-as-you-go) inference
 *  gateway. Chat completions live at `<base>/openai/v1/chat/completions`;
 *  Go subscribers use `https://opencode.ai/inference/go`. Generic
 *  OpenAI-compatible bases (e.g. `https://api.openai.com/v1`) also work —
 *  the direct client derives the path (see DirectLlmRepository). */
const val DEFAULT_LLM_BASE_URL = "https://opencode.ai/inference"
const val DEFAULT_LLM_MODEL = "gpt-5-nano"

data class AppSettings(
    val mode: AppMode = AppMode.Standalone,
    /** Standalone LLM API key (OpenCode Console `oc_sk_...` or a provider key).
     *  Stored in DataStore preferences (plaintext) in v1 — see README security notes. */
    val llmApiKey: String = "",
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
            llmBaseUrl = prefs[KEY_LLM_BASE].orEmpty().ifBlank { DEFAULT_LLM_BASE_URL },
            llmModel = prefs[KEY_LLM_MODEL].orEmpty().ifBlank { DEFAULT_LLM_MODEL },
            serverUrl = serverUrl,
            password = prefs[KEY_PASSWORD].orEmpty(),
            agentId = prefs[KEY_AGENT].orEmpty().ifBlank { "build" },
            modelRef = prefs[KEY_MODEL].orEmpty(),
            themeMode = runCatching { AppThemeMode.valueOf(prefs[KEY_THEME].orEmpty()) }
                .getOrElse { AppThemeMode.System },
        )
    }.stateIn(scope, SharingStarted.Eagerly, AppSettings(mode = AppMode.Demo))

    suspend fun save(transform: (AppSettings) -> AppSettings) {
        val next = transform(settings.value)
        store.edit { prefs ->
            prefs[KEY_MODE] = next.mode.name.lowercase()
            prefs[KEY_LLM_KEY] = next.llmApiKey
            prefs[KEY_LLM_BASE] = next.llmBaseUrl.trim()
            prefs[KEY_LLM_MODEL] = next.llmModel.trim()
            prefs[KEY_SERVER_URL] = next.serverUrl.trim()
            prefs[KEY_PASSWORD] = next.password
            prefs[KEY_DEMO_MODE] = next.mode == AppMode.Demo
            prefs[KEY_AGENT] = next.agentId
            prefs[KEY_MODEL] = next.modelRef
            prefs[KEY_THEME] = next.themeMode.name
        }
    }

    suspend fun setMode(mode: AppMode) = save { it.copy(mode = mode) }

    suspend fun setStandalone(baseUrl: String, apiKey: String, model: String) =
        save {
            it.copy(
                mode = AppMode.Standalone,
                llmBaseUrl = baseUrl.trim().ifBlank { DEFAULT_LLM_BASE_URL },
                llmApiKey = apiKey.trim(),
                llmModel = model.trim().ifBlank { DEFAULT_LLM_MODEL },
            )
        }

    suspend fun setServer(url: String, password: String) =
        save { it.copy(mode = AppMode.Server, serverUrl = url.trim(), password = password) }

    suspend fun setAgent(agentId: String) = save { it.copy(agentId = agentId) }
    suspend fun setModel(modelRef: String) = save { it.copy(modelRef = modelRef) }
    suspend fun setThemeMode(mode: AppThemeMode) = save { it.copy(themeMode = mode) }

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
    }
}
