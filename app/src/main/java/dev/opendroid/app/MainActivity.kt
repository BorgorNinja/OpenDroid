package dev.opendroid.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.opendroid.app.ui.screens.ChatScreen
import dev.opendroid.app.ui.screens.DiffScreen
import dev.opendroid.app.ui.screens.PromptViewerScreen
import dev.opendroid.app.ui.screens.SessionsScreen
import dev.opendroid.app.ui.screens.SettingsScreen
import dev.opendroid.app.ui.theme.OpenCodeTheme
import dev.opendroid.app.viewmodel.ChatViewModel
import dev.opendroid.app.viewmodel.SessionListViewModel
import dev.opendroid.app.viewmodel.SettingsViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as OpenCodeApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            OpenCodeTheme(mode = settings.themeMode) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppRoot(container = container)
                }
            }
        }
    }
}

/** Minimal route-stack navigation (sessions -> chat/diff/settings/prompt).
 *  Kept dependency-free for v1; swap for Navigation Compose when deep links
 *  or tab state arrive. Chat and Diff share one ChatViewModel per session. */
@Composable
private fun AppRoot(container: AppContainer) {
    var stack by remember { mutableStateOf(listOf("sessions")) }
    var titles by remember { mutableStateOf(mapOf<String, String>()) }

    fun push(route: String) { stack = stack + route }
    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1) { back() }

    val route = stack.last()
    when {
        route == "sessions" -> {
            val vm: SessionListViewModel = viewModel(factory = SessionListViewModel.factory(container))
            SessionsScreen(
                viewModel = vm,
                onOpenSession = { id, title ->
                    titles = titles + (id to title)
                    push("chat/$id")
                },
                onOpenSettings = { push("settings") },
            )
        }
        route == "settings" -> {
            val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
            SettingsScreen(
                viewModel = vm,
                onBack = { back() },
                onOpenPrompt = { push("prompt") },
            )
        }
        route == "prompt" -> {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            PromptViewerScreen(settings = settings, onBack = { back() })
        }
        route.startsWith("chat/") -> {
            val sessionID = route.removePrefix("chat/")
            val vm: ChatViewModel = viewModel(
                key = "chat-$sessionID",
                factory = ChatViewModel.factory(container, sessionID),
            )
            ChatScreen(
                viewModel = vm,
                title = titles[sessionID] ?: "Session",
                onBack = { back() },
                onOpenDiff = { push("diff/$sessionID") },
            )
        }
        route.startsWith("diff/") -> {
            val sessionID = route.removePrefix("diff/")
            val vm: ChatViewModel = viewModel(
                key = "chat-$sessionID",
                factory = ChatViewModel.factory(container, sessionID),
            )
            DiffScreen(viewModel = vm, onBack = { back() })
        }
    }
}
