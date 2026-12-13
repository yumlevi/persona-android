package com.persona.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.persona.android.AppUiState
import com.persona.android.model.*
import com.persona.android.shader.ChromaticMeniscusOrb
import com.persona.android.shader.ChromaticMeniscusOrbMark
import com.persona.android.ui.components.InlineWidgetCard
import com.persona.android.ui.components.MarkdownTextBlock
import com.persona.android.ui.components.MessageParser
import com.persona.android.ui.theme.LocalLumina
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.max

private data class PendingMessageDeleteAction(
    val dbMessageId: Long,
    val rewind: Boolean
)

@Composable
fun ChatScreen(
    state: AppUiState,
    onOpenThreads: () -> Unit,
    onOpenVoice: () -> Unit,
    onNewChat: () -> Unit,
    onUpdateDraft: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickAttachment: () -> Unit,
    onRemoveAttachment: (Int) -> Unit,
    onToggleDictation: () -> Unit,
    onPlayAudio: (ChatMessage) -> Unit,
    onWidgetAction: (String) -> Unit,
    onAnswerAskUser: (String) -> Unit,
    onToggleUltra: () -> Unit,
    onSetEffort: (String) -> Unit,
    onToggleAuthProfile: () -> Unit,
    onDeleteMessage: (Long, Boolean) -> Unit,
    onCancelWakeup: (Long) -> Unit,
    onApproveTool: (String, Boolean, Boolean) -> Unit
) {
    val lu = LocalLumina.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var heroPulse by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<PendingMessageDeleteAction?>(null) }

    val isHome = state.messages.isEmpty()
    val isOfflineCli = state.isViewingCliSession && !state.cliConnected

    // Sticky-scroll state machine (matching Persona Desktop v0.5.7):
    // Uses pixel-accurate bottom proximity (works even inside tall >1-screen messages),
    // ignores programmatic scrolls via interactionSource drag tracking, and anchors to a
    // dedicated 1dp trailing sentinel item so offset=0 always reaches the true bottom.
    var isPinnedToBottom by remember(state.activeSessionId) { mutableStateOf(true) }
    var prevMsgCount by remember(state.activeSessionId) { mutableIntStateOf(0) }
    var isProgrammaticScroll by remember(state.activeSessionId) { mutableStateOf(false) }

    val density = LocalDensity.current
    val nearBottomThresholdPx = remember(density) { with(density) { 72.dp.roundToPx() } }

    val isAtBottom by remember(nearBottomThresholdPx) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = layout.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                val atLastItem = lastVisible.index >= total - 1
                val bottomPixel = lastVisible.offset + lastVisible.size
                val viewportEnd = layout.viewportEndOffset
                atLastItem && (bottomPixel <= viewportEnd + nearBottomThresholdPx)
            }
        }
    }

    // Only unpin on genuine user drag away from bottom; re-pin once user scrolls back to bottom.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                isProgrammaticScroll = false
            }
        }
    }

    LaunchedEffect(listState.isScrollInProgress, isAtBottom, isProgrammaticScroll) {
        if (!isProgrammaticScroll) {
            if (listState.isScrollInProgress) {
                if (!isAtBottom) isPinnedToBottom = false
            } else if (isAtBottom) {
                isPinnedToBottom = true
            }
        }
    }

    suspend fun scrollToVeryBottom(animate: Boolean) {
        if (state.messages.isEmpty()) return
        // Index == state.messages.size is the trailing "bottom-anchor" 1dp sentinel item.
        val anchorIdx = state.messages.size
        isProgrammaticScroll = true
        try {
            if (animate) {
                listState.animateScrollToItem(anchorIdx, scrollOffset = 0)
            } else {
                listState.scrollToItem(anchorIdx, scrollOffset = 0)
            }
        } finally {
            isProgrammaticScroll = false
        }
    }

    // Jump cleanly to very bottom when switching conversations
    LaunchedEffect(state.activeSessionId) {
        isPinnedToBottom = true
        prevMsgCount = state.messages.size
        if (state.messages.isNotEmpty()) {
            withFrameNanos { }
            scrollToVeryBottom(animate = false)
        }
    }

    // Pin to very bottom on initial history hydration (empty -> non-empty), user send, or new msg while pinned
    val lastMsg = state.messages.lastOrNull()
    val lastLen = lastMsg?.text?.length ?: 0
    val lastThinkingLen = lastMsg?.thinking?.length ?: 0
    val lastToolCount = lastMsg?.toolCalls?.size ?: 0
    LaunchedEffect(state.activeSessionId, state.messages.size) {
        val count = state.messages.size
        val hydratedFromEmpty = prevMsgCount == 0 && count > 0
        prevMsgCount = count
        if (count > 0) {
            if (hydratedFromEmpty) {
                isPinnedToBottom = true
                // Wait two frames so LazyColumn mounts and measures after isHome flips false
                withFrameNanos { }
                scrollToVeryBottom(animate = false)
                withFrameNanos { }
                if (isPinnedToBottom) scrollToVeryBottom(animate = false)
            } else if (lastMsg?.role == "user") {
                isPinnedToBottom = true
                withFrameNanos { }
                scrollToVeryBottom(animate = true)
            } else if (isPinnedToBottom) {
                scrollToVeryBottom(animate = false)
            }
        }
    }

    // While streaming, only keep bottom pinned if user hasn't scrolled up
    LaunchedEffect(lastLen, lastThinkingLen, lastToolCount) {
        if (state.messages.isNotEmpty() && isPinnedToBottom) {
            scrollToVeryBottom(animate = false)
        }
    }

    // Keep latest message visible when the soft keyboard opens (if pinned to bottom)
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    LaunchedEffect(imeBottomPx > 0) {
        if (imeBottomPx > 0 && state.messages.isNotEmpty() && isPinnedToBottom) {
            scrollToVeryBottom(animate = true)
        }
    }

    // Confirmation dialog before deleting or rewinding a message
    pendingDelete?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = if (state.oledBlack) Color(0xFF0C0C12) else Color(0xFF181822),
            titleContentColor = Color.White,
            textContentColor = lu.soft,
            title = {
                Text(
                    text = if (action.rewind) "Rewind conversation to here?" else "Delete this message?",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = if (action.rewind) {
                        "This removes this message and every message after it, and cleans related memory from those turns."
                    } else {
                        "This permanently removes this message from the conversation history."
                    },
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteMessage(action.dbMessageId, action.rewind)
                        pendingDelete = null
                    }
                ) {
                    Text(
                        text = if (action.rewind) "Rewind" else "Delete",
                        color = lu.danger,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = lu.muted)
                }
            }
        )
    }

    val topScrim = if (isHome) {
        Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
    } else if (state.oledBlack) {
        Brush.verticalGradient(listOf(Color(0xE6000000), Color(0x6B000000), Color.Transparent))
    } else {
        Brush.verticalGradient(listOf(Color(0xDB111117), Color(0x5C111117), Color.Transparent))
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Minimal floating Lumina mobile top bar: circular menu · clean title · sync dot · circular voice & compose
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(topScrim)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularTopButton(
                icon = Icons.Rounded.Menu,
                contentDescription = "Threads",
                onClick = onOpenThreads
            )

            Spacer(Modifier.width(12.dp))

            if (!isHome || state.isViewingCliSession) {
                Column(modifier = Modifier.weight(1f)) {
                    val activeCli = state.activeCliSummary
                    val activeChat = state.webChats.firstOrNull { it.sessionId == state.activeSessionId }
                    val title = when {
                        state.isViewingCliSession -> activeCli?.title?.takeIf { it.isNotBlank() }
                            ?: activeCli?.project?.takeIf { it.isNotBlank() }
                            ?: "CLI Session"
                        else -> activeChat?.title?.takeIf { it.isNotBlank() } ?: "New chat"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        ConnectionStatusDot(connectionState = state.connectionState)
                        Text(
                            text = title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = (-0.25).sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (state.isViewingCliSession && activeCli != null) {
                        val kindLabel = if (activeCli.clientKind.equals("desktop", ignoreCase = true)) "Desktop" else "Code"
                        val isOnlineNow = state.cliConnected
                        val onlineLabel = if (isOnlineNow) "online" else "offline"
                        val branchPart = buildString {
                            if (activeCli.project.isNotBlank()) append(" · ${activeCli.project}")
                            if (activeCli.branch.isNotBlank()) append(" (${activeCli.branch})")
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(top = 1.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isOnlineNow) lu.success else lu.muted)
                            )
                            Text(
                                text = "$kindLabel · $onlineLabel$branchPart",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (isOnlineNow) lu.accentCyan else lu.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        val subtitle = when {
                            state.activeToolName != null -> "Running ${state.activeToolName}…"
                            state.isStreaming -> "Thinking…"
                            state.connectionState == ConnectionState.RECONNECTING -> "Reconnecting…"
                            state.connectionState == ConnectionState.DISCONNECTED -> "Offline"
                            state.connectionState != ConnectionState.CONNECTED -> "Connecting…"
                            else -> null
                        }
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = when {
                                    state.connectionState == ConnectionState.CONNECTED -> lu.accentCyan
                                    state.connectionState == ConnectionState.DISCONNECTED -> lu.danger
                                    else -> lu.warn
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            CircularTopButton(
                icon = Icons.Rounded.GraphicEq,
                contentDescription = "Voice mode",
                onClick = onOpenVoice
            )
            if (!isHome) {
                Spacer(Modifier.width(8.dp))
                CircularTopButton(
                    icon = Icons.Rounded.Edit,
                    contentDescription = "New chat",
                    onClick = onNewChat
                )
            }
        }

        // Stage: calm centered Lumina Home (live WebGL Chromatic Meniscus Orb + greeting) OR message stream
        if (isHome) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 52.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(CircleShape)
                            .clickable { heroPulse++ },
                        contentAlignment = Alignment.Center
                    ) {
                        ChromaticMeniscusOrb(
                            prismState = state.prismState,
                            pulseSignal = heroPulse,
                            modifier = Modifier.size(92.dp)
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = greetingFor(state.username),
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = (-0.6).sp,
                        color = Color.White
                    )
                    if (state.connectionState != ConnectionState.CONNECTED) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            ConnectionStatusDot(connectionState = state.connectionState)
                            Text(
                                text = when (state.connectionState) {
                                    ConnectionState.RECONNECTING -> "Reconnecting…"
                                    ConnectionState.DISCONNECTED -> "Offline"
                                    else -> "Connecting to ${state.agentDisplayName}…"
                                },
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = lu.muted
                            )
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        ChatMessageItem(
                            msg = msg,
                            prismState = state.prismState,
                            oledBlack = state.oledBlack,
                            serverUrl = state.serverUrl,
                            canMutateMessages = !state.isStreaming && !isOfflineCli,
                            onPlayAudio = { onPlayAudio(msg) },
                            onWidgetAction = onWidgetAction,
                            onRequestDelete = { dbId, rewind ->
                                pendingDelete = PendingMessageDeleteAction(dbId, rewind)
                            }
                        )
                    }
                    item(key = "bottom-anchor") {
                        Spacer(Modifier.height(1.dp))
                    }
                }

                // Floating jump-to-bottom pill when user scrolled up to read earlier history
                androidx.compose.animation.AnimatedVisibility(
                    visible = !isPinnedToBottom && !isAtBottom && state.messages.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xD90C0C14),
                        border = BorderStroke(1.dp, lu.borderStrong),
                        modifier = Modifier
                            .size(36.dp)
                            .clickable {
                                isPinnedToBottom = true
                                scope.launch {
                                    scrollToVeryBottom(animate = true)
                                }
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Scroll to latest",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Collapsible Sub-Agent Worker Dock (when active subagents exist for this session)
        AnimatedVisibility(
            visible = state.activeSubagents.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            SubagentDock(
                workers = state.activeSubagents,
                oledBlack = state.oledBlack
            )
        }

        // Pending Scheduled Wakeups Banner
        AnimatedVisibility(
            visible = state.activeWakeups.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            PendingWakeupsBanner(
                wakeups = state.activeWakeups,
                onCancelWakeup = onCancelWakeup
            )
        }

        // CLI Tool Approval Card
        AnimatedVisibility(
            visible = state.pendingToolApprovals.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            state.pendingToolApprovals.firstOrNull()?.let { approval ->
                ToolApprovalCard(
                    approval = approval,
                    pendingCount = state.pendingToolApprovals.size,
                    onApprove = onApproveTool
                )
            }
        }

        // Interactive ask_user prompt card if waiting for an answer
        AnimatedVisibility(
            visible = state.pendingAskUser != null,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            state.pendingAskUser?.let { ask ->
                AskUserCard(prompt = ask, onAnswer = onAnswerAskUser)
            }
        }

        // Pending attachment chips
        AnimatedVisibility(visible = state.pendingAttachments.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(state.pendingAttachments) { idx, att ->
                    InputChip(
                        selected = true,
                        onClick = { onRemoveAttachment(idx) },
                        label = { Text(att.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "Remove",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
            }
        }

        // Offline read-only banner for disconnected Persona Code / Desktop sessions
        if (isOfflineCli) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (state.oledBlack) Color(0xCC0D0D14) else Color(0xD9181822),
                border = BorderStroke(1.dp, lu.borderStrong),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = lu.muted,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "This Persona Code / Desktop session is offline. Reconnect it to keep chatting.",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        color = lu.soft,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else {
            // Compact Lumina Controls Bar (Profile / Effort / Ultra)
            ComposerControlsStrip(
                showProfileChip = state.role != "webapp",
                activeAuthProfile = state.activeAuthProfile,
                activeEffortLevel = state.activeEffortLevel,
                isActiveUltra = state.isActiveUltra,
                onToggleAuthProfile = onToggleAuthProfile,
                onSetEffort = onSetEffort,
                onToggleUltra = onToggleUltra
            )

            // Sleek floating single-pill Lumina composer hovering directly over the bottom fluted prism
            val canSend = state.composerDraft.isNotBlank() || state.pendingAttachments.isNotEmpty()
            val composerBg = if (state.oledBlack) Color(0xCC06060A) else Color(0xD916161E)
            val composerBorder = if (state.isStreaming) {
                lu.accentCyan.copy(alpha = 0.45f)
            } else {
                Color(0x28FFFFFF)
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 10.dp),
                shape = RoundedCornerShape(28.dp),
                color = composerBg,
                border = BorderStroke(1.dp, composerBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 7.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    // Circular + attach button
                    Surface(
                        shape = CircleShape,
                        color = Color(0x14FFFFFF),
                        modifier = Modifier
                            .size(38.dp)
                            .clickable(onClick = onPickAttachment)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = "Attach",
                                tint = lu.soft,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Spacer(Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 38.dp)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (state.composerDraft.isEmpty()) {
                            Text(
                                text = "Message ${state.agentDisplayName}…",
                                fontSize = 15.5.sp,
                                color = lu.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = state.composerDraft,
                            onValueChange = onUpdateDraft,
                            textStyle = TextStyle(
                                color = Color.White,
                                fontSize = 15.5.sp,
                                lineHeight = 22.sp
                            ),
                            cursorBrush = SolidColor(lu.accentCyan),
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(Modifier.width(6.dp))

                    // Circular mic dictate button
                    Surface(
                        shape = CircleShape,
                        color = if (state.isRecording) lu.danger.copy(alpha = 0.22f) else Color(0x14FFFFFF),
                        modifier = Modifier
                            .size(38.dp)
                            .clickable(onClick = onToggleDictation)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (state.isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = "Dictate",
                                tint = if (state.isRecording) lu.danger else lu.soft,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(Modifier.width(6.dp))

                    // Send / Stop circular action button
                    if (state.isStreaming) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF1A070C),
                            border = BorderStroke(1.dp, lu.danger.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .size(38.dp)
                                .clickable(onClick = onStop)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Stop,
                                    contentDescription = "Stop",
                                    tint = lu.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = if (canSend) Color.White else Color(0x14FFFFFF),
                            modifier = Modifier
                                .size(38.dp)
                                .clickable(enabled = canSend, onClick = onSend)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.ArrowUpward,
                                    contentDescription = "Send",
                                    tint = if (canSend) Color(0xFF0A0A10) else lu.muted,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusDot(connectionState: ConnectionState) {
    val lu = LocalLumina.current
    val isPulsing = connectionState == ConnectionState.CONNECTING || connectionState == ConnectionState.RECONNECTING
    val dotColor = when (connectionState) {
        ConnectionState.CONNECTED -> lu.success
        ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> lu.warn
        ConnectionState.DISCONNECTED, ConnectionState.AUTH_REQUIRED -> lu.danger
    }
    val alpha = if (isPulsing) {
        val transition = rememberInfiniteTransition(label = "connPulse")
        val a by transition.animateFloat(
            initialValue = 0.3f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750),
                repeatMode = RepeatMode.Reverse
            ),
            label = "connAlpha"
        )
        a
    } else 1f

    Box(
        modifier = Modifier
            .size(7.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(dotColor)
    )
}

@Composable
private fun CircularTopButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = Color(0x18FFFFFF),
        border = BorderStroke(1.dp, Color(0x16FFFFFF)),
        modifier = Modifier
            .size(40.dp)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = Color.White,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

private fun greetingFor(username: String): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val base = when {
        hour < 5 -> "Late night"
        hour < 12 -> "Good morning"
        hour < 18 -> "Good afternoon"
        else -> "Good evening"
    }
    val clean = username.trim()
    return if (clean.isNotEmpty()) "$base, $clean" else base
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatMessageItem(
    msg: ChatMessage,
    prismState: PrismState,
    oledBlack: Boolean,
    serverUrl: String,
    canMutateMessages: Boolean,
    onPlayAudio: () -> Unit,
    onWidgetAction: (String) -> Unit,
    onRequestDelete: (dbMessageId: Long, rewind: Boolean) -> Unit
) {
    val lu = LocalLumina.current
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val isUser = msg.role == "user"
    val isToolRun = msg.role == "tool_run"
    val isSystem = msg.role == "system"
    val dbId = msg.dbMessageId

    if (isToolRun) {
        ToolRunGroupCard(msg = msg, oledBlack = oledBlack)
        return
    }

    if (isSystem) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color(0x88101018),
            border = BorderStroke(1.dp, lu.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = msg.text,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = lu.muted,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        return
    }

    if (isUser) {
        var userMenuExpanded by remember(msg.id) { mutableStateOf(false) }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Box {
                Surface(
                    shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                    color = if (oledBlack) Color(0xD60E0E14) else Color(0xE021212B),
                    border = BorderStroke(1.dp, Color(0x22FFFFFF)),
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { userMenuExpanded = true }
                        )
                ) {
                    Text(
                        text = msg.text,
                        fontSize = 15.5.sp,
                        lineHeight = 22.5.sp,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp)
                    )
                }

                DropdownMenu(
                    expanded = userMenuExpanded,
                    onDismissRequest = { userMenuExpanded = false },
                    containerColor = Color(0xFF14141C)
                ) {
                    DropdownMenuItem(
                        text = { Text("Copy", fontSize = 13.5.sp, color = Color.White) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                tint = lu.soft,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            userMenuExpanded = false
                            clipboard.setText(AnnotatedString(msg.text))
                        }
                    )
                    if (dbId != null && canMutateMessages) {
                        DropdownMenuItem(
                            text = { Text("Rewind to here", fontSize = 13.5.sp, color = lu.warn) },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = lu.warn,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            onClick = {
                                userMenuExpanded = false
                                onRequestDelete(dbId, true)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete this message", fontSize = 13.5.sp, color = lu.danger) },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = lu.danger,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            onClick = {
                                userMenuExpanded = false
                                onRequestDelete(dbId, false)
                            }
                        )
                    }
                }
            }
        }
    } else {
        var showThinking by remember(msg.id) { mutableStateOf(false) }
        var copied by remember(msg.id) { mutableStateOf(false) }
        val segments = remember(msg.text, msg.isStreaming) {
            MessageParser.parse(msg.text, isStreaming = msg.isStreaming)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            // Signature Chromatic Meniscus Orb avatar beside assistant replies
            ChromaticMeniscusOrbMark(
                prismState = if (msg.isStreaming) prismState else PrismState.IDLE,
                modifier = Modifier
                    .padding(top = 3.dp)
                    .size(20.dp)
            )
            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Collapsible reasoning chip (tool calls render in their own grouped ToolRunGroupCard)
                if (msg.thinking.isNotBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0x990A0A10),
                            border = BorderStroke(1.dp, lu.border),
                            modifier = Modifier.clickable { showThinking = !showThinking }
                        ) {
                            Text(
                                text = if (showThinking) "Hide reasoning" else "Reasoning",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = lu.accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (showThinking && msg.thinking.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xB808080D),
                        border = BorderStroke(1.dp, lu.border)
                    ) {
                        Text(
                            text = msg.thinking,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = lu.muted,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (segments.isEmpty() && msg.isStreaming) {
                    Text("…", color = lu.muted, fontSize = 16.sp)
                } else {
                    segments.forEach { seg ->
                        when (seg) {
                            is MessageSegment.MarkdownText -> MarkdownTextBlock(seg.text, serverUrl = serverUrl)
                            is MessageSegment.WidgetBlock -> InlineWidgetCard(
                                widget = seg.widget,
                                onActionMessage = onWidgetAction
                            )
                            is MessageSegment.ArtifactCard -> {
                                val artifactUrl = buildString {
                                    append(serverUrl.trimEnd('/'))
                                    append("/?artifact=")
                                    append(seg.artifactId)
                                    if (seg.version != null) {
                                        append("&v=")
                                        append(seg.version)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = Color(0xB808080D),
                                    border = BorderStroke(1.dp, lu.accent.copy(alpha = 0.42f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            runCatching { uriHandler.openUri(artifactUrl) }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = lu.accent)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = seg.artifactId,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = lu.text,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "Artifact ${seg.version?.let { "v$it" } ?: ""} · tap to open in browser",
                                                fontSize = 11.sp,
                                                color = lu.muted
                                            )
                                        }
                                        Icon(
                                            Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = "Open artifact",
                                            tint = lu.muted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (!msg.isStreaming && msg.text.isNotBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(msg.text))
                                copied = true
                                scope.launch {
                                    delay(1600L)
                                    copied = false
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = "Copy reply",
                                tint = if (copied) lu.success else lu.muted,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (copied) "Copied" else "Copy",
                                fontSize = 11.sp,
                                color = if (copied) lu.success else lu.muted
                            )
                        }
                        TextButton(
                            onClick = onPlayAudio,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Speak",
                                tint = lu.muted,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Speak", fontSize = 11.sp, color = lu.muted)
                        }
                        if (dbId != null && canMutateMessages) {
                            TextButton(
                                onClick = { onRequestDelete(dbId, true) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.History,
                                    contentDescription = "Rewind to here",
                                    tint = lu.muted,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text("Rewind", fontSize = 11.sp, color = lu.muted)
                            }
                            TextButton(
                                onClick = { onRequestDelete(dbId, false) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete message",
                                    tint = lu.muted,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text("Delete", fontSize = 11.sp, color = lu.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolRunGroupCard(
    msg: ChatMessage,
    oledBlack: Boolean
) {
    val lu = LocalLumina.current
    var expanded by remember(msg.id) { mutableStateOf(false) }
    val calls = remember(msg.toolCalls, msg.toolsUsed) {
        if (msg.toolCalls.isNotEmpty()) msg.toolCalls
        else msg.toolsUsed.map { ToolCallEvent(name = it, state = if (msg.isStreaming) "running" else "done") }
    }
    if (calls.isEmpty()) return

    val summaryNames = remember(calls) {
        val counts = linkedMapOf<String, Int>()
        calls.forEach { ev ->
            val key = ev.name.ifBlank { "tool" }
            counts[key] = (counts[key] ?: 0) + 1
        }
        val entries = counts.entries.toList()
        val parts = entries.take(4).map { (name, count) ->
            if (count > 1) "$name ×$count" else name
        }
        val extra = if (entries.size > 4) " +${entries.size - 4}" else ""
        parts.joinToString(" · ") + extra
    }

    val total = calls.size
    val countLabel = "$total call${if (total == 1) "" else "s"}"
    val cardBg = if (oledBlack) Color(0xCC0A0A0F) else Color(0xB8121219)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, if (msg.isStreaming) lu.accentWarm.copy(alpha = 0.36f) else lu.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Collapsed summary bar matching web `.chat-tool-run-summary`
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                    contentDescription = if (expanded) "Collapse tools" else "Expand tools",
                    tint = lu.muted,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "TOOLS",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    color = if (msg.isStreaming) lu.accentWarm else lu.accent
                )
                Text(
                    text = countLabel,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1
                )
                Text(
                    text = summaryNames,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = lu.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x6606060A))
                ) {
                    HorizontalDivider(color = lu.border, thickness = 1.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        calls.forEachIndexed { idx, ev ->
                            val statusText = formatToolEventStatus(ev)
                            val showRaw = ev.raw.isNotBlank() && ev.raw != ev.summary && ev.raw.length < 4000
                            var showRawExpanded by remember(msg.id, idx) { mutableStateOf(false) }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (showRaw) Modifier.clickable { showRawExpanded = !showRawExpanded }
                                        else Modifier
                                    )
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = String.format("%02d", idx + 1),
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = lu.muted.copy(alpha = 0.7f)
                                    )
                                    Text(
                                        text = ev.name.ifBlank { "tool" },
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                        color = lu.soft,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = when (ev.state) {
                                            "running", "progress" -> lu.accentWarm.copy(alpha = 0.16f)
                                            "done" -> Color(0x18FFFFFF)
                                            else -> lu.accent.copy(alpha = 0.14f)
                                        }
                                    ) {
                                        Text(
                                            text = statusText,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = when (ev.state) {
                                                "running", "progress" -> lu.accentWarm
                                                "done" -> lu.muted
                                                else -> lu.accent
                                            },
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                val displaySummary = ev.summary.ifBlank {
                                    if (ev.state == "done") "" else "preparing arguments…"
                                }
                                if (displaySummary.isNotBlank()) {
                                    Text(
                                        text = displaySummary,
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = lu.muted,
                                        maxLines = if (showRawExpanded) Int.MAX_VALUE else 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 22.dp)
                                    )
                                }
                                if (showRaw && showRawExpanded) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0x8808080D),
                                        border = BorderStroke(1.dp, lu.border),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 22.dp, top = 2.dp)
                                    ) {
                                        Text(
                                            text = ev.raw,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = lu.soft,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }
                            }
                            if (idx < calls.lastIndex) {
                                HorizontalDivider(color = lu.border.copy(alpha = 0.55f), thickness = 0.5.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatToolEventStatus(ev: ToolCallEvent): String = when (ev.state) {
    "running" -> "running"
    "done" -> {
        val ms = ev.durationMs
        if (ms != null && ms >= 0L) {
            if (ms >= 1000L) String.format("%.1fs", ms / 1000.0) else "${ms}ms"
        } else "done"
    }
    "progress" -> {
        val b = ev.bytes ?: 0L
        if (b >= 1024L) "writing ${b / 1024L}KB" else "writing ${b}B"
    }
    else -> "calling"
}

@Composable
private fun AskUserCard(
    prompt: PendingAskUser,
    onAnswer: (String) -> Unit
) {
    val lu = LocalLumina.current
    var openText by remember(prompt.qid) { mutableStateOf("") }
    var multiSelected by remember(prompt.qid) { mutableStateOf(setOf<String>()) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xE00A0A10),
        border = BorderStroke(1.dp, lu.accentCyan.copy(alpha = 0.48f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = prompt.question,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White
            )

            if (prompt.options.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    prompt.options.forEach { opt ->
                        val isMulti = prompt.mode == "multi"
                        val selected = opt.label in multiSelected
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) lu.accent.copy(alpha = 0.22f) else Color(0x10FFFFFF),
                            border = BorderStroke(1.dp, if (selected) lu.accent else lu.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (isMulti) {
                                        multiSelected = if (selected) multiSelected - opt.label else multiSelected + opt.label
                                    } else {
                                        onAnswer(opt.label)
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Text(opt.label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = lu.text)
                                if (!opt.description.isNullOrBlank()) {
                                    Text(opt.description, fontSize = 12.sp, color = lu.muted)
                                }
                            }
                        }
                    }
                }
                if (prompt.mode == "multi") {
                    Button(
                        onClick = { onAnswer(multiSelected.joinToString(", ")) },
                        enabled = multiSelected.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Confirm (${multiSelected.size})", fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = openText,
                        onValueChange = { openText = it },
                        placeholder = { Text("Your answer…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onAnswer(openText.trim()) },
                        enabled = openText.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
                    ) {
                        Text("Send")
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerControlsStrip(
    showProfileChip: Boolean,
    activeAuthProfile: String,
    activeEffortLevel: String,
    isActiveUltra: Boolean,
    onToggleAuthProfile: () -> Unit,
    onSetEffort: (String) -> Unit,
    onToggleUltra: () -> Unit
) {
    val lu = LocalLumina.current
    var effortMenuExpanded by remember { mutableStateOf(false) }

    val effortLabel = when (activeEffortLevel.lowercase()) {
        "off" -> "Off"
        "low" -> "Low"
        "medium" -> "Med"
        "high" -> "High"
        "max" -> "Max"
        else -> "Auto"
    }
    val effortHighlighted = activeEffortLevel.lowercase() != "auto"
    val isWork = activeAuthProfile.equals("work", ignoreCase = true)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showProfileChip) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (isWork) lu.accentWarm.copy(alpha = 0.16f) else Color(0x880D0D14),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isWork) lu.accentWarm.copy(alpha = 0.55f) else lu.border
                ),
                modifier = Modifier.clickable(onClick = onToggleAuthProfile)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = if (isWork) Icons.Rounded.WorkOutline else Icons.Rounded.PersonOutline,
                        contentDescription = null,
                        tint = if (isWork) lu.accentWarm else lu.soft,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (isWork) "Work" else "Personal",
                        fontSize = 11.5.sp,
                        fontWeight = if (isWork) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isWork) lu.accentWarm else lu.soft
                    )
                }
            }
        }

        Box {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (effortHighlighted) lu.accentCyan.copy(alpha = 0.14f) else Color(0x880D0D14),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (effortHighlighted) lu.accentCyan.copy(alpha = 0.45f) else lu.border
                ),
                modifier = Modifier.clickable { effortMenuExpanded = true }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Psychology,
                        contentDescription = null,
                        tint = if (effortHighlighted) lu.accentCyan else lu.soft,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Effort: $effortLabel",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (effortHighlighted) lu.accentCyan else lu.soft
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = if (effortHighlighted) lu.accentCyan else lu.muted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = effortMenuExpanded,
                onDismissRequest = { effortMenuExpanded = false },
                containerColor = Color(0xFF14141C)
            ) {
                val levels = listOf(
                    "auto" to "Auto",
                    "off" to "Off",
                    "low" to "Low",
                    "medium" to "Medium",
                    "high" to "High",
                    "max" to "Max"
                )
                levels.forEach { (key, label) ->
                    val selected = activeEffortLevel.equals(key, ignoreCase = true)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) lu.accentCyan else Color.White
                            )
                        },
                        trailingIcon = if (selected) {
                            {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = lu.accentCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        } else null,
                        onClick = {
                            effortMenuExpanded = false
                            onSetEffort(key)
                        }
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (isActiveUltra) lu.accent.copy(alpha = 0.22f) else Color(0x880D0D14),
            border = BorderStroke(
                width = 1.dp,
                color = if (isActiveUltra) lu.accent.copy(alpha = 0.72f) else lu.border
            ),
            modifier = Modifier.clickable(onClick = onToggleUltra)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = if (isActiveUltra) lu.accent else lu.soft,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "Ultra",
                    fontSize = 11.5.sp,
                    fontWeight = if (isActiveUltra) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isActiveUltra) Color.White else lu.soft
                )
            }
        }
    }
}

@Composable
private fun SubagentDock(
    workers: List<SubagentWorkerState>,
    oledBlack: Boolean
) {
    val lu = LocalLumina.current
    var expanded by remember { mutableStateOf(false) }

    val activeCount = workers.count { it.phase != "done" && it.phase != "error" }

    // Live 1s ticker while any worker is still running so elapsed durations update smoothly
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(activeCount) {
        if (activeCount > 0) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1000L)
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "subagentPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 720),
            repeatMode = RepeatMode.Reverse
        ),
        label = "subagentPulseAlpha"
    )

    val cardBg = if (oledBlack) Color(0xD608080D) else Color(0xCC12121A)
    val headerLabel = if (activeCount > 0) "WORKERS · $activeCount active" else "WORKERS · ${workers.size}"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(
            width = 1.dp,
            color = if (activeCount > 0) lu.accentCyan.copy(alpha = 0.42f) else lu.border
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = headerLabel,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                    color = if (activeCount > 0) lu.accentCyan else lu.soft
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    workers.take(6).forEach { w ->
                        val dotColor = subagentPhaseColor(w.phase)
                        val pulsing = w.phase == "running" || w.phase == "thinking" || w.phase == "tool"
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .alpha(if (pulsing) pulseAlpha else 1f)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = if (expanded) "Collapse workers" else "Expand workers",
                    tint = lu.muted,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x6605050A))
                ) {
                    HorizontalDivider(color = lu.border, thickness = 1.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        workers.forEachIndexed { idx, w ->
                            val dotColor = subagentPhaseColor(w.phase)
                            val pulsing = w.phase == "running" || w.phase == "thinking" || w.phase == "tool"
                            val elapsedMs = max(0L, (w.finishedAtMs ?: nowMs) - w.startedAtMs)
                            val shortModel = w.model
                                .substringAfterLast('/')
                                .replace("claude-", "")
                                .take(18)

                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .alpha(if (pulsing) pulseAlpha else 1f)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = w.task.ifBlank { w.taskId },
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (shortModel.isNotBlank()) {
                                        Surface(
                                            shape = RoundedCornerShape(5.dp),
                                            color = Color(0x16FFFFFF)
                                        ) {
                                            Text(
                                                text = shortModel,
                                                fontSize = 9.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = lu.soft,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = formatElapsedDuration(elapsedMs),
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = lu.muted
                                    )
                                }
                                if (w.statusText.isNotBlank()) {
                                    Text(
                                        text = w.statusText,
                                        fontSize = 11.5.sp,
                                        color = lu.soft,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 14.dp)
                                    )
                                }
                                val latestLog = w.recentLogs.lastOrNull()
                                if (!latestLog.isNullOrBlank()) {
                                    Text(
                                        text = latestLog,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = lu.muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 14.dp)
                                    )
                                }
                            }
                            if (idx < workers.lastIndex) {
                                HorizontalDivider(color = lu.border.copy(alpha = 0.55f), thickness = 0.5.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun subagentPhaseColor(phase: String): Color {
    val lu = LocalLumina.current
    return when (phase.lowercase()) {
        "tool" -> lu.accentWarm
        "done" -> lu.success
        "error" -> lu.danger
        else -> lu.accentCyan
    }
}

private fun formatElapsedDuration(ms: Long): String {
    val totalSec = ms / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (mins > 0L) "${mins}m ${secs}s" else "${secs}s"
}

@Composable
private fun PendingWakeupsBanner(
    wakeups: List<PendingWakeup>,
    onCancelWakeup: (Long) -> Unit
) {
    val lu = LocalLumina.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(wakeups.size) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        wakeups.forEach { w ->
            val eta = formatWakeupEta(w.fireAt, nowMs)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCC0D0D14),
                border = BorderStroke(1.dp, lu.warn.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 11.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = lu.warn,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Waiting · ${w.reason.ifBlank { "scheduled check" }} · $eta",
                        fontSize = 12.sp,
                        color = lu.soft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { onCancelWakeup(w.id) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text("Cancel", fontSize = 11.5.sp, color = lu.warn, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

private fun formatWakeupEta(fireAtMs: Long, nowMs: Long): String {
    val diffMs = fireAtMs - nowMs
    if (diffMs <= 0L) return "soon"
    val totalSec = diffMs / 1000L
    val mins = totalSec / 60L
    val hours = mins / 60L
    return when {
        hours > 0L -> "in ${hours}h ${mins % 60L}m"
        mins > 0L -> "in ${mins}m"
        else -> "in ${totalSec}s"
    }
}

@Composable
private fun ToolApprovalCard(
    approval: PendingToolApproval,
    pendingCount: Int,
    onApprove: (toolId: String, approved: Boolean, alwaysAllow: Boolean) -> Unit
) {
    val lu = LocalLumina.current
    val borderColor = if (approval.dangerous) lu.danger.copy(alpha = 0.72f) else lu.warn.copy(alpha = 0.65f)
    val accentColor = if (approval.dangerous) lu.danger else lu.warn

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xEC0B0B12),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 5.dp)
    ) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(
                    imageVector = if (approval.dangerous) Icons.Rounded.WarningAmber else Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = approval.name.ifBlank { "Tool approval" },
                    fontSize = 13.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (approval.dangerous) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = lu.danger.copy(alpha = 0.18f)
                    ) {
                        Text(
                            text = "DANGEROUS",
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = lu.danger,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else if (pendingCount > 1) {
                    Text(
                        text = "+${pendingCount - 1} more",
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = lu.muted
                    )
                }
            }

            if (approval.summary.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0x8806060A),
                    border = BorderStroke(1.dp, lu.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = approval.summary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 17.sp,
                        color = lu.soft,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(9.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onApprove(approval.id, false, false) },
                    shape = RoundedCornerShape(11.dp),
                    border = BorderStroke(1.dp, lu.danger.copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                ) {
                    Text("Deny", fontSize = 12.5.sp, color = lu.danger, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { onApprove(approval.id, true, true) },
                    shape = RoundedCornerShape(11.dp),
                    border = BorderStroke(1.dp, lu.borderStrong),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                ) {
                    Text("Always", fontSize = 12.5.sp, color = lu.soft, fontWeight = FontWeight.Medium)
                }
                Button(
                    onClick = { onApprove(approval.id, true, false) },
                    shape = RoundedCornerShape(11.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF0A0A10)
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                ) {
                    Text("Approve", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
