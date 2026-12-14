package dev.opendroid.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opendroid.app.data.attachments.AttachmentStore
import dev.opendroid.app.domain.Agent
import dev.opendroid.app.domain.ChatMessage
import dev.opendroid.app.domain.ConnectionState
import dev.opendroid.app.domain.MessageKind
import dev.opendroid.app.domain.ModelItem
import dev.opendroid.app.domain.TextPart
import dev.opendroid.app.ui.components.AgentDot
import dev.opendroid.app.ui.components.AttachmentThumb
import dev.opendroid.app.ui.components.DiffFileView
import dev.opendroid.app.ui.components.MessageRow
import dev.opendroid.app.ui.components.PermissionDock
import dev.opendroid.app.ui.components.ToolApprovalDock
import dev.opendroid.app.ui.theme.LocalOcPalette
import dev.opendroid.app.ui.theme.MicroMonoStyle
import dev.opendroid.app.ui.theme.MonoStyle
import dev.opendroid.app.viewmodel.ChatViewModel
import dev.opendroid.app.viewmodel.PendingQuestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    title: String,
    onBack: () -> Unit,
    onOpenDiff: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val pendingAttachments by viewModel.pendingAttachments.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()
    val pendingQuestion by viewModel.pendingQuestion.collectAsStateWithLifecycle()
    val palette = LocalOcPalette.current
    val listState = rememberLazyListState()
    val hapticFeedback = LocalHapticFeedback.current
    val sendInteractionSource = remember { MutableInteractionSource() }
    val sendPressed by sendInteractionSource.collectIsPressedAsState()
    val sendScale by animateFloatAsState(if (sendPressed) 0.88f else 1f, label = "sendScale")

    var draft by remember { mutableStateOf("") }
    var attachError by remember { mutableStateOf<String?>(null) }
    var importingAttachment by remember { mutableStateOf(false) }
    var showAgents by remember { mutableStateOf(false) }
    var showModels by remember { mutableStateOf(false) }

    val importContext = LocalContext.current.applicationContext
    val composeScope = rememberCoroutineScope()
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4),
    ) { uris ->
        if (uris.isNotEmpty()) {
            attachError = null
            composeScope.launch {
                importingAttachment = true
                var firstFailure: String? = null
                val imported = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        runCatching { AttachmentStore.import(importContext, uri) }
                            .onFailure { error ->
                                if (firstFailure == null) {
                                    firstFailure = error.message ?: error.javaClass.simpleName
                                }
                            }
                            .getOrNull()
                    }
                }
                importingAttachment = false
                if (imported.isNotEmpty()) viewModel.addPendingAttachments(imported)
                if (imported.size < uris.size) {
                    attachError = if (imported.isEmpty()) {
                        "Couldn't import attachment: ${firstFailure ?: "unknown error"}"
                    } else {
                        "Imported ${imported.size} of ${uris.size} attachments. Failed: ${firstFailure ?: "unknown error"}"
                    }
                }
            }
        }
    }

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
                            modifier = Modifier.animateItem(),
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

            // Standalone tool-approval dock — also above the composer.
            AnimatedVisibility(
                visible = pendingApproval != null,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                pendingApproval?.let { approval ->
                    ToolApprovalDock(
                        name = approval.name,
                        argsPreview = approval.argsPreview,
                        onResolve = { allowed -> viewModel.resolveApproval(allowed) },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }

            AnimatedVisibility(
                visible = pendingQuestion != null,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                pendingQuestion?.let { question ->
                    PendingQuestionCard(
                        question = question,
                        onAnswer = { answer -> viewModel.answerQuestion(answer) },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }

            // Composer
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .background(palette.bgBase)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                attachError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    )
                }
                if (importingAttachment) {
                    Text(
                        text = "Importing attachment…",
                        style = MonoStyle,
                        color = palette.textMuted,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
                if (pendingAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pendingAttachments.forEach { part ->
                            Box(Modifier.size(56.dp)) {
                                AttachmentThumb(
                                    part = part,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(MaterialTheme.shapes.small)
                                        .border(1.dp, palette.border, MaterialTheme.shapes.small),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.55f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    IconButton(
                                        onClick = { viewModel.removePendingAttachment(part.id) },
                                        modifier = Modifier.size(20.dp),
                                        enabled = !state.busy,
                                    ) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = "Remove attachment",
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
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
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    IconButton(
                        onClick = {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            attachError = null
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                            )
                        },
                        enabled = !state.busy && !importingAttachment,
                    ) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = "Attach photo or video",
                            tint = if (state.busy || importingAttachment) palette.textFaint else palette.textMuted,
                        )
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
                                if (draft.isEmpty() && pendingAttachments.isEmpty()) {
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
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.send(draft)
                                draft = ""
                                attachError = null
                            },
                            enabled = draft.isNotBlank() || pendingAttachments.isNotEmpty(),
                            interactionSource = sendInteractionSource,
                            modifier = Modifier.graphicsLayer {
                                scaleX = sendScale
                                scaleY = sendScale
                            },
                        ) {
                            Icon(
                                Icons.Filled.Send,
                                contentDescription = "Send",
                                tint = if (draft.isBlank() && pendingAttachments.isEmpty()) palette.textFaint else palette.accent,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChipButton(
                        label = Agent.fromId(state.agentId).label,
                        leadingDot = { AgentDot(state.agentId) },
                        onClick = { showAgents = true },
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable { showModels = true }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = models.firstOrNull { it.matchesRef(state.modelRef) }?.label
                                ?: state.modelRef?.substringAfter('/')?.takeIf { it.isNotBlank() }
                                ?: "Default model",
                            style = MonoStyle,
                            color = palette.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            Icons.Filled.ArrowDropDown,
                            contentDescription = "Choose model",
                            tint = palette.textFaint,
                            modifier = Modifier.size(18.dp),
                        )
                    }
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
            isConnecting = state.connection == ConnectionState.Connecting,
            fetchModels = { viewModel.refreshModels() },
            onDismiss = { showModels = false },
            onSelect = {
                viewModel.selectModel(it)
                showModels = false
            },
        )
    }
}

@Composable
private fun PendingQuestionCard(
    question: PendingQuestion,
    onAnswer: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOcPalette.current
    val haptic = LocalHapticFeedback.current
    var selectedOptionIndex by remember(question) { mutableStateOf<Int?>(null) }
    var customSelected by remember(question) { mutableStateOf(false) }
    var customText by remember(question) { mutableStateOf("") }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer1)
            .border(1.dp, palette.borderStrong, MaterialTheme.shapes.small)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text = "QUESTION", style = MicroMonoStyle, color = palette.accent, maxLines = 1)
        Text(
            text = question.question,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textBase,
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            question.options.forEachIndexed { index, option ->
                QuestionOptionRow(
                    text = option,
                    selected = selectedOptionIndex == index,
                    showEditIcon = false,
                    onClick = {
                        selectedOptionIndex = index
                        customSelected = false
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onAnswer(option)
                    },
                )
            }
            QuestionOptionRow(
                text = "Other — type your own answer",
                selected = customSelected,
                showEditIcon = true,
                onClick = {
                    customSelected = true
                    selectedOptionIndex = null
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
            )
        }
        AnimatedVisibility(
            visible = customSelected,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    placeholder = { Text("Your answer") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onAnswer(customText.trim())
                    },
                    enabled = customText.isNotBlank(),
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
                ) { Text("Send") }
            }
        }
    }
}

@Composable
private fun QuestionOptionRow(
    text: String,
    selected: Boolean,
    showEditIcon: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalOcPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val filled = pressed || selected
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .border(1.5.dp, if (filled) palette.accent else palette.textMuted, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (filled) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(palette.accent))
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textBase,
            modifier = Modifier.weight(1f),
        )
        if (showEditIcon) {
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Filled.Edit,
                contentDescription = "Type your own answer",
                tint = if (selected) palette.accent else palette.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }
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
    models: List<ModelItem>,
    currentRef: String?,
    isConnecting: Boolean,
    fetchModels: suspend () -> List<ModelItem>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val palette = LocalOcPalette.current
    var query by remember { mutableStateOf("") }
    var fetchedModels by remember { mutableStateOf<List<ModelItem>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }

    val allModels = fetchedModels?.takeIf { it.isNotEmpty() } ?: models
    val showLoading = loading || (allModels.isEmpty() && isConnecting)

    LaunchedEffect(attempt) {
        if (allModels.isNotEmpty()) return@LaunchedEffect
        loading = true
        loadError = null
        try {
            fetchedModels = fetchModels()
        } catch (e: Exception) {
            loadError = e.message?.takeIf { it.isNotBlank() } ?: "Unknown error"
        }
        loading = false
    }

    val filtered = remember(allModels, query) {
        val q = query.trim()
        val base = if (q.isBlank()) allModels else allModels.filter {
            it.id.contains(q, ignoreCase = true) ||
                it.name.contains(q, ignoreCase = true) ||
                it.label.contains(q, ignoreCase = true) ||
                it.ref.contains(q, ignoreCase = true) ||
                it.providerID.contains(q, ignoreCase = true) ||
                (it.family?.contains(q, ignoreCase = true) ?: false) ||
                (it.description?.contains(q, ignoreCase = true) ?: false)
        }
        base.sortedWith(
            compareBy(
                { it.providerID.lowercase() },
                { it.label.lowercase() },
                { it.id.lowercase() },
            )
        )
    }
    val grouped = remember(filtered) { filtered.groupBy { it.providerID } }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.layer1) {
        Column(
            Modifier
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .heightIn(max = 560.dp)
                .imePadding(),
        ) {
            Text("Model", style = MaterialTheme.typography.titleMedium, color = palette.textBase)
            if (allModels.isNotEmpty()) {
                Text(
                    "${allModels.size} models · tap to switch",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textFaint,
                )
            }
            Spacer(Modifier.height(10.dp))
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search models") },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = palette.textFaint, modifier = Modifier.size(20.dp))
                },
                trailingIcon = {
                    if (query.isNotBlank()) {
                        IconButton(onClick = { query = "" }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = palette.textMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            when {
                showLoading && filtered.isEmpty() -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 20.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = palette.textFaint,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Loading models…", style = MaterialTheme.typography.bodyMedium, color = palette.textMuted)
                    }
                }
                allModels.isEmpty() -> {
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            if (loadError != null) "Couldn't load models: $loadError"
                            else "No models returned yet (plugins may still be loading).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (loadError != null) palette.danger else palette.textMuted,
                        )
                        TextButton(
                            onClick = {
                                fetchedModels = null
                                loadError = null
                                attempt++
                            },
                        ) {
                            Text("Retry", color = palette.accent)
                        }
                    }
                }
                filtered.isEmpty() -> {
                    Text(
                        "No models match \"${query.trim()}\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                else -> {
                    LazyColumn {
                        grouped.forEach { (providerID, groupModels) ->
                            if (grouped.size > 1) {
                                item(key = "header:$providerID") {
                                    Text(
                                        providerID.ifBlank { "provider" },
                                        style = MonoStyle,
                                        color = palette.textFaint,
                                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                                    )
                                }
                            }
                            items(groupModels, key = { it.ref }) { model ->
                                val isActive = model.matchesRef(currentRef)
                                var rowModifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable { onSelect(model.ref) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp)
                                if (isActive) rowModifier = rowModifier.background(palette.layer2)
                                Row(
                                    modifier = rowModifier,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            model.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (isActive) palette.accent else palette.textBase,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            model.ref,
                                            style = MonoStyle,
                                            color = palette.textFaint,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    model.contextLimit?.takeIf { it > 0 }?.let { limit ->
                                        ModelBadge(formatContextBadge(limit))
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    if (model.vision) {
                                        ModelBadge("vision")
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    if (model.reasoning) {
                                        ModelBadge("reasoning")
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    if (model.toolCalling) {
                                        ModelBadge("tools")
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    if (model.contextLimit == null && !model.vision && !model.reasoning && !model.toolCalling) {
                                        model.family?.takeIf { it.isNotBlank() }?.let { family ->
                                            ModelBadge(family)
                                            Spacer(Modifier.width(6.dp))
                                        }
                                    }
                                    if (isActive) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = "Selected",
                                            tint = palette.accent,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ModelBadge(text: String) {
    val palette = LocalOcPalette.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = palette.textMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .background(palette.layer3)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

private fun formatContextBadge(limit: Int): String = when {
    limit >= 1_000_000 -> {
        val millions = String.format(java.util.Locale.US, "%.1f", limit / 1_000_000.0).removeSuffix(".0")
        "${millions}M ctx"
    }
    limit >= 1_000 -> "${limit / 1_000}K ctx"
    else -> "$limit ctx"
}

private fun ModelItem.matchesRef(ref: String?): Boolean {
    if (ref.isNullOrBlank()) return false
    if (this.ref == ref || id == ref) return true
    return ref.substringBefore('/') == providerID && ref.substringAfter('/') == id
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
