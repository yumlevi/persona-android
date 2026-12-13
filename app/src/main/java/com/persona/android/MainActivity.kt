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
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.persona.android.model.ChatSearchHit
import com.persona.android.model.CliSessionSummary
import com.persona.android.model.ConnectionState
import com.persona.android.model.PrismState
import com.persona.android.model.WebChatSummary
import com.persona.android.shader.ChromaticMeniscusOrbMark
import com.persona.android.shader.LuminaPrismBackdrop
import com.persona.android.ui.screens.ChatScreen
import com.persona.android.ui.screens.LoginScreen
import com.persona.android.ui.screens.SettingsScreen
import com.persona.android.ui.screens.VoiceScreen
import com.persona.android.ui.theme.LocalLumina
import com.persona.android.ui.theme.PersonaTheme
import kotlinx.coroutines.launch

private enum class DrawerListTab { CHATS, PROJECTS }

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

    var drawerListTab by remember { mutableStateOf(DrawerListTab.CHATS) }
    var renameTarget by remember { mutableStateOf<WebChatSummary?>(null) }
    var renameInput by remember { mutableStateOf("") }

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

    // Refresh live Desktop/Code projects whenever user opens Projects tab in drawer
    LaunchedEffect(drawerListTab, drawerState.isOpen) {
        if (drawerState.isOpen && drawerListTab == DrawerListTab.PROJECTS && state.isAuthenticated) {
            vm.refreshCliSessions()
        }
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

    // Rename dialog for chat threads
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = if (state.oledBlack) Color(0xFF0C0C12) else Color(0xFF181822),
            titleContentColor = Color.White,
            textContentColor = lu.soft,
            title = {
                Text("Rename conversation", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    placeholder = { Text("Conversation title") },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameInput.trim()
                        if (trimmed.isNotEmpty()) {
                            vm.renameChat(target.sessionId, trimmed)
                        }
                        renameTarget = null
                    },
                    enabled = renameInput.isNotBlank()
                ) {
                    Text("Save", color = lu.accentCyan, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancel", color = lu.muted)
                }
            }
        )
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

    val bookmarkedChats = remember(state.webChats) {
        state.webChats
            .filter { it.bookmarked }
            .sortedByDescending { it.bookmarkedAt ?: it.updated ?: "" }
    }
    val recentChats = remember(state.webChats) {
        state.webChats.filterNot { it.bookmarked }
    }
    val onlineProjectCount = state.cliOnlineSessions.size

    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimColor = Color(0x9905050A),
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = if (state.oledBlack) Color(0xFF000000) else Color(0xFF0F0F14),
                drawerContentColor = lu.text,
                modifier = Modifier.width(316.dp)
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

                    // Compact horizontal primary mode strip (Chat / Voice / Settings) so chat list has room
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        DrawerModeChip(
                            label = "Chat",
                            icon = Icons.Rounded.ChatBubbleOutline,
                            selected = state.activeTab == MainTab.CHAT,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                vm.selectTab(MainTab.CHAT)
                                scope.launch { drawerState.close() }
                            }
                        )
                        DrawerModeChip(
                            label = "Voice",
                            icon = Icons.Rounded.GraphicEq,
                            selected = state.activeTab == MainTab.VOICE,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                vm.selectTab(MainTab.VOICE)
                                scope.launch { drawerState.close() }
                            }
                        )
                        DrawerModeChip(
                            label = "Settings",
                            icon = Icons.Rounded.Tune,
                            selected = state.activeTab == MainTab.SETTINGS,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                vm.selectTab(MainTab.SETTINGS)
                                scope.launch { drawerState.close() }
                            }
                        )
                    }

                    HorizontalDivider(
                        color = lu.border,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    // Tabbed Chats / Projects segmented switcher (matching Persona Desktop v0.5.7)
                    DrawerSegmentedSwitcher(
                        selectedTab = drawerListTab,
                        onlineProjectCount = onlineProjectCount,
                        onSelectTab = { tab ->
                            drawerListTab = tab
                            if (tab == DrawerListTab.PROJECTS) {
                                vm.refreshCliSessions()
                            }
                        }
                    )

                    Spacer(Modifier.height(10.dp))

                    if (drawerListTab == DrawerListTab.CHATS) {
                        // Compact inline Search field
                        DrawerSearchBar(
                            query = state.searchQuery,
                            isSearching = state.isSearching,
                            onQueryChange = vm::updateSearchQuery,
                            onClear = vm::clearSearch
                        )

                        Spacer(Modifier.height(8.dp))

                        if (state.searchQuery.trim().length >= 2) {
                            // Search results list
                            if (state.searchResults.isEmpty() && !state.isSearching) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 18.dp),
                                    contentAlignment = Alignment.TopStart
                                ) {
                                    Text(
                                        text = "No matching conversations",
                                        fontSize = 13.sp,
                                        color = lu.muted
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    items(
                                        items = state.searchResults,
                                        key = { "hit:${it.sessionId}" }
                                    ) { hit ->
                                        DrawerSearchHitRow(
                                            hit = hit,
                                            selected = state.activeTab == MainTab.CHAT && hit.sessionId == state.activeSessionId,
                                            onClick = {
                                                vm.selectTab(MainTab.CHAT)
                                                vm.openSession(hit.sessionId)
                                                vm.clearSearch()
                                                scope.launch { drawerState.close() }
                                            }
                                        )
                                    }
                                }
                            }
                        } else if (state.webChats.isEmpty()) {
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
                                if (bookmarkedChats.isNotEmpty()) {
                                    item(key = "hdr-pinned") {
                                        DrawerSectionHeader(
                                            title = "Pinned",
                                            icon = Icons.Rounded.Star
                                        )
                                    }
                                    items(bookmarkedChats, key = { "pin:${it.sessionId}" }) { chat ->
                                        val selected = state.activeTab == MainTab.CHAT && chat.sessionId == state.activeSessionId
                                        val isBusy = chat.busy || chat.sessionId in state.busySessionIds
                                        val isUnread = !selected && chat.sessionId in state.unreadSessionIds
                                        DrawerChatRow(
                                            chat = chat,
                                            selected = selected,
                                            isBusy = isBusy,
                                            isUnread = isUnread,
                                            onOpen = {
                                                vm.selectTab(MainTab.CHAT)
                                                vm.openSession(chat.sessionId)
                                                scope.launch { drawerState.close() }
                                            },
                                            onToggleBookmark = { vm.toggleBookmark(chat.sessionId) },
                                            onRename = {
                                                renameInput = chat.title
                                                renameTarget = chat
                                            },
                                            onDelete = { vm.deleteChat(chat.sessionId) }
                                        )
                                    }
                                    item(key = "spacer-pinned") {
                                        Spacer(Modifier.height(8.dp))
                                    }
                                }

                                if (recentChats.isNotEmpty()) {
                                    item(key = "hdr-recents") {
                                        DrawerSectionHeader(title = "Recents")
                                    }
                                    items(recentChats, key = { it.sessionId }) { chat ->
                                        val selected = state.activeTab == MainTab.CHAT && chat.sessionId == state.activeSessionId
                                        val isBusy = chat.busy || chat.sessionId in state.busySessionIds
                                        val isUnread = !selected && chat.sessionId in state.unreadSessionIds
                                        DrawerChatRow(
                                            chat = chat,
                                            selected = selected,
                                            isBusy = isBusy,
                                            isUnread = isUnread,
                                            onOpen = {
                                                vm.selectTab(MainTab.CHAT)
                                                vm.openSession(chat.sessionId)
                                                scope.launch { drawerState.close() }
                                            },
                                            onToggleBookmark = { vm.toggleBookmark(chat.sessionId) },
                                            onRename = {
                                                renameInput = chat.title
                                                renameTarget = chat
                                            },
                                            onDelete = { vm.deleteChat(chat.sessionId) }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // Projects tab: Live Persona Code & Desktop sessions from all machines
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (onlineProjectCount > 0) "$onlineProjectCount online" else "Live Desktop & Code",
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (onlineProjectCount > 0) lu.success else lu.muted
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0x14FFFFFF),
                                modifier = Modifier.clickable { vm.refreshCliSessions() }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Refresh,
                                        contentDescription = "Refresh projects",
                                        tint = lu.soft,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text("Refresh", fontSize = 11.sp, color = lu.soft)
                                }
                            }
                        }

                        Spacer(Modifier.height(6.dp))

                        if (state.cliOnlineSessions.isEmpty() && state.cliOfflineSessions.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 18.dp),
                                contentAlignment = Alignment.TopStart
                            ) {
                                Text(
                                    text = "No Persona Desktop or Code sessions found yet. Start Persona Code or Desktop on any machine to control it from here.",
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = lu.muted
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (state.cliOnlineSessions.isNotEmpty()) {
                                    item(key = "hdr-cli-online") {
                                        DrawerSectionHeader(title = "Online")
                                    }
                                    items(
                                        items = state.cliOnlineSessions,
                                        key = { "on:${it.sessionId}" }
                                    ) { cli ->
                                        val selected = state.activeTab == MainTab.CHAT && cli.sessionId == state.activeSessionId
                                        DrawerCliSessionRow(
                                            cli = cli,
                                            selected = selected,
                                            isBusy = cli.busy || cli.sessionId in state.busySessionIds,
                                            onOpen = {
                                                vm.selectTab(MainTab.CHAT)
                                                vm.openSession(cli.sessionId)
                                                scope.launch { drawerState.close() }
                                            }
                                        )
                                    }
                                    item(key = "spacer-cli-online") {
                                        Spacer(Modifier.height(8.dp))
                                    }
                                }

                                if (state.cliOfflineSessions.isNotEmpty()) {
                                    item(key = "hdr-cli-offline") {
                                        DrawerSectionHeader(title = "Recent Offline")
                                    }
                                    items(
                                        items = state.cliOfflineSessions,
                                        key = { "off:${it.sessionId}" }
                                    ) { cli ->
                                        val selected = state.activeTab == MainTab.CHAT && cli.sessionId == state.activeSessionId
                                        DrawerCliSessionRow(
                                            cli = cli,
                                            selected = selected,
                                            isBusy = false,
                                            onOpen = {
                                                vm.selectTab(MainTab.CHAT)
                                                vm.openSession(cli.sessionId)
                                                scope.launch { drawerState.close() }
                                            }
                                        )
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
                        onAnswerAskUser = vm::answerAskUser,
                        onToggleUltra = { vm.toggleUltraMode() },
                        onSetEffort = vm::setEffortLevel,
                        onToggleAuthProfile = vm::toggleAuthProfile,
                        onDeleteMessage = vm::deleteMessage,
                        onCancelWakeup = vm::cancelWakeup,
                        onApproveTool = vm::approveTool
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
private fun DrawerModeChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val lu = LocalLumina.current
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = if (selected) Color(0x1CFFFFFF) else Color(0x0AFFFFFF),
        border = BorderStroke(1.dp, if (selected) lu.borderStrong else lu.border),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) Color.White else lu.soft,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) Color.White else lu.muted,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun DrawerSegmentedSwitcher(
    selectedTab: DrawerListTab,
    onlineProjectCount: Int,
    onSelectTab: (DrawerListTab) -> Unit
) {
    val lu = LocalLumina.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0x0EFFFFFF),
        border = BorderStroke(1.dp, lu.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val chatsActive = selectedTab == DrawerListTab.CHATS
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = if (chatsActive) Color(0x22FFFFFF) else Color.Transparent,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSelectTab(DrawerListTab.CHATS) }
            ) {
                Box(
                    modifier = Modifier.padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Chats",
                        fontSize = 13.sp,
                        fontWeight = if (chatsActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (chatsActive) Color.White else lu.muted
                    )
                }
            }

            val projectsActive = selectedTab == DrawerListTab.PROJECTS
            Surface(
                shape = RoundedCornerShape(9.dp),
                color = if (projectsActive) Color(0x22FFFFFF) else Color.Transparent,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSelectTab(DrawerListTab.PROJECTS) }
            ) {
                Row(
                    modifier = Modifier.padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Projects",
                        fontSize = 13.sp,
                        fontWeight = if (projectsActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (projectsActive) Color.White else lu.muted
                    )
                    if (onlineProjectCount > 0) {
                        Spacer(Modifier.width(5.dp))
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(lu.success)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerSearchBar(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit
) {
    val lu = LocalLumina.current
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = Color(0x10FFFFFF),
        border = BorderStroke(1.dp, lu.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = "Search",
                tint = lu.muted,
                modifier = Modifier.size(16.dp)
            )
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search chats…",
                        fontSize = 13.sp,
                        color = lu.muted,
                        maxLines = 1
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 13.sp
                    ),
                    cursorBrush = SolidColor(lu.accentCyan),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (isSearching) {
                CircularProgressIndicator(
                    strokeWidth = 1.5.dp,
                    color = lu.accentCyan,
                    modifier = Modifier.size(14.dp)
                )
            } else if (query.isNotEmpty()) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "Clear search",
                    tint = lu.muted,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(onClick = onClear)
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionHeader(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    val lu = LocalLumina.current
    Row(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = lu.warn,
                modifier = Modifier.size(12.dp)
            )
        }
        Text(
            text = title,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
            color = lu.muted
        )
    }
}

@Composable
private fun DrawerChatRow(
    chat: WebChatSummary,
    selected: Boolean,
    isBusy: Boolean,
    isUnread: Boolean,
    onOpen: () -> Unit,
    onToggleBookmark: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val lu = LocalLumina.current
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0x1AFFFFFF) else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                isBusy -> {
                    BusyIndicatorDot()
                    Spacer(Modifier.width(8.dp))
                }
                chat.waiting -> {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = "Waiting",
                        tint = lu.warn,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                }
                isUnread -> {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(lu.accent)
                    )
                    Spacer(Modifier.width(8.dp))
                }
            }

            Text(
                text = chat.title.ifBlank { "New chat" },
                fontSize = 14.sp,
                fontWeight = if (isUnread || selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected || isUnread) Color.White else lu.soft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (chat.authProfile == "work") {
                Spacer(Modifier.width(6.dp))
                WorkProfileBadge()
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        Icons.Rounded.MoreHoriz,
                        contentDescription = "Chat actions",
                        tint = lu.muted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = Color(0xFF14141C)
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (chat.bookmarked) "Unpin" else "Pin",
                                fontSize = 13.5.sp,
                                color = Color.White
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (chat.bookmarked) Icons.Rounded.StarOutline else Icons.Rounded.Star,
                                contentDescription = null,
                                tint = lu.warn,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onToggleBookmark()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename", fontSize = 13.5.sp, color = Color.White) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DriveFileRenameOutline,
                                contentDescription = null,
                                tint = lu.soft,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", fontSize = 13.5.sp, color = lu.danger) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = lu.danger,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerSearchHitRow(
    hit: ChatSearchHit,
    selected: Boolean,
    onClick: () -> Unit
) {
    val lu = LocalLumina.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0x1AFFFFFF) else Color(0x08FFFFFF),
        border = BorderStroke(1.dp, lu.border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (hit.bookmarked) {
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = null,
                        tint = lu.warn,
                        modifier = Modifier.size(13.dp)
                    )
                }
                Text(
                    text = hit.title.ifBlank { "Untitled" },
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (hit.matchCount > 1) {
                    Text(
                        text = "${hit.matchCount}×",
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = lu.accentCyan
                    )
                }
            }
            if (hit.snippet.isNotBlank()) {
                Text(
                    text = hit.snippet.replace("\n", " ").trim(),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = lu.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DrawerCliSessionRow(
    cli: CliSessionSummary,
    selected: Boolean,
    isBusy: Boolean,
    onOpen: () -> Unit
) {
    val lu = LocalLumina.current
    val kindLabel = if (cli.clientKind.equals("desktop", ignoreCase = true)) "Desktop" else "Code"
    val subtitle = buildString {
        if (cli.project.isNotBlank()) append(cli.project)
        else if (cli.cwd.isNotBlank()) append(cli.cwd.substringAfterLast('/').substringAfterLast('\\'))
        if (cli.branch.isNotBlank()) {
            if (isNotEmpty()) append(" · ")
            append(cli.branch)
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0x1CFFFFFF) else Color(0x08FFFFFF),
        border = BorderStroke(1.dp, if (selected) lu.borderStrong else lu.border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                when {
                    isBusy -> BusyIndicatorDot()
                    cli.online -> Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(lu.success)
                    )
                    else -> Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(lu.muted.copy(alpha = 0.5f))
                    )
                }
                Text(
                    text = cli.title.ifBlank { cli.project.ifBlank { "CLI Session" } },
                    fontSize = 13.5.sp,
                    fontWeight = if (selected || cli.online) FontWeight.Medium else FontWeight.Normal,
                    color = if (cli.online || selected) Color.White else lu.soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = if (kindLabel == "Desktop") lu.accent.copy(alpha = 0.16f) else lu.accentCyan.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = kindLabel,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = if (kindLabel == "Desktop") lu.accent else lu.accentCyan,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                if (cli.authProfile == "work") {
                    WorkProfileBadge()
                }
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = lu.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 14.dp)
                )
            }
        }
    }
}

@Composable
private fun WorkProfileBadge() {
    val lu = LocalLumina.current
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = lu.accentWarm.copy(alpha = 0.16f),
        border = BorderStroke(0.5.dp, lu.accentWarm.copy(alpha = 0.45f))
    ) {
        Text(
            text = "WORK",
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            color = lu.accentWarm,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp)
        )
    }
}
