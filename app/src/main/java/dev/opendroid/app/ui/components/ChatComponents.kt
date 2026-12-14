package dev.opendroid.app.ui.components

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opendroid.app.data.reporting.CrashReporter
import dev.opendroid.app.data.reporting.DiagLog
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.AttachmentKind
import dev.opendroid.app.domain.AttachmentPart
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.PermissionUi
import dev.opendroid.app.domain.ReasoningPart
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.domain.ToolPart
import dev.opendroid.app.domain.ToolStatus
import dev.opendroid.app.ui.markdown.SimpleMarkdown
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MicroMonoStyle
import dev.opendroid.app.ui.theme.MonoStyle
import dev.opendroid.app.ui.theme.MutedItalicStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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

/** CLI micro-label: mono 11sp uppercase, muted. */
@Composable
private fun MicroLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text = text.uppercase(), style = MicroMonoStyle, color = color, modifier = modifier, maxLines = 1)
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
            val attachments = message.parts.filterIsInstance<AttachmentPart>()
            val displayText = message.text.ifBlank {
                message.parts.filterIsInstance<TextPart>().joinToString("") { it.text }
            }
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max)
                    .clip(MaterialTheme.shapes.small)
                    .background(palette.layer1)
                    .border(1.dp, palette.border, MaterialTheme.shapes.small),
            ) {
                Box(
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(palette.accent),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    MicroLabel("You", palette.textMuted)
                    if (attachments.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            attachments.forEach { part ->
                                AttachmentThumb(
                                    part = part,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .border(1.dp, palette.border, MaterialTheme.shapes.small),
                                )
                            }
                        }
                    }
                    if (displayText.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = displayText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textBase,
                        )
                    }
                }
            }
        }
        MessageKind.System -> {
            Column(modifier = modifier) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(palette.layer1)
                        .border(1.dp, palette.border, MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
                if (message.isError) {
                    ReportThisErrorButton(message.text.ifBlank { "Unknown error" })
                }
            }
        }
        MessageKind.Shell -> {
            // Single shell tool part, rendered like any tool call.
            message.parts.filterIsInstance<ToolPart>().forEach { part ->
                ToolCard(part = part, modifier = modifier)
            }
        }
        MessageKind.Assistant -> {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
            ) {
                Box(
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(palette.accentDim),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp, top = 2.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AgentDot(message.agentId)
                        Spacer(Modifier.width(6.dp))
                        MicroLabel(Agent.fromId(message.agentId).label, palette.textMuted)
                        message.modelRef?.let { ref ->
                            Text(
                                text = " · ${ref.substringAfter('/')}",
                                style = MicroMonoStyle,
                                color = palette.textFaint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (message.isError) {
                            Spacer(Modifier.width(8.dp))
                            MicroLabel("Error", palette.danger)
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
                            is AttachmentPart -> AttachmentThumb(
                                part = part,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .border(1.dp, palette.border, MaterialTheme.shapes.small),
                            )
                            else -> Unit // UnknownPart: hidden (server is authoritative on refetch)
                        }
                    }
                    if (message.parts.isEmpty() && !message.finished) {
                        Text("…", style = MaterialTheme.typography.bodyLarge, color = palette.textFaint)
                    }
                    if (message.isError) {
                        val errorText = listOfNotNull(
                            message.parts.filterIsInstance<ToolPart>()
                                .mapNotNull { it.error?.takeIf { error -> error.isNotBlank() } }
                                .joinToString("\n")
                                .takeIf { it.isNotBlank() },
                            message.parts.filterIsInstance<TextPart>()
                                .map { it.text }
                                .filter { it.isNotBlank() }
                                .joinToString("\n")
                                .takeIf { it.isNotBlank() },
                            message.text.takeIf { it.isNotBlank() },
                        ).joinToString("\n\n").ifBlank { "Unknown error" }
                        ReportThisErrorButton(errorText)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportThisErrorButton(errorText: String) {
    val palette = LocalOcPalette.current
    val context = LocalContext.current
    TextButton(
        onClick = {
            runCatching {
                val device = CrashReporter.deviceInfo(context)
                val body = CrashReporter.formatReport(
                    device,
                    "Error in chat",
                    errorText,
                    DiagLog.recent(),
                )
                val title = "Error report — ${device.model}"
                context.startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(CrashReporter.buildGitHubIssueUrl(title, body)),
                    ),
                )
            }
        },
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Text(
            "Report this error",
            style = MaterialTheme.typography.labelSmall,
            color = palette.danger,
        )
    }
}

/** Chevron that rotates 180° when expanded (shared by tool/reasoning disclosures). */
@Composable
private fun RotatingChevron(
    expanded: Boolean,
    tint: Color,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "chevron-rotation",
    )
    Icon(
        imageVector = Icons.Filled.KeyboardArrowDown,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(18.dp).rotate(rotation),
    )
}

/** Collapsible "Thought" disclosure (desktop session-view reasoning lane). */
@Composable
private fun ReasoningDisclosure(part: ReasoningPart) {
    val palette = LocalOcPalette.current
    val haptic = LocalHapticFeedback.current
    var expanded by rememberSaveable(part.id) { mutableStateOf(false) }
    val running = !part.completed
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.extraSmall)
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    expanded = !expanded
                }
                .padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RotatingChevron(
                expanded = expanded,
                tint = palette.textFaint,
                contentDescription = if (expanded) "Collapse thought" else "Expand thought",
            )
            MicroLabel(if (running) "Thinking…" else "Thought", palette.textFaint)
            if (running) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    color = palette.textFaint,
                    strokeWidth = 2.dp,
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Text(
                text = part.text,
                style = MutedItalicStyle,
                color = palette.textMuted,
                modifier = Modifier.padding(start = 26.dp, top = 2.dp, bottom = 4.dp),
            )
        }
    }
}

private fun JsonObject?.stringArg(vararg keys: String): String? {
    if (this == null) return null
    for (key in keys) {
        val value = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (value != null) return value
    }
    return null
}

private fun questionArg(obj: JsonObject?, topLevel: JsonArray?): String? {
    obj.stringArg("question", "text", "prompt")?.let { return it }
    val questions = (obj?.get("questions") as? JsonArray) ?: topLevel
    val first = questions?.firstOrNull()
    (first as? JsonObject)?.stringArg("question", "text", "header", "prompt")?.let { return it }
    (first as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return obj.stringArg("header")
}

/**
 * One-line, Claude/ChatGPT-style summary for a tool call. Pure (no Android APIs):
 * parses [ToolPart.inputPretty] as JSON with kotlinx.serialization. A non-blank
 * but unparseable input falls back to [ToolPart.name]; a parsed-but-incomplete
 * input (or a blank one) degrades to a noun phrase such as "Read file".
 * Unknown tools fall back to [ToolPart.displayTitle].
 */
fun toolSummaryLine(part: ToolPart): String {
    val obj: JsonObject
    var topLevelArray: JsonArray? = null
    if (part.inputPretty.isBlank()) {
        obj = JsonObject(emptyMap())
    } else {
        val element = runCatching { Json.parseToJsonElement(part.inputPretty.trim()) }.getOrNull()
            ?: return part.name
        topLevelArray = element as? JsonArray
        obj = element as? JsonObject ?: JsonObject(emptyMap())
    }
    val path = obj.stringArg("path", "filePath", "file_path", "filepath", "file")
    val command = obj.stringArg("command", "cmd")
    return when (part.name) {
        "read_file" -> path?.let { "Read $it" } ?: "Read file"
        "write_file" -> path?.let { "Wrote $it" } ?: "Wrote file"
        "edit_file" -> path?.let { "Edited $it" } ?: "Edited file"
        "execute_command" -> {
            val firstLine = command?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            firstLine?.let { "Ran ${it.take(64)}" } ?: "Ran command"
        }
        "web_search" -> obj.stringArg("query", "q")?.let { "Searched web: $it" } ?: "Searched web"
        "web_fetch" -> obj.stringArg("url", "href", "link")?.let { "Fetched ${it.take(64)}" } ?: "Fetched URL"
        "list_files" -> "Listed ${path ?: "workspace"}"
        "search_files" -> obj.stringArg("pattern", "regex", "query")
            ?.let { "Searched /$it/" } ?: "Searched files"
        "glob_files" -> obj.stringArg("pattern", "glob")?.let { "Glob $it" } ?: "Glob files"
        "device_info" -> "Device info"
        "debian_install" -> "Installing Debian environment"
        "debian_exec" -> command?.let { "Debian: ${it.take(56)}" } ?: "Debian: command"
        "debian_status" -> "Debian status"
        "debian_remove" -> "Removed Debian environment"
        "ask_user_question" -> questionArg(obj, topLevelArray)
            ?.let { "Asked: ${it.take(56)}" } ?: "Asked question"
        else -> part.displayTitle
    }
}

/**
 * Preview of tool output: first [maxLines] non-blank, trimmed lines joined by
 * "\n"; when more non-blank lines remain, appends "\n… (+N more lines)".
 * Pure (no Android APIs).
 */
fun toolOutputPreview(text: String, maxLines: Int = 6): String {
    if (text.isBlank()) return ""
    val limit = maxLines.coerceAtLeast(0)
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.size <= limit) return lines.joinToString("\n")
    val shown = lines.take(limit)
    val suffix = "… (+${lines.size - limit} more lines)"
    return if (shown.isEmpty()) suffix else shown.joinToString("\n") + "\n" + suffix
}

@Composable
private fun PulsingRunningDot(color: Color) {
    val transition = rememberInfiniteTransition(label = "tool-running")
    val alpha by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tool-running-alpha",
    )
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha)),
    )
}

/**
 * Compact bordered tool-call card, collapsed to a one-line summary by default
 * (desktop/Claude-style): status glyph + [toolSummaryLine] + rotating chevron.
 * Tap expands (animated) to the input/output/error details.
 */
@Composable
fun ToolCard(part: ToolPart, modifier: Modifier = Modifier) {
    val palette = LocalOcPalette.current
    val haptic = LocalHapticFeedback.current
    var expanded by rememberSaveable(part.id) { mutableStateOf(part.status == ToolStatus.Error) }
    val hasBody = part.inputPretty.isNotBlank() || part.inputText.isNotBlank() ||
        part.output.isNotBlank() || !part.error.isNullOrBlank()
    val isError = part.status == ToolStatus.Error
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer1)
            .border(
                1.dp,
                if (isError) palette.danger.copy(alpha = 0.5f) else palette.border,
                MaterialTheme.shapes.small,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = hasBody) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    expanded = !expanded
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.width(18.dp), contentAlignment = Alignment.Center) {
                when (part.status) {
                    ToolStatus.Running -> PulsingRunningDot(palette.accent)
                    ToolStatus.Streaming -> Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(palette.textFaint),
                    )
                    ToolStatus.Completed -> Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "Completed",
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    ToolStatus.Error -> Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Error",
                        tint = palette.danger,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = toolSummaryLine(part),
                style = MonoStyle,
                color = palette.textBase,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (hasBody) {
                RotatingChevron(
                    expanded = expanded,
                    tint = palette.textFaint,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                )
            }
        }
        AnimatedVisibility(
            visible = expanded && hasBody,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(palette.border),
                )
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val input = part.inputPretty.ifBlank { part.inputText }
                    if (input.isNotBlank()) {
                        ToolSectionLabel("Input")
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(palette.layer2)
                                .padding(8.dp),
                        ) {
                            Text(
                                text = input,
                                style = MonoStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
                                color = palette.textMuted,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 320.dp)
                                    .horizontalScroll(rememberScrollState()),
                            )
                        }
                    }
                    if (part.output.isNotBlank()) {
                        ToolSectionLabel("Output")
                        Text(
                            text = toolOutputPreview(part.output),
                            style = MonoStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = palette.textMuted,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    part.error?.takeIf { it.isNotBlank() }?.let { error ->
                        ToolSectionLabel("Error")
                        Text(
                            error,
                            style = MonoStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = palette.danger,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolSectionLabel(text: String) {
    MicroLabel(text, LocalOcPalette.current.textFaint)
}

/**
 * Permission dock — upstream desktop shows these docked above the composer
 * (not as modals): "Allow once / Always / Reject". Reject is the danger action.
 * Flat bordered strip: 1dp strong border, layer1, small clip, 1dp divider.
 *
 * Visibility is caller-gated (ChatScreen only composes this for a pending
 * permission), so the entrance animation is internal: it starts hidden and
 * flips visible on first composition. The public API is unchanged; the exit
 * animation only plays if a future caller keeps it composed while hiding it.
 */
@Composable
fun PermissionDock(
    permission: PermissionUi,
    onReply: (decision: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    var visible by remember(permission.id) { mutableStateOf(false) }
    LaunchedEffect(permission.id) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer1)
            .border(1.dp, palette.borderStrong, MaterialTheme.shapes.small)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "●", style = MonoStyle, color = palette.warning, maxLines = 1)
            Spacer(Modifier.width(8.dp))
            MicroLabel("${permission.title} permission needed", palette.warning)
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
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.border),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onReply("once") },
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                modifier = Modifier.weight(1f),
            ) { Text("Allow once") }
            Button(
                onClick = { onReply("always") },
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.layer3,
                    contentColor = palette.textBase,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                modifier = Modifier.weight(1f),
            ) { Text("Always") }
            TextButton(
                onClick = { onReply("reject") },
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f),
            ) { Text("Reject", color = palette.danger) }
        }
    }
    }
}

/** Thumbnail for an [AttachmentPart]: sampled local decode, video play/duration overlay. */
@Composable
fun AttachmentThumb(part: AttachmentPart, modifier: Modifier = Modifier) {
    val palette = LocalOcPalette.current
    val sourcePath = part.thumbnailPath.ifBlank { part.path }
    var bitmap by remember(sourcePath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(sourcePath) {
        bitmap = withContext(Dispatchers.IO) { decodeSampledBitmap(sourcePath) }
    }
    val isVideo = part.kind == AttachmentKind.VIDEO
    val durationLabel = part.durationMs.takeIf { it > 0L }?.let { formatAttachmentDuration(it) }
    BoxWithConstraints(
        modifier = modifier.background(palette.layer2),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = part.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (!isVideo) {
            Text(
                text = part.name.ifBlank { "?" }.take(1).uppercase(),
                style = MonoStyle,
                color = palette.textFaint,
                maxLines = 1,
            )
        }
        if (isVideo) {
            val compact = maxWidth < 100.dp
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(if (compact) 22.dp else 40.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Video",
                    tint = Color.White,
                    modifier = Modifier.size(if (compact) 14.dp else 22.dp),
                )
            }
            durationLabel?.let { label ->
                Text(
                    text = label,
                    style = MicroMonoStyle,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
    }
}

private fun formatAttachmentDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
    }
}

private fun decodeSampledBitmap(path: String, maxDimension: Int = 512): Bitmap? {
    if (path.isBlank()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sampleSize = 1
    while (longest / sampleSize > maxDimension) sampleSize *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()
}

/**
 * Tool-approval dock (standalone/direct mode): bordered strip docked above the
 * composer, mirroring [PermissionDock]. Allow is the accent/primary action,
 * Deny is the danger outline.
 */
@Composable
fun ToolApprovalDock(
    name: String,
    argsPreview: String,
    onResolve: (allowed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer1)
            .border(1.dp, palette.borderStrong, MaterialTheme.shapes.small)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "●", style = MonoStyle, color = palette.warning, maxLines = 1)
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Allow tool? $name",
                style = MonoStyle,
                color = palette.textBase,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (argsPreview.isNotBlank()) {
            Text(
                text = argsPreview,
                style = MonoStyle,
                color = palette.textMuted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.border),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onResolve(true) },
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                modifier = Modifier.weight(1f),
            ) { Text("Allow") }
            OutlinedButton(
                onClick = { onResolve(false) },
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.danger),
                border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.6f)),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                modifier = Modifier.weight(1f),
            ) { Text("Deny", color = palette.danger) }
        }
    }
}

/**
 * Composer footer strip (additive, for ChatScreen adoption):
 * mono 11sp `agent · model · status` left, hints right-aligned.
 * [modelLabel] may be a full `provider/model` ref; the provider prefix is stripped.
 */
@Composable
fun ComposerFooterStrip(
    agentId: String?,
    modelLabel: String?,
    statusText: String? = null,
    busy: Boolean = false,
    hint: String? = null,
    onAgentClick: (() -> Unit)? = null,
    onModelClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    val agentMod = if (onAgentClick != null) {
        Modifier.clickable { onAgentClick() }
    } else {
        Modifier
    }
    val modelMod = if (onModelClick != null) {
        Modifier.clickable { onModelClick() }
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (agentId != null) {
            AgentDot(agentId)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = Agent.fromId(agentId).label.uppercase(),
            style = MicroMonoStyle,
            color = palette.textMuted,
            maxLines = 1,
            modifier = agentMod,
        )
        Text(" · ", style = MicroMonoStyle, color = palette.textFaint, maxLines = 1)
        Text(
            text = modelLabel?.substringAfter('/')?.ifBlank { null } ?: "default model",
            style = MicroMonoStyle,
            color = palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modelMod.weight(1f, fill = false),
        )
        statusText?.takeIf { it.isNotBlank() }?.let { status ->
            Text(
                text = " · $status",
                style = MicroMonoStyle,
                color = if (busy) palette.warning else palette.textFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = hint ?: if (busy) "■ stop" else "↵ send · + attach",
            style = MicroMonoStyle,
            color = palette.textFaint,
            maxLines = 1,
        )
    }
}

/**
 * Bordered prompt box (additive; the live composer currently lives in
 * ChatScreen.kt). 1dp [borderStrong] edge, layer1 fill, small clip:
 * input row, 1dp divider, then [ComposerFooterStrip]. For ChatScreen
 * adoption map 1:1 onto its state — draft/onValueChange, send/interrupt,
 * busy, "Message ${agent}…" placeholder, agentId/modelRef, attach toggle
 * and clear, agent/model sheet openers.
 */
@Composable
fun ComposerBox(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    placeholder: String,
    agentId: String?,
    modelLabel: String?,
    busy: Boolean = false,
    onInterrupt: (() -> Unit)? = null,
    statusText: String? = null,
    hint: String? = null,
    onAttach: (() -> Unit)? = null,
    attachmentName: String? = null,
    onClearAttachment: (() -> Unit)? = null,
    onAgentClick: (() -> Unit)? = null,
    onModelClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer1)
            .border(1.dp, palette.borderStrong, MaterialTheme.shapes.small),
    ) {
        attachmentName?.let { name ->
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(name, style = MonoStyle, color = palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(
                    onClick = { onClearAttachment?.invoke() },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Remove attachment", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(palette.border),
            )
        }
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (onAttach != null) {
                IconButton(onClick = onAttach) {
                    Icon(Icons.Filled.Add, contentDescription = "Attach file", tint = palette.textMuted)
                }
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.textBase),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 24.dp, max = 120.dp),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textFaint,
                            )
                        }
                        inner()
                    }
                },
            )
            if (busy && onInterrupt != null) {
                IconButton(onClick = onInterrupt) {
                    Box(
                        Modifier
                            .size(14.dp)
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(palette.danger),
                    )
                }
            } else {
                IconButton(onClick = onSend, enabled = value.isNotBlank()) {
                    Icon(
                        Icons.Filled.Send,
                        contentDescription = "Send",
                        tint = if (value.isBlank()) palette.textFaint else palette.accent,
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.border),
        )
        ComposerFooterStrip(
            agentId = agentId,
            modelLabel = modelLabel,
            statusText = statusText,
            busy = busy,
            hint = hint,
            onAgentClick = onAgentClick,
            onModelClick = onModelClick,
        )
    }
}
