package dev.opendroid.app

import android.app.Application
import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.demo.DemoAgentRepository
import dev.opendroid.app.data.remote.RemoteAgentRepository
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual DI container (no Hilt/KSP — see README "Architecture").
 *  Settings decide the active backend: Demo mode (default) until the user
 *  saves a server URL + password/token and turns Demo off. */
class AppContainer(application: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsRepository(application, scope)
    val demoRepository: AgentRepository = DemoAgentRepository(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    )
    val remoteRepository: RemoteAgentRepository =
        RemoteAgentRepository(settings = { settings.settings.value })

    fun repositoryFor(current: AppSettings): AgentRepository =
        if (current.demoMode || !current.hasServer) demoRepository else remoteRepository

    fun currentRepository(): AgentRepository = repositoryFor(settings.settings.value)
}

class OpenCodeApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
