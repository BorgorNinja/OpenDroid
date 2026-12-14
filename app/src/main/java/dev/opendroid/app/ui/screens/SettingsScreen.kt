package dev.opendroid.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opendroid.app.BuildConfig
import dev.opendroid.app.data.Updater
import dev.opendroid.app.data.reporting.CrashReporter
import dev.opendroid.app.data.reporting.DiagLog
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.data.tools.DebianEnv
import dev.opendroid.app.data.tools.Workspace
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.AppMode
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.Prompts
import dev.opendroid.app.ui.theme.AppThemeMode
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MonoStyle
import dev.opendroid.app.viewmodel.SettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenPrompt: () -> Unit,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val palette = LocalOcPalette.current
    val context = LocalContext.current

    var url by remember(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var password by remember(settings.password) { mutableStateOf(settings.password) }
    var pairing by remember { mutableStateOf("") }
    var llmKey by remember(settings.llmApiKey) { mutableStateOf(settings.llmApiKey) }
    var selectedModel by remember(settings.llmModel) { mutableStateOf(settings.llmModel) }
    var showModelSheet by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    val sharedFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            viewModel.setSharedFolderUri(uri.toString())
        }
    }

    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", color = palette.textBase) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = palette.textBase)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.bgBase),
            )
        },
        containerColor = palette.bgBase,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // ---- Mode ------------------------------------------------------
            SectionTitle("How OpenDroid runs")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppMode.entries.forEach { mode ->
                    val selected = settings.mode == mode
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) palette.bgBase else palette.textMuted,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (selected) palette.accent else palette.layer2)
                            .clickable { viewModel.setMode(mode) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            when (settings.mode) {
                AppMode.Standalone -> {
                    val selectedGoModel = ui.models.firstOrNull {
                        it.id == selectedModel || it.ref == selectedModel
                    }
                    val selectedDisplay = selectedGoModel?.label
                        ?: selectedModel.ifBlank { settings.llmModel }.ifBlank { "No model selected" }
                    val selectedSubId = selectedGoModel?.id?.takeIf { it != selectedDisplay }
                    Text(
                        "Runs entirely on your phone — no computer, no pairing. Paste your OpenCode Go API key " +
                            "(opencode.ai/console → Go → Personal API keys, looks like `oc_sk_…`), " +
                            "pick a model from your Go plan, done. Standalone is OpenCode-Go-only with fixed " +
                            "endpoints — there is no endpoint to configure.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                    )
                    OutlinedTextField(
                        value = llmKey,
                        onValueChange = { llmKey = it },
                        label = { Text("API key") },
                        placeholder = { Text("oc_sk_…") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.large)
                            .background(palette.layer1)
                            .border(1.dp, palette.border, MaterialTheme.shapes.large)
                            .clickable {
                                if (ui.models.isEmpty() && !ui.modelsLoading && ui.modelsError == null && llmKey.isNotBlank()) {
                                    viewModel.loadGoModels(apiKey = llmKey)
                                }
                                showModelSheet = true
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "MODEL",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textFaint,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                selectedDisplay,
                                style = MonoStyle,
                                color = palette.textBase,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (selectedSubId != null) {
                                Text(
                                    selectedSubId,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = palette.textFaint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Change",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.accent,
                        )
                    }
                    when {
                        ui.modelsLoading -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = palette.accent,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Loading models…",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted,
                            )
                        }
                        ui.modelsError != null -> {
                            Text(
                                ui.modelsError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.danger,
                            )
                            Button(
                                onClick = { viewModel.loadGoModels(apiKey = llmKey) },
                                enabled = !ui.busy && llmKey.isNotBlank(),
                            ) { Text("Retry") }
                        }
                        ui.models.isNotEmpty() -> Text(
                            "${ui.models.size} models available on your Go plan",
                            style = MonoStyle,
                            color = palette.textFaint,
                        )
                        else -> Text(
                            "Paste your key and tap Load models",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textFaint,
                        )
                    }
                    Button(
                        onClick = { viewModel.loadGoModels(apiKey = llmKey) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !ui.busy && !ui.modelsLoading && llmKey.isNotBlank(),
                    ) { Text("Load models") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                val model = selectedModel.ifBlank { settings.llmModel }
                                viewModel.saveStandalone(apiKey = llmKey, model = model)
                                viewModel.loadGoModels(apiKey = llmKey)
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Save & use standalone") }
                        Button(
                            onClick = {
                                val model = selectedModel.ifBlank { settings.llmModel }
                                viewModel.testStandalone(apiKey = llmKey, model = model)
                                viewModel.loadGoModels(apiKey = llmKey)
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Test key") }
                    }
                    Text(
                        "Chats are saved on this device only. On-device tools (files, shell, web) run in the app sandbox below; writes and commands ask first unless auto-approved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textFaint,
                    )
                    SectionTitle("Tools (on-device)")
                    SettingSwitchRow(
                        title = "Tools enabled",
                        subtitle = "Allow the model to use on-device file, shell, search and web tools",
                        checked = settings.toolsEnabled,
                        onCheckedChange = { viewModel.setToolsEnabled(it) },
                    )
                    SettingSwitchRow(
                        title = "Auto-approve writes & commands",
                        subtitle = "Off = file writes, edits and shell commands ask first (reads/search/web are always allowed)",
                        checked = settings.toolsAutoApprove,
                        onCheckedChange = { viewModel.setToolsAutoApprove(it) },
                    )
                    SettingSwitchRow(
                        title = "Start on boot",
                        subtitle = "Launches a small background service after reboot so the agent is ready and can post task notifications. Android may still delay autostart for freshly installed apps.",
                        checked = settings.startOnBoot,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                viewModel.setStartOnBoot(true)
                            } else {
                                viewModel.setStartOnBoot(false)
                            }
                        },
                    )
                    val sharedFolderLabel = settings.sharedFolderUri.takeIf { it.isNotBlank() }?.let { stored ->
                        runCatching {
                            val treeUri = Uri.parse(stored)
                            Uri.decode(
                                DocumentsContract.getTreeDocumentId(treeUri).substringAfterLast(':')
                            )
                        }.getOrElse { stored }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.large)
                            .background(palette.layer1)
                            .border(1.dp, palette.border, MaterialTheme.shapes.large)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Shared folder", style = MaterialTheme.typography.titleSmall, color = palette.textBase)
                            Text(
                                "Let the agent read/write a folder you pick (e.g. /sdcard/Download/OpenDroid). Grant is persistent (SAF); the agent reaches it as shared/<path>.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted,
                            )
                            if (sharedFolderLabel == null) {
                                Text(
                                    "No folder chosen",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textMuted,
                                )
                            } else {
                                Text(
                                    sharedFolderLabel,
                                    style = MonoStyle,
                                    color = palette.textMuted,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(onClick = { sharedFolderLauncher.launch(null) }) {
                                    Text("Choose folder")
                                }
                                if (settings.sharedFolderUri.isNotBlank()) {
                                    TextButton(
                                        onClick = {
                                            runCatching {
                                                context.contentResolver.releasePersistableUriPermission(
                                                    Uri.parse(settings.sharedFolderUri),
                                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                                )
                                            }
                                            viewModel.setSharedFolderUri("")
                                        }
                                    ) { Text("Remove") }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.large)
                            .background(palette.layer1)
                            .border(1.dp, palette.border, MaterialTheme.shapes.large)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Workspace", style = MaterialTheme.typography.titleSmall, color = palette.textBase)
                            Text(
                                Workspace.dir(LocalContext.current).absolutePath,
                                style = MonoStyle,
                                color = palette.textMuted,
                            )
                            Text(
                                "Files the model can read/write live here — browse via USB/file manager (Android/data/dev.opendroid.../files/workspace)",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted,
                            )
                        }
                    }
                    val debianStatus = remember(settings.toolsEnabled, settings.mode) {
                        DebianEnv.statusText(context)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.large)
                            .background(palette.layer1)
                            .border(1.dp, palette.border, MaterialTheme.shapes.large)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Agent Linux environment", style = MaterialTheme.typography.titleSmall, color = palette.textBase)
                            Text(
                                debianStatus,
                                style = MonoStyle,
                                color = palette.textMuted,
                            )
                            Text(
                                "A full Debian 12 with apt, provisioned and managed by the agent itself (debian_install / debian_exec tools) — nothing to configure here. The quick toybox shell (execute_command) works without it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted,
                            )
                        }
                    }
                    if (showModelSheet) {
                        GoModelSheet(
                            models = ui.models,
                            loading = ui.modelsLoading,
                            error = ui.modelsError,
                            selectedModel = selectedModel,
                            onDismiss = { showModelSheet = false },
                            onSelect = { model ->
                                selectedModel = model.id
                                showModelSheet = false
                            },
                            onRetry = { viewModel.loadGoModels(apiKey = llmKey) },
                        )
                    }
                }
                AppMode.Server -> {
                    Text(
                        "Advanced: run `opencode serve --hostname 0.0.0.0 --port 4096` on your computer " +
                            "(or use `opencode pair`), then point OpenDroid at it. The computer executes tools " +
                            "in its project directory; the phone is a remote terminal.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Server URL") },
                        placeholder = { Text("http://192.168.1.10:4096") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Server password / pairing token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { viewModel.saveServer(url, password) },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Save & connect") }
                        Button(
                            onClick = { viewModel.testConnection(url, password) },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Test connection") }
                    }
                    OutlinedTextField(
                        value = pairing,
                        onValueChange = { pairing = it },
                        label = { Text("Pairing link or code (opencode pair)") },
                        placeholder = { Text("http://host:port/auth/connect/…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = { viewModel.redeemPairing(pairing, url) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !ui.busy && pairing.isNotBlank(),
                    ) { Text("Redeem pairing code") }
                }
                AppMode.Demo -> {
                    Text(
                        "Scripted agent with seeded sessions. No network, no real model, no file edits — " +
                            "just try the UI. Switch to Standalone and add a key for real answers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                    )
                }
            }

            ui.message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = palette.success)
            }
            ui.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = palette.danger)
            }

            // ---- Appearance ----------------------------------------------
            SectionTitle("Appearance")
            Text("Theme", style = MaterialTheme.typography.labelLarge, color = palette.textBase)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppThemeMode.entries.forEach { mode ->
                    val selected = settings.themeMode == mode
                    Text(
                        text = mode.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) palette.bgBase else palette.textMuted,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (selected) palette.accent else palette.layer2)
                            .clickable { viewModel.setTheme(mode) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
            Text("Default agent", style = MaterialTheme.typography.labelLarge, color = palette.textBase)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Agent.entries.forEach { agent ->
                    val selected = settings.agentId == agent.id
                    Text(
                        text = agent.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) palette.bgBase else palette.textMuted,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (selected) palette.accent else palette.layer2)
                            .clickable { viewModel.setAgent(agent.id) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            // ---- System prompt -------------------------------------------
            SectionTitle("System prompt")
            Text(
                "OpenCode's own prompt assembly (base + per-model variants like gpt.txt / anthropic.txt, " +
                    "tool guidance, env block), ported verbatim from upstream assets. " +
                    "Standalone mode builds this on-device and sends it with every request; Server mode's server builds its own.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
            )
            Button(onClick = onOpenPrompt, modifier = Modifier.fillMaxWidth()) {
                Text("View system prompt")
            }

            // ---- Updates ---------------------------------------------------
            SectionTitle("Updates (GitHub Releases)")
            Text(
                "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MonoStyle,
                color = palette.textMuted,
            )
            if (!Updater.isEnabled()) {
                Text(
                    "This build was not configured with an update repository (local builds). " +
                        "Releases built by GitHub Actions check for updates automatically here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                )
            } else {
                ui.update?.let { info ->
                    Text(
                        text = if (info.isNewer) "Latest: ${info.tag} — available" else "Latest: ${info.tag} — you're up to date",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (info.isNewer) palette.accent else palette.textMuted,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { viewModel.checkForUpdate(BuildConfig.VERSION_NAME) },
                        modifier = Modifier.weight(1f),
                        enabled = !ui.busy,
                    ) { Text("Check for updates") }
                    if (ui.update?.isNewer == true && ui.update?.apkUrl != null && ui.downloadedApk == null) {
                        Button(
                            onClick = { viewModel.downloadUpdate(context) },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Download") }
                    }
                }
                ui.downloadedApk?.let { apk ->
                    if (!Updater.canInstall(context)) {
                        Text(
                            "Android requires you to allow installs from OpenDroid once:",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.warning,
                        )
                        Button(onClick = {
                            context.startActivity(Updater.installPermissionIntent(context))
                        }) { Text("Allow installing updates") }
                    }
                    Button(
                        onClick = {
                            context.startActivity(Updater.installIntent(context, apk))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Install update") }
                }
            }

            // ---- About -----------------------------------------------------
            SectionTitle("About")
            Text(
                "OpenDroid is an unofficial Android client for OpenCode, ported from the OpenCode desktop design " +
                    "and system prompts (MIT, Copyright (c) 2025 opencode). Not built by or affiliated with the OpenCode team.\n\n" +
                    "Security: your API key / server password is stored in app preferences (plaintext) in v1. " +
                    "Standalone calls go straight to the provider over HTTPS; for Server mode use LAN/Tailscale/HTTPS " +
                    "and never expose `opencode serve` directly to the internet.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
            )
            Button(
                onClick = {
                    runCatching {
                        val device = CrashReporter.deviceInfo(context)
                        val body = CrashReporter.formatReport(
                            device,
                            "Problem report",
                            "Describe the problem here...",
                            DiagLog.recent(),
                        )
                        val title = "Problem report — ${device.model}"
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(CrashReporter.buildGitHubIssueUrl(title, body)),
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Report a problem") }
            Text(
                "Opens a pre-filled GitHub issue with device details and recent on-device " +
                    "diagnostics (no API keys). Nothing is sent until you submit it on GitHub.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = LocalOcPalette.current.textFaint,
    )
}

@Composable
private fun SettingSwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val palette = LocalOcPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(palette.layer1)
            .border(1.dp, palette.border, MaterialTheme.shapes.large)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textBase)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.textMuted)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GoModelSheet(
    models: List<ModelItem>,
    loading: Boolean,
    error: String?,
    selectedModel: String,
    onDismiss: () -> Unit,
    onSelect: (ModelItem) -> Unit,
    onRetry: () -> Unit,
) {
    val palette = LocalOcPalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        if (query.isBlank()) models
        else models.filter { model ->
            model.label.contains(query, ignoreCase = true) ||
                model.id.contains(query, ignoreCase = true) ||
                model.ref.contains(query, ignoreCase = true) ||
                model.providerID.contains(query, ignoreCase = true) ||
                model.family?.contains(query, ignoreCase = true) == true
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.layer1) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("Select model", style = MaterialTheme.typography.titleMedium, color = palette.textBase)
            Spacer(Modifier.height(4.dp))
            Text(
                if (models.isEmpty()) "Models available on your Go plan"
                else "${models.size} models available on your Go plan",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textFaint,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search models") },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = palette.textMuted)
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            when {
                loading -> Row(
                    modifier = Modifier.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = palette.accent,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Loading models…",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                    )
                }
                error != null && models.isEmpty() -> Column {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    Button(onClick = onRetry) { Text("Retry") }
                    Spacer(Modifier.height(12.dp))
                }
                filtered.isEmpty() -> Text(
                    if (models.isEmpty()) "Paste your key and tap Load models"
                    else "No matches for “$query”.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textMuted,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                else -> LazyColumn {
                    items(filtered, key = { it.ref }) { model ->
                        val isSelected = model.id == selectedModel || model.ref == selectedModel
                        val meta = listOf(model.id, model.family, model.providerID.takeIf { it.isNotBlank() })
                            .filterNotNull()
                            .filter { it.isNotBlank() }
                            .distinct()
                            .joinToString(" · ")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .background(if (isSelected) palette.layer2 else Color.Transparent)
                                .clickable { onSelect(model) }
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    model.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textBase,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (meta.isNotBlank()) {
                                    Text(
                                        meta,
                                        style = MonoStyle,
                                        color = palette.textFaint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (isSelected) {
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Preview of the resolved system prompt (upstream assembly, see domain/Prompts.kt). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptViewerScreen(settings: AppSettings, onBack: () -> Unit) {
    val palette = LocalOcPalette.current
    val context = LocalContext.current
    BackHandler(onBack = onBack)
    var modelId by remember { mutableStateOf(settings.llmModel.ifBlank { settings.modelRef.substringAfter('/', "gpt-5") }) }
    val prompt = remember(modelId, settings.agentId) {
        val agentSystem = when (settings.agentId) {
            "explore" -> Prompts.EXPLORE_SYSTEM
            "plan" -> Prompts.resolve(context, modelId) + "\n\n" + Prompts.planSelected("~/.opencode/plan")
            else -> null
        }
        Prompts.resolve(context, modelId = modelId, agentSystem = agentSystem)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("System prompt", color = palette.textBase) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = palette.textBase)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.bgBase),
            )
        },
        containerColor = palette.bgBase,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Preview a model id — upstream picks gpt.txt (override), anthropic/meta/kimi (append), etc.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
            )
            OutlinedTextField(
                value = modelId,
                onValueChange = { modelId = it },
                label = { Text("Model id") },
                placeholder = { Text("gpt-5, claude-sonnet-5-5, kimi-k2…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Variant: ${Prompts.variantFileFor(modelId)}",
                style = MonoStyle,
                color = palette.accent,
            )
            Text(prompt, style = MonoStyle, color = palette.textMuted)
            Spacer(Modifier.height(16.dp))
            Text(
                "Source files (assets/prompts/): system.txt, gpt.txt, gpt-astra.txt, gpt-6.2.txt, " +
                    "anthropic.txt, kimi.txt, meta.txt, meta-ember.txt — copied verbatim from anomalyco/opencode (MIT).",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textFaint,
            )
        }
    }
}
