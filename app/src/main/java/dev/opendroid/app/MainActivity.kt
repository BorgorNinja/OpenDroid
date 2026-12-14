package dev.opendroid.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.opendroid.app.data.reporting.CrashReporter
import dev.opendroid.app.ui.screens.ChatScreen
import dev.opendroid.app.ui.screens.DiffScreen
import dev.opendroid.app.ui.screens.PromptViewerScreen
import dev.opendroid.app.ui.screens.SessionsScreen
import dev.opendroid.app.ui.screens.SettingsScreen
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.OpenCodeTheme
import dev.opendroid.app.viewmodel.ChatViewModel
import dev.opendroid.app.viewmodel.SessionListViewModel
import dev.opendroid.app.viewmodel.SettingsViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        runCatching { CrashReporter.install(applicationContext) }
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
    val hapticFeedback = LocalHapticFeedback.current
    val palette = LocalOcPalette.current
    val context = LocalContext.current
    var pendingCrash by remember {
        mutableStateOf(runCatching { CrashReporter.pendingReports(context).firstOrNull() }.getOrNull())
    }
    val pendingCrashTitle = remember(pendingCrash) {
        pendingCrash?.let { CrashReporter.titleForReportFile(it) }
    }

    val route = stack.last()
    AnimatedContent(
        targetState = route,
        transitionSpec = {
            (fadeIn() + slideInHorizontally { it / 3 }) togetherWith
                (fadeOut() + slideOutHorizontally { -it / 3 })
        },
        label = "appNavigation",
    ) { currentRoute ->
        when {
            currentRoute == "sessions" -> {
                val vm: SessionListViewModel =
                    viewModel(factory = SessionListViewModel.factory(container))
                SessionsScreen(
                    viewModel = vm,
                    onOpenSession = { id, title ->
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        titles = titles + (id to title)
                        push("chat/$id")
                    },
                    onOpenSettings = { push("settings") },
                )
            }
            currentRoute == "settings" -> {
                val vm: SettingsViewModel =
                    viewModel(factory = SettingsViewModel.factory(container))
                SettingsScreen(
                    viewModel = vm,
                    onBack = { back() },
                    onOpenPrompt = { push("prompt") },
                )
            }
            currentRoute == "prompt" -> {
                val settings by container.settings.settings.collectAsStateWithLifecycle()
                PromptViewerScreen(settings = settings, onBack = { back() })
            }
            currentRoute.startsWith("chat/") -> {
                val sessionID = currentRoute.removePrefix("chat/")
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
            currentRoute.startsWith("diff/") -> {
                val sessionID = currentRoute.removePrefix("diff/")
                val vm: ChatViewModel = viewModel(
                    key = "chat-$sessionID",
                    factory = ChatViewModel.factory(container, sessionID),
                )
                DiffScreen(viewModel = vm, onBack = { back() })
            }
        }
    }

    pendingCrash?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingCrash = null },
            title = { Text("OpenDroid crashed last launch", color = palette.textBase) },
            text = {
                Text(
                    text = pendingCrashTitle.orEmpty() +
                        "\n\nSend the crash report to GitHub Issues? It includes device model, " +
                        "Android/app versions and the stack trace — no API keys.",
                    color = palette.textMuted,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(
                                        CrashReporter.buildGitHubIssueUrl(
                                            pendingCrashTitle.orEmpty(),
                                            file.readText(),
                                        ),
                                    ),
                                ),
                            )
                        }.onSuccess { CrashReporter.clearReport(file) }
                        pendingCrash = null
                    },
                ) { Text("Send report") }
            },
            dismissButton = {
                TextButton(onClick = { pendingCrash = null }) { Text("Not now") }
            },
        )
    }
}
