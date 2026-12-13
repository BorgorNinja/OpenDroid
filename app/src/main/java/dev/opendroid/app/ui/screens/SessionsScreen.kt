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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.SessionItem
import dev.opendroid.app.domain.parseModelRef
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
    val headerSubtitle = when {
        state.demoMode -> "demo · offline"
        state.serverLabel.isBlank() -> "sessions"
        state.serverLabel.startsWith("Standalone") -> {
            val model = state.serverLabel.substringAfter('·', "").trim()
            if (model.isBlank()) "standalone" else "standalone · ${prettyModelName(model) ?: model}"
        }
        else -> state.serverLabel
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OpenDroidMark()
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    "opencode",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = palette.textBase,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    headerSubtitle,
                                    style = MonoStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
                                    color = palette.textMuted,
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
                HorizontalDivider(color = palette.border, thickness = 1.dp)
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { viewModel.createSession { id -> onOpenSession(id, "New session") } },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialTheme.shapes.small,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "New session")
            }
        },
        containerColor = palette.bgBase,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        "search sessions",
                        style = MonoStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = palette.textFaint,
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = palette.textFaint,
                    )
                },
                singleLine = true,
                textStyle = MonoStyle.copy(fontSize = 13.sp, lineHeight = 18.sp, color = palette.textBase),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = MaterialTheme.shapes.small,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = palette.border,
                    focusedContainerColor = palette.bgBase,
                    unfocusedContainerColor = palette.bgBase,
                    focusedTextColor = palette.textBase,
                    unfocusedTextColor = palette.textBase,
                    cursorColor = palette.accent,
                    focusedPlaceholderColor = palette.textFaint,
                    unfocusedPlaceholderColor = palette.textFaint,
                    focusedLeadingIconColor = palette.textFaint,
                    unfocusedLeadingIconColor = palette.textFaint,
                ),
            )
            Spacer(Modifier.height(12.dp))

            state.error?.let { error ->
                Text(
                    text = error,
                    style = MonoStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = palette.danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(palette.layer1)
                        .border(1.dp, palette.border, MaterialTheme.shapes.extraSmall)
                        .padding(12.dp),
                )
                Spacer(Modifier.height(12.dp))
            }

            when {
                state.loading && sessions.isEmpty() -> Box(
                    Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(color = palette.accent) }
                sessions.isEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    OpenDroidMark(Modifier.size(40.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (query.isBlank()) "No sessions yet" else "No matches for \"$query\"",
                        style = MonoStyle.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = palette.textMuted,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.demoMode) "press + to start a demo session"
                        else "press + to create a session on your server",
                        style = MonoStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = palette.textFaint,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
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
    val meta = remember(session.updatedAt, session.agentId, session.modelRef) {
        buildList {
            relativeTime(session.updatedAt).takeIf { it.isNotBlank() }?.let { add(it) }
            add(Agent.fromId(session.agentId).label)
            prettyModelName(session.modelRef)?.let { add(it) }
        }.joinToString(" · ")
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(palette.layer2),
                contentAlignment = Alignment.Center,
            ) {
                AgentDot(session.agentId)
            }
            Spacer(Modifier.width(10.dp))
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
                    SessionStatusDot(palette.textFaint)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = meta,
                        style = MonoStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        HorizontalDivider(color = palette.border, thickness = 1.dp)
    }
}

@Composable
private fun SessionStatusDot(color: Color) {
    Box(
        modifier = Modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(color),
    )
}

private fun prettyModelName(ref: String?): String? {
    if (ref.isNullOrBlank()) return null
    val raw = parseModelRef(ref)?.second ?: ref.substringAfter('/').substringBefore('#')
    if (raw.isBlank()) return null
    val known = mapOf(
        "gpt" to "GPT",
        "llm" to "LLM",
        "glm" to "GLM",
        "oss" to "OSS",
        "deepseek" to "DeepSeek",
    )
    return raw.split('-', '_', '/')
        .filter { it.isNotBlank() }
        .joinToString(" ") { token ->
            val lower = token.lowercase(Locale.getDefault())
            known[lower] ?: if (token.any { it.isDigit() }) token
            else lower.replaceFirstChar { it.uppercase() }
        }
        .ifBlank { null }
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
