package dev.opendroid.app.data.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.opendroid.app.ui.theme.AppThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private val Context.dataStore by preferencesDataStore(name = "opendroid_settings")

data class AppSettings(
    /** Base URL of a running OpenCode server, e.g. http://192.168.1.10:4096 or a Tailscale/https URL. */
    val serverUrl: String = "",
    /** `OPENCODE_PASSWORD` / service password. Sent as HTTP Basic `opencode:<password>`.
     *  Stored in DataStore preferences (plaintext) in v1 — see README security notes. */
    val password: String = "",
    /** Standalone scripted agent; default ON until a server is configured + tested. */
    val demoMode: Boolean = true,
    val agentId: String = "build",
    /** "provider/model" or empty for the server's default model. */
    val modelRef: String = "",
    val themeMode: AppThemeMode = AppThemeMode.System,
) {
    val hasServer: Boolean get() = serverUrl.isNotBlank()
}

class SettingsRepository(context: Context, scope: CoroutineScope) {

    private val store = context.applicationContext.dataStore

    val settings: StateFlow<AppSettings> = store.data.map { prefs ->
        AppSettings(
            serverUrl = prefs[KEY_SERVER_URL].orEmpty(),
            password = prefs[KEY_PASSWORD].orEmpty(),
            demoMode = prefs[KEY_DEMO_MODE] ?: true,
            agentId = prefs[KEY_AGENT].orEmpty().ifBlank { "build" },
            modelRef = prefs[KEY_MODEL].orEmpty(),
            themeMode = runCatching { AppThemeMode.valueOf(prefs[KEY_THEME].orEmpty()) }
                .getOrElse { AppThemeMode.System },
        )
    }.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    suspend fun save(transform: (AppSettings) -> AppSettings) {
        val next = transform(settings.value)
        store.edit { prefs ->
            prefs[KEY_SERVER_URL] = next.serverUrl.trim()
            prefs[KEY_PASSWORD] = next.password
            prefs[KEY_DEMO_MODE] = next.demoMode
            prefs[KEY_AGENT] = next.agentId
            prefs[KEY_MODEL] = next.modelRef
            prefs[KEY_THEME] = next.themeMode.name
        }
    }

    suspend fun setDemoMode(enabled: Boolean) = save { it.copy(demoMode = enabled) }
    suspend fun setServer(url: String, password: String) =
        save { it.copy(serverUrl = url.trim(), password = password, demoMode = false) }
    suspend fun setAgent(agentId: String) = save { it.copy(agentId = agentId) }
    suspend fun setModel(modelRef: String) = save { it.copy(modelRef = modelRef) }
    suspend fun setThemeMode(mode: AppThemeMode) = save { it.copy(themeMode = mode) }

    private companion object {
        val KEY_SERVER_URL = stringPreferencesKey("server_url")
        val KEY_PASSWORD = stringPreferencesKey("password")
        val KEY_DEMO_MODE = booleanPreferencesKey("demo_mode")
        val KEY_AGENT = stringPreferencesKey("agent_id")
        val KEY_MODEL = stringPreferencesKey("model_ref")
        val KEY_THEME = stringPreferencesKey("theme_mode")
    }
}
