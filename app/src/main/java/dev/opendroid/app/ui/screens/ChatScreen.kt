package dev.opendroid.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.ui.components.AgentDot
import dev.opendroid.app.ui.components.DiffFileView
import dev.opendroid.app.ui.components.MessageRow
import dev.opendroid.app.ui.components.PermissionDock
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MonoStyle
import dev.opendroid.app.viewmodel.ChatViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    title: String,
    onBack: () -> Unit,
    onOpenDiff: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val palette = LocalOcPalette.current
    val listState = rememberLazyListState()

    var draft by remember { mutableStateOf("") }
    var attachment by remember { mutableStateOf<String?>(null) }
    var showAgents by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }

    val lastItemKey = remember(state.messages) {
        val last = state.messages.lastOrNull()
        val lastTextLen = (last?.parts?.lastOrNull() as? TextPart)?.text?.length ?: 0
        "${state.messages.size}:${last?.id}:${lastTextLen}:${state.busy}"
    }
    LaunchedEffect(lastItemKey) {
        val count = state.messages.size
        if (count > 0) {
            runCatching { listState.animateScrollToItem(count - 1) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            title.ifBlank { "Session" },
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textBase,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                state.busy -> "Working…"
                                state.connectionDetail != null -> state.connectionDetail!!
                                else -> "Idle"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.busy) palette.warning else palette.textFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = palette.textBase)
                    }
                },
                actions = {
                    IconButton(onClick = onOpenDiff) {
                        Icon(Icons.Filled.List, contentDescription = "Review changes (diff)", tint = palette.textMuted)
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
                .padding(padding),
        ) {
            // Connection / error banner (remote failures, demo explanation)
            if (state.error != null) {
                Text(
                    text = state.error ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(palette.layer1)
                        .padding(10.dp),
                )
            }

            if (state.messages.isEmpty() && !state.busy) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        OpenDroidMark(Modifier.size(40.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Start the conversation",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textBase,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Ask the ${Agent.fromId(state.agentId).label} agent to do something.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textMuted,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 16.dp, vertical = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val lastAssistantId = state.messages.lastOrNull { it.kind == MessageKind.Assistant }?.id
                    items(state.messages, key = { it.id }) { message ->
                        MessageRow(
                            message = message,
                            isLastAssistant = message.id == lastAssistantId,
                        )
                    }
                    item {
                        if (state.busy && state.permissions.isEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    color = palette.textFaint,
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Working…", style = MaterialTheme.typography.labelMedium, color = palette.textFaint)
                            }
                        }
                    }
                }
            }

            // Permission dock(s) — docked above the composer, like desktop.
            state.permissions.firstOrNull()?.let { permission ->
                PermissionDock(
                    permission = permission,
                    onReply = { decision -> viewModel.replyPermission(permission.id, decision) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            // Composer
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .background(palette.bgBase)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                attachment?.let { name ->
                    Row(
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.medium)
                            .background(palette.layer2)
                            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(name, style = MonoStyle, color = palette.textMuted)
                        IconButton(onClick = { attachment = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove attachment", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .background(palette.layer1)
                        .border(1.dp, palette.border, MaterialTheme.shapes.large)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    IconButton(
                        onClick = { attachment = if (attachment == null) "screenshot.png" else attachment },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Attach file", tint = palette.textMuted)
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(
                            color = palette.textBase,
                            fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                            lineHeight = MaterialTheme.typography.bodyLarge.lineHeight,
                            fontFamily = MaterialTheme.typography.bodyLarge.fontFamily,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier.weight(1f).heightIn(min = 24.dp, max = 120.dp),
                        decorationBox = { inner ->
                            Box {
                                if (draft.isEmpty() && attachment == null) {
                                    Text(
                                        "Message ${Agent.fromId(state.agentId).label}…",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = palette.textFaint,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    if (state.busy) {
                        IconButton(onClick = { viewModel.interrupt() }) {
                            // Stop square (no core "stop" icon) drawn as a box.
                            Box(
                                Modifier.size(14.dp).clip(MaterialTheme.shapes.extraSmall)
                                    .background(palette.danger),
                            )
                        }
                    } else {
                        IconButton(
                            onClick = {
                                viewModel.send(draft)
                                draft = ""
                            },
                            enabled = draft.isNotBlank(),
                        ) {
                            Icon(
                                Icons.Filled.Send,
                                contentDescription = "Send",
                                tint = if (draft.isBlank()) palette.textFaint else palette.accent,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                // Agent + model chips (desktop composer footer, mobile edition)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipButton(
                        label = Agent.fromId(state.agentId).label,
                        leadingDot = { AgentDot(state.agentId) },
                        onClick = { showAgents = true },
                    )
                    ChipButton(
                        label = state.modelRef?.substringAfter('/') ?: "Default model",
                        mono = true,
                        onClick = { showModels = true },
                    )
                }
            }
        }
    }

    if (showAgents) {
        AgentSheet(
            current = state.agentId,
            onDismiss = { showAgents = false },
            onSelect = {
                viewModel.selectAgent(it)
                showAgents = false
            },
        )
    }
    if (showModels) {
        ModelSheet(
            models = models,
            currentRef = state.modelRef,
            onDismiss = { showModels = false },
            onSelect = {
                viewModel.selectModel(it)
                showModels = false
            },
        )
    }
}

@Composable
private fun ChipButton(
    label: String,
    onClick: () -> Unit,
    mono: Boolean = false,
    leadingDot: (@Composable () -> Unit)? = null,
) {
    val palette = LocalOcPalette.current
    Row(
        modifier = Modifier
            .clip(MaterialTheme.shapes.medium)
            .background(palette.layer2)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingDot?.invoke()
        if (leadingDot != null) Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = if (mono) MonoStyle else MaterialTheme.typography.labelMedium,
            color = palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentSheet(current: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    val palette = LocalOcPalette.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.layer1) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Agent", style = MaterialTheme.typography.titleMedium, color = palette.textBase)
            Spacer(Modifier.height(4.dp))
            Text(
                "The server enforces each agent's permissions (Plan/Explore are read-only).",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
            )
            Spacer(Modifier.height(12.dp))
            Agent.entries.forEach { agent ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onSelect(agent.id) }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AgentDot(agent.id)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(agent.label, style = MaterialTheme.typography.titleSmall, color = palette.textBase)
                        Text(agent.description, style = MaterialTheme.typography.bodySmall, color = palette.textMuted)
                    }
                    if (agent.id == current) {
                        Icon(Icons.Filled.Check, contentDescription = "Selected", tint = palette.accent)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSheet(
    models: List<dev.opendroid.app.domain.ModelItem>,
    currentRef: String?,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val palette = LocalOcPalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        if (query.isBlank()) models
        else models.filter {
            it.label.contains(query, ignoreCase = true) || it.ref.contains(query, ignoreCase = true)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.layer1) {
        Column(
            Modifier
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .heightIn(max = 560.dp),
        ) {
            Text("Model", style = MaterialTheme.typography.titleMedium, color = palette.textBase)
            Spacer(Modifier.height(10.dp))
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search models") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                Text(
                    if (models.isEmpty()) "No models returned by the server yet (plugins may still be loading)."
                    else "No matches.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textMuted,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn {
                    items(filtered, key = { it.ref }) { model ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(model.ref) }
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(model.label, style = MaterialTheme.typography.titleSmall, color = palette.textBase)
                                Text(model.ref, style = MonoStyle, color = palette.textFaint)
                            }
                            if (model.ref == currentRef) {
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

/** Review-changes screen: per-file unified diffs for the newest turn. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffScreen(viewModel: ChatViewModel, onBack: () -> Unit) {
    val palette = LocalOcPalette.current
    val diff by viewModel.diff.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Review changes", color = palette.textBase) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = palette.textBase)
                    }
                },
                actions = {
                    TextButton(onClick = { viewModel.refreshDiff() }) { Text("Refresh", color = palette.accent) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.bgBase),
            )
        },
        containerColor = palette.bgBase,
    ) { padding ->
        if (diff.isEmpty()) {
            Box(
                Modifier.fillMaxSize().padding(padding).padding(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No changes in the latest turn", style = MaterialTheme.typography.titleSmall, color = palette.textBase)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "File diffs appear here after the agent edits files (Demo mode ships a sample diff).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(diff, key = { it.path }) { file -> DiffFileView(file) }
            }
        }
    }
}
