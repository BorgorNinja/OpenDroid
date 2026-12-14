package dev.opendroid.app.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted,
                modifier = modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(palette.layer1)
                    .border(1.dp, palette.border, MaterialTheme.shapes.small)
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
                .clip(MaterialTheme.shapes.extraSmall)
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

/** Compact bordered tool-call row: status glyph + mono name, expandable body. */
@Composable
fun ToolCard(part: ToolPart, modifier: Modifier = Modifier) {
    val palette = LocalOcPalette.current
    var expanded by rememberSaveable(part.id) { mutableStateOf(part.status == ToolStatus.Error) }
    val statusColor = when (part.status) {
        ToolStatus.Completed -> palette.success
        ToolStatus.Error -> palette.danger
        else -> palette.warning
    }
    val glyph = when (part.status) {
        ToolStatus.Completed -> "✓"
        ToolStatus.Error -> "✗"
        else -> "●"
    }
    val hasBody = part.inputPretty.isNotBlank() || part.inputText.isNotBlank() ||
        part.output.isNotBlank() || !part.error.isNullOrBlank()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer1)
            .border(
                1.dp,
                if (part.status == ToolStatus.Error) palette.danger.copy(alpha = 0.5f) else palette.border,
                MaterialTheme.shapes.small,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = hasBody) { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.width(18.dp), contentAlignment = Alignment.Center) {
                Text(text = glyph, style = MonoStyle, color = statusColor, maxLines = 1)
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = part.displayTitle,
                style = MonoStyle,
                color = palette.textBase,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (part.status == ToolStatus.Streaming || part.status == ToolStatus.Running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp), color = palette.warning, strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(4.dp))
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
}

@Composable
private fun ToolSectionLabel(text: String) {
    MicroLabel(text, LocalOcPalette.current.textFaint)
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
 * Flat bordered strip: 1dp strong border, layer1, small clip, 1dp divider.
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
