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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
    onAnswerAskUser: (String) -> Unit
) {
    val lu = LocalLumina.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var heroPulse by remember { mutableIntStateOf(0) }

    val isHome = state.messages.isEmpty()

    // Track whether the user is near the bottom so streaming/IME doesn't hijack manual scroll-up
    val isAtBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    // Jump cleanly to bottom when switching conversations
    LaunchedEffect(state.activeSessionId) {
        if (state.messages.isNotEmpty()) {
            listState.scrollToItem(state.messages.lastIndex)
        }
    }

    // Auto-scroll when a new message arrives or tokens stream in ONLY if user is already near bottom
    val lastMsg = state.messages.lastOrNull()
    val lastLen = lastMsg?.text?.length ?: 0
    val lastThinkingLen = lastMsg?.thinking?.length ?: 0
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty() && (isAtBottom || lastMsg?.role == "user")) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }
    LaunchedEffect(lastLen, lastThinkingLen) {
        if (state.messages.isNotEmpty() && isAtBottom) {
            listState.scrollToItem(state.messages.lastIndex)
        }
    }

    // Keep latest message visible when the soft keyboard opens (if user was at bottom)
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    LaunchedEffect(imeBottomPx > 0) {
        if (imeBottomPx > 0 && state.messages.isNotEmpty() && isAtBottom) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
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

            if (!isHome) {
                Column(modifier = Modifier.weight(1f)) {
                    val activeChat = state.webChats.firstOrNull { it.sessionId == state.activeSessionId }
                    val title = activeChat?.title?.takeIf { it.isNotBlank() } ?: "New chat"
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
                            onPlayAudio = { onPlayAudio(msg) },
                            onWidgetAction = onWidgetAction
                        )
                    }
                }

                // Floating jump-to-bottom pill when user scrolled up to read earlier history
                androidx.compose.animation.AnimatedVisibility(
                    visible = !isAtBottom && state.messages.size > 2,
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
                                scope.launch {
                                    if (state.messages.isNotEmpty()) {
                                        listState.animateScrollToItem(state.messages.lastIndex)
                                    }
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
                .padding(horizontal = 14.dp, vertical = 10.dp),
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

@Composable
private fun ChatMessageItem(
    msg: ChatMessage,
    prismState: PrismState,
    oledBlack: Boolean,
    serverUrl: String,
    onPlayAudio: () -> Unit,
    onWidgetAction: (String) -> Unit
) {
    val lu = LocalLumina.current
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val isUser = msg.role == "user"
    val isToolRun = msg.role == "tool_run"
    val isSystem = msg.role == "system"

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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                color = if (oledBlack) Color(0xD60E0E14) else Color(0xE021212B),
                border = BorderStroke(1.dp, Color(0x22FFFFFF)),
                modifier = Modifier.widthIn(max = 310.dp)
            ) {
                Text(
                    text = msg.text,
                    fontSize = 15.5.sp,
                    lineHeight = 22.5.sp,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp)
                )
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
                            is MessageSegment.MarkdownText -> MarkdownTextBlock(seg.text)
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
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
