package dev.opendroid.app

import android.app.Application
import android.content.Context
import dev.opendroid.app.data.AgentRepository
import dev.opendroid.app.data.demo.DemoAgentRepository
import dev.opendroid.app.data.direct.DirectLlmRepository
import dev.opendroid.app.data.notify.AgentNotifier
import dev.opendroid.app.data.remote.RemoteAgentRepository
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.data.settings.SettingsRepository
import dev.opendroid.app.domain.AppMode
import dev.opendroid.app.viewmodel.QuestionBus
import dev.opendroid.app.viewmodel.ToolApprovalBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual DI container (no Hilt/KSP — see README "Architecture").
 *  Settings decide the active backend:
 *  - Standalone (default): phone → LLM API directly with the user's key.
 *  - Server: phone → OpenCode server on a computer (tools execute there).
 *  - Demo: scripted offline agent.
 *  Incomplete modes (no key / no server URL) fall back to Demo content so
 *  the app is never a dead end. */
class AppContainer(application: Application) {
    val applicationContext = application.applicationContext
    val appContext: Context get() = applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsRepository(application, scope)
    val demoRepository: AgentRepository = DemoAgentRepository(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    )
    val toolApprovalBus = ToolApprovalBus()
    val questionBus = QuestionBus()
    val directRepository: DirectLlmRepository = DirectLlmRepository(
        context = applicationContext,
        settings = { settings.settings.value },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        approvalGate = toolApprovalBus,
        questionGate = questionBus,
    )

    val remoteRepository: RemoteAgentRepository =
        RemoteAgentRepository(settings = { settings.settings.value })

    init {
        AgentNotifier.init(applicationContext)
    }

    fun repositoryFor(current: AppSettings): AgentRepository = when (current.mode) {
        AppMode.Standalone -> if (current.hasLlmKey) directRepository else demoRepository
        AppMode.Server -> if (current.hasServer) remoteRepository else demoRepository
        AppMode.Demo -> demoRepository
    }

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
