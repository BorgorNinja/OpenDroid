package dev.opendroid.app.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opendroid.app.BuildConfig
import dev.opendroid.app.data.Updater
import dev.opendroid.app.data.settings.AppSettings
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.AppMode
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
    var llmBase by remember(settings.llmBaseUrl) { mutableStateOf(settings.llmBaseUrl) }
    var llmModel by remember(settings.llmModel) { mutableStateOf(settings.llmModel) }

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
                    Text(
                        "Runs entirely on your phone — no computer, no pairing. Paste an OpenCode Console API key " +
                            "(opencode.ai/console → Account → Personal API keys, looks like `oc_sk_…`) " +
                            "or any OpenAI-compatible API key, pick a model, done.",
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
                    OutlinedTextField(
                        value = llmModel,
                        onValueChange = { llmModel = it },
                        label = { Text("Model") },
                        placeholder = { Text("gpt-5-nano") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = llmBase,
                        onValueChange = { llmBase = it },
                        label = { Text("Endpoint base URL") },
                        placeholder = { Text("https://opencode.ai/inference") },
                        supportingText = {
                            Text("OpenCode Console pay-as-you-go. Go plans: https://opencode.ai/inference/go — or any OpenAI-compatible base, e.g. https://api.openai.com/v1")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { viewModel.saveStandalone(llmBase, llmKey, llmModel) },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Save & use standalone") }
                        Button(
                            onClick = { viewModel.testStandalone(llmBase, llmKey, llmModel) },
                            modifier = Modifier.weight(1f),
                            enabled = !ui.busy,
                        ) { Text("Test key") }
                    }
                    Text(
                        "Chats are saved on this device only. The model can only talk — file/shell tools need “My computer” mode below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textFaint,
                    )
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
