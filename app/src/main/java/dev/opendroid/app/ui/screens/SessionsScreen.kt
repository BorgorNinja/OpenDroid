package dev.opendroid.app.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.ui.components.AgentDot
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MonoStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opendroid.app.viewmodel.SessionListViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Blocky wordmark echoing the OpenCode desktop logo block. */
@Composable
fun OpenDroidMark(modifier: Modifier = Modifier) {
    val palette = LocalOcPalette.current
    Box(
        modifier = modifier
            .size(26.dp)
            .clip(MaterialTheme.shapes.small)
            .background(palette.brand),
        contentAlignment = Alignment.Center,
    ) {
        // Simple "O" made of blocks, in the bg colour.
        Box(
            modifier = Modifier
                .size(14.dp)
                .border(3.dp, palette.bgBase, MaterialTheme.shapes.extraSmall),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    viewModel: SessionListViewModel,
    onOpenSession: (sessionId: String, title: String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = LocalOcPalette.current
    var query by remember { mutableStateOf("") }
    val sessions = remember(state.sessions, query) {
        if (query.isBlank()) state.sessions
        else state.sessions.filter {
            it.title.contains(query, ignoreCase = true) || it.id.contains(query, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OpenDroidMark()
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                "OpenDroid",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textBase,
                            )
                            Text(
                                state.serverLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.demoMode) palette.warning else palette.success,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = palette.textMuted)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.bgBase,
                    titleContentColor = palette.textBase,
                ),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { viewModel.createSession { id -> onOpenSession(id, "New session") } },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "New session")
            }
        },
        containerColor = palette.bgBase,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search sessions") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
            )
            Spacer(Modifier.height(12.dp))

            state.error?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(palette.layer1)
                        .padding(12.dp),
                )
                Spacer(Modifier.height(12.dp))
            }

            when {
                state.loading && sessions.isEmpty() -> Box(
                    Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(color = palette.accent) }
                sessions.isEmpty() -> Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    OpenDroidMark(Modifier.size(48.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (query.isBlank()) "No sessions yet" else "No matches for \"$query\"",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textBase,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.demoMode) "Tap + to start a demo chat."
                        else "Tap + to create a session on your server.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(sessions, key = { it.id }) { session ->
                        SessionRow(session = session) { onOpenSession(session.id, session.title) }
                    }
                    item { Spacer(Modifier.height(96.dp)) }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(session: SessionItem, onClick: () -> Unit) {
    val palette = LocalOcPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Avatar block with the agent colour, like desktop session tabs.
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(palette.layer2),
            contentAlignment = Alignment.Center,
        ) {
            AgentDot(session.agentId)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = session.title.ifBlank { "Untitled session" },
                style = MaterialTheme.typography.titleSmall,
                color = palette.textBase,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = Agent.fromId(session.agentId).label,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted,
                )
                session.modelRef?.let { ref ->
                    Text(
                        text = " · ${ref.substringAfter('/', ref)}",
                        style = MonoStyle,
                        color = palette.textFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = relativeTime(session.updatedAt),
            style = MaterialTheme.typography.labelSmall,
            color = palette.textFaint,
        )
    }
}

private val timeDay = SimpleDateFormat("MMM d", Locale.getDefault())
private val timeClock = SimpleDateFormat("HH:mm", Locale.getDefault())

fun relativeTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val now = System.currentTimeMillis()
    val diff = now - epochMs
    return when {
        diff < 60_000 -> "now"
        diff < 3_600_000 -> "${diff / 60_000}m"
        diff < 86_400_000 -> timeClock.format(Date(epochMs))
        diff < 7 * 86_400_000 -> "${diff / 86_400_000}d"
        else -> timeDay.format(Date(epochMs))
    }
}
