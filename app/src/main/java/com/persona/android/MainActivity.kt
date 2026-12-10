package com.persona.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.persona.android.model.ConnectionState
import com.persona.android.model.PrismState
import com.persona.android.shader.ChromaticMeniscusOrbMark
import com.persona.android.shader.LuminaPrismBackdrop
import com.persona.android.ui.screens.ChatScreen
import com.persona.android.ui.screens.LoginScreen
import com.persona.android.ui.screens.SettingsScreen
import com.persona.android.ui.screens.VoiceScreen
import com.persona.android.ui.theme.LocalLumina
import com.persona.android.ui.theme.PersonaTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: PersonaViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        handleShareIntent(intent)

        setContent {
            val state by vm.state.collectAsState()
            PersonaTheme(oledBlack = state.oledBlack) {
                PersonaRoot(vm = vm, state = state)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type ?: return
        if (type == "text/plain") {
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
            val body = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val shared = when {
                subject.isNotEmpty() && body.isNotEmpty() && !body.contains(subject) -> "$subject\n$body"
                body.isNotEmpty() -> body
                else -> subject
            }
            if (shared.isNotEmpty()) {
                vm.selectTab(MainTab.CHAT)
                vm.injectSharedText(shared)
            }
        } else if (type.startsWith("image/")) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            uri?.let {
                vm.selectTab(MainTab.CHAT)
                vm.attachUri(it)
            }
        }
        // Prevent re-injecting the same share payload on configuration change (e.g. rotation)
        intent.action = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonaRoot(
    vm: PersonaViewModel,
    state: AppUiState
) {
    val lu = LocalLumina.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Refresh socket & threads when returning to foreground so cross-device updates appear immediately
    val currentState by rememberUpdatedState(state)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && currentState.isAuthenticated) {
                vm.onAppForeground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.bannerMessage) {
        val msg = state.bannerMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.dismissBanner()
    }

    var pendingVoiceCallMode by remember { mutableStateOf<Boolean?>(null) }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val mode = pendingVoiceCallMode
        pendingVoiceCallMode = null
        if (granted && mode != null) {
            vm.toggleRecording(callMode = mode)
        } else if (!granted) {
            scope.launch {
                snackbarHostState.showSnackbar("Microphone permission is needed for voice input")
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { vm.attachUri(it) }
    }

    fun requestMicAndRecord(callMode: Boolean) {
        val hasPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            vm.toggleRecording(callMode = callMode)
        } else {
            pendingVoiceCallMode = callMode
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    if (!state.initialized) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(lu.background),
            contentAlignment = Alignment.Center
        ) {
            ChromaticMeniscusOrbMark(
                prismState = PrismState.THINKING,
                modifier = Modifier.size(56.dp)
            )
        }
        return
    }

    if (!state.isAuthenticated) {
        LoginScreen(
            initialServerUrl = state.serverUrl,
            initialUsername = state.username,
            busy = state.loginBusy,
            error = state.loginError,
            onLogin = { url, user, pass -> vm.login(url, user, pass) }
        )
        return
    }

    // Match Lumina mobile prism opacity per screen/state so the bottom prism glows richly
    // on Home & Voice, breathes vibrantly when active, and stays subtle behind long chats.
    val prismOpacity = when {
        state.activeTab == MainTab.VOICE -> 0.92f
        state.activeTab == MainTab.SETTINGS -> 0.34f
        state.messages.isEmpty() -> 0.94f
        state.prismState != PrismState.IDLE -> 0.72f
        else -> 0.46f
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimColor = Color(0x9905050A),
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = if (state.oledBlack) Color(0xFF000000) else Color(0xFF0F0F14),
                drawerContentColor = lu.text,
                modifier = Modifier.width(312.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    // Brand header matching Lumina sidebar + live sync pill
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChromaticMeniscusOrbMark(
                            prismState = state.prismState,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.agentDisplayName,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.4).sp,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            DrawerLiveSyncPill(connectionState = state.connectionState)
                        }
                        Surface(
                            shape = CircleShape,
                            color = Color(0x14FFFFFF),
                            modifier = Modifier
                                .size(34.dp)
                                .clickable {
                                    vm.selectTab(MainTab.CHAT)
                                    vm.createNewChat()
                                    scope.launch { drawerState.close() }
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Edit,
                                    contentDescription = "New chat",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Primary nav items (Chat, Voice, Settings)
                    DrawerNavItem(
                        label = "Chat",
                        icon = Icons.Rounded.ChatBubbleOutline,
                        selected = state.activeTab == MainTab.CHAT,
                        onClick = {
                            vm.selectTab(MainTab.CHAT)
                            scope.launch { drawerState.close() }
                        }
                    )
                    Spacer(Modifier.height(2.dp))
                    DrawerNavItem(
                        label = "Voice",
                        icon = Icons.Rounded.GraphicEq,
                        selected = state.activeTab == MainTab.VOICE,
                        onClick = {
                            vm.selectTab(MainTab.VOICE)
                            scope.launch { drawerState.close() }
                        }
                    )
                    Spacer(Modifier.height(2.dp))
                    DrawerNavItem(
                        label = "Settings",
                        icon = Icons.Rounded.Tune,
                        selected = state.activeTab == MainTab.SETTINGS,
                        onClick = {
                            vm.selectTab(MainTab.SETTINGS)
                            scope.launch { drawerState.close() }
                        }
                    )

                    HorizontalDivider(
                        color = lu.border,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    Text(
                        text = "Recents",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = lu.muted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )

                    Spacer(Modifier.height(4.dp))

                    if (state.webChats.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 18.dp),
                            contentAlignment = Alignment.TopStart
                        ) {
                            Text(
                                text = "No recent conversations yet",
                                fontSize = 13.5.sp,
                                color = lu.muted
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(state.webChats, key = { it.sessionId }) { chat ->
                                val selected = state.activeTab == MainTab.CHAT && chat.sessionId == state.activeSessionId
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) Color(0x1AFFFFFF) else Color.Transparent,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            vm.selectTab(MainTab.CHAT)
                                            vm.openSession(chat.sessionId)
                                            scope.launch { drawerState.close() }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val isBusy = chat.busy || chat.sessionId in state.busySessionIds
                                        val isUnread = !selected && chat.sessionId in state.unreadSessionIds
                                        if (isBusy) {
                                            BusyIndicatorDot()
                                            Spacer(Modifier.width(8.dp))
                                        } else if (isUnread) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(lu.accent)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(
                                            text = chat.title.ifBlank { "New chat" },
                                            fontSize = 14.5.sp,
                                            fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected || isUnread) Color.White else lu.soft,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { vm.deleteChat(chat.sessionId) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = "Delete",
                                                tint = lu.muted,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Bottom drawer dock matching Lumina mobile: glowing user avatar -> Settings + New chat button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val initial = state.username.firstOrNull()?.uppercase() ?: "P"
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(listOf(lu.accent, lu.accentCyan))
                                )
                                .clickable {
                                    vm.selectTab(MainTab.SETTINGS)
                                    scope.launch { drawerState.close() }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = initial,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF0A0A10)
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    vm.selectTab(MainTab.SETTINGS)
                                    scope.launch { drawerState.close() }
                                }
                        ) {
                            Text(
                                text = state.username.ifBlank { "Signed in" },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.serverUrl.removePrefix("https://").removePrefix("http://"),
                                fontSize = 11.5.sp,
                                color = lu.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFFF3F3F7),
                            modifier = Modifier
                                .size(42.dp)
                                .clickable {
                                    vm.selectTab(MainTab.CHAT)
                                    vm.createNewChat()
                                    scope.launch { drawerState.close() }
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = "New chat",
                                    tint = Color(0xFF0C0C12),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(lu.background)
        ) {
            // Full-bleed live OpenGL ES 2.0 Vitrium Opus fluted-glass prism rising from the bottom
            LuminaPrismBackdrop(
                prismState = state.prismState,
                backgroundColor = lu.background,
                opacity = prismOpacity,
                modifier = Modifier.fillMaxSize()
            )

            // Foreground views float directly over the live prism.
            // Union IME and navigation bar bottom insets so there is never double bottom padding
            // when the soft keyboard opens or closes.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            ) {
                when (state.activeTab) {
                    MainTab.CHAT -> ChatScreen(
                        state = state,
                        onOpenThreads = { scope.launch { drawerState.open() } },
                        onOpenVoice = { vm.selectTab(MainTab.VOICE) },
                        onNewChat = { vm.createNewChat() },
                        onUpdateDraft = vm::updateDraft,
                        onSend = vm::sendCurrentDraft,
                        onStop = vm::stopCurrentTurn,
                        onPickAttachment = { filePickerLauncher.launch("*/*") },
                        onRemoveAttachment = vm::removeAttachment,
                        onToggleDictation = { requestMicAndRecord(callMode = false) },
                        onPlayAudio = vm::playMessageAudio,
                        onWidgetAction = { actionText -> vm.sendTextMessage(actionText) },
                        onAnswerAskUser = vm::answerAskUser
                    )

                    MainTab.VOICE -> VoiceScreen(
                        state = state,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onBackToChat = { vm.selectTab(MainTab.CHAT) },
                        onToggleVoiceTurn = { requestMicAndRecord(callMode = true) },
                        onStopAudio = vm::stopAudio
                    )

                    MainTab.SETTINGS -> SettingsScreen(
                        state = state,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onBackToChat = { vm.selectTab(MainTab.CHAT) },
                        onToggleOled = vm::setOledBlack,
                        onToggleSpeak = vm::setSpeakReplies,
                        onReconnect = { vm.client.connectWebSocket() },
                        onLogout = vm::logout
                    )
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 60.dp, start = 16.dp, end = 16.dp)
                )
            }
        }
    }
}

@Composable
private fun DrawerLiveSyncPill(connectionState: ConnectionState) {
    val lu = LocalLumina.current
    val isPulsing = connectionState == ConnectionState.CONNECTING || connectionState == ConnectionState.RECONNECTING
    val color = when (connectionState) {
        ConnectionState.CONNECTED -> lu.success
        ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> lu.warn
        ConnectionState.DISCONNECTED, ConnectionState.AUTH_REQUIRED -> lu.danger
    }
    val label = when (connectionState) {
        ConnectionState.CONNECTED -> "Live synced"
        ConnectionState.CONNECTING -> "Connecting…"
        ConnectionState.RECONNECTING -> "Reconnecting…"
        ConnectionState.AUTH_REQUIRED -> "Sign in required"
        ConnectionState.DISCONNECTED -> "Offline"
    }
    val dotAlpha = if (isPulsing) {
        val transition = rememberInfiniteTransition(label = "drawerSyncPulse")
        val a by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750),
                repeatMode = RepeatMode.Reverse
            ),
            label = "drawerSyncAlpha"
        )
        a
    } else 1f

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(top = 1.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .alpha(dotAlpha)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = lu.muted,
            maxLines = 1
        )
    }
}

@Composable
private fun BusyIndicatorDot() {
    val lu = LocalLumina.current
    val transition = rememberInfiniteTransition(label = "busyDot")
    val alpha by transition.animateFloat(
        initialValue = 0.30f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "busyDotAlpha"
    )
    Box(
        modifier = Modifier
            .size(7.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(lu.accentCyan)
    )
}

@Composable
private fun DrawerNavItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val lu = LocalLumina.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0x18FFFFFF) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, lu.border) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Color.White else lu.soft,
                modifier = Modifier.size(19.dp)
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = label,
                fontSize = 15.5.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) Color.White else lu.soft
            )
        }
    }
}
