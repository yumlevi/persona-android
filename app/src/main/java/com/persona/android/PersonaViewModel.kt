package com.persona.android

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.persona.android.model.*
import com.persona.android.network.PersonaClient
import com.persona.android.network.SecurePrefs
import com.persona.android.voice.VoiceController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class MainTab { CHAT, VOICE, SETTINGS }

data class AppUiState(
    val initialized: Boolean = false,
    val isAuthenticated: Boolean = false,
    val serverUrl: String = SecurePrefs.DEFAULT_SERVER_URL,
    val username: String = "",
    val role: String? = null,
    val agentDisplayName: String = "Persona",
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val connectionDetail: String? = null,
    val loginBusy: Boolean = false,
    val loginError: String? = null,

    val activeTab: MainTab = MainTab.CHAT,
    val oledBlack: Boolean = true,
    val speakReplies: Boolean = false,
    val prismState: PrismState = PrismState.IDLE,

    // Chat threads (always valid `web:chat:<id>`)
    val activeSessionId: String = WebChatIds.generate(),
    val webChats: List<WebChatSummary> = emptyList(),
    val unreadSessionIds: Set<String> = emptySet(),
    val busySessionIds: Set<String> = emptySet(),
    val ultraSessionIds: Set<String> = emptySet(),
    val messages: List<ChatMessage> = emptyList(),
    val isStreaming: Boolean = false,
    val activeToolName: String? = null,
    val pendingAttachments: List<ChatAttachment> = emptyList(),
    val pendingAskUser: PendingAskUser? = null,
    val composerDraft: String = "",
    val bannerMessage: String? = null,

    // Voice call / dictation
    val isRecording: Boolean = false,
    val voiceStatus: String? = null,
    val voiceCallMode: Boolean = false
) {
    val activeUltraMode: Boolean
        get() = activeSessionId in ultraSessionIds
}

class PersonaViewModel(application: Application) : AndroidViewModel(application) {

    val prefs = SecurePrefs(application)
    val client = PersonaClient(prefs)
    val voice = VoiceController(application, client.httpClient)

    private var learnResetJob: Job? = null
    private var listRefreshJob: Job? = null
    private var initialListLoaded = false

    // Dedup guard for local sends echoed back or retried within 2 seconds.
    private var lastLocalUserText: String? = null
    private var lastLocalUserSessionId: String? = null
    private var lastLocalUserTimestampMs: Long = 0L

    // Pending ask_user prompts that arrived for background sessions.
    private val backgroundAskUsers = mutableMapOf<String, PendingAskUser>()

    private val initialSessionId: String = prefs.lastSessionId ?: WebChatIds.generate().also {
        prefs.lastSessionId = it
    }

    private val _state = MutableStateFlow(
        AppUiState(
            serverUrl = prefs.serverUrl,
            username = prefs.username,
            oledBlack = prefs.oledBlackMode,
            speakReplies = prefs.speakReplies,
            activeSessionId = initialSessionId
        )
    )
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    init {
        observeSocketEvents()
        bootstrapSession()
    }

    private fun bootstrapSession() {
        viewModelScope.launch {
            val check = client.checkAuth()
            check.onSuccess { res ->
                if (res.authenticated || !res.needsAuth) {
                    _state.update {
                        it.copy(
                            initialized = true,
                            isAuthenticated = true,
                            username = res.username ?: it.username,
                            role = res.role,
                            connectionState = ConnectionState.CONNECTING
                        )
                    }
                    client.connectWebSocket()
                } else {
                    _state.update { it.copy(initialized = true, isAuthenticated = false) }
                }
            }.onFailure {
                _state.update { it.copy(initialized = true, isAuthenticated = false) }
            }
        }
    }

    fun login(serverUrl: String, username: String, password: String) {
        viewModelScope.launch {
            _state.update { it.copy(loginBusy = true, loginError = null) }
            client.login(serverUrl, username, password)
                .onSuccess { res ->
                    _state.update {
                        it.copy(
                            loginBusy = false,
                            isAuthenticated = true,
                            serverUrl = prefs.serverUrl,
                            username = res.user ?: username,
                            role = res.role,
                            connectionState = ConnectionState.CONNECTING
                        )
                    }
                    client.connectWebSocket()
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            loginBusy = false,
                            loginError = err.message ?: "Unable to sign in"
                        )
                    }
                }
        }
    }

    fun logout() {
        viewModelScope.launch {
            voice.stopPlayback()
            client.logout()
            initialListLoaded = false
            backgroundAskUsers.clear()
            val freshId = WebChatIds.generate()
            prefs.lastSessionId = freshId
            _state.update {
                it.copy(
                    isAuthenticated = false,
                    connectionState = ConnectionState.DISCONNECTED,
                    activeSessionId = freshId,
                    messages = emptyList(),
                    webChats = emptyList(),
                    unreadSessionIds = emptySet(),
                    busySessionIds = emptySet(),
                    ultraSessionIds = emptySet(),
                    isStreaming = false,
                    activeToolName = null,
                    pendingAskUser = null,
                    prismState = PrismState.IDLE
                )
            }
        }
    }

    /** Call from Activity `onResume` / lifecycle foreground hook to restore socket seamlessly. */
    fun onAppForeground() {
        val st = _state.value
        if (!st.isAuthenticated) return
        if (!client.isConnected) {
            _state.update { it.copy(connectionState = ConnectionState.CONNECTING) }
            client.ensureConnected()
        } else {
            client.requestWebChatList()
            if (!st.isStreaming && st.webChats.any { it.sessionId == st.activeSessionId }) {
                client.requestChatHistory(st.activeSessionId)
            }
        }
    }

    fun ensureConnected() = onAppForeground()

    fun selectTab(tab: MainTab) {
        _state.update { it.copy(activeTab = tab) }
    }

    fun setOledBlack(enabled: Boolean) {
        prefs.oledBlackMode = enabled
        _state.update { it.copy(oledBlack = enabled) }
    }

    fun setSpeakReplies(enabled: Boolean) {
        prefs.speakReplies = enabled
        _state.update { it.copy(speakReplies = enabled) }
    }

    fun updateDraft(text: String) {
        _state.update { it.copy(composerDraft = text) }
    }

    fun injectSharedText(text: String) {
        if (text.isBlank()) return
        _state.update {
            val next = if (it.composerDraft.isBlank()) text else "${it.composerDraft}\n$text"
            it.copy(activeTab = MainTab.CHAT, composerDraft = next)
        }
    }

    fun attachUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val bytes = runCatching {
                resolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull() ?: return@launch
            if (bytes.size > 12 * 1024 * 1024) {
                _state.update { it.copy(bannerMessage = "Attachment too large (max 12 MB)") }
                return@launch
            }
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
            val item = ChatAttachment(name = name, mediaType = mime, base64Data = b64)
            _state.update { it.copy(pendingAttachments = it.pendingAttachments + item) }
        }
    }

    fun removeAttachment(index: Int) {
        _state.update { st ->
            st.copy(pendingAttachments = st.pendingAttachments.filterIndexed { i, _ -> i != index })
        }
    }

    fun dismissBanner() {
        _state.update { it.copy(bannerMessage = null) }
    }

    fun openSession(sessionId: String) {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: WebChatIds.generate()
        prefs.lastSessionId = valid
        val isKnownOnServer = _state.value.webChats.any { it.sessionId == valid }
        val isBusy = valid in _state.value.busySessionIds
        val pendingAsk = backgroundAskUsers.remove(valid)
        _state.update {
            it.copy(
                activeSessionId = valid,
                messages = emptyList(),
                unreadSessionIds = it.unreadSessionIds - valid,
                isStreaming = isBusy,
                activeToolName = null,
                pendingAskUser = pendingAsk,
                prismState = if (isBusy) PrismState.THINKING else PrismState.IDLE
            )
        }
        if (isKnownOnServer) {
            client.requestChatHistory(valid)
        }
    }

    fun createNewChat() {
        val st = _state.value
        val alreadyFreshEmpty = st.messages.isEmpty() && st.webChats.none { it.sessionId == st.activeSessionId }
        if (alreadyFreshEmpty) return
        val sessionId = WebChatIds.generate()
        openSession(sessionId)
    }

    fun renameChat(sessionId: String, title: String) {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        _state.update { st ->
            st.copy(
                webChats = st.webChats.map { c ->
                    if (c.sessionId == valid) c.copy(title = clean) else c
                }
            )
        }
        client.renameChat(valid, clean)
    }

    fun toggleUltraMode(sessionId: String = _state.value.activeSessionId) {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: return
        val next = valid !in _state.value.ultraSessionIds
        client.setUltraMode(valid, next)
    }

    fun deleteChat(sessionId: String) {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: return
        client.deleteWebChat(valid)
        backgroundAskUsers.remove(valid)
        val remaining = _state.value.webChats.filterNot { it.sessionId == valid }
        _state.update {
            it.copy(
                unreadSessionIds = it.unreadSessionIds - valid,
                busySessionIds = it.busySessionIds - valid,
                ultraSessionIds = it.ultraSessionIds - valid
            )
        }
        if (_state.value.activeSessionId == valid) {
            val nextSession = remaining.firstOrNull()?.sessionId ?: WebChatIds.generate()
            openSession(nextSession)
        }
    }

    fun sendCurrentDraft() {
        val st = _state.value
        val content = st.composerDraft.trim()
        val attachments = st.pendingAttachments
        if (content.isBlank() && attachments.isEmpty()) return

        sendTextMessage(content.ifBlank { "(attached file)" }, attachments)
        _state.update { it.copy(composerDraft = "", pendingAttachments = emptyList()) }
    }

    fun sendTextMessage(content: String, attachments: List<ChatAttachment> = emptyList()) {
        val st = _state.value
        val sid = WebChatIds.normalizeOrNull(st.activeSessionId) ?: WebChatIds.generate()
        lastLocalUserText = content
        lastLocalUserSessionId = sid
        lastLocalUserTimestampMs = System.currentTimeMillis()
        val userMsg = ChatMessage(
            id = "u-${System.currentTimeMillis()}",
            role = "user",
            text = content
        )
        _state.update {
            it.copy(
                activeSessionId = sid,
                messages = closeOpenToolRuns(it.messages) + userMsg,
                isStreaming = true,
                busySessionIds = it.busySessionIds + sid,
                unreadSessionIds = it.unreadSessionIds - sid,
                prismState = PrismState.THINKING,
                activeToolName = null,
                pendingAskUser = null
            )
        }
        val ok = client.sendChatMessage(
            sessionId = sid,
            content = content,
            userName = st.username,
            speakReply = st.speakReplies,
            attachments = attachments
        )
        if (!ok) {
            _state.update {
                it.copy(
                    isStreaming = false,
                    busySessionIds = it.busySessionIds - sid,
                    prismState = PrismState.IDLE,
                    bannerMessage = "Not connected — reconnecting to Persona…"
                )
            }
            client.connectWebSocket()
        } else {
            scheduleListRefresh(500L)
        }
    }

    fun stopCurrentTurn() {
        val sid = _state.value.activeSessionId
        client.stopChat(sid)
        _state.update {
            it.copy(
                isStreaming = false,
                busySessionIds = it.busySessionIds - sid,
                prismState = PrismState.IDLE,
                activeToolName = null
            )
        }
    }

    fun answerAskUser(answer: String) {
        val st = _state.value
        val q = st.pendingAskUser ?: return
        client.answerAskUser(q.qid, answer, q.sessionId ?: st.activeSessionId)
        _state.update { it.copy(pendingAskUser = null) }
    }

    fun playMessageAudio(msg: ChatMessage) {
        val url = msg.audioStreamUrl
        if (!url.isNullOrBlank()) {
            voice.playStreamUrl(client.resolveAbsoluteUrl(url))
        } else {
            client.requestTts(msg.spokenText ?: msg.text)
        }
    }

    fun stopAudio() {
        voice.stopPlayback()
    }

    // ── Voice Capture (Dictate or Hands-Free Voice Turn) ────────────────────

    fun toggleRecording(callMode: Boolean) {
        if (voice.isRecording) {
            val result = voice.stopRecording()
            _state.update { it.copy(isRecording = false, voiceStatus = "Transcribing…", prismState = PrismState.THINKING) }
            result.onSuccess { (b64, mime) ->
                val ok = client.sendVoiceAudio(
                    audioBase64 = b64,
                    mimeType = mime,
                    mode = if (callMode) "call" else "transcribe",
                    sessionId = _state.value.activeSessionId,
                    userName = _state.value.username
                )
                if (!ok) {
                    _state.update {
                        it.copy(
                            voiceStatus = null,
                            prismState = PrismState.IDLE,
                            bannerMessage = "Not connected — reconnecting to Persona…"
                        )
                    }
                    client.ensureConnected()
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        voiceStatus = null,
                        prismState = PrismState.IDLE,
                        bannerMessage = err.message ?: "Recording failed"
                    )
                }
            }
        } else {
            voice.stopPlayback()
            voice.startRecording()
                .onSuccess {
                    _state.update {
                        it.copy(
                            isRecording = true,
                            voiceCallMode = callMode,
                            voiceStatus = if (callMode) "Listening (tap to send)…" else "Recording dictation…",
                            prismState = PrismState.LEARNING
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(bannerMessage = err.message ?: "Microphone unavailable") }
                }
        }
    }

    private fun triggerLearningCooldown() {
        learnResetJob?.cancel()
        _state.update { it.copy(prismState = PrismState.LEARNING) }
        learnResetJob = viewModelScope.launch {
            delay(2500L)
            _state.update { st ->
                if (!st.isStreaming && st.prismState == PrismState.LEARNING) st.copy(prismState = PrismState.IDLE) else st
            }
        }
    }

    private fun scheduleListRefresh(delayMs: Long = 350L) {
        listRefreshJob?.cancel()
        listRefreshJob = viewModelScope.launch {
            delay(delayMs)
            client.requestWebChatList()
        }
    }

    // ── WebSocket Event Loop ────────────────────────────────────────────────

    private fun observeSocketEvents() {
        viewModelScope.launch {
            client.events.collect { event ->
                when (event) {
                    is WsEvent.Connected -> {
                        _state.update {
                            it.copy(
                                connectionState = ConnectionState.CONNECTED,
                                connectionDetail = null,
                                agentDisplayName = event.agentDisplayName ?: it.agentDisplayName
                            )
                        }
                        // On reconnect (after initial list was already loaded), refresh active chat history
                        // only if it exists on the server; otherwise wait for `webchat:list` to decide.
                        val st = _state.value
                        if (initialListLoaded && st.webChats.any { it.sessionId == st.activeSessionId }) {
                            client.requestChatHistory(st.activeSessionId)
                        }
                    }

                    is WsEvent.Disconnected -> {
                        _state.update {
                            it.copy(
                                connectionState = ConnectionState.RECONNECTING,
                                connectionDetail = event.reason,
                                isStreaming = false,
                                prismState = PrismState.IDLE
                            )
                        }
                    }

                    is WsEvent.AuthError -> {
                        _state.update {
                            it.copy(
                                isAuthenticated = false,
                                connectionState = ConnectionState.AUTH_REQUIRED,
                                loginError = event.error
                            )
                        }
                    }

                    is WsEvent.WebChatList -> {
                        val chats = event.chats
                        val serverBusy = chats.filter { it.busy }.map { it.sessionId }.toSet()
                        val serverUltra = chats.filter { it.ultra }.map { it.sessionId }.toSet()
                        val deleted = event.deleted
                        val wasInitial = !initialListLoaded
                        initialListLoaded = true

                        if (deleted != null) {
                            backgroundAskUsers.remove(deleted)
                        }

                        _state.update { st ->
                            val mergedBusy = buildSet {
                                addAll(serverBusy)
                                if (st.isStreaming && st.activeSessionId != deleted) {
                                    add(st.activeSessionId)
                                }
                            }
                            st.copy(
                                webChats = chats,
                                busySessionIds = mergedBusy,
                                ultraSessionIds = serverUltra,
                                unreadSessionIds = if (deleted != null) st.unreadSessionIds - deleted else st.unreadSessionIds,
                                bannerMessage = event.error ?: st.bannerMessage
                            )
                        }

                        val cur = _state.value
                        if (deleted != null && deleted == cur.activeSessionId) {
                            val nextSession = chats.firstOrNull()?.sessionId ?: WebChatIds.generate()
                            openSession(nextSession)
                        } else if (wasInitial) {
                            val activeExists = chats.any { it.sessionId == cur.activeSessionId }
                            if (activeExists) {
                                client.requestChatHistory(cur.activeSessionId)
                            } else if (cur.messages.isEmpty()) {
                                // Stale saved ID deleted on web: keep a clean fresh web:chat:<id>
                                // without requesting history for a non-existent thread.
                                val fresh = WebChatIds.normalizeOrNull(cur.activeSessionId) ?: WebChatIds.generate()
                                prefs.lastSessionId = fresh
                            }
                        }
                    }

                    is WsEvent.ChatHistory -> {
                        val sid = WebChatIds.normalizeOrNull(event.sessionId) ?: return@collect
                        _state.update { st ->
                            val nextBusy = if (event.busy) st.busySessionIds + sid else st.busySessionIds - sid
                            if (sid != st.activeSessionId) {
                                return@update st.copy(busySessionIds = nextBusy)
                            }
                            // Preserve an active in-flight streaming assistant bubble so reconnect / history sync
                            // doesn't wipe live tokens mid-turn.
                            val liveStreamingTail = st.messages.lastOrNull()?.takeIf {
                                it.role == "assistant" && it.isStreaming
                            }
                            val reconciled = if (event.busy && liveStreamingTail != null) {
                                event.messages + liveStreamingTail
                            } else {
                                event.messages
                            }
                            val streaming = event.busy
                            st.copy(
                                messages = reconciled,
                                busySessionIds = nextBusy,
                                unreadSessionIds = st.unreadSessionIds - sid,
                                isStreaming = streaming,
                                prismState = when {
                                    liveStreamingTail != null && liveStreamingTail.text.isNotEmpty() -> PrismState.STREAMING
                                    streaming -> PrismState.THINKING
                                    else -> PrismState.IDLE
                                }
                            )
                        }
                    }

                    is WsEvent.ChatUserMessage -> {
                        val sid = WebChatIds.normalizeOrNull(event.sessionId) ?: return@collect
                        if (sid == _state.value.activeSessionId) {
                            val now = System.currentTimeMillis()
                            val isRecentLocalDup = lastLocalUserSessionId == sid &&
                                lastLocalUserText == event.text &&
                                (now - lastLocalUserTimestampMs) <= 2_000L
                            if (!isRecentLocalDup) {
                                val userMsg = ChatMessage(
                                    id = "u-sync-$now",
                                    role = "user",
                                    text = event.text
                                )
                                _state.update {
                                    it.copy(
                                        messages = closeOpenToolRuns(it.messages) + userMsg,
                                        isStreaming = true,
                                        busySessionIds = it.busySessionIds + sid,
                                        unreadSessionIds = it.unreadSessionIds - sid,
                                        prismState = PrismState.THINKING,
                                        activeToolName = null
                                    )
                                }
                            }
                            scheduleListRefresh(500L)
                        } else {
                            _state.update {
                                it.copy(
                                    unreadSessionIds = it.unreadSessionIds + sid,
                                    busySessionIds = it.busySessionIds + sid
                                )
                            }
                            scheduleListRefresh(350L)
                        }
                    }

                    is WsEvent.ChatStart -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        _state.update { st ->
                            val nextBusy = st.busySessionIds + sid
                            if (sid == st.activeSessionId) {
                                st.copy(
                                    busySessionIds = nextBusy,
                                    isStreaming = true,
                                    prismState = PrismState.THINKING,
                                    activeToolName = null
                                )
                            } else {
                                st.copy(busySessionIds = nextBusy)
                            }
                        }
                        if (sid != _state.value.activeSessionId) {
                            scheduleListRefresh(600L)
                        }
                    }

                    is WsEvent.ChatBusy -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        _state.update { st ->
                            val nextBusy = st.busySessionIds + sid
                            if (sid == st.activeSessionId) {
                                st.copy(
                                    busySessionIds = nextBusy,
                                    isStreaming = true,
                                    prismState = if (st.prismState == PrismState.IDLE) PrismState.THINKING else st.prismState
                                )
                            } else {
                                st.copy(busySessionIds = nextBusy)
                            }
                        }
                    }

                    is WsEvent.ChatThinking -> {
                        if (matchesActive(event.sessionId)) {
                            appendStreamingDelta(thinkingDelta = event.text)
                            _state.update {
                                it.copy(
                                    isStreaming = true,
                                    busySessionIds = it.busySessionIds + it.activeSessionId,
                                    prismState = PrismState.THINKING
                                )
                            }
                        }
                    }

                    is WsEvent.ChatTool -> {
                        if (matchesActive(event.sessionId)) {
                            recordToolEvent(
                                toolName = event.tool,
                                inputSummary = event.inputSummary,
                                inputRaw = event.inputRaw,
                                state = if (event.inputSummary.isNotBlank()) "running" else "calling",
                                updateExisting = false
                            )
                            _state.update {
                                it.copy(
                                    isStreaming = true,
                                    busySessionIds = it.busySessionIds + it.activeSessionId,
                                    prismState = PrismState.TOOL,
                                    activeToolName = event.tool
                                )
                            }
                        }
                    }

                    is WsEvent.ChatDelta -> {
                        if (matchesActive(event.sessionId)) {
                            appendStreamingDelta(textDelta = event.text)
                            _state.update {
                                it.copy(
                                    isStreaming = true,
                                    busySessionIds = it.busySessionIds + it.activeSessionId,
                                    prismState = PrismState.STREAMING,
                                    activeToolName = null
                                )
                            }
                        }
                    }

                    is WsEvent.ChatChunk -> {
                        if (matchesActive(event.sessionId)) {
                            appendStreamingDelta(textDelta = event.text)
                            _state.update {
                                it.copy(
                                    isStreaming = true,
                                    busySessionIds = it.busySessionIds + it.activeSessionId,
                                    prismState = PrismState.STREAMING,
                                    activeToolName = null
                                )
                            }
                        }
                    }

                    is WsEvent.ChatDone -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            _state.update {
                                it.copy(
                                    busySessionIds = it.busySessionIds - sid,
                                    unreadSessionIds = it.unreadSessionIds + sid
                                )
                            }
                            scheduleListRefresh(350L)
                        } else {
                            finalizeStreamingMessage(
                                finalText = event.text,
                                spokenText = event.spokenText,
                                audioStreamUrl = event.audioStreamUrl
                            )
                            _state.update {
                                it.copy(
                                    isStreaming = false,
                                    busySessionIds = it.busySessionIds - sid,
                                    activeToolName = null
                                )
                            }
                            triggerLearningCooldown()
                            if (!event.audioStreamUrl.isNullOrBlank() && _state.value.speakReplies) {
                                voice.playStreamUrl(client.resolveAbsoluteUrl(event.audioStreamUrl))
                            }
                            scheduleListRefresh(400L)
                        }
                    }

                    is WsEvent.ChatError -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            _state.update { it.copy(busySessionIds = it.busySessionIds - sid) }
                        } else {
                            _state.update {
                                it.copy(
                                    messages = closeOpenToolRuns(it.messages),
                                    isStreaming = false,
                                    busySessionIds = it.busySessionIds - sid,
                                    activeToolName = null,
                                    prismState = PrismState.IDLE,
                                    bannerMessage = event.error
                                )
                            }
                        }
                    }

                    is WsEvent.ChatCleared -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            _state.update {
                                it.copy(
                                    busySessionIds = it.busySessionIds - sid,
                                    unreadSessionIds = it.unreadSessionIds - sid
                                )
                            }
                        } else {
                            _state.update {
                                it.copy(
                                    messages = emptyList(),
                                    isStreaming = false,
                                    busySessionIds = it.busySessionIds - sid,
                                    activeToolName = null,
                                    pendingAskUser = null,
                                    prismState = PrismState.IDLE
                                )
                            }
                        }
                    }

                    is WsEvent.UltraMode -> {
                        val sid = WebChatIds.normalizeOrNull(event.sessionId)
                        _state.update { st ->
                            val nextUltra = when {
                                sid == null -> st.ultraSessionIds
                                event.enabled -> st.ultraSessionIds + sid
                                else -> st.ultraSessionIds - sid
                            }
                            val nextChats = if (sid != null) {
                                st.webChats.map { c ->
                                    if (c.sessionId == sid) c.copy(ultra = event.enabled) else c
                                }
                            } else st.webChats
                            st.copy(
                                ultraSessionIds = nextUltra,
                                webChats = nextChats,
                                bannerMessage = event.error ?: st.bannerMessage
                            )
                        }
                    }

                    is WsEvent.AskUserPrompt -> {
                        val sid = WebChatIds.normalizeOrNull(event.prompt.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            backgroundAskUsers[sid] = event.prompt
                            _state.update { it.copy(unreadSessionIds = it.unreadSessionIds + sid) }
                        } else {
                            _state.update { it.copy(pendingAskUser = event.prompt, prismState = PrismState.IDLE) }
                        }
                    }

                    is WsEvent.AskUserAck -> {
                        val sid = WebChatIds.normalizeOrNull(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            backgroundAskUsers.remove(sid)
                        } else {
                            _state.update { st ->
                                val cleared = if (event.qid == null || st.pendingAskUser?.qid == event.qid) null else st.pendingAskUser
                                st.copy(
                                    pendingAskUser = cleared,
                                    bannerMessage = if (!event.ok && !event.error.isNullOrBlank()) event.error else st.bannerMessage
                                )
                            }
                        }
                    }

                    is WsEvent.AskUserResolved -> {
                        val sid = WebChatIds.normalizeOrNull(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            backgroundAskUsers.remove(sid)
                        } else {
                            _state.update { st ->
                                val cleared = if (event.qid == null || st.pendingAskUser?.qid == event.qid) null else st.pendingAskUser
                                st.copy(pendingAskUser = cleared)
                            }
                        }
                    }

                    is WsEvent.VoiceTranscribing -> {
                        _state.update { it.copy(voiceStatus = "Transcribing…", prismState = PrismState.THINKING) }
                    }

                    is WsEvent.VoiceTranscription -> {
                        _state.update {
                            val combined = if (it.composerDraft.isBlank()) event.text else "${it.composerDraft} ${event.text}"
                            it.copy(composerDraft = combined, voiceStatus = null, prismState = PrismState.IDLE)
                        }
                    }

                    is WsEvent.VoiceUserText -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            _state.update {
                                it.copy(
                                    unreadSessionIds = it.unreadSessionIds + sid,
                                    busySessionIds = it.busySessionIds + sid
                                )
                            }
                            scheduleListRefresh(400L)
                        } else {
                            val u = ChatMessage(id = "vu-${System.currentTimeMillis()}", role = "user", text = event.text)
                            _state.update {
                                it.copy(
                                    messages = closeOpenToolRuns(it.messages) + u,
                                    voiceStatus = "Thinking…",
                                    isStreaming = true,
                                    busySessionIds = it.busySessionIds + sid,
                                    prismState = PrismState.THINKING
                                )
                            }
                        }
                    }

                    is WsEvent.VoiceThinking -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            _state.update { it.copy(busySessionIds = it.busySessionIds + sid) }
                        } else {
                            _state.update { it.copy(voiceStatus = "Thinking…", isStreaming = true, prismState = PrismState.THINKING) }
                        }
                    }

                    is WsEvent.VoiceDelta -> {
                        if (matchesActive(event.sessionId)) {
                            appendStreamingDelta(textDelta = event.text)
                            _state.update { it.copy(voiceStatus = "Speaking…", isStreaming = true, prismState = PrismState.STREAMING) }
                        }
                    }

                    is WsEvent.VoiceTool -> {
                        if (matchesActive(event.sessionId)) {
                            recordToolEvent(toolName = event.tool, state = "calling", updateExisting = false)
                            _state.update { it.copy(voiceStatus = "Running ${event.tool}…", isStreaming = true, prismState = PrismState.TOOL) }
                        }
                    }

                    is WsEvent.VoiceResponse -> {
                        val sid = resolveSessionId(event.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            _state.update {
                                it.copy(
                                    busySessionIds = it.busySessionIds - sid,
                                    unreadSessionIds = it.unreadSessionIds + sid
                                )
                            }
                            scheduleListRefresh(400L)
                        } else {
                            finalizeStreamingMessage(
                                finalText = event.text,
                                spokenText = null,
                                audioStreamUrl = event.audioStreamUrl
                            )
                            _state.update {
                                it.copy(
                                    voiceStatus = null,
                                    isStreaming = false,
                                    busySessionIds = it.busySessionIds - sid,
                                    prismState = PrismState.IDLE
                                )
                            }
                            when {
                                !event.audioStreamUrl.isNullOrBlank() ->
                                    voice.playStreamUrl(client.resolveAbsoluteUrl(event.audioStreamUrl))
                                !event.audioBase64.isNullOrBlank() ->
                                    voice.playBase64Audio(event.audioBase64, event.audioMime ?: "audio/mpeg")
                            }
                            scheduleListRefresh(400L)
                        }
                    }

                    is WsEvent.VoiceAudioStream -> {
                        voice.playStreamUrl(client.resolveAbsoluteUrl(event.streamUrl))
                    }

                    is WsEvent.VoiceError -> {
                        _state.update {
                            it.copy(
                                voiceStatus = null,
                                isRecording = false,
                                isStreaming = false,
                                prismState = PrismState.IDLE,
                                bannerMessage = event.error
                            )
                        }
                    }

                    is WsEvent.GraphEvent -> {
                        if (!_state.value.isStreaming) {
                            triggerLearningCooldown()
                        }
                    }

                    is WsEvent.ChatStatus -> {
                        if (matchesActive(event.sessionId)) {
                            val toolName = event.raw["tool"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val detail = event.raw["detail"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val (inputSummary, inputRaw) = PersonaClient.summarizeToolInput(event.raw["input"])
                            val summary = inputSummary.ifBlank { detail }
                            when (event.status) {
                                "tool_progress" -> {
                                    val bytes = event.raw["bytes"]?.jsonPrimitive?.longOrNull
                                    recordToolEvent(
                                        toolName = toolName.ifBlank { "tool" },
                                        state = "progress",
                                        bytes = bytes,
                                        updateExisting = true
                                    )
                                }
                                "tool_exec_start" -> {
                                    recordToolEvent(
                                        toolName = toolName.ifBlank { "tool" },
                                        inputSummary = summary,
                                        inputRaw = inputRaw,
                                        state = "running",
                                        updateExisting = true
                                    )
                                    if (toolName.isNotBlank()) {
                                        _state.update { it.copy(prismState = PrismState.TOOL, activeToolName = toolName) }
                                    }
                                }
                                "tool_exec_done" -> {
                                    val durationMs = event.raw["durationMs"]?.jsonPrimitive?.longOrNull
                                    recordToolEvent(
                                        toolName = toolName.ifBlank { "tool" },
                                        inputSummary = summary,
                                        inputRaw = inputRaw,
                                        state = "done",
                                        durationMs = durationMs,
                                        updateExisting = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveSessionId(sessionId: String?): String? = WebChatIds.normalizeOrNull(sessionId)

    private fun matchesActive(sessionId: String?): Boolean {
        val normalized = WebChatIds.normalizeOrNull(sessionId) ?: return false
        return normalized == _state.value.activeSessionId
    }

    private fun closeOpenToolRuns(messages: List<ChatMessage>): List<ChatMessage> {
        var changed = false
        val out = messages.map { m ->
            if (m.role == "tool_run" && m.isStreaming) {
                changed = true
                m.copy(
                    isStreaming = false,
                    toolCalls = m.toolCalls.map { tc -> if (tc.state != "done") tc.copy(state = "done") else tc }
                )
            } else m
        }
        return if (changed) out else messages
    }

    private fun recordToolEvent(
        toolName: String,
        inputSummary: String = "",
        inputRaw: String = "",
        state: String = "calling",
        bytes: Long? = null,
        durationMs: Long? = null,
        updateExisting: Boolean = false
    ) {
        val cleanName = toolName.trim().ifEmpty { "tool" }
        _state.update { st ->
            val list = st.messages.toMutableList()
            // Finalize any non-empty streaming text bubble (or drop an empty placeholder)
            // before adding/updating the run's grouped tool card, matching web chat.js.
            val tail = list.lastOrNull()
            if (tail != null && tail.role == "assistant" && tail.isStreaming) {
                if (tail.text.isNotBlank() || tail.thinking.isNotBlank()) {
                    list[list.lastIndex] = tail.copy(isStreaming = false)
                } else {
                    list.removeAt(list.lastIndex)
                }
            }

            // Find an open tool_run group from the current assistant turn (not crossing a user turn).
            val groupIdx = run {
                var found = -1
                for (i in list.lastIndex downTo 0) {
                    val m = list[i]
                    if (m.role == "user") break
                    if (m.role == "tool_run" && m.isStreaming) {
                        found = i
                        break
                    }
                }
                found
            }

            if (groupIdx >= 0) {
                val group = list[groupIdx]
                val calls = group.toolCalls.toMutableList()
                val matchIdx = if (updateExisting) {
                    calls.indexOfLast { ev ->
                        ev.state != "done" && (ev.name == cleanName || ev.name == "tool" || cleanName == "tool")
                    }
                } else -1

                if (matchIdx >= 0) {
                    val existing = calls[matchIdx]
                    calls[matchIdx] = existing.copy(
                        name = if (cleanName != "tool") cleanName else existing.name,
                        summary = inputSummary.ifBlank { existing.summary },
                        raw = inputRaw.ifBlank { existing.raw },
                        state = state,
                        bytes = bytes ?: existing.bytes,
                        durationMs = durationMs ?: existing.durationMs
                    )
                } else {
                    calls.add(
                        ToolCallEvent(
                            name = cleanName,
                            summary = inputSummary,
                            raw = inputRaw,
                            state = state,
                            bytes = bytes,
                            durationMs = durationMs
                        )
                    )
                }
                list[groupIdx] = group.copy(
                    toolCalls = calls,
                    toolsUsed = calls.map { it.name }.distinct()
                )
            } else {
                val first = ToolCallEvent(
                    name = cleanName,
                    summary = inputSummary,
                    raw = inputRaw,
                    state = state,
                    bytes = bytes,
                    durationMs = durationMs
                )
                list.add(
                    ChatMessage(
                        id = "tools-live-${System.currentTimeMillis()}-${list.size}",
                        role = "tool_run",
                        text = "",
                        toolsUsed = listOf(first.name),
                        toolCalls = listOf(first),
                        isStreaming = true
                    )
                )
            }
            st.copy(messages = list)
        }
    }

    private fun appendStreamingDelta(
        textDelta: String? = null,
        thinkingDelta: String? = null
    ) {
        _state.update { st ->
            val list = st.messages.toMutableList()
            val last = list.lastOrNull()
            if (last != null && last.role == "assistant" && last.isStreaming) {
                list[list.lastIndex] = last.copy(
                    text = if (textDelta != null) last.text + textDelta else last.text,
                    thinking = if (thinkingDelta != null) last.thinking + thinkingDelta else last.thinking
                )
            } else {
                list.add(
                    ChatMessage(
                        id = "a-stream-${System.currentTimeMillis()}",
                        role = "assistant",
                        text = textDelta.orEmpty(),
                        thinking = thinkingDelta.orEmpty(),
                        isStreaming = true
                    )
                )
            }
            st.copy(messages = list)
        }
    }

    private fun finalizeStreamingMessage(
        finalText: String,
        spokenText: String?,
        audioStreamUrl: String?
    ) {
        _state.update { st ->
            val list = closeOpenToolRuns(st.messages).toMutableList()
            val last = list.lastOrNull()
            if (last != null && last.role == "assistant" && last.isStreaming) {
                list[list.lastIndex] = last.copy(
                    text = finalText.ifBlank { last.text },
                    isStreaming = false,
                    spokenText = spokenText,
                    audioStreamUrl = audioStreamUrl
                )
            } else if (finalText.isNotBlank()) {
                list.add(
                    ChatMessage(
                        id = "a-${System.currentTimeMillis()}",
                        role = "assistant",
                        text = finalText,
                        isStreaming = false,
                        spokenText = spokenText,
                        audioStreamUrl = audioStreamUrl
                    )
                )
            }
            st.copy(messages = list)
        }
    }

    override fun onCleared() {
        super.onCleared()
        voice.release()
        client.disconnectWebSocket()
    }
}
