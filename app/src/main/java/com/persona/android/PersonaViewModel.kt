package com.persona.android

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.Coil
import coil.ImageLoader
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

    // Chat threads (`web:chat:<id>` or observed `cli:<user>@...`)
    val activeSessionId: String = WebChatIds.generate(),
    val webChats: List<WebChatSummary> = emptyList(),
    val unreadSessionIds: Set<String> = emptySet(),
    val busySessionIds: Set<String> = emptySet(),
    val ultraSessionIds: Set<String> = emptySet(),
    val effortBySession: Map<String, String> = emptyMap(),
    val authProfileBySession: Map<String, String> = emptyMap(),
    val wakeupsBySession: Map<String, List<PendingWakeup>> = emptyMap(),
    val subagentsBySession: Map<String, List<SubagentWorkerState>> = emptyMap(),
    val searchQuery: String = "",
    val searchResults: List<ChatSearchHit> = emptyList(),
    val isSearching: Boolean = false,
    val cliOnlineSessions: List<CliSessionSummary> = emptyList(),
    val cliOfflineSessions: List<CliSessionSummary> = emptyList(),
    val cliConnected: Boolean = false,
    val pendingToolApprovals: List<PendingToolApproval> = emptyList(),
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

    val isActiveUltra: Boolean
        get() = activeSessionId in ultraSessionIds

    val activeEffortLevel: String
        get() = effortBySession[activeSessionId] ?: "auto"

    val activeAuthProfile: String
        get() = authProfileBySession[activeSessionId] ?: "personal"

    val activeWakeups: List<PendingWakeup>
        get() = wakeupsBySession[activeSessionId].orEmpty()

    val activeSubagents: List<SubagentWorkerState>
        get() = subagentsBySession[activeSessionId].orEmpty()

    val isViewingCliSession: Boolean
        get() = WebChatIds.isCliSession(activeSessionId)

    val activeCliSummary: CliSessionSummary?
        get() = (cliOnlineSessions + cliOfflineSessions).firstOrNull { it.sessionId == activeSessionId }
}

class PersonaViewModel(application: Application) : AndroidViewModel(application) {

    val prefs = SecurePrefs(application)
    val client = PersonaClient(prefs)
    val voice = VoiceController(application, client.httpClient)

    private var learnResetJob: Job? = null
    private var listRefreshJob: Job? = null
    private var searchJob: Job? = null
    private var searchReqCounter = 0
    private var latestSearchReqId: String? = null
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
        // Share PersonaClient's cookie-authenticated OkHttpClient with Coil so
        // inline /files/... (rewritten from /workspace/...) images load with session auth.
        Coil.setImageLoader(
            ImageLoader.Builder(application)
                .okHttpClient(client.httpClient)
                .crossfade(true)
                .build()
        )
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
            searchJob?.cancel()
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
                    effortBySession = emptyMap(),
                    authProfileBySession = emptyMap(),
                    wakeupsBySession = emptyMap(),
                    subagentsBySession = emptyMap(),
                    searchQuery = "",
                    searchResults = emptyList(),
                    isSearching = false,
                    cliOnlineSessions = emptyList(),
                    cliOfflineSessions = emptyList(),
                    cliConnected = false,
                    pendingToolApprovals = emptyList(),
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
            client.requestCliSessions()
            if (WebChatIds.isCliSession(st.activeSessionId)) {
                client.observeCliSession(st.activeSessionId)
                if (!st.isStreaming) client.requestChatHistory(st.activeSessionId)
            } else if (!st.isStreaming && st.webChats.any { it.sessionId == st.activeSessionId }) {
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
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: WebChatIds.generate()
        val prevSid = _state.value.activeSessionId
        val isCli = WebChatIds.isCliSession(valid)
        if (prevSid != valid && WebChatIds.isCliSession(prevSid)) {
            client.unobserveCliSession(prevSid)
        }
        if (!isCli) {
            prefs.lastSessionId = valid
        }
        val isKnownOnServer = if (isCli) true else _state.value.webChats.any { it.sessionId == valid }
        val isBusy = valid in _state.value.busySessionIds
        val pendingAsk = backgroundAskUsers.remove(valid)
        val cliSummary = if (isCli) {
            (_state.value.cliOnlineSessions + _state.value.cliOfflineSessions).firstOrNull { it.sessionId == valid }
        } else null
        _state.update {
            it.copy(
                activeSessionId = valid,
                messages = emptyList(),
                unreadSessionIds = it.unreadSessionIds - valid,
                isStreaming = isBusy,
                activeToolName = null,
                pendingAskUser = pendingAsk,
                cliConnected = if (isCli) (cliSummary?.online ?: false) else false,
                pendingToolApprovals = emptyList(),
                prismState = if (isBusy) PrismState.THINKING else PrismState.IDLE
            )
        }
        if (isCli) {
            client.observeCliSession(valid)
            client.requestChatHistory(valid)
        } else if (isKnownOnServer) {
            client.requestChatHistory(valid)
        }
    }

    fun createNewChat() {
        val st = _state.value
        val alreadyFreshEmpty = !WebChatIds.isCliSession(st.activeSessionId) &&
            st.messages.isEmpty() &&
            st.webChats.none { it.sessionId == st.activeSessionId }
        if (alreadyFreshEmpty) return
        val sessionId = WebChatIds.generate()
        openSession(sessionId)
    }

    fun renameChat(sessionId: String, title: String) {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        _state.update { st ->
            st.copy(
                webChats = st.webChats.map { c ->
                    if (c.sessionId == valid) c.copy(title = clean) else c
                },
                cliOnlineSessions = st.cliOnlineSessions.map { c ->
                    if (c.sessionId == valid) c.copy(title = clean) else c
                },
                cliOfflineSessions = st.cliOfflineSessions.map { c ->
                    if (c.sessionId == valid) c.copy(title = clean) else c
                }
            )
        }
        client.renameChat(valid, clean)
    }

    fun toggleUltraMode() {
        toggleUltraMode(_state.value.activeSessionId)
    }

    fun toggleUltraMode(sessionId: String) {
        val valid = WebChatIds.normalizeSessionOrNull(sessionId) ?: return
        val next = valid !in _state.value.ultraSessionIds
        client.setUltraMode(valid, next)
    }

    fun setEffortLevel(level: String) {
        val sid = WebChatIds.normalizeSessionOrNull(_state.value.activeSessionId) ?: return
        val normalized = level.trim().lowercase().ifEmpty { "auto" }
        _state.update { it.copy(effortBySession = it.effortBySession + (sid to normalized)) }
        client.setEffortLevel(sid, normalized)
    }

    fun toggleAuthProfile() {
        val st = _state.value
        val sid = WebChatIds.normalizeSessionOrNull(st.activeSessionId) ?: return
        val next = if (st.activeAuthProfile == "work") "personal" else "work"
        _state.update { it.copy(authProfileBySession = it.authProfileBySession + (sid to next)) }
        client.setAuthProfile(sid, next)
    }

    fun toggleBookmark(sessionId: String) {
        val valid = WebChatIds.normalizeOrNull(sessionId) ?: return
        val current = _state.value.webChats.firstOrNull { it.sessionId == valid }?.bookmarked ?: false
        val next = !current
        _state.update { st ->
            st.copy(
                webChats = st.webChats.map { c ->
                    if (c.sessionId == valid) c.copy(bookmarked = next) else c
                },
                searchResults = st.searchResults.map { h ->
                    if (h.sessionId == valid) h.copy(bookmarked = next) else h
                }
            )
        }
        client.bookmarkChat(valid, next)
    }

    fun updateSearchQuery(query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            latestSearchReqId = null
            _state.update {
                it.copy(
                    searchQuery = query,
                    searchResults = emptyList(),
                    isSearching = false
                )
            }
            return
        }
        val reqId = "sr-${++searchReqCounter}"
        latestSearchReqId = reqId
        _state.update { it.copy(searchQuery = query, isSearching = true) }
        searchJob = viewModelScope.launch {
            delay(250L)
            val sent = client.searchChats(trimmed, reqId)
            if (!sent) {
                _state.update { it.copy(isSearching = false) }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        latestSearchReqId = null
        _state.update {
            it.copy(
                searchQuery = "",
                searchResults = emptyList(),
                isSearching = false
            )
        }
    }

    fun deleteMessage(messageId: Long, rewind: Boolean) {
        val st = _state.value
        val sid = WebChatIds.normalizeSessionOrNull(st.activeSessionId) ?: return
        val targetMsg = st.messages.firstOrNull { it.dbMessageId == messageId }
        val mode = when {
            rewind -> "rewind"
            targetMsg?.role == "user" -> "turn"
            else -> "message"
        }
        val sent = client.deleteMessage(sid, messageId, mode)
        if (!sent) {
            _state.update { it.copy(bannerMessage = "Not connected — unable to delete message") }
        }
    }

    fun cancelWakeup(wakeupId: Long) {
        val sid = WebChatIds.normalizeSessionOrNull(_state.value.activeSessionId) ?: return
        _state.update { st ->
            val current = st.wakeupsBySession[sid].orEmpty().filterNot { it.id == wakeupId }
            st.copy(
                wakeupsBySession = if (current.isEmpty()) st.wakeupsBySession - sid else st.wakeupsBySession + (sid to current),
                webChats = st.webChats.map { c ->
                    if (c.sessionId == sid) c.copy(wakeups = current, waiting = current.isNotEmpty()) else c
                }
            )
        }
        client.cancelWakeup(sid, wakeupId)
    }

    fun refreshCliSessions() {
        client.requestCliSessions()
    }

    fun approveTool(toolId: String, approved: Boolean, alwaysAllow: Boolean = false) {
        val sid = WebChatIds.normalizeSessionOrNull(_state.value.activeSessionId) ?: return
        client.approveTool(sid, toolId, approved, alwaysAllow)
        _state.update { st ->
            st.copy(pendingToolApprovals = st.pendingToolApprovals.filterNot { it.id == toolId })
        }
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
                ultraSessionIds = it.ultraSessionIds - valid,
                effortBySession = it.effortBySession - valid,
                authProfileBySession = it.authProfileBySession - valid,
                wakeupsBySession = it.wakeupsBySession - valid,
                subagentsBySession = it.subagentsBySession - valid
            )
        }
        if (_state.value.activeSessionId == valid) {
            val nextSession = remaining.firstOrNull()?.sessionId ?: WebChatIds.generate()
            openSession(nextSession)
        }
    }

    fun sendCurrentDraft() {
        val st = _state.value
        if (st.isViewingCliSession && !st.cliConnected) {
            _state.update {
                it.copy(bannerMessage = "This Persona Code / Desktop session is offline. Reconnect it to keep chatting.")
            }
            return
        }
        val content = st.composerDraft.trim()
        val attachments = st.pendingAttachments
        if (content.isBlank() && attachments.isEmpty()) return

        sendTextMessage(content.ifBlank { "(attached file)" }, attachments)
        _state.update { it.copy(composerDraft = "", pendingAttachments = emptyList()) }
    }

    fun sendTextMessage(content: String, attachments: List<ChatAttachment> = emptyList()) {
        val st = _state.value
        if (st.isViewingCliSession && !st.cliConnected) {
            _state.update {
                it.copy(bannerMessage = "This Persona Code / Desktop session is offline. Reconnect it to keep chatting.")
            }
            return
        }
        val sid = WebChatIds.normalizeSessionOrNull(st.activeSessionId) ?: WebChatIds.generate()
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
        } else if (!WebChatIds.isCliSession(sid)) {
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
            val st = _state.value
            if (st.isViewingCliSession && !st.cliConnected) {
                _state.update { it.copy(bannerMessage = "This Persona Code / Desktop session is offline.") }
                return
            }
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
                        client.requestWebChatList()
                        client.requestCliSessions()
                        // On reconnect, re-observe CLI session or refresh active chat history.
                        val st = _state.value
                        if (WebChatIds.isCliSession(st.activeSessionId)) {
                            client.observeCliSession(st.activeSessionId)
                            client.requestChatHistory(st.activeSessionId)
                        } else if (initialListLoaded && st.webChats.any { it.sessionId == st.activeSessionId }) {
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
                                // Preserve busy CLI sessions
                                st.busySessionIds.filterTo(this) { WebChatIds.isCliSession(it) }
                                addAll(serverBusy)
                                if (st.isStreaming && st.activeSessionId != deleted) {
                                    add(st.activeSessionId)
                                }
                            }
                            val mergedUltra = buildSet {
                                st.ultraSessionIds.filterTo(this) { WebChatIds.isCliSession(it) }
                                addAll(serverUltra)
                            }
                            val nextProfiles = st.authProfileBySession.toMutableMap()
                            val nextWakeups = st.wakeupsBySession.toMutableMap()
                            chats.forEach { c ->
                                nextProfiles[c.sessionId] = c.authProfile
                                if (c.wakeups.isNotEmpty()) {
                                    nextWakeups[c.sessionId] = c.wakeups
                                } else if (!c.waiting) {
                                    nextWakeups.remove(c.sessionId)
                                }
                            }
                            if (deleted != null) {
                                nextProfiles.remove(deleted)
                                nextWakeups.remove(deleted)
                            }
                            st.copy(
                                webChats = chats,
                                busySessionIds = mergedBusy,
                                ultraSessionIds = mergedUltra,
                                authProfileBySession = nextProfiles,
                                wakeupsBySession = nextWakeups,
                                unreadSessionIds = if (deleted != null) st.unreadSessionIds - deleted else st.unreadSessionIds,
                                bannerMessage = event.error ?: st.bannerMessage
                            )
                        }

                        val cur = _state.value
                        if (deleted != null && deleted == cur.activeSessionId) {
                            val nextSession = chats.firstOrNull()?.sessionId ?: WebChatIds.generate()
                            openSession(nextSession)
                        } else if (wasInitial && !WebChatIds.isCliSession(cur.activeSessionId)) {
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
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId) ?: return@collect
                        _state.update { st ->
                            val nextBusy = if (event.busy) st.busySessionIds + sid else st.busySessionIds - sid
                            val nextProfiles = if (!event.authProfile.isNullOrBlank()) {
                                st.authProfileBySession + (sid to event.authProfile)
                            } else st.authProfileBySession
                            val nextWakeups = if (event.wakeups.isNotEmpty()) {
                                st.wakeupsBySession + (sid to event.wakeups)
                            } else {
                                st.wakeupsBySession - sid
                            }
                            val nextSubagents = if (event.tasks.isNotEmpty()) {
                                st.subagentsBySession + (sid to event.tasks)
                            } else {
                                st.subagentsBySession - sid
                            }

                            if (sid != st.activeSessionId) {
                                return@update st.copy(
                                    busySessionIds = nextBusy,
                                    authProfileBySession = nextProfiles,
                                    wakeupsBySession = nextWakeups,
                                    subagentsBySession = nextSubagents
                                )
                            }
                            // Preserve an active in-flight streaming assistant bubble only when the server
                            // reports the session is still busy; when busy == false, never keep stuck streaming state.
                            val liveStreamingTail = if (event.busy) {
                                st.messages.lastOrNull()?.takeIf { it.role == "assistant" && it.isStreaming }
                            } else null
                            val reconciled = if (event.busy && liveStreamingTail != null) {
                                event.messages + liveStreamingTail
                            } else {
                                event.messages
                            }
                            val streaming = event.busy
                            st.copy(
                                messages = reconciled,
                                busySessionIds = nextBusy,
                                authProfileBySession = nextProfiles,
                                wakeupsBySession = nextWakeups,
                                subagentsBySession = nextSubagents,
                                cliConnected = event.cliConnected ?: st.cliConnected,
                                unreadSessionIds = st.unreadSessionIds - sid,
                                isStreaming = streaming,
                                activeToolName = if (streaming) st.activeToolName else null,
                                prismState = when {
                                    liveStreamingTail != null && liveStreamingTail.text.isNotEmpty() -> PrismState.STREAMING
                                    streaming -> PrismState.THINKING
                                    else -> PrismState.IDLE
                                }
                            )
                        }
                    }

                    is WsEvent.ChatUserMessage -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId) ?: return@collect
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
                            if (!WebChatIds.isCliSession(sid)) scheduleListRefresh(500L)
                        } else {
                            _state.update {
                                it.copy(
                                    unreadSessionIds = it.unreadSessionIds + sid,
                                    busySessionIds = it.busySessionIds + sid
                                )
                            }
                            if (!WebChatIds.isCliSession(sid)) scheduleListRefresh(350L)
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
                            if (!WebChatIds.isCliSession(sid)) scheduleListRefresh(350L)
                        } else {
                            finalizeStreamingMessage(
                                finalText = event.text,
                                spokenText = event.spokenText,
                                audioStreamUrl = event.audioStreamUrl,
                                userMessageId = event.userMessageId,
                                assistantMessageId = event.assistantMessageId
                            )
                            _state.update {
                                it.copy(
                                    isStreaming = false,
                                    busySessionIds = it.busySessionIds - sid,
                                    activeToolName = null
                                )
                            }
                            triggerLearningCooldown()
                            if (!event.fromPeer && !event.audioStreamUrl.isNullOrBlank() && _state.value.speakReplies) {
                                voice.playStreamUrl(client.resolveAbsoluteUrl(event.audioStreamUrl))
                            }
                            if (!WebChatIds.isCliSession(sid)) scheduleListRefresh(400L)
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
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId)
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

                    is WsEvent.EffortMode -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId)
                        _state.update { st ->
                            val nextEffort = if (sid != null) {
                                st.effortBySession + (sid to event.level)
                            } else st.effortBySession
                            st.copy(
                                effortBySession = nextEffort,
                                bannerMessage = event.error ?: st.bannerMessage
                            )
                        }
                    }

                    is WsEvent.AuthProfile -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId)
                        _state.update { st ->
                            val nextProfiles = if (sid != null) {
                                st.authProfileBySession + (sid to event.profile)
                            } else st.authProfileBySession
                            val nextChats = if (sid != null) {
                                st.webChats.map { c ->
                                    if (c.sessionId == sid) c.copy(authProfile = event.profile) else c
                                }
                            } else st.webChats
                            val nextOnline = if (sid != null) {
                                st.cliOnlineSessions.map { c ->
                                    if (c.sessionId == sid) c.copy(authProfile = event.profile) else c
                                }
                            } else st.cliOnlineSessions
                            val nextOffline = if (sid != null) {
                                st.cliOfflineSessions.map { c ->
                                    if (c.sessionId == sid) c.copy(authProfile = event.profile) else c
                                }
                            } else st.cliOfflineSessions
                            st.copy(
                                authProfileBySession = nextProfiles,
                                webChats = nextChats,
                                cliOnlineSessions = nextOnline,
                                cliOfflineSessions = nextOffline,
                                bannerMessage = event.error ?: st.bannerMessage
                            )
                        }
                    }

                    is WsEvent.SessionWakeups -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId) ?: _state.value.activeSessionId
                        _state.update { st ->
                            val nextWakeups = if (event.wakeups.isEmpty()) {
                                st.wakeupsBySession - sid
                            } else {
                                st.wakeupsBySession + (sid to event.wakeups)
                            }
                            val nextChats = st.webChats.map { c ->
                                if (c.sessionId == sid) c.copy(
                                    wakeups = event.wakeups,
                                    waiting = event.wakeups.isNotEmpty()
                                ) else c
                            }
                            st.copy(
                                wakeupsBySession = nextWakeups,
                                webChats = nextChats
                            )
                        }
                    }

                    is WsEvent.WebChatSearchResults -> {
                        if (event.reqId == null || event.reqId == latestSearchReqId) {
                            _state.update { st ->
                                st.copy(
                                    searchResults = event.results,
                                    isSearching = false
                                )
                            }
                        }
                    }

                    is WsEvent.DeleteMessageAck -> {
                        val msg = if (!event.ok) {
                            event.error ?: "Unable to delete message"
                        } else {
                            val base = "Removed ${event.deletedCount} message${if (event.deletedCount == 1) "" else "s"}"
                            val cleanedParts = buildList {
                                if (event.episodesDeleted > 0) {
                                    add("${event.episodesDeleted} episode${if (event.episodesDeleted == 1) "" else "s"}")
                                }
                                if (event.factsCleaned > 0) {
                                    add("${event.factsCleaned} fact${if (event.factsCleaned == 1) "" else "s"}")
                                }
                            }
                            if (cleanedParts.isEmpty()) base
                            else "$base · cleaned ${cleanedParts.joinToString(" (")}${if (cleanedParts.size > 1) ")" else ""}"
                        }
                        _state.update { it.copy(bannerMessage = msg) }
                    }

                    is WsEvent.SubagentEvent -> {
                        handleSubagentEvent(event)
                    }

                    is WsEvent.CliSessionsList -> {
                        _state.update { st ->
                            val activeCliOnline = event.online.firstOrNull { it.sessionId == st.activeSessionId }
                            val activeCliOffline = event.offline.firstOrNull { it.sessionId == st.activeSessionId }
                            val nextBusy = buildSet {
                                st.busySessionIds.filterTo(this) { !WebChatIds.isCliSession(it) }
                                event.online.filter { it.busy }.forEach { add(it.sessionId) }
                            }
                            val nextProfiles = st.authProfileBySession.toMutableMap()
                            (event.online + event.offline).forEach { s ->
                                nextProfiles[s.sessionId] = s.authProfile
                            }
                            val nextCliConnected = when {
                                !WebChatIds.isCliSession(st.activeSessionId) -> false
                                activeCliOnline != null -> true
                                activeCliOffline != null -> false
                                else -> st.cliConnected
                            }
                            st.copy(
                                cliOnlineSessions = event.online,
                                cliOfflineSessions = event.offline,
                                busySessionIds = nextBusy,
                                authProfileBySession = nextProfiles,
                                cliConnected = nextCliConnected
                            )
                        }
                    }

                    is WsEvent.SessionObserveOk -> {
                        _state.update { st ->
                            val nextBusy = if (event.active) st.busySessionIds + event.sessionId else st.busySessionIds - event.sessionId
                            if (event.sessionId != st.activeSessionId) {
                                st.copy(busySessionIds = nextBusy)
                            } else {
                                st.copy(
                                    busySessionIds = nextBusy,
                                    cliConnected = event.cliConnected,
                                    pendingToolApprovals = event.pendingApprovals,
                                    isStreaming = event.active || st.isStreaming
                                )
                            }
                        }
                    }

                    is WsEvent.SessionObserveError -> {
                        _state.update { st ->
                            val isActive = event.sessionId == null || event.sessionId == st.activeSessionId
                            st.copy(
                                cliConnected = if (isActive && st.isViewingCliSession) false else st.cliConnected,
                                bannerMessage = event.error
                            )
                        }
                    }

                    is WsEvent.CliStatus -> {
                        _state.update { st ->
                            val existing = (st.cliOnlineSessions + st.cliOfflineSessions)
                                .firstOrNull { it.sessionId == event.sessionId }
                            val updatedOnline = if (event.cliConnected) {
                                if (st.cliOnlineSessions.any { it.sessionId == event.sessionId }) {
                                    st.cliOnlineSessions.map {
                                        if (it.sessionId == event.sessionId) it.copy(online = true) else it
                                    }
                                } else if (existing != null) {
                                    listOf(existing.copy(online = true)) + st.cliOnlineSessions
                                } else {
                                    st.cliOnlineSessions
                                }
                            } else {
                                st.cliOnlineSessions.filterNot { it.sessionId == event.sessionId }
                            }
                            val updatedOffline = if (!event.cliConnected) {
                                if (st.cliOfflineSessions.any { it.sessionId == event.sessionId }) {
                                    st.cliOfflineSessions.map {
                                        if (it.sessionId == event.sessionId) it.copy(online = false, busy = false) else it
                                    }
                                } else if (existing != null) {
                                    listOf(existing.copy(online = false, busy = false)) + st.cliOfflineSessions
                                } else {
                                    st.cliOfflineSessions
                                }
                            } else {
                                st.cliOfflineSessions.filterNot { it.sessionId == event.sessionId }
                            }
                            val isActive = event.sessionId == st.activeSessionId
                            val nextBusy = if (event.cliConnected) st.busySessionIds else st.busySessionIds - event.sessionId
                            st.copy(
                                cliOnlineSessions = updatedOnline,
                                cliOfflineSessions = updatedOffline,
                                busySessionIds = nextBusy,
                                cliConnected = if (isActive) event.cliConnected else st.cliConnected,
                                isStreaming = if (isActive && !event.cliConnected) false else st.isStreaming,
                                prismState = if (isActive && !event.cliConnected) PrismState.IDLE else st.prismState,
                                pendingToolApprovals = if (isActive && !event.cliConnected) emptyList() else st.pendingToolApprovals,
                                bannerMessage = if (isActive && !event.cliConnected) {
                                    "This Persona Code / Desktop session went offline."
                                } else st.bannerMessage
                            )
                        }
                        client.requestCliSessions()
                    }

                    is WsEvent.ToolAwaitingApproval -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId ?: event.approval.sessionId)
                        _state.update { st ->
                            if (sid != null && sid != st.activeSessionId) {
                                st.copy(unreadSessionIds = st.unreadSessionIds + sid)
                            } else {
                                val filtered = st.pendingToolApprovals.filterNot { it.id == event.approval.id }
                                st.copy(pendingToolApprovals = filtered + event.approval)
                            }
                        }
                    }

                    is WsEvent.ToolApprovalResolved -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId)
                        _state.update { st ->
                            if (sid != null && sid != st.activeSessionId) {
                                st
                            } else {
                                val next = if (event.toolId.isNullOrBlank()) {
                                    emptyList()
                                } else {
                                    st.pendingToolApprovals.filterNot { it.id == event.toolId }
                                }
                                st.copy(pendingToolApprovals = next)
                            }
                        }
                    }

                    is WsEvent.AskUserPrompt -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.prompt.sessionId) ?: return@collect
                        if (sid != _state.value.activeSessionId) {
                            backgroundAskUsers[sid] = event.prompt
                            _state.update { it.copy(unreadSessionIds = it.unreadSessionIds + sid) }
                        } else {
                            _state.update { it.copy(pendingAskUser = event.prompt, prismState = PrismState.IDLE) }
                        }
                    }

                    is WsEvent.AskUserAck -> {
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId) ?: return@collect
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
                        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId) ?: return@collect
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

    private fun resolveSessionId(sessionId: String?): String? = WebChatIds.normalizeSessionOrNull(sessionId)

    private fun matchesActive(sessionId: String?): Boolean {
        val normalized = WebChatIds.normalizeSessionOrNull(sessionId) ?: return false
        return normalized == _state.value.activeSessionId
    }

    private fun handleSubagentEvent(event: WsEvent.SubagentEvent) {
        val sid = WebChatIds.normalizeSessionOrNull(event.sessionId) ?: _state.value.activeSessionId
        val now = System.currentTimeMillis()
        val isTerminal = event.eventType == "subagent:done" ||
            event.eventType == "subagent:error" ||
            event.eventType == "subagent:result"

        _state.update { st ->
            val current = st.subagentsBySession[sid].orEmpty().toMutableList()
            val idx = current.indexOfFirst { it.taskId == event.taskId }

            fun appendLog(logs: List<String>, line: String?): List<String> {
                val clean = line?.trim().orEmpty()
                if (clean.isEmpty()) return logs
                return (logs + clean).takeLast(12)
            }

            if (event.eventType == "subagent:result") {
                if (idx >= 0) {
                    current.removeAt(idx)
                }
            } else if (event.eventType == "subagent:start") {
                val worker = SubagentWorkerState(
                    taskId = event.taskId,
                    task = event.task?.trim().orEmpty().ifEmpty { "Worker ${event.taskId}" },
                    model = event.model.orEmpty(),
                    join = event.join,
                    phase = "running",
                    statusText = "starting",
                    startedAtMs = now,
                    finishedAtMs = null,
                    recentLogs = emptyList()
                )
                if (idx >= 0) current[idx] = worker else current.add(worker)
            } else {
                val existing = if (idx >= 0) {
                    current[idx]
                } else if (!isTerminal) {
                    val created = SubagentWorkerState(
                        taskId = event.taskId,
                        task = event.task?.trim().orEmpty().ifEmpty { "Worker ${event.taskId}" },
                        model = event.model.orEmpty(),
                        join = event.join,
                        phase = "running",
                        statusText = "working",
                        startedAtMs = now
                    )
                    current.add(created)
                    created
                } else {
                    null
                }

                if (existing != null) {
                    val pos = current.indexOfFirst { it.taskId == event.taskId }
                    val updated = when (event.eventType) {
                        "subagent:iter" -> {
                            val step = if (event.iteration != null && event.maxIter != null) {
                                "step ${event.iteration}/${event.maxIter}"
                            } else if (event.iteration != null) {
                                "step ${event.iteration}"
                            } else "thinking"
                            existing.copy(phase = "thinking", statusText = step)
                        }
                        "subagent:iter_done" -> {
                            val dur = event.durationMs?.let {
                                if (it >= 1000L) String.format("%.1fs", it / 1000.0) else "${it}ms"
                            }
                            val logLine = listOfNotNull(
                                event.iteration?.let { "step $it" },
                                dur,
                                event.detail
                            ).joinToString(" · ")
                            existing.copy(recentLogs = appendLog(existing.recentLogs, logLine))
                        }
                        "subagent:thinking_start" -> existing.copy(
                            phase = "thinking",
                            statusText = "thinking",
                            recentLogs = appendLog(existing.recentLogs, "reasoning…")
                        )
                        "subagent:thinking" -> {
                            val tok = event.tokens?.let { "$it tok" } ?: "thinking"
                            val logLine = listOfNotNull(tok, event.snippet).joinToString(" — ")
                            existing.copy(
                                phase = "thinking",
                                statusText = "thinking · $tok",
                                recentLogs = appendLog(existing.recentLogs, logLine)
                            )
                        }
                        "subagent:tool", "subagent:tool_start", "subagent:tool_call", "subagent:tool_progress" -> {
                            val tName = event.tool?.takeIf { it.isNotBlank() } ?: "tool"
                            val status = if (event.eventType == "subagent:tool_progress" && !event.detail.isNullOrBlank()) {
                                "writing $tName · ${event.detail}"
                            } else tName
                            val logLine = listOfNotNull(tName, event.detail).joinToString(": ")
                            existing.copy(
                                phase = "tool",
                                statusText = status,
                                recentLogs = appendLog(existing.recentLogs, logLine)
                            )
                        }
                        "subagent:tool_done" -> {
                            val tName = event.tool?.takeIf { it.isNotBlank() } ?: "tool"
                            val logLine = listOfNotNull("$tName done", event.detail).joinToString(" · ")
                            existing.copy(
                                phase = "running",
                                statusText = "working",
                                recentLogs = appendLog(existing.recentLogs, logLine)
                            )
                        }
                        "subagent:heartbeat" -> {
                            val status = when {
                                !event.tool.isNullOrBlank() && !event.detail.isNullOrBlank() -> "writing ${event.tool} · ${event.detail}"
                                !event.tool.isNullOrBlank() -> event.tool
                                event.tokens != null && event.tokens > 0 -> "thinking · ${event.tokens} tok"
                                else -> "working"
                            }
                            existing.copy(
                                phase = if (!event.tool.isNullOrBlank()) "tool" else "thinking",
                                statusText = status
                            )
                        }
                        "subagent:warn", "subagent:info", "subagent:text" -> existing.copy(
                            recentLogs = appendLog(existing.recentLogs, event.detail ?: event.snippet)
                        )
                        "subagent:finishing" -> existing.copy(
                            phase = "done",
                            statusText = "finishing",
                            recentLogs = appendLog(existing.recentLogs, "finishing summary…")
                        )
                        "subagent:done" -> {
                            val dur = event.durationMs?.let { "${(it / 1000L).coerceAtLeast(0L)}s" }
                            val logLine = listOfNotNull("done", dur, event.outcome).joinToString(" · ")
                            existing.copy(
                                phase = "done",
                                statusText = "done",
                                finishedAtMs = now,
                                recentLogs = appendLog(existing.recentLogs, logLine)
                            )
                        }
                        "subagent:error" -> {
                            val errLabel = when (event.outcome) {
                                "cancelled" -> "cancelled"
                                "timed_out" -> "timed out"
                                else -> "failed"
                            }
                            existing.copy(
                                phase = "error",
                                statusText = errLabel,
                                finishedAtMs = now,
                                recentLogs = appendLog(existing.recentLogs, event.error ?: errLabel)
                            )
                        }
                        else -> existing.copy(
                            recentLogs = appendLog(existing.recentLogs, event.detail ?: event.snippet)
                        )
                    }
                    if (pos >= 0) current[pos] = updated
                }
            }

            val nextMap = if (current.isEmpty()) {
                st.subagentsBySession - sid
            } else {
                st.subagentsBySession + (sid to current)
            }
            st.copy(subagentsBySession = nextMap)
        }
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
        audioStreamUrl: String?,
        userMessageId: Long? = null,
        assistantMessageId: Long? = null
    ) {
        _state.update { st ->
            val list = closeOpenToolRuns(st.messages).toMutableList()
            if (userMessageId != null) {
                val uIdx = list.indexOfLast { it.role == "user" && it.dbMessageId == null }
                if (uIdx >= 0) {
                    list[uIdx] = list[uIdx].copy(dbMessageId = userMessageId)
                }
            }
            val last = list.lastOrNull()
            if (last != null && last.role == "assistant" && last.isStreaming) {
                list[list.lastIndex] = last.copy(
                    text = finalText.ifBlank { last.text },
                    isStreaming = false,
                    spokenText = spokenText,
                    audioStreamUrl = audioStreamUrl,
                    dbMessageId = assistantMessageId ?: last.dbMessageId
                )
            } else if (finalText.isNotBlank()) {
                list.add(
                    ChatMessage(
                        id = "a-${System.currentTimeMillis()}",
                        role = "assistant",
                        text = finalText,
                        isStreaming = false,
                        spokenText = spokenText,
                        audioStreamUrl = audioStreamUrl,
                        dbMessageId = assistantMessageId
                    )
                )
            } else if (assistantMessageId != null) {
                val aIdx = list.indexOfLast { it.role == "assistant" && it.dbMessageId == null }
                if (aIdx >= 0) {
                    list[aIdx] = list[aIdx].copy(
                        dbMessageId = assistantMessageId,
                        spokenText = spokenText ?: list[aIdx].spokenText,
                        audioStreamUrl = audioStreamUrl ?: list[aIdx].audioStreamUrl
                    )
                }
            }
            st.copy(messages = list)
        }
    }

    override fun onCleared() {
        super.onCleared()
        val activeSid = _state.value.activeSessionId
        if (WebChatIds.isCliSession(activeSid)) {
            client.unobserveCliSession(activeSid)
        }
        voice.release()
        client.disconnectWebSocket()
    }
}
