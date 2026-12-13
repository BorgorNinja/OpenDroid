package dev.opendroid.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import dev.opendroid.app.ui.markdown.SimpleMarkdown
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MonoStyle
import dev.opendroid.app.ui.theme.MutedItalicStyle

/** Agent identity colour (theme.json `agent-*-solid`). */
@Composable
fun agentColor(agentId: String?): Color {
    val palette = LocalOcPalette.current
    return when (Agent.fromId(agentId)) {
        Agent.Build -> palette.agentBuild
        Agent.Plan -> palette.agentPlan
        Agent.Explore -> palette.agentExplore
        Agent.General -> palette.agentGeneral
    }
}

@Composable
fun AgentDot(agentId: String?, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(agentColor(agentId)),
    )
}

/** One timeline entry: user prompt block, or an assistant message whose parts
 *  render in order (desktop session-view timeline, adapted to mobile). */
@Composable
fun MessageRow(
    message: ChatMessage,
    isLastAssistant: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    when (message.kind) {
        MessageKind.User -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(palette.layer2)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "You",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textFaint,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.textBase,
                )
            }
        }
        MessageKind.System -> {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
                modifier = modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(palette.layer1)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        MessageKind.Shell -> {
            // Single shell tool part, rendered like any tool call.
            message.parts.filterIsInstance<ToolPart>().forEach { part ->
                ToolCard(part = part, modifier = modifier)
            }
        }
        MessageKind.Assistant -> {
            Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AgentDot(message.agentId)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = Agent.fromId(message.agentId).label,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textMuted,
                    )
                    message.modelRef?.let { ref ->
                        Text(
                            text = " · ${ref.substringAfter('/')}",
                            style = MonoStyle,
                            color = palette.textFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (message.isError) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Error",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.danger,
                        )
                    }
                }
                message.parts.forEach { part ->
                    when (part) {
                        is TextPart -> SimpleMarkdown(
                            text = part.text,
                            finished = !isLastAssistant || message.finished,
                        )
                        is ReasoningPart -> ReasoningDisclosure(part)
                        is ToolPart -> ToolCard(part = part)
                        else -> Unit // UnknownPart: hidden (server is authoritative on refetch)
                    }
                }
                if (message.parts.isEmpty() && !message.finished) {
                    Text("…", style = MaterialTheme.typography.bodyLarge, color = palette.textFaint)
                }
            }
        }
    }
}

/** Collapsible "Thought" disclosure (desktop session-view reasoning lane). */
@Composable
private fun ReasoningDisclosure(part: ReasoningPart) {
    val palette = LocalOcPalette.current
    var expanded by rememberSaveable(part.id) { mutableStateOf(false) }
    val running = !part.completed
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                contentDescription = if (expanded) "Collapse thought" else "Expand thought",
                tint = palette.textFaint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (running) "Thinking…" else "Thought",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textFaint,
            )
            if (running) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    color = palette.textFaint,
                    strokeWidth = 2.dp,
                )
            }
        }
        AnimatedVisibility(visible = expanded) {
            Text(
                text = part.text,
                style = MutedItalicStyle,
                color = palette.textMuted,
                modifier = Modifier.padding(start = 26.dp, top = 2.dp, bottom = 4.dp),
            )
        }
    }
}

/** Collapsible tool-call card: status + name header, input/output body. */
@Composable
fun ToolCard(part: ToolPart, modifier: Modifier = Modifier) {
    val palette = LocalOcPalette.current
    var expanded by rememberSaveable(part.id) { mutableStateOf(part.status == ToolStatus.Error) }
    val statusColor = when (part.status) {
        ToolStatus.Completed -> palette.success
        ToolStatus.Error -> palette.danger
        else -> palette.warning
    }
    val hasBody = part.inputPretty.isNotBlank() || part.inputText.isNotBlank() ||
        part.output.isNotBlank() || !part.error.isNullOrBlank()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium) // radius-row (6dp) upstream
            .background(palette.layer1)
            .border(1.dp, if (part.status == ToolStatus.Error) palette.danger.copy(alpha = 0.5f) else palette.border, MaterialTheme.shapes.medium)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = hasBody) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Tool glyph: first letter in a mono chip — desktop uses per-tool icons;
            // letters keep the terminal feel without an icon-font dependency.
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(palette.layer3),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = part.displayTitle.take(1).uppercase(),
                    style = MonoStyle,
                    color = statusColor,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = part.displayTitle,
                style = MonoStyle,
                color = palette.textBase,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when (part.status) {
                ToolStatus.Completed -> Icon(
                    Icons.Filled.Check, contentDescription = "Completed",
                    tint = palette.success, modifier = Modifier.size(16.dp),
                )
                ToolStatus.Error -> Icon(
                    Icons.Filled.Close, contentDescription = "Failed",
                    tint = palette.danger, modifier = Modifier.size(16.dp),
                )
                else -> CircularProgressIndicator(
                    modifier = Modifier.size(14.dp), color = palette.warning, strokeWidth = 2.dp,
                )
            }
            if (hasBody) {
                Icon(
                    imageVector = if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = palette.textFaint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        AnimatedVisibility(visible = expanded && hasBody) {
            Column(modifier = Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val input = part.inputPretty.ifBlank { part.inputText }
                if (input.isNotBlank()) {
                    ToolSectionLabel("Input")
                    MonoText(input)
                }
                if (part.output.isNotBlank()) {
                    ToolSectionLabel("Output")
                    MonoText(part.output)
                }
                part.error?.takeIf { it.isNotBlank() }?.let { error ->
                    ToolSectionLabel("Error")
                    Text(error, style = MonoStyle, color = palette.danger)
                }
            }
        }
    }
}

@Composable
private fun ToolSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = LocalOcPalette.current.textFaint,
    )
}

@Composable
private fun MonoText(text: String) {
    val palette = LocalOcPalette.current
    // Cap very long tool output so a huge log can't jank the timeline.
    val shown = remember(text) {
        val lines = text.lines()
        if (lines.size > 120) lines.take(120).joinToString("\n") + "\n… (${lines.size - 120} more lines)"
        else text
    }
    Text(
        text = shown,
        style = MonoStyle,
        color = palette.textMuted,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .horizontalScroll(rememberScrollState()),
    )
}

/**
 * Permission dock — upstream desktop shows these docked above the composer
 * (not as modals): "Allow once / Always / Reject". Reject is the danger action.
 */
@Composable
fun PermissionDock(
    permission: PermissionUi,
    onReply: (decision: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(palette.layer1)
            .border(1.dp, palette.warning.copy(alpha = 0.6f), MaterialTheme.shapes.large)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(palette.warning),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${permission.title} permission needed",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textBase,
            )
        }
        val detail = permission.subtitle.ifBlank { permission.message ?: "" }
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = MonoStyle,
                color = palette.textMuted,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onReply("once") },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) { Text("Allow once") }
            Button(
                onClick = { onReply("always") },
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.layer3,
                    contentColor = palette.textBase,
                ),
                modifier = Modifier.weight(1f),
            ) { Text("Always") }
            TextButton(
                onClick = { onReply("reject") },
                modifier = Modifier.weight(1f),
            ) { Text("Reject", color = palette.danger) }
        }
    }
}
